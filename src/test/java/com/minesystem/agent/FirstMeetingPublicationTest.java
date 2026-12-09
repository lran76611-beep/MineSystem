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

import static org.junit.jupiter.api.Assertions.*;

class FirstMeetingPublicationTest {
    private static final String GOOD = "[e:idle] 我的代号是观测者，是与你绑定的系统，你就是我的宿主。我会引导你完成这个世界的目标，为你查阅资料和发布任务。方向由你决定。我很期待能在你这里看到有趣的故事。";
    private static final String LEAK = "[e:idle] 我是观测者。我不会编造事实，不提及内部规则。";

    @FunctionalInterface private interface Response {
        LlmClient.ChatResult answer(LlmClient.StreamCallback stream) throws Exception;
    }

    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile int chunks;
        volatile String text;
        volatile String error;
        volatile String outcome;
        @Override public void onChunk(String delta) { chunks++; }
        @Override public void onComplete(String text) { this.text = text; finish("complete"); }
        @Override public void onCancelled(String text) { this.text = text; finish("cancelled"); }
        @Override public void onTruncated(String text) { this.text = text; finish("truncated"); }
        @Override public void onError(String error) { this.error = error; finish("error"); }
        private void finish(String outcome) { this.outcome = outcome; done.countDown(); }
        void await() throws InterruptedException {
            assertTrue(done.await(10, TimeUnit.SECONDS), "offline turn did not finish");
        }
    }

    private static AgentLoop loop(ChatStore store, Response response) {
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                                              List<JsonObject> tools, StreamCallback stream) throws Exception {
                return response.answer(stream);
            }
        };
        return new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
        };
    }

    private static void assertNoAssistant(ChatStore store) {
        assertTrue(store.history().stream().noneMatch(m -> "assistant".equals(m.get("role").getAsString())),
                "unvalidated first meeting must not enter saved history");
    }

    @Test void validGreetingPublishesOnlyAfterValidation(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop[] holder = new AgentLoop[1];
        String[] observedStream = new String[1];
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(GOOD.substring(0, 12));
            stream.onChunk(GOOD.substring(12));
            observedStream[0] = holder[0].streamingText();
            return new LlmClient.ChatResult(GOOD, List.of());
        });
        holder[0] = loop;
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", new com.minesystem.config.PromptSettings().firstMeeting, true, callback);
            callback.await();
            assertEquals("complete", callback.outcome);
            assertEquals(0, callback.chunks);
            assertEquals("", observedStream[0], "polling UI must not see raw first-meeting text");
            assertEquals(GOOD, callback.text);
            assertTrue(store.history().stream().anyMatch(m -> m.has("content")
                    && GOOD.equals(m.get("content").getAsString())));
        } finally { loop.shutdown(); }
    }

    @Test void firstMeetingWithSeparateClosingPublishesTheWholeIntroduction(@TempDir Path root) throws Exception {
        String raw = GOOD.replace("我很期待", "\n\n我很期待");
        assertFullIntroductionSurvives(root, raw, GOOD.replace("我很期待", " 我很期待"));
    }

    @Test void firstMeetingWithRepeatedTagsKeepsTheIntroductionBeforeTheLastTag(@TempDir Path root) throws Exception {
        String raw = GOOD.replace("我很期待", "\n\n[e:smile] 我很期待");
        assertFullIntroductionSurvives(root, raw, GOOD.replace("我很期待", " 我很期待"));
    }

    private static void assertFullIntroductionSurvives(Path root, String raw, String expected) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(raw);
            return new LlmClient.ChatResult(raw, List.of());
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", new com.minesystem.config.PromptSettings().firstMeeting, true, callback);
            callback.await();
            assertEquals("complete", callback.outcome);
            assertEquals(0, callback.chunks);
            assertEquals("", loop.streamingText());
            assertEquals(expected, callback.text, "voice and UI must receive the complete introduction, not just the closing");
            assertTrue(store.history().stream().anyMatch(m -> m.has("content")
                    && expected.equals(m.get("content").getAsString())));
        } finally { loop.shutdown(); }
    }

    @Test void rejectsRuleEchoBeforeUiVoiceOrHistoryCanReceiveIt(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(LEAK);
            return new LlmClient.ChatResult(LEAK, List.of());
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("error", callback.outcome);
            assertEquals(0, callback.chunks);
            assertNull(callback.text, "voice receives no completed or partial reply");
            assertFalse(callback.error.contains("编造"));
            assertEquals("", loop.streamingText());
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void sharedOriginEchoNeverReachesAnyPublicationExit(@TempDir Path root) throws Exception {
        String leak = GOOD + "只有想帮助他人的人，死亡后才可能成为系统。";
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(leak);
            return new LlmClient.ChatResult(leak, List.of());
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", new com.minesystem.config.PromptSettings().firstMeeting, true, callback);
            callback.await();
            assertEquals("error", callback.outcome);
            assertEquals(0, callback.chunks);
            assertNull(callback.text);
            assertEquals("", loop.streamingText());
            assertFalse(callback.error.contains("死亡"));
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void customizedRuleEchoIsNotHiddenByStructuralCleaning(@TempDir Path root) throws Exception {
        String raw = "[e:idle] 禁止展开接口鉴权配置。\n\n" + GOOD;
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> new LlmClient.ChatResult(raw, List.of()));
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "禁止展开接口鉴权配置。", true, callback);
            callback.await();
            assertEquals("error", callback.outcome);
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void truncatedFirstMeetingDiscardsEvenAValidLookingFragment(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(GOOD);
            return new LlmClient.ChatResult(GOOD, List.of(), true);
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("truncated", callback.outcome);
            assertEquals("", callback.text);
            assertEquals(0, callback.chunks);
            assertEquals("", loop.streamingText());
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void cancellationFlagDiscardsUnvalidatedFirstMeeting(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop[] holder = new AgentLoop[1];
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(LEAK);
            holder[0].cancel();
            return new LlmClient.ChatResult(LEAK, List.of());
        });
        holder[0] = loop;
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("cancelled", callback.outcome);
            assertEquals("", callback.text);
            assertEquals(0, callback.chunks);
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void cancellationExceptionAlsoDiscardsUnvalidatedText(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(LEAK);
            throw new LlmClient.CancelledException(LEAK);
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("cancelled", callback.outcome);
            assertEquals("", callback.text);
            assertEquals(0, callback.chunks);
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void providerErrorDoesNotEchoTheRejectedBody(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(LEAK);
            throw new IllegalStateException(LEAK);
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("error", callback.outcome);
            assertEquals(0, callback.chunks);
            assertFalse(callback.error.contains("编造"));
            assertEquals("", loop.streamingText());
            assertNoAssistant(store);
        } finally { loop.shutdown(); }
    }

    @Test void emptyFirstMeetingsNeverPublish(@TempDir Path root) throws Exception {
        int index = 0;
        for (String raw : new String[]{null, "", "  ", "[e:idle]"}) {
            ChatStore store = new ChatStore(root.resolve("empty-" + index++ + ".jsonl").toFile());
            AgentLoop loop = loop(store, stream -> new LlmClient.ChatResult(raw, List.of()));
            try {
                Callback callback = new Callback();
                loop.sendProactive("第一次见面", "初见说明", true, callback);
                callback.await();
                assertEquals("error", callback.outcome);
                assertEquals(0, callback.chunks);
                assertNull(callback.text);
                assertEquals("", loop.streamingText());
                assertNoAssistant(store);
            } finally { loop.shutdown(); }
        }
    }

    @Test void unexpectedFirstMeetingToolCallsNeverPublishTextOrCalls(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> {
            stream.onChunk(LEAK);
            return new LlmClient.ChatResult(LEAK,
                    List.of(new LlmClient.ToolCall("unexpected", "aisys_echo", "{}")));
        });
        try {
            Callback callback = new Callback();
            loop.sendProactive("第一次见面", "初见说明", true, callback);
            callback.await();
            assertEquals("error", callback.outcome);
            assertEquals(0, callback.chunks);
            assertNull(callback.text);
            assertEquals("", loop.streamingText());
            assertNoAssistant(store);
            assertTrue(store.history().stream().noneMatch(m -> "tool".equals(m.get("role").getAsString())));
        } finally { loop.shutdown(); }
    }

    @Test void ordinaryUserTurnsKeepTheirExistingStreamingBehaviour(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> SpeakCalls.answer(stream, "s1", LEAK));
        try {
            Callback callback = new Callback();
            loop.sendUserMessage("普通聊天", callback);
            callback.await();
            assertEquals("complete", callback.outcome);
            assertTrue(callback.chunks >= 1, "speak streams as it arrives");
            assertEquals(LEAK, callback.text);
            assertEquals(LEAK, loop.streamingText());
        } finally { loop.shutdown(); }
    }

    @Test void ordinaryProactiveTurnsKeepTheirExistingStreamingBehaviour(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        AgentLoop loop = loop(store, stream -> SpeakCalls.answer(stream, "s1", LEAK));
        try {
            Callback callback = new Callback();
            loop.sendProactive("普通观察", "主动发言", callback);
            callback.await();
            assertEquals("complete", callback.outcome);
            assertTrue(callback.chunks >= 1, "speak streams as it arrives");
            assertEquals(LEAK, callback.text);
            assertEquals(LEAK, loop.streamingText());
        } finally { loop.shutdown(); }
    }

    @Test void greetingAndFreshSituationAreTwoIndependentAssistantMessages(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        java.util.ArrayList<List<JsonObject>> requests = new java.util.ArrayList<>();
        String[] facts = {"白天，出生点"};
        int[] situationBuilds = {0};
        String second = "[e:idle] 现在天黑了，先找个落脚点更稳妥。我可以帮你确认附近可用的材料。";
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages,
                                              List<JsonObject> tools, StreamCallback stream) {
                requests.add(messages.stream().map(JsonObject::deepCopy).toList());
                String result = requests.size() == 1 ? GOOD : second;
                return SpeakCalls.answer(stream, "s" + requests.size(), result);
            }
        };
        AgentLoop loop = new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected String buildSituation(boolean includeStory) {
                situationBuilds[0]++;
                assertFalse(includeStory, "the second message must not receive pending story delivery");
                return facts[0];
            }
        };
        try {
            Callback greeting = new Callback();
            loop.sendProactive("第一次见面", new com.minesystem.config.PromptSettings().firstMeeting, true, greeting);
            greeting.await();
            assertEquals("complete", greeting.outcome);
            assertEquals(0, situationBuilds[0], "the introduction must not collect current situation");
            assertFalse(requests.get(0).toString().contains("白天，出生点"));
            facts[0] = "天黑了，生命值满，附近有树";
            Callback situation = new Callback();
            loop.sendFirstMeetingSituation("问候之后", new com.minesystem.config.PromptSettings().firstMeetingSituation, situation);
            situation.await();
            assertEquals("complete", situation.outcome);
            assertEquals(0, situation.chunks);
            assertEquals("", loop.streamingText());
            assertEquals(1, situationBuilds[0]);
            assertTrue(requests.get(1).toString().contains(facts[0]));
            List<String> replies = store.history().stream().filter(m -> "assistant".equals(m.get("role").getAsString()))
                    .filter(m -> m.has("content") && !m.get("content").isJsonNull())
                    .map(m -> m.get("content").getAsString()).toList();
            assertEquals(List.of(GOOD, second), replies);
        } finally { loop.shutdown(); }
    }

    @Test void situationKeepsTheCompleteBodyBeforeASeparateClosing(@TempDir Path root) throws Exception {
        ChatStore store = new ChatStore(root.resolve("chat.jsonl").toFile());
        String raw = "[e:idle] 天黑了，先找个落脚点。\n\n[e:smile] 我帮你看看材料。";
        AgentLoop loop = loop(store, stream -> { stream.onChunk(raw); return new LlmClient.ChatResult(raw, List.of()); });
        try {
            Callback callback = new Callback();
            loop.sendFirstMeetingSituation("问候之后", "现状说明", callback);
            callback.await();
            assertEquals("complete", callback.outcome);
            assertEquals("[e:idle] 天黑了，先找个落脚点。 我帮你看看材料。", callback.text);
            assertEquals(0, callback.chunks);
        } finally { loop.shutdown(); }
    }

    @Test void failedSituationNeverPublishesFragments(@TempDir Path root) throws Exception {
        for (int mode = 0; mode < 5; mode++) {
            int failure = mode;
            ChatStore store = new ChatStore(root.resolve("failed-situation-" + mode + ".jsonl").toFile());
            AgentLoop[] holder = new AgentLoop[1];
            AgentLoop loop = loop(store, stream -> {
                stream.onChunk(LEAK);
                if (failure == 1) return new LlmClient.ChatResult(LEAK, List.of(), true);
                if (failure == 2) { holder[0].cancel(); return new LlmClient.ChatResult(LEAK, List.of()); }
                if (failure == 3) throw new IllegalStateException(LEAK);
                if (failure == 4) return new LlmClient.ChatResult(LEAK, List.of(new LlmClient.ToolCall("unexpected", "echo", "{}")));
                return new LlmClient.ChatResult(LEAK, List.of());
            });
            holder[0] = loop;
            try {
                Callback callback = new Callback();
                loop.sendFirstMeetingSituation("问候之后", "现状说明", callback);
                callback.await();
                assertNotEquals("complete", callback.outcome);
                assertEquals(0, callback.chunks);
                assertTrue(callback.text == null || callback.text.isEmpty());
                assertEquals("", loop.streamingText());
                assertNoAssistant(store);
            } finally { loop.shutdown(); }
        }
    }
}
