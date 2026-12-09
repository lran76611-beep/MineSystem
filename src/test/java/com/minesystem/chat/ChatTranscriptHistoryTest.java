package com.minesystem.chat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatTranscriptHistoryTest {
    @TempDir Path directory;

    @Test
    void replayRetainsEveryRecordWithoutExpandingModelWindowOrRewritingDisk() throws Exception {
        Path log = directory.resolve("chat.jsonl");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            JsonObject message = message(i);
            message.addProperty("ts", i);
            lines.add(message.toString());
        }
        Files.write(log, lines, StandardCharsets.UTF_8);
        byte[] original = Files.readAllBytes(log);
        ChatStore store = new ChatStore(log.toFile());

        assertEquals(60, store.history().size());
        assertEquals("message-70", store.history().get(0).get("content").getAsString());
        assertEquals(130, store.transcriptHistory().size());
        assertEquals("message-0", store.transcriptHistory().get(0).get("content").getAsString());
        assertFalse(store.transcriptHistory().get(0).has("ts"));
        assertEquals(130, TranscriptPlan.of(store.transcriptHistory()).size());
        assertArrayEquals(original, Files.readAllBytes(log));

        store.add(message(130));
        assertEquals(131, store.transcriptHistory().size());
        assertEquals("message-130", store.transcriptHistory().get(130).get("content").getAsString());
        assertEquals(131, new ChatStore(log.toFile()).transcriptHistory().size());
    }

    @Test
    void windowDropClearAndMutationLeaveTheTranscriptAndLogIntact() throws Exception {
        Path log = directory.resolve("chat.jsonl");
        ChatStore store = new ChatStore(log.toFile());
        store.add(message(1));
        store.add(message(2));
        byte[] original = Files.readAllBytes(log);
        JsonObject windowMessage = store.history().get(0);
        windowMessage.addProperty("content", "model-only replacement");
        store.dropFromWindow(List.of(windowMessage));
        assertEquals(1, store.history().size());
        assertEquals(2, store.transcriptHistory().size());
        assertEquals("message-1", store.transcriptHistory().get(0).get("content").getAsString());

        store.clearWindow();
        assertTrue(store.history().isEmpty());
        assertEquals(2, store.transcriptHistory().size());
        store.transcriptHistory().clear();
        assertEquals(2, store.transcriptHistory().size(), "the returned list is a snapshot");
        assertArrayEquals(original, Files.readAllBytes(log));
        assertEquals(2, new ChatStore(log.toFile()).transcriptHistory().size());
    }

    @Test
    void clearAllClearsBothHistoriesAndDoesNotResurrectOldRecords() {
        Path log = directory.resolve("chat.jsonl");
        ChatStore store = new ChatStore(log.toFile());
        store.add(message(1));
        assertTrue(store.clearAll());
        assertTrue(store.history().isEmpty());
        assertTrue(store.transcriptHistory().isEmpty());
        assertFalse(Files.exists(log));
        store.add(message(2));
        assertEquals(1, store.transcriptHistory().size());
        assertEquals(1, new ChatStore(log.toFile()).transcriptHistory().size());
    }

    @Test
    void damagedLinesAreSkippedAcrossTheFullReplay() throws Exception {
        Path log = directory.resolve("chat.jsonl");
        Files.write(log, List.of(message(1).toString(), "", "{\"ts\":1}",
                "not-json", message(2).toString(), "{\"role\":"), StandardCharsets.UTF_8);
        byte[] original = Files.readAllBytes(log);
        ChatStore store = new ChatStore(log.toFile());
        assertEquals(2, store.transcriptHistory().size());
        assertEquals(2, store.history().size());
        assertArrayEquals(original, Files.readAllBytes(log));
    }

    @Test
    void displayPagesPreserveUtf8OrderWithoutGrowingTheModelWindow() throws Exception {
        Path log = directory.resolve("paged.jsonl");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 251; i++) {
            JsonObject item = message(i);
            item.addProperty("content", "中文记录-" + i);
            lines.add(item.toString());
        }
        Files.write(log, lines, StandardCharsets.UTF_8);
        byte[] original = Files.readAllBytes(log);
        ChatStore store = new ChatStore(log.toFile());
        var page = store.openLatestDisplayPage();
        assertTrue(page.messages().size() < 251);
        int pages = 1;
        while (page.hasOlder()) {
            assertTrue(pages++ < 20, "the cursor must advance");
            page = store.loadOlderDisplayPage(page.beforeOffset());
        }
        assertEquals(251, store.displayHistory().size());
        for (int i = 0; i < 251; i++) {
            assertEquals("中文记录-" + i, store.displayHistory().get(i).get("content").getAsString());
        }
        assertEquals(60, store.history().size());
        assertArrayEquals(original, Files.readAllBytes(log));
        assertEquals(251, store.transcriptHistory().size());
    }

    private static JsonObject message(int number) {
        JsonObject message = new JsonObject();
        message.addProperty("role", number % 2 == 0 ? "user" : "assistant");
        message.addProperty("content", "message-" + number);
        return message;
    }
}
