package com.minesystem.goals;

import com.minesystem.affinity.Affinity;
import com.minesystem.client.CompletionBatch;
import com.minesystem.chat.Notices;
import com.minesystem.chat.PanelLink;
import com.minesystem.conditions.ConditionEngine;
import com.minesystem.conditions.Targets;
import com.minesystem.journal.JournalEntry;
import com.minesystem.journal.JournalHooks;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides when goal nodes are satisfied and advances the roadmap.
 *
 * <p>Only objective conditions advance on their own. A {@code manual} node waits for an
 * explicit confirmation, because guessing would let the roadmap drift away from what the
 * player actually did.
 *
 * <p>The checking itself is not done here: it is handed to the condition engine, which
 * knows how each kind of condition is detected and how its progress is allowed to move (see
 * {@code ConditionEngine.merge}). What is left here is the part that belongs to the roadmap
 * - which nodes may be checked at all, where progress is stored, and what completing a node
 * means. That split is what lets quest steps be checked by the same rules without a second
 * implementation of them.
 *
 * <p>Two entry points, mirroring the two ways a condition can be learned: {@link #poll} on a
 * timer for states and facts, {@link #onGameplayEvent} for counts.
 */
@OnlyIn(Dist.CLIENT)
public final class GoalTracker {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Above this many fresh nodes in one pass, the count is announced instead of the list. */
    private static final int UNLOCK_ANNOUNCE_LIMIT = 3;

    /**
     * The available set the player was last told about, and the roadmap it belonged to.
     *
     * <p>Held in memory rather than written to the save. A notice describes a change, and a change
     * only means anything within one session: persisted, the first poll after a restart would
     * compare against the set from last time and stay silent - which is right - but a stale set on
     * disk would then decide what the player hears today.
     */
    private static String announcedSetId;
    private static Set<String> announcedAvailable;

    /** How long a hand-completed node counts as the cause of the unlocks that follow it. */
    static final long HAND_UNLOCK_WINDOW_MS = 10_000L;

    /**
     * Nodes the player just completed by clicking a checkmark in the FTB quest book, keyed "set/node", with
     * when that was seen. Their completion raises no notice (see {@link BaseGoal#completedByHand}), and the
     * nodes that click opened are not news either: with no completion notice to ride on, the unlock used to
     * stand alone in the dock as a bare goal notice the player had not asked for.
     */
    private static final java.util.Map<String, Long> handCompleted = new java.util.HashMap<>();

    private GoalTracker() {
    }

    /**
     * Checks every available node and completes those satisfied.
     *
     * @return node ids completed during this pass
     */
    public static List<String> poll(CompanionState state) {
        List<String> completed = new ArrayList<>();
        if (state == null || state.goals() == null) return completed;

        GoalSet set = GoalRegistry.get(state.goals().goalSetId);
        if (set == null) return completed;

        // The chosen set must be recorded so progress stays stable across sessions.
        if (state.goals().goalSetId == null || state.goals().goalSetId.isBlank()) {
            state.goals().goalSetId = set.id;
        }

        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        if (player == null) return completed;
        com.minesystem.client.ClientGoalMirror.poll(state, set);

        ConditionEngine.beginPass();
        for (BaseGoal goal : state.goals().available(set)) {
            if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) continue;
            // Every condition of the node, not just one: a node may need several and they are all
            // required. Polling only the first would leave the rest at zero for ever.
            for (BaseGoal.Completion condition : goal.conditions()) {
                if (!condition.isObjective()) continue;
                // Counts cannot be observed - only credited by their own events. Polling them
                // would be a pure cost, and would never change the number anyway.
                if (!ConditionEngine.worthPolling(condition.type)) continue;
                long observed = ConditionEngine.observed(condition.type, condition.target, player);
                apply(state, set, goal, condition, observed, 0, completed);
            }
        }
        // Diffed after the check loop rather than during it, so a node unlocked by a completion
        // this same pass is part of one comparison rather than of a stale snapshot taken earlier.
        announceNewlyAvailable(state, set);
        return completed;
    }

    /**
     * Announces the nodes that have become available since the previous pass.
     *
     * <p>Compared per goal set, and the first comparison after entering a world - or after the
     * roadmap is switched - is the baseline: {@link PanelLink#newlyAvailable} yields nothing for
     * a set it has not seen, so the dozens of nodes an imported pack starts with are not read out
     * as news.
     *
     * <p>Up to {@link #UNLOCK_ANNOUNCE_LIMIT} nodes are named, and a larger fan is summarised by
     * its count. Completing one node can open several, and a block of a dozen lines is how a
     * notification channel gets switched off; the count still says there is something to see.
     */
    private static void announceNewlyAvailable(CompanionState state, GoalSet set) {
        List<String> current = new ArrayList<>();
        for (BaseGoal goal : state.goals().available(set)) {
            if (goal.id != null && !goal.id.isBlank()) current.add(goal.id);
        }
        // An unfamiliar set has no history to compare against, and null says exactly that.
        Set<String> seen = set.id.equals(announcedSetId) ? announcedAvailable : null;
        List<String> fresh = PanelLink.newlyAvailable(seen, current);

        // Recorded before announcing, so a node is only ever reported once even if sending fails.
        announcedSetId = set.id;
        announcedAvailable = new HashSet<>(current);
        fresh = withoutHandUnlocks(set, fresh, recentHandCompletions(set.id, System.currentTimeMillis()));
        if (fresh.isEmpty()) return;

        // The HUD notice dock folds unlocks into the goal completion that caused them; the chat bar is the
        // fallback when it is not on screen.
        BaseGoal only = fresh.size() == 1 ? set.node(fresh.get(0)) : null;
        if (com.minesystem.client.NoticeFeed.unlocked(fresh.size(),
                only == null ? fresh.get(0) : only.title, PanelLink.GOALS, fresh.get(0), set.id)
                && !com.minesystem.client.NoticeFeed.alsoChat()) return;

        if (fresh.size() > UNLOCK_ANNOUNCE_LIMIT) {
            Notices.send(Notices.goalUnlockedSummary(fresh.size()));
            return;
        }
        for (String id : fresh) {
            BaseGoal goal = set.node(id);
            Notices.send(Notices.goalUnlocked(set.id, id, goal == null ? id : goal.title));
        }
    }

    /** Records a node completed by a quest-book checkmark, so the unlocks it causes stay quiet as well. */
    public static void noteCompletedByHand(String setId, String goalId) {
        noteCompletedByHand(setId, goalId, System.currentTimeMillis());
    }

    static void noteCompletedByHand(String setId, String goalId, long now) {
        if (setId == null || goalId == null || goalId.isBlank()) return;
        synchronized (handCompleted) {
            handCompleted.put(setId + "/" + goalId, now);
        }
    }

    /** Hand-completed node ids of the set still inside the window; older entries are dropped. */
    static Set<String> recentHandCompletions(String setId, long now) {
        Set<String> out = new HashSet<>();
        String prefix = (setId == null ? "" : setId) + "/";
        synchronized (handCompleted) {
            handCompleted.values().removeIf(at -> now - at > HAND_UNLOCK_WINDOW_MS || at > now);
            for (String key : handCompleted.keySet())
                if (key.startsWith(prefix)) out.add(key.substring(prefix.length()));
        }
        return out;
    }

    static void clearHandCompletions() {
        synchronized (handCompleted) {
            handCompleted.clear();
        }
    }

    /**
     * Drops the fresh nodes a quest-book click opened: those requiring a node the player just completed by
     * hand. A node opened by anything else - an observed objective, a server-confirmed completion - is kept.
     */
    static List<String> withoutHandUnlocks(GoalSet set, List<String> fresh, Set<String> handDone) {
        if (fresh == null || fresh.isEmpty() || handDone == null || handDone.isEmpty() || set == null)
            return fresh;
        List<String> kept = new ArrayList<>();
        for (String id : fresh) {
            BaseGoal goal = set.node(id);
            boolean openedByHand = false;
            if (goal != null && goal.requires != null)
                for (String requirement : goal.requires)
                    if (handDone.contains(requirement)) { openedByHand = true; break; }
            if (!openedByHand) kept.add(id);
        }
        return kept;
    }

    /**
     * Credits a gameplay event against every node that could be waiting for it.
     *
     * <p>Called from the same Forge hook the journal uses, so nothing that happens in the
     * world reaches the roadmap by a second route.
     *
     * @return node ids completed by this event
     */
    public static List<String> onGameplayEvent(Object event) {
        List<String> completed = new ArrayList<>();
        if (event == null) return completed;

        CompanionState state = com.minesystem.AisysMod.companion() == null
                ? null : com.minesystem.AisysMod.companion().state();
        if (state == null || state.goals() == null) return completed;

        GoalSet set = GoalRegistry.get(state.goals().goalSetId);
        if (set == null) return completed;

        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft == null ? null : minecraft.player;
        if (player == null) return completed;

        ConditionEngine.beginPass();
        for (BaseGoal goal : state.goals().available(set)) {
            if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) continue;
            for (BaseGoal.Completion condition : goal.conditions()) {
                if (!condition.isObjective()) continue;
                if (!ConditionEngine.wantsEvent(condition.type)) continue;
                long credited = ConditionEngine.credited(condition.type, condition.target, event, player);
                if (credited <= 0) continue;
                apply(state, set, goal, condition, 0, credited, completed);
            }
        }
        return completed;
    }

    /**
     * Records progress for one node and completes it when the condition is met.
     *
     * <p>Whole-node replacement: a node is atomic, so there is nothing to cascade within it.
     * The cascade that matters - a completion unlocking the next nodes - falls out of
     * {@code available()}, which the next pass re-evaluates.
     *
     * @return true when the node was completed by this call
     */
    private static boolean apply(CompanionState state, GoalSet set, BaseGoal goal,
                                 BaseGoal.Completion condition,
                                 long observed, long credited, List<String> completed) {
        if (credited > 0 && com.minesystem.client.ClientQuestAuthority.canReachServer()) return false;
        long stored = state.goals().progressOf(goal.id, condition);
        long next = ConditionEngine.merge(condition.type, stored, observed, credited);
        if (next != stored) {
            state.goals().setProgress(goal.id, condition, next);
            // Persisted with every change: a crash mid-session must not lose a kill count,
            // which - unlike an inventory count - cannot be recomputed from the world.
            state.saveWorld();
        }
        if (com.minesystem.client.ClientQuestAuthority.canReachServer()) {
            if (next > 0) com.minesystem.client.ClientGoalMirror.send(set.id, goal.id,
                    "progress", condition.key(), next);
            return false;
        }
        // The node completes only when EVERY condition is met, which is what the pack's quest meant
        // when it listed several tasks. Asked through one shared method so the tracker and the
        // interface cannot disagree about whether a partially-done node is done - and so a node
        // holding a manual condition cannot complete on observation alone.
        if (!state.goals().conditionsMet(goal.id, goal)) return false;
        complete(state, set, goal, completed);
        return true;
    }

    /** Marks a node done (used by the objective path and by explicit confirmation). */
    /** Marks a node done; only the thread that wins the atomic transition emits side effects. */
    public static void complete(CompanionState state, GoalSet set, BaseGoal goal, List<String> sink) {
        if (state == null || goal == null || state.goals() == null) return;
        if (!state.goals().completeIfFirst(goal.id)) return;

        // Taking a branch route settles that group.
        if (goal.branch != null && !goal.branch.isBlank()) {
            state.goals().chooseBranch(goal.branch, goal.id);
        }
        state.saveWorld();

        if (sink != null) sink.add(goal.id);
        LOGGER.info("[minesystem] goal completed: {} ({})", goal.id, goal.title);

        if (state.journal() != null) {
            state.journal().recordOnce(JournalEntry.GOAL_DONE, goal.id, goal.title);
        }
        GoalAffinityEvidence.completed(state, set, goal);

        grantRewards(state, goal);
        if (!goal.completedByHand()) {
            boolean needsClaim = GoalPresentation.unclaimed(goal, state.goals(), null);
            CompletionBatch.addGoal(goal.id, goal.title, "未记录", chapterTitle(set, goal),
                    PanelLink.GOALS, goal.id, set.id, needsClaim);
        }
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

    /**
     * Hands over a node's rewards, and remembers which were actually given.
     *
     * <p>Called from the completion, which happens once per save, so this runs once too. A
     * reward that cannot be delivered yet stays unclaimed rather than being dropped: the node
     * is done whether or not the player had the permission to be paid for it.
     *
     * @return outcomes per reward id
     */
    public static java.util.Map<String, com.minesystem.tasks.RewardGrant.Outcome> grantRewards(
            CompanionState state, BaseGoal goal) {
        java.util.Map<String, com.minesystem.tasks.RewardGrant.Outcome> outcomes =
                new java.util.LinkedHashMap<>();
        if (state == null || goal == null || goal.rewards == null) return outcomes;
        synchronized (state.goals()) {
            for (com.minesystem.tasks.Reward reward : goal.rewards) {
                if (state.goals().isRewardClaimed(goal.id, reward.id)) {
                    outcomes.put(reward.id, com.minesystem.tasks.RewardGrant.Outcome.SETTLED);
                    continue;
                }
                if (!com.minesystem.client.ClientQuestAuthority.canReachServer()) {
                    outcomes.put(reward.id, com.minesystem.tasks.RewardGrant.Outcome.NO_SERVER);
                    continue;
                }
                if (!com.minesystem.client.ClientGoalMirror.externalRewards(goal))
                    com.minesystem.client.ClientGoalMirror.send(state.goals().goalSetId,
                            goal.id, "claim", reward.id, 0);
                outcomes.put(reward.id, com.minesystem.tasks.RewardGrant.Outcome.PENDING);
            }
        }
        state.saveWorld();
        return outcomes;
    }

    /** Grants the rewards of a finished node that are still waiting. */
    public static java.util.Map<String, com.minesystem.tasks.RewardGrant.Outcome> claimPendingRewards(
            CompanionState state, String nodeId) {
        if (state == null) return java.util.Map.of();
        GoalSet set = GoalRegistry.get(state.goals().goalSetId);
        BaseGoal goal = set == null ? null : set.node(nodeId);
        if (goal == null || !state.goals().isCompleted(nodeId)) return java.util.Map.of();
        return grantRewards(state, goal);
    }

    /** Confirms a manual node, which is the only way those can advance. */
    public static boolean confirmManual(CompanionState state, String nodeId) {
        if (state == null) return false;
        GoalSet set = GoalRegistry.get(state.goals().goalSetId);
        if (set == null) return false;

        BaseGoal goal = set.node(nodeId);
        if (goal == null) return false;
        if (state.goals().isCompleted(nodeId)) return false;
        if (!state.goals().available(set).contains(goal)) return false;

        if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) return false;
        if (com.minesystem.client.ClientQuestAuthority.canReachServer()) {
            boolean sent = false;
            for (var condition : goal.conditions()) if (condition.isManual()) {
                com.minesystem.client.ClientGoalMirror.send(set.id, goal.id,
                        "confirm", condition.key(), condition.conditionAmount());
                sent = true;
            }
            return sent;
        }
        // A node is confirmable when at least one of its conditions needs confirming; the manual
        // ones are marked done here and the node completes if that was the last thing outstanding.
        boolean anyManual = false;
        for (BaseGoal.Completion condition : goal.conditions()) {
            if (!condition.isObjective()) {
                // Recorded as met rather than completed outright: the node may also have conditions
                // this confirmation says nothing about.
                state.goals().setProgress(nodeId, condition, condition.conditionAmount());
                anyManual = true;
            }
        }
        if (!anyManual) return false;
        state.saveWorld();

        if (!state.goals().conditionsMet(nodeId, goal)) {
            // Other conditions are still outstanding; the confirmation is recorded and the node
            // stays open, which is the honest state.
            return true;
        }
        complete(state, set, goal, new ArrayList<>());
        return true;
    }

    /** A short progress line for a node, e.g. "32/64 圆石". Empty for manual nodes. */
    public static String progressLine(CompanionState state, BaseGoal goal) {
        if (state == null || goal == null || !goal.hasObjectiveCondition()) return "";
        List<String> parts = new ArrayList<>();
        for (BaseGoal.Completion condition : goal.conditions()) {
            if (!condition.isObjective()) continue;
            long progress = state.goals().progressOf(goal.id, condition);
            int amount = condition.conditionAmount();
            // Several conditions are listed rather than summarised: "2/3" over a node that needs
            // two different things would not say which of them is short.
            parts.add(Math.min(progress, amount) + "/" + amount + " "
                    + Targets.describe(condition.target));
        }
        return String.join("，", parts);
    }

    /** Ids of the nodes currently open, for tool and UI use. */
    public static List<String> availableIds(CompanionState state) {
        List<String> ids = new ArrayList<>();
        if (state == null) return ids;
        GoalSet set = GoalRegistry.get(state.goals().goalSetId);
        if (set == null) return ids;
        for (BaseGoal goal : state.goals().available(set)) ids.add(goal.id);
        return ids;
    }

    /** Convenience for tools: does this node id exist and is it open right now? */
    public static boolean isAvailable(CompanionState state, String nodeId) {
        return availableIds(state).contains(nodeId);
    }

    public static JsonObject nodeJson(BaseGoal goal) {
        return goal == null ? new JsonObject() : goal.toJson();
    }
}