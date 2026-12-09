package com.minesystem.client.ui;

import com.minesystem.goals.*;
import com.minesystem.tasks.Reward;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class GoalsTabDefaultsTest {
    @AfterEach void reset() {
        com.minesystem.client.ClientGoalMirror.reset();
        AisysGoalsUi.selectChapter(null);
        AisysGoalsUi.focusNode(null);
        AisysGoalsUi.resetDefaultTab();
    }

    private GoalPresentation.Tab effective(GoalSet set, GoalProgress progress) throws Exception {
        var method = AisysGoalsUi.class.getDeclaredMethod("effectiveTab", GoalSet.class, GoalProgress.class);
        method.setAccessible(true);
        return (GoalPresentation.Tab) method.invoke(null, set, progress);
    }

    @Test void sourceOrChapterSelectionDefaultsToIncompleteAndExplicitTabsRemainAvailable() throws Exception {
        GoalSet set = new GoalSet(); set.id = "test";
        set.chapters.add(new GoalSet.Chapter("a", "A", 0));
        set.chapters.add(new GoalSet.Chapter("b", "B", 1));
        BaseGoal reward = new BaseGoal(); reward.id = "reward"; reward.chapter = "a";
        reward.rewards.add(new Reward("stone", Reward.ITEM, "minecraft:stone", 1, ""));
        BaseGoal todo = new BaseGoal(); todo.id = "todo"; todo.chapter = "b";
        set.nodes.add(reward); set.nodes.add(todo);
        GoalProgress progress = new GoalProgress("test"); progress.complete("reward");
        AisysGoalsUi.selectChapter("a"); AisysGoalsUi.resetDefaultTab();
        assertEquals(GoalPresentation.Tab.INCOMPLETE, effective(set, progress));
        AisysGoalsUi.selectChapter("b"); AisysGoalsUi.resetDefaultTab();
        assertFalse(AisysGoalsUi.hasGoalsInTab(set, progress, GoalPresentation.Tab.UNCLAIMED));
        assertEquals(GoalPresentation.Tab.INCOMPLETE, effective(set, progress));
        AisysGoalsUi.selectTab(GoalPresentation.Tab.UNCLAIMED);
        assertEquals(GoalPresentation.Tab.UNCLAIMED, effective(set, progress));
        AisysGoalsUi.selectChapter("a"); AisysGoalsUi.resetDefaultTab();
        assertEquals(GoalPresentation.Tab.INCOMPLETE, effective(set, progress));
    }

    @Test void shippedTabTranslationsExistInBothLanguages() throws Exception {
        for (String locale : new String[]{"zh_cn", "en_us"}) {
            try (var stream = getClass().getResourceAsStream("/assets/minesystem/lang/" + locale + ".json")) {
                assertNotNull(stream);
                var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String key : new String[]{
                        "minesystem.goals.tab.unclaimed",
                        "minesystem.goals.tab.incomplete",
                        "minesystem.goals.tab.completed",
                        "minesystem.goals.jumpRecent",
                        "minesystem.goals.jumpUnclaimed",
                        "minesystem.goals.jumpUnclaimed.tip",
                        "minesystem.goals.jumpUnclaimed.tipChapter",
                        "minesystem.goals.state.unclaimedChapter",
                        "minesystem.goals.chapterUnclaimed",
                        "minesystem.hud.notice.hint.goalClaimChapter",
                        "minesystem.hud.notice.hint.goalChapter",
                        "minesystem.hud.notice.hint.ftbClaimChapter",
                        "minesystem.hud.notice.hint.ftbChapter"
                }) {
                    assertTrue(json.has(key), locale + ": " + key);
                    assertFalse(json.get(key).getAsString().isBlank());
                }
                if (locale.equals("zh_cn")) {
                    assertEquals("未领取", json.get("minesystem.goals.tab.unclaimed").getAsString());
                    assertEquals("未完成", json.get("minesystem.goals.tab.incomplete").getAsString());
                    assertEquals("已完成", json.get("minesystem.goals.tab.completed").getAsString());
                    assertEquals("最近完成", json.get("minesystem.goals.jumpRecent").getAsString());
                    assertEquals("未领取奖励", json.get("minesystem.goals.jumpUnclaimed").getAsString());
                }
            }
        }
    }

    @Test void jumpToLatestCompletedFocusesRecentGoalChapterAndTab() {
        GoalSet set = new GoalSet();
        set.id = "pack_line";
        set.chapters.add(new GoalSet.Chapter("ch1", "第一章", 0));
        set.chapters.add(new GoalSet.Chapter("ch2", "第二章", 1));
        BaseGoal g1 = new BaseGoal(); g1.id = "g1"; g1.title = "木材"; g1.chapter = "ch1";
        BaseGoal g2 = new BaseGoal(); g2.id = "g2"; g2.title = "矿物锭"; g2.chapter = "ch2";
        g2.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, ""));
        BaseGoal g3 = new BaseGoal(); g3.id = "g3"; g3.title = "风车"; g3.chapter = "ch2";
        BaseGoal g4 = new BaseGoal(); g4.id = "g4"; g4.title = "水车"; g4.chapter = "ch1";
        g4.rewards.add(new Reward("r2", Reward.ITEM, "minecraft:copper_ingot", 2, ""));
        set.nodes.addAll(java.util.List.of(g1, g2, g3, g4));

        GoalProgress progress = new GoalProgress("pack_line");
        assertFalse(AisysGoalsUi.jumpToLatestCompleted(set, progress), "nothing completed yet");

        progress.complete("g1");
        progress.complete("g2");
        assertTrue(AisysGoalsUi.jumpToLatestCompleted(set, progress));
        assertEquals("ch2", AisysGoalsUi.selectedChapter());
        assertEquals(GoalPresentation.Tab.UNCLAIMED, AisysGoalsUi.selectedTab());
        assertEquals("g2", AisysGoalsUi.focusedNodeId());

        // Completed & unclaimed goals ALWAYS take priority over an already-claimed/rewardless live completion.
        progress.complete("g3");
        com.minesystem.client.ClientGoalMirror.noteLatestCompleted("pack_line", "g3");
        assertTrue(AisysGoalsUi.jumpToLatestCompleted(set, progress));
        assertEquals("ch2", AisysGoalsUi.selectedChapter());
        assertEquals(GoalPresentation.Tab.UNCLAIMED, AisysGoalsUi.selectedTab());
        assertEquals("g2", AisysGoalsUi.focusedNodeId());

        // When a newly completed live goal itself has unclaimed rewards, it wins over older unclaimed goals.
        progress.complete("g4");
        com.minesystem.client.ClientGoalMirror.noteLatestCompleted("pack_line", "g4");
        assertTrue(AisysGoalsUi.jumpToLatestCompleted(set, progress));
        assertEquals("ch1", AisysGoalsUi.selectedChapter());
        assertEquals(GoalPresentation.Tab.UNCLAIMED, AisysGoalsUi.selectedTab());
        assertEquals("g4", AisysGoalsUi.focusedNodeId());

        // Once every unclaimed goal is claimed, jump falls back to the latest completed goal (g3).
        progress.markRewardClaimed("g2", "r1");
        progress.markRewardClaimed("g4", "r2");
        com.minesystem.client.ClientGoalMirror.noteLatestCompleted("pack_line", "g3");
        assertTrue(AisysGoalsUi.jumpToLatestCompleted(set, progress));
        assertEquals("ch2", AisysGoalsUi.selectedChapter());
        assertEquals(GoalPresentation.Tab.COMPLETED, AisysGoalsUi.selectedTab());
        assertEquals("g3", AisysGoalsUi.focusedNodeId());
    }

    @Test void chapterCountTextHighlightsUnclaimedRewards() {
        assertEquals("2/5", AisysGoalsUi.chapterCountText(2, 5, 0));
        String withUnclaimed = AisysGoalsUi.chapterCountText(2, 5, 3);
        assertTrue(withUnclaimed.contains("2/5") || withUnclaimed.contains("chapterUnclaimed"), withUnclaimed);
        assertNotEquals("2/5", withUnclaimed, "chapters with unclaimed rewards must surface their unclaimed count");
    }
}
