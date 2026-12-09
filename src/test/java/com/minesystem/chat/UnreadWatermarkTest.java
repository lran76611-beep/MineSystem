package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The read watermark that decides whether the HUD has anything to announce.
 *
 * <p>Visibility alone could not express this. The HUD used to react to "a message arrived",
 * but the case that matters is whether the player saw it: a reply landing while the chat
 * page is open is delivered even though no bubble is drawn for it, and one landing while the
 * page is closed is not. Only a watermark distinguishes them — and it survives the page
 * closing, which is how a reply that arrived behind the page gets announced afterwards.
 */
class UnreadWatermarkTest {

    private static JsonObject user(String text) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "user");
        m.addProperty("content", text);
        return m;
    }

    private static JsonObject assistant(String text) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "assistant");
        m.addProperty("content", text);
        return m;
    }

    private static JsonObject contentlessAssistant() {
        // A tool round: the assistant turn carries tool_calls and no text.
        JsonObject m = new JsonObject();
        m.addProperty("role", "assistant");
        m.add("tool_calls", new com.google.gson.JsonArray());
        return m;
    }

    private static ChatStore store(Path dir) {
        return new ChatStore(dir.resolve("chat.jsonl").toFile());
    }

    @Test
    void restoredHistoryIsNotUnread(@TempDir Path dir) {
        // Re-entering a world must not announce the whole backlog.
        File log = dir.resolve("chat.jsonl").toFile();
        ChatStore first = new ChatStore(log);
        first.add(user("你好"));
        first.add(assistant("在。"));

        ChatStore reopened = new ChatStore(log);
        assertEquals(0, reopened.unreadCount(),
                "messages from an earlier session are not news");
    }

    @Test
    void aReplyWithNoPageOpenIsUnread(@TempDir Path dir) {
        ChatStore s = store(dir);
        s.setBeingRead(false);
        s.add(user("在吗"));
        s.add(assistant("在。"));

        assertEquals(1, s.unreadCount());
        assertEquals("在。", s.unread().get(0).get("content").getAsString());
    }

    @Test
    void markingReadClearsIt(@TempDir Path dir) {
        ChatStore s = store(dir);
        s.add(user("q"));
        s.add(assistant("a"));
        assertEquals(1, s.unreadCount());

        s.markRead();
        assertEquals(0, s.unreadCount(), "the page showed it, so it is delivered");
    }

    @Test
    void onlyAssistantTextCounts(@TempDir Path dir) {
        // Tool traffic and card references are bookkeeping; a tool round is a contentless
        // assistant turn. Notifying about either would be noise.
        ChatStore s = store(dir);
        s.add(user("查一下"));
        s.add(contentlessAssistant());
        JsonObject tool = new JsonObject();
        tool.addProperty("role", "tool");
        tool.addProperty("content", "结果");
        s.add(tool);

        assertEquals(0, s.unreadCount(), "only a spoken reply is worth announcing");
    }

    @Test
    void theWatermarkOnlyMovesForward(@TempDir Path dir) {
        // Marking read settles everything up to now; a reply after that is unseen again.
        ChatStore s = store(dir);
        s.add(user("q1"));
        s.add(assistant("a1"));
        s.markRead();

        s.add(user("q2"));
        s.add(assistant("a2"));
        assertEquals(1, s.unreadCount());
        assertEquals("a2", s.unread().get(0).get("content").getAsString());

        s.markRead();
        s.add(assistant("a3"));
        assertEquals(1, s.unreadCount());
        assertEquals("a3", s.unread().get(0).get("content").getAsString());
    }

    @Test
    void beingReadIsJustAFlagTheHudConsults(@TempDir Path dir) {
        // Whether the page is open is not the same question as whether a message is read: a
        // reply can land while the page is up and be delivered by it.
        ChatStore s = store(dir);
        assertFalse(s.isBeingRead(), "no page by default");
        s.setBeingRead(true);
        assertTrue(s.isBeingRead());
        s.setBeingRead(false);
        assertFalse(s.isBeingRead());

        // The flag alone does not move the watermark; the page marks what it drew.
        s.add(user("q"));
        s.add(assistant("a"));
        assertEquals(1, s.unreadCount(), "the flag is not a substitute for marking");
    }

    @Test
    void clearingAConversationLeavesNothingUnread(@TempDir Path dir) {
        ChatStore s = store(dir);
        s.add(user("q"));
        s.add(assistant("a"));
        assertEquals(1, s.unreadCount());

        s.clearAll();
        assertEquals(0, s.unreadCount(), "there is nothing left to announce");
    }

    @Test
    void unreadNeverExceedsWhatIsStored(@TempDir Path dir) {
        // The watermark can sit past the window if the store was trimmed; reading it must
        // clamp rather than throw.
        ChatStore s = store(dir);
        s.add(assistant("a"));
        s.markRead();
        s.dropFromWindow(List.copyOf(s.history()));
        assertEquals(0, s.unreadCount());
    }

    @Test
    void theAnnounceableRuleIsSharedAndNarrow() {
        // The unread set and the notification sound consult this one predicate, so they
        // cannot disagree about what counts as a reply. Kept narrow: a tool round would
        // otherwise mean a sound per lookup rather than one per answer.
        assertTrue(ChatStore.isSpokenReply(assistant("在。")), "a spoken reply is announceable");

        assertFalse(ChatStore.isSpokenReply(user("你好")),
                "the player's own message is not a reply to announce");
        assertFalse(ChatStore.isSpokenReply(contentlessAssistant()),
                "a tool round carries no text, so it is not a reply");
        assertFalse(ChatStore.isSpokenReply(assistant("")),
                "an empty assistant turn is not a reply");
        assertFalse(ChatStore.isSpokenReply(assistant("   ")),
                "whitespace is not text");

        JsonObject tool = new JsonObject();
        tool.addProperty("role", "tool");
        tool.addProperty("content", "结果");
        assertFalse(ChatStore.isSpokenReply(tool), "tool output is bookkeeping");

        JsonObject card = new JsonObject();
        card.addProperty("role", "card");
        card.addProperty("_card", "card-1");
        assertFalse(ChatStore.isSpokenReply(card), "a card reference is bookkeeping");

        assertFalse(ChatStore.isSpokenReply(null), "null must not throw");
        assertFalse(ChatStore.isSpokenReply(new JsonObject()), "a message with no role is not a reply");
    }
}
