package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardShareRequestsTest {
    @Test void acceptanceIsNotSuccessAndOnlyTheMatchingReplyCompletesOnce() {
        CardShareRequests requests = new CardShareRequests();
        Object connection = new Object();
        List<Boolean> results = new ArrayList<>();
        UUID id = requests.begin(connection, results::add, 100);
        assertNotNull(id);
        assertTrue(results.isEmpty(), "sending a request must not report publication");
        assertNull(requests.begin(connection, results::add, 101), "only one request is in flight");
        assertFalse(requests.finish(new Object(), id, true, 102));
        assertFalse(requests.finish(connection, UUID.randomUUID(), true, 102));
        assertTrue(results.isEmpty());
        assertTrue(requests.finish(connection, id, true, 103));
        assertEquals(List.of(true), results);
        assertFalse(requests.finish(connection, id, true, 104));
        assertEquals(List.of(true), results);
    }

    @Test void refusalTimeoutLateReplyAndCancellationNeverReportSuccess() {
        CardShareRequests requests = new CardShareRequests();
        Object connection = new Object();
        List<Boolean> results = new ArrayList<>();
        UUID refused = requests.begin(connection, results::add, 100);
        assertTrue(requests.finish(connection, refused, false, 101));
        UUID expired = requests.begin(connection, results::add, 200);
        requests.expire(200 + CardShareRequests.TIMEOUT_MILLIS);
        assertFalse(requests.finish(connection, expired, true, 201 + CardShareRequests.TIMEOUT_MILLIS));
        UUID canceled = requests.begin(connection, results::add, 20_000);
        requests.cancel();
        requests.cancel();
        assertFalse(requests.finish(connection, canceled, true, 20_001));
        assertEquals(List.of(false, false, false), results);
    }

    @Test void connectionChangesAndBackwardClockInvalidateOldRequests() {
        CardShareRequests requests = new CardShareRequests();
        Object old = new Object(), current = new Object();
        List<Boolean> results = new ArrayList<>();
        UUID oldId = requests.begin(old, results::add, 100);
        UUID newId = requests.begin(current, results::add, 101);
        assertEquals(List.of(false), results);
        assertFalse(requests.finish(old, oldId, true, 102));
        assertFalse(requests.finish(current, newId, true, 99));
        assertEquals(List.of(false, false), results);
        assertNull(requests.begin(null, results::add, 103));
        assertNull(requests.begin(current, null, 103));
    }

    @Test void expiryIsCheckedOnReplyAndThrowingViewDoesNotRetainTheRequest() {
        CardShareRequests requests = new CardShareRequests();
        Object connection = new Object();
        List<Boolean> results = new ArrayList<>();
        UUID id = requests.begin(connection, results::add, 100);
        assertFalse(requests.finish(connection, id, true, 100 + CardShareRequests.TIMEOUT_MILLIS));
        assertEquals(List.of(false), results);
        UUID throwing = requests.begin(connection, success -> { throw new IllegalStateException("removed view"); }, 20_000);
        assertDoesNotThrow(() -> requests.finish(connection, throwing, true, 20_001));
        assertNotNull(requests.begin(connection, results::add, 20_002));
    }
}
