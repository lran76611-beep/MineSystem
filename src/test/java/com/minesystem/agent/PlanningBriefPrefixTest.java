package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Field log 2026-11-16 10:31-10:41: every planning round re-billed 7k-11k prompt tokens, because the
 * brief (the planning turn's request-only user line) was placed after the growing tool transcript, so
 * the previous request's cached prefix ended right before it. The brief must sit before the transcript.
 */
class PlanningBriefPrefixTest {
    private static final String BRIEF = "synthetic-planning-brief";

    private static AgentLoop loop(ChatStore store) {
        return new AgentLoop(store, new ToolRegistry(), new LlmClient()) {
            @Override protected JsonObject routeMessage() { return null; }
        };
    }

    @SuppressWarnings("unchecked")
    private static List<JsonObject> assemble(AgentLoop loop, String instruction, JsonObject extra) throws Exception {
        Method method = AgentLoop.class.getDeclaredMethod("assembledContext", ProviderSpec.class,
                String.class, JsonObject.class, String.class);
        method.setAccessible(true);
        return (List<JsonObject>) method.invoke(loop, ProviderSpec.defaults("custom"), instruction, extra, "synthetic-system");
    }

    @SuppressWarnings("unchecked")
    private static ThreadLocal<BooleanSupplier> local(AgentLoop loop, String name) throws Exception {
        Field field = AgentLoop.class.getDeclaredField(name); field.setAccessible(true);
        return (ThreadLocal<BooleanSupplier>) field.get(loop);
    }

    private static String text(JsonObject m) {
        return m.has("content") && !m.get("content").isJsonNull() ? m.get("content").getAsString() : "";
    }

    @Test void planningRoundsExtendThePreviousRequestInsteadOfRebillingTheBrief() throws Exception {
        ChatStore transcript = ChatStore.memoryOnly();
        AgentLoop loop = loop(transcript);
        ThreadLocal<BooleanSupplier> owner = local(loop, "packPlanningBinding");
        try {
            owner.set(() -> true);
            JsonObject brief = LlmClient.userMsg(BRIEF);
            List<JsonObject> first = assemble(loop, null, brief);
            transcript.add(LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("p1", "find_recipes", "{}"))));
            transcript.add(LlmClient.toolMsg("p1", "synthetic-lookup-result"));
            List<JsonObject> second = assemble(loop, null, brief);

            assertEquals(BRIEF, text(second.get(1)), "the brief follows the system prompt directly");
            assertTrue(second.size() > first.size());
            assertEquals(first.toString(), second.subList(0, first.size()).toString(),
                    "round two must start with every byte of round one, so the provider cache covers the brief");
        } finally { owner.remove(); loop.shutdown(); }
    }

    @Test void ordinaryProactiveTurnsKeepTheRequestOnlyLineLast() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        store.add(LlmClient.userMsg("earlier"));
        store.add(LlmClient.assistantMsg("[e:idle] reply"));
        AgentLoop loop = loop(store);
        try {
            List<JsonObject> sent = assemble(loop, null, LlmClient.userMsg("request-only-observation"));
            int at = -1;
            for (int i = 0; i < sent.size(); i++) if (text(sent.get(i)).equals("request-only-observation")) at = i;
            assertTrue(at > 2, "a conversational turn still puts the observation after the history");
        } finally { loop.shutdown(); }
    }
}
