package com.minesystem.knowledge;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Single-entry cache whose builds run outside the lifecycle lock and publish only for the observed world/revision. */
final class RecipeNativeCache<T> {
    private record Entry<T>(Object owner, long revision, T value) { }

    private static final class Flight<T> {
        final Object owner;
        final long revision;
        final CompletableFuture<T> result = new CompletableFuture<>();

        Flight(Object owner, long revision) {
            this.owner = owner;
            this.revision = revision;
        }
    }

    private final Object lifecycle = new Object();
    private Object currentOwner;
    private long currentRevision;
    private boolean observed;
    private Entry<T> entry;
    private Flight<T> flight;

    /** Records a live client-thread snapshot; delayed owner or revision observations are rejected. */
    boolean observe(Object owner, long revision, Supplier<?> liveOwner, LongSupplier liveRevision) {
        synchronized (lifecycle) {
            if (liveOwner.get() != owner || liveRevision.getAsLong() != revision) return false;
            if (!observed || currentOwner != owner || currentRevision != revision) entry = null;
            currentOwner = owner;
            currentRevision = revision;
            observed = true;
            return true;
        }
    }

    /** Returns only a published value (or the caller's current partial scan), never waits for a build. */
    T read(Object owner, long revision, T uncached) {
        synchronized (lifecycle) {
            if (!isCurrent(owner, revision)) return null;
            return matches(owner, revision) ? entry.value() : uncached;
        }
    }


    /** Returns a current cached value or shares one in-flight build; obsolete results are never published. */
    T get(Object owner, long revision, Supplier<T> builder, Predicate<T> reusable) {
        Flight<T> selected;
        boolean build;
        synchronized (lifecycle) {
            if (!isCurrent(owner, revision)) return null;
            if (matches(owner, revision)) return entry.value();
            if (flight != null && flight.owner == owner && flight.revision == revision) {
                selected = flight;
                build = false;
            } else {
                selected = new Flight<>(owner, revision);
                flight = selected;
                build = true;
            }
        }

        if (!build) {
            T shared;
            try {
                shared = selected.result.join();
            } catch (CompletionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error error) throw error;
                throw failure;
            }
            synchronized (lifecycle) {
                if (!isCurrent(owner, revision)) return null;
                return matches(owner, revision) ? entry.value() : shared;
            }
        }

        T built;
        boolean retain;
        try {
            built = builder.get();
            retain = built != null && reusable.test(built);
        } catch (RuntimeException | Error failure) {
            synchronized (lifecycle) {
                selected.result.completeExceptionally(failure);
                if (flight == selected) flight = null;
            }
            throw failure;
        }
        synchronized (lifecycle) {
            boolean current = isCurrent(owner, revision);
            T published = current ? built : null;
            if (current && retain) entry = new Entry<>(owner, revision, built);
            selected.result.complete(published);
            if (flight == selected) flight = null;
            return published;
        }
    }

    /** Revision advancement and clearing are atomic with a build's short publication check. */
    void invalidate(LongSupplier advanceRevision) {
        synchronized (lifecycle) {
            currentRevision = advanceRevision.getAsLong();
            entry = null;
        }
    }

    private boolean isCurrent(Object owner, long revision) {
        return observed && currentOwner == owner && currentRevision == revision;
    }

    private boolean matches(Object owner, long revision) {
        return entry != null && entry.owner() == owner && entry.revision() == revision;
    }
}
