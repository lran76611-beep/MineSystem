package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.OpenAiChatProtocol;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A thinking model's reasoning goes back with the rest of its turn and is never stored (docs/HANDOFF_REASONING_PASSBACK.md). */
class ReasoningPassbackTest {
    @Test void theStreamKeepsTheReasoningApartFromTheAnswer() throws Exception {
        String stream = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先看背包，\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"再查配方。\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\n"
                + "data: [DONE]\n\n";
        AtomicInteger chunks = new AtomicInteger();
        LlmClient.ChatResult result = new OpenAiChatProtocol().parseStream(
                new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8)), delta -> chunks.incrementAndGet());
        assertEquals("好", result.content());
        assertEquals("先看背包，再查配方。", result.reasoning());
        assertEquals(1, chunks.get(), "reasoning is not streamed as her words");
        assertEquals("", new LlmClient.ChatResult("x", List.of()).reasoning());
    }

    @Test void onlyTheMatchingToolMessageGetsACopyWithItsReasoning() {
        JsonObject asked = LlmClient.assistantMsgWithTools(null, List.of(new LlmClient.ToolCall("c1", "query_goals", "{}")));
        JsonObject other = LlmClient.assistantMsgWithTools(null, List.of(new LlmClient.ToolCall("c2", "query_goals", "{}")));
        JsonObject user = LlmClient.userMsg("你好");
        List<JsonObject> sent = LlmClient.withReasoning(List.of(user, asked, other), Map.of("c1", "想清楚了"));
        assertEquals("想清楚了", sent.get(1).get(LlmClient.REASONING_FIELD).getAsString());
        assertFalse(asked.has(LlmClient.REASONING_FIELD), "the stored message is not changed");
        assertSame(other, sent.get(2));
        assertSame(user, sent.get(0));
    }

    @Test void aToolLoopSendsEachRoundsReasoningBackAndStoresNone() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        AtomicInteger round = new AtomicInteger();
        ToolRegistry tools = new ToolRegistry();
        tools.register(new Tool() {
            @Override public String name() { return "query_goals"; }
            @Override public String description() { return "synthetic read"; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return "目标：砍树"; }
        });
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> offered,
                                             StreamCallback stream) {
                requests.add(messages.toString());
                if (round.incrementAndGet() == 1)
                    return new ChatResult("", List.of(new ToolCall("look-1", "query_goals", "{}")), false,
                            Usage.NONE, null, "用户问下一步，先查目标。");
                return SpeakCalls.answer(stream, "say", "先去砍树。");
            }
        };
        ChatStore store = ChatStore.memoryOnly();
        AgentLoop loop = new AgentLoop(store, tools, client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected com.minesystem.state.CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
        };
        try {
            CountDownLatch done = new CountDownLatch(1);
            loop.sendUserMessage("下一步做什么？", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) { }
                @Override public void onComplete(String text) { done.countDown(); }
                @Override public void onError(String error) { done.countDown(); }
            });
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(2, requests.size());
            assertFalse(requests.get(0).contains("reasoning_content"));
            assertTrue(requests.get(1).contains("\"reasoning_content\":\"用户问下一步，先查目标。\""), requests.get(1));
            assertFalse(store.history().toString().contains("reasoning_content"), "the reasoning is never saved");
        } finally {
            loop.shutdown();
        }
    }
}
