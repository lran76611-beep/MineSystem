package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The notice dock's session list and its routing (docs/DESIGN_HUD_NOTICE_DOCK.html). No config is loaded
 * here, so every setting reads its default: dock on, unlocks as their own notices off, chat copy off.
 */
class NoticeFeedTest {
    private final AtomicLong now = new AtomicLong(1_000_000L);

    @BeforeEach void dockOnScreen() {
        NoticeFeed.reset();
        NoticeFeed.clock = now::get;
        NoticeFeed.forceActiveForTests(() -> true);
    }

    @AfterEach void restore() {
        NoticeFeed.reset();
        NoticeFeed.clock = System::currentTimeMillis;
    }

    /** Time passes with the dock still on screen: the HUD keeps beating. */
    private void advance(long ms) {
        now.addAndGet(ms);
        NoticeFeed.heartbeat(true);
    }

    private static String quest(String id) {
        return PanelLink.command(PanelLink.QUESTS, id);
    }

    @Test void withoutTheDockOnScreenEverythingStaysOnTheChatBar() {
        NoticeFeed.reset();
        assertFalse(NoticeFeed.quest("q1", "Stone pick", "", quest("q1"), PanelLink.QUESTS));
        NoticeFeed.forceActiveForTests(() -> true);
        now.addAndGet(NoticeFeed.HEARTBEAT_MS + 1);
        assertFalse(NoticeFeed.hudActive(), "a heartbeat that stopped means the HUD is gone");
        assertTrue(NoticeFeed.items().isEmpty());
    }

    @Test void aCompletionIsAnnouncedOnceAndCarriesItsRewards() {
        assertTrue(NoticeFeed.quest("q1", "Stone pick", "Chapter 1", quest("q1"), PanelLink.QUESTS));
        assertTrue(NoticeFeed.reward(quest("q1"), "Stone pick", "XP x30", false, PanelLink.QUESTS, "q1", ""));
        assertTrue(NoticeFeed.reward(quest("q1"), "Stone pick", "Bread x2", false, PanelLink.QUESTS, "q1", ""));
        List<NoticeFeed.Item> items = NoticeFeed.items();
        assertEquals(1, items.size(), "rewards ride on their quest");
        assertEquals(List.of("XP x30", "Bread x2"), items.get(0).rewards());
        assertEquals(List.of(items.get(0).serial()), NoticeFeed.pollAnnouncements());
        assertTrue(NoticeFeed.pollAnnouncements().isEmpty(), "each notice is handed out once");
    }

    @Test void aLateRewardIsANoticeOfItsOwn() {
        NoticeFeed.quest("q1", "Stone pick", "", quest("q1"), PanelLink.QUESTS);
        advance(NoticeFeed.REWARD_WINDOW_MS + 1);
        NoticeFeed.reward(quest("q1"), "Stone pick", "XP x30", false, PanelLink.QUESTS, "q1", "");
        assertEquals(2, NoticeFeed.items().size());
        assertEquals(List.of("XP x30"), NoticeFeed.items().get(0).rewards());
    }

    @Test void unlocksRideOnARecentGoalOrFallBackToTheChatBar() {
        assertFalse(NoticeFeed.unlocked(2, "", PanelLink.GOALS, "", "line"),
                "no goal to ride on and unlock notices off: the chat bar keeps it");
        String owner = PanelLink.command(PanelLink.GOALS, "g1", "line");
        assertTrue(NoticeFeed.goal("g1", "Iron age", "Chapter 2", owner, PanelLink.GOALS, "g1", "line", false));
        assertTrue(NoticeFeed.unlocked(2, "", PanelLink.GOALS, "", "line"));
        assertEquals(2, NoticeFeed.items().get(0).unlocked());
        assertEquals(1, NoticeFeed.count(NoticeFeed.Kind.GOAL));
    }

    @Test void rewardProblemsComeFirstAndPagesRetireWhatTheyShow() {
        NoticeFeed.quest("q1", "Stone pick", "", quest("q1"), PanelLink.QUESTS);
        advance(1000);
        NoticeFeed.goal("g1", "Iron age", "", "g", PanelLink.GOALS, "g1", "line", true);
        advance(1000);
        assertTrue(NoticeFeed.refused(quest("q2"), "Diamond x3, inventory full", "Mine", PanelLink.QUESTS, "q2", ""));
        List<NoticeFeed.Item> items = NoticeFeed.items();
        assertEquals(NoticeFeed.Kind.WARN, items.get(0).kind());
        assertEquals(NoticeFeed.Kind.GOAL, items.get(1).kind(), "then newest first");
        assertTrue(items.get(1).lineDone());

        long version = NoticeFeed.version();
        NoticeFeed.seenPanel(PanelLink.QUESTS);
        assertTrue(NoticeFeed.version() > version);
        assertEquals(List.of(NoticeFeed.Kind.GOAL), NoticeFeed.items().stream().map(NoticeFeed.Item::kind).toList(),
                "opening the quest board retires quest notices and their reward problems");
        NoticeFeed.clear();
        assertTrue(NoticeFeed.items().isEmpty());
    }

