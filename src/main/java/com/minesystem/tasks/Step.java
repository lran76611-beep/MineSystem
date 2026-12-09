package com.minesystem.tasks;

import com.minesystem.conditions.Checks;
import com.minesystem.conditions.ConditionSource;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

/** One requirement inside a quest. */
public class Step implements ConditionSource {

    public static final String PENDING = "pending";
    public static final String DONE = "done";
    public static final String FAILED = "failed";

    /**
     * Step kinds. Everything except {@code manual} is checked by the detection engine, each
     * kind by its own mechanism - see {@code Checks}.
     */
    public static final String COLLECT = "collect";
    public static final String CRAFT = "craft";
    public static final String SMELT = "smelt";
    public static final String VISIT = "visit";
    public static final String KILL = "kill";
    public static final String PLACE = "place";
    public static final String ADVANCEMENT = "advancement";
    public static final String XP = "xp";
    /** Externally completed only after the server reads FTB team state. */
    public static final String FTB_TASK = "ftb_task";
    public static final String FTB_QUEST = "ftb_quest";
    /** No mechanism: confirmed by the model or the player. */
    public static final String CUSTOM = "custom";
    /** Kept as an alias for {@link #CUSTOM} - older quests were written with it. */
    public static final String CHAT = "chat";

    private static final Gson GSON = new Gson();

    public String id;
    public String type = CUSTOM;
    public String target = "";
    public int amount = 1;
    public String desc = "";
    public String status = PENDING;

    /**
     * How far this step has got, and when it started and finished.
     *
     * <p>Recorded rather than recomputed, because the number does not always come from the
     * world: "kill 10 zombies" can only be counted as it happens, and "have 64 stone" must
     * not go backwards when the stone is spent (see {@code ConditionKind}).
     */
    public long progress;
    public long startedAt;
    public long completedAt;

    /**
     * Whether finishing the step takes the items out of the inventory.
     *
     * <p>Off by default, which is what a "collect" step usually means - the player shows what
     * they have and keeps it. A step that reads as a delivery ("hand over 16 iron") sets it.
     */
    public boolean consume;

    /**
     * Where this step came from, when it was imported rather than written here.
     *
     * <p>Kept for traceability, and because an imported quest's existing progress is stored
     * under the original id - so a step has to remember it to be recognised as already done.
     */
    public String sourceId = "";

    public Step() {
    }

    public Step(String id, String type, String target, int amount, String desc) {
        this.id = id;
        this.type = type == null || type.isBlank() ? CUSTOM : type.trim().toLowerCase();
        this.target = target == null ? "" : target;
        this.amount = Math.max(1, amount);
        this.desc = desc == null ? "" : desc;
    }

    /**
     * The kind a step is stored as: {@code craft} and {@code smelt} are kept as {@link #COLLECT}.
     *
     * <p>Those two kinds are counters fed only by a gameplay event (see {@code Checks}), so a step
     * that asks for 16 copper ingots stays at 0/16 for a player who already owns them - or who got
     * them from a chest - while the quest book it mirrors only asks for having the items. A collect
     * step polls the inventory and keeps the highest count ever seen, which is the same question.
     * The craft/smelt kinds stay for quests a pack's own line writes; only model output and older
     * saved files pass through here.
     */
    public static String storedType(String type) {
        String kind = type == null ? "" : type.trim().toLowerCase(java.util.Locale.ROOT);
        return CRAFT.equals(kind) || SMELT.equals(kind) ? COLLECT : kind;
    }

    /**
     * Rewrites stored craft/smelt steps to {@link #COLLECT} in place (see {@link #storedType}),
     * leaving status, progress and timestamps untouched so a finished step stays finished.
     * Shared by the client quest cache and the server ledger, which must agree on the kind.
     *
     * @return true when a kind changed
     */
    public static boolean migrateStoredTypes(java.util.List<Step> steps) {
        if (steps == null) return false;
        boolean migrated = false;
        for (Step step : steps) {
            if (step == null || step.type == null) continue;
            String kind = storedType(step.type);
            if (!COLLECT.equals(kind) || kind.equals(step.type)) continue;
            step.type = kind;
            migrated = true;
        }
        return migrated;
    }

    @Override public String conditionType() { return type; }
    @Override public String conditionTarget() { return target; }
    @Override public int conditionAmount() { return Math.max(1, amount); }

    public boolean isDone() {
        return DONE.equals(status);
    }

    /**
     * Whether the detection engine can check this step by itself.
     *
     * <p>This replaced {@code isInventoryChecked}, which said "collect or craft" - the only
     * two kinds that were checked at all. Now that every kind has its own mechanism, the
     * question is simply whether the kind has one.
     */
    public boolean isTracked() {
        return Checks.isDetected(type) || FTB_TASK.equals(type) || FTB_QUEST.equals(type);
    }

    /**
     * True when nothing can detect this step, so it advances only when it is confirmed.
     *
     * <p>The complement of {@link #isTracked}: a step is manual because no mechanism exists for its
     * kind, which is the same test rather than a second list of kinds to keep in step.
     */
    public boolean isManual() {
        return !isTracked();
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    public String label() {
        return StepPresentation.label(this, StepPresentation.TASK_LABEL_CODE_POINT_LIMIT);
    }
}