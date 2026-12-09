package com.minesystem.server;

import com.minesystem.activity.ActivityEvent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityStreamsTest {
    @Test void renewalPreservesPendingSequenceAndReplacementResetsIt() {
        ActivityStreams.Registry registry = new ActivityStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        assertTrue(registry.subscribe(player, token, true, connection, 0));
        assertTrue(registry.record(player, connection, fact("minecraft:stone", 10, 1, 1), 10));
        assertTrue(registry.subscribe(player, token, true, connection, 500));
        assertEquals(0, registry.flushDue(999).size());
        List<ActivityStreams.Emission> first = registry.flushDue(1_000);
        assertEquals(1, first.size());
        assertEquals(1, first.get(0).sequence());
        assertEquals(1, first.get(0).events().size());

        assertTrue(registry.subscribe(player, token, true, connection, 1_100));
        assertTrue(registry.record(player, connection, fact("minecraft:stone", 1_200, 2, 1), 1_200));
        assertTrue(registry.subscribe(player, token, true, connection, 1_500));
        List<ActivityStreams.Emission> second = registry.flushDue(2_000);
        assertEquals(1, second.size());
        assertEquals(2, second.get(0).sequence());
        assertEquals("minecraft:stone", second.get(0).events().get(0).subject());
        assertTrue(registry.record(player, connection, fact("minecraft:stone", 2_100, 3, 1), 2_100));
        UUID replacement = UUID.randomUUID();
        assertTrue(registry.subscribe(player, replacement, true, connection, 2_200));
        assertEquals(0, registry.flushDue(3_200).size());
        assertTrue(registry.record(player, connection, fact("minecraft:dirt", 3_201, 1, 1), 3_201));
        List<ActivityStreams.Emission> reset = registry.flushDue(4_200);
        assertEquals(1, reset.size());
        assertEquals(replacement, reset.get(0).token());
        assertEquals(1, reset.get(0).sequence());
        assertEquals("minecraft:dirt", reset.get(0).events().get(0).subject());
    }

    @Test void disableRequiresCurrentTokenAndConnectionOwner() {
        ActivityStreams.Registry registry = new ActivityStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object owner = new Object(), otherOwner = new Object();
        assertTrue(registry.subscribe(player, token, true, owner, 0));
        assertFalse(registry.subscribe(player, UUID.randomUUID(), false, owner, 1));
        assertFalse(registry.subscribe(player, token, false, otherOwner, 1));
        assertEquals(1, registry.size());
        assertTrue(registry.record(player, owner, fact("minecraft:stone", 2, 1, 1), 2));
        assertFalse(registry.record(player, otherOwner, fact("minecraft:stone", 2, 1, 1), 2));
        assertTrue(registry.subscribe(player, token, false, owner, 3));
        assertEquals(0, registry.size());
        assertFalse(registry.record(player, owner, fact("minecraft:stone", 4, 1, 1), 4));
    }

    @Test void subscriptionsExpireAtSixtySecondsAndLogoutClearsState() {
        ActivityStreams.Registry registry = new ActivityStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        assertTrue(registry.subscribe(player, token, true, connection, 10));
        assertTrue(registry.subscribe(player, token, true, connection, 50_000));
        assertTrue(registry.record(player, connection, fact("minecraft:stone", 50_001, 1, 1), 50_001));
        assertEquals(1, registry.flushDue(51_000).size());
        assertEquals(0, registry.flushDue(109_999).size());
        assertEquals(1, registry.size());
        assertEquals(0, registry.flushDue(110_000).size());
        assertEquals(0, registry.size());

        registry.subscribe(player, token, true, connection, 120_000);
        registry.remove(player);
        assertEquals(0, registry.size());
        registry.subscribe(player, token, true, connection, 120_000);
        registry.clear();
        assertEquals(0, registry.size());
    }

    @Test void topicAndBatchOverflowStayBoundedAndMarkCoverageIncomplete() {
        ActivityStreams.Registry registry = new ActivityStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        registry.subscribe(player, token, true, connection, 0);
        for (int i = 0; i < 64; i++) {
            assertTrue(registry.record(player, connection, fact("test:item_" + i, 1, 1, 1), 1));
        }
        assertFalse(registry.record(player, connection, fact("test:overflow", 1, 1, 1), 1));
        assertTrue(registry.record(player, connection, fact("test:item_0", 2,
                ActivityEvent.MAX_COUNT, ActivityEvent.MAX_COUNT), 2));
        List<ActivityStreams.Emission> emitted = registry.flushDue(1_000);
        assertEquals(1, emitted.size());
        assertEquals(64, emitted.get(0).events().size());
        assertTrue(emitted.get(0).incomplete());
        ActivityEvent capped = emitted.get(0).events().get(0);
        assertEquals(ActivityEvent.MAX_COUNT, capped.amount());
        assertEquals(ActivityEvent.MAX_COUNT, capped.occurrences());
        assertTrue(emitted.get(0).events().stream().noneMatch(event -> event.subject().equals("test:overflow")));
        assertTrue(registry.record(player, connection, fact("test:later", 1_001, 1, 1), 1_001));
        assertEquals(0, registry.flushDue(1_999).size());
        assertEquals(1, registry.flushDue(2_000).size());
    }

    @Test void clientFactsCannotEnterServerStream() {
        ActivityStreams.Registry registry = new ActivityStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        registry.subscribe(player, token, true, connection, 0);
        ActivityEvent local = new ActivityEvent(ActivityEvent.Kind.PICKUP, "minecraft:stone", 1, 1, 1, 1,
                ActivityEvent.Source.CLIENT);
        assertFalse(registry.record(player, connection, local, 1));
        assertEquals(0, registry.flushDue(1_000).size());
    }

    private static ActivityEvent fact(String subject, long time, long amount, long occurrences) {
        return new ActivityEvent(ActivityEvent.Kind.PICKUP, subject, time, time, amount, occurrences,
                ActivityEvent.Source.SERVER);
    }
}
