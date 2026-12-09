package com.minesystem.chat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CardConversationSourceTest {
    @TempDir Path temp;

    private ChatStore history(String name) throws Exception {
        StringBuilder jsonl = new StringBuilder();
        for (int i = 0; i < 360; i++) {
            JsonObject record = new JsonObject();
            if (i == 158) {
                record.addProperty("role", "card");
                record.addProperty("_card", "actual-card");
            } else {
                record.addProperty("role", i % 2 == 0 ? "user" : "assistant");
                record.addProperty("content", "durable row " + i);
            }
            record.addProperty("ts", i);
            jsonl.append(record).append('\n');
        }
        Path file = temp.resolve(name);
        Files.writeString(file, jsonl);
        return new ChatStore(file.toFile());
    }

    @Test void findsRealOldSourceWithBoundedContextWithoutChangingLiveProjections() throws Exception {
        ChatStore store = history("chat.jsonl");
        String modelBefore = store.history().toString();
        ChatStore.DisplayPage displayBefore = store.loadedDisplayPage();
        var source = CardConversationSource.find(store, "actual-card", () -> false);
        assertNotNull(source);
        assertTrue(source.isCurrent(store));
        assertTrue(source.page().messages().stream().anyMatch(m -> m.has("_card")
                && "actual-card".equals(m.get("_card").getAsString())));
        assertTrue(source.page().messages().size() <= ChatStore.DISPLAY_PAGE_SIZE * 3);
        assertTrue(source.page().hasOlder());
        assertEquals(source.page().messages().size(), source.page().messages().stream().map(Object::toString).distinct().count());
        assertEquals(modelBefore, store.history().toString());
        assertEquals(displayBefore, store.loadedDisplayPage());
        assertEquals(0, store.unreadCount());
        assertFalse(store.isBeingRead(), "source lookup is not a live reply receipt");
    }

    @Test void missingAndCancelledSourcesNeverFabricateAConversation() throws Exception {
        ChatStore store = history("missing.jsonl");
        assertNull(CardConversationSource.find(store, "absent", () -> false));
        AtomicInteger checks = new AtomicInteger();
        assertNull(CardConversationSource.find(store, "actual-card", () -> checks.incrementAndGet() >= 2));
        assertEquals(2, checks.get(), "cancellation stops a long scan at a bounded page boundary");
        assertNull(CardConversationSource.find(store, "", () -> false));
        assertNull(CardConversationSource.find(null, "actual-card", () -> false));
    }

    @Test void clearAndDifferentConversationInvalidateLateSourceResults() throws Exception {
        ChatStore first = history("first.jsonl");
        var result = CardConversationSource.find(first, "actual-card", () -> false);
        assertNotNull(result);
        ChatStore second = history("second.jsonl");
        assertFalse(result.isCurrent(second), "equal counters do not make worlds interchangeable");
        assertTrue(first.clearAll());
        assertFalse(result.isCurrent(first));
        assertNull(CardConversationSource.find(first, "actual-card", () -> false));
    }
}
