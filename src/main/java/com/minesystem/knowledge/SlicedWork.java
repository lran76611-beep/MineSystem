package com.minesystem.knowledge;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * JEI-free time-budgeted slicing. Each call to {@link #step(long)} runs whole work units until the
 * budget is spent (always at least one unit, so progress is guaranteed) and reports completion.
 * Used to split one long client-thread read into several short hops.
 */
final class SlicedWork {
    private final BooleanSupplier unit;
    private final LongSupplier clock;
    private boolean done;
    private int unitsRun;

    /** @param unit runs exactly one work unit and returns true when no work remains afterwards */
    SlicedWork(BooleanSupplier unit) { this(unit, System::nanoTime); }

    SlicedWork(BooleanSupplier unit, LongSupplier clock) {
        this.unit = unit;
        this.clock = clock;
    }

    /** Runs units until {@code budgetNanos} elapsed or the work is done; returns true when done. */
    boolean step(long budgetNanos) {
        if (done) return true;
        long started = clock.getAsLong();
        do {
            done = unit.getAsBoolean();
            unitsRun++;
        } while (!done && clock.getAsLong() - started < budgetNanos);
        return done;
    }

    boolean done() { return done; }

    int unitsRun() { return unitsRun; }
}