    @Test void theChatPathsAskTheFeedFirst() throws Exception {
        String batch = Files.readString(Path.of("src/main/java/com/minesystem/client/CompletionBatch.java"));
        assertTrue(batch.contains("NoticeFeed.quest(") && batch.contains("NoticeFeed.goal(")
                && batch.contains("!NoticeFeed.alsoChat()"));
        String mirror = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientQuestMirror.java"));
        assertTrue(mirror.contains("NoticeFeed.reward(") && mirror.contains("NoticeFeed.refused("));
        String goals = Files.readString(Path.of("src/main/java/com/minesystem/goals/GoalTracker.java"));
        assertTrue(goals.contains("NoticeFeed.unlocked("));
        String cards = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/Cards.java"));
        assertTrue(cards.contains("NoticeFeed.routesToHud(\"card\")"));
    }

    @Test void unlocksOnlyAttachToTheSameGoalSetAndSeenNoticesAreNotAnnounced() {
        NoticeFeed.goal("g1", "Iron age", "", "owner", PanelLink.GOALS, "g1", "set-a", false);
        long serial = NoticeFeed.items().get(0).serial();
        assertFalse(NoticeFeed.unlocked(1, "", PanelLink.GOALS, "", "set-b"),
                "a nearby unlock for another goal set must not be attributed here");
        assertEquals(0, NoticeFeed.items().get(0).unlocked());
        NoticeFeed.seenPanel(PanelLink.GOALS);
        assertTrue(NoticeFeed.pollAnnouncements().isEmpty(), "retired notices must not leave animation work queued");
        assertNull(NoticeFeed.get(serial));
    }

    @Test void evictedNoticesDoNotLeaveUnboundedAnnouncementWork() {
        for (int i = 0; i <= NoticeFeed.MAX_ITEMS; i++)
            NoticeFeed.quest("q" + i, "Quest " + i, "", "q" + i, PanelLink.QUESTS);
        List<Long> pending = NoticeFeed.pollAnnouncements();
        assertEquals(NoticeFeed.MAX_ITEMS, pending.size());
        assertEquals(NoticeFeed.items().get(NoticeFeed.MAX_ITEMS - 1).serial(), pending.get(0));
    }

    @Test void rewardBeforeQuestSyncMergesIntoASingleNotice() {
        String owner = quest("q-order");
        assertTrue(NoticeFeed.reward(owner, "Flint tools", "20 pts", false, PanelLink.QUESTS, "q-order", ""));
        assertTrue(NoticeFeed.quest("q-order", "Flint tools", "Chapter 1", owner, PanelLink.QUESTS));
        List<NoticeFeed.Item> items = NoticeFeed.items();
        assertEquals(1, items.size(), "reward packet arriving before quest sync must not create two notices");
        assertEquals("Flint tools", items.get(0).title());
        assertEquals("Chapter 1", items.get(0).detail());
        assertEquals(List.of("20 pts"), items.get(0).rewards());
        assertEquals(1, NoticeFeed.pollAnnouncements().size(), "only announced once");
    }

    @Test void rewardBeforeGoalSyncMergesIntoASingleNotice() {
        String owner = PanelLink.command(PanelLink.GOALS, "g-order", "line");
        assertTrue(NoticeFeed.reward(owner, "Cobblestone", "XP x20", true, PanelLink.GOALS, "g-order", "line"));
        assertTrue(NoticeFeed.goal("g-order", "Cobblestone", "Intro", owner, PanelLink.GOALS, "g-order", "line", true));
        List<NoticeFeed.Item> items = NoticeFeed.items();
        assertEquals(1, items.size(), "reward packet arriving before goal sync must not create two notices");
        assertEquals("Intro", items.get(0).detail());
        assertTrue(items.get(0).lineDone());
        assertEquals(List.of("XP x20"), items.get(0).rewards());
        assertEquals(1, NoticeFeed.pollAnnouncements().size());
    }

