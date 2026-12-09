package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryEntryTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void factoriesUsePayloadTimeAndIdentityIsSessionSequence() {
        ActivityEvent event = new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 10, 25, 2, 1, ActivityEvent.Source.SERVER);
        ActivityHistoryEntry row = ActivityHistoryEntry.event(SESSION, 1, event);
        assertEquals(25, row.recordedAt());
        assertTrue(row.sameIdentity(ActivityHistoryEntry.gap(SESSION, 1, 99, ActivityHistoryEntry.Gap.IO)));
        ActivityEnvironmentSample sample = sample(40, false);
        assertEquals(40, ActivityHistoryEntry.environment(SESSION, 2, sample).recordedAt());
    }

    @Test
    void rejectsAmbiguousPayloadsInvalidSequenceAndFuturePayload() {
        ActivityEvent event = new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 10, 11, 0, 1, ActivityEvent.Source.SERVER);
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryEntry(SESSION, 0, 11, event, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryEntry(SESSION, 1, 10, event, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryEntry(SESSION, 1, 11, event, sample(10, false), null));
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryEntry(SESSION, 1, 11, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ActivityHistoryEntry(SESSION, 1, 11, event, null, ActivityHistoryEntry.Gap.NETWORK));
        assertThrows(NullPointerException.class, () -> ActivityHistoryEntry.gap(SESSION, 2, 1, null));
    }

    private static ActivityEnvironmentSample sample(long at, boolean discontinuity) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "unknown", 1, 64, 2, "unknown",
                ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.CLIENT, discontinuity);
    }
}
