package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ActivityAccumulatorTest {
    @Test
    void aggregatesByTopicAndMinuteWithoutCombiningQuantityWithOccurrences() {
        ActivityAccumulator accumulator = new ActivityAccumulator(0);
        accumulator.add(event(ActivityEvent.Kind.BREAK, "minecraft:stone", 10_000, 4, 2), 10_100);
        accumulator.add(event(ActivityEvent.Kind.BREAK, "minecraft:stone", 20_000, 3, 1), 20_100);
        accumulator.add(event(ActivityEvent.Kind.BREAK, "minecraft:stone", 61_000, 5, 4), 61_100);

        ActivitySnapshot snapshot = accumulator.snapshot(61_100);
        assertEquals(1, snapshot.totals().size());
        assertEquals(12, snapshot.totals().get(0).amount());
        assertEquals(7, snapshot.totals().get(0).occurrences());
        assertEquals(2, snapshot.recent().size());
        assertEquals(7, snapshot.recent().get(0).amount());
        assertEquals(3, snapshot.recent().get(0).occurrences());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.recent().add(snapshot.recent().get(0)));
    }

    @Test
    void conservativelyDropsMinuteBucketCrossingRollingWindowBoundary() {
        ActivityAccumulator accumulator = new ActivityAccumulator(0);
        accumulator.add(event(ActivityEvent.Kind.EXPLORE, "minecraft:plains", 999, 5_000, 1), 1_000);
        accumulator.add(event(ActivityEvent.Kind.EXPLORE, "minecraft:plains", 1_001, 5_000, 1), 1_002);

        ActivitySnapshot snapshot = accumulator.snapshot(1_801_000);
        assertTrue(snapshot.recent().isEmpty(), "cannot claim exact in-window duration from a mixed bucket");
        assertEquals(10_000, snapshot.totals().get(0).amount());
        assertTrue(snapshot.incomplete());
    }

    @Test
    void expiresOldFactsAndRejectsFutureOrRollbackTimestampsTruthfully() {
        ActivityAccumulator accumulator = new ActivityAccumulator(0);
        accumulator.add(event(ActivityEvent.Kind.OPEN, "minecraft:chest", 10, 0, 1), 10);
        assertTrue(accumulator.snapshot(9).incomplete(), "clock rollback is visible");
        accumulator.add(event(ActivityEvent.Kind.OPEN, "minecraft:chest", 20, 0, 1), 15);
        assertEquals(1, accumulator.snapshot(15).totals().get(0).occurrences(), "future observation is rejected");

        ActivityAccumulator old = new ActivityAccumulator(0);
        old.add(event(ActivityEvent.Kind.PICKUP, "minecraft:apple", 10, 1, 1), 10);
        assertTrue(old.snapshot(1_800_011).recent().isEmpty());
        ActivitySnapshot ended = old.finish(1_800_012);
        assertTrue(ended.endedAt() >= ended.startedAt());
        assertTrue(ended.totals().size() == 1, "session total survives recent expiry");
    }

    @Test
    void topicAndRecentCapsMarkCoverageIncomplete() {
        ActivityAccumulator topics = new ActivityAccumulator(0);
        for (int i = 0; i < 65; i++) {
            topics.add(event(ActivityEvent.Kind.PICKUP, "item:" + i, 1, 1, 1), 1);
        }
        assertEquals(64, topics.snapshot(1).totals().size());
        assertTrue(topics.snapshot(1).incomplete());

        ActivityAccumulator buckets = new ActivityAccumulator(0);
        for (int minute = 0; minute < 5; minute++) {
            for (int topic = 0; topic < 64; topic++) {
                long time = minute * 60_000L + 1;
                buckets.add(event(ActivityEvent.Kind.CRAFT, "item:" + topic, time, 1, 1), time);
            }
        }
        ActivitySnapshot capped = buckets.snapshot(300_001);
        assertEquals(256, capped.recent().size());
        assertEquals(64, capped.totals().size());
        assertTrue(capped.incomplete());
    }

    @Test
    void saturationMarksIncompleteAndExplorationAmountRemainsSampledMillis() {
        ActivityAccumulator accumulator = new ActivityAccumulator(0);
        accumulator.add(event(ActivityEvent.Kind.EXPLORE, "minecraft:forest", 1, ActivityEvent.MAX_COUNT, ActivityEvent.MAX_COUNT), 1);
        accumulator.add(event(ActivityEvent.Kind.EXPLORE, "minecraft:forest", 2, 1, 1), 2);
        ActivitySnapshot snapshot = accumulator.snapshot(2);
        assertEquals(ActivityEvent.MAX_COUNT, snapshot.totals().get(0).amount());
        assertEquals(ActivityEvent.MAX_COUNT, snapshot.totals().get(0).occurrences());
        assertTrue(snapshot.incomplete());
    }

    private static ActivityEvent event(ActivityEvent.Kind kind, String subject, long time, long amount, long occurrences) {
        return new ActivityEvent(kind, subject, time, time, amount, occurrences, ActivityEvent.Source.CLIENT);
    }
}
