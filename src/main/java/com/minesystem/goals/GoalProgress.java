package com.minesystem.goals;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Progress through one goal set: which nodes are done, which branch was taken,
 * and which nodes are currently unlocked.
 *
 * <p>Unlock rule: a node is available when every entry in {@code requires} is
 * complete, and - for branch groups - either it is the chosen route or no route
 * in its group has been chosen yet.
 */
public class GoalProgress {

    private static final Gson GSON = new Gson();

    public static final int MAX_PLANNED_QUEUE = 4;

    /** One checkable step in a pre-planned follow-up segment. */
    public static final class PlannedStep {
        public String type = "";
        public String target = "";
        public int amount = 1;
        public boolean consume;
        public String desc = "";

        public PlannedStep() {
        }

        public PlannedStep(String type, String target, int amount, boolean consume, String desc) {
            this.type = type == null ? "" : type;
            this.target = target == null ? "" : target;
            this.amount = Math.max(1, amount);
            this.consume = consume;
            this.desc = desc == null ? "" : desc;
        }
    }

    /** One pre-planned consecutive goal segment queued after the active goal. */
    public static final class PlannedSegment {
        public String goalId = "";
        public String routeSummary = "";
        public String questTitle = "";
        public String questDesc = "";
        public String rewardTier = "";
        public boolean track = true;
        public List<PlannedStep> steps = new ArrayList<>();
        public List<String> cardIds = new ArrayList<>();

        public PlannedSegment() {
        }

        public PlannedSegment(String goalId, String routeSummary, String questTitle, String questDesc,
                              String rewardTier, boolean track, List<PlannedStep> steps) {
            this(goalId, routeSummary, questTitle, questDesc, rewardTier, track, steps, List.of());
        }

        public PlannedSegment(String goalId, String routeSummary, String questTitle, String questDesc,
                              String rewardTier, boolean track, List<PlannedStep> steps, List<String> cardIds) {
            this.goalId = goalId == null ? "" : goalId;
            this.routeSummary = routeSummary == null ? "" : routeSummary;
            this.questTitle = questTitle == null ? "" : questTitle;
            this.questDesc = questDesc == null ? "" : questDesc;
            this.rewardTier = rewardTier == null ? "" : rewardTier;
            this.track = track;
            this.steps = steps == null ? new ArrayList<>() : new ArrayList<>(steps);
            this.cardIds = cardIds == null ? new ArrayList<>() : new ArrayList<>(cardIds);
        }
    }

    public String goalSetId = "";
    public String routeGoalId = "";
    public String routeSummary = "";
    /** Compact verified modpack recipes for the active goal segment; carried from planning to main chat. */
    public String routeRecipes = "";
    /** Knowledge card ids created or resurfaced for the active goal segment, for 1-click task access. */
    public List<String> routeCardIds = new ArrayList<>();
    public List<PlannedSegment> plannedQueue = new ArrayList<>();
    /** Current server FTB unlock snapshot; intentionally not persisted. */
    public final transient Map<String, Boolean> ftbUnlocked = new java.util.concurrent.ConcurrentHashMap<>();
    public Set<String> completed = new LinkedHashSet<>();
    /** Goals the user dropped from the tracked guidance task; planning must not pick them again unless asked. */
    public Set<String> skippedGoals = new LinkedHashSet<>();

    /** Whether the user skipped this goal (see {@link #skippedGoals}). */
    public boolean isSkipped(String goalId) {
        synchronized (this) { return goalId != null && skippedGoals.contains(goalId); }
    }

    /**
     * The user dropped the guidance task for the current goal: remember the goal as skipped and clear the
     * selection (and its plan) so planning can pick a different one. Returns false when {@code goalId} is not
     * the current selection.
     */
    public boolean releaseCurrentGoal(String goalId) {
        synchronized (this) {
            if (goalId == null || goalId.isBlank() || !goalId.equals(routeGoalId)) return false;
            skippedGoals.add(goalId);
            routeGoalId = "";
            routeSummary = "";
            routeRecipes = "";
            if (routeCardIds != null) routeCardIds.clear();
            if (plannedQueue != null) plannedQueue.clear();
            return true;
        }
    }

    /** Updates the compact verified recipe notes bound to the active goal segment. */
    public void setRouteRecipes(String recipes) {
        synchronized (this) {
            routeRecipes = recipes == null ? "" : recipes.strip();
        }
    }

