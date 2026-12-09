package com.minesystem.goals;

import com.minesystem.conditions.ConditionSource;
import com.google.gson.Gson;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.tasks.Step;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * One goal node in a goal set. Goals are the authoritative roadmap; the agent
 * does not invent them, it derives tasks from whichever node is unlocked.
 *
 * <p>Structure is a directed graph: {@link #requires} gives the spine and the
 * prerequisites, and {@link #branch} groups alternative routes (two nodes sharing
 * a branch group and the same prerequisites are a choice, not both).
 */
public class BaseGoal {

    public String id = "";
    /** Original FTB quest id; empty for independently configured goals. */
    public String ftbQuestId = "";
    public String title = "";
    public String desc = "";
    /** Bounded readable source metadata retained for broad, read-only search. */
    public String information = "";
    /** Canonical FTB requirement item ids or registry tags (never stack NBT). */
    public List<String> requirementItems = new ArrayList<>();
    /** Canonical FTB item reward ids or registry tags. */
    public List<String> rewardItems = new ArrayList<>();
    /** Node ids that must be completed before this one unlocks. */
    public List<String> requires = new ArrayList<>();
    /**
     * How many of {@link #requires} must be complete: 0 (or anything at or above the list
     * size) means all of them, 1 means any one.
     *
     * <p>Added for imported quest lines, where "any one of these" and "N of these" are
     * ordinary shapes (FTB Quests writes them as {@code one_completed} and as a minimum
     * dependency count). Hand-authored lines leave it at 0 and keep the old behaviour.
     */
    public int minRequired;
    /**
     * Branch group name. Nodes sharing a group compete: choosing one marks the
     * others abandoned.
     */
    public String branch = "";
    /**
     * How completion is detected.
     *
     * <p>Kept as the single-condition form so hand-written goal files (and the shipped sets) stay
     * readable. {@link #completions()} is what the trackers read: it returns this one condition, or
     * the list below when a node needs several.
     */
    public Completion completion = new Completion();
    /**
     * Several conditions, all of which must be met.
     *
     * <p>Exists because a real quest is often more than one requirement: in the pack this was
     * measured against, 47% of quests have more than one task and 29% have more than one that can
     * actually be watched. A single condition could only express one of them, so those nodes would
     * have completed as soon as any one part was done - which is a different quest from the one the
     * pack wrote.
     *
     * <p>Empty means "use {@link #completion}". A file sets one or the other, never both.
     */
    public List<Completion> completions = new ArrayList<>();
    /** Original FTB/source condition types, retained for filtering and diagnostics. */
    public List<String> originalConditionTypes = new ArrayList<>();

    /** Guidance for the agent on how this goal could be turned into tasks. */
    public String taskHints = "";
    /**
     * True for a quest-book node marked optional. A boxed, normally-null field on purpose: Gson omits nulls, so
     * ordinary nodes serialise exactly as before; and {@code PackRouteTool.fingerprint} drops it, so it never
     * invalidates a saved route analysis.
     */
    public Boolean optional;

    /** Optional node: the structured flag, or (imports cached before the flag existed) the importer's hint prefix. */
    public boolean isOptional() {
        if (Boolean.TRUE.equals(optional)) return true;
        return taskHints != null && (taskHints.startsWith("可选节点：") || taskHints.startsWith("Optional node:"));
    }

    /**
     * Which chapter of its goal set this node belongs to, or empty.
     *
     * <p>Chapters group nodes for display and are not separate sets: a prerequisite may point
     * across chapters - 31 of one pack's 273 dependencies do - and a prerequisite can only be
     * resolved within the same set.
     */
    public String chapter = "";
    /** Optional source-provided graph position, preserved for imported quest books. */
    public Double x;
    public Double y;
    /**
     * What reaching this node gives, granted once when it completes.
     *
     * <p>Nodes carry rewards as well as quests because an imported quest line has them: in FTB
     * Quests a quest is a task list plus a reward, and dropping the reward on the way in would
     * quietly change what the pack promised the player. Whether each has been handed over is
     * per save - see {@code GoalProgress} - since a goal set is a shared, read-only file.
     */
    public List<com.minesystem.tasks.Reward> rewards = new ArrayList<>();
    /** Optional mod ids this node needs; absent mods keep the node dormant. */
    public List<String> requiresMod = new ArrayList<>();

    private static final Gson GSON = new Gson();

    /**
     * Every condition this node needs, in order: the list when it has one, otherwise the single
     * field.
     *
     * <p>The one place the two forms are reconciled, so nothing downstream has to know which a file
     * used. Never empty: a node always has at least one condition, and a file with neither is read
     * as the manual default the field already holds.
     */
    public List<Completion> conditions() {
        if (completions != null && !completions.isEmpty()) return completions;
        if (completion == null) completion = new Completion();
        return List.of(completion);
    }

    /**
     * True when the player completes this node by clicking it in the FTB quest book: every condition is a
     * checkmark. Its completion raises no notice - the player has just done it by hand and knows.
     */
    public boolean completedByHand() {
        List<Completion> all = conditions();
        if (all.isEmpty()) return false;
        for (Completion condition : all)
            if (condition == null || !"checkmark".equalsIgnoreCase(condition.originalType)) return false;
        return true;
    }

    /** True when any condition of this node can be checked by the engine. */
    public boolean hasObjectiveCondition() {
        for (Completion condition : conditions()) {
            if (condition.isObjective()) return true;
        }
        return false;
    }

    /**
     * Completion condition for a goal node.
     *
     * <p>The shape - type, target, amount - is the same one a quest step uses, which is what
     * lets both be checked by the same engine rather than by two implementations that drift.
     */
    public static class Completion implements ConditionSource {
        /** collect / craft / smelt / visit / kill / place / advancement / manual */
        public String type = "manual";
        public String target = "";
        public int amount = 1;
        /**
         * A stable key for this condition within its node, for recorded progress.
         *
         * <p>Needed now that a node may hold several: progress is stored per condition, so the
         * node's id alone is no longer enough to say which condition a number belongs to. The
         * type and target are the natural key - two conditions asking for the same thing are the
         * same condition.
         */
        /** Original source task type, such as FTB {@code item} or {@code stat}. */
        public String originalType = "";

        public String key() {
            return (type == null ? "" : type.trim().toLowerCase()) + ":" + (target == null ? "" : target.trim());
        }

        /** The source type when present, otherwise the local detector type. */
        public String originalConditionType() {
            return originalType == null || originalType.isBlank() ? type : originalType;
        }

        @Override public String conditionType() { return type; }
        @Override public String conditionTarget() { return target; }
        @Override public int conditionAmount() { return Math.max(1, amount); }

        public boolean isManual() {
            return !Step.FTB_TASK.equals(type) && !Step.FTB_QUEST.equals(type)
                    && !com.minesystem.conditions.Checks.isDetected(type);
        }

        /** Objective conditions are checked locally; FTB conditions are server-owned. */
        public boolean isObjective() {
            return com.minesystem.conditions.Checks.isDetected(type);
        }

        public String describe() {
            if (Step.FTB_TASK.equals(type))
                return ReceiptText.t("minesystem.goals.condition.ftbTask", target);
            if (Step.FTB_QUEST.equals(type))
                return ReceiptText.t("minesystem.goals.condition.ftbQuest", target);
            if (isManual()) return ReceiptText.t("minesystem.goals.condition.manual");
            return type + " " + target + (amount > 1 ? " x" + amount : "");
        }
    }


    /** How many prerequisites this node needs; at least 1 when it has any. */
    public int requiredCount() {
        if (requires == null || requires.isEmpty()) return 0;
        if (minRequired <= 0) return requires.size();
        return Math.min(minRequired, requires.size());
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }
}