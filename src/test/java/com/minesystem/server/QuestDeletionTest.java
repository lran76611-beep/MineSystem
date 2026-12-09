package com.minesystem.server;

import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestLine;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class QuestDeletionTest {
    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final long ABANDONED_AT = 1_700_000_000_000L;

    private static Quest quest(String id) {
        Quest quest = new Quest(id, "Task", "", "ai", "");
        quest.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Manual task"));
        return quest;
    }

    private static QuestLedger.PlayerRecord recordWith(Quest quest) {
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        record.customQuests.put(quest.id, quest.toJson().toString());
        return record;
    }

    @Test
    void activeCompletedForeignPackFtbAndReferencedTasksAreRefused() {
        Quest active = quest("active");
        QuestLedger.PlayerRecord activeRecord = recordWith(active);
        assertTrue(QuestAuthority.deletionRefusal(active, activeRecord, List.of(active), false)
                .contains("先由服务端确认放弃"));

        Quest completed = quest("completed");
        completed.steps.get(0).status = Step.DONE;
        QuestLedger.PlayerRecord completedRecord = recordWith(completed);
        completedRecord.abandoned.put(completed.id, ABANDONED_AT);
        completedRecord.completed.put(completed.id, ABANDONED_AT);
        assertTrue(QuestAuthority.deletionRefusal(completed, completedRecord, List.of(completed), false)
                .contains("已完成"));

        Quest foreign = quest("foreign");
        QuestLedger.PlayerRecord foreignRecord = new QuestLedger.PlayerRecord();
        foreignRecord.abandoned.put(foreign.id, ABANDONED_AT);
        assertNotNull(QuestAuthority.deletionRefusal(foreign, foreignRecord, List.of(foreign), false));

        Quest pack = quest("line:pack");
        pack.source = QuestLine.SOURCE;
        QuestLedger.PlayerRecord packRecord = recordWith(pack);
        packRecord.abandoned.put(pack.id, ABANDONED_AT);
        assertNotNull(QuestAuthority.deletionRefusal(pack, packRecord, List.of(pack), true));

        Quest ftb = quest("ftb-import");
        ftb.steps.get(0).sourceId = "0123abcd";
        QuestLedger.PlayerRecord ftbRecord = recordWith(ftb);
        ftbRecord.abandoned.put(ftb.id, ABANDONED_AT);
        assertTrue(QuestAuthority.deletionRefusal(ftb, ftbRecord, List.of(ftb), false)
                .contains("外部来源"));
        ftb.steps.get(0).sourceId = "";
        ftb.rewards.add(new Reward("r1", Reward.XP, "", 1, ""));
        ftb.rewards.get(0).sourceId = "reward-source";
        assertTrue(QuestAuthority.deletionRefusal(ftb, ftbRecord, List.of(ftb), false)
                .contains("外部来源"));

        Quest target = quest("prereq");
        QuestLedger.PlayerRecord targetRecord = recordWith(target);
        targetRecord.abandoned.put(target.id, ABANDONED_AT);
        Quest dependent = quest("dependent");
        dependent.requires.add(target.id);
        dependent.abandonedAt = ABANDONED_AT;
        assertTrue(QuestAuthority.deletionRefusal(target, targetRecord, List.of(target, dependent), false)
                .contains("仍以前置任务引用"), "even abandoned dependents reserve their prerequisite id");
    }

    @Test
    void confirmedAbandonedCustomDeletionArchivesOnlyDefinitionAndPreservesLedgerHistory() {
        Quest quest = quest("custom-old");
        QuestLedger.PlayerRecord record = recordWith(quest);
        record.abandoned.put(quest.id, ABANDONED_AT);
        record.stepProgress.put(QuestAuthority.stepKey(quest.id, "s1"), 7L);
        record.completed.put(QuestAuthority.stepKey(quest.id, "s1"), ABANDONED_AT + 1L);
        record.paidRewards.put(QuestAuthority.rewardKey(quest.id, "r1"), ABANDONED_AT + 2L);

        assertNull(QuestAuthority.deletionRefusal(quest, record, List.of(quest), false));
        assertTrue(QuestAuthority.archiveAbandonedCustomQuest(record, quest, List.of(quest), false,
                ABANDONED_AT + 3L));

        assertFalse(record.customQuests.containsKey(quest.id));
        assertEquals(quest.id, new com.google.gson.Gson().fromJson(
                record.archivedQuestDefinitions.get(quest.id), Quest.class).id);
        assertEquals(ABANDONED_AT + 3L, record.archivedQuestDeletedAt.get(quest.id));
        assertEquals(7L, record.stepProgress.get(QuestAuthority.stepKey(quest.id, "s1")));
        assertEquals(ABANDONED_AT + 1L, record.completed.get(QuestAuthority.stepKey(quest.id, "s1")));
        assertEquals(ABANDONED_AT + 2L, record.paidRewards.get(QuestAuthority.rewardKey(quest.id, "r1")));
        assertEquals(ABANDONED_AT, record.abandoned.get(quest.id));

        var archivedDefinitions = new java.util.LinkedHashMap<>(record.archivedQuestDefinitions);
        var archivedTimes = new java.util.LinkedHashMap<>(record.archivedQuestDeletedAt);
        var progress = new java.util.LinkedHashMap<>(record.stepProgress);
        var completed = new java.util.LinkedHashMap<>(record.completed);
        var paid = new java.util.LinkedHashMap<>(record.paidRewards);
        var abandoned = new java.util.LinkedHashMap<>(record.abandoned);
        assertFalse(QuestAuthority.archiveAbandonedCustomQuest(record, quest, List.of(), false,
                ABANDONED_AT + 9L), "repeated deletion cannot mutate an already archived record");
        assertEquals(archivedDefinitions, record.archivedQuestDefinitions);
        assertEquals(archivedTimes, record.archivedQuestDeletedAt);
        assertEquals(progress, record.stepProgress);
        assertEquals(completed, record.completed);
        assertEquals(paid, record.paidRewards);
        assertEquals(abandoned, record.abandoned);
    }

    @Test
    void archivedIdsStayReservedWithoutAnAbandonmentEntryAndNewIdsRemainAvailable() {
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        record.archivedQuestDefinitions.put("q-archived", "{\"id\":\"q-archived\"}");
        assertTrue(QuestAuthority.archivedIdRefusal(record, "q-archived").contains("永久归档"));
        assertNull(QuestAuthority.archivedIdRefusal(record, "q-new"));
        assertNull(record.abandoned.get("q-archived"), "archive reservation is independent of abandonment history");

        record.archivedQuestDefinitions.clear();
        record.archivedQuestDeletedAt.put("q-tombstone-only", ABANDONED_AT);
        assertNotNull(QuestAuthority.archivedIdRefusal(record, "q-tombstone-only"));
    }

    @Test
    void archivesAreScopedToThePlayersUuid() {
        QuestLedger ledger = new QuestLedger();
        Quest old = quest("player-task");
        QuestLedger.PlayerRecord alice = ledger.record(ALICE);
        alice.customQuests.put(old.id, old.toJson().toString());
        alice.abandoned.put(old.id, ABANDONED_AT);
        assertTrue(QuestAuthority.archiveAbandonedCustomQuest(alice, old, List.of(old), false, ABANDONED_AT + 1));

        QuestLedger.PlayerRecord bob = ledger.record(BOB);
        Quest bobQuest = quest(old.id);
        bob.customQuests.put(bobQuest.id, bobQuest.toJson().toString());
        bob.abandoned.put(bobQuest.id, ABANDONED_AT);
        assertNull(QuestAuthority.archivedIdRefusal(bob, old.id));
        assertNull(QuestAuthority.deletionRefusal(bobQuest, bob, List.of(bobQuest), false),
                "another player's archive must not reserve Bob's own UUID-scoped id");
    }
}
