package com.minesystem.tasks;

import com.minesystem.compat.ftb.FtbStepBinding;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Immutable, bounded view of the selected quest for the in-game HUD. */
public final class TaskHudProjection {
    public static final int TITLE_CODE_POINT_LIMIT = 56;
    public static final int STEP_LABEL_CODE_POINT_LIMIT = 80;
    /**
     * The current step shares its row with what it needs, so the requirement is bounded on its own; room
     * enough for an FTB step's four conditions, which the row itself then shortens with {@link #withNeed}.
     */
    public static final int STEP_NEED_CODE_POINT_LIMIT = 72;
    private static final int TYPE_CODE_POINT_LIMIT = 16;

    private final String id;
    private final String title;
    private final List<StepView> steps;
    private final int currentIndex;
    private final int doneCount;
    private final int totalCount;
    private final boolean settled;
    private final int remainingAfterWindow;
    private final List<String> rewards;

    private TaskHudProjection(String id, String title, List<StepView> steps, int currentIndex,
                              int doneCount, int totalCount, boolean settled, int remainingAfterWindow,
                              List<String> rewards) {
        this.id = id;
        this.title = title;
        this.steps = List.copyOf(steps);
        this.currentIndex = currentIndex;
        this.doneCount = doneCount;
        this.totalCount = totalCount;
        this.settled = settled;
        this.remainingAfterWindow = remainingAfterWindow;
        this.rewards = List.copyOf(rewards);
    }

    /** Projects only the previous/current/next window; step completion is status, not kind. */
    public static TaskHudProjection from(Quest quest, boolean serverSettled) {
        return from(quest, serverSettled, null);
    }

    /**
     * {@link #from(Quest, boolean)} that also spells out what the current step needs.
     *
     * <p>{@code goalOf} resolves the node a step belongs to, which is where an FTB step's real
     * requirements live; a null lookup leaves that part empty rather than guessing.
     */
    public static TaskHudProjection from(Quest quest, boolean serverSettled, Function<Quest, BaseGoal> goalOf) {
        return project(quest, serverSettled, goalOf, null, 3, false);
    }

    /** GoalSet-aware projection: resolves FTB confirmation steps' chapter & quest location as well as conditions. */
    public static TaskHudProjection fromGoalSet(Quest quest, boolean serverSettled,
                                                Function<String, GoalSet> goalSets) {
        return project(quest, serverSettled, null, goalSets, 3, false);
    }

    /**
     * Projects up to {@code maxSteps} steps (centered around the current step when larger) and
     * includes formatted reward labels for the expanded Command Deck right wing.
     */
    public static TaskHudProjection fromDeck(Quest quest, boolean serverSettled,
                                             Function<Quest, BaseGoal> goalOf, int maxSteps) {
        return project(quest, serverSettled, goalOf, null, Math.max(1, maxSteps), true);
    }

    /** GoalSet-aware Command Deck projection with FTB chapter/quest fixed fields. */
    public static TaskHudProjection fromDeckGoalSet(Quest quest, boolean serverSettled,
                                                    Function<String, GoalSet> goalSets, int maxSteps) {
        return project(quest, serverSettled, null, goalSets, Math.max(1, maxSteps), true);
    }

    private static TaskHudProjection project(Quest quest, boolean serverSettled,
                                             Function<Quest, BaseGoal> goalOf,
                                             Function<String, GoalSet> goalSets,
                                             int maxSteps, boolean deckWindow) {
        if (quest == null || quest.id == null || quest.isAbandoned()) return null;
        GoalSet resolvedSet = goalSets == null || quest.goalSetId == null || quest.goalSetId.isBlank()
                ? null : goalSets.apply(quest.goalSetId);
        List<Step> source = quest.steps == null ? List.of() : quest.steps;
        int current = -1;
        int done = 0;
        int total = 0;
        for (int i = 0; i < source.size(); i++) {
            Step step = source.get(i);
            if (step == null) continue;
            total++;
            if (step.isDone()) done++;
            else if (current < 0) current = i;
        }

        int from;
        int to;
        if (deckWindow) {
            if (source.size() <= maxSteps) {
                from = 0;
                to = source.size();
            } else if (current < 0) {
                from = Math.max(0, source.size() - maxSteps);
                to = source.size();
            } else {
                from = Math.max(0, current - maxSteps / 2);
                to = from + maxSteps;
                if (to > source.size()) {
                    to = source.size();
                    from = Math.max(0, to - maxSteps);
                }
            }
        } else {
            from = current < 0 ? Math.max(0, source.size() - 3) : Math.max(0, current - 1);
            to = current < 0 ? source.size() : Math.min(source.size(), current + 2);
        }

        List<StepView> window = new ArrayList<>(Math.max(0, to - from));
        for (int i = from; i < to; i++) {
            Step step = source.get(i);
            if (step == null) continue;
            int count = Math.max(1, step.amount);
            long progress = step.isDone() ? count : Math.max(0L, Math.min((long) count, step.progress));
            // The player's wording: display names and localized actions, no [type] tag or raw ids.
            String label = bounded(StepText.line(step, STEP_LABEL_CODE_POINT_LIMIT), STEP_LABEL_CODE_POINT_LIMIT);
            String prose = bounded(StepText.prose(step), STEP_LABEL_CODE_POINT_LIMIT);
            String description = prose.isEmpty() ? label : prose;
            boolean requiresConfirm = StepText.requiresConfirm(step);
            BaseGoal stepGoal = resolveStepGoal(quest, step, resolvedSet, goalOf);
            // Only the current step carries its concrete requirement; confirmation steps also carry their
            // structured FTB chapter/quest fixed field so players know exactly where to confirm.
            String need = i == current ? need(step, stepGoal, description) : "";
            String ftbLocation = requiresConfirm
                    ? bounded(StepText.ftbLocation(step, resolvedSet, stepGoal), STEP_NEED_CODE_POINT_LIMIT)
                    : "";
            window.add(new StepView(i, bounded(step.type, TYPE_CODE_POINT_LIMIT), label, description,
                    progress, count, step.isTracked(), step.isDone(), need, ftbLocation, requiresConfirm));
        }
        int remaining = 0;
        for (int i = to; i < source.size(); i++) if (source.get(i) != null) remaining++;
        List<String> rewardLabels = new ArrayList<>();
        if (quest.rewards != null && !quest.rewards.isEmpty()) {
            for (Reward reward : quest.rewards) {
                if (reward == null) continue;
                String desc = reward.describe();
                if (desc != null && !desc.isBlank()) rewardLabels.add(desc);
            }
        } else if (quest.reward != null && !quest.reward.isBlank()) {
            rewardLabels.add(quest.reward);
        }
        String title = quest.title == null || quest.title.isBlank() ? quest.id : quest.title;
        return new TaskHudProjection(quest.id, bounded(title, TITLE_CODE_POINT_LIMIT), window,
                current, done, total, serverSettled && quest.doneAt > 0L, remaining, rewardLabels);
    }

