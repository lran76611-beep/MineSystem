package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteProgressTest {
    @Test void labelsDistinguishBeginInspectionAndSaveWithoutExposingSummary() {
        assertEquals("开始整合包路线分析", AgentLoop.toolLabel("pack_route", "{\"action\":\"begin\"}"));
        assertEquals("读取路线定义（第 281 项起）", AgentLoop.toolLabel("pack_route", "{\"action\":\"inspect\",\"offset\":280}"));
        assertEquals("保存整合包路线", AgentLoop.toolLabel("pack_route", "{\"action\":\"save\",\"summary\":\"private-text\"}"));
        assertEquals("查看整合包路线", AgentLoop.toolLabel("pack_route", "{}"));
        assertFalse(AgentLoop.toolLabel("pack_route", "{\"action\":{},\"summary\":\"private-text\"}").contains("private-text"));
    }

    @Test void guardCountsEquivalentRequestsAcrossInterleavedCallsButNotChangedResults() {
        var guard = new PackAnalysisPolicy.ProgressGuard();
        JsonObject read = com.google.gson.JsonParser.parseString("{\"action\":\"read\"}").getAsJsonObject();
        assertFalse(guard.repeated("pack_route", new JsonObject(), "empty"));
        assertFalse(guard.repeated("find_recipes", read, "empty"));
        assertFalse(guard.repeated("pack_route", read, "empty"));
        assertFalse(guard.repeated("pack_route", read, "coverage advanced"));
        assertTrue(guard.repeated("pack_route", read, "empty"));
        assertFalse(new PackAnalysisPolicy.ProgressGuard().repeated("pack_route", read, "empty"));
        var ordered = new PackAnalysisPolicy.ProgressGuard();
        JsonObject first = com.google.gson.JsonParser.parseString("{\"action\":\"inspect\",\"offset\":0}").getAsJsonObject();
        JsonObject second = com.google.gson.JsonParser.parseString("{\"offset\":0,\"action\":\"inspect\"}").getAsJsonObject();
        assertFalse(ordered.repeated("pack_route", first, "page"));
        assertFalse(ordered.repeated("pack_route", second, "page"));
        assertTrue(ordered.repeated("pack_route", first, "page"));
    }

    @Test void playerRequestedReadsDoNotAcquireAutomaticTurnLimit(@TempDir Path root) throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register(new Tool() {
            public String name() { return "pack_route"; }
            public String description() { return "offline read"; }
            public JsonObject parametersSchema() { return new JsonObject(); }
            public String execute(JsonObject args) { return "same route"; }
        });
        AgentLoop loop = new AgentLoop(new ChatStore(root.resolve("chat.jsonl").toFile()), registry, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                int round = rounds.incrementAndGet();
                return round > 4 ? new ChatResult("", List.of(SpeakCalls.call("s" + round, "已读取。")))
                        : new ChatResult("", List.of(new ToolCall("u" + round, "pack_route", "{}")));
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected String buildSituation(boolean story) { return "offline situation"; }
            @Override protected JsonObject routeMessage() { return null; }
        };
        try {
            Callback cb = new Callback(); loop.sendUserMessage("查看路线", cb); cb.await();
            assertEquals("complete", cb.status); assertEquals(5, rounds.get());
        } finally { loop.shutdown(); }
    }

    private static AgentLoop fixtureLoop(ChatStore store, ToolRegistry registry, LlmClient analysisClient) {
        return new AgentLoop(store, registry, new LlmClient()) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected LlmClient createPackAnalysisClient() { return analysisClient; }
            @Override protected String buildSituation(boolean story) { return "offline situation"; }
            @Override protected JsonObject routeMessage() { return null; }
        };
    }

    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1); String status, reason = "";
        public void onChunk(String delta) {}
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; reason = error; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        public void onTruncated(String partial) { status = "truncated"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(15, TimeUnit.SECONDS)); }
    }
}
