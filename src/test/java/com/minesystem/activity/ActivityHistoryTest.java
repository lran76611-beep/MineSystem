package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void identityDedupAndCapacityRejectWithoutDroppingUncommittedRows() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        ActivityHistoryEntry row = gap(1, 10);
        assertTrue(history.append(row));
        assertTrue(history.append(row));
        assertFalse(history.append(gap(1, 11)));
        assertTrue(history.snapshot().incomplete());
        assertEquals(List.of(row), history.snapshot().raw());
    }

    @Test
    void loadedArchiveAddsOlderRowsWithoutReplacingNewLiveRows() {
        ActivityHistoryEntry live = gap(2, 20);
        ActivityHistoryEntry old = gap(1, 10);
        ActivityHistory history = new ActivityHistory(new ActivityHistoryArchive(List.of(live), false, 0));
        history.merge(new ActivityHistoryArchive(List.of(old, gap(2, 21)), false, 0));
        assertEquals(2, history.snapshot().raw().size());
        assertEquals(live, history.snapshot().raw().get(1));
        assertTrue(history.snapshot().incomplete(), "conflicting immutable identity is not overwritten");
    }

    @Test
    void acknowledgeRemovesOnlySubmittedRowsNotPresentInCommittedAndKeepsConcurrentAppend() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        ActivityHistoryEntry first = gap(1, 10), second = gap(2, 20);
        history.append(first); history.append(second);
        ActivityHistoryArchive submitted = history.snapshot();
        ActivityHistoryEntry concurrent = gap(3, 30);
        history.append(concurrent);
        ActivityHistoryArchive committed = new ActivityHistoryArchive(List.of(first), false, 0);
        history.acknowledge(submitted, committed);
        assertEquals(List.of(first, concurrent), history.snapshot().raw());
    }

    @Test
    void eventBatchBoundaryAndMovementDiscontinuityRemainHonest() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        history.append(ActivityHistoryEntry.event(SESSION, 1,
                new ActivityEvent(ActivityEvent.Kind.OPEN, "minecraft:chest", 90, 110, 0, 1, ActivityEvent.Source.SERVER)));
        history.append(ActivityHistoryEntry.environment(SESSION, 2, sample(120, 0, false)));
        history.append(ActivityHistoryEntry.environment(SESSION, 3, sample(5_120, 2, false)));
        ActivityIntervalSummary summary = history.query(100, 5_121);
        assertTrue(summary.boundaryUncertain());
        assertEquals(1, summary.movementPairs());
        assertEquals(2.0, summary.horizontalDistance(), 1e-9);
    }

    @Test
    void fullRawBoundRejectsNewRowAndMarksIncomplete() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        for (int i = 1; i <= ActivityHistoryArchive.MAX_RAW_ROWS; i++) {
            assertTrue(history.append(gap(i, i)));
        }
        assertFalse(history.append(gap(ActivityHistoryArchive.MAX_RAW_ROWS + 1L, ActivityHistoryArchive.MAX_RAW_ROWS + 1L)));
        assertEquals(ActivityHistoryArchive.MAX_RAW_ROWS, history.snapshot().raw().size());
        assertTrue(history.snapshot().incomplete());
    }

    private static ActivityHistoryEntry gap(long sequence, long at) {
        return ActivityHistoryEntry.gap(SESSION, sequence, at, ActivityHistoryEntry.Gap.IO);
    }
    private static ActivityEnvironmentSample sample(long at, double x, boolean discontinuity) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains", x, 64, 0, "minecraft:stone",
                ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.PARTIAL,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, discontinuity);
    }
}
