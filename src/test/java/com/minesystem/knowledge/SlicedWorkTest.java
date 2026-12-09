package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SlicedWorkTest {
    private static final long MS = 1_000_000L;

    @Test
    void hundredOneMillisecondUnitsAreSlicedByAnEightMillisecondBudgetInOrder() {
        long[] now = {0};
        int[] next = {0};
        List<Integer> order = new ArrayList<>();
        SlicedWork work = new SlicedWork(() -> {
            order.add(next[0]++);
            now[0] += MS;
            return next[0] == 100;
        }, () -> now[0]);

        int steps = 0;
        int previous = 0;
        while (true) {
            assertFalse(work.done());
            boolean done = work.step(8 * MS);
            steps++;
            int processed = order.size() - previous;
            previous = order.size();
            assertTrue(processed >= 1 && processed <= 8, "units per step: " + processed);
            if (done) break;
            assertEquals(8, processed, "a full budget is used before yielding");
        }
        assertTrue(work.done());
        assertEquals(13, steps);
        assertEquals(100, order.size());
        for (int i = 0; i < 100; i++) assertEquals(i, order.get(i));
        assertEquals(100, work.unitsRun());
        assertTrue(work.step(8 * MS), "stepping a finished work stays done");
        assertEquals(100, order.size(), "no unit runs after completion");
    }

    @Test
    void aSingleUnitLongerThanTheBudgetStillCompletesInOneStep() {
        long[] now = {0};
        int[] runs = {0};
        SlicedWork work = new SlicedWork(() -> {
            runs[0]++;
            now[0] += 30 * MS;
            return true;
        }, () -> now[0]);
        assertTrue(work.step(8 * MS));
        assertEquals(1, runs[0]);
    }

    @Test
    void anOverBudgetUnitStillGuaranteesProgressPerStep() {
        long[] now = {0};
        int[] runs = {0};
        SlicedWork work = new SlicedWork(() -> {
            now[0] += 30 * MS;
            return ++runs[0] == 3;
        }, () -> now[0]);
        assertFalse(work.step(8 * MS));
        assertEquals(1, runs[0]);
        assertFalse(work.step(0));
        assertEquals(2, runs[0]);
        assertTrue(work.step(8 * MS));
        assertEquals(3, runs[0]);
    }
}
