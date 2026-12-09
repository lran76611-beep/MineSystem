package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PackAnalysisPolicyTest {
    private static JsonObject args(String action) {
        JsonObject obj = new JsonObject(); obj.addProperty("action", action); return obj;
    }
    @Test void whitelistIsReadAndPlanningOnly() {
        for (String action : List.of("read", "begin", "inspect", "write_chapter", "write_overview", "finish", "select"))
            assertTrue(PackAnalysisPolicy.permits("pack_route", args(action)), action);
        for (String action : List.of("edit", "delete", "pause", "resume", "save", "FINISH", "unknown"))
            assertFalse(PackAnalysisPolicy.permits("pack_route", args(action)), action);
        for (String name : List.of("confirm_goal", "claim_goal_reward", "create_quest", "abandon_quest",
                "delete_quest", "complete_step", "claim_rewards", "goal_guidance", "adjust_affinity", "make_card"))
            assertFalse(PackAnalysisPolicy.permits(name, new JsonObject()), name);
        assertFalse(PackAnalysisPolicy.permits("pack_route", JsonParser.parseString("{\"action\":true}").getAsJsonObject()));
        assertFalse(PackAnalysisPolicy.permits("pack_route", JsonParser.parseString("{\"action\":null}").getAsJsonObject()));
        assertFalse(AgentLoop.mayExecuteTools(false));
        assertTrue(AgentLoop.mayExecuteTools(true));
    }

    @Test void routePromptsSeparateSummaryAnalysisFromMainTaskPlanning() {
        String analysis = com.minesystem.goals.PackRouteTool.ANALYSIS_INSTRUCTION;
        // The route procedure travels with pack_route, not in every conversation's system prompt.
        String route = PackAnalysisPolicy.ROUTE_RULES;
        assertTrue(new com.minesystem.goals.PackRouteTool().description().startsWith(route));
        assertFalse(PackAnalysisPolicy.KNOWLEDGE_RULES.contains("pack_route"));
        assertTrue(PackAnalysisPolicy.KNOWLEDGE_RULES.contains("find_recipes"));
        assertTrue(analysis.contains("pack_route(action=read) 一次"));
        assertTrue(analysis.contains("全部栏目都有内容才能 finish"));
        assertTrue(analysis.contains("write_chapter") && analysis.contains("write_overview"));
        assertTrue(analysis.contains("不得 select"));
        assertTrue(analysis.contains("禁止创建、放弃、删除、完成任务"));
        assertTrue(analysis.contains("running"));
        assertTrue(analysis.contains("own_analysis_active=true"));
        assertTrue(analysis.contains("continue the same private analysis"));
        assertTrue(analysis.contains("同一 analysis_token"));
        assertTrue(analysis.contains("不得等待"));
        assertTrue(route.contains("action=read"));
        assertTrue(route.contains("begin 一次"));
        assertTrue(route.contains("analysis_running=true"));
        assertTrue(route.contains("select"));
        assertTrue(route.contains("已有未完成目标即使暂时锁定也不覆盖"));
        assertTrue(route.contains("pause"));
        assertTrue(route.contains("resume"));
        assertTrue(route.contains("revision"));
        assertTrue(route.contains("非人格故事"));
        assertFalse(route.contains("own_analysis_active"));
    }
    private static void tool(ToolRegistry registry, String name, AtomicInteger count, Runnable after) {
        registry.register(new Tool() {
            public String name() { return name; }
            public String description() { return "offline fixture"; }
            public JsonObject parametersSchema() { return new JsonObject(); }
            public String execute(JsonObject args) { count.incrementAndGet(); after.run(); return "fixture-read"; }
        });
    }
    private static AgentLoop loop(ChatStore store, ToolRegistry registry, LlmClient analysisClient) {
        return new AgentLoop(store, registry, new LlmClient()) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected LlmClient createPackAnalysisClient() { return analysisClient; }
            @Override protected String buildSituation(boolean story) { assertFalse(story); return "offline situation"; }
            @Override protected JsonObject routeMessage() { return null; }
        };
    }
    @Test void ordinaryProactiveStillRejectsAllTools(@TempDir Path root) throws Exception {
        AtomicInteger calls = new AtomicInteger(); ToolRegistry registry = new ToolRegistry();
        tool(registry, "pack_route", calls, () -> {});
        AgentLoop loop = new AgentLoop(new ChatStore(root.resolve("chat.jsonl").toFile()), registry, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                return new ChatResult("", List.of(new ToolCall("a", "pack_route", "{}")));
            }
        }) { @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); } };
        try {
            Callback cb = new Callback(); loop.sendProactive("观察", "说一句话", cb); cb.await();
            assertEquals("error", cb.status); assertEquals(0, calls.get());
        } finally { loop.shutdown(); }
    }

    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1); String status;
        public void onChunk(String delta) {}
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        public void onTruncated(String partial) { status = "truncated"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(10, TimeUnit.SECONDS)); }
    }
}
