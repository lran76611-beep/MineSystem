package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.minesystem.chat.reference.ReferenceDrafts;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.OpenAiChatProtocol;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ChatReferenceTurnTest {
    private static ChatReference reference() {
        return ChatReference.of(ChatReference.Kind.ITEM, "synthetic:ore", "registry", "Synthetic ore", "Read-only test data");
    }
    private static AgentLoop loop(ChatStore store, LlmClient client) {
        return new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
        };
    }
    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String error;
        public void onChunk(String delta) { }
        public void onComplete(String text) { done.countDown(); }
        public void onError(String error) { this.error = error; done.countDown(); }
        public void onCancelled(String partial) { done.countDown(); }
    }
    @Test void referenceOnlyTurnStoresOneUserRowAndIncludesBoundedDataInModelContext() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicReference<List<JsonObject>> wire = new AtomicReference<>();
        AgentLoop loop = loop(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                wire.set(messages.stream().map(JsonObject::deepCopy).toList());
                return new ChatResult("Synthetic response", List.of());
            }
        });
        Callback callback = new Callback();
        try {
            assertTrue(loop.sendReferencedMessage("", List.of(reference()), store, store.historyEpoch(), callback));
            assertTrue(callback.done.await(15, TimeUnit.SECONDS)); assertNull(callback.error);
            var users = store.history().stream().filter(m -> "user".equals(m.get("role").getAsString()) && !ChatStore.isSituation(m)).toList();
            assertEquals(1, users.size());
            assertEquals("", ChatReferences.displayText(users.get(0)));
            assertEquals(List.of(reference()), ChatReferences.fromMessage(users.get(0)));
            assertTrue(wire.get().stream().anyMatch(m -> m.has("content") && m.get("content").getAsString().contains("synthetic:ore")));
            JsonObject body = new OpenAiChatProtocol().buildBody(ProviderSpec.defaults("custom"), wire.get(), List.of());
            assertTrue(body.toString().contains("synthetic:ore"));
            assertFalse(body.toString().contains("_reference"));
            assertTrue(wire.get().stream().noneMatch(m -> m.has("_references") || m.has("_reference_text")));
        } finally { loop.shutdown(); }
    }
    @Test void replayedReferencesReachTheProtocolAndCompactionAsContentWithoutLocalMetadata() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        JsonObject previous = ChatReferences.userMessage("Earlier question", List.of(reference()));
        store.add(previous);
        AtomicReference<JsonObject> body = new AtomicReference<>();
        AgentLoop loop = loop(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                body.set(new OpenAiChatProtocol().buildBody(spec, messages, tools));
                return new ChatResult("Synthetic response", List.of());
            }
        });
        Callback callback = new Callback();
        try {
            assertTrue(loop.sendReferencedMessage("Follow-up", List.of(), store, store.historyEpoch(), callback));
            assertTrue(callback.done.await(15, TimeUnit.SECONDS));
            assertNull(callback.error);
            assertNotNull(body.get());
            assertTrue(body.get().toString().contains("synthetic:ore"));
            assertFalse(body.get().toString().contains("_reference"));
            String summaryInput = AgentLoop.renderForSummary(List.of(previous), "");
            assertTrue(summaryInput.contains(previous.get("content").getAsString()));
            assertFalse(summaryInput.contains("_reference"));
            assertEquals(List.of(reference()), ChatReferences.fromMessage(store.history().get(0)));
        } finally { loop.shutdown(); }
    }
    @Test void wrongConversationEpochAndShutdownRejectWithoutConsumingDraft() {
        ChatStore store = ChatStore.memoryOnly(), other = ChatStore.memoryOnly();
        ReferenceDrafts.add(store, store.historyEpoch(), reference());
        AgentLoop loop = loop(store, new LlmClient()); Callback callback = new Callback();
        try {
            assertFalse(loop.sendReferencedMessage("question", List.of(reference()), other, other.historyEpoch(), callback));
            assertFalse(loop.sendReferencedMessage("question", List.of(reference()), store, store.historyEpoch() + 1, callback));
            assertEquals(List.of(reference()), ReferenceDrafts.recall(store, store.historyEpoch()));
            assertTrue(store.history().isEmpty());
            loop.shutdown();
            assertFalse(loop.sendReferencedMessage("question", List.of(reference()), store, store.historyEpoch(), callback));
            assertEquals(List.of(reference()), ReferenceDrafts.recall(store, store.historyEpoch()));
        } finally { loop.shutdown(); }
    }
    @Test void busyTurnRejectsASecondSendWithoutAddingOrRetargetingIt() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AgentLoop loop = loop(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                entered.countDown();
                try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return new ChatResult("Synthetic response", List.of());
            }
        });
        Callback callback = new Callback();
        try {
            assertTrue(loop.sendReferencedMessage("first", List.of(), store, store.historyEpoch(), callback));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertFalse(loop.sendReferencedMessage("second", List.of(reference()), store, store.historyEpoch(), new Callback()));
            release.countDown(); assertTrue(callback.done.await(15, TimeUnit.SECONDS)); assertNull(callback.error);
            assertTrue(store.history().stream().noneMatch(m -> m.has("content") && m.get("content").getAsString().contains("synthetic:ore")));
        } finally { release.countDown(); loop.shutdown(); }
    }
}
