package com.minesystem.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.List;

class QuestLifecycleTest {
    @Test
    void abandonedQuestIsNotActiveUnlockedOrRewardable() {
        Quest prerequisite = new Quest("q1", "Quest", "", "ai", "");
        prerequisite.steps.add(new Step("s1", Step.CUSTOM, "", 1, "manual"));
        prerequisite.rewards.add(new Reward("r1", Reward.XP, "", 1, ""));
        assertEquals(1, prerequisite.pendingRewards().size(), "the reward exists before abandonment");
        prerequisite.abandonedAt = 1700000000000L;

        Quest dependent = new Quest("q2", "Dependent", "", "ai", "");
        dependent.requires.add("q1");

        assertEquals(Quest.ABANDONED, prerequisite.status());
        assertFalse(dependent.unlockedBy(List.of(prerequisite, dependent)));
        assertTrue(prerequisite.pendingRewards().isEmpty());
        assertTrue(prerequisite.toText(null).contains("已放弃"));
    }

    @Test
    void anOldQuestWithoutAbandonmentTimestampRemainsActive() {
        Quest legacy = new Quest("q1", "Quest", "", "ai", "");
        legacy.steps.add(new Step("s1", Step.CUSTOM, "", 1, "manual"));
        assertFalse(legacy.isAbandoned());
        assertEquals(Quest.ACTIVE, legacy.status());
    }
}
