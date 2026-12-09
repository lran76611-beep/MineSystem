package com.minesystem.server;

import com.minesystem.compat.ftb.FtbCompletionAccess;
import com.minesystem.compat.ftb.FtbStepBinding;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.event.TickEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;


import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FtbQuestReconciliationTest {
    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "ftb-reconcile";
        BaseGoal goal = new BaseGoal();
        goal.id = "g1";
        goal.ftbQuestId = "A1";
        BaseGoal.Completion checkmark = new BaseGoal.Completion();
        checkmark.type = Step.FTB_TASK;
        checkmark.target = "B2";
        checkmark.amount = 1;
        checkmark.originalType = "checkmark";
        goal.completions.add(checkmark);
        set.nodes.add(goal);
        return set;
    }

    private static Quest quest(GoalSet set, Step... steps) {
        Quest quest = new Quest("q-ftb", "FTB linked task", "", "ai", "");
        quest.goalSetId = set.id;
        quest.goalId = "g1";
        quest.steps.addAll(List.of(steps));
        return quest;
    }

    @Test void lifecycleAndPrerequisiteGuardsGateTheLiveReconciliationSeam() {
        GoalSet set = set();
        Quest quest = quest(set, new Step("native", Step.FTB_TASK, "B2", 1, ""));
        List<Quest> all = List.of(quest);
        assertTrue(QuestAuthority.canReconcileFtb(quest, null, all));

        Quest prerequisite = new Quest("q-prerequisite", "Prerequisite", "", "ai", "");
        prerequisite.steps.add(new Step("normal", Step.COLLECT, "minecraft:stone", 1, ""));
        quest.requires.add(prerequisite.id);
        all = List.of(quest, prerequisite);
        assertFalse(QuestAuthority.canReconcileFtb(quest, null, all));
        prerequisite.steps.get(0).status = Step.DONE;
        assertTrue(QuestAuthority.canReconcileFtb(quest, null, all));

        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        record.abandoned.put(quest.id, 10L);
        assertFalse(QuestAuthority.canReconcileFtb(quest, record, all));
        record.abandoned.clear();
        record.completed.put(quest.id, 11L);
        assertFalse(QuestAuthority.canReconcileFtb(quest, record, all));
        record.completed.clear();
        quest.abandonedAt = 12L;
        assertFalse(QuestAuthority.canReconcileFtb(quest, record, all));
        quest.abandonedAt = 0L;

        Quest empty = quest(set);
        assertFalse(QuestAuthority.canReconcileFtb(empty, record, List.of(empty)));
    }

    @Test void onlyTheLiveBindingDecisionSeamSettlesExplicitOrPreciselyBoundLegacySteps() {
        GoalSet set = set();
        Step task = new Step("task", Step.FTB_TASK, "B2", 1, "");
        Step whole = new Step("whole", Step.FTB_QUEST, "A1", 1, "");
        Step legacy = new Step("legacy", Step.CHAT, "", 1, "legacy imported checkmark");
        legacy.sourceId = "000B2";
        Step custom = new Step("custom", Step.CUSTOM, "", 1, "click the FTB checkmark");
        Step objective = new Step("objective", Step.COLLECT, "minecraft:stone", 1, "");
        Quest quest = quest(set, task, whole, legacy, custom, objective);

        var taskOnly = new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true));
        assertEquals(List.of(task, legacy), FtbCompletionAccess.completedSteps(quest, set, taskOnly));
        assertTrue(FtbStepBinding.isExternallyOwned(quest, legacy, set));
        assertFalse(FtbStepBinding.isExternallyOwned(quest, custom, set));
        assertFalse(FtbStepBinding.isExternallyOwned(quest, objective, set));

        var wholeOnly = new FtbCompletionAccess.Snapshot(true, true, Map.of("B2", false));
        assertEquals(List.of(whole), FtbCompletionAccess.completedSteps(quest, set, wholeOnly),
                "whole-quest completion cannot invent task completion");
    }

    @Test void completedStepsAndMirroredProvenanceAreIdempotentAndPersistAcrossReload() {
        GoalSet set = set();
        Step task = new Step("native", Step.FTB_TASK, "B2", 1, "");
        Quest quest = quest(set, task, new Step("later", Step.COLLECT, "minecraft:stone", 1, ""));
        var nativeDone = new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true));
        assertEquals(List.of(task), FtbCompletionAccess.completedSteps(quest, set, nativeDone));

        QuestLedger ledger = new QuestLedger();
        UUID player = UUID.fromString("11111111-1111-1111-1111-111111111111");
        QuestLedger.PlayerRecord record = ledger.record(player);
        // A previously observed actor must be removed if FTB evidence is discovered later.
        record.completionActors.put(quest.id, "Alice");
        assertTrue(QuestAuthority.markFtbMirroredCompletion(record, quest.id, 1_700_000_000_000L));
        assertFalse(QuestAuthority.shouldRecordCompletionActor(record, quest.id),
                "a later normal final step remains unattributed");
        assertFalse(record.completionActors.containsKey(quest.id));
        assertFalse(QuestAuthority.markFtbMirroredCompletion(record, quest.id, 1_700_000_000_001L),
                "reconciling the same team evidence is idempotent");

        QuestLedger restored = QuestLedger.load(ledger.save(new CompoundTag()));
        QuestLedger.PlayerRecord loaded = restored.peek(player);
        assertEquals(1_700_000_000_000L, loaded.ftbMirroredCompletions.get(quest.id));
        Quest clientProjection = quest(set, new Step("native", Step.FTB_TASK, "B2", 1, ""));
        clientProjection.ftbMirroredCompletion = false;
        clientProjection.completedBy = "forged actor";
        QuestAuthority.applyLedger(List.of(clientProjection), loaded);
        assertTrue(clientProjection.ftbMirroredCompletion);
        assertEquals("", clientProjection.completedBy,
                "the persisted server ledger overrides client-provided provenance");

        Quest forgedClaim = quest(set, new Step("native", Step.FTB_TASK, "B2", 1, ""));
        forgedClaim.ftbMirroredCompletion = true;
        QuestAuthority.applyLedger(List.of(forgedClaim), new QuestLedger.PlayerRecord());
        assertFalse(forgedClaim.ftbMirroredCompletion,
                "a client cannot create team provenance without the server ledger entry");
    }

    @Test void mixedOrderFtbCompletionCannotEarnTrustAfterANormalFinalStep(@TempDir Path dir) {
        GoalSet set = set();
        Step nativeStep = new Step("native", Step.FTB_TASK, "B2", 1, "");
        Step finalObjective = new Step("later", Step.COLLECT, "minecraft:stone", 1, "");
        Quest quest = quest(set, nativeStep, finalObjective);
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();

        assertTrue(QuestAuthority.markFtbMirroredCompletion(record, quest.id, 1_700_000_000_000L));
        finalObjective.status = Step.DONE;
        quest.doneAt = 1_700_000_000_001L;
        quest.ftbMirroredCompletion = true;
        assertFalse(QuestAuthority.shouldRecordCompletionActor(record, quest.id),
                "a later normal objective cannot attribute earlier shared FTB evidence");

        var state = com.minesystem.state.CompanionState.load(dir.toFile());
        int trust = state.affinity().get(com.minesystem.affinity.Affinity.TRUST);
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.NO_CHANGE,
                com.minesystem.tasks.QuestStore.recordCompletionEvidence(state, quest).status());
        assertEquals(trust, state.affinity().get(com.minesystem.affinity.Affinity.TRUST));
        assertTrue(state.affinityLog().all().isEmpty());
    }

    @Test void soloPlayerFtbReconciliationPreservesPersonalAttributionForTrust(@TempDir Path dir) {
        assertFalse(QuestAuthority.shouldMarkFtbMirroredCompletion(false),
                "solo player FTB team completions belong to the player");
        assertTrue(QuestAuthority.shouldMarkFtbMirroredCompletion(true),
                "shared multi-member FTB team completions remain unattributed");

        GoalSet set = set();
        Step nativeStep = new Step("native", Step.FTB_TASK, "B2", 1, "");
        Quest quest = quest(set, nativeStep);
        var state = com.minesystem.state.CompanionState.load(dir.toFile());
        try (var pub = com.minesystem.affinity.AdvicePublication.beginPlanned(state)) {
            assertTrue(com.minesystem.affinity.AdvicePublication.questCreated(state, quest));
            assertTrue(pub.published(state, System.currentTimeMillis()));
        }
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        if (QuestAuthority.shouldMarkFtbMirroredCompletion(false)) {
            QuestAuthority.markFtbMirroredCompletion(record, quest.id, System.currentTimeMillis());
        }
        assertTrue(QuestAuthority.shouldRecordCompletionActor(record, quest.id));
        nativeStep.status = Step.DONE;
        quest.doneAt = System.currentTimeMillis() + 1;
        quest.ftbMirroredCompletion = record.ftbMirroredCompletions.containsKey(quest.id);
        assertFalse(quest.ftbMirroredCompletion);
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.APPLIED,
                com.minesystem.tasks.QuestStore.recordCompletionEvidence(state, quest).status());
        assertEquals(1, state.affinity().get(com.minesystem.affinity.Affinity.TRUST));
    }

    @Test void periodicHookRunsOnlyForEndPhaseServerTicksEveryTwentyTicks() {
        assertTrue(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.END, true, true, 20));
        assertTrue(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.END, true, true, 40));
        assertFalse(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.START, true, true, 20));
        assertFalse(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.END, false, true, 20));
        assertFalse(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.END, true, false, 20));
        assertFalse(QuestServerEvents.shouldReconcileFtb(TickEvent.Phase.END, true, true, 21));
    }

    @Test void serverOwnedBindingsCannotBeManuallyReportedOrConfirmed() throws ReflectiveOperationException {
        GoalSet set = set();
        var cache = GoalRegistry.class.getDeclaredField("cache");
        cache.setAccessible(true);
        Object previous = cache.get(null);
        cache.set(null, new LinkedHashMap<>(Map.of(set.id, set)));
        try {
            Quest quest = quest(set, new Step("native", Step.FTB_TASK, "B2", 1, ""));
            Step explicit = quest.steps.get(0);
            assertNotNull(QuestAuthority.ftbAuthorityRefusal(quest, explicit),
                    "the same production refusal guards forged progress and manual confirmation");
            assertNotNull(QuestAuthority.progressRefusal(explicit, true, false));
            assertFalse(com.minesystem.conditions.Checks.isDetected(explicit.type));
            assertTrue(explicit.isTracked(), "server-owned FTB types are not generic manual steps");

            Step legacy = new Step("legacy", Step.CUSTOM, "", 1, "old imported checkmark");
            legacy.sourceId = "000B2";
            assertNotNull(QuestAuthority.ftbAuthorityRefusal(quest, legacy),
                    "a valid sourceId-bound legacy alias is also externally owned");
            assertNotNull(QuestAuthority.progressRefusal(legacy, true, false));
            assertNull(QuestAuthority.ftbAuthorityRefusal(quest,
                    new Step("text", Step.CUSTOM, "", 1, "click an FTB button")));
            assertNull(QuestAuthority.ftbAuthorityRefusal(quest,
                    new Step("objective", Step.COLLECT, "minecraft:stone", 1, "")));
            assertFalse(QuestAuthority.canAdvance(quest, abandoned(quest)),
                    "an abandoned quest remains closed even with a native task binding");
        } finally {
            cache.set(null, previous);
        }
    }

    @Test void malformedLegacyBindingsAreRefusedBeforeUpsertWhileValidAliasesReconcile()
            throws ReflectiveOperationException {
        GoalSet set = set();
        var cache = GoalRegistry.class.getDeclaredField("cache");
        cache.setAccessible(true);
        Object previous = cache.get(null);
        cache.set(null, new LinkedHashMap<>(Map.of(set.id, set)));
        try {
            var taskDone = new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true));
            for (String alias : new String[]{Step.CUSTOM, Step.CHAT, "manual"}) {
                Step legacy = new Step("legacy", alias, "", 1, "old imported checkmark");
                legacy.sourceId = "000B2";
                Quest quest = quest(set, legacy);
                for (int amount : new int[]{0, -1, 2}) {
                    legacy.amount = amount;
                    assertNotNull(FtbStepBinding.validationRefusal(quest), alias + " amount=" + amount);
                    assertTrue(FtbCompletionAccess.completedSteps(quest, set, taskDone).isEmpty());
                    assertNull(QuestAuthority.ftbAuthorityRefusal(quest, legacy));
                }
                legacy.amount = 1;
                legacy.consume = true;
                assertNotNull(FtbStepBinding.validationRefusal(quest), alias + " consume");
                assertTrue(FtbCompletionAccess.completedSteps(quest, set, taskDone).isEmpty());
                assertNull(QuestAuthority.ftbAuthorityRefusal(quest, legacy));
                legacy.consume = false;
                assertNull(FtbStepBinding.validationRefusal(quest));
                assertNotNull(QuestAuthority.ftbAuthorityRefusal(quest, legacy));
                assertEquals(List.of(legacy), FtbCompletionAccess.completedSteps(quest, set, taskDone));
                legacy.sourceId = "C3";
                legacy.amount = 2;
                assertNull(FtbStepBinding.validationRefusal(quest), "unbound manual semantics are unchanged");
                assertTrue(FtbCompletionAccess.completedSteps(quest, set, taskDone).isEmpty());
            }
        } finally {
            cache.set(null, previous);
        }
    }

    private static QuestLedger.PlayerRecord abandoned(Quest quest) {
        QuestLedger.PlayerRecord record = new QuestLedger.PlayerRecord();
        record.abandoned.put(quest.id, 1L);
        return record;
    }
}
