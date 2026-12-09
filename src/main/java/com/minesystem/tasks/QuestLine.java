package com.minesystem.tasks;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * A quest line read from a file: a pack's own quests, in the same shape the companion writes
 * at runtime.
 *
 * <p>This is what makes the quest system stand on its own. The mod can already invent quests
 * one at a time; a line is the other half - a whole authored series with its chains, its
 * detection conditions and its rewards, which a pack can ship (or a player can write by hand)
 * whether or not FTB Quests is installed. The FTB importer writes into exactly this format, so
 * "imported from FTB" is one producer of it rather than a separate mechanism: everything below
 * - detection, completion, rewards, the pages, the tools - knows only about this.
 *
 * <p>Ids are namespaced per line at load time ({@code line:quest}), because two packs both
 * shipping a quest called {@code q1} must not collide, and a chain inside a line should not be
 * able to point at another line's work.
 */
public class QuestLine {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    public String id = "";
    public String title = "";
    public String desc = "";
    /** Mods this line needs; absent mods keep the whole line out of the way. */
    public List<String> requiresMod = new ArrayList<>();
    /**
     * A digest of whatever this line was generated from, for lines that are generated.
     *
     * <p>Empty for a hand-written line, which is never regenerated - only the importer's output
     * carries one, and it is what stops that output being rewritten when nothing changed.
     */
    public String sourceHash = "";
    public List<Quest> quests = new ArrayList<>();

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    /**
     * Prefixes the line's own ids and rewrites its chains to match.
     *
     * <p>Called once when the line is read, so everything downstream sees plain ids and never
     * has to know a line was involved.
     *
     * @return the quests as they should appear in a save
     */
    public List<Quest> namespaced() {
        List<Quest> result = new ArrayList<>();
        if (quests == null) return result;
        for (Quest quest : quests) {
            if (quest == null || quest.id == null || quest.id.isBlank()) {
                LOGGER.warn("[minesystem] quest line '{}' has a quest with no id; skipped", id);
                continue;
            }
            quest.id = qualify(quest.id);
            quest.source = SOURCE;
            if (quest.requires != null) {
                List<String> rewritten = new ArrayList<>();
                for (String required : quest.requires) {
                    if (required == null || required.isBlank()) continue;
                    rewritten.add(required.contains(":") ? required : qualify(required));
                }
                quest.requires = rewritten;
            }
            if (quest.steps == null) quest.steps = new ArrayList<>();
            if (quest.rewards == null) quest.rewards = new ArrayList<>();
            if (quest.title == null || quest.title.isBlank()) quest.title = quest.id;
            result.add(quest);
        }
        return result;
    }

    private String qualify(String questId) {
        return questId.contains(":") ? questId : id + ":" + questId;
    }

    /** Marks a quest as coming from a line rather than from the companion itself. */
    public static final String SOURCE = "line";

    /** True when a quest id belongs to a line (as opposed to one the companion wrote). */
    public static boolean isFromLine(Quest quest) {
        return quest != null && SOURCE.equals(quest.source);
    }

    /**
     * Authoring checks, in the same spirit as a goal set's: return what is wrong rather than
     * refusing to load, so one bad quest does not cost the pack its whole line.
     */
    public List<String> validate() {
        List<String> problems = new ArrayList<>();
        if (id == null || id.isBlank()) {
            problems.add("the line has no id");
            return problems;
        }
        List<String> ids = new ArrayList<>();
        for (Quest quest : quests == null ? List.<Quest>of() : quests) {
            if (quest == null) continue;
            if (quest.id == null || quest.id.isBlank()) {
                problems.add("a quest has no id");
                continue;
            }
            if (ids.contains(quest.id)) {
                problems.add("duplicate quest id: " + quest.id);
            }
            ids.add(quest.id);
            if (quest.steps == null || quest.steps.isEmpty()) {
                problems.add(quest.id + " has no steps, so it can never complete");
            }
        }
        for (Quest quest : quests == null ? List.<Quest>of() : quests) {
            if (quest == null || quest.requires == null) continue;
            for (String required : quest.requires) {
                if (required == null || required.isBlank()) continue;
                // A reference that points outside the line can never be satisfied here, and
                // would leave the quest unreachable for ever.
                if (!ids.contains(required)) {
                    problems.add(quest.id + " requires '" + required
                            + "', which is not in this line");
                }
            }
        }
        return problems;
    }
}