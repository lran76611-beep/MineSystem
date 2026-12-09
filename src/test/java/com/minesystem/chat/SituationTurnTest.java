package com.minesystem.chat;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A turn's situation is stored, sent back verbatim, and never drawn.
 *
 * <p>Three properties, each of them a way the arrangement can quietly stop working. Stored,
 * because the next request rebuilds its history from the store: a block that was sent but not
 * stored is missing exactly where the provider had cached it, so every later request diverges at
 * that point and pays full price for everything after it. Sent as a user message, because
 * Anthropic's dialect lifts system messages to the top of the request - back in front of the
 * conversation, which is the position the split exists to avoid. Not drawn, because it records
 * where the player was standing rather than anything either of them said.
 */
class SituationTurnTest {

    private static final String TEXT =
            "# 此刻的处境（事实，不要照念）\n夜晚 · 玩家在 家（X 10 Y 64 Z -20）";

    @Test
    void aStoredSituationIsSentBackVerbatim() {
        JsonObject stored = ChatStore.situationMsg(TEXT);
        JsonObject sent = ChatStore.forModel(stored);

        assertEquals("user", sent.get("role").getAsString(),
                "a system role would be hoisted to the top by Anthropic");
        assertEquals(TEXT, sent.get("content").getAsString(),
                "these exact bytes are what the cache matches next turn");
        assertFalse(sent.has("_kind"), "bookkeeping must not reach the model");

        assertTrue(ChatStore.isSituation(stored), "and it is still recognisable on the way in");
    }

    @Test
    void theTranscriptDrawsTurnsAndNotSituations() {
        List<JsonObject> history = new ArrayList<>();
        history.add(msg("user", "你好"));
        history.add(ChatStore.situationMsg(TEXT));
        history.add(msg("assistant", "在。"));

        List<TranscriptPlan.Entry> entries = TranscriptPlan.of(history);

        assertEquals(2, entries.size(), "the situation is a record, not a line: " + entries);
        assertTrue(entries.get(0) instanceof TranscriptPlan.Text);
        assertTrue(entries.get(1) instanceof TranscriptPlan.Text);
    }

    @Test
    void aSituationIsNotPinnedAndKeepsItsPlace() {
        // Pinned messages are moved to the front of what is sent, and a message that moves between
        // requests invalidates the prefix it moved across - so the situation must be an ordinary
        // message in the ordinary order.
        JsonObject stored = ChatStore.situationMsg(TEXT);
        assertFalse(ChatStore.isPinned(stored), "a situation must not be pinned");

        List<JsonObject> all = new ArrayList<>();
        all.add(msg("user", "第一句"));
        all.add(stored);
        all.add(msg("assistant", "嗯。"));

        List<JsonObject> visible = ContextManager.visible(all, 0);

        assertEquals(3, visible.size());
        assertEquals(TEXT, visible.get(1).get("content").getAsString(), "order must not change");
    }

    private static JsonObject msg(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }
}
