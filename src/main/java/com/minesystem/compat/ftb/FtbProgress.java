package com.minesystem.compat.ftb;

import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import org.slf4j.Logger;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads what the player has already done in FTB Quests.
 *
 * <p>The point of importing a pack's quests is to adapt to a world that is already being played,
 * and that world has a history: chapters finished, half-done tasks, kills already counted. FTB
 * keeps it per team in {@code <world>/ftbquests/<uuid>.snbt} - three long-to-long maps, of which
 * this reads two: what is complete, and how far the rest got. Without it the companion would ask
 * a player who has reached the endgame to please collect eight oak logs.
 *
 * <p>Progress for other players' teams is deliberately not read: in singleplayer the file is the
 * player's own, and a team id that is not theirs belongs to somebody else's run.
 */
public final class FtbProgress {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Where FTB writes team data inside the save. */
    public static final String DATA_DIR = "ftbquests";

    private final Map<Long, Long> completed = new LinkedHashMap<>();
    private final Map<Long, Long> taskProgress = new LinkedHashMap<>();

    private FtbProgress() {
    }

    /**
     * A record built from known maps, rather than from a save file.
     *
     * <p>Exists so the backfill rules - which quests count as done, which step counts as part-done,
     * and what must not be paid twice - can be checked without a running game. Reading is the only
     * other way in, and a rule that can only be checked in-game is a rule nobody checks.
     */
    public static FtbProgress of(Map<Long, Long> completed, Map<Long, Long> taskProgress) {
        FtbProgress progress = new FtbProgress();
        if (completed != null) progress.completed.putAll(completed);
        if (taskProgress != null) progress.taskProgress.putAll(taskProgress);
        return progress;
    }

    /** Builds the same record from FTB's hex code strings, which is how its files refer to things. */
    public static FtbProgress ofCodes(Map<String, Long> completed, Map<String, Long> taskProgress) {
        FtbProgress progress = new FtbProgress();
        if (completed != null) {
            for (Map.Entry<String, Long> entry : completed.entrySet()) {
                Long id = idOf(entry.getKey());
                if (id != null) progress.completed.put(id, entry.getValue());
            }
        }
        if (taskProgress != null) {
            for (Map.Entry<String, Long> entry : taskProgress.entrySet()) {
                Long id = idOf(entry.getKey());
                if (id != null) progress.taskProgress.put(id, entry.getValue());
            }
        }
        return progress;
    }

    /** What the player has done in one world, or an empty record when there is nothing to read. */
    public static FtbProgress forPlayer(java.nio.file.Path worldRoot, java.util.UUID player) {
        // Which team file belongs to a player is the awkward part; see FtbTeamFiles. Null means
        // "unknown", and an unknown team is not the same as no progress - so it reads nothing rather
        // than attributing someone else's work to them.
        return fromFile(FtbTeamFiles.forPlayer(worldRoot, player));
    }