    @Test void claimGatedGoalNoticesSurviveViewingGoalsAndRetireOnlyWhenAllRewardsAreClaimed() {
        var set = new com.minesystem.goals.GoalSet();
        set.id = "cnh";
        var ftbGoal = new com.minesystem.goals.BaseGoal();
        ftbGoal.id = "g_cobble";
        ftbGoal.title = "圆石 ×16";
        ftbGoal.ftbQuestId = "A1B2C3D4";
        ftbGoal.rewards.add(new com.minesystem.tasks.Reward("r1", com.minesystem.tasks.Reward.ITEM, "minecraft:coal", 4, ""));
        ftbGoal.rewards.add(new com.minesystem.tasks.Reward("r2", com.minesystem.tasks.Reward.ITEM, "minecraft:torch", 8, ""));
        var nativeGoal = new com.minesystem.goals.BaseGoal();
        nativeGoal.id = "g_native";
        nativeGoal.title = "本地目标";
        nativeGoal.rewards.add(new com.minesystem.tasks.Reward("rn", com.minesystem.tasks.Reward.ITEM, "minecraft:bread", 2, ""));
        var rewardlessFtb = new com.minesystem.goals.BaseGoal();
        rewardlessFtb.id = "g_zero";
        rewardlessFtb.title = "无奖里程碑";
        rewardlessFtb.ftbQuestId = "0000FFFF";
        set.nodes.addAll(List.of(ftbGoal, nativeGoal, rewardlessFtb));

        var progress = new com.minesystem.goals.GoalProgress("cnh");
        progress.complete(ftbGoal.id);
        progress.complete(nativeGoal.id);
        progress.complete(rewardlessFtb.id);

        assertTrue(NoticeFeed.goal(ftbGoal.id, ftbGoal.title, "第一章",
                PanelLink.command(PanelLink.GOALS, ftbGoal.id, "cnh"),
                PanelLink.FTB, ftbGoal.ftbQuestId, "cnh", false, true));
        assertTrue(NoticeFeed.goal(nativeGoal.id, nativeGoal.title, "第一章",
                PanelLink.command(PanelLink.GOALS, nativeGoal.id, "cnh"),
                PanelLink.GOALS, nativeGoal.id, "cnh", false, true));
        assertTrue(NoticeFeed.goal(rewardlessFtb.id, rewardlessFtb.title, "第一章",
                PanelLink.command(PanelLink.GOALS, rewardlessFtb.id, "cnh"),
                PanelLink.FTB, rewardlessFtb.ftbQuestId, "cnh", false, false));
        assertEquals(3, NoticeFeed.count(NoticeFeed.Kind.GOAL));

        // Opening the Goals page clears only the informational (needsClaim=false) notice, NOT the two claim-gated ones.
        NoticeFeed.seenPanel(PanelLink.GOALS);
        assertEquals(2, NoticeFeed.count(NoticeFeed.Kind.GOAL));
        assertTrue(NoticeFeed.items().stream().allMatch(NoticeFeed.Item::needsClaim));

        // Partial FTB claim (1 of 2 claimed, native FTB still reports unclaimed=true): notice must stay.
        java.util.Map<String, com.minesystem.compat.ftb.FtbRewardAccess.Status> partial = java.util.Map.of(
                "g_cobble/r1", com.minesystem.compat.ftb.FtbRewardAccess.Status.CLAIMED,
                "g_cobble/r2", com.minesystem.compat.ftb.FtbRewardAccess.Status.READY);
        assertEquals(0, ClientGoalMirror.reconcileGoalNotices(set, progress, partial, java.util.Map.of("g_cobble", true)));
        assertEquals(2, NoticeFeed.count(NoticeFeed.Kind.GOAL));

        // Even if mapped rewards look CLAIMED, native FTB unclaimed=true (e.g. unmapped reward) keeps the notice alive!
        java.util.Map<String, com.minesystem.compat.ftb.FtbRewardAccess.Status> allMappedClaimed = java.util.Map.of(
                "g_cobble/r1", com.minesystem.compat.ftb.FtbRewardAccess.Status.CLAIMED,
                "g_cobble/r2", com.minesystem.compat.ftb.FtbRewardAccess.Status.CLAIMED);
        assertEquals(0, ClientGoalMirror.reconcileGoalNotices(set, progress, allMappedClaimed, java.util.Map.of("g_cobble", true)));
        assertEquals(2, NoticeFeed.count(NoticeFeed.Kind.GOAL));

        // Once FTB confirms ALL native rewards are claimed (unclaimed=false), the FTB notice retires automatically!
        assertEquals(1, ClientGoalMirror.reconcileGoalNotices(set, progress, allMappedClaimed, java.util.Map.of("g_cobble", false)));
        assertEquals(1, NoticeFeed.count(NoticeFeed.Kind.GOAL));
        assertEquals(nativeGoal.id, NoticeFeed.items().get(0).target());

        // Claiming the native reward retires the native goal notice as well.
        progress.markRewardClaimed(nativeGoal.id, "rn");
        assertEquals(1, ClientGoalMirror.reconcileGoalNotices(set, progress, allMappedClaimed, java.util.Map.of("g_cobble", false)));
        assertEquals(0, NoticeFeed.count(NoticeFeed.Kind.GOAL));
    }
}
