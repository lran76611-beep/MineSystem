package com.minesystem.chat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatReadReceiptTest {
    @TempDir Path temp;
    private ChatStore store() { return new ChatStore(temp.resolve("chat.jsonl").toFile()); }
    private JsonObject reply(String text) {
        JsonObject result = new JsonObject();
        result.addProperty("role", "assistant");
        result.addProperty("content", text);
        return result;
    }
    @Test void receiptAcknowledgesOnlyItsReplyEvenWithIdenticalText() {
        ChatStore store = store();
        JsonObject first = reply("same");
        JsonObject second = reply("same");
        store.add(first);
        var receipt = store.latestSpokenReply();
        store.add(second);
        store.markReplyRead(receipt);
        assertEquals(1, store.unreadCount());
        assertSame(second, store.unread().get(0));
    }
    @Test void trimmingReadMessagesDoesNotHideUnreadReplies() {
        ChatStore store = store();
        JsonObject first = reply("old");
        store.add(first);
        store.markRead();
        JsonObject next = reply("new");
        store.add(next);
        store.dropFromWindow(List.of(first));
        assertEquals(1, store.unreadCount());
        assertSame(next, store.unread().get(0));
    }
    @Test void removedReceiptCannotAcknowledgeReplacement() {
        ChatStore store = store();
        JsonObject first = reply("same");
        store.add(first);
        store.markRead();
        store.clearWindow();
        store.add(reply("same"));
        store.markReplyRead(first);
        assertEquals(1, store.unreadCount());
        store.clearAll();
        store.add(reply("after clear"));
        assertEquals(1, store.unreadCount());
    }

    @Test void markRecentSpokenRepliesReadHandlesMultiTurnFifoWithoutTouchingOlderUnread() {
        ChatStore store = store();
        JsonObject older = reply("older unread from earlier");
        JsonObject turn1a = reply("first reply part 1");
        turn1a.addProperty(ChatStore.TURN_KEY, "turn-1");
        JsonObject turn1b = reply("first reply part 2");
        turn1b.addProperty(ChatStore.TURN_KEY, "turn-1");
        JsonObject turn2 = reply("second reply carried FIFO");
        turn2.addProperty(ChatStore.TURN_KEY, "turn-2");
        store.add(older);
        store.add(turn1a);
        store.add(turn1b);
        store.add(turn2);
        assertEquals(4, store.unreadCount());

        // Two replies played to completion on the subtitle strip: both turn-1 (2 lines) and turn-2 mark read;
        // the older unread reply that never played on the subtitle strip remains unread.
        store.markRecentSpokenRepliesRead(2);
        assertEquals(1, store.unreadCount());
        assertSame(older, store.unread().get(0));
    }
}
