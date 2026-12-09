package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CompanionTag;
import com.minesystem.chat.PanelLink;
import com.minesystem.tasks.Reward;
import com.minesystem.compat.ftb.FtbRewardAccess;
import com.minesystem.goals.*;
import com.minesystem.net.*;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import java.util.HashMap;
import java.util.Map;

/** Transient external states are never persisted as local payouts. */
public final class ClientGoalMirror {
    private static CompanionState owner;
    private static String setId = "";
    private static long nextPoll;
    private static boolean ftb;
    private static boolean activationRequested;
    private static boolean initialized;
    private static final Map<String, FtbRewardAccess.Status> external = new HashMap<>();
    private static final Map<String, Boolean> ftbUnclaimed = new HashMap<>();
    private static final Map<String, GoalSnapshotAssembler> snapshots = new HashMap<>();
    private static final Map<String, Projection> projections = new HashMap<>();
    /** Most recently observed newly-completed goal id per goal set in this client session. */
    private static final Map<String, String> lastCompletedBySet = new HashMap<>();
    private record Projection(GoalProgress progress, Map<String, FtbRewardAccess.Status> rewards,
                              Map<String, Boolean> unclaimed) {}

    /** A snapshot whose goal set was not known yet: the definition may still be on its way. */
    private static String pendingSetId = "";
    private static String pendingSnapshot = "";

    private ClientGoalMirror() {}
    public static void reset() {
        if (owner != null && owner.goals() != null) owner.goals().ftbUnlocked.clear();
        owner = null; setId = ""; nextPoll = 0; ftb = false; external.clear();
        ftbUnclaimed.clear();
        initialized = false;
        activationRequested = false;
        claimStates.clear();
        snapshots.clear();
        projections.clear();
        lastCompletedBySet.clear();
        pendingSetId = "";
        pendingSnapshot = "";
    }

    /** Records the most recently completed goal in {@code goalSetId} for quick-jump in Goals. */
    public static void noteLatestCompleted(String goalSetId, String nodeId) {
        if (goalSetId == null || goalSetId.isBlank() || nodeId == null || nodeId.isBlank()) return;
        lastCompletedBySet.put(goalSetId, nodeId);
    }

    /** The most recently completed goal id observed for {@code goalSetId}, or empty. */
    public static String latestCompletedGoalId(String goalSetId) {
        if (goalSetId == null || goalSetId.isBlank()) return "";
        return lastCompletedBySet.getOrDefault(goalSetId, "");
    }