    /** Linked knowledge card ids bound to the active goal segment. */
    public List<String> routeCardIdsSnapshot() {
        synchronized (this) {
            return routeCardIds == null ? List.of() : new ArrayList<>(routeCardIds);
        }
    }

    /** Replaces the linked knowledge card ids bound to the active goal segment. */
    public void setRouteCardIds(java.util.Collection<String> cardIds) {
        synchronized (this) {
            if (routeCardIds == null) routeCardIds = new ArrayList<>();
            routeCardIds.clear();
            if (cardIds != null) {
                java.util.LinkedHashSet<String> clean = new java.util.LinkedHashSet<>();
                for (String raw : cardIds) {
                    if (raw == null) continue;
                    String id = raw.strip();
                    if (!id.isEmpty() && id.length() <= 64) clean.add(id);
                    if (clean.size() >= 6) break;
                }
                routeCardIds.addAll(clean);
            }
        }
    }

    public List<PlannedSegment> plannedQueueSnapshot() {
        synchronized (this) {
            return plannedQueue == null ? List.of() : new ArrayList<>(plannedQueue);
        }
    }

    public void replacePlannedQueue(List<PlannedSegment> segments) {
        synchronized (this) {
            if (plannedQueue == null) plannedQueue = new ArrayList<>();
            plannedQueue.clear();
            if (segments != null) {
                for (PlannedSegment segment : segments) {
                    if (segment != null && plannedQueue.size() < MAX_PLANNED_QUEUE) {
                        plannedQueue.add(segment);
                    }
                }
            }
        }
    }

    public PlannedSegment pollPlannedQueue() {
        synchronized (this) {
            if (plannedQueue == null || plannedQueue.isEmpty()) return null;
            return plannedQueue.remove(0);
        }
    }

    public void clearPlannedQueue() {
        synchronized (this) {
            if (plannedQueue != null) plannedQueue.clear();
        }
    }
    /** Actual server identity captured only when a node first completes; absent on older history. */
    public Map<String, String> completionActors = new LinkedHashMap<>();
    /** branch group name -> chosen node id */
    public Map<String, String> chosenBranches = new LinkedHashMap<>();
    /**
     * How far each node's objective condition has got, for the nodes that are tracked.
     *
     * <p>Kept rather than recomputed, because the number means different things for
     * different conditions: "have 64 stone" is a state that must not roll back when the
     * stone is spent, while "kill 10 zombies" has no state to recompute from at all. See
     * {@code ConditionKind}. A node that is complete is not listed here - completion has
     * its own set.
     */
    public Map<String, Long> progress = new LinkedHashMap<>();
    /**
     * Rewards handed over, keyed {@code nodeId/rewardId}.
     *
     * <p>Kept here rather than on the reward itself because a goal set is a shared file: the
     * same nodes serve every save, and one player's payout must not be written into them.
     */
    public Set<String> claimedRewards = new LinkedHashSet<>();
    public long startedAt = System.currentTimeMillis();

    public GoalProgress() {
    }

    public GoalProgress(String goalSetId) {
        this.goalSetId = goalSetId;
    }

    /**
     * The goal progress sets and methods are guarded by this instance's monitor.
     *
     * <p>Detection runs on two threads: the render thread (the client tick) and the server thread
     * (gameplay events - crafting, a kill). Both call {@code GoalTracker.apply}, which reads and
     * writes {@link #progress}, {@link #completed} and {@link #claimedRewards}. Unsynchronised, the
     * same shape of failure that already crashed the game once (a shared map mutated from both
     * threads) applies here - it simply needs the two threads to touch one node close enough
     * together, which is why it had not shown up yet.
     *
     * <p>{@code synchronized} on the methods rather than a concurrent collection per field: progress
     * is genuinely shared state that both threads must agree on, and reads such as {@link #available}
     * and {@link #completionPercent} walk several of these maps at once, so a per-field lock would
     * still let a read see a half-updated set. The collections stay package-visible for the same
     * reason they always were.
     */
    public boolean isCompleted(String nodeId) {
        synchronized (this) {
            return nodeId != null && completed.contains(nodeId);
        }
    }

    /** Atomically marks a node complete and reports whether this caller won the transition. */
    public boolean completeIfFirst(String nodeId) {
        if (nodeId == null) return false;
        synchronized (this) {
            if (!completed.add(nodeId)) return false;
            progress.keySet().removeIf(key -> key.equals(nodeId) || key.startsWith(nodeId + "#"));
            if (goalSetId == null) goalSetId = "";
            return true;
        }
    }

