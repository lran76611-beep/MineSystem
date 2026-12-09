package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardReceiveIntentTest {
    @Test void unsolicitedWrongTokenAndReplayedReceiptsNeverWrite(@TempDir Path directory) throws Exception {
        CardStore.init(directory.toFile());
        CardReceiveIntent intents = new CardReceiveIntent();
        Object connection = new Object();
        UUID token = UUID.randomUUID();
        KnowledgeCard card = new KnowledgeCard(); card.title = "Explicit receipt";
        String json = CardShareContent.encode(card);
        assertFalse(intents.consume(connection, token, 100));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
        assertTrue(intents.begin(connection, token, 100));
        assertFalse(intents.consume(connection, UUID.randomUUID(), 101));
        assertTrue(intents.consume(connection, token, 101));
        assertEquals(CardStore.ReceiveResult.SAVED, CardStore.receiveShared(json));
        assertFalse(intents.consume(connection, token, 102), "one click authorizes only one receipt");
        assertEquals(1, CardStore.all().size());
    }

    @Test void expiredBackwardClockForeignConnectionAndLogoutRejectReceipts() {
        CardReceiveIntent intents = new CardReceiveIntent();
        Object connection = new Object(), other = new Object();
        UUID token = UUID.randomUUID();
        assertTrue(intents.begin(connection, token, 100));
        assertFalse(intents.consume(other, token, 101));
        assertFalse(intents.consume(connection, token, 100 + CardReceiveIntent.TTL_MILLIS));
        assertTrue(intents.begin(connection, token, 100));
        assertFalse(intents.consume(connection, token, 99));
        assertTrue(intents.begin(connection, token, 100));
        assertTrue(intents.begin(other, UUID.randomUUID(), 101));
        assertFalse(intents.consume(connection, token, 102));
        assertTrue(intents.begin(connection, token, 103));
        intents.clear();
        assertFalse(intents.consume(connection, token, 104));
        assertFalse(intents.begin(null, token, 105));
        assertFalse(intents.begin(connection, null, 105));
    }

    @Test void pendingClicksAreBoundedWithoutEvictingExistingIntent() {
        CardReceiveIntent intents = new CardReceiveIntent();
        Object connection = new Object();
        UUID first = UUID.randomUUID();
        assertTrue(intents.begin(connection, first, 100));
        for (int i = 1; i < CardReceiveIntent.MAX_PENDING; i++) {
            assertTrue(intents.begin(connection, UUID.randomUUID(), 100));
        }
        assertFalse(intents.begin(connection, UUID.randomUUID(), 100));
        assertTrue(intents.consume(connection, first, 101));
        assertTrue(intents.begin(connection, UUID.randomUUID(), 102));
        assertTrue(intents.begin(connection, UUID.randomUUID(), 100 + CardReceiveIntent.TTL_MILLIS));
    }
}