    /**
     * Re-applies a snapshot that arrived before its goal set did.
     *
     * <p>On a dedicated server the definition and the first progress reply are two separate
     * messages, and the reply can land first. Without this the player's progress would stay
     * invisible until something else happened to trigger another sync.
     */
    public static void retryPendingAfterDefinitions() {
        if (pendingSnapshot.isEmpty() || pendingSetId.isEmpty()) return;
        String set = pendingSetId;
        String json = pendingSnapshot;
        pendingSetId = "";
        pendingSnapshot = "";
        applySnapshot(set, json);
    }
    public static boolean externalRewards(BaseGoal goal) {
        return goal != null && goal.ftbQuestId != null && !goal.ftbQuestId.isBlank();
    }
    public static void poll(CompanionState state, GoalSet set) {
        if (state != owner || !set.id.equals(setId)) {
            reset(); owner = state; setId = set.id;
        }
        long now = System.currentTimeMillis();
        if (now < nextPoll || !ClientQuestAuthority.canReachServer()) return;
        nextPoll = now + 1000;
        if (!activationRequested) {
            // The gameplay tracker calls poll only for the locally active set; viewing uses requestView instead.
            activationRequested = send(set.id, "", "activate", "", 0);
            if (activationRequested) return;
        }
        send(set.id, "", "sync", "", 0);
    }
    public static boolean send(String set, String node, String action, String key, long value) {
        if (!ClientQuestAuthority.canReachServer()) return false;
        try {
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(new GoalRequestPacket(set, node, action, key, value));
            return true;
        } catch (Throwable unavailable) {
            return false;
        }
    }
    /** Requests a read-only, per-player server projection without changing the active set. */
    public static boolean requestView(String requestedSetId) {
        if (requestedSetId == null || requestedSetId.isBlank()) return false;
        return send(requestedSetId, "", "view", "", 0);
    }
    public static GoalProgress viewProgress(String requestedSetId, CompanionState state) {
        Projection projection = projections.get(requestedSetId);
        if (projection != null) return projection.progress();
        if (state != null && state.goals() != null && requestedSetId.equals(state.goals().goalSetId)) return state.goals();
        return new GoalProgress(requestedSetId);
    }
    public static boolean hasView(String requestedSetId, CompanionState state) {
        return projections.containsKey(requestedSetId)
                || state != null && state.goals() != null && requestedSetId.equals(state.goals().goalSetId);
    }
    public static FtbRewardAccess.Status status(String requestedSetId, BaseGoal goal, Reward reward) {
        if (goal == null || reward == null || goal.ftbQuestId == null || goal.ftbQuestId.isBlank())
            return FtbRewardAccess.Status.UNMAPPED;
        Projection projection = projections.get(requestedSetId);
        if (projection != null) return projection.rewards().getOrDefault(goal.id + "/" + reward.id, FtbRewardAccess.Status.UNKNOWN);
        if (requestedSetId.equals(setId)) return external.getOrDefault(goal.id + "/" + reward.id, FtbRewardAccess.Status.UNKNOWN);
        return FtbRewardAccess.Status.UNKNOWN;
    }
    /** Authoritative server-side FTB unclaimed flag covering all native rewards on {@code goalId}, or null if unavailable. */
    public static Boolean ftbUnclaimed(String requestedSetId, String goalId) {
        if (goalId == null || goalId.isBlank()) return null;
        if (requestedSetId != null) {
            Projection projection = projections.get(requestedSetId);
            if (projection != null && projection.unclaimed().containsKey(goalId)) {
                return projection.unclaimed().get(goalId);
            }
            if (requestedSetId.equals(setId) && ftbUnclaimed.containsKey(goalId)) {
                return ftbUnclaimed.get(goalId);
            }
        }
        return null;
    }
    /** Whether {@code goal} is completed and still has unclaimed FTB or native rewards. */
    public static boolean hasUnclaimedRewards(String requestedSetId, BaseGoal goal, GoalProgress progress) {
        if (goal == null || progress == null) return false;
        return GoalPresentation.unclaimed(goal, progress,
                reward -> status(requestedSetId, goal, reward),
                ftbUnclaimed(requestedSetId, goal.id));
    }
    public static String rewardLabel(String requestedSetId, BaseGoal goal, Reward reward, boolean done, boolean paid) {
        return GoalPresentation.rewardLabel(externalRewards(goal), status(requestedSetId, goal, reward), done, paid, reward.isText());
    }
    public static FtbRewardAccess.Status status(BaseGoal goal, Reward reward) {
        if (goal.ftbQuestId == null || goal.ftbQuestId.isBlank()) return FtbRewardAccess.Status.UNMAPPED;
        return external.getOrDefault(goal.id + "/" + reward.id, FtbRewardAccess.Status.UNKNOWN);
    }
    public static String rewardLabel(BaseGoal goal, Reward reward, boolean done, boolean paid) {
        return GoalPresentation.rewardLabel(externalRewards(goal), status(goal, reward), done, paid, reward.isText());
    }
    private static final Map<String, String> claimStates = new HashMap<>();
    public static String claimState(String setId, String nodeId, String rewardId) {
        return claimStates.getOrDefault(setId + "/" + nodeId + "/" + rewardId, "");
    }
    public static void claim(String requestedSetId, String nodeId, String rewardId) {
        if (requestedSetId == null || nodeId == null || rewardId == null) return;
        String key = requestedSetId + "/" + nodeId + "/" + rewardId;
        if (!ClientQuestAuthority.canReachServer()) { claimStates.put(key, "error:尚未连接目标服务端"); return; }
        claimStates.put(key, "pending");
        if (!send(requestedSetId, nodeId, "claim", rewardId, 0))
            claimStates.put(key, "error:领取请求未能发送");
        var mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof AisysGoalsScreen screen) screen.refreshProgress();
    }
    public static void onRewardResult(RewardResultPacket packet) {
        if (packet == null || packet.goalSetId() == null || packet.goalSetId().isBlank()) return;
        String key = packet.goalSetId() + "/" + packet.questId() + "/" + packet.rewardId();
        if (!claimStates.containsKey(key)) return;
        claimStates.put(key, packet.granted() ? "claimed" : "error:" + packet.reason());
        Projection projection = projections.get(packet.goalSetId());
        if (packet.granted() && projection != null) {
            projection.progress().markRewardClaimed(packet.questId(), packet.rewardId());
            GoalSet set = GoalRegistry.find(packet.goalSetId());
            if (set != null) {
                reconcileGoalNotices(set, projection.progress(), projection.rewards(), projection.unclaimed());
            }
        }
        var mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof AisysGoalsScreen screen) screen.refreshProgress();
    }
    public static void onOperationResult(QuestOperationResultPacket packet) {
        if (packet == null || "abandon".equals(packet.operation())) return;
        var mc = Minecraft.getInstance();
        if (mc != null && mc.screen instanceof AisysGoalsScreen screen) screen.onOperationResult(packet);
    }
    public static void accept(GoalSyncPacket packet) {
        if (packet == null) return;
        CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
        if (state == null || state.goals() == null) return;
        if (owner != null && owner != state) { reset(); return; }
        if (owner == null) { owner = state; setId = state.goals().goalSetId; }
        if (!setId.equals(state.goals().goalSetId)) {
            reset(); owner = state; setId = state.goals().goalSetId;
        }
        String complete = snapshots.computeIfAbsent(packet.setId(), ignored -> new GoalSnapshotAssembler())
                .accept(packet, packet.setId());
        if (complete == null) return;
        applySnapshot(packet.setId(), complete);
    }

    /**
     * Applies a complete snapshot to the state whose set it belongs to.
     *
     * <p>Separate from the fragment handling because a dedicated server sends the goal definition
     * after the first progress reply: the snapshot can arrive before the set it describes is known,
     * and is held here until it is. Dropping it would leave the page blank until the next poll.
     */
    private static void applySnapshot(String packetSetId, String complete) {
        CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
        if (state == null || state.goals() == null) return;
        GoalProgress received;
        boolean ftbSnapshot;
        Map<String, FtbRewardAccess.Status> next = new HashMap<>();
        Map<String, Boolean> ftbCompleted = new HashMap<>();
        Map<String, Boolean> unlocked = new HashMap<>();
        Map<String, Boolean> nextUnclaimed = new HashMap<>();
        try {
            var json = JsonParser.parseString(complete).getAsJsonObject();
            received = GoalProgress.fromJson(json.getAsJsonObject("progress"));
            if (!packetSetId.equals(received.goalSetId)) return;
            ftbSnapshot = json.get("ftb").getAsBoolean();
            for (var entry : json.getAsJsonObject("external").entrySet())
                next.put(entry.getKey(), FtbRewardAccess.Status.valueOf(entry.getValue().getAsString()));
            if (json.has("ftbCompleted") && json.get("ftbCompleted").isJsonObject())
                for (var entry : json.getAsJsonObject("ftbCompleted").entrySet())
                    ftbCompleted.put(entry.getKey(), entry.getValue().getAsBoolean());
            if (json.has("ftbUnlocked") && json.get("ftbUnlocked").isJsonObject())
                for (var entry : json.getAsJsonObject("ftbUnlocked").entrySet())
                    unlocked.put(entry.getKey(), entry.getValue().getAsBoolean());
            if (json.has("ftbUnclaimed") && json.get("ftbUnclaimed").isJsonObject())
                for (var entry : json.getAsJsonObject("ftbUnclaimed").entrySet())
                    nextUnclaimed.put(entry.getKey(), entry.getValue().getAsBoolean());
        } catch (RuntimeException invalid) {
            com.mojang.logging.LogUtils.getLogger().warn("[minesystem] invalid goal snapshot", invalid);
            return;
        }
        GoalSet set = GoalRegistry.find(received.goalSetId);
        if (set == null) {
            // The definition has not arrived yet; a dedicated server sends it on join.
            pendingSetId = packetSetId;
            pendingSnapshot = complete;
            return;
        }
        if (pendingSetId.equals(packetSetId)) {
            pendingSetId = "";
            pendingSnapshot = "";
        }
        if (!received.goalSetId.equals(state.goals().goalSetId)) {
            received.ftbUnlocked.clear();
            received.ftbUnlocked.putAll(unlocked);
            for (BaseGoal goal : set.nodes) {
                if (goal.ftbQuestId == null || goal.ftbQuestId.isBlank()) continue;
                if (Boolean.TRUE.equals(ftbCompleted.get(goal.id))) received.completed.add(goal.id);
                else if (Boolean.FALSE.equals(ftbCompleted.get(goal.id))) received.completed.remove(goal.id);
            }
            projections.put(set.id, new Projection(received, Map.copyOf(next), Map.copyOf(nextUnclaimed)));
            reconcileGoalNotices(set, received, next, nextUnclaimed);
            var mc = Minecraft.getInstance();
            if (mc != null && mc.screen instanceof AisysGoalsScreen screen) screen.refreshProgress();
            return;
        }
        ftb = ftbSnapshot;
        boolean externalChanged = !external.equals(next);
        boolean unclaimedChanged = !ftbUnclaimed.equals(nextUnclaimed);
        var previousUnlocked = new HashMap<>(state.goals().ftbUnlocked);
        var previousBranches = new HashMap<>(state.goals().chosenBranches);
        java.util.List<BaseGoal> newlyCompleted = new java.util.ArrayList<>();
        external.clear(); external.putAll(next);
        ftbUnclaimed.clear(); ftbUnclaimed.putAll(nextUnclaimed);
        String before = state.goals().toJson().toString();
        synchronized (state.goals()) {
            state.goals().ftbUnlocked.clear();
            state.goals().ftbUnlocked.putAll(unlocked);
            state.goals().claimedRewards.clear();
            state.goals().claimedRewards.addAll(received.claimedRewards);
            state.goals().completionActors.clear();
            state.goals().completionActors.putAll(received.completionActors);
            state.goals().chosenBranches.clear();
            state.goals().chosenBranches.putAll(received.chosenBranches);
            for (var entry : received.progress.entrySet())
                state.goals().progress.merge(entry.getKey(), entry.getValue(), Math::max);
            for (BaseGoal goal : set.nodes) {
                boolean imported = goal.ftbQuestId != null && !goal.ftbQuestId.isBlank();
                boolean done = imported ? Boolean.TRUE.equals(ftbCompleted.get(goal.id))
                        : received.isCompleted(goal.id);
                if (imported && !ftbCompleted.containsKey(goal.id)) continue;
                boolean wasDone = state.goals().isCompleted(goal.id);
                if (done && !wasDone) {
                    state.goals().completed.add(goal.id);
                    if (initialized) {
                        noteLatestCompleted(set.id, goal.id);
                        // Team-owned FTB completion has no authenticated individual actor here.
                        if (GoalAffinityEvidence.newPersonalCompletion(initialized, wasDone, done, imported)) newlyCompleted.add(goal);
                        String actor = state.goals().completionActor(goal.id);
                        if (actor.isBlank()) actor = imported ? "队伍完成者未记录" : "未记录";
                        String panel = imported ? PanelLink.FTB : PanelLink.GOALS;
                        String target = imported ? goal.ftbQuestId : goal.id;
                        // A checkmark the player clicked in the quest book needs no notice, and neither do
                        // the nodes that click opens (GoalTracker drops those unlocks).
                        if (goal.completedByHand())
                            com.minesystem.goals.GoalTracker.noteCompletedByHand(set.id, goal.id);
                        else {
                            boolean needsClaim = needsRewardClaim(goal, state.goals(), next, nextUnclaimed);
                            if (!imported || needsClaim || state.goals().completionPercent(set) >= 100) {
                                CompletionBatch.addGoal(goal.id, goal.title, actor, chapterTitle(set, goal),
                                        panel, target, set.id, needsClaim);
                            }
                        }
                    }
                } else if (!done && wasDone) {
                    state.goals().completed.remove(goal.id);
                }
            }
        }
        if (initialized) for (var choice : received.chosenBranches.entrySet()) {
            if (!previousBranches.containsKey(choice.getKey()))
                GoalAffinityEvidence.branchChosen(state, set, choice.getKey(), choice.getValue());
        }
        for (BaseGoal goal : newlyCompleted) GoalAffinityEvidence.completed(state, set, goal);
        projections.put(set.id, new Projection(state.goals(), Map.copyOf(next), Map.copyOf(nextUnclaimed)));
        reconcileGoalNotices(set, state.goals(), next, nextUnclaimed);
        initialized = true;
        boolean progressChanged = !before.equals(state.goals().toJson().toString());
        if (progressChanged) state.saveWorld();
        if (progressChanged || externalChanged || unclaimedChanged || !previousUnlocked.equals(state.goals().ftbUnlocked)) {
            var mc = Minecraft.getInstance();
            if (mc != null && mc.screen instanceof AisysGoalsScreen screen) screen.refreshProgress();
        }
    }

    /**
     * Retires claim-gated sidebar goal notices once authoritative reward state confirms every
     * reward on that goal has been claimed (or the goal is no longer completed).
     */
    public static int reconcileGoalNotices(GoalSet set, GoalProgress progress,
                                           Map<String, FtbRewardAccess.Status> rewards,
                                           Map<String, Boolean> unclaimedMap) {
        if (set == null || progress == null) return 0;
        return NoticeFeed.retireMatching(item -> {
            if (item == null || item.kind() != NoticeFeed.Kind.GOAL || item.unlockOnly() || !item.needsClaim()) {
                return false;
            }
            BaseGoal goal = matchGoalForNotice(set, item);
            if (goal == null) return false;
            if (!progress.isCompleted(goal.id)) return true;
            return !needsRewardClaim(goal, progress, rewards, unclaimedMap);
        });
    }

    /** Whether a completed goal still requires reward collection before its sidebar notice may retire. */
    static boolean needsRewardClaim(BaseGoal goal, GoalProgress progress,
                                    Map<String, FtbRewardAccess.Status> rewards,
                                    Map<String, Boolean> unclaimedMap) {
        if (goal == null || progress == null || !progress.isCompleted(goal.id)) return false;
        if (externalRewards(goal)) {
            Boolean nativeFlag = unclaimedMap == null ? null : unclaimedMap.get(goal.id);
            if (nativeFlag != null) return nativeFlag;
            java.util.function.Function<Reward, FtbRewardAccess.Status> lookup = reward -> {
                if (reward == null || rewards == null) return FtbRewardAccess.Status.UNKNOWN;
                return rewards.getOrDefault(goal.id + "/" + reward.id, FtbRewardAccess.Status.UNKNOWN);
            };
            return GoalPresentation.unclaimed(goal, progress, lookup, null)
                    || GoalPresentation.syncing(goal, progress, lookup);
        }
        return GoalPresentation.unclaimed(goal, progress, null, null);
    }

    private static BaseGoal matchGoalForNotice(GoalSet set, NoticeFeed.Item item) {
        if (set == null || item == null) return null;
        if (!item.goalSetId().isBlank() && !set.id.equals(item.goalSetId())) return null;
        String target = item.target();
        if (!target.isBlank()) {
            BaseGoal direct = set.node(target);
            if (direct != null) return direct;
        }
        String owner = item.owner();
        if (set.nodes != null) {
            for (BaseGoal goal : set.nodes) {
                if (goal == null) continue;
                if (!target.isBlank() && goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()
                        && target.equalsIgnoreCase(goal.ftbQuestId)) {
                    return goal;
                }
                if (!owner.isBlank() && owner.equals(PanelLink.command(PanelLink.GOALS, goal.id, set.id))) {
                    return goal;
                }
            }
        }
        return null;
    }

    private static String chapterTitle(GoalSet set, BaseGoal goal) {
        if (set == null || goal == null || goal.chapter == null || goal.chapter.isBlank()
                || set.chapters == null) return "";
        for (GoalSet.Chapter chapter : set.chapters) {
            if (chapter != null && goal.chapter.equals(chapter.id)
                    && chapter.title != null && !chapter.title.isBlank()) return chapter.title;
        }
        return "";
    }

    public static void tell(String text) {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) mc.player.sendSystemMessage(Component.literal(CompanionTag.prefix() + text));
    }
}
