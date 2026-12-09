package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AgentLoopConversationAffinityTest {
    private record Answer(String text, List<LlmClient.ToolCall> calls, boolean truncated) { }

    private static class Sink implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status;
        volatile String text;
        @Override public void onChunk(String delta) { }
        @Override public void onComplete(String fullText) { status = "complete"; text = fullText; done.countDown(); }
        @Override public void onCancelled(String partial) { status = "cancelled"; text = partial; done.countDown(); }
        @Override public void onTruncated(String partial) { status = "truncated"; text = partial; done.countDown(); }
        @Override public void onError(String error) { status = "error"; text = error; done.countDown(); }
        void await() throws InterruptedException { assertTrue(done.await(10, TimeUnit.SECONDS), "turn did not terminate"); }
    }

    private static final class Fixture implements AutoCloseable {
        final CompanionState state;
        final AtomicReference<CompanionState> active;
        final Queue<Answer> answers = new ArrayDeque<>();
        final AtomicReference<Runnable> beforeAnswer = new AtomicReference<>(() -> { });
        final ToolRegistry tools = new ToolRegistry();
        final AgentLoop loop;
        Fixture(CompanionState state) {
            this.state = state;
            active = new AtomicReference<>(state);
            LlmClient client = new LlmClient() {
                @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                        List<JsonObject> toolSchemas, StreamCallback stream) {
                    beforeAnswer.get().run();
                    Answer answer = answers.remove();
                    return new ChatResult(answer.text(), answer.calls(), answer.truncated());
                }
            };
            loop = new AgentLoop(ChatStore.memoryOnly(), tools, client) {
                @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
                @Override protected CompanionState conversationAffinityState() { return active.get(); }
            };
        }
        void answer(String text) { answers.add(new Answer(text, List.of(), false)); }
        void user(String response) throws Exception {
            answer(response);
            Sink sink = new Sink(); loop.sendUserMessage("synthetic user turn", sink); sink.await(); awaitIdle(loop);
            assertEquals("complete", sink.status);
        }
        @Override public void close() { loop.shutdown(); }
    }

    private static CompanionState state(Path path) throws Exception {
        Files.createDirectories(path);
        return CompanionState.load(path.toFile());
    }
    private static void awaitIdle(AgentLoop loop) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (loop.isBusy() && System.nanoTime() < deadline) Thread.sleep(10);
        assertFalse(loop.isBusy(), "agent loop did not become idle");
    }

    @Test void onlyFinalPublishedActualUserRepliesCountAndTenthAwardsFamiliarity(@TempDir Path root) throws Exception {
        try (Fixture f = new Fixture(state(root.resolve("slot")))) {
            for (int i = 0; i < 9; i++) f.user("reply " + i);
            assertEquals(0, f.state.affinity().get(Affinity.FAMILIARITY));
            f.user("tenth reply");
            assertEquals(1, f.state.affinity().get(Affinity.FAMILIARITY));
            CompanionState persisted = CompanionState.load(f.state.worldDir());
            assertEquals(1, persisted.affinity().get(Affinity.FAMILIARITY));
            assertEquals(10, persisted.conversationAffinityEvidence().successfulRounds);
            assertEquals(10, f.state.conversationAffinityEvidence().successfulRounds);
            assertFalse(f.state.conversationAffinityEvidence().toJson().toString().contains("synthetic user turn"));
        }
    }

    @Test void publishedQuestionAndRealReplyAwardClosenessAndCuriosity(@TempDir Path root) throws Exception {
        try (Fixture f = new Fixture(state(root.resolve("slot")))) {
            f.answer("Would you like to tell me more?");
            Sink opening = new Sink(); f.loop.sendProactive("observation", "", opening); opening.await(); awaitIdle(f.loop);
            assertEquals("complete", opening.status);
            f.user("yes");
            assertEquals(1, f.state.affinity().get(Affinity.CLOSENESS));
            assertEquals(1, f.state.affinity().get(Affinity.CURIOSITY));
            assertEquals(1, f.state.conversationAffinityEvidence().openings.size());
        }
    }

    @Test void closenessIsLimitedToTwoSuccessfullyPublishedOpeningsPerDay(@TempDir Path root) throws Exception {
        try (Fixture f = new Fixture(state(root.resolve("slot")))) {
            for (int i = 0; i < 3; i++) {
                f.answer("Hello."); Sink opening = new Sink();
                f.loop.sendProactive("observation", "", opening); opening.await();
                f.user("reply " + i);
            }
            assertEquals(2, f.state.affinity().get(Affinity.CLOSENESS));
        }
    }

    @Test void toolContinuationAndEmptyFinalRetryCommitOneRoundEach(@TempDir Path root) throws Exception {
        try (Fixture f = new Fixture(state(root.resolve("slot")))) {
            java.util.concurrent.atomic.AtomicInteger executions = new java.util.concurrent.atomic.AtomicInteger();
            f.tools.register(new Tool() {
                @Override public String name() { return "test_tool"; }
                @Override public String description() { return "test"; }
                @Override public JsonObject parametersSchema() { return new JsonObject(); }
                @Override public String execute(JsonObject args) { executions.incrementAndGet(); return "done"; }
            });
            f.answers.add(new Answer("", List.of(new LlmClient.ToolCall("call1", "test_tool", "{}")), false));
            f.answers.add(new Answer("", List.of(new LlmClient.ToolCall("call2", "test_tool", "{}")), false));
            f.answer("final after tools");
            Sink first = new Sink(); f.loop.sendUserMessage("one", first); first.await(); awaitIdle(f.loop);
            assertEquals("complete", first.status);
            assertEquals(2, executions.get());
            assertEquals(1, f.state.conversationAffinityEvidence().successfulRounds);

            f.answers.add(new Answer("", List.of(), false)); f.answer("final after retry");
            Sink second = new Sink(); f.loop.sendUserMessage("two", second); second.await(); awaitIdle(f.loop);
            assertEquals("complete", second.status);
            assertEquals(2, f.state.conversationAffinityEvidence().successfulRounds);
        }
    }
    @Test void cancelledFailedTruncatedAndThrowingPublicationSinkDoNotCount(@TempDir Path root) throws Exception {
        try (Fixture f = new Fixture(state(root.resolve("slot")))) {
            f.answers.add(new Answer("partial", List.of(), true));
            Sink truncated = new Sink(); f.loop.sendUserMessage("truncated", truncated); truncated.await();
            assertEquals("truncated", truncated.status);
            Sink failed = new Sink(); f.loop.sendUserMessage("provider failure", failed); failed.await();
            assertEquals("error", failed.status); // no queued provider response
            f.answer("cancel"); f.beforeAnswer.set(f.loop::cancel);
            Sink canceled = new Sink(); f.loop.sendUserMessage("cancelled", canceled); canceled.await();
            assertEquals("cancelled", canceled.status);
            f.beforeAnswer.set(() -> { });
            Sink throwing = new Sink() {
                @Override public void onComplete(String text) {
                    super.onComplete(text);
                    throw new IllegalStateException("publication sink failed");
                }
            };
            f.answer("sink throws"); f.loop.sendUserMessage("sink failure", throwing); throwing.await();
            awaitIdle(f.loop);
            f.answer("Would you like to tell me more?");
            Sink unpublishedOpening = new Sink() {
                @Override public void onComplete(String text) {
                    super.onComplete(text);
                    throw new IllegalStateException("opening publication sink failed");
                }
            };
            f.loop.sendProactive("observation", "", unpublishedOpening); unpublishedOpening.await();
            awaitIdle(f.loop);
            assertTrue(f.state.conversationAffinityEvidence().openings.isEmpty());
            assertEquals(0, f.state.conversationAffinityEvidence().successfulRounds);
            assertEquals(0, f.state.affinity().get(Affinity.FAMILIARITY));
        }
    }

    @Test void ownerAndStateSwitchDuringPublicationCallbackCannotCommit(@TempDir Path root) throws Exception {
        CompanionState first = state(root.resolve("first"));
        CompanionState second = state(root.resolve("second"));
        try (Fixture f = new Fixture(first)) {
            f.answer("published");
            Sink switchingSink = new Sink() {
                @Override public void onComplete(String text) { f.active.set(second); super.onComplete(text); }
            };
            f.loop.sendUserMessage("turn", switchingSink); switchingSink.await(); awaitIdle(f.loop);
            assertEquals(0, first.conversationAffinityEvidence().successfulRounds);
            assertEquals(0, second.conversationAffinityEvidence().successfulRounds);
        }
        try (Fixture f = new Fixture(first)) {
            f.answer("published");
            Sink ownerChangingSink = new Sink() {
                @Override public void onComplete(String text) { first.setPersonaId("new-owner"); super.onComplete(text); }
            };
            f.loop.sendUserMessage("turn", ownerChangingSink); ownerChangingSink.await(); awaitIdle(f.loop);
            assertEquals(0, first.conversationAffinityEvidence().successfulRounds);
        }
    }

    @Test void readOnlyStateAndFailedAtomicSaveLeaveEvidenceRewardAndLedgersUnchanged(@TempDir Path root) throws Exception {
        Path readOnlyDir = root.resolve("read-only");
        CompanionState writable = state(readOnlyDir);
        assertTrue(writable.saveMeta());
        CompanionState readOnly = CompanionState.loadReadOnly(readOnlyDir.toFile(),
                readOnlyDir.getFileName().toString(), "observer");
        assertNotNull(readOnly);
        assertFalse(readOnly.commitConversationAffinityTurn(readOnly.affinityOwnerKey(), "session", true,
                false, "published reply", System.currentTimeMillis()));
        assertEquals(0, readOnly.conversationAffinityEvidence().successfulRounds);
        assertEquals(0, readOnly.affinity().get(Affinity.FAMILIARITY));
        assertTrue(readOnly.affinityLog().eventIds().isEmpty());

        Path blockedDir = root.resolve("blocked");
        CompanionState failing = state(blockedDir);
        long timestamp = System.currentTimeMillis();
        for (int i = 0; i < 9; i++) {
            assertTrue(failing.commitConversationAffinityTurn(failing.affinityOwnerKey(), "session", true,
                    false, "published reply", timestamp));
        }
        assertEquals(9, failing.conversationAffinityEvidence().successfulRounds);
        var idsBefore = failing.affinityLog().eventIds();
        var rejectedBefore = failing.affinityLog().rejectedEventIds();
        var rowsBefore = failing.affinityLog().all();
        var movementsBefore = failing.affinityLog().sourceMovements();
        assertTrue(Files.deleteIfExists(blockedDir.resolve("slot.json")));
        Files.createDirectory(blockedDir.resolve("slot.json"));
        assertFalse(failing.commitConversationAffinityTurn(failing.affinityOwnerKey(), "session", true,
                false, "tenth published reply", timestamp));
        assertEquals(9, failing.conversationAffinityEvidence().successfulRounds);
        assertEquals(0, failing.affinity().get(Affinity.FAMILIARITY));
        assertEquals(idsBefore, failing.affinityLog().eventIds());
        assertEquals(rejectedBefore, failing.affinityLog().rejectedEventIds());
        assertEquals(rowsBefore.size(), failing.affinityLog().all().size());
        assertEquals(movementsBefore, failing.affinityLog().sourceMovements());
    }
    @Test void explicitQuestAdviceUsesTheActualFinalPublicationAndAtomicSave(@TempDir Path root) throws Exception {
        for (String mode : List.of("success", "throw", "save-failure")) {
            Path slot = root.resolve(mode);
            try (Fixture f = new Fixture(state(slot))) {
                var store = com.minesystem.tasks.QuestStore.load(slot.toFile());
                var quest = new com.minesystem.tasks.Quest("q", "Synthetic quest", "", "ai", "");
                quest.steps.add(new com.minesystem.tasks.Step("s", "craft", "minecraft:torch", 1, ""));
                store.put(quest);
                f.tools.register(new com.minesystem.tasks.RecommendQuestTool(() -> store));
                f.answers.add(new Answer("", List.of(new LlmClient.ToolCall("advice", "recommend_quest", "{\"quest_id\":\"q\"}")), false));
                f.answer("Try this next.");
                if (mode.equals("save-failure")) Files.createDirectory(slot.resolve("slot.json"));
                Sink sink = new Sink() {
                    @Override public void onComplete(String text) {
                        super.onComplete(text);
                        if (mode.equals("throw")) throw new IllegalStateException("sink rejected advice");
                    }
                };
                f.loop.sendUserMessage("What would you suggest?", sink); sink.await(); awaitIdle(f.loop);
                assertTrue(sink.text.contains("Synthetic quest"));
                quest.steps.get(0).status = com.minesystem.tasks.Step.DONE;
                quest.doneAt = System.currentTimeMillis() + 1;
                boolean success = mode.equals("success");
                assertEquals(success, f.state.publishedAdviceEvidence().confirmsQuest(f.state.affinityOwnerKey(), quest));
                assertEquals(success ? 1 : 0, f.state.conversationAffinityEvidence().successfulRounds);
                if (success) {
                    var reloaded = CompanionState.load(slot.toFile());
                    assertTrue(reloaded.publishedAdviceEvidence().confirmsQuest(reloaded.affinityOwnerKey(), quest));
                }
                assertNull(com.minesystem.affinity.AdvicePublication.currentState());
            }
        }
    }
}
