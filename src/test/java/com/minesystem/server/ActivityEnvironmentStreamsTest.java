package com.minesystem.server;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityEnvironmentStreamsTest {
    @Test void disabledStreamIsSilentAndCadenceStartsAtEnable() {
        ActivityEnvironmentStreams.Registry registry = new ActivityEnvironmentStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        assertFalse(registry.subscribe(player, token, false, connection, 0));
        assertEquals(List.of(), registry.poll(5_000));
        assertTrue(registry.subscribe(player, token, true, connection, 10));
        assertEquals(List.of(), registry.poll(5_009));
        List<ActivityEnvironmentStreams.Emission> first = registry.poll(5_010);
        assertEquals(1, first.size());
        assertEquals(1, first.get(0).sequence());
        assertEquals(connection, first.get(0).connection());
    }

    @Test void idempotentRenewalKeepsCadenceButTokenReplacementStartsNewSequence() {
        ActivityEnvironmentStreams.Registry registry = new ActivityEnvironmentStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object connection = new Object();
        assertTrue(registry.subscribe(player, token, true, connection, 0));
        assertTrue(registry.subscribe(player, token, true, connection, 4_000));
        assertEquals(List.of(), registry.poll(4_999));
        assertEquals(1, registry.poll(5_000).get(0).sequence(), "renewal must not postpone the due sample");
        assertTrue(registry.subscribe(player, token, true, connection, 6_000));
        assertEquals(List.of(), registry.poll(9_999));
        assertEquals(2, registry.poll(10_000).get(0).sequence());

        UUID replacement = UUID.randomUUID();
        assertTrue(registry.subscribe(player, replacement, true, connection, 10_001));
        assertEquals(List.of(), registry.poll(15_000));
        ActivityEnvironmentStreams.Emission restarted = registry.poll(15_001).get(0);
        assertEquals(replacement, restarted.token());
        assertEquals(1, restarted.sequence());
    }

    @Test void disableRequiresMatchingTokenAndExactConnectionAndExpiryIsAtSixtySeconds() {
        ActivityEnvironmentStreams.Registry registry = new ActivityEnvironmentStreams.Registry();
        UUID player = UUID.randomUUID(), token = UUID.randomUUID();
        Object owner = new Object(), other = new Object();
        assertTrue(registry.subscribe(player, token, true, owner, 100));
        assertFalse(registry.subscribe(player, UUID.randomUUID(), false, owner, 101));
        assertFalse(registry.subscribe(player, token, false, other, 101));
        assertEquals(1, registry.size());
        assertTrue(registry.subscribe(player, token, true, owner, 50_000));
        assertEquals(1, registry.poll(54_999).get(0).sequence());
        assertEquals(1, registry.size());
        assertEquals(2, registry.poll(109_999).get(0).sequence());
        assertTrue(registry.poll(110_000).isEmpty());
        assertEquals(0, registry.size());
        assertFalse(registry.subscribe(player, token, false, owner, 110_001));
    }

    @Test void capacityAndSequenceExhaustionRetireWithoutWrapOrUnboundedState() {
        ActivityEnvironmentStreams.Registry registry = new ActivityEnvironmentStreams.Registry();
        Object connection = new Object();
        for (int i = 0; i < ActivityEnvironmentStreams.MAX_STREAMS; i++)
            assertTrue(registry.subscribe(new UUID(0, i + 1L), UUID.randomUUID(), true, connection, 0));
        assertEquals(ActivityEnvironmentStreams.MAX_STREAMS, registry.size());
        assertEquals(ActivityEnvironmentStreams.MAX_STREAMS, registry.active().size());
        assertTrue(registry.active().stream().allMatch(entry -> entry.connection() == connection));
        assertFalse(registry.subscribe(UUID.randomUUID(), UUID.randomUUID(), true, connection, 0));

        UUID last = new UUID(0, ActivityEnvironmentStreams.MAX_STREAMS);
        assertTrue(registry.setSequenceForTest(last, Long.MAX_VALUE - 1));
        List<ActivityEnvironmentStreams.Emission> lastSequence = registry.poll(5_000);
        ActivityEnvironmentStreams.Emission lastEmission = lastSequence.stream()
                .filter(e -> e.playerId().equals(last)).findFirst().orElseThrow();
        assertEquals(Long.MAX_VALUE, lastEmission.sequence());
        registry.poll(10_000);
        assertEquals(ActivityEnvironmentStreams.MAX_STREAMS - 1, registry.size());
        assertTrue(registry.subscribe(last, UUID.randomUUID(), true, connection, 10_001));
        assertEquals(1, registry.poll(15_001).stream().filter(e -> e.playerId().equals(last)).findFirst().orElseThrow().sequence());
    }

    @Test void logoutAndServerStopSeamsClearAllVolatileState() {
        ActivityEnvironmentStreams.Registry registry = new ActivityEnvironmentStreams.Registry();
        Object connection = new Object();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        registry.subscribe(a, UUID.randomUUID(), true, connection, 0);
        registry.subscribe(b, UUID.randomUUID(), true, connection, 0);
        registry.remove(a);
        assertEquals(1, registry.size());
        registry.clear();
        assertEquals(0, registry.size());
    }
}
