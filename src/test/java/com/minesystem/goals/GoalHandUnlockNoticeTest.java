package com.minesystem.goals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * User report 2026-11-14: checking the first CTNH quest (a single FTB checkmark) in the quest book left a bare
 * goal notice in the HUD dock. The completion itself was already silent; the notice was the unlock of the next
 * quest, which had no completion notice to ride on.
 */
class GoalHandUnlockNoticeTest {

    @AfterEach
    void clear() {
        GoalTracker.clearHandCompletions();
    }

    private static BaseGoal node(String id, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        for (String required : requires) goal.requires.add(required);
        return goal;
    }

    private static GoalSet setOf(BaseGoal... nodes) {
        GoalSet set = new GoalSet();
        set.id = "ftb";
        for (BaseGoal goal : nodes) set.nodes.add(goal);
        return set;
    }

    @Test
    void unlocksOpenedByAQuestBookCheckmarkAreNotAnnounced() {
        GoalSet set = setOf(node("start"), node("next", "start"), node("other", "elsewhere"),
                node("joint", "elsewhere", "start"));
        GoalTracker.noteCompletedByHand("ftb", "start", 1_000L);
        Set<String> hand = GoalTracker.recentHandCompletions("ftb", 2_000L);
        assertEquals(Set.of("start"), hand);
        assertEquals(List.of("other"),
                GoalTracker.withoutHandUnlocks(set, List.of("next", "other", "joint"), hand),
                "only nodes the click opened are dropped; an unrelated unlock is still news");
    }

    @Test
    void handCompletionsExpireAndStayWithinTheirSet() {
        GoalTracker.noteCompletedByHand("ftb", "start", 1_000L);
        assertTrue(GoalTracker.recentHandCompletions("other", 1_500L).isEmpty(), "scoped to its own set");
        assertTrue(GoalTracker.recentHandCompletions("ftb", 1_000L + GoalTracker.HAND_UNLOCK_WINDOW_MS + 1).isEmpty(),
                "a later, unrelated unlock is not silenced by an old click");
        GoalSet set = setOf(node("next", "start"));
        assertEquals(List.of("next"), GoalTracker.withoutHandUnlocks(set, List.of("next"), Set.of()),
                "without a recent click the unlock is announced as before");
    }

    @Test
    void theMirrorRecordsHandCompletionsInsteadOfDroppingThemSilently() throws Exception {
        String mirror = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientGoalMirror.java"),
                java.nio.charset.StandardCharsets.UTF_8);
        int guard = mirror.indexOf("if (goal.completedByHand())");
        assertTrue(guard >= 0);
        String branch = mirror.substring(guard, mirror.indexOf("CompletionBatch.addGoal", guard));
        assertTrue(branch.contains("GoalTracker.noteCompletedByHand(set.id, goal.id)"));
        String tracker = Files.readString(Path.of("src/main/java/com/minesystem/goals/GoalTracker.java"),
                java.nio.charset.StandardCharsets.UTF_8);
        String announce = tracker.substring(tracker.indexOf("private static void announceNewlyAvailable"));
        assertTrue(announce.indexOf("withoutHandUnlocks(") < announce.indexOf("NoticeFeed.unlocked("),
                "the filter runs before both the dock and the chat fallback");
    }
}