    /** Reads one team file, or an empty record when it is missing or unreadable. */
    public static FtbProgress fromFile(File file) {
        FtbProgress progress = new FtbProgress();
        if (file == null || !file.isFile()) return progress;
        try {
            CompoundTag nbt = FtbImport.readSnbt(file.toPath());
            if (nbt == null) return progress;

            readLongMap(nbt, "completed", progress.completed);
            readLongMap(nbt, "task_progress", progress.taskProgress);
            LOGGER.info("[minesystem] FTB progress from {}: {} completed, {} in progress",
                    file.getName(), progress.completed.size(), progress.taskProgress.size());
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] FTB progress unreadable ({}): {}", file.getName(), t.toString());
        }
        return progress;
    }

    /** True when the quest with this FTB id is already finished in the pack. */
    public boolean isCompleted(String ftbId) {
        Long id = idOf(ftbId);
        return id != null && completed.containsKey(id);
    }

    /** When it was finished, or 0. */
    public long completedAt(String ftbId) {
        Long id = idOf(ftbId);
        if (id == null) return 0L;
        Long when = completed.get(id);
        return when == null ? 0L : when;
    }

    /** How far the task with this FTB id had got, or 0. */
    public long progressOf(String taskId) {
        Long id = idOf(taskId);
        if (id == null) return 0L;
        Long value = taskProgress.get(id);
        return value == null ? 0L : value;
    }

    /**
     * Reads one of FTB's long-to-long maps.
     *
     * <p>The keys are FTB's object ids as 16-character <em>hex</em> code strings, not decimal
     * numbers - {@code 7942A6A571A4C5EB} is {@code Long.parseUnsignedLong(that, 16)}. Parsing them
     * as decimal throws on every single entry, which is what happened here: the whole backfill read
     * nothing at all and left no trace of it, because the failure was swallowed by the catch below.
     * So the radix is explicit, and a key that still will not parse is reported rather than passed
     * over in silence.
     */
    private static void readLongMap(CompoundTag nbt, String key, Map<Long, Long> into) {
        CompoundTag map = nbt.getCompound(key);
        for (String name : new java.util.TreeSet<>(map.getAllKeys())) {
            Long id = idOf(name);
            if (id == null) {
                LOGGER.debug("[minesystem] FTB map '{}' has a key that is not an id: {}", key, name);
                continue;
            }
            into.put(id, map.getLong(name));
        }
    }

    /**
     * FTB's object ids as a long, from the 16-character hex code its files use.
     *
     * <p>The code string is how a quest or task refers to itself in the saved files, and the long
     * is how the progress maps key it - the same value in two notations.
     */
    public static Long idOf(String code) {
        if (code == null || code.isBlank()) return null;
        try {
            return Long.parseUnsignedLong(code.trim(), 16);
        } catch (NumberFormatException notHex) {
            return null;
        }
    }

    /** The task-progress map, for callers that need to look at all of it. */
    public Map<Long, Long> allTaskProgress() {
        return new LinkedHashMap<>(taskProgress);
    }

    /** The completed map, for callers that need to look at all of it. */
    public Map<Long, Long> allCompleted() {
        return new LinkedHashMap<>(completed);
    }

    public boolean isEmpty() {
        return completed.isEmpty() && taskProgress.isEmpty();
    }

    /**
     * Applies this history to the quests that were imported, so the companion starts from where
     * the player actually is.
     *
     * <p>Two things are carried: a quest the pack counts as finished is finished here, and a task
     * the pack had part-way through sets its step's progress. Neither pays out our rewards -
     * the player already received whatever the pack promised, through FTB, and paying again for
     * work done before this mod existed would be inventing a debt.
     *
     * @return how many quests were marked complete
     */
    public int apply(com.minesystem.tasks.QuestStore store) {
        if (store == null || isEmpty()) return 0;
        int completedQuests = 0;
        boolean touched = false;
        for (com.minesystem.tasks.Quest quest : store.list()) {
            if (!com.minesystem.tasks.QuestLine.isFromLine(quest)) continue;
            if (quest.isAbandoned()) continue;

            String ftbId = ftbIdOf(quest.id);
            if (ftbId == null) continue;

            if (isCompleted(ftbId) && !com.minesystem.tasks.Quest.DONE.equals(quest.status())) {
                store.backfill(quest, completedAt(ftbId));
                completedQuests++;
                touched = true;
                continue;
            }

            for (com.minesystem.tasks.Step step : quest.pendingSteps()) {
                long recorded = progressOf(step.sourceId);
                if (recorded <= 0 || recorded <= step.progress) continue;
                store.setProgress(step, recorded);
                touched = true;
            }
        }
        if (touched) store.save();
        if (completedQuests > 0) {
            LOGGER.info("[minesystem] {} imported quest(s) were already finished in FTB",
                    completedQuests);
        }
        return completedQuests;
    }

    /**
     * The FTB id inside one of our imported quest ids.
     *
     * <p>An imported id is {@code ch<chapter>_<hex>}, so the hex id is what follows the last
     * underscore - which is also how a step's {@code sourceId} is written, since that is FTB's own
     * task id unchanged.
     */
    public static String ftbIdOf(String questId) {
        if (questId == null) return null;
        int underscore = questId.lastIndexOf('_');
        return underscore < 0 || underscore == questId.length() - 1
                ? null : questId.substring(underscore + 1);
    }
}