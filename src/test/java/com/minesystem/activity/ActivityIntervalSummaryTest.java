package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityIntervalSummaryTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void intervalCountsIncludeFromExcludeToAndKeepBatchBoundaryUncertain() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        history.append(event(1, new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 100, 100, 2, 1, ActivityEvent.Source.SERVER)));
        history.append(event(2, new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 150, 250, 4, 2, ActivityEvent.Source.SERVER)));
        history.append(event(3, new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:dirt", 199, 199, 1, 1, ActivityEvent.Source.SERVER)));
        ActivityIntervalSummary result = history.query(100, 200);
        assertEquals(6, result.eventCounts().get(new ActivityIntervalSummary.EventKey(
                ActivityEvent.Kind.BREAK, "minecraft:stone", ActivityEvent.Source.SERVER)).amount(),
                "a boundary-overlapping event batch contributes its whole amount");
        assertEquals(1, result.eventCounts().get(new ActivityIntervalSummary.EventKey(
                ActivityEvent.Kind.BREAK, "minecraft:dirt", ActivityEvent.Source.SERVER)).occurrences());
        assertTrue(result.boundaryUncertain());
    }

    @Test
    void movementUsesOnlyContiguousValidFullyContainedPairsAndSufficientStatistics() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        history.append(environment(1, sample(1_000, 0, 64, 0, false)));
        history.append(environment(2, sample(6_000, 3, 68, 4, false)));
        history.append(environment(3, sample(11_000, 3, 68, 4, false)));
        ActivityIntervalSummary summary = history.query(1_000, 11_001);
        assertEquals(2, summary.movementPairs());
        assertEquals(Math.sqrt(41), summary.distance3d(), 1e-9);
        assertEquals(5.0, summary.horizontalDistance(), 1e-9);
        assertEquals(10_000, summary.observedMillis());
        assertEquals(4, summary.ascent(), 1e-9);
        assertTrue(summary.transitions().containsKey(new ActivityIntervalSummary.TransitionKey("footBlock", "minecraft:stone", "minecraft:dirt")));
        assertEquals(0.0, history.query(6_000, 11_001).horizontalDistance(), 1e-9,
                "pair crossing the query start is excluded instead of interpolated");
    }

    @Test
    void gapsDiscontinuitiesLongIntervalsAndJumpsBreakContinuity() {
        ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        history.append(environment(1, sample(1_000, 0, 64, 0, false)));
        history.append(ActivityHistoryEntry.gap(SESSION, 2, 2_000, ActivityHistoryEntry.Gap.NETWORK));
        history.append(environment(3, sample(3_000, 1, 64, 0, false)));
        history.append(environment(4, sample(30_000, 200, 64, 0, false)));
        ActivityIntervalSummary result = history.query(0, 40_000);
        assertEquals(0, result.movementPairs());
        assertTrue(result.incomplete());
        assertTrue(result.boundaryUncertain());
    }

    @Test
    void disjointMergeIsDeterministicAndRejectsOverlap() {
        ActivityHistory h = new ActivityHistory(ActivityHistoryArchive.empty());
        h.append(event(1, new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 10, 10, 0, 1, ActivityEvent.Source.SERVER)));
        h.append(event(2, new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 30, 30, 0, 2, ActivityEvent.Source.SERVER)));
        ActivityIntervalSummary first = h.query(0, 20), second = h.query(22, 40);
        assertEquals(3, first.merge(second).eventCounts().values().iterator().next().occurrences());
        assertTrue(first.merge(second).incomplete(), "real unobserved temporal hole remains explicitly incomplete");
        assertThrows(IllegalArgumentException.class, () -> first.merge(h.query(10, 30)));
    }

    private static ActivityHistoryEntry event(long sequence, ActivityEvent event) { return ActivityHistoryEntry.event(SESSION, sequence, event); }
    private static ActivityHistoryEntry environment(long sequence, ActivityEnvironmentSample sample) { return ActivityHistoryEntry.environment(SESSION, sequence, sample); }
    private static ActivityEnvironmentSample sample(long at, double x, double y, double z, boolean discontinuity) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains", x, y, z, x < 1 ? "minecraft:stone" : "minecraft:dirt",
                ActivityEnvironmentSample.Sky.VISIBLE, ActivityEnvironmentSample.StructureStatus.KNOWN,
                List.of("minecraft:village"), ActivityEvent.Source.CLIENT, discontinuity);
    }
}