    private static BaseGoal resolveStepGoal(Quest quest, Step step, GoalSet resolvedSet,
                                            Function<Quest, BaseGoal> goalOf) {
        if (!StepText.requiresConfirm(step)) return null;
        if (resolvedSet != null) {
            BaseGoal matched = FtbStepBinding.resolveGoalForStep(quest, step, resolvedSet);
            if (matched != null) return matched;
        }
        return goalOf != null ? goalOf.apply(quest) : null;
    }

    /** The current step's requirement, or "" when it would only repeat the description or cannot be stated. */
    private static String need(Step step, BaseGoal goal, String description) {
        String wanted = StepText.requirement(step, goal);
        if (wanted.isBlank() || description.contains(wanted)) return "";
        return bounded(wanted, STEP_NEED_CODE_POINT_LIMIT);
    }

    /**
     * {@code label} with {@code need} appended after a separator, bounded to {@code limit} code points:
     * the requirement is what gets shortened, never the step's own words.
     */
    public static String withNeed(String label, String need, int limit) {
        String text = label == null ? "" : label;
        if (need == null || need.isBlank() || text.contains(need)) return text;
        String joined = text + " · " + need;
        if (joined.codePointCount(0, joined.length()) <= limit) return joined;
        int room = limit - (text.codePointCount(0, text.length()) + 3);
        if (room < 6) return text;
        String cut = need.codePointCount(0, need.length()) <= room ? need
                : need.substring(0, need.offsetByCodePoints(0, room - 1)) + "…";
        return text + " · " + cut;
    }

    private static String bounded(String value, int limit) {
        if (value == null) return "";
        int points = value.codePointCount(0, value.length());
        if (points <= limit) return value;
        return value.substring(0, value.offsetByCodePoints(0, limit - 1)) + "…";
    }

    public String id() { return id; }
    public String title() { return title; }
    public List<StepView> steps() { return steps; }
    public int currentIndex() { return currentIndex; }
    public int doneCount() { return doneCount; }
    public int totalCount() { return totalCount; }
    public boolean settled() { return settled; }
    /** Real steps after the projected window, for the card's "N more steps" line. */
    public int remainingAfterWindow() { return remainingAfterWindow; }
    public List<String> rewards() { return rewards; }
    public boolean progressComplete() { return totalCount > 0 && doneCount == totalCount; }

    public static final class StepView {
        private final int index;
        private final String type;
        private final String label;
        private final String description;
        private final long progress;
        private final int count;
        private final boolean hasProgress;
        private final boolean done;
        private final String need;
        private final String ftbLocation;
        private final boolean requiresConfirm;

        private StepView(int index, String type, String label, String description, long progress, int count,
                         boolean hasProgress, boolean done, String need, String ftbLocation, boolean requiresConfirm) {
            this.index = index;
            this.type = type;
            this.label = label;
            this.description = description == null || description.isBlank() ? label : description;
            this.progress = progress;
            this.count = count;
            this.hasProgress = hasProgress;
            this.done = done;
            this.need = need == null ? "" : need;
            this.ftbLocation = ftbLocation == null ? "" : ftbLocation;
            this.requiresConfirm = requiresConfirm;
        }

        public int index() { return index; }
        public String type() { return type; }
        public String label() { return label; }
        /** Clean step description without the concrete target glued inline (falls back to {@link #label()}). */
        public String description() { return description; }
        public long progress() { return progress; }
        public int count() { return count; }
        public boolean hasProgress() { return hasProgress; }
        public boolean done() { return done; }
        /** What this step needs, spelled out; only the current step carries one. */
        public String need() { return need; }
        /** Fixed structured FTB chapter/quest location field for confirmation steps, or empty. */
        public String ftbLocation() { return ftbLocation; }
        /** True when this step requires clicking to confirm in the FTB quest book. */
        public boolean requiresConfirm() { return requiresConfirm; }
    }
}
