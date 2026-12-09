package com.minesystem.chat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MemoryChatStoreTest {
    @Test void memoryOnlyKeepsEveryProjectionWithoutCreatingADiskLog(@TempDir Path root) throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", "private temporary request");
        JsonObject assistant = new JsonObject();
        assistant.addProperty("role", "assistant");
        assistant.addProperty("content", "temporary reply");

        store.add(user);
        store.add(assistant);

        assertNull(store.file());
        assertEquals(2, store.history().size());
        assertEquals(2, store.transcriptHistory().size());
        assertEquals(2, store.displayHistory().size());
        assertEquals(2, store.latestDisplayPage().messages().size());
        assertEquals(2, store.displayPage().messages().size());
        assertEquals(1, store.unreadCount());
        assertEquals("temporary reply", store.unread().get(0).get("content").getAsString());
        assertTrue(store.clearAll());
        assertTrue(store.history().isEmpty());
        assertTrue(store.transcriptHistory().isEmpty());
        assertTrue(store.displayHistory().isEmpty());
        assertTrue(store.displayPage().messages().isEmpty());
        try (var paths = Files.list(root)) {
            assertTrue(paths.findAny().isEmpty());
        }
    }

    @Test void nullFileConstructorAlsoUsesAnInMemoryTranscript() {
        ChatStore store = new ChatStore(null);
        store.add(message("one"));
        store.add(message("two"));
        assertEquals(List.of("one", "two"), store.transcriptHistory().stream()
                .map(message -> message.get("content").getAsString()).toList());
    }

    private static JsonObject message(String text) {
        JsonObject message = new JsonObject();
        message.addProperty("role", "user");
        message.addProperty("content", text);
        return message;
    }
}