    /** Backward-compatible completion mutator for callers that do not need the transition result. */
    public void complete(String nodeId) {
        completeIfFirst(nodeId);
    }


    /** Records the authenticated server actor once; missing historical metadata stays missing. */
    public void recordCompletionActor(String nodeId, String actor) {
        if (nodeId == null || nodeId.isBlank() || actor == null || actor.isBlank()) return;
        synchronized (this) {
            if (completed.contains(nodeId)) completionActors.putIfAbsent(nodeId, actor);
        }
    }

    /** Number of settled nodes, read under the same monitor as compound progress updates. */
    public int completedCount() {
        synchronized (this) {
            return completed.size();
        }
    }

    public String completionActor(String nodeId) {
        synchronized (this) {
            return nodeId == null ? "" : completionActors.getOrDefault(nodeId, "");
        }
    }


    static String rewardKey(String nodeId, String rewardId) {
        return nodeId + "/" + rewardId;
    }

    public boolean isRewardClaimed(String nodeId, String rewardId) {
        synchronized (this) {
            return nodeId != null && rewardId != null
                    && claimedRewards.contains(rewardKey(nodeId, rewardId));
        }
    }

    public void markRewardClaimed(String nodeId, String rewardId) {
        if (nodeId == null || rewardId == null) return;
        synchronized (this) {
            claimedRewards.add(rewardKey(nodeId, rewardId));
        }
    }

    /** Recorded progress towards a node, or 0 when nothing has been detected yet. */
    public long progressOf(String nodeId) {
        synchronized (this) {
            Long value = nodeId == null ? null : progress.get(nodeId);
            return value == null ? 0L : value;
        }
    }

    /**
     * Recorded progress for one condition of a node.
     *
     * <p>Keyed by the node AND the condition, because a node may need several: an imported quest
     * with two tasks has two numbers to keep, and storing them under the node id alone would have
     * the second overwrite the first.
     */
    public long progressOf(String nodeId, BaseGoal.Completion condition) {
        if (nodeId == null || condition == null) return 0L;
        synchronized (this) {
            Long value = progress.get(conditionKey(nodeId, condition));
            return value == null ? 0L : value;
        }
    }

    /** Stores one condition's progress. */
    public void setProgress(String nodeId, BaseGoal.Completion condition, long value) {
        if (nodeId == null || condition == null) return;
        synchronized (this) {
            String key = conditionKey(nodeId, condition);
            if (value <= 0) progress.remove(key);
            else progress.put(key, value);
        }
    }

    /** The key for one condition: {@code nodeId#conditionKey}. */
    public static String conditionKey(String nodeId, BaseGoal.Completion condition) {
        return nodeId + "#" + condition.key();
    }

    /**
     * Whether every condition of a node is satisfied.
     *
     * <p>Uniformly: each condition's recorded value must reach its amount. What differs between the
     * kinds is WHO writes that value, and it is worth being exact about it because the difference is
     * what keeps a confirmation honest:
     *
     * <ul>
     *   <li>an objective condition is written by the detection engine, from what it observed;</li>
     *   <li>a manual condition is written only by the confirmation path
     *       ({@code GoalTracker.confirmManual}).</li>
     * </ul>
     *
     * <p>So a node holding a manual condition cannot complete on observation alone - not because
     * this refuses to look, but because nothing that observes ever writes that key. An earlier
     * version returned false outright for a manual condition, which meant a node whose only
     * condition was manual could never complete at all: confirming it recorded the value and this
     * then ignored it.
     */
    public boolean conditionsMet(String nodeId, BaseGoal goal) {
        if (nodeId == null || goal == null) return false;
        for (BaseGoal.Completion condition : goal.conditions()) {
            long recorded = progressOf(nodeId, condition);
            if (recorded < condition.conditionAmount()) return false;
        }
        return true;
    }

    public void setProgress(String nodeId, long value) {
        if (nodeId == null) return;
        synchronized (this) {
            if (value <= 0) progress.remove(nodeId);
            else progress.put(nodeId, value);
        }
    }

    /** Records the route taken and abandons the sibling routes in that group. */
    public void chooseBranch(String group, String nodeId) {
        if (group == null || group.isBlank() || nodeId == null) return;
        synchronized (this) {
            chosenBranches.put(group, nodeId);
        }
    }

