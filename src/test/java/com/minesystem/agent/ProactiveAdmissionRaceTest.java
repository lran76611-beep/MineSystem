package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ProactiveAdmissionRaceTest {
    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status;
        volatile String text;
        final StringBuilder chunks = new StringBuilder();
        @Override public void onChunk(String delta) { chunks.append(delta); }
        @Override public void onComplete(String text) { finish("complete", text); }
        @Override public void onCancelled(String text) { finish("cancelled", text); }
        @Override public void onError(String text) { finish("error", text); }
        private void finish(String status, String text) { this.status = status; this.text = text; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(10, TimeUnit.SECONDS)); }
    }

    private static AgentLoop loop(ChatStore store, LlmClient client) {
        return new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
        };
    }

    @Test
    void userRequestQueuedBeforeProactiveSubmissionWinsAdmission() throws Exception {
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                    List<JsonObject> tools, StreamCallback stream) {
                return new ChatResult("Ordinary reply.", List.of());
            }
        };
        AgentLoop loop = loop(ChatStore.memoryOnly(), client);
        Field field = AgentLoop.class.getDeclaredField("executor");
        field.setAccessible(true);
        ExecutorService executor = (ExecutorService) field.get(loop);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            executor.submit(() -> {
                entered.countDown();
                try { release.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Callback user = new Callback();
            Callback proactive = new Callback();
            loop.sendUserMessage("ordinary user turn", user);
            assertFalse(loop.sendProactive("environment candidate", "", false, proactive));
            assertNull(proactive.status, "admission rejection is a deferral, not a generated failure");
            release.countDown();
            user.await();
            assertEquals("complete", user.status);
        } finally { release.countDown(); loop.shutdown(); }
    }

    @Test
    void proactiveAdmissionDoesNotPreventLaterExplicitUserSubmission() throws Exception {
        CountDownLatch inModel = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ChatStore store = ChatStore.memoryOnly();
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                    List<JsonObject> tools, StreamCallback stream) throws Exception {
                boolean first = calls.incrementAndGet() == 1;
                if (first) { inModel.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); }
                String answer = first ? "Superseded proactive reply." : "Explicit user reply.";
                stream.onChunk(answer);
                return new ChatResult(answer, List.of());
            }
        };
        AgentLoop loop = loop(store, client);
        try {
            Callback proactive = new Callback();
            Callback user = new Callback();
            assertTrue(loop.sendProactive("candidate", "", false, proactive));
            assertTrue(inModel.await(5, TimeUnit.SECONDS));
            loop.sendUserMessage("explicit next turn", user);
            release.countDown();
            proactive.await();
            user.await();
            assertEquals("cancelled", proactive.status);
            assertEquals("", proactive.chunks.toString(), "superseded chunks must not reach presentation");
            assertEquals("complete", user.status);
            assertEquals("Explicit user reply.", user.text);
            assertTrue(store.history().stream().noneMatch(m -> m.has("content")
                    && m.get("content").isJsonPrimitive()
                    && "Superseded proactive reply.".equals(m.get("content").getAsString())));
        } finally { release.countDown(); loop.shutdown(); }
    }
}
