package com.minesystem.conditions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The detection pass cache belongs to the thread running the pass.
 *
 * <p>Written because the game crashed: {@code Targets.passCounts} was one static {@code HashMap},
 * while a pass runs on the render thread (the client tick) <em>and</em> on the server thread
 * (gameplay events - crafting, a kill). One thread's {@code clear()} landed inside the other's
 * {@code computeIfAbsent}, and {@code HashMap} threw {@code ConcurrentModificationException} in the
 * middle of a tick. FTB's own copy of this idea is an instance field on a per-team listener, so it
 * never had the problem; sharing a single map across threads is what introduced it.
 *
 * <p>Deterministic rather than a race to be won by repetition: the counting thread is parked inside
 * its mapping function, where {@code HashMap.computeIfAbsent} is documented to fail if the map is
 * modified, and the other thread clears at exactly that moment. Against a shared map this fails
 * every run; the repetition below is only there to make the point visible in the assertion.
 */
class TargetsPassCacheTest {

    private static final int SHARED = 3;

    @Test
    void clearingAPassOnOneThreadCannotBreakAnInFlightPassOnAnother() throws Exception {
        CountDownLatch counting = new CountDownLatch(1);
        CountDownLatch cleared = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        // The pass being run, parked inside its own mapping function.
        Thread pass = new Thread(() -> {
            Targets.beginPass();
            try {
                Targets.countItemsCached(null, "minecraft:stone", () -> {
                    counting.countDown();
                    await(cleared);
                    return SHARED;
                });
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        }, "test-pass");
        pass.start();

        assertTrue(counting.await(5, TimeUnit.SECONDS), "the counting thread must reach its supplier");

        // The other thread starts its own pass while that one is mid-computation. With a shared
        // map this clear() is the modification HashMap.computeIfAbsent refuses.
        Thread other = new Thread(Targets::beginPass, "test-other-pass");
        other.start();
        other.join(5000);
        cleared.countDown();
        pass.join(5000);

        Throwable thrown = failure.get();
        assertTrue(thrown == null,
                "a pass on another thread must not disturb this one, but it threw: " + thrown);
    }

    @Test
    void oneThreadsCacheSurvivesAnotherThreadsPass() {
        // The isolation the crash was about, checked without any concurrency: what one thread
        // cached must still be there after another thread has started and finished a pass.
        Targets.beginPass();
        assertEquals(SHARED, Targets.countItemsCached(null, "minecraft:stone", () -> SHARED));

        Thread other = new Thread(() -> {
            Targets.beginPass();
            Targets.countItemsCached(null, "minecraft:dirt", () -> 7);
            Targets.beginPass();   // and its pass ends, clearing only its own
        }, "test-other-pass");
        other.start();
        join(other);

        // The count must come from the cache, so the supplier is never consulted again.
        assertEquals(SHARED, Targets.countItemsCached(null, "minecraft:stone", () -> 99),
                "another thread's pass must not clear this thread's cache");
    }

    @Test
    void aPassStartsEmptyOnItsOwnThread() {
        Targets.beginPass();
        assertEquals(SHARED, Targets.countItemsCached(null, "minecraft:stone", () -> SHARED));
        Targets.beginPass();
        // A fresh pass re-counts: that is the whole point of the cache being per-pass, and it is
        // what a player picking the item up mid-session depends on.
        assertEquals(5, Targets.countItemsCached(null, "minecraft:stone", () -> 5));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}