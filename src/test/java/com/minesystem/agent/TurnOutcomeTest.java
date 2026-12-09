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

class TurnOutcomeTest {
    @FunctionalInterface interface Response {
        LlmClient.ChatResult answer(int round, List<JsonObject> history, LlmClient.StreamCallback stream) throws Exception;
    }
    static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        String status;
        String text;
        int terminals;
        int chunks;
        public void onChunk(String delta) { chunks++; }
        public void onComplete(String text) { finish("complete", text); }
        public void onError(String error) { finish("error", error); }
        public void onCancelled(String text) { finish("cancelled", text); }
        public void onTruncated(String text) { finish("truncated", text); }
        void finish(String status, String text) { this.status = status; this.text = text; terminals++; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(10, TimeUnit.SECONDS)); }
    }
    static AgentLoop loop(ChatStore store, ToolRegistry registry, Response response, AtomicInteger rounds) {
        return new AgentLoop(store, registry, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                    List<JsonObject> tools, StreamCallback stream) throws Exception {
                return response.answer(rounds.incrementAndGet(), messages, stream);
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
        };
    }
    static ToolRegistry tools(AtomicInteger executions) {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new Tool() {
            public String name() { return "probe"; }
            public String description() { return "Offline probe"; }
            public JsonObject parametersSchema() { return new JsonObject(); }
            public String execute(JsonObject args) { executions.incrementAndGet(); return "result"; }
        });
        return registry;
    }
    static LlmClient.ChatResult call(boolean truncated) {
        return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("call", "probe", "{}")), truncated);
    }
    @Test void emptyAnswersRetryOnceAndNeverStoreAnEmptyFinal(@TempDir Path root) throws Exception {
        for (String empty : new String[]{null, "", "  ", "[e:idle]"}) {
            ChatStore store = new ChatStore(root.resolve("empty-" + System.nanoTime() + ".jsonl").toFile());
            AtomicInteger rounds = new AtomicInteger();
            AgentLoop loop = loop(store, new ToolRegistry(), (r,h,s) -> new LlmClient.ChatResult(empty, List.of()), rounds);
            try {
                Callback cb = new Callback(); loop.sendUserMessage("test", cb); cb.await();
                assertEquals("error", cb.status); assertEquals(2, rounds.get()); assertEquals(1, cb.terminals);
                assertEquals(AgentLoop.TurnStatus.ERROR, loop.turnOutcome().status());
                assertNotNull(loop.lastError());
                assertTrue(store.history().stream().noneMatch(m -> "assistant".equals(m.get("role").getAsString())));
            } finally { loop.shutdown(); }
        }
    }
    @Test void toolOnlyRoundAndEmptyRetryDoNotReplayTools(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        AgentLoop loop = loop(store, tools(executions), (r,h,s) -> {
            if (r == 1) return call(false);
            if (r == 2) return new LlmClient.ChatResult("", List.of());
            assertTrue(h.toString().contains("result"));
            assertFalse(h.toString().contains("_duration_ms"),
                    "measured timing is transcript metadata, not model input");
            // Round 3 is the request that requires speak, after round 2 ended without speaking.
            return SpeakCalls.answer(s, "s3", "answer");
        }, rounds);
        try {
            Callback cb = new Callback(); loop.sendUserMessage("test", cb); cb.await();
            assertEquals("complete", cb.status); assertEquals("answer", cb.text);
            assertEquals(3, rounds.get()); assertEquals(1, executions.get()); assertTrue(cb.chunks >= 1);
            assertEquals("answer", loop.turnOutcome().text());
            JsonObject recordedTool = store.history().stream()
                    .filter(message -> "tool".equals(message.get("role").getAsString()))
                    .findFirst().orElseThrow();
            assertTrue(recordedTool.has("_duration_ms"), "executed tools persist measured elapsed time");
            assertTrue(recordedTool.get("_duration_ms").getAsLong() >= 0);
            assertTrue(new ChatStore(root.resolve("chat.jsonl").toFile()).history().stream()
                    .anyMatch(message -> "tool".equals(message.get("role").getAsString())
                            && message.has("_duration_ms")), "the measured duration survives reload");
        } finally { loop.shutdown(); }
    }
    @Test void retryCannotExecuteNewSideEffects(@TempDir Path root) throws Exception {
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        AgentLoop loop = loop(new ChatStore(root.resolve("chat.jsonl").toFile()), tools(executions),
                (r,h,s) -> r == 1 ? new LlmClient.ChatResult("", List.of()) : call(false), rounds);
        try {
            Callback cb = new Callback(); loop.sendUserMessage("test", cb); cb.await();
            assertEquals("error", cb.status); assertEquals(0, executions.get()); assertEquals(2, rounds.get());
        } finally { loop.shutdown(); }
    }
    @Test void truncatedToolRoundPublishesReasonWithoutExecuting(@TempDir Path root) throws Exception {
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        AgentLoop loop = loop(new ChatStore(root.resolve("chat.jsonl").toFile()), tools(executions), (r,h,s) -> call(true), rounds);
        try {
            Callback cb = new Callback(); loop.sendUserMessage("test", cb); cb.await();
            assertEquals("truncated", cb.status); assertEquals(0, executions.get());
            assertEquals(AgentLoop.TurnStatus.TRUNCATED, loop.turnOutcome().status());
            assertFalse(loop.turnOutcome().reason().isBlank()); assertEquals(1, rounds.get());
        } finally { loop.shutdown(); }
    }
    @Test void cancellationAndLinkageFailureHaveExplicitTerminals(@TempDir Path root) throws Exception {
        for (boolean cancel : new boolean[]{true, false}) {
            AgentLoop loop = loop(new ChatStore(root.resolve("chat-"+cancel+".jsonl").toFile()), new ToolRegistry(), (r,h,s) -> {
                if (cancel) throw new LlmClient.CancelledException("cancelled");
                throw new NoClassDefFoundError("offline missing dependency");
            }, new AtomicInteger());
            try {
                Callback cb = new Callback(); loop.sendUserMessage("test", cb); cb.await();
                assertEquals(cancel ? "cancelled" : "error", cb.status); assertEquals(1, cb.terminals);
                assertFalse(loop.turnOutcome().reason().isBlank());
            } finally { loop.shutdown(); }
        }
    }
    @Test void slotSwitchCannotWriteALateReplyIntoTheNewConversation(@TempDir Path root) throws Exception {
        ChatStore oldStore = new ChatStore(root.resolve("old.jsonl").toFile());
        ChatStore newStore = new ChatStore(root.resolve("new.jsonl").toFile());
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AgentLoop loop = loop(oldStore, new ToolRegistry(), (r,h,s) -> {
            s.onToolDelta("0", SpeakTool.NAME, "{\"text\":\"partial");
            started.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS));
            s.onToolDelta("0", SpeakTool.NAME, " late\",\"final\":true}");
            return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("s1", SpeakTool.NAME,
                    "{\"text\":\"partial late\",\"final\":true}")));
        }, new AtomicInteger());
        try {
            Callback cb = new Callback(); loop.sendUserMessage("test", cb);
            assertTrue(started.await(10, TimeUnit.SECONDS));
            loop.rebindChatStore(newStore); release.countDown(); cb.await();
            assertEquals("cancelled", cb.status);
            assertEquals(1, cb.chunks);
            assertTrue(newStore.transcriptHistory().isEmpty());
            assertEquals("", loop.turnOutcome().text());
            assertEquals(AgentLoop.TurnStatus.COMPLETE, loop.turnOutcome().status());
            assertTrue(oldStore.transcriptHistory().toString().contains("partial"));
        } finally { release.countDown(); loop.shutdown(); }
    }

    @Test void sameLogRecreationKeepsTheTurnAndStoresItsReplyInTheCurrentObject(@TempDir Path root) throws Exception {
        ChatStore oldStore = new ChatStore(root.resolve("chat.jsonl").toFile());
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AgentLoop loop = loop(oldStore, new ToolRegistry(), (r,h,s) -> {
            started.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS));
            return new LlmClient.ChatResult("answer", List.of());
        }, new AtomicInteger());
        try {
            Callback cb = new Callback(); loop.sendUserMessage("test", cb);
            assertTrue(started.await(10, TimeUnit.SECONDS));
            ChatStore recreated = new ChatStore(root.resolve("chat.jsonl").toFile());
            loop.rebindChatStore(recreated); release.countDown(); cb.await();
            assertEquals("complete", cb.status);
            assertEquals("answer", loop.turnOutcome().text());
            assertTrue(recreated.transcriptHistory().toString().contains("answer"));
        } finally { release.countDown(); loop.shutdown(); }
    }

    @Test void callbackFailureDoesNotLeaveTheLoopBusyOrOverwriteSuccess(@TempDir Path root) throws Exception {
        AgentLoop loop = loop(new ChatStore(root.resolve("chat.jsonl").toFile()), new ToolRegistry(),
                (r,h,s) -> new LlmClient.ChatResult("answer", List.of()), new AtomicInteger());
        try {
            Callback cb = new Callback() {
                @Override public void onComplete(String text) { super.onComplete(text); throw new IllegalStateException("display failed"); }
            };
            loop.sendUserMessage("test", cb); cb.await();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (loop.isBusy() && System.nanoTime() < deadline) Thread.sleep(5);
            assertFalse(loop.isBusy()); assertEquals(1, cb.terminals);
            assertEquals(AgentLoop.TurnStatus.COMPLETE, loop.turnOutcome().status());
            assertNull(loop.lastError());
        } finally { loop.shutdown(); }
    }
}
