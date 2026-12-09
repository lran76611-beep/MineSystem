package com.minesystem.goals;

/**
 * Whether the next automatic planning run continues the previous segment instead of re-reading the pack
 * (0.15.166). Field measurement: every guiding task ticked started a full planning run - the whole pack route
 * in the system prompt and both chapter tables in the brief, about 245k prompt tokens over seven rounds - while
 * the finished goal's saved plan already ended with what comes next ("完成后：…接着做「铁板」…").
 *
 * <p>Pure: the goal graph and the saved progress, nothing else, so the decision is testable without a world.
 * A continuation needs all of: no current goal, a saved plan under the goal that just finished, and at least
 * one node of that goal's own chapter still doable - available, not skipped, not optional.
 */
public final class PlanningContinuation {
    private PlanningContinuation() {}

    /** True when the finished segment's plan and chapter leave exactly one stretch to plan: the next one. */
    public static boolean applies(GoalSet set, GoalProgress progress) {
        if (set == null || progress == null) return false;
        String goalId;
        String plan;
        synchronized (progress) {
            if (PackRouteTool.hasCurrentGoal(set, progress)) return false;
            goalId = progress.routeGoalId;
            plan = progress.routeSummary;
        }
        if (goalId == null || goalId.isBlank()) return false;
        if (plan == null || plan.isBlank()) return false;
        BaseGoal finished = set.node(goalId);
        if (finished == null || !progress.isCompleted(goalId)) return false;
        String chapter = chapterOf(finished);
        for (BaseGoal goal : progress.available(set)) {
            if (goal == null || !chapterOf(goal).equals(chapter)) continue;
            if (goal.isOptional() || progress.isSkipped(goal.id)) continue;
            return true;
        }
        return false;
    }

    /** The chapter the continuation plans in, or an empty string when {@link #applies} is false. */
    public static String chapterId(GoalSet set, GoalProgress progress) {
        if (set == null || progress == null || !applies(set, progress)) return "";
        String goalId;
        synchronized (progress) { goalId = progress.routeGoalId; }
        BaseGoal finished = set.node(goalId);
        return finished == null ? "" : chapterOf(finished);
    }

    private static String chapterOf(BaseGoal goal) {
        return goal.chapter == null ? "" : goal.chapter;
    }
}
