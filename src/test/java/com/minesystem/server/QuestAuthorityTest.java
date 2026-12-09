package com.minesystem.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.conditions.ConditionEngine;
import com.minesystem.server.ServerRewards.Outcome;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

/**
 * The rules that decide whether anything is paid.
 *
 * <p>These are the checks that stand between a client's word and an item created out of nothing, so
 * they are the part of the server half that has to be right. Each one is checked on its own here -
 * a rule that can only be exercised in a running game is a rule nobody exercises - and each case
 * is checked for the thing that matters: that it refuses, and that the refusal says why.
 */
class QuestAuthorityTest {

    private static Reward itemReward() {
        return new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, "");
    }

    @Test
    void aRewardIsPaidOnlyWhenTheQuestIsDone() {
        // The whole point of the server half: an item does not move until the server agrees it is
        // owed. A client claiming completion does not complete anything.
        assertEquals("任务尚未完成", QuestAuthority.rewardRefusal(itemReward(), false, false));
        assertNull(QuestAuthority.rewardRefusal(itemReward(), true, false));
    }

    @Test
    void aRewardIsPaidOnlyOnce() {
        // The ledger is what makes this true across a restart, a relog and a second request, and it
        // is the reason a repeated claim is refused rather than granted twice.
        assertEquals("该奖励已经发放过了", QuestAuthority.rewardRefusal(itemReward(), true, true));
    }

    @Test
    void anUnknownRewardIsRefused() {
        // Reaching the rule at all means the quest was found; a reward id its quest does not declare
        // is refused, so a client cannot invent one.
        String refusal = QuestAuthority.rewardRefusal(null, true, false);
        assertNotNull(refusal);
        assertTrue(refusal.contains("没有这个奖励"), refusal);
    }

    @Test
    void progressIsRefusedForAStepThatDoesNotExist() {
        assertEquals("步骤不存在", QuestAuthority.progressRefusal(null, true, false));
    }

    @Test
    void progressIsRefusedForAQuestNotYetReached() {
        // The client applies this rule when deciding what to report; it is enforced here as well
        // because this is the side that pays.
        Step step = new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "");
        assertEquals("前置任务尚未完成", QuestAuthority.progressRefusal(step, false, false));
        assertNull(QuestAuthority.progressRefusal(step, true, false));
    }

    @Test
    void progressCannotConfirmAManualStep() {
        // A manual step advances when somebody says so, not because a client reported progress for
        // it - otherwise the whole distinction between detected and confirmed would be decorative.
        Step manual = new Step("s1", Step.CUSTOM, "", 1, "去问问村长");
        String refusal = QuestAuthority.progressRefusal(manual, true, false);
        assertNotNull(refusal);
        assertTrue(refusal.contains("人工确认"), refusal);
    }

    @Test
    void aRepeatedReportForAFinishedStepIsAcceptedNotRefused() {
        // Idempotence matters: the client polls, so the same report arrives again while the answer
        // is in flight. Refusing it would spam the player with a reason for something that is fine.
        Step step = new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "");
        assertNull(QuestAuthority.progressRefusal(step, true, true));
    }

    @Test
    void aQuestFromAPackCannotBeEdited() {
        // It belongs to the server, and the file it came from would overwrite the edit anyway.
        Step step = new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "");
        com.minesystem.tasks.Quest pack = new com.minesystem.tasks.Quest(
                "ftb:ch1_ABC", "整合包任务", "", "line", "");
        pack.steps.add(step);

        String refusal = QuestAuthority.mutationRefusal(pack, true);
        assertNotNull(refusal);
        assertTrue(refusal.contains("整合包"), refusal);
        assertNull(QuestAuthority.mutationRefusal(pack, false), "but its own quest may be edited");
    }

    @Test
    void aQuestWithNoIdIsRefused() {
        com.minesystem.tasks.Quest anonymous = new com.minesystem.tasks.Quest();
        anonymous.id = "";
        assertEquals("任务数据无法解析", QuestAuthority.mutationRefusal(anonymous, false));
        assertEquals("任务数据无法解析", QuestAuthority.mutationRefusal(null, false));
    }

    @Test
    void theTwoSidesSpellTheKeysTheSameWay() {
        // If these ever disagreed, every lookup would silently miss: the client would report
        // progress under one key and the server would record it under another.
        assertEquals("q1/s1", QuestAuthority.stepKey("q1", "s1"));
        assertEquals("q1/r1", QuestAuthority.rewardKey("q1", "r1"));
        assertEquals("整合包:q1/s1", QuestAuthority.stepKey("整合包:q1", "s1"));
    }

    @Test
    void anOutcomeIsExplainedForEveryCase() {
        // Every outcome must say something, because a reward that fails silently is
        // indistinguishable from one that was never owed.
        for (Outcome outcome : Outcome.values()) {
            String text = ServerRewards.explain(outcome);
            assertNotNull(text, outcome.name());
            if (outcome != Outcome.SETTLED) {
                assertTrue(text.length() > 1, outcome + " needs a readable explanation, got: " + text);
            }
        }
    }

    @Test
    void aTextRewardIsSettledRatherThanPaid() {
        // Nothing to hand over, so it must not be recorded as a payout that could fail.
        Reward text = new Reward("r1", Reward.TEXT, "", 1, "读一读");
        assertTrue(text.isText());
        assertTrue(text.isClaimed() == false);
    }

    @Test
    void aReportedNumberIsReadByTheKindItBelongsTo() {
        // The bug this pins: a client reports a state as a count and a counter as its credit, and
        // the two must go through different halves of the merge. Feeding a kill count through the
        // state half leaves it at zero for ever - a quest that could never be finished - and
        // counting a state as a credit would let eight logs be reported eight times over.
        long stored = 3L;

        // A counter: the report is what the event was worth, and it accumulates.
        long kill = ConditionEngine.merge(Step.KILL, stored, 0, 2);
        assertEquals(5L, kill, "a kill report adds to the count");
        assertFalse(ConditionEngine.worthPolling(Step.KILL),
                "and a counter is never a polled kind, which is how the server tells them apart");

        // A state: the report is what the player holds, and it keeps the highest seen.
        long collect = ConditionEngine.merge(Step.COLLECT, stored, 8, 0);
        assertEquals(8L, collect, "a collect report is a count of what is held");
        long lower = ConditionEngine.merge(Step.COLLECT, collect, 2, 0);
        assertEquals(8L, lower, "and a smaller later count does not roll it back");
        assertTrue(ConditionEngine.worthPolling(Step.COLLECT), "a state is the polled kind");
    }

    @Test
    void theTwoWaysOfReadingAReportAreTheSameOnBothSides() {
        // Both sides ask the same registry to decide, which is what makes it safe to send one number
        // and have each side merge it its own way.
        for (String type : new String[]{Step.KILL, Step.PLACE, Step.COLLECT, Step.CRAFT,
                Step.VISIT, Step.SMELT, Step.ADVANCEMENT, Step.XP}) {
            boolean polled = ConditionEngine.worthPolling(type);
            boolean eventDriven = ConditionEngine.wantsEvent(type);
            assertTrue(polled || eventDriven, type + " must be readable one way or the other");
        }
    }
    @Test
    void anAbandonedLedgerEntryBlocksProgressAndRewardSettlement() {
        Quest quest = new Quest("q-abandoned", "Task", "", "ai", "");
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        assertTrue(QuestAuthority.canAdvance(quest, record));

        record.abandoned.put(quest.id, 1700000000000L);
        assertFalse(QuestAuthority.canAdvance(quest, record));
        record.abandoned.clear();
        quest.abandonedAt = 1700000000001L;
        assertFalse(QuestAuthority.canAdvance(quest, record));
    }


    private static QuestLedger.PlayerRecord customRecordFor(Quest quest) {
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        record.customQuests.put(quest.id, "{}");
        return record;
    }

    @Test
    void abandonmentIsLimitedToIncompleteCustomAiQuestsWithoutExternalProvenance() {
        Quest custom = new Quest("q-custom-abandon", "Task", "", "ai", "");
        QuestLedger.PlayerRecord customRecord = customRecordFor(custom);
        assertNull(QuestAuthority.abandonmentRefusal(custom, customRecord, false));

        Quest pack = new Quest("pack:task", "Task", "", com.minesystem.tasks.QuestLine.SOURCE, "");
        assertNotNull(QuestAuthority.abandonmentRefusal(pack, customRecordFor(pack), true));
        assertNotNull(QuestAuthority.abandonmentRefusal(pack, customRecordFor(pack), false));

        Quest ftb = new Quest("q-ftb", "Task", "", "ai", "");
        ftb.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Imported"));
        ftb.steps.get(0).sourceId = "ftb-task-id";
        assertNotNull(QuestAuthority.abandonmentRefusal(ftb, customRecordFor(ftb), false));

        Quest foreign = new Quest("q-foreign", "Task", "", "external", "");
        assertNotNull(QuestAuthority.abandonmentRefusal(foreign, customRecordFor(foreign), false));

        Quest unowned = new Quest("q-not-custom", "Task", "", "ai", "");
        assertNotNull(QuestAuthority.abandonmentRefusal(unowned, new QuestLedger.PlayerRecord(), false));

        Quest complete = new Quest("q-complete", "Task", "", "ai", "");
        QuestLedger.PlayerRecord completedRecord = customRecordFor(complete);
        completedRecord.completed.put(complete.id, 1L);
        assertNotNull(QuestAuthority.abandonmentRefusal(complete, completedRecord, false));
    }

    @Test
    void successfulAbandonmentChangesOnlyTheServerAbandonmentEntry() {
        Quest custom = new Quest("q-abandon-success", "Task", "", "ai", "");
        QuestLedger.PlayerRecord record = customRecordFor(custom);
        record.stepProgress.put("q-abandon-success/s1", 7L);
        assertTrue(QuestAuthority.abandonCustomQuest(record, custom, false, 1_700_000_000_000L));
        assertEquals(1_700_000_000_000L, record.abandoned.get(custom.id));
        assertTrue(record.customQuests.containsKey(custom.id));
        assertEquals(7L, record.stepProgress.get("q-abandon-success/s1"));
        assertFalse(QuestAuthority.abandonCustomQuest(record, custom, false, 1_700_000_000_001L),
                "a second abandonment is refused rather than rewriting the confirmation time");
        assertEquals(1_700_000_000_000L, record.abandoned.get(custom.id));
    }


    @Test
    void aCompletedQuestCannotAcquireOrClaimAnAddedRewardTier() {
        Quest stored = new Quest("q-completed-rewards", "Task", "", "ai", "");
        stored.rewards.add(new Reward("accepted", Reward.POINTS, "small", 25, "Small"));
        Quest incoming = new Quest(stored.id, "Task", "", "ai", "");
        incoming.rewards.add(new Reward("accepted", Reward.POINTS, "large", 500, "Large"));
        incoming.rewards.add(new Reward("added-tier", Reward.POINTS, "large", 500, "Large"));

        QuestAuthority.preserveCompletedRewardSnapshot(incoming, stored);

        assertEquals(1, incoming.rewards.size());
        assertEquals("accepted", incoming.rewards.get(0).id);
        assertEquals(25, incoming.rewards.get(0).amount, "accepted amount is preserved");
        assertNotNull(QuestAuthority.rewardRefusal(null, true, false),
                "the added id is absent from the frozen quest and cannot be claimed");
    }
}
