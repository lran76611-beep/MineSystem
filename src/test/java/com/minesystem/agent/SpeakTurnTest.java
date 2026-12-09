package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextManager;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The speak channel end to end, against an offline model. */
class SpeakTurnTest {

    private static String role(JsonObject message) {
        return message.get("role").getAsString();
    }

    private static List<JsonObject> displayed(ChatStore store) {
        return store.history().stream().filter(m -> "assistant".equals(role(m))
                && m.has("content") && !m.get("content").isJsonNull()).toList();
    }

    @Test void aFinalLineEndsTheTurnWithOneRequestAndOneDisplayCopy() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(),
                (r, h, s) -> SpeakCalls.answer(s, "s1", "[e:idle] 嗯，我在。"), rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("在吗", cb);
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals("[e:idle] 嗯，我在。", cb.text);
            assertEquals(1, rounds.get(), "a final speak needs no closing request");
            assertTrue(cb.chunks >= 1, "the line streams");
            List<JsonObject> shown = displayed(store);
            assertEquals(1, shown.size());
            assertTrue(ContextManager.isDisplayOnly(shown.get(0)));
            assertEquals(shown.get(0), store.latestSpokenReply(), "unread and the HUD read the display copy");
            List<JsonObject> sent = ContextManager.visible(store.history(), 0);
            assertTrue(sent.stream().noneMatch(ContextManager::isDisplayOnly), "the model never sees the copy");
            assertTrue(sent.stream().anyMatch(m -> SpeakTool.spokenText(m).equals("嗯，我在。")), "it sees the call");
            assertTrue(sent.stream().anyMatch(m -> "tool".equals(role(m))), "and its result, paired");
            assertTrue(com.minesystem.chat.TranscriptPlan.of(store.history()).stream()
                    .noneMatch(e -> e instanceof com.minesystem.chat.TranscriptPlan.Tool), "no tool row for speech");
            String summary = AgentLoop.renderForSummary(sent, "");
            assertTrue(summary.contains("你：嗯，我在。"), summary);
            assertFalse(summary.contains("查询"), summary);
        } finally { loop.shutdown(); }
    }

    @Test void aNonFinalLineLooksSomethingUpAndTheTurnSaysBothLines() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        List<String> seenBeforeLookup = new CopyOnWriteArrayList<>();
        AgentLoop loop = TurnOutcomeTest.loop(store, TurnOutcomeTest.tools(executions), (r, h, s) -> switch (r) {
            case 1 -> new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("s1", SpeakTool.NAME,
                    SpeakCalls.arguments("[e:idle] 等等，我翻翻。", false))));
            case 2 -> {
                // The first line is already stored and shown while she decides to look something up.
                displayed(store).forEach(m -> seenBeforeLookup.add(m.get("content").getAsString()));
                yield new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("p1", "probe", "{}")));
            }
            default -> SpeakCalls.answer(s, "s2", "找到了。");
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("铁怎么来", cb);
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals(3, rounds.get());
            assertEquals(1, executions.get());
            assertEquals("[e:idle] 等等，我翻翻。\n找到了。", cb.text);
            assertEquals(List.of("[e:idle] 等等，我翻翻。"), seenBeforeLookup, "a line is published when it is said");
            List<JsonObject> shown = displayed(store);
            assertEquals(List.of("[e:idle] 等等，我翻翻。", "找到了。"),
                    shown.stream().map(m -> m.get("content").getAsString()).toList(), "one stored reply per line");
            assertEquals(shown.get(0).get(ChatStore.TURN_KEY), shown.get(1).get(ChatStore.TURN_KEY));
            assertEquals(2, store.unreadCount());
            store.markReplyRead(store.latestSpokenReply());
            assertEquals(0, store.unreadCount(), "reading the turn's last line reads the whole turn");
        } finally { loop.shutdown(); }
    }

    @Test void eachStreamedLineIsAnnouncedWithItsOwnExpression() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        List<String> events = new CopyOnWriteArrayList<>();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            String first = SpeakCalls.arguments("[e:idle] 你看这个。", false);
            String second = SpeakCalls.arguments("[e:flustered] 才不是为了你！", true);
            s.onToolDelta("0", SpeakTool.NAME, first);
            s.onToolDelta("1", SpeakTool.NAME, second);
            return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("a", SpeakTool.NAME, first),
                    new LlmClient.ToolCall("b", SpeakTool.NAME, second)));
        }, new AtomicInteger());
        try {
            StringBuilder streamed = new StringBuilder();
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            String[] result = new String[1];
            loop.sendUserMessage("嗯？", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) { streamed.append(delta); }
                @Override public void onLineBreak(String expression) { events.add("break:" + expression + "@" + streamed.length()); }
                @Override public void onLineEnd(String line) { events.add("end:" + line); }
                @Override public void onComplete(String fullText) { result[0] = fullText; done.countDown(); }
                @Override public void onError(String error) { result[0] = "error " + error; done.countDown(); }
            });
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("[e:idle] 你看这个。\n才不是为了你！", streamed.toString(), "the turn still streams as one text");
            assertEquals(List.of("break:flustered@" + "[e:idle] 你看这个。".length(),
                            "end:[e:idle] 你看这个。", "end:[e:flustered] 才不是为了你！"), events,
                    "the second line is announced before its text, and each line is published once its call ran");
            assertEquals("[e:idle] 你看这个。\n才不是为了你！", result[0]);
            assertEquals(List.of("[e:idle] 你看这个。", "[e:flustered] 才不是为了你！"),
                    displayed(store).stream().map(m -> m.get("content").getAsString()).toList());
        } finally { loop.shutdown(); }
    }

    @Test void theLimitEndsTheTurnAndRefusesTheLineBeyondIt() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        int limit = SpeakTool.limit();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            List<LlmClient.ToolCall> calls = new ArrayList<>();
            for (int i = 0; i <= limit; i++)
                calls.add(new LlmClient.ToolCall("s" + i, SpeakTool.NAME, SpeakCalls.arguments("第" + i + "句", false)));
            return new LlmClient.ChatResult("", calls);
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("说说", cb);
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals(1, rounds.get());
            assertTrue(cb.text.contains("第" + (limit - 1) + "句"));
            assertFalse(cb.text.contains("第" + limit + "句"), "the line past the limit is not said");
            long refused = store.history().stream().filter(m -> "tool".equals(role(m))
                    && m.get("content").getAsString().startsWith("Error")).count();
            assertEquals(1, refused);
        } finally { loop.shutdown(); }
    }

    @Test void aTurnThatOnlyWroteTextIsAskedOnceMoreToSpeak() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        List<String> instructions = new CopyOnWriteArrayList<>();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            instructions.add(h.toString());
            return r == 1 ? new LlmClient.ChatResult("已为你查询完毕。", List.of())
                    : SpeakCalls.answer(s, "s1", "[e:idle] 查好了，跟我来。");
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("查一下", cb);
            cb.await();
            assertEquals("[e:idle] 查好了，跟我来。", cb.text);
            assertEquals(2, rounds.get());
            assertFalse(instructions.get(0).contains(SpeakTool.FORCE_INSTRUCTION));
            assertTrue(instructions.get(1).contains(SpeakTool.FORCE_INSTRUCTION));
            assertTrue(store.history().stream().noneMatch(m -> m.toString().contains("已为你查询完毕")),
                    "the draft is never stored");
        } finally { loop.shutdown(); }
    }

    @Test void aRefusedForcingFallsBackToTheDraftAndIsNotTriedAgain() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            if (h.toString().contains(SpeakTool.FORCE_INSTRUCTION)) throw new java.io.IOException("HTTP 400 tool_choice");
            return new LlmClient.ChatResult("[e:idle] 好的。", List.of());
        }, rounds);
        try {
            TurnOutcomeTest.Callback first = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("一", first);
            first.await();
            assertEquals("complete", first.status);
            assertEquals("[e:idle] 好的。", first.text);
            assertEquals(2, rounds.get());
            TurnOutcomeTest.Callback second = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("二", second);
            second.await();
            assertEquals("complete", second.status);
            assertEquals(3, rounds.get(), "a source that refused is not asked to force again");
        } finally { loop.shutdown(); }
    }

    @Test void transientForcingFailuresFallBackAndRetryOnNextTurn() throws Exception {
        List<java.io.IOException> failures = List.of(
                new java.net.http.HttpTimeoutException("request timed out"),
                new java.net.SocketException("Connection reset"),
                new java.io.IOException("HTTP 503 from LLM: temporarily unavailable"),
                new java.io.IOException("HTTP 429 from LLM: rate limited"));
        for (java.io.IOException failure : failures) {
            ChatStore store = ChatStore.memoryOnly();
            AtomicInteger rounds = new AtomicInteger();
            AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
                if (r == 1) return new LlmClient.ChatResult("[e:idle] original draft", List.of());
                if (r == 2) throw failure;
                if (r == 3) return new LlmClient.ChatResult("[e:idle] next draft", List.of());
                return SpeakCalls.answer(s, "retry", "forced retry worked");
            }, rounds);
            try {
                TurnOutcomeTest.Callback first = new TurnOutcomeTest.Callback();
                loop.sendUserMessage("first", first);
                first.await();
                assertEquals("complete", first.status);
                assertEquals("[e:idle] original draft", first.text, "the failed forcing request uses this turn's draft");
                assertEquals(2, rounds.get());

                TurnOutcomeTest.Callback second = new TurnOutcomeTest.Callback();
                loop.sendUserMessage("second", second);
                second.await();
                assertEquals("complete", second.status);
                assertEquals("forced retry worked", second.text);
                assertEquals(4, rounds.get(), "a transient failure must be retried on the next turn");
            } finally { loop.shutdown(); }
        }
    }

    @Test void aForcedFreeTextAnswerCannotReplaceTheOriginalDraft() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            if (r == 1) return new LlmClient.ChatResult("original draft", List.of());
            if (r == 2) return new LlmClient.ChatResult("different forced free text", List.of());
            return new LlmClient.ChatResult("later draft", List.of());
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("say something", cb);
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals("original draft", cb.text);
            assertEquals(2, rounds.get());
            TurnOutcomeTest.Callback next = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("next", next);
            next.await();
            assertEquals("complete", next.status);
            assertEquals("later draft", next.text);
            assertEquals(3, rounds.get(), "a completed forced no-speak response remains session-cache eligible");
        } finally { loop.shutdown(); }
    }

    @Test void aTruncatedForcedNoSpeakResponsePublishesTheDraftWithoutToolsOrAThirdRequest() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, TurnOutcomeTest.tools(executions), (r, h, s) -> {
            if (r == 1) return new LlmClient.ChatResult("draft before truncation", List.of());
            if (r == 2) return new LlmClient.ChatResult("different truncated text",
                    List.of(new LlmClient.ToolCall("injected", "probe", "{}")), true);
            if (r == 3) return new LlmClient.ChatResult("next turn draft", List.of());
            return SpeakCalls.answer(s, "retry", "forcing still works");
        }, rounds);
        try {
            TurnOutcomeTest.Callback first = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("first", first);
            first.await();
            assertEquals("complete", first.status);
            assertEquals("draft before truncation", first.text);
            assertEquals(2, rounds.get(), "the saved draft is published without a third request");
            assertEquals(0, executions.get(), "calls in the truncated forced batch are never executed");
            assertFalse(store.history().toString().contains("injected"));

            TurnOutcomeTest.Callback second = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("second", second);
            second.await();
            assertEquals("complete", second.status);
            assertEquals("forcing still works", second.text);
            assertEquals(4, rounds.get(), "truncation alone must not cache forcing as unsupported");
        } finally { loop.shutdown(); }
    }

    @Test void cancellationDuringForcingDoesNotPublishTheSavedDraft() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            if (r == 1) return new LlmClient.ChatResult("private saved draft", List.of());
            throw new LlmClient.CancelledException("cancelled during forced request");
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("stop", cb);
            cb.await();
            assertEquals("cancelled", cb.status);
            assertFalse(cb.text.contains("private saved draft"));
            assertFalse(store.history().stream().anyMatch(m -> m.toString().contains("private saved draft")));
            assertEquals(2, rounds.get());
        } finally { loop.shutdown(); }
    }

    @Test void aTruncatedForcedResponseWithActualSpeechKeepsItsPartialLine() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            if (r == 1) return new LlmClient.ChatResult("saved original draft", List.of());
            String arguments = SpeakCalls.arguments("actual truncated speech", true);
            s.onToolDelta("forced", SpeakTool.NAME, arguments);
            return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("s1", SpeakTool.NAME, arguments)), true);
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendUserMessage("speak", cb);
            cb.await();
            assertEquals("truncated", cb.status);
            assertEquals("actual truncated speech", cb.text);
            assertFalse(cb.text.contains("saved original draft"));
            assertEquals(2, rounds.get());
        } finally { loop.shutdown(); }
    }

    @Test void anUnpromptedTurnStoresItsCallsOnlyWithItsReply() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            List<LlmClient.ToolCall> calls = List.of(
                    new LlmClient.ToolCall("x", "probe", "{}"),
                    new LlmClient.ToolCall("s1", SpeakTool.NAME, SpeakCalls.arguments("你回来啦。", false)));
            return new LlmClient.ChatResult("", calls);
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendProactive("玩家回来了", "主动发言", cb);
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals("你回来啦。", cb.text);
            assertEquals(1, rounds.get(), "an unprompted turn's first lines are the whole turn");
            assertTrue(store.history().toString().contains(SpeakTool.NAME));
            assertFalse(store.history().toString().contains("\"probe\""), "the other tool was not even recorded");
        } finally { loop.shutdown(); }
    }

    @Test void firstMeetingHonorsNonFinalSpeakAcrossRoundsWithPriorSpeakInHistory() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger rounds = new AtomicInteger();
        List<List<JsonObject>> seenHistories = new ArrayList<>();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(), (r, h, s) -> {
            seenHistories.add(new ArrayList<>(h));
            if (r == 1) {
                return new LlmClient.ChatResult("", List.of(
                        new LlmClient.ToolCall("s1", SpeakTool.NAME,
                                SpeakCalls.arguments("初次见面，我是你的同伴。", false))));
            }
            return new LlmClient.ChatResult("", List.of(
                    new LlmClient.ToolCall("s2", SpeakTool.NAME,
                            SpeakCalls.arguments("平时在聊天框输入 @ 就能叫我，按 K 打开功能轮盘，悬浮窗也能直接对话。", true))));
        }, rounds);
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            assertTrue(loop.sendProactive("刚进入新世界", "初见引导", true, cb));
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals(2, rounds.get(), "firstMeeting must continue when round 1 sets final=false");
            assertTrue(cb.text.contains("初次见面，我是你的同伴。"));
            assertTrue(cb.text.contains("按 K 打开功能轮盘"));
            assertEquals(2, seenHistories.size());
            String round2Wire = seenHistories.get(1).toString();
            assertTrue(round2Wire.contains("\"s1\"") && round2Wire.contains("初次见面，我是你的同伴。"),
                    "round 2 must see round 1's pending speak call in wire history");
            assertTrue(round2Wire.contains("\"role\":\"tool\""),
                    "round 2 must see round 1's speak receipt");
            String stored = store.history().toString();
            assertTrue(stored.contains("初次见面，我是你的同伴。") && stored.contains("按 K 打开功能轮盘"));
        } finally { loop.shutdown(); }
    }

    @Test void anUnpromptedTurnThatOnlyCallsOtherToolsFailsAndStoresNothing() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AgentLoop loop = TurnOutcomeTest.loop(store, new ToolRegistry(),
                (r, h, s) -> new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("x", "probe", "{}"))),
                new AtomicInteger());
        try {
            TurnOutcomeTest.Callback cb = new TurnOutcomeTest.Callback();
            loop.sendProactive("观察", "主动发言", cb);
            cb.await();
            assertEquals("error", cb.status);
            assertTrue(store.history().stream().noneMatch(m -> "assistant".equals(role(m)) || "tool".equals(role(m))));
        } finally { loop.shutdown(); }
    }

    @Test void speakIsDeclaredLastAndCarriesThePersonasExpressions() {
        java.util.Map<String, String> expressions = new java.util.LinkedHashMap<>();
        expressions.put("idle", "a");
        expressions.put("flustered", "b");
        JsonObject declared = SpeakTool.declaration(expressions, 5);
        JsonObject function = declared.getAsJsonObject("function");
        assertEquals(SpeakTool.NAME, function.get("name").getAsString());
        assertTrue(function.get("description").getAsString().contains("最多 5 次"));
        JsonObject properties = function.getAsJsonObject("parameters").getAsJsonObject("properties");
        assertEquals(List.of("expression", "text", "final"), new ArrayList<>(properties.keySet()),
                "expression first, so a streaming model writes it before the words");
        assertEquals(2, properties.getAsJsonObject("expression").getAsJsonArray("enum").size());
        assertTrue(PromptBuilder.withoutTag("[e:idle] 你好").equals("你好"));
    }

    @Test void readingALineFoldsAStrayTagIntoTheExpression() {
        JsonObject args = new JsonObject();
        args.addProperty("text", "[e:flustered] 才、才没有！");
        SpeakTool.Line line = SpeakTool.read(args, null);
        assertEquals("flustered", line.expression());
        assertEquals("才、才没有！", line.text());
        assertTrue(line.last());
        args.addProperty("expression", "unknown");
        java.util.Map<String, String> known = java.util.Map.of("idle", "");
        assertEquals("", SpeakTool.read(args, known).expression(), "an expression the persona lacks is dropped");
        JsonObject blank = new JsonObject();
        blank.addProperty("text", "  ");
        assertNull(SpeakTool.read(blank, null));
        assertEquals("[e:idle] 一\n二", SpeakTool.reply(List.of(
                new SpeakTool.Line("idle", "一", false), new SpeakTool.Line("", "二", true))));
    }
}
