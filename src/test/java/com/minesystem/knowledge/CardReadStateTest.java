package com.minesystem.knowledge;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Per-card read state and durable unread transitions. */
class CardReadStateTest {
    @TempDir Path temp;

    private static KnowledgeCard card(String id, String summary) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.title = id;
        card.summary = summary;
        return card;
    }

    @Test void failedMakeStopsBeforePublishingASuccess() throws Exception {
        CardStore.init(Files.createDirectories(temp.resolve("cards")).toFile());
        CardStore.unreadCount();
        List<CardStore.Change> events = new ArrayList<>();
        var listener = (java.util.function.Consumer<CardStore.Change>) events::add;
        CardStore.addListener(listener);
        CardStore.setWriterForTests((target, content) -> { throw new IOException("injected failure"); });
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> Cards.make("item", "Failure", "Summary", "", "", List.of()));
            assertTrue(failure.getMessage().contains("no card was published"));
            assertTrue(CardStore.all().isEmpty());
            assertTrue(events.isEmpty());
        } finally {
            CardStore.setWriterForTests(null);
            CardStore.removeListener(listener);
        }
    }

    @Test void theRuleIsNewUntilReadAndUpdatedWhenChangedAfterReading() {
        KnowledgeCard card = card("a", "x");
        card.createdAt = 100;
        assertEquals(CardStore.ReadState.NEW, CardStore.stateOf(card, 50, null));
        assertEquals(CardStore.ReadState.READ, CardStore.stateOf(card, 100, null), "the old library-wide watermark still counts");
        assertEquals(CardStore.ReadState.READ, CardStore.stateOf(card, 0, 150L));
        card.updatedAt = 200;
        assertEquals(CardStore.ReadState.UPDATED, CardStore.stateOf(card, 0, 150L));
        assertEquals(CardStore.ReadState.UPDATED, CardStore.stateOf(card, 150, null), "changed after the watermark");
        assertEquals(CardStore.ReadState.READ, CardStore.stateOf(card, 0, 200L));
    }

    @Test void preservesCreatedAtAndIdenticalSaveIgnoresSuppliedTimes() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("cards"));
        CardStore.init(dir.toFile());
        List<CardStore.Change> events = new ArrayList<>();
        var listener = (java.util.function.Consumer<CardStore.Change>) events::add;
        CardStore.addListener(listener);
        try {
            KnowledgeCard original = card("stable", "same"); original.createdAt = 1234;
            CardStore.save(original);
            assertEquals(CardStore.ReadState.NEW, CardStore.readState("stable"));
            KnowledgeCard saved = CardStore.get("stable");
            assertEquals(1234, saved.createdAt);
            long updated = saved.updatedAt;
            byte[] bytes = Files.readAllBytes(dir.resolve("stable.json"));

            KnowledgeCard identical = card("stable", "same");
            identical.createdAt = 9_999_999;
            identical.updatedAt = 8_888_888;
            assertEquals("stable", CardStore.save(identical).id);
            assertEquals(1234, identical.createdAt, "caller creation time is normalized to original");
            assertEquals(updated, identical.updatedAt, "a caller timestamp cannot rewrite stored state");
            assertEquals(updated, CardStore.get("stable").updatedAt);
            assertArrayEquals(bytes, Files.readAllBytes(dir.resolve("stable.json")));
            assertEquals(1, events.size(), "identical saves never emit duplicate unread events");
        } finally { CardStore.removeListener(listener); }
    }

    @Test void changedSaveIsLaterThanFutureReadWatermarkEvenUnderClockSkew() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("cards"));
        KnowledgeCard initial = card("clock", "before"); initial.createdAt = 400;
        Files.writeString(dir.resolve("clock.json"), initial.toJson(), StandardCharsets.UTF_8);
        Path marker = dir.resolveSibling("cards.read-watermark");
        Files.writeString(marker, "{\"readThrough\":9000000000000,\"read\":{\"clock\":9000000000000}}", StandardCharsets.UTF_8);
        CardStore.init(dir.toFile());
        KnowledgeCard replacement = card("clock", "after"); replacement.createdAt = 1;
        CardStore.save(replacement);
        KnowledgeCard stored = CardStore.get("clock");
        assertEquals(400, stored.createdAt);
        assertTrue(stored.updatedAt > 9_000_000_000_000L);
        assertEquals(CardStore.ReadState.UPDATED, CardStore.readState("clock"));
    }

    @Test void failedCardAndMarkerWritesRollbackDurableAndMemoryStateWithoutEvents() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("cards"));
        CardStore.init(dir.toFile());
        List<CardStore.Change> events = new ArrayList<>();
        var listener = (java.util.function.Consumer<CardStore.Change>) events::add;
        CardStore.addListener(listener);
        try {
            KnowledgeCard base = card("rollback", "original");
            CardStore.save(base);
            byte[] oldFile = Files.readAllBytes(dir.resolve("rollback.json"));
            Path marker = dir.resolveSibling("cards.read-watermark");
            byte[] oldMarker = Files.readAllBytes(marker);
            int eventCount = events.size();
            CardStore.setWriterForTests((target, contents) -> { throw new IOException("injected"); });

            KnowledgeCard changed = card("rollback", "failed update");
            assertNotNull(CardStore.save(changed), "failure returns the prior stored card, preserving save's card return type");
            assertEquals("original", CardStore.get("rollback").summary);
            assertArrayEquals(oldFile, Files.readAllBytes(dir.resolve("rollback.json")));
            assertEquals(eventCount, events.size());

            assertFalse(CardStore.markRead("rollback"));
            assertEquals(CardStore.ReadState.NEW, CardStore.readState("rollback"));
            assertArrayEquals(oldMarker, Files.readAllBytes(marker));

            CardStore.markAllRead();
            assertEquals(CardStore.ReadState.NEW, CardStore.readState("rollback"), "failed bulk marker write rolls back memory too");
            assertArrayEquals(oldMarker, Files.readAllBytes(marker));
            assertEquals(eventCount, events.size(), "failed read writes emit no events");
        } finally {
            CardStore.setWriterForTests(null);
            CardStore.removeListener(listener);
        }
    }

    @Test void legacyLoadDoesNotFloodAndMalformedMarkerIsPreservedUntilExplicitWrite() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("cards"));
        KnowledgeCard legacy = card("legacy", "old"); legacy.createdAt = 1000;
        Files.writeString(dir.resolve("legacy.json"), legacy.toJson(), StandardCharsets.UTF_8);
        Path marker = dir.resolveSibling("cards.read-watermark");
        Files.writeString(marker, "{broken", StandardCharsets.UTF_8);
        CardStore.init(dir.toFile());
        assertEquals(CardStore.ReadState.READ, CardStore.readState("legacy"));
        assertEquals("{broken", Files.readString(marker), "bad marker is not overwritten by a read-only load");
        assertEquals(0, CardStore.unreadCount());
    }

    @Test void sharedReceiptIsPrivateDeduplicatedAndEmitsOnlyForDurableFirstReceipt() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("cards"));
        CardStore.init(dir.toFile());
        List<CardStore.Change> events = new ArrayList<>();
        var listener = (java.util.function.Consumer<CardStore.Change>) events::add;
        CardStore.addListener(listener);
        try {
            KnowledgeCard shared = card("private-id", "shared payload");
            shared.source = "private source"; shared.createdAt = 123;
            String payload = CardShareContent.encode(shared);
            assertEquals(CardStore.ReceiveResult.SAVED, CardStore.receiveShared(payload));
            assertEquals(CardStore.ReceiveResult.ALREADY_SAVED, CardStore.receiveShared(payload));
            assertEquals(1, events.size());
            KnowledgeCard stored = CardStore.all().get(0);
            assertFalse(stored.toJson().contains("private source"));
            assertFalse(CardShareContent.encode(stored).contains("updatedAt"));
            assertFalse(CardShareContent.encode(stored).contains("createdAt"));
            assertEquals(CardStore.ReadState.NEW, CardStore.readState(stored.id));
        } finally { CardStore.removeListener(listener); }
    }
}
