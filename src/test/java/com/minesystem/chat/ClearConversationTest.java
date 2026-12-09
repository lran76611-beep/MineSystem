package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Clearing the conversation has to reach both copies of it.
 *
 * <p>The history exists twice: a window in memory and a JSONL log on disk. Dropping only
 * the window looks like it worked and then the conversation returns on the next world
 * load, because the store replays the file. Dropping only the file is worse — the loaded
 * window keeps answering from history the player believes is gone, and the next append
 * rewrites the file from that window.
 */
class ClearConversationTest {

    private static JsonObject userMessage(String text) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "user");
        m.addProperty("content", text);
        return m;
    }

    @Test
    void clearAllEmptiesBothTheWindowAndTheLog(@TempDir Path dir) throws Exception {
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore store = new ChatStore(log);
        store.add(userMessage("第一句"));
        store.add(userMessage("第二句"));
        assertTrue(log.exists() && log.length() > 0, "precondition: the log was written");
        assertEquals(2, store.history().size());

        assertTrue(store.clearAll());

        assertTrue(store.history().isEmpty(), "the live window must be empty");
        assertFalse(log.exists(), "the log must be gone, or it replays on the next load");
    }

    @Test
    void aClearedConversationStaysClearedAfterReload(@TempDir Path dir) throws Exception {
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore store = new ChatStore(log);
        store.add(userMessage("会被忘记的"));
        store.clearAll();

        ChatStore reloaded = new ChatStore(log);
        assertTrue(reloaded.history().isEmpty(),
                "reopening must not resurrect a cleared conversation");
    }

    @Test
    void clearingAConversationThatWasNeverWrittenSucceeds(@TempDir Path dir) {
        ChatStore store = new ChatStore(dir.resolve("chat.jsonl").toFile());
        assertTrue(store.clearAll(), "nothing to remove already satisfies the intent");
        assertTrue(store.history().isEmpty());
    }

    @Test
    void clearingTwiceIsSafe(@TempDir Path dir) {
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore store = new ChatStore(log);
        store.add(userMessage("一次"));
        assertTrue(store.clearAll());
        assertTrue(store.clearAll(), "a second clear has nothing left to fail on");
        assertTrue(store.history().isEmpty());
    }

    @Test
    void aClearedStoreAcceptsNewMessages(@TempDir Path dir) throws Exception {
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore store = new ChatStore(log);
        store.add(userMessage("旧的"));
        store.clearAll();
        store.add(userMessage("新的"));

        assertEquals(1, store.history().size());
        assertEquals("新的", store.history().get(0).get("content").getAsString());

        // And the file is being appended again, so the new turn survives a reload too.
        ChatStore reloaded = new ChatStore(log);
        assertEquals(1, reloaded.history().size());
        assertEquals("新的", reloaded.history().get(0).get("content").getAsString());
        assertTrue(Files.exists(log.toPath()));
    }
}