    /** The chosen node for a group, or null when the choice is still open. */
    public String chosen(String group) {
        synchronized (this) {
            return group == null ? null : chosenBranches.get(group);
        }
    }

    /** Nodes whose prerequisites are met and that are not yet resolved. */
    public List<BaseGoal> available(GoalSet set) {
        List<BaseGoal> result = new ArrayList<>();
        if (set == null) return result;

        for (BaseGoal goal : set.nodes) {
            if (isCompleted(goal.id)) continue;
            if (!prerequisitesMet(set, goal)) continue;
            if (!branchAllows(set, goal)) continue;
            result.add(goal);
        }
        return result;
    }

    /**
     * All nodes of a branch group opened by the same prerequisites. Used by the
     * UI to present the choice, and by the agent to describe it.
     */
    public List<BaseGoal> branchOptions(GoalSet set, String group) {
        List<BaseGoal> result = new ArrayList<>();
        if (set == null || group == null) return result;
        for (BaseGoal goal : set.nodes) {
            if (!group.equals(goal.branch)) continue;
            if (isCompleted(goal.id)) continue;
            if (!prerequisitesMet(set, goal)) continue;
            result.add(goal);
        }
        return result;
    }

    /**
     * Whether a node's prerequisites are met.
     *
     * <p>Normally all of them must be complete. {@code minRequired} lowers that, which is
     * how a pack says "any one of these" - the form FTB Quests writes as
     * {@code one_completed} and as a minimum dependency count. It is a count rather than a
     * boolean so both forms are the same rule.
     */
    private boolean prerequisitesMet(GoalSet set, BaseGoal goal) {
        if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank())
            return Boolean.TRUE.equals(ftbUnlocked.get(goal.id));
        if (goal.requires == null || goal.requires.isEmpty()) return true;
        int needed = goal.requiredCount();
        if (needed >= goal.requires.size()) {
            for (String required : goal.requires) {
                if (!isCompleted(required)) return false;
            }
            return true;
        }
        int done = 0;
        for (String required : goal.requires) {
            if (isCompleted(required) && ++done >= needed) return true;
        }
        return false;
    }

    /** Branch nodes stay hidden once a sibling route has been taken. */
    private boolean branchAllows(GoalSet set, BaseGoal goal) {
        if (goal.branch == null || goal.branch.isBlank()) return true;
        synchronized (this) {
            String chosen = chosenBranches.get(goal.branch);
            return chosen == null || chosen.equals(goal.id);
        }
    }

    /** True when a group has more than one open route (i.e. it is a real choice). */
    public boolean isOpenChoice(GoalSet set, String group) {
        synchronized (this) {
            return branchOptions(set, group).size() > 1 && chosenBranches.get(group) == null;
        }
    }

    public int completionPercent(GoalSet set) {
        if (set == null || set.nodes.isEmpty()) return 0;
        // Locked for the whole walk: the two passes below must see the same completed set, and a
        // completion landing between them could count a node as considered but not done.
        synchronized (this) {
            int considered = 0;
            for (BaseGoal goal : set.nodes) {
                // Abandoned branch routes should not count against the player.
                if (goal.branch != null && !goal.branch.isBlank()) {
                    String chosen = chosenBranches.get(goal.branch);
                    if (chosen != null && !chosen.equals(goal.id)) continue;
                }
                considered++;
            }
            if (considered == 0) return 0;
            int done = 0;
            for (BaseGoal goal : set.nodes) {
                if (goal.branch != null && !goal.branch.isBlank()) {
                    String chosen = chosenBranches.get(goal.branch);
                    if (chosen != null && !chosen.equals(goal.id)) continue;
                }
                if (isCompleted(goal.id)) done++;
            }
            return Math.round(done * 100f / considered);
        }
    }

    /**
     * Serialised under the lock, so a save cannot catch the sets mid-update.
     *
     * <p>{@code saveWorld} runs from both detection threads, and the JSON is built by iterating
     * these maps; an unsynchronised copy of a map being written on the other thread is the same
     * failure this class's lock exists to prevent, only on the way out to disk.
     */
    public JsonObject toJson() {
        synchronized (this) {
            JsonObject obj = new JsonObject();
            obj.addProperty("goalSetId", goalSetId);
            obj.addProperty("routeGoalId", routeGoalId);
            obj.addProperty("routeSummary", routeSummary);
            if (routeRecipes != null && !routeRecipes.isBlank()) {
                obj.addProperty("routeRecipes", routeRecipes);
            }
            obj.addProperty("startedAt", startedAt);
            obj.add("completed", GSON.toJsonTree(new ArrayList<>(completed)));
            obj.add("completionActors", GSON.toJsonTree(completionActors));
            obj.add("chosenBranches", GSON.toJsonTree(chosenBranches));
            obj.add("progress", GSON.toJsonTree(progress));
            obj.add("claimedRewards", GSON.toJsonTree(new ArrayList<>(claimedRewards)));
            obj.add("skippedGoals", GSON.toJsonTree(new ArrayList<>(skippedGoals)));
            obj.add("plannedQueue", GSON.toJsonTree(plannedQueue == null ? List.of() : plannedQueue));
            return obj;
        }
    }

    public static GoalProgress fromJson(JsonObject obj) {
        GoalProgress progress = new GoalProgress();
        if (obj == null) return progress;
        if (obj.has("goalSetId") && !obj.get("goalSetId").isJsonNull()) progress.goalSetId = obj.get("goalSetId").getAsString();
        if (obj.has("startedAt") && !obj.get("startedAt").isJsonNull()) progress.startedAt = obj.get("startedAt").getAsLong();
        if (obj.has("routeGoalId") && !obj.get("routeGoalId").isJsonNull()) progress.routeGoalId = obj.get("routeGoalId").getAsString();
        if (obj.has("routeSummary") && !obj.get("routeSummary").isJsonNull()) progress.routeSummary = obj.get("routeSummary").getAsString();
        if (obj.has("routeRecipes") && !obj.get("routeRecipes").isJsonNull()) progress.routeRecipes = obj.get("routeRecipes").getAsString();
        if (obj.has("completed") && obj.get("completed").isJsonArray()) {
            for (var element : obj.getAsJsonArray("completed")) {
                if (element.isJsonPrimitive()) progress.completed.add(element.getAsString());
            }
        }
        if (obj.has("completionActors") && obj.get("completionActors").isJsonObject()) {
            for (var entry : obj.getAsJsonObject("completionActors").entrySet()) {
                if (entry.getValue().isJsonPrimitive() && progress.completed.contains(entry.getKey()))
                    progress.completionActors.put(entry.getKey(), entry.getValue().getAsString());
            }
        }
        if (obj.has("chosenBranches") && obj.get("chosenBranches").isJsonObject()) {
            for (var entry : obj.getAsJsonObject("chosenBranches").entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    progress.chosenBranches.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
        if (obj.has("progress") && obj.get("progress").isJsonObject()) {
            for (var entry : obj.getAsJsonObject("progress").entrySet()) {
                if (!entry.getValue().isJsonPrimitive()) continue;
                try {
                    progress.progress.put(entry.getKey(), entry.getValue().getAsLong());
                } catch (RuntimeException malformed) {
                    // A hand-edited value must not take the whole progress file down.
                }
            }
        }
        if (obj.has("claimedRewards") && obj.get("claimedRewards").isJsonArray()) {
            for (var element : obj.getAsJsonArray("claimedRewards")) {
                if (element.isJsonPrimitive()) progress.claimedRewards.add(element.getAsString());
            }
        }
        if (obj.has("skippedGoals") && obj.get("skippedGoals").isJsonArray()) {
            for (var element : obj.getAsJsonArray("skippedGoals")) {
                if (element.isJsonPrimitive()) progress.skippedGoals.add(element.getAsString());
            }
        }
        if (obj.has("plannedQueue") && obj.get("plannedQueue").isJsonArray()) {
            for (var element : obj.getAsJsonArray("plannedQueue")) {
                if (!element.isJsonObject()) continue;
                try {
                    PlannedSegment seg = GSON.fromJson(element, PlannedSegment.class);
                    if (seg != null && seg.goalId != null && !seg.goalId.isBlank()) {
                        if (seg.steps == null) seg.steps = new ArrayList<>();
                        if (seg.routeSummary == null) seg.routeSummary = "";
                        if (seg.questTitle == null) seg.questTitle = "";
                        if (seg.questDesc == null) seg.questDesc = "";
                        if (seg.rewardTier == null) seg.rewardTier = "";
                        progress.plannedQueue.add(seg);
                        if (progress.plannedQueue.size() >= MAX_PLANNED_QUEUE) break;
                    }
                } catch (RuntimeException malformed) {
                    // A malformed queued segment must not take the whole progress file down.
                }
            }
        }
        return progress;
    }
}
