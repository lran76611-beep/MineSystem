package com.minesystem.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.chat.ContextManager;
import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A tool result names its call by id, and a provider rejects the whole request when it cannot find
 * that call. So the stored conversation has to be one the provider would take back unchanged.
 *
 * <p>It was not. A model that means two lookups sometimes sends ONE call whose arguments are two
 * JSON objects glued together; each object is run separately, and the results were written under
 * {@code id-0} and {@code id-1} so the transcript could pair them - while the assistant message
 * stored the single call the model sent, under {@code id}. Nothing in the record carried the
 * suffixed ids, so {@link ContextManager#sendable} dropped both results as answering nothing and
 * dropped the call for having no result: the next request showed no trace of a lookup that had just
 * run, and the model asked for it again, with nothing to stop it repeating.
 */
class ToolCallExpansionTest {

    private static LlmClient.ToolCall call(String id, String name, String arguments) {
        return new LlmClient.ToolCall(id, name, arguments);
    }

    /** The request as it would be assembled: the assistant message, then its results. */
    private static List<JsonObject> request(List<LlmClient.ToolCall> calls) {
        List<JsonObject> history = new ArrayList<>();
        history.add(LlmClient.assistantMsgWithTools(null, calls));
        for (LlmClient.ToolCall c : calls) {
            history.add(LlmClient.toolMsg(c.id(), "结果 for " + c.id()));
        }
        return history;
    }

    @Test
    void gluedArgumentObjectsBecomeOneCallEach() {
        List<LlmClient.ToolCall> expanded = AgentLoop.expandCalls(List.of(call("c1", "list_items",
                "{\"mod\":\"ars_nouveau\",\"search\":\"lectern\"}{\"mod\":\"ars_nouveau\",\"search\":\"storage\"}")));

        assertEquals(2, expanded.size(), "two argument objects means two lookups");
        assertEquals("c1-0", expanded.get(0).id());
        assertEquals("c1-1", expanded.get(1).id());
        assertTrue(expanded.get(0).arguments().contains("lectern"),
                "each call carries its own arguments, not the glued string: "
                        + expanded.get(0).arguments());
        assertTrue(expanded.get(1).arguments().contains("storage"));
        assertEquals("list_items", expanded.get(1).name());
    }

    @Test
    void theStoredCallsAndTheirResultsSurviveTheRequestRepair() {
        // The whole point: what is stored has to come back out of sendable() untouched.
        List<LlmClient.ToolCall> expanded = AgentLoop.expandCalls(List.of(call("c1", "list_items",
                "{\"mod\":\"ars_nouveau\",\"search\":\"lectern\"}{\"mod\":\"ars_nouveau\",\"search\":\"storage\"}")));

        List<JsonObject> repaired = ContextManager.sendable(request(expanded));

        assertEquals(3, repaired.size(), "one assistant message and both results must survive");
        assertEquals(2, repaired.get(0).getAsJsonArray("tool_calls").size(),
                "neither call may be trimmed away");
        assertEquals("c1-0", repaired.get(1).get("tool_call_id").getAsString());
        assertEquals("c1-1", repaired.get(2).get("tool_call_id").getAsString());
    }

    @Test
    void theOldShapeIsWhatTheRepairThrewAway() {
        // Pinned as the regression: the assistant message as the model sent it, with results under
        // the suffixed ids the transcript needs. This is what shipped, and it loses everything.
        List<JsonObject> history = new ArrayList<>();
        history.add(LlmClient.assistantMsgWithTools(null,
                List.of(call("c1", "list_items", "{\"a\":1}{\"a\":2}"))));
        history.add(LlmClient.toolMsg("c1-0", "第一个结果"));
        history.add(LlmClient.toolMsg("c1-1", "第二个结果"));

        List<JsonObject> repaired = ContextManager.sendable(history);

        assertTrue(repaired.isEmpty(),
                "the call had no text besides its calls, so nothing at all reaches the model: "
                        + repaired);
    }

    @Test
    void aSingleArgumentObjectKeepsItsOwnIdUnsuffixed() {
        // The common case must not change shape, or every existing stored conversation would stop
        // matching the provider's prefix cache at the first tool call in it.
        List<LlmClient.ToolCall> expanded =
                AgentLoop.expandCalls(List.of(call("c1", "item_info", "{\"item\":\"钻石剑\"}")));

        assertEquals(1, expanded.size());
        assertEquals("c1", expanded.get(0).id(), "one object means no suffix");
        assertEquals(2, ContextManager.sendable(request(expanded)).size(),
                "one assistant message and its one result");
    }

    @Test
    void argumentsThatAreNotJsonAtAllStayOneCall() {
        // ToolArguments.all() reads nothing out of this, and the call still has to be answerable:
        // an unanswered call is removed from the request, and what is removed gets asked again.
        LlmClient.ToolCall original = call("c1", "item_info", "钻石剑");
        List<LlmClient.ToolCall> expanded = AgentLoop.expandCalls(List.of(original));

        assertEquals(1, expanded.size());
        assertSame(original, expanded.get(0), "nothing readable means nothing to split");
        assertEquals("c1", expanded.get(0).id());
    }

    @Test
    void twoCallsInOneBatchAreExpandedIndependently() {
        List<LlmClient.ToolCall> expanded = AgentLoop.expandCalls(List.of(
                call("a", "item_info", "{\"item\":\"铁锭\"}"),
                call("b", "list_items", "{\"mod\":\"create\"}{\"mod\":\"botania\"}")));

        assertEquals(3, expanded.size());
        assertEquals(List.of("a", "b-0", "b-1"),
                expanded.stream().map(LlmClient.ToolCall::id).toList());
        assertEquals(4, ContextManager.sendable(request(expanded)).size(),
                "one assistant message and three results");
    }

    @Test
    void anEmptyArgumentStringIsOneCallWithEmptyArguments() {
        // A tool with no parameters is called with nothing to say, which is not an error.
        List<LlmClient.ToolCall> expanded =
                AgentLoop.expandCalls(List.of(call("c1", "list_pinned", "")));

        assertEquals(1, expanded.size());
        assertEquals("c1", expanded.get(0).id());
        assertEquals("{}", expanded.get(0).arguments());
    }
}
