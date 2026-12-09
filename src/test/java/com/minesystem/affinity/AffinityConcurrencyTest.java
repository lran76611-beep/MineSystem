package com.minesystem.affinity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Affinity is written from two threads, so its reads and updates must not interleave.
 *
 * <p>{@code GoalTracker.complete} grants affinity as part of finishing a node, and completion is
 * reached from both the render thread (the client tick) and the server thread (gameplay events).
 * {@link Affinity#apply} is a read-modify-write - it reads the dimension, adds the delta, writes it
 * back - so two threads interleaving there lose one of the two updates. That is quieter than the
 * shared-map crash it shares a cause with, which is exactly why it is worth a test: a missed update
 * leaves no stack trace, only a relationship that does not quite add up.
 */
class AffinityConcurrencyTest {

    @Test
void concurrentApplicationsAllLand() throws Exception {
        Affinity affinity = new Affinity();
        int threads = 4;
        int each = 2000;
        // All threads raise the SAME dimension, which is the whole point: one dimension per thread
        // would give every thread its own uncontended key and the test would pass with no lock at
        // all. Contention on one key is what a lost update needs.
        String dimension = Affinity.CLOSENESS;

        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] workers = new Thread[threads];
        long[] claimed = new long[threads];
        for (int t = 0; t < threads; t++) {
            final int id = t;
            workers[t] = new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    long sum = 0;
                    for (int i = 0; i < each; i++) sum += affinity.apply(dimension, 1);
                    claimed[id] = sum;
                } catch (Throwable thrown) {
                    failure.compareAndSet(null, thrown);
                }
            }, "test-affinity-" + t);
            workers[t].start();
        }
        start.countDown();
        for (Thread worker : workers) worker.join(15000);

        assertNull(failure.get(), "no apply may throw: " + failure.get());

        // The invariant is not "every increment is visible" - the value is clamped to MAX, so it
        // stops rising - but that the changes reported as applied are exactly the changes that
        // happened. apply() is a read-modify-write: two threads interleaving both read the same
        // value, both compute the same successor, and both report a step that the other overwrote.
        // The sum of the reported steps then exceeds the final value, which no amount of clamping
        // explains.
        long reported = 0;
        for (long sum : claimed) reported += sum;
        assertEquals(affinity.get(dimension), reported,
                "the steps reported as applied must be the steps that landed (clamped at "
                        + Affinity.MAX + ", so the sum must equal the value)");
        assertEquals(Affinity.MAX, affinity.get(dimension),
                "with " + (threads * each) + " increments the dimension must reach the cap");
    }

    @Test
    void aSnapshotIsNotAffectedByLaterWrites() {
        Affinity affinity = new Affinity();
        affinity.apply(Affinity.TRUST, 5);
        var snapshot = affinity.snapshot();
        affinity.apply(Affinity.TRUST, 5);

        // A snapshot is a copy: it is handed to the prompt and the UI, which must not see it
        // change under them.
        assertEquals(5, snapshot.get(Affinity.TRUST));
        assertEquals(10, affinity.get(Affinity.TRUST));
    }

    @Test
    void concurrentSnapshotsAndUpdatesDoNotThrow() throws Exception {
        // Serialising the copy against the update is the other half: an unsynchronised copy of a
        // map being written on another thread throws the same ConcurrentModificationException.
        Affinity affinity = new Affinity();
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                start.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < 4000; i++) affinity.apply(Affinity.FAMILIARITY, 1);
            } catch (Throwable thrown) {
                failure.compareAndSet(null, thrown);
            }
        }, "test-writer");
        Thread reader = new Thread(() -> {
            try {
                start.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < 4000; i++) affinity.snapshot();
            } catch (Throwable thrown) {
                failure.compareAndSet(null, thrown);
            }
        }, "test-reader");
        writer.start();
        reader.start();
        start.countDown();
        writer.join(15000);
        reader.join(15000);

        assertTrue(failure.get() == null, "snapshot and update must coexist: " + failure.get());
    }
}