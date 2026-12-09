package com.minesystem.activity;

import com.minesystem.net.ActivityBatchPacket;
import com.minesystem.net.ActivityEnvironmentPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryControllerTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000109");
    private record Subscription(ClientActivityController.Binding binding, UUID token, boolean enabled, boolean environment) { }
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean reject;
        @Override public void execute(Runnable task) {
            if (reject) throw new RejectedExecutionException("synthetic full history queue");
            tasks.add(task);
        }
        void drain() { int bound = 0; while (!tasks.isEmpty()) { assertTrue(++bound < 100); tasks.remove().run(); } }
    }
    private static final class Memory implements ActivityHistoryController.Storage {
        ActivityHistoryArchive archive = ActivityHistoryArchive.empty();
        int saves;
        boolean fail, writable = true;
        Runnable beforeSave;
        @Override public ActivityHistoryArchive archive() { return archive; }
        @Override public boolean writable() { return writable; }
        @Override public boolean save(ActivityHistoryArchive value, long now) {
            saves++;
            if (beforeSave != null) { Runnable callback = beforeSave; beforeSave = null; callback.run(); }
            if (fail || !writable) return false;
            archive = value;
            return true;
        }
    }
    private static final class Fixture {
        final Queue io = new Queue();
        final AtomicLong clock = new AtomicLong(20_000_000);
        final AtomicInteger opens = new AtomicInteger();
        final List<Subscription> sent = new ArrayList<>();
        final Map<Path, Memory> disk = new HashMap<>();
        final ActivityHistoryController controller = new ActivityHistoryController(io, clock::get,
                (b,t,e) -> sent.add(new Subscription(b,t,e,false)),
                (b,t,e) -> sent.add(new Subscription(b,t,e,true)), b -> {
                    opens.incrementAndGet(); return disk.computeIfAbsent(b.slot(), ignored -> new Memory());
                });
        UUID token() { return sent.stream().filter(Subscription::enabled).reduce((a,b) -> b).orElseThrow().token(); }
        Memory memory(ClientActivityController.Binding b) { return disk.get(b.slot()); }
        void advance(ClientActivityController.Binding b, boolean events, boolean environment, long ms) {
            clock.addAndGet(ms); controller.tick(b, events, environment, false);
        }
    }
    private static ClientActivityController.Binding binding(Path path, String persona, Object connection) {
        return new ClientActivityController.Binding(path, PLAYER, persona, connection);
    }
    private static ActivityEvent fact(String subject, long time, ActivityEvent.Source source) {
        return new ActivityEvent(ActivityEvent.Kind.BREAK, subject, time, time, 1, 1, source);
    }
    private static ActivityEnvironmentSample point(long time, double x, ActivityEvent.Source source) {
        return new ActivityEnvironmentSample(time, "minecraft:overworld", "minecraft:plains", x, 64, 0,
                "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of(), source, false);
    }
    private static List<ActivityHistoryEntry> events(Memory m) { return m.archive.raw().stream().filter(r -> r.event() != null).toList(); }
    private static List<ActivityHistoryEntry> samples(Memory m) { return m.archive.raw().stream().filter(r -> r.environment() != null).toList(); }

    @Test void inactiveAccessDoesNotOpenOrCreateAnything(@TempDir Path root) {
        Fixture f = new Fixture();
        f.controller.tick(null, false, false, false);
        f.controller.local(fact("minecraft:stone", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.localEnvironment(point(f.clock.get(), 0, ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertEquals("", f.controller.context(null));
        assertEquals(0, f.opens.get()); assertTrue(f.sent.isEmpty());
        assertEquals(0, root.toFile().list().length);
    }
    @Test void acceptedEventsKeepTypesCountsAndReceiptTimingWithoutFallbackDuplication(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true, false, false); f.io.drain();
        f.clock.addAndGet(1_000);
        f.controller.local(fact("duplicate:client", f.clock.get(), ActivityEvent.Source.CLIENT));
        var batch = new ActivityBatchPacket(f.token(), 1, false, List.of(new ActivityEvent(ActivityEvent.Kind.BREAK,
                "minecraft:diamond_ore", 100, 200, 3, 3, ActivityEvent.Source.SERVER),
                new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 200, 200, 0, 2, ActivityEvent.Source.SERVER)));
        f.controller.accept(new Object(), batch);
        f.controller.accept(connection, batch); f.controller.accept(connection, batch);
        f.controller.detach(); f.io.drain();
        var rows = events(f.memory(b)); assertEquals(2, rows.size());
        var broken = rows.stream().map(ActivityHistoryEntry::event).filter(e -> e.kind() == ActivityEvent.Kind.BREAK).findFirst().orElseThrow();
        assertEquals(3, broken.amount()); assertEquals(f.clock.get() - 100, broken.firstAt());
        var kill = rows.stream().map(ActivityHistoryEntry::event).filter(e -> e.kind() == ActivityEvent.Kind.KILL).findFirst().orElseThrow();
        assertEquals(0, kill.amount()); assertEquals(2, kill.occurrences());
        assertTrue(rows.stream().allMatch(r -> r.event().source() == ActivityEvent.Source.SERVER));
    }
    @Test void replacedPersonaAndForeignOrLateTokensNeverMoveRowsToNewOwner(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var a = binding(root.resolve("a"), "observer", connection);
        var b = binding(root.resolve("b"), "other", connection);
        f.controller.tick(a, true, true, false); UUID old = f.token();
        f.controller.accept(connection, new ActivityBatchPacket(old, 1, false, List.of(fact("owner:first", 1, ActivityEvent.Source.SERVER))));
        f.controller.tick(b, true, true, false); UUID next = f.token(); assertNotEquals(old, next);
        f.controller.accept(connection, new ActivityBatchPacket(old, 2, false, List.of(fact("late:wrong", 2, ActivityEvent.Source.SERVER))));
        f.controller.acceptEnvironment(connection, new ActivityEnvironmentPacket(old, 1, point(1, 999, ActivityEvent.Source.SERVER)));
        f.controller.accept(connection, new ActivityBatchPacket(next, 1, false, List.of(fact("owner:second", 3, ActivityEvent.Source.SERVER))));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("owner:first"), events(f.memory(a)).stream().map(r -> r.event().subject()).toList());
        assertEquals(List.of("owner:second"), events(f.memory(b)).stream().map(r -> r.event().subject()).toList());
        assertTrue(samples(f.memory(b)).isEmpty());
        assertEquals("", f.controller.context(b));
        assertTrue(f.sent.stream().anyMatch(s -> s.token().equals(old) && !s.enabled() && s.environment()));
    }
    @Test void serverEnvironmentHasIndependentTokenSequenceAndHonestStaleFallback(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, false, true, false); f.io.drain(); UUID token = f.token();
        f.controller.localEnvironment(point(f.clock.get(), 0, ActivityEvent.Source.CLIENT));
        f.clock.addAndGet(5_000);
        var packet = new ActivityEnvironmentPacket(token, 1, point(42, 5, ActivityEvent.Source.SERVER));
        f.controller.acceptEnvironment(new Object(), packet);
        f.controller.acceptEnvironment(connection, packet); f.controller.acceptEnvironment(connection, packet);
        f.controller.localEnvironment(point(f.clock.get(), 6, ActivityEvent.Source.CLIENT));
        f.clock.addAndGet(16_000);
        f.controller.localEnvironment(point(f.clock.get(), 7, ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        var rows = samples(f.memory(b)); assertEquals(3, rows.size());
        assertEquals(List.of(ActivityEvent.Source.CLIENT, ActivityEvent.Source.SERVER, ActivityEvent.Source.CLIENT),
                rows.stream().map(r -> r.environment().source()).toList());
        assertTrue(rows.get(1).environment().discontinuity()); assertTrue(rows.get(2).environment().discontinuity());
        assertEquals(20_005_000, rows.get(1).recordedAt());
        assertTrue(f.memory(b).archive.incomplete());
    }
    @Test void pauseAndLongGapBreakSamplingAndPacketsCannotBackfillPausedTime(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true, true, false); f.io.drain();
        f.controller.acceptEnvironment(connection, new ActivityEnvironmentPacket(f.token(), 1, point(1, 1, ActivityEvent.Source.SERVER)));
        f.controller.tick(b, true, true, true);
        f.controller.acceptEnvironment(connection, new ActivityEnvironmentPacket(f.token(), 2, point(2, 2, ActivityEvent.Source.SERVER)));
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 1, false, List.of(fact("paused:ignored", 1, ActivityEvent.Source.SERVER))));
        f.advance(b, true, true, 60_000);
        f.controller.acceptEnvironment(connection, new ActivityEnvironmentPacket(f.token(), 3, point(3, 3, ActivityEvent.Source.SERVER)));
        f.controller.detach(); f.io.drain();
        assertEquals(2, samples(f.memory(b)).size());
        assertTrue(samples(f.memory(b)).get(1).environment().discontinuity());
        assertTrue(events(f.memory(b)).isEmpty()); assertTrue(f.memory(b).archive.incomplete());
    }
    @Test void batchesCrossingActivationOrResumeCannotBackfillUnobservedTime(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true, false, false); f.io.drain();
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 1, false, List.of(
                new ActivityEvent(ActivityEvent.Kind.BREAK, "before:activation", 100, 200, 4, 2, ActivityEvent.Source.SERVER),
                fact("active:instant", 200, ActivityEvent.Source.SERVER))));
        f.controller.tick(b, true, false, true); f.clock.addAndGet(60_000);
        f.controller.tick(b, true, false, false);
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 2, false, List.of(
                new ActivityEvent(ActivityEvent.Kind.BREAK, "during:pause", 100, 200, 4, 2, ActivityEvent.Source.SERVER),
                fact("resumed:instant", 200, ActivityEvent.Source.SERVER))));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("active:instant", "resumed:instant"),
                events(f.memory(b)).stream().map(r -> r.event().subject()).toList());
        assertTrue(f.memory(b).archive.incomplete());
    }
    @Test void staleLocalPayloadsCannotBackfillBeforeResume(@TempDir Path root) {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        f.controller.tick(b, false, false, false); f.io.drain(); long before = f.clock.get();
        f.controller.tick(b, false, false, true); f.clock.addAndGet(60_000);
        f.controller.tick(b, false, false, false);
        f.controller.local(fact("old:local", before, ActivityEvent.Source.CLIENT));
        f.controller.localEnvironment(point(before, 99, ActivityEvent.Source.CLIENT));
        f.controller.local(fact("fresh:local", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("fresh:local"), events(f.memory(b)).stream().map(r -> r.event().subject()).toList());
        assertTrue(samples(f.memory(b)).isEmpty());
        assertTrue(f.memory(b).archive.incomplete());
    }
    @Test void gapsOverspreadBatchesAndFutureLocalFactsAreNotFabricated(@TempDir Path root) {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true, false, false);
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 2, false, List.of(
                new ActivityEvent(ActivityEvent.Kind.CRAFT, "invalid:old", 1, 100_001, 1, 1, ActivityEvent.Source.SERVER),
                fact("valid:recent", 100_001, ActivityEvent.Source.SERVER))));
        f.controller.detach(); f.io.drain();
        assertTrue(f.memory(b).archive.incomplete());
        assertEquals(List.of("valid:recent"), events(f.memory(b)).stream().map(r -> r.event().subject()).toList());
        f.controller.tick(b, false, false, false); f.io.drain();
        f.controller.local(fact("future:invalid", f.clock.get() + 1, ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertFalse(events(f.memory(b)).stream().anyMatch(r -> r.event().subject().equals("future:invalid")));
    }
    @Test void observationsDuringInitialLoadMergeWithHistoricalRawWithoutDuplication(@TempDir Path root) {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        Memory memory = new Memory(); f.disk.put(b.slot(), memory);
        memory.archive = new ActivityHistoryArchive(List.of(ActivityHistoryEntry.event(UUID.randomUUID(), 1,
                fact("historical:stone", f.clock.get() - 1_000, ActivityEvent.Source.CLIENT))), false, 0);
        f.controller.tick(b, false, false, false);
        f.controller.local(fact("current:stone", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("historical:stone", "current:stone"), events(memory).stream().map(r -> r.event().subject()).toList());
        assertEquals(1, f.opens.get());
    }
    @Test void delayedSaveCoalescesAndLaterObservationSurvivesCapturedSave(@TempDir Path root) {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        f.controller.tick(b, false, false, false); f.io.drain();
        for (int i=0; i<5; i++) {
            f.controller.local(fact("type:stone" + i, f.clock.get(), ActivityEvent.Source.CLIENT));
            f.advance(b, false, false, 10_000);
        }
        assertEquals(1, f.io.tasks.size());
        f.memory(b).beforeSave = () -> f.controller.local(fact("later:observation", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.io.drain();
        f.controller.detach(); f.io.drain();
        assertEquals(6, events(f.memory(b)).size());
    }
    @Test void rejectedLoadAndDetachedSaveAreRetriedForOriginalCapturedOwner(@TempDir Path root) {
        Fixture f = new Fixture(); var a = binding(root.resolve("a"), "observer", new Object());
        var b = binding(root.resolve("b"), "other", new Object());
        f.io.reject = true;
        f.controller.tick(a, false, false, false);
        f.controller.local(fact("original:pending", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach();
        assertTrue(f.io.tasks.isEmpty());
        f.controller.tick(b, false, false, false);
        f.io.reject = false;
        f.advance(b, false, false, 60_000); f.io.drain();
        assertEquals(List.of("original:pending"), events(f.memory(a)).stream().map(r -> r.event().subject()).toList());
        assertTrue(f.memory(b) == null || events(f.memory(b)).isEmpty());
    }
    @Test void sameOwnerReconnectWaitsUntilOldCapturedStoreHasDrained(@TempDir Path root) {
        Fixture f = new Fixture(); var a = binding(root, "observer", new Object()); var b = binding(root, "observer", new Object());
        f.controller.tick(a, false, false, false);
        f.controller.local(fact("before:disconnect", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.tick(b, false, false, false);
        assertEquals("", f.controller.context(b));
        f.io.drain();
        f.clock.incrementAndGet();
        f.controller.tick(b, false, false, false);
        f.controller.local(fact("after:reconnect", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("before:disconnect", "after:reconnect"), events(f.memory(b)).stream().map(r -> r.event().subject()).toList());
        assertTrue(f.memory(b).archive.incomplete());
    }
    @Test void admittedOwnerBoundRefusesNinthOwnerAndRecoversAfterDrain(@TempDir Path root) {
        Fixture f = new Fixture(); f.io.reject = true;
        for (int i=0; i<8; i++) { f.controller.tick(binding(root.resolve("s"+i), "observer", new Object()), false, false, false); f.controller.detach(); }
        var ninth = binding(root.resolve("ninth"), "observer", new Object());
        f.controller.tick(ninth, false, false, false);
        assertEquals("", f.controller.context(ninth));
        f.io.reject = false; f.advance(ninth, false, false, 60_000); f.io.drain();
        f.controller.tick(ninth, false, false, false); f.io.drain();
        f.controller.local(fact("admitted:later", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of("admitted:later"), events(f.memory(ninth)).stream().map(r -> r.event().subject()).toList());
        assertTrue(f.memory(ninth).archive.incomplete());
    }
    @Test void writableSaveFailuresHaveBoundedAttemptsAndKeepUnsavedOwner(@TempDir Path root) {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        f.controller.tick(b, false, false, false); f.io.drain();
        Memory memory = f.memory(b); memory.fail = true;
        f.controller.local(fact("unsaved:stone", f.clock.get(), ActivityEvent.Source.CLIENT));
        for (int i=0; i<12; i++) { f.advance(b, false, false, 60_000); f.io.drain(); }
        assertEquals(ActivityHistoryController.MAX_IO_FAILURES, memory.saves);
        assertTrue(memory.archive.raw().isEmpty());
        assertTrue(f.controller.context(b).contains("unsaved:stone"));
        f.controller.detach(); f.io.drain();
        var next = binding(root, "observer", new Object()); f.controller.tick(next, false, false, false);
        assertEquals("", f.controller.context(next));
    }
    @Test void deletedSlotIsNotRecreatedByDelayedSave(@TempDir Path root) throws Exception {
        Queue io = new Queue(); AtomicLong clock = new AtomicLong(20_000_000);
        var controller = new ActivityHistoryController(io, clock::get, (b,t,e) -> {}, (b,t,e) -> {});
        Path slot = Files.createDirectory(root.resolve("slot")); var b = binding(slot, "observer", new Object());
        controller.tick(b, false, false, false); io.drain();
        controller.local(fact("pending:stone", clock.get(), ActivityEvent.Source.CLIENT));
        Files.delete(slot); controller.detach(); io.drain();
        assertFalse(Files.exists(slot));
    }
    @Test void renderCapturesCurrentSessionFreshnessAndPauseContext(@TempDir Path root) {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        f.controller.tick(b, false, false, false);
        f.controller.localEnvironment(new ActivityEnvironmentSample(f.clock.get(), "minecraft:overworld", "minecraft:plains",
                0, 64, 0, "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"), ActivityEvent.Source.CLIENT, false));
        String fresh = f.controller.context(b);
        assertTrue(fresh.startsWith(ActivityTimeline.RECENT_HEADER), fresh);
        assertTrue(fresh.contains(" · 主世界 · minecraft:plains"), fresh);
        assertTrue(fresh.contains("minecraft:village"));
        assertTrue(fresh.contains("(0, 64, 0)"), fresh);
        f.controller.tick(b, false, false, true);
        assertTrue(f.controller.context(b).contains("观察目前暂停"));
        f.controller.detach(); f.io.drain();
    }

    @Test void lifecycleWiresNewControllerAndKeepsLegacyNamespaceOutOfRuntime() throws Exception {
        String context = Files.readString(Path.of("src/main/java/com/minesystem/state/CompanionContext.java"));
        assertEquals(4, context.split("ActivityHistoryController.end\\(\\)", -1).length - 1);
        assertFalse(context.contains("ClientActivityController.end()"));
        String network = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityNetwork.java"));
        assertTrue(network.contains("ActivityHistoryController.receive(connection, packet)"));
        String controller = Files.readString(Path.of("src/main/java/com/minesystem/activity/ActivityHistoryController.java"));
        assertFalse(controller.contains("ActivityMemoryStore.open"));
        assertFalse(controller.contains("Files."));
        assertTrue(controller.contains("new ArrayBlockingQueue<>(32)"));
    }
}
