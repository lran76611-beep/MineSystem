package com.minesystem.goals;

import com.minesystem.affinity.*;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.Supplier;

/** Relationship consequences of actual transitions, never of a first server snapshot or a view. */
public final class GoalAffinityEvidence {
    private GoalAffinityEvidence() {}
    public static boolean newPersonalCompletion(boolean initialized, boolean wasDone, boolean done, boolean teamOwned) {
        return initialized && !wasDone && done && !teamOwned;
    }
    public static void completed(CompanionState state, GoalSet set, BaseGoal goal) {
        if (state == null || set == null || goal == null) return;
        AffinityPolicy.apply(state, new AffinityEvent("goal:" + set.id + ":" + goal.id,
                AffinityPolicy.SOURCE_GOAL, Affinity.REGARD, 1, "达成了目标「" + goal.title + "」"));
        settle(state, () -> {
            List<AffinityEvent> events = new ArrayList<>();
            long now = System.currentTimeMillis(); String owner = state.affinityOwnerKey();
            if (goal.branch != null && !goal.branch.isBlank())
                state.publishedAdviceEvidence().branchChoice(owner,set.id,goal.branch,goal.id,now).ifPresent(events::add);
            state.publishedAdviceEvidence().goalAdvanced(owner,set.id,now).ifPresent(events::add);
            return events;
        });
    }
    public static boolean branchChosen(CompanionState state, GoalSet set, String branch, String node) {
        if (state == null || set == null || branch == null || branch.isBlank()) return false;
        BaseGoal actual = set.node(node);
        if (actual == null || !branch.equals(actual.branch)) return false;
        return settle(state, () -> state.publishedAdviceEvidence().branchChoice(state.affinityOwnerKey(),
                set.id,branch,node,System.currentTimeMillis()).stream().toList());
    }
    private static boolean settle(CompanionState state, Supplier<List<AffinityEvent>> transition) {
        synchronized (state) {
            JsonObject before = state.publishedAdviceEvidence().toJson();
            List<AffinityEvent> events = transition.get();
            if (events.isEmpty()) {
                if (before.equals(state.publishedAdviceEvidence().toJson()) || state.saveMeta()) return true;
                state.publishedAdviceEvidence().restore(before); return false;
            }
            List<AffinityPolicy.Result> results = AffinityPolicy.applyAll(state,events);
            if (results.stream().anyMatch(r -> r.status() == AffinityPolicy.Status.UNAVAILABLE)) {
                state.publishedAdviceEvidence().restore(before); return false;
            }
            // New facts (including capped ones) saved the consumed advice and affinity atomically.
            // A replay has no new reward; persist its now-redundant receipt removal separately.
            if (results.stream().allMatch(r -> r.status() == AffinityPolicy.Status.DUPLICATE) && !state.saveMeta()) {
                state.publishedAdviceEvidence().restore(before); return false;
            }
            return true;
        }
    }
}
