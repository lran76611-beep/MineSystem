package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AffinityPolicyTest {

    @Test
    void duplicateWithinBatchConsumesTheCapOnlyOnce(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        AffinityEvent event = new AffinityEvent("same-batch", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.CLOSENESS, 2, "one fact");
        var results = AffinityPolicy.applyAll(state, List.of(event, event));
        assertEquals(AffinityPolicy.Status.APPLIED, results.get(0).status());
        assertEquals(AffinityPolicy.Status.DUPLICATE, results.get(1).status());
        assertEquals(2, state.affinity().get(Affinity.CLOSENESS));
    }

    @Test
    void stableEventIsAppliedOnceAndCarriesAuditFields(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        AffinityEvent event = new AffinityEvent("goal:one", AffinityPolicy.SOURCE_GOAL,
                Affinity.TRUST, 3, "完成了目标");

        AffinityPolicy.Result first = AffinityPolicy.apply(state, event);
        AffinityPolicy.Result second = AffinityPolicy.apply(state, event);

        assertEquals(AffinityPolicy.Status.APPLIED, first.status());
        assertEquals(AffinityPolicy.Status.DUPLICATE, second.status());
        assertEquals(3, state.affinity().get(Affinity.TRUST));
        assertEquals(1, state.affinityLog().all().size());
        AffinityLog.Entry entry = state.affinityLog().all().get(0);
        assertEquals(AffinityPolicy.SOURCE_GOAL, entry.source);
        assertEquals("goal:one", entry.eventId);
        assertEquals(0, entry.before);
        assertEquals(3, entry.after);
        assertEquals(3, entry.delta);
    }

    @Test
    void durableEventIdStillDeduplicatesAfterRecentLogEvictionAndReload(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        AffinityEvent event = new AffinityEvent("goal:persistent", AffinityPolicy.SOURCE_GOAL,
                Affinity.TRUST, 3, "完成了目标");
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, event).status());

        for (int i = 0; i < AffinityLog.MAX_ENTRIES + 1; i++) {
            state.affinityLog().record(Affinity.CURIOSITY, 1, "噪声 " + i,
                    AffinityPolicy.SOURCE_GAMEPLAY, "noise:" + i, 0, 1);
        }
        state.saveMeta();

        CompanionState restored = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.DUPLICATE,
                AffinityPolicy.apply(restored, event).status());
        assertEquals(3, restored.affinity().get(Affinity.TRUST));
    }

    @Test
    void regardOnlyHasAControlledNegativePath() {
        CompanionState state = CompanionState.load(temp("ordinary"));
        state.affinity().set(Affinity.REGARD, 5);
        AffinityEvent ordinary = new AffinityEvent("ordinary", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.REGARD, -1, "一次失误");
        AffinityEvent neglect = new AffinityEvent("neglect:three", AffinityPolicy.SOURCE_NEGLECT,
                Affinity.REGARD, -2, "反复无视已确认事实");
        AffinityEvent tooLarge = new AffinityEvent("neglect:large", AffinityPolicy.SOURCE_NEGLECT,
                Affinity.REGARD, -3, "反复无视已确认事实");

        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, ordinary).status());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, neglect).status());
        assertEquals(3, state.affinity().get(Affinity.REGARD));
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, tooLarge).status());
    }

    @Test
    void familiarityCannotBeRewrittenDownAndLegacyLogStillLoads() {
        CompanionState state = CompanionState.load(temp("legacy"));
        AffinityEvent loss = new AffinityEvent("forget", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.FAMILIARITY, -1, "一件事");
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, loss).status());

        AffinityLog log = new AffinityLog();
        AffinityLog.Entry old = new AffinityLog.Entry();
        old.dimension = Affinity.TRUST;
        old.delta = 2;
        old.reason = "旧日志";
        log.restore(List.of(old));
        assertEquals(1, log.recent(5).size());
        assertFalse(log.containsEvent("missing", Affinity.TRUST));
    }

    private static java.io.File temp(String name) {
        return new java.io.File(System.getProperty("java.io.tmpdir"),
                "aisys-affinity-" + name + "-" + System.nanoTime());
    }
    @Test
    void sameEventAndDimensionApplyOnceUnderConcurrency(@TempDir Path root) throws Exception {
        CompanionState state = CompanionState.load(root.toFile());
        AffinityEvent event = new AffinityEvent("gameplay:one", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.CLOSENESS, 2, "同一事实");
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger applied = new java.util.concurrent.atomic.AtomicInteger();
        List<Thread> workers = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    if (AffinityPolicy.apply(state, event).status() == AffinityPolicy.Status.APPLIED) {
                        applied.incrementAndGet();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            worker.start();
            workers.add(worker);
        }
        start.countDown();
        for (Thread worker : workers) worker.join(5000);

        assertEquals(1, applied.get());
        assertEquals(2, state.affinity().get(Affinity.CLOSENESS));
        assertEquals(1, state.affinityLog().all().size());
    }

    @Test
    void auditStoresActualClampedBeforeAndAfter() {
        CompanionState state = CompanionState.load(temp("clamp"));
        state.affinity().set(Affinity.CLOSENESS, 98);

        AffinityPolicy.Result result = AffinityPolicy.apply(state,
                new AffinityEvent("clamp", AffinityPolicy.SOURCE_AI,
                        Affinity.CLOSENESS, 5, "接近上限"));

        assertEquals(AffinityPolicy.Status.APPLIED, result.status());
        assertEquals(2, result.applied());
        AffinityLog.Entry entry = state.affinityLog().all().get(0);
        assertEquals(98, entry.before);
        assertEquals(100, entry.after);
        assertEquals(2, entry.delta);
    }

    @Test
    void multidimensionalBatchValidatesBeforeChangingAnything() {
        CompanionState state = CompanionState.load(temp("batch"));
        List<AffinityPolicy.Result> results = AffinityPolicy.applyAll(state, List.of(
                new AffinityEvent("batch", AffinityPolicy.SOURCE_GAMEPLAY,
                        Affinity.CLOSENESS, 1, "有效"),
                new AffinityEvent("batch", AffinityPolicy.SOURCE_GAMEPLAY,
                        Affinity.FAMILIARITY, -1, "非法")));

        assertEquals(2, results.size());
        assertEquals(AffinityPolicy.Status.REJECTED, results.get(0).status());
        assertEquals(AffinityPolicy.Status.REJECTED, results.get(1).status());
        assertEquals(0, state.affinity().get(Affinity.CLOSENESS));
        assertTrue(state.affinityLog().all().isEmpty());
    }

    @Test
    void aiCapSurvivesRecentLogEvictionAndReload(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("ai:1", AffinityPolicy.SOURCE_AI, Affinity.CLOSENESS,
                        5, AffinityPolicy.AI_MARKER + "一次")).status());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("ai:2", AffinityPolicy.SOURCE_AI, Affinity.CLOSENESS,
                        5, AffinityPolicy.AI_MARKER + "二次")).status());
        for (int i = 0; i <= AffinityLog.MAX_ENTRIES; i++) {
            state.affinityLog().record(Affinity.CURIOSITY, 1, "噪声 " + i,
                    AffinityPolicy.SOURCE_GAMEPLAY, "noise:" + i, 0, 1);
        }
        state.saveMeta();

        CompanionState restored = CompanionState.load(root.toFile());
        AffinityEvent tooMuch = new AffinityEvent("ai:3", AffinityPolicy.SOURCE_AI, Affinity.CLOSENESS,
                3, AffinityPolicy.AI_MARKER + "三次");
        AffinityPolicy.Result rejected = AffinityPolicy.apply(restored, tooMuch);
        assertEquals(AffinityPolicy.Status.REJECTED, rejected.status());
        assertTrue(restored.saveMeta());
        CompanionState afterRejection = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(afterRejection, tooMuch).status());
    }

    @Test
    void malformedAndMinIntegerDeltasAreRejectedWithoutThrowing() {
        com.google.gson.JsonObject malformed = new com.google.gson.JsonObject();
        malformed.addProperty("delta", "not-a-number");
        assertEquals(null, AffinityTools.parseDelta(malformed));

        com.google.gson.JsonObject minimum = new com.google.gson.JsonObject();
        minimum.addProperty("delta", Integer.MIN_VALUE);
        assertEquals(Integer.MIN_VALUE, AffinityTools.parseDelta(minimum));
        CompanionState state = CompanionState.load(temp("minimum"));
        assertTrue(AffinityTools.validate(state, Affinity.TRUST, Integer.MIN_VALUE, "坏输入")
                .contains("at most"));
    }

    @Test
    void legacyAffinityLogFieldsLoadFromSlotJson(@TempDir java.nio.file.Path root) throws Exception {
        java.nio.file.Files.writeString(root.resolve("slot.json"),
                "{\"persona\":\"observer\",\"affinity\":{\"trust\":4},"
                        + "\"affinityLog\":[{\"at\":1,\"dimension\":\"trust\","
                        + "\"delta\":2,\"reason\":\"旧日志\"}]}",
                java.nio.charset.StandardCharsets.UTF_8);

        CompanionState state = CompanionState.load(root.toFile());

        assertEquals(4, state.affinity().get(Affinity.TRUST));
        assertEquals(1, state.affinityLog().all().size());
        assertEquals("旧日志", state.affinityLog().all().get(0).reason);
        assertFalse(state.affinityLog().containsEvent("legacy-event", Affinity.TRUST));
    }

    @Test
    void combinedGameplaySourcesShareAbsoluteRollingCapAndRejectedIdsPersist(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        for (int i = 0; i < 3; i++) {
            AffinityEvent event = new AffinityEvent("regard:" + i,
                    i == 1 ? AffinityPolicy.SOURCE_GOAL : AffinityPolicy.SOURCE_GAMEPLAY,
                    Affinity.REGARD, 1, "fact");
            assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, event).status());
        }
        AffinityEvent over = new AffinityEvent("regard:reject", AffinityPolicy.SOURCE_QUEST,
                Affinity.REGARD, 1, "over cap");
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, over).status());
        assertTrue(state.affinityLog().recent(80).stream().noneMatch(e -> "regard:reject".equals(e.eventId)));
        assertTrue(state.saveMeta());
        CompanionState restored = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(restored, over).status());
        assertEquals(3, restored.affinity().get(Affinity.REGARD));
    }

    @Test
    void bossExceptionIsExactAndAiSourceCannotClaimIt(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        for (int i = 0; i < 3; i++) assertEquals(AffinityPolicy.Status.APPLIED,
                AffinityPolicy.apply(state, new AffinityEvent("regard:" + i, AffinityPolicy.SOURCE_GAMEPLAY,
                        Affinity.REGARD, 1, "fact")).status());
        AffinityEvent boss = new AffinityEvent("recognition:milestone:minecraft:ender_dragon",
                AffinityPolicy.SOURCE_GAMEPLAY, Affinity.REGARD, 8, "boss defeated");
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state, boss).status());
        assertEquals(11, state.affinity().get(Affinity.REGARD));
        assertEquals(3, state.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.REGARD, System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS));
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(state, boss).status());
        for (int i = 0; i < 2; i++) assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("ai:regard:" + i, AffinityPolicy.SOURCE_AI, Affinity.REGARD, 5,
                        AffinityPolicy.AI_MARKER + "ai evidence")).status());
        AffinityEvent spoof = new AffinityEvent("recognition:milestone:minecraft:wither",
                AffinityPolicy.SOURCE_AI, Affinity.REGARD, 8, AffinityPolicy.AI_MARKER + "spoof");
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, spoof).status());
    }

    @Test
    void gameplayBatchCapIsAtomicAcrossSources(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        List<AffinityPolicy.Result> results = AffinityPolicy.applyAll(state, List.of(
                new AffinityEvent("batch:a", AffinityPolicy.SOURCE_GAMEPLAY, Affinity.CURIOSITY, 2, "a"),
                new AffinityEvent("batch:b", AffinityPolicy.SOURCE_GOAL, Affinity.CURIOSITY, 2, "b")));
        assertEquals(AffinityPolicy.Status.REJECTED, results.get(0).status());
        assertEquals(0, state.affinity().get(Affinity.CURIOSITY));
        assertTrue(state.affinityLog().recent(80).isEmpty());
    }

    @Test
    void readonlyPersistenceFailureRollsBackAppliedAndRejectedLedgers(@TempDir Path root) {
        CompanionState writable = CompanionState.load(root.toFile());
        assertTrue(writable.saveMeta());
        CompanionState readOnly = CompanionState.loadReadOnly(root.toFile(), root.getFileName().toString(), "observer");
        assertTrue(readOnly != null);
        AffinityPolicy.Result result = AffinityPolicy.apply(readOnly,
                new AffinityEvent("rollback", AffinityPolicy.SOURCE_GAMEPLAY, Affinity.CLOSENESS, 1, "fact"));
        assertEquals(AffinityPolicy.Status.UNAVAILABLE, result.status());
        assertEquals(0, readOnly.affinity().get(Affinity.CLOSENESS));
        assertFalse(readOnly.affinityLog().containsEvent("rollback", Affinity.CLOSENESS));
        assertEquals(0, readOnly.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.CLOSENESS, System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS));
    }

    @Test
    void rejectedIdPersistenceFailureDoesNotLeaveFalseDedupe(@TempDir Path root) {
        CompanionState writable = CompanionState.load(root.toFile());
        for (int i = 0; i < 3; i++) AffinityPolicy.apply(writable,
                new AffinityEvent("seed:" + i, AffinityPolicy.SOURCE_GAMEPLAY, Affinity.REGARD, 1, "seed"));
        assertTrue(writable.saveMeta());
        CompanionState readOnly = CompanionState.loadReadOnly(root.toFile(), root.getFileName().toString(), "observer");
        AffinityEvent rejected = new AffinityEvent("cap-reject", AffinityPolicy.SOURCE_GOAL, Affinity.REGARD, 1, "fourth");
        assertEquals(AffinityPolicy.Status.UNAVAILABLE, AffinityPolicy.apply(readOnly, rejected).status());
        assertFalse(readOnly.affinityLog().containsRejectedEvent("cap-reject", Affinity.REGARD));
        assertTrue(readOnly.affinityLog().recent(80).stream().noneMatch(e -> "cap-reject".equals(e.eventId)));
    }

}
