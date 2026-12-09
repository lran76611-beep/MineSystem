package com.minesystem.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A damaged tool batch must not end the conversation.
 *
 * <p>Written from a real 400: "Messages with role 'tool' must be a response to a preceding message
 * with 'tool_calls'", on round 1, twice, from a session that had changed nothing. The cause was the
 * load window. The store keeps the log's last sixty lines, the cut landed inside a tool batch, and
 * so the first message the model saw was a result whose assistant message sat one line above the
 * window. Every request from that session was rejected, and nothing in the failure said so - the cut
 * is in memory, and the file itself looks perfectly healthy.
 *
 * <p>Both fixes are pinned here: the window no longer opens mid-batch, and the request is repaired
 * before it is sent in case anything else ever produces the same shape.
 */
class ToolBatchRepairTest {

    // ---- the load window ----------------------------------------------------

    /**
     * The real shape: a log whose last-sixty-line cut lands on the second result of a batch.
     *
     * <p>The batch sits at lines 9-11 of 70, so the cut would open on {@code line 10} - a result
     * whose asking message is one line above it.
     */
    @Test
    void theWindowNeverOpensInsideAToolBatch(@TempDir Path dir) throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 9; i++) lines.add(json(user("旧消息 " + i)));
        lines.add(json(assistantWithCalls(null, "call_a", "call_b")));
        lines.add(json(toolResult("call_a", "第一个结果")));
        lines.add(json(toolResult("call_b", "第二个结果")));
        for (int i = 12; i < 70; i++) lines.add(json(user("尾巴 " + i)));
        assertEquals(70, lines.size(), "precondition: the cut would land on line 10, a result");
        File log = dir.resolve("chat.jsonl").toFile();
        Files.write(log.toPath(), lines, StandardCharsets.UTF_8);

        List<JsonObject> window = new ChatStore(log).history();

        assertEquals(61, window.size(), "the batch came with the window instead of being halved");
        assertEquals("assistant", ContextManager.roleOf(window.get(0)),
                "the window opened on a result, and the provider rejects that");
        assertEquals(2, window.get(0).getAsJsonArray("tool_calls").size());
        // And the point of the exercise: what would be sent is acceptable.
        assertNoUnansweredResults(ContextManager.visible(window, 0));
    }

    @Test
    void aWindowThatAlreadyOpensOnTheAskingMessageIsLeftAlone(@TempDir Path dir) throws Exception {
        // The cut may also land exactly on the assistant message: nothing has to move, and the
        // batch travels with the window just as it is.
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) lines.add(json(user("旧消息 " + i)));
        lines.add(json(assistantWithCalls(null, "call_a", "call_b")));
        lines.add(json(toolResult("call_a", "第一个结果")));
        lines.add(json(toolResult("call_b", "第二个结果")));
        for (int i = 13; i < 70; i++) lines.add(json(user("尾巴 " + i)));
        assertEquals(70, lines.size(), "precondition: the cut lands on the asking message");
        File log = dir.resolve("chat.jsonl").toFile();
        Files.write(log.toPath(), lines, StandardCharsets.UTF_8);

        List<JsonObject> window = new ChatStore(log).history();

        assertEquals(60, window.size(), "nothing was stepped over");
        assertEquals("assistant", ContextManager.roleOf(window.get(0)));
        assertNoUnansweredResults(ContextManager.visible(window, 0));
    }

    // ---- the repair, for anything the window cannot help --------------------

    @Test
    void aResultWithNoCallAboveItIsDropped() {
        List<JsonObject> visible = List.of(
                user("你还在吗"),
                toolResult("call_gone", "结果"),
                assistant("在。"));

        List<JsonObject> sendable = ContextManager.sendable(visible);

        assertEquals(2, sendable.size());
        assertEquals("user", ContextManager.roleOf(sendable.get(0)));
        assertEquals("assistant", ContextManager.roleOf(sendable.get(1)));
    }

    @Test
    void aBatchMissingOneAnswerLosesThatCall() {
        // An unanswered call is as invalid as an orphaned result, so half a batch cannot go out.
        List<JsonObject> visible = List.of(
                assistantWithCalls(null, "call_a", "call_b"),
                toolResult("call_a", "第一个结果"));

        List<JsonObject> sendable = ContextManager.sendable(visible);

        assertEquals(2, sendable.size());
        JsonArray calls = sendable.get(0).getAsJsonArray("tool_calls");
        assertEquals(1, calls.size(), "only the answered call may stay: " + calls);
        assertEquals("call_a", calls.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("call_a", sendable.get(1).get("tool_call_id").getAsString());
    }

    @Test
    void aBatchWithNoAnswersGoesEntirely() {
        // Nothing answered and nothing said: that message was a tool round, not a sentence.
        List<JsonObject> visible = List.of(
                user("帮我看看"),
                assistantWithCalls(null, "call_a", "call_b"),
                user("在吗"));

        List<JsonObject> sendable = ContextManager.sendable(visible);

        assertEquals(2, sendable.size());
        assertEquals("user", ContextManager.roleOf(sendable.get(1)), "the empty call round is gone");
    }

    @Test
    void aBatchWithNoAnswersButWithTextKeepsTheText() {
        // A model that wrote something and then lost its results still said something.
        List<JsonObject> visible = List.of(
                assistantWithCalls("我查一下。", "call_a"),
                user("好"));

        List<JsonObject> sendable = ContextManager.sendable(visible);

        assertEquals(2, sendable.size());
        assertFalse(sendable.get(0).has("tool_calls"), "the call goes with its missing result");
        assertEquals("我查一下。", sendable.get(0).get("content").getAsString());
    }

    @Test
    void aResultAfterSomethingElseIsNotAnAnswer() {
        // The rule is "immediately below", so a message in between ends the batch.
        List<JsonObject> visible = List.of(
                assistantWithCalls(null, "call_a"),
                user("打断一下"),
                toolResult("call_a", "迟到的结果"));

        List<JsonObject> sendable = ContextManager.sendable(visible);

        assertEquals(1, sendable.size());
        assertEquals("user", ContextManager.roleOf(sendable.get(0)));
    }

    @Test
    void aCardRowBetweenResultsDoesNotBreakTheBatch() {
        // The real file's shape: a created card is recorded between the calls and their results.
        // Cards are not chat turns, so they never reach the model - and dropping them has to leave
        // a batch that is still in order.
        List<JsonObject> visible = List.of(
                assistantWithCalls(null, "call_a", "call_b"),
                card("card-1"),
                toolResult("call_a", "第一个结果"),
                card("card-2"),
                toolResult("call_b", "第二个结果"));

        List<JsonObject> sendable = ContextManager.sendable(ContextManager.visible(visible, 0));

        assertEquals(3, sendable.size(), "two cards out, the batch intact: " + sendable);
        assertEquals("assistant", ContextManager.roleOf(sendable.get(0)));
        assertEquals(2, sendable.get(0).getAsJsonArray("tool_calls").size());
        assertNoUnansweredResults(sendable);
    }

    @Test
    void aHealthyBatchIsHandedBackUntouched() {
        // The repair must be invisible when there is nothing to repair - the same objects come back,
        // so nothing downstream gets a copy where it expected the stored message.
        JsonObject ask = assistantWithCalls(null, "call_a");
        JsonObject answer = toolResult("call_a", "结果");
        JsonObject said = assistant("就这些。");

        List<JsonObject> sendable =
                ContextManager.sendable(List.of(user("查一下"), ask, answer, said));

        assertEquals(4, sendable.size());
        assertSame(ask, sendable.get(1));
        assertSame(answer, sendable.get(2));
        assertSame(said, sendable.get(3));
    }

    // ---- helpers -----------------------------------------------------------

    /** Fails when a result has no call above it, or a call has no result - the provider's rules. */
    private static void assertNoUnansweredResults(List<JsonObject> messages) {
        Set<String> live = new HashSet<>();
        for (JsonObject message : messages) {
            if ("tool".equals(ContextManager.roleOf(message))) {
                String id = message.get("tool_call_id").getAsString();
                assertTrue(live.remove(id),
                        "a result with no call above it would be rejected: " + id);
                continue;
            }
            live.clear();
            if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
                for (var call : message.getAsJsonArray("tool_calls")) {
                    live.add(call.getAsJsonObject().get("id").getAsString());
                }
            }
        }
        assertTrue(live.isEmpty(), "a call with no result would be rejected: " + live);
    }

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

    private static JsonObject assistantWithCalls(String text, String... ids) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "assistant");
        if (text == null) {
            m.add("content", com.google.gson.JsonNull.INSTANCE);
        } else {
            m.addProperty("content", text);
        }
        JsonArray calls = new JsonArray();
        for (String id : ids) {
            JsonObject call = new JsonObject();
            call.addProperty("id", id);
            call.addProperty("type", "function");
            JsonObject fn = new JsonObject();
            fn.addProperty("name", "some_tool");
            fn.addProperty("arguments", "{}");
            call.add("function", fn);
            calls.add(call);
        }
        m.add("tool_calls", calls);
        return m;
    }

    private static JsonObject toolResult(String callId, String content) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "tool");
        m.addProperty("tool_call_id", callId);
        m.addProperty("content", content);
        return m;
    }

    /** A card reference: role "card", which is the store's own bookkeeping, not a chat role. */
    private static JsonObject card(String id) {
        JsonObject m = new JsonObject();
        m.addProperty("role", "card");
        m.addProperty("_card", id);
        m.addProperty("_tier", "tool");
        return m;
    }

    private static String json(JsonObject message) {
        return message.toString();
    }
}
