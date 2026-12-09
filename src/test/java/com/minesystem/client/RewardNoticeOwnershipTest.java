package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import com.minesystem.net.RewardResultPacket;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Reward;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RewardNoticeOwnershipTest {
    private static Quest quest() {
        Quest quest = new Quest("shared", "Task title", "", "ai", "");
        quest.rewards.add(new Reward("reward", Reward.XP, "", 2, ""));
        return quest;
    }

    private static GoalSet goals(String id, String title, int xp) {
        GoalSet set = new GoalSet();
        set.id = id;
        BaseGoal goal = new BaseGoal();
        goal.id = "shared";
        goal.title = title;
        goal.rewards.add(new Reward("reward", Reward.XP, "", xp, ""));
        set.nodes.add(goal);
        return set;
    }

    @Test void goalPacketWinsOverACollidingTaskAndUsesItsExactSet() {
        var packet = new RewardResultPacket("shared", "reward", false, "Denied", "route-two");
        var line = ClientQuestMirror.rewardNotice(packet, quest(), goals("route-two", "Second goal", 7));
        assertEquals("Second goal", line.name());
        assertEquals("7 XP，Denied", line.detail());
        assertEquals(PanelLink.command(PanelLink.GOALS, "shared", "route-two"), line.command());
    }

    @Test void missingExactDefinitionsNeverBorrowAnotherRoutesTitleOrReward() {
        var packet = new RewardResultPacket("shared", "reward", false, "Denied", "route-two");
        var line = ClientQuestMirror.rewardNotice(packet, quest(), goals("route-one", "Wrong goal", 99));
        assertEquals("shared", line.name());
        assertEquals("reward，Denied", line.detail());
        assertEquals("minesystempanel goals shared route-two", line.command());
    }

    @Test void unqualifiedTaskPacketCannotBeReclassifiedAsAGoal() {
        var packet = new RewardResultPacket("shared", "reward", false, "Denied");
        var line = ClientQuestMirror.rewardNotice(packet, quest(), goals("route-one", "Wrong goal", 99));
        assertEquals("Task title", line.name());
        assertEquals("2 XP，Denied", line.detail());
        assertEquals("minesystempanel quests shared", line.command());
        assertEquals("minesystempanel quests shared", ClientQuestMirror.rewardNotice(packet, null, null).command());
    }

    @Test void mappedGoalRewardNoticeTargetsNativeFtbQuest() {
        GoalSet set = goals("route-two", "Second goal", 7);
        set.nodes.get(0).ftbQuestId = "A1B2";
        var packet = new RewardResultPacket("shared", "reward", false, "Denied", "route-two");

        var line = ClientQuestMirror.rewardNotice(packet, null, set);

        assertEquals("minesystempanel ftb A1B2", line.command());
        assertEquals("Second goal", line.name());
    }
}
