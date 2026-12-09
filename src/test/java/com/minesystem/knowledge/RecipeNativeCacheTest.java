package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RecipeNativeCacheTest {
    private record Snapshot(boolean outputsComplete, boolean tagsComplete) { }

    @Test
    void onlyObservedLiveOwnerAndRevisionCanReadOrPublish() {
        RecipeNativeCache<String> cache = new RecipeNativeCache<>();
        Object firstWorld = new Object();
        Object secondWorld = new Object();
        AtomicReference<Object> liveOwner = new AtomicReference<>(firstWorld);
        AtomicLong liveRevision = new AtomicLong(4);
        AtomicInteger builds = new AtomicInteger();

        assertNull(cache.get(firstWorld, 4, () -> "unobserved", ignored -> true));
        assertTrue(cache.observe(firstWorld, 4, liveOwner::get, liveRevision::get));
        String first = cache.get(firstWorld, 4, () -> {
            builds.incrementAndGet();
            return "first";
        }, ignored -> true);
        assertEquals("first", first);
        assertSame(first, cache.get(firstWorld, 4, () -> "wrong", ignored -> true));
        assertEquals(1, builds.get());

        liveOwner.set(secondWorld);
        assertFalse(cache.observe(firstWorld, 4, liveOwner::get, liveRevision::get),
                "a delayed snapshot of another world must not replace the current owner");
        assertTrue(cache.observe(secondWorld, 4, liveOwner::get, liveRevision::get));
        assertEquals("second", cache.get(secondWorld, 4, () -> "second", ignored -> true));
        assertNull(cache.get(firstWorld, 4, () -> "stale", ignored -> true));

        cache.invalidate(liveRevision::incrementAndGet);
        assertEquals(5, liveRevision.get());
        assertNull(cache.get(secondWorld, 4, () -> "stale revision", ignored -> true));
        assertFalse(cache.observe(secondWorld, 4, liveOwner::get, liveRevision::get));
        assertTrue(cache.observe(secondWorld, 5, liveOwner::get, liveRevision::get));
        assertEquals("reloaded", cache.get(secondWorld, 5, () -> "reloaded", ignored -> true));
    }


    @Test
    void aWorldOwnerChangeDuringBuildRejectsTheOldWorldSnapshot() throws Exception {
        RecipeNativeCache<String> cache = new RecipeNativeCache<>();
        Object firstWorld = new Object();
        Object secondWorld = new Object();
        AtomicReference<Object> liveOwner = new AtomicReference<>(firstWorld);
        AtomicLong revision = new AtomicLong(3);
        assertTrue(cache.observe(firstWorld, 3, liveOwner::get, revision::get));
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<String> oldWorld = worker.submit(() -> cache.get(firstWorld, 3, () -> {
                building.countDown();
                await(release);
                return "old world";
            }, ignored -> true));
            assertTrue(building.await(5, TimeUnit.SECONDS));
            liveOwner.set(secondWorld);
            assertTrue(cache.observe(secondWorld, 3, liveOwner::get, revision::get));
            release.countDown();
            assertNull(oldWorld.get(5, TimeUnit.SECONDS), "an owner switch invalidates an in-flight old-world build");
            assertNull(cache.get(firstWorld, 3, () -> "must not rebuild old world", ignored -> true));
            assertEquals("new world", cache.get(secondWorld, 3, () -> "new world", ignored -> true));
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }
    @Test
    void partialOutputsRemainReusableWhenTheTagIndexIsCompleteButIncompleteTagsDoNot() {
        RecipeNativeCache<Snapshot> cache = new RecipeNativeCache<>();
        Object world = new Object();
        AtomicLong revision = new AtomicLong(0);
        assertTrue(cache.observe(world, 0, () -> world, revision::get));
        AtomicInteger builds = new AtomicInteger();

        Snapshot partialOutput = new Snapshot(false, true);
        assertSame(partialOutput, cache.get(world, 0, () -> {
            builds.incrementAndGet();
            return partialOutput;
        }, Snapshot::tagsComplete));
        assertSame(partialOutput, cache.get(world, 0, () -> {
            builds.incrementAndGet();
            return new Snapshot(true, true);
        }, Snapshot::tagsComplete), "unreadable outputs are receipt data, not a reason to rescan complete tags");
        assertEquals(1, builds.get());

        cache.invalidate(revision::incrementAndGet);
        assertTrue(cache.observe(world, 1, () -> world, revision::get));
        Snapshot incompleteTags = new Snapshot(false, false);
        cache.get(world, 1, () -> { builds.incrementAndGet(); return incompleteTags; }, Snapshot::tagsComplete);
        cache.get(world, 1, () -> { builds.incrementAndGet(); return incompleteTags; }, Snapshot::tagsComplete);
        assertEquals(3, builds.get(), "tag-incomplete scans remain usable for their query but are not retained");
    }

    @Test
    void simultaneousQueriesCoalesceOneWorkerBuild() throws Exception {
        RecipeNativeCache<String> cache = new RecipeNativeCache<>();
        Object world = new Object();
        AtomicLong revision = new AtomicLong(2);
        assertTrue(cache.observe(world, 2, () -> world, revision::get));
        AtomicInteger builds = new AtomicInteger();
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch secondCalling = new CountDownLatch(1);
        AtomicReference<Thread> secondThread = new AtomicReference<>();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = workers.submit(() -> cache.get(world, 2, () -> {
                builds.incrementAndGet();
                building.countDown();
                await(release);
                return "shared scan";
            }, ignored -> true));
            assertTrue(building.await(5, TimeUnit.SECONDS));
            Future<String> second = workers.submit(() -> {
                secondThread.set(Thread.currentThread());
                secondCalling.countDown();
                return cache.get(world, 2, () -> {
                    builds.incrementAndGet();
                    return "duplicate scan";
                }, ignored -> true);
            });
            assertTrue(secondCalling.await(5, TimeUnit.SECONDS));
            assertTrue(awaitWaiting(secondThread), "the second worker should be waiting on the single-build gate");
            java.util.concurrent.FutureTask<String> renderRead = new java.util.concurrent.FutureTask<>(
                    () -> cache.read(world, 2, null));
            new Thread(renderRead, "recipe-cache-render-reader").start();
            assertNull(renderRead.get(1, TimeUnit.SECONDS),
                    "a client-thread cache read must not wait for the worker's in-flight scan");
            release.countDown();
            assertEquals("shared scan", first.get(5, TimeUnit.SECONDS));
            assertEquals("shared scan", second.get(5, TimeUnit.SECONDS));
            assertEquals(1, builds.get());
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    private static boolean awaitWaiting(AtomicReference<Thread> worker) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Thread thread = worker.get();
            if (thread != null) {
                Thread.State state = thread.getState();
                if (state == Thread.State.BLOCKED || state == Thread.State.WAITING
                        || state == Thread.State.TIMED_WAITING) return true;
            }
            Thread.sleep(1);
        }
        return false;
    }

    @Test
    void invalidationDuringBuildRefusesStalePublicationAndStaleRead() throws Exception {
        RecipeNativeCache<String> cache = new RecipeNativeCache<>();
        Object world = new Object();
        AtomicLong revision = new AtomicLong(9);
        assertTrue(cache.observe(world, 9, () -> world, revision::get));
        CountDownLatch building = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<String> stale = worker.submit(() -> cache.get(world, 9, () -> {
                building.countDown();
                await(release);
                return "obsolete";
            }, ignored -> true));
            assertTrue(building.await(5, TimeUnit.SECONDS));
            cache.invalidate(revision::incrementAndGet);
            release.countDown();
            assertNull(stale.get(5, TimeUnit.SECONDS), "an in-flight old build is not handed back as current data");
            assertNull(cache.get(world, 9, () -> "must not build old revision", ignored -> true));
            assertNull(cache.read(world, 9, "stale scan"), "the render-side read path also rejects invalidated revisions");
            assertTrue(cache.observe(world, 10, () -> world, revision::get));
            assertEquals("fresh", cache.get(world, 10, () -> "fresh", ignored -> true));
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void cachedNativeValuesPreserveTypedAmountsAlternativesRepeatedSlotsAndAndFilters() {
        RecipeQuery.Value item = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:shared", 1);
        RecipeQuery.Value itemFour = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:shared", 4);
        RecipeQuery.Value fluid = new RecipeQuery.Value(RecipeQuery.Kind.FLUID, "test:shared", 500);
        RecipeQuery.Slot variable = new RecipeQuery.Slot(List.of(item, itemFour, fluid), "#test:choice", true);
        assertEquals(2, RecipeQuery.fold(List.of(variable, variable)).size(),
                "amount-distinct alternatives stay alternatives; repeated slots remain represented separately");

        RecipeQuery.Recipe target = new RecipeQuery.Recipe("recipe:test:target", "test:target", "test:type", "",
                List.of(variable, variable), List.of(new RecipeQuery.Slot(List.of(
                        new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:output", 3)), null, true)),
                "", true, true, false, List.of());
        RecipeQuery.Recipe wrongInput = new RecipeQuery.Recipe("recipe:test:other", "test:other", "test:type", "",
                List.of(new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM,
                        "test:other_input", 1)), null, true)), target.outputs(), "", true, true, false, List.of());
        RecipeQuery.Selection selected = RecipeQuery.select(List.of(target, wrongInput), null,
                new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "test:output", 1), itemFour);
        assertEquals(List.of(target), selected.matches(), "both output and ingredient predicates remain conjunctive");
        assertEquals(4, selected.matches().get(0).inputs().get(0).choices().get(1).amount());
        assertEquals(500, selected.matches().get(0).inputs().get(0).choices().get(2).amount(), "fluid is mB");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("timed out waiting for worker test latch");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("worker test interrupted", interrupted);
        }
    }
}
