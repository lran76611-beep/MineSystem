package com.minesystem.activity;

import com.minesystem.net.ActivityBatchPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class ClientActivityControllerTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000108");
    private record Subscription(ClientActivityController.Binding binding, UUID token, boolean enabled) { }
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean rejecting;
        @Override public void execute(Runnable task) {
            if (rejecting) throw new RejectedExecutionException("synthetic full queue");
            tasks.add(task);
        }
        void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }
    private static final class Fixture {
        final Queue io = new Queue();
        final AtomicLong clock = new AtomicLong(10_000_000);
        final List<Subscription> sent = new ArrayList<>();
        final ClientActivityController controller = new ClientActivityController(io, clock::get,
                (binding, token, enabled) -> sent.add(new Subscription(binding, token, enabled)));
        UUID token() { return sent.get(sent.size() - 1).token(); }
        void flush() { clock.addAndGet(10_000); controller.tick(sent.get(sent.size()-1).binding(), true); io.drain(); }
    }
    private static ClientActivityController.Binding binding(Path path, String persona, Object connection) throws Exception {
        Files.createDirectories(path);
        return new ClientActivityController.Binding(path, PLAYER, persona, connection);
    }
    private static ActivityEvent event(ActivityEvent.Kind kind, String subject, long at, ActivityEvent.Source source) {
        return new ActivityEvent(kind, subject, at, at, 1, 1, source);
    }
    private static ActivitySnapshot saved(ClientActivityController.Binding b) {
        return ActivityMemoryStore.open(ActivityMemoryStore.fileFor(b.slot(), b.player(), b.persona())).archive().current();
    }

    @Test void inactiveCollectionAndReadingDoNotCreateMemory(@TempDir Path root) {
        Fixture f = new Fixture();
        f.controller.tick(null, false);
        f.controller.local(event(ActivityEvent.Kind.DEATH, "minecraft:player", f.clock.get(), ActivityEvent.Source.CLIENT));
        assertEquals("", f.controller.context(null));
        f.controller.detach(); f.io.drain();
        assertTrue(f.sent.isEmpty());
        assertEquals(0, root.toFile().list().length);
    }

    @Test void supportedServerRejectsDuplicateFallbackButKeepsExploration(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Object connection = new Object();
        var b = binding(root.resolve("slot"), "observer", connection);
        f.controller.tick(b, true); f.io.drain();
        long at = f.clock.get();
        f.controller.local(event(ActivityEvent.Kind.BREAK, "minecraft:stone", at, ActivityEvent.Source.CLIENT));
        f.controller.local(new ActivityEvent(ActivityEvent.Kind.EXPLORE, "minecraft:overworld|minecraft:plains|区域:0,0", at, at, 0, 1, ActivityEvent.Source.CLIENT));
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 1, false,
                List.of(event(ActivityEvent.Kind.BREAK, "minecraft:stone", 1_000, ActivityEvent.Source.SERVER))));
        f.flush();
        var facts = saved(b).totals();
        assertEquals(2, facts.size());
        assertEquals(1, facts.stream().filter(e -> e.kind() == ActivityEvent.Kind.BREAK).mapToLong(ActivityEvent::amount).sum());
        assertTrue(facts.stream().anyMatch(e -> e.kind() == ActivityEvent.Kind.BREAK && e.source() == ActivityEvent.Source.SERVER));
    }

    @Test void duplicateForeignAndReplacedTokensCannotEnterNewOwner(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Object connection = new Object();
        var a = binding(root.resolve("slot-a"), "observer", connection);
        var b = binding(root.resolve("slot-b"), "other", connection);
        f.controller.tick(a, true); UUID old = f.token();
        ActivityBatchPacket first = new ActivityBatchPacket(old, 1, false, List.of(event(ActivityEvent.Kind.CRAFT, "minecraft:stick", 100, ActivityEvent.Source.SERVER)));
        f.controller.accept(new Object(), first);
        f.controller.accept(connection, first); f.controller.accept(connection, first);
        f.controller.tick(b, true); UUID next = f.token();
        assertNotEquals(old, next);
        f.controller.accept(connection, new ActivityBatchPacket(old, 2, false, List.of(event(ActivityEvent.Kind.KILL, "minecraft:zombie", 110, ActivityEvent.Source.SERVER))));
        f.controller.accept(connection, new ActivityBatchPacket(next, 1, false, List.of(event(ActivityEvent.Kind.PLACE, "minecraft:torch", 120, ActivityEvent.Source.SERVER))));
        f.controller.detach(); f.io.drain();
        assertEquals(List.of(ActivityEvent.Kind.CRAFT), saved(a).totals().stream().map(ActivityEvent::kind).toList());
        assertEquals(1, saved(a).totals().get(0).amount());
        assertEquals(List.of(ActivityEvent.Kind.PLACE), saved(b).totals().stream().map(ActivityEvent::kind).toList());
        assertTrue(f.sent.stream().anyMatch(s -> !s.enabled() && s.token().equals(old)));
        assertEquals("", f.controller.context(b));
    }

    @Test void sequenceGapsAndOverspreadBatchesStayIncomplete(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true);
        f.controller.accept(connection, new ActivityBatchPacket(f.token(), 2, false, List.of(
                new ActivityEvent(ActivityEvent.Kind.CRAFT, "discarded:old", 1, 100_001, 1, 1, ActivityEvent.Source.SERVER),
                event(ActivityEvent.Kind.CRAFT, "accepted:recent", 100_001, ActivityEvent.Source.SERVER))));
        f.controller.detach(); f.io.drain();
        assertTrue(saved(b).incomplete());
        assertEquals(List.of("accepted:recent"), saved(b).totals().stream().map(ActivityEvent::subject).toList());
    }

    @Test void sameOwnerRenewsTokenWithoutRestartAndDeactivateRejectsLatePackets(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, true); UUID token = f.token();
        f.clock.addAndGet(20_000); f.controller.tick(b, true);
        assertEquals(2, f.sent.size()); assertEquals(token, f.token());
        f.controller.detach();
        f.controller.accept(connection, new ActivityBatchPacket(token, 1, false, List.of(event(ActivityEvent.Kind.CRAFT, "late:item", 1, ActivityEvent.Source.SERVER))));
        f.io.drain(); assertNull(saved(b));
        assertFalse(f.sent.get(f.sent.size()-1).enabled());
    }

    @Test void fallbackStoresOnlyClientFactsAndCapturesCurrentBinding(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Object connection = new Object(); var b = binding(root, "observer", connection);
        f.controller.tick(b, false); f.io.drain();
        f.controller.local(event(ActivityEvent.Kind.OPEN, "minecraft:generic_9x3", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.local(event(ActivityEvent.Kind.KILL, "ignored:server", f.clock.get(), ActivityEvent.Source.SERVER));
        assertTrue(f.controller.context(b).contains("minecraft:generic_9x3"));
        assertEquals("", f.controller.context(new ClientActivityController.Binding(root, UUID.randomUUID(), "observer", connection)));
        assertEquals("", f.controller.context(new ClientActivityController.Binding(root, PLAYER, "other", connection)));
        f.controller.detach(); f.io.drain();
        assertEquals(1, saved(b).totals().size()); assertTrue(f.sent.isEmpty());
    }

    @Test void delayedSaveCoalescesAndDoesNotRecreateRemovedSlot(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); Path slot = root.resolve("slot"); var b = binding(slot, "observer", new Object());
        f.controller.tick(b, false); f.io.drain();
        for (int i = 0; i < 5; i++) {
            f.controller.local(event(ActivityEvent.Kind.DEATH, "minecraft:player", f.clock.get(), ActivityEvent.Source.CLIENT));
            f.clock.addAndGet(10_000); f.controller.tick(b, false);
        }
        assertEquals(1, f.io.tasks.size(), "one captured owner has only one pending save worker");
        Files.delete(slot); f.controller.detach(); f.io.drain();
        assertFalse(Files.exists(slot));
    }

    @Test void reopeningPreservesPreviousSegmentAndNeverRebrandsOfflineTime(@TempDir Path root) throws Exception {
        Fixture f = new Fixture(); var b = binding(root, "observer", new Object());
        f.controller.tick(b, false); f.io.drain();
        f.controller.local(event(ActivityEvent.Kind.OPEN, "previous:menu", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        long ended = saved(b).endedAt();
        f.clock.addAndGet(7_200_000); f.controller.tick(b, false); f.io.drain();
        assertTrue(f.controller.context(b).contains("previous:menu"));
        f.controller.local(event(ActivityEvent.Kind.OPEN, "current:menu", f.clock.get(), ActivityEvent.Source.CLIENT));
        f.controller.detach(); f.io.drain();
        var archive = ActivityMemoryStore.open(ActivityMemoryStore.fileFor(b.slot(), b.player(), b.persona())).archive();
        assertEquals(ended, archive.previous().endedAt());
        assertEquals(List.of("current:menu"), archive.current().totals().stream().map(ActivityEvent::subject).toList());
    }

    @Test void executorAndSubscriptionFailureDoNotBreakLifecycle(@TempDir Path root) throws Exception {
        AtomicLong clock = new AtomicLong(1000);
        var controller = new ClientActivityController(task -> { throw new RejectedExecutionException(); }, clock::get,
                (b, token, enabled) -> { throw new IllegalStateException("offline synthetic channel"); });
        var b = binding(root, "observer", new Object());
        assertDoesNotThrow(() -> controller.tick(b, true));
        assertDoesNotThrow(() -> controller.local(event(ActivityEvent.Kind.EXPLORE, "region", 1000, ActivityEvent.Source.CLIENT)));
        assertDoesNotThrow(controller::detach);
        assertNull(saved(b));
    }
    private static ThreadPoolExecutor boundedWorker() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), task -> {
            Thread thread = new Thread(task, "activity-controller-test-io");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }
    private static void awaitBarrier(ThreadPoolExecutor io) throws InterruptedException {
        CountDownLatch barrier = new CountDownLatch(1);
        io.execute(barrier::countDown);
        assertTrue(barrier.await(5, TimeUnit.SECONDS), "IO worker did not reach barrier");
    }

    @Test void rejectedDetachedFinalSaveRetriesForCapturedOwnerAfterBoundedQueueDrains(@TempDir Path root) throws Exception {
        ThreadPoolExecutor io = boundedWorker();
        AtomicLong clock = new AtomicLong(10_000_000);
        ClientActivityController controller = new ClientActivityController(io, clock::get, (b, token, enabled) -> { });
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            var original = binding(root.resolve("original-slot"), "observer", new Object());
            var replacement = binding(root.resolve("replacement-slot"), "other", new Object());
            controller.tick(original, false);
            awaitBarrier(io);
            io.execute(() -> {
                blocked.countDown();
                try { release.await(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            CountDownLatch drained = new CountDownLatch(1);
            for (int i = 0; i < 32; i++) {
                Runnable filler = i == 31 ? drained::countDown : () -> { };
                io.execute(filler);
            }
            controller.local(event(ActivityEvent.Kind.OPEN, "original:chest", clock.get(), ActivityEvent.Source.CLIENT));
            controller.detach();
            assertEquals(32, io.getQueue().size(), "detached final save must be rejected when the bounded queue is full");
            controller.tick(replacement, false);
            release.countDown();
            assertTrue(drained.await(5, TimeUnit.SECONDS));
            awaitBarrier(io);
            for (int attempt = 0; attempt < 8 && saved(original) == null; attempt++) {
                clock.addAndGet(10_000);
                controller.tick(replacement, false);
                awaitBarrier(io);
            }
            assertNotNull(saved(original), "final snapshot must persist to its originally captured owner");
            assertEquals(List.of("original:chest"), saved(original).totals().stream().map(ActivityEvent::subject).toList());
            assertNull(saved(replacement), "replacement owner must not inherit another owner's observations");
        } finally {
            release.countDown();
            io.shutdownNow();
        }
    }

    @Test void rejectedArchiveLoadRetriesAndRestoresPreviousSegment(@TempDir Path root) throws Exception {
        Queue io = new Queue(); io.rejecting = true;
        AtomicLong clock = new AtomicLong(1_000_000);
        ClientActivityController controller = new ClientActivityController(io, clock::get, (b, token, enabled) -> { });
        var b = binding(root.resolve("slot"), "observer", new Object());
        long at = 900_000;
        ActivityEvent priorFact = event(ActivityEvent.Kind.CRAFT, "previous:stick", at, ActivityEvent.Source.CLIENT);
        var store = ActivityMemoryStore.open(ActivityMemoryStore.fileFor(b.slot(), b.player(), b.persona()));
        assertTrue(store.save(new ActivityMemoryStore.Archive(new ActivitySnapshot(at, at + 100, List.of(priorFact), List.of(priorFact), false), null)));
        controller.tick(b, false);
        assertTrue(io.tasks.isEmpty(), "initial archive load submission was rejected");
        io.rejecting = false;
        clock.addAndGet(1_000);
        controller.tick(b, false);
        io.drain();
        assertTrue(controller.context(b).contains("previous:stick"), "rejected archive load must recover for the captured owner");
    }

    @Test void saturatedPendingSessionCapacityRejectsNewOwnerUntilLoadsDrain(@TempDir Path root) throws Exception {
        Queue io = new Queue(); io.rejecting = true;
        AtomicLong clock = new AtomicLong(5_000_000);
        ClientActivityController controller = new ClientActivityController(io, clock::get, (b, token, enabled) -> { });
        for (int i = 0; i < 8; i++) {
            var b = binding(root.resolve("slot-" + i), "observer", new Object());
            controller.tick(b, false);
            controller.detach();
        }
        var refused = binding(root.resolve("slot-refused"), "observer", new Object());
        controller.tick(refused, false);
        controller.local(event(ActivityEvent.Kind.DEATH, "must-not-be-admitted", clock.get(), ActivityEvent.Source.CLIENT));
        assertEquals("", controller.context(refused), "capacity saturation must fail closed instead of admitting a ninth owner");
        io.rejecting = false;
        clock.addAndGet(60_000);
        controller.tick(refused, false);
        io.drain();
        controller.tick(refused, false);
        controller.local(event(ActivityEvent.Kind.DEATH, "admitted-after-drain", clock.get(), ActivityEvent.Source.CLIENT));
        assertTrue(controller.context(refused).contains("admitted-after-drain"));
    }
}
