package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Only messages a chat API has a role for may reach the provider.
 *
 * <p>This is not a cosmetic filter. A card reference is stored with role {@code "card"}
 * so the transcript can draw it, and it used to be sent as-is on the assumption that the
 * pipeline "ignored" it. A provider rejects an unknown role outright, and because the
 * offending message stays in the history, every later request failed the same way — the
 * observed symptom was the first reply working and then every reply after it returning
 * HTTP 400 "invalid role value".
 */
class ContextRoleFilterTest {

    private static JsonObject msg(String role, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", role);
        if (content != null) m.addProperty("content", content);
        return m;
    }

    private static JsonObject cardReference(String id) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "card");
        m.addProperty("_card", id);
        return m;
    }

    private static List<String> rolesOf(List<JsonObject> messages) {
        List<String> roles = new ArrayList<>();
        for (JsonObject m : messages) roles.add(m.get("role").getAsString());
        return roles;
    }

    @Test
    void onlyChatRolesSurvive() {
        assertTrue(ContextManager.isChatTurn(msg("system", "s")));
        assertTrue(ContextManager.isChatTurn(msg("user", "u")));
        assertTrue(ContextManager.isChatTurn(msg("assistant", "a")));
        assertTrue(ContextManager.isChatTurn(msg("tool", "t")));
        assertFalse(ContextManager.isChatTurn(cardReference("card-1")));
        assertFalse(ContextManager.isChatTurn(msg("", null)));
        assertFalse(ContextManager.isChatTurn(null));
    }

    @Test
    void aCardReferenceIsDroppedEvenWithNoBudgetLimit() {
        List<JsonObject> history = List.of(
                msg("user", "看看石镐怎么做"),
                cardReference("card-abc"),
                msg("assistant", "给你看这张。"));

        // Nothing compacted yet, so everything visible is forwarded — which is the path
        // that would otherwise carry the transcript's furniture too.
        assertEquals(List.of("user", "assistant"), rolesOf(ContextManager.visible(history, 0)));
    }

    @Test
    void droppingTheCardKeepsToolCallsAdjacentToTheirResults() {
        // The real shape: the card is recorded while the tool runs, so it lands between
        // the assistant's tool_calls message and the tool result. Removing it restores
        // the pairing the API requires.
        JsonObject assistant = msg("assistant", null);
        JsonArray calls = new JsonArray();
        JsonObject call = new JsonObject();
        call.addProperty("id", "call_1");
        calls.add(call);
        assistant.add("tool_calls", calls);
        JsonObject toolResult = msg("tool", "Recipes (1): ...");
        toolResult.addProperty("tool_call_id", "call_1");

        List<JsonObject> history = List.of(msg("user", "怎么做石镐"), assistant,
                cardReference("card-abc"), toolResult, msg("assistant", "圆石三块。"));

        List<JsonObject> sent = ContextManager.visible(history, 0);
        assertEquals(List.of("user", "assistant", "tool", "assistant"), rolesOf(sent));
        int toolIndex = rolesOf(sent).indexOf("tool");
        assertTrue(sent.get(toolIndex - 1).has("tool_calls"),
                "a tool result must follow its assistant tool_calls message directly");
    }

    @Test
    void everyMessageIsCarriedUntilSomethingCompacts() {
        // The window used to keep only the last 24 and drop the rest even when it fit, with
        // the dropped part condensed by keyword matching. Selection no longer truncates: it
        // forwards everything from the compaction cursor, so nothing is lost until the budget
        // actually forces a compaction.
        List<JsonObject> history = new ArrayList<>();
        for (int i = 0; i < 40; i++) history.add(msg("user", "第 " + i + " 句"));
        history.add(cardReference("card-abc"));

        List<JsonObject> visible = ContextManager.visible(history, 0);
        assertEquals(40, visible.size(), "nothing is dropped for being old");
        for (JsonObject m : visible) {
            assertFalse("card".equals(m.get("role").getAsString()));
        }
    }
    private static JsonObject pinned(String content) {
        JsonObject message = msg("system", content);
        message.addProperty("_tier", ChatStore.TIER_PINNED);
        return message;
    }

    @Test
    void aPinnedMessageKeepsItsLogPosition() {
        List<JsonObject> history = List.of(msg("user", "旧句子"),
                pinned("记住旧句子"), msg("user", "新句子"));

        assertEquals(List.of("旧句子", "记住旧句子", "新句子"),
                ContextManager.visible(history, 0).stream()
                        .map(m -> m.get("content").getAsString()).toList());
    }

    @Test
    void aPinnedMessageSurvivesCompactionWithoutMovingToTheFront() {
        List<JsonObject> history = List.of(msg("user", "已经摘要"),
                pinned("不要忘记"), msg("user", "摘要之后"));

        assertEquals(List.of("不要忘记", "摘要之后"),
                ContextManager.visible(history, 2).stream()
                        .map(m -> m.get("content").getAsString()).toList());
    }

    @Test
    void aPinWrittenDuringAToolBatchIsDeferredUntilItsResult() {
        JsonObject assistant = msg("assistant", null);
        JsonArray calls = new JsonArray();
        JsonObject call = new JsonObject();
        call.addProperty("id", "call_pin");
        calls.add(call);
        assistant.add("tool_calls", calls);
        JsonObject result = msg("tool", "OK");
        result.addProperty("tool_call_id", "call_pin");

        assertEquals(List.of("assistant", "tool", "system"),
                rolesOf(ContextManager.visible(List.of(assistant, pinned("事实"), result), 0)));
    }

}
