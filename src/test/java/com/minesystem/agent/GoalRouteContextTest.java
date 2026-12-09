package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.GoalGuidanceSkill;
import com.minesystem.goals.GoalProgress;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GoalRouteContextTest {
    // The route is rebuilt for every round and never stored, as before. What changed is where it
    // sits: just before the player's line rather than after everything, so the last thing an
    // ordinary turn reads is the player and not the plan.
    @Test void latestRouteIsSentBeforeThePlayerOnEveryToolRoundAndNeverStored(@TempDir Path root) throws Exception {
        GoalProgress progress = new GoalProgress("test");
        progress.routeGoalId = "goal"; progress.routeSummary = "route-before";
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        ToolRegistry tools = new ToolRegistry();
        tools.register(new Tool() {
            public String name() { return "update_route"; }
            public String description() { return "test"; }
            public JsonObject parametersSchema() { return new JsonObject(); }
            public String execute(JsonObject args) { progress.routeSummary = "route-after"; return "saved"; }
        });
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = new AgentLoop(store, tools, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                                             List<JsonObject> definitions, StreamCallback stream) {
                int round = rounds.incrementAndGet();
                int routeAt = -1, playerAt = -1;
                for (int i = 0; i < messages.size(); i++) {
                    JsonObject message = messages.get(i);
                    String content = message.has("content") && message.get("content").isJsonPrimitive()
                            ? message.get("content").getAsString() : "";
                    if (content.contains(round == 1 ? "route-before" : "route-after")) routeAt = i;
                    if ("分析目标".equals(content)) playerAt = i;
                }
                assertTrue(routeAt >= 0, "the latest route must be in the request: " + messages);
                assertTrue(messages.get(routeAt).get("content").getAsString().contains(RequestLayout.ROUTE_LABEL),
                        "the route must say it is a record, not the player");
                assertTrue(routeAt < playerAt, "the route goes before the player's line: " + messages);
                assertTrue(routeAt < messages.size() - 1, "an ordinary turn must not end on the route");
                if (round == 1) return new ChatResult("", List.of(new ToolCall("route-call", "update_route", "{}")));
                return SpeakCalls.answer(stream, "route-answer", "好的。");
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected JsonObject routeMessage() { return ChatStore.situationMsg(GoalGuidanceSkill.context(progress)); }
        };
        try {
            TurnOutcomeTest.Callback callback = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("分析目标", callback); callback.await();
            assertEquals("complete", callback.status, callback.text);
            assertEquals(2, rounds.get());
            assertFalse(store.history().toString().contains("route-before"));
            assertFalse(store.history().toString().contains("route-after"));
        } finally { loop.shutdown(); }
    }
}
