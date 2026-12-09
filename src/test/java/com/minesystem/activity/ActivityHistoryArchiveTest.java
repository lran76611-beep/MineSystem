package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryArchiveTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void archiveDeduplicatesByImmutableIdentityAndSortsDeterministically() {
        ActivityHistoryEntry late = gap(A, 2, 20);
        ActivityHistoryEntry early = gap(B, 1, 10);
        ActivityHistoryArchive archive = new ActivityHistoryArchive(List.of(late, early, late), false, 0);
        assertEquals(List.of(early, late), archive.raw());
        assertThrows(UnsupportedOperationException.class, () -> archive.raw().clear());
    }

    @Test
    void conflictingDuplicateMarksCoverageIncompleteAndBoundsRows() {
        ActivityHistoryEntry first = gap(A, 1, 10);
        ActivityHistoryEntry second = gap(A, 1, 11);
        assertTrue(new ActivityHistoryArchive(List.of(first, second), false, 0).incomplete());
        assertThrows(IllegalArgumentException.class, () -> {
            ArrayList<ActivityHistoryEntry> tooMany = new ArrayList<>();
            for (int i = 1; i <= ActivityHistoryArchive.MAX_RAW_ROWS + 1; i++) tooMany.add(gap(A, i, i));
            new ActivityHistoryArchive(tooMany, false, 0);
        });
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryArchive(List.of(), false, -1));
    }

    @Test
    void emptyArchiveHasNoImpliedCoverageOrEviction() {
        assertEquals(new ActivityHistoryArchive(List.of(), false, 0), ActivityHistoryArchive.empty());
    }

    private static ActivityHistoryEntry gap(UUID session, long sequence, long at) {
        return ActivityHistoryEntry.gap(session, sequence, at, ActivityHistoryEntry.Gap.INTERRUPTED);
    }
}
