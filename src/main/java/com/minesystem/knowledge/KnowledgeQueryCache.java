package com.minesystem.knowledge;

import java.util.function.Predicate;
import java.util.function.Supplier;

/** A single-entry identity/generation cache for immutable client registry snapshots. */
final class KnowledgeQueryCache<T> {
    private Object owner;
    private long generation;
    private long revision;
    private T value;
    private boolean populated;

    synchronized T get(Object owner, long generation, long revision,
                       Supplier<T> builder, Predicate<T> cacheable) {
        if (populated && this.owner == owner && this.generation == generation && this.revision == revision) {
            return value;
        }
        T built = builder.get();
        if (built != null && cacheable.test(built)) {
            this.owner = owner;
            this.generation = generation;
            this.revision = revision;
            this.value = built;
            this.populated = true;
        } else {
            clear();
        }
        return built;
    }

    synchronized void invalidate() {
        clear();
    }

    private void clear() {
        owner = null;
        value = null;
        populated = false;
        generation = 0;
        revision = 0;
    }
}
