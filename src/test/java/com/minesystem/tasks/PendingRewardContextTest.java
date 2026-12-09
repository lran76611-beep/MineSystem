package com.minesystem.tasks;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PendingRewardContextTest {
    private static Quest completed(String title) {
        Quest quest = new Quest("internal-secret", title, "", "ai", "");
        Step step = new Step();
        step.status = Step.DONE;
        quest.steps.add(step);
        quest.doneAt = 1;
        quest.rewards.add(new Reward("r", Reward.XP, "", 5, ""));
        return quest;
    }

    @Test void requiresCurrentServerSnapshotAndCompletion() {
        Quest quest = completed("采矿");
        assertEquals("", PendingRewardContext.describe(List.of(quest), false));
        quest.doneAt = 0;
        assertEquals("", PendingRewardContext.describe(List.of(quest), true));
        quest.doneAt = 1;
        quest.steps.get(0).status = Step.PENDING;
        assertEquals("", PendingRewardContext.describe(List.of(quest), true));
    }

    @Test void paymentAndTextOnlyRewardsDisappear() {
        Quest quest = completed("采矿");
        assertTrue(PendingRewardContext.describe(List.of(quest), true).contains("采矿"));
        quest.rewards.get(0).claimedAt = 10;
        assertEquals("", PendingRewardContext.describe(List.of(quest), true));
        quest.rewards.get(0).claimedAt = 0;
        quest.rewards.get(0).type = Reward.TEXT;
        assertEquals("", PendingRewardContext.describe(List.of(quest), true));
    }

    @Test void boundedNamedSummaryDoesNotExposeIdsOrMultilineTitles() {
        List<Quest> quests = new ArrayList<>();
        for (int i = 0; i < 20; i++) quests.add(completed("标题\n" + "长".repeat(500)));
        String result = PendingRewardContext.describe(quests, true);
        assertEquals(5, result.lines().filter(line -> line.startsWith("- ")).count());
        assertTrue(result.contains("另有 15 项"));
        assertFalse(result.contains("internal-secret"));
        assertFalse(result.contains("标题\n"));
        assertTrue(result.length() < 1000);
    }
}
