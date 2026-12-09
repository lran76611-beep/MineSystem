package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.*;
import com.minesystem.llm.*;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PackAnalysisDiagnosticsTest {
    private static final String SECRET = "SYNTHETIC_PRIVATE_BODY_NOT_FOR_DIAGNOSTICS";
    @TempDir Path root;

    private static ProviderSpec provider(int window) {
        return new ProviderSpec("custom", SECRET, "http://unused.invalid/" + SECRET, SECRET,
                0.4, 8192, "{\"private\":\"" + SECRET + "\"}", ChatProtocol.OPENAI_CHAT, "medium", window);
    }

    private static AgentLoop loop(CompanionState state, ChatStore main, ToolRegistry tools, ProviderSpec spec, LlmClient client) {
        return new AgentLoop(main, tools, client) {
            @Override protected ProviderSpec providerForTurn() { return spec; }
            @Override protected LlmClient createPackAnalysisClient() { return client; }
            @Override protected CompanionState planningState() { return state; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
        };
    }

    private void routeOutcome(boolean saveBeforeFailure) throws Exception {
        try (Capture capture = new Capture(); Graph graph = new Graph(root.resolve("slot"))) {
            ChatStore main = new ChatStore(root.resolve("main.jsonl").toFile());
            main.add(LlmClient.userMsg(SECRET));
            byte[] before = Files.readAllBytes(main.file().toPath());
            ToolRegistry tools = new ToolRegistry(); tools.register(new PackRouteTool());
            AtomicInteger rounds = new AtomicInteger(); String[] token = {null};
            var child = new java.util.concurrent.atomic.AtomicReference<AgentLoop>();
            var owner = new java.util.concurrent.atomic.AtomicReference<AgentLoop>();
            LlmClient scripted = new LlmClient() {
                @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> declared, StreamCallback stream) throws Exception {
                    var field = AgentLoop.class.getDeclaredField("activePackAnalysis"); field.setAccessible(true);
                    child.set((AgentLoop) field.get(owner.get()));
                    int round = rounds.incrementAndGet();
                    JsonObject args = new JsonObject();
                    if (round == 1) args.addProperty("action", "begin");
                    else if (round == 2) {
                        String last = messages.stream().filter(m -> "tool".equals(m.get("role").getAsString()))
                                .map(m -> m.get("content").getAsString()).reduce((a, b) -> b).orElse("");
                        var match = java.util.regex.Pattern.compile("analysis_token=([^; ]+)").matcher(last);
                        assertTrue(match.find()); token[0] = match.group(1);
                        args = com.minesystem.goals.PackRouteSectionArgs.inspectArgs(token[0], "chapter", 0, 10);
                    } else if (round == 3) {
                        args = com.minesystem.goals.PackRouteSectionArgs.chapterArgs(token[0], "chapter", List.of("g0", "g1"));
                    } else if (round == 4) {
                        args = com.minesystem.goals.PackRouteSectionArgs.overviewArgs(token[0], List.of("chapter"), "g0");
                    } else if (round == 5) {
                        args = com.minesystem.goals.PackRouteSectionArgs.routeArgs("finish", token[0]);
                        if (!saveBeforeFailure) {
                            stream.onChunk(SECRET);
                            return new ChatResult("", List.of(new ToolCall("secret-call", "pack_route", args.toString())), true,
                                    Usage.NONE, new ResponseDiagnostics(ResponseDiagnostics.StopReason.MAX_OUTPUT_TOKENS, 193785, 4096, 4096, 4096));
                        }
                    } else throw new java.io.IOException(SECRET);
                    return new ChatResult("", List.of(new ToolCall("synthetic-" + round, "pack_route", args.toString())));
                }
            };
            AgentLoop loop = loop(graph.state, main, tools, provider(0), scripted); owner.set(loop);
            try {
                Callback cb = new Callback(loop);
                assertTrue(loop.sendPackAnalysis(() -> true, cb)); cb.await();
                assertEquals(saveBeforeFailure ? "complete" : "truncated", cb.status);
                assertEquals(5, rounds.get(), "a successful finish must not request the scripted sixth failing round");
                assertTrue(cb.cleanupVisible); assertEquals(0, cb.chunks);
                var field = AgentLoop.class.getDeclaredField("analysisDiagnostics"); field.setAccessible(true);
                assertNull(field.get(child.get()), "diagnostics must be detached before the terminal callback");
                assertArrayEquals(before, Files.readAllBytes(main.file().toPath()));
                assertEquals(saveBeforeFailure, Files.exists(graph.state.worldDir().toPath().resolve("pack-route.json")));
                List<String> terminals = capture.lines.stream().filter(s -> s.contains("event=TERMINAL")).toList();
                assertEquals(1, terminals.size()); String terminal = terminals.get(0);
                assertTrue(terminal.contains("chapters=1/1 goals=2/2"), terminal);
                assertTrue(terminal.contains("saved_this_session=" + saveBeforeFailure), terminal);
                assertTrue(terminal.contains(saveBeforeFailure ? "stage=SAVED" : "stage=READY_TO_SAVE"), terminal);
                if (saveBeforeFailure) {
                    assertTrue(terminal.contains("status=COMPLETE") && terminal.contains("failure=NONE"), terminal);
                    assertTrue(terminal.contains("requested_actions=[FINISH]"), terminal);
                } else {
                    assertTrue(terminal.contains("stop=MAX_OUTPUT_TOKENS"));
                    assertTrue(terminal.contains("input_tokens=193785 output_tokens=4096 reasoning_tokens=4096 requested_output_tokens=4096"));
                    assertTrue(terminal.contains("requested_actions=[FINISH]"));
                    assertFalse(capture.lines.stream().anyMatch(s -> s.contains("event=TOOL_START") && s.contains("action=FINISH")));
                }
                String logs = String.join("\n", capture.lines);
                assertFalse(logs.contains(SECRET)); assertFalse(logs.contains(token[0]));
                assertFalse((cb.text == null ? "" : cb.text).contains(SECRET));
            } finally { loop.shutdown(); }
        }
    }

    private static final class Graph implements AutoCloseable {
        final CompanionState state;
        final java.lang.reflect.Field cache;
        final Object previous;
        Graph(Path path) throws Exception {
            state = CompanionState.load(path.toFile());
            GoalSet set = new GoalSet(); set.id = SECRET;
            set.chapters.add(new GoalSet.Chapter("chapter", SECRET, 0));
            for (int i = 0; i < 2; i++) {
                BaseGoal goal = new BaseGoal(); goal.id = "g" + i; goal.chapter = "chapter"; goal.title = SECRET;
                set.nodes.add(goal);
            }
            state.setGoals(new GoalProgress(set.id));
            cache = GoalRegistry.class.getDeclaredField("cache"); cache.setAccessible(true);
            previous = cache.get(null); cache.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(set.id, set)));
        }
        public void close() throws Exception { cache.set(null, previous); }
    }

    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        final AgentLoop owner;
        String status, text; int chunks, terminalCalls; boolean cleanupVisible;
        Callback(AgentLoop owner) { this.owner = owner; }
        public void onChunk(String delta) { chunks++; }
        public void onComplete(String value) { finish("complete", value); }
        public void onTruncated(String value) { finish("truncated", value); }
        public void onError(String value) { finish("error", value); }
        public void onCancelled(String value) { finish("cancelled", value); }
        private void finish(String value, String body) {
            terminalCalls++; status = value; text = body;
            cleanupVisible = owner == null || (!owner.isPackAnalysisBusy() && !PackRouteTool.inAnalysisSession());
            done.countDown();
        }
        void await() throws Exception { assertTrue(done.await(20, TimeUnit.SECONDS)); assertEquals(1, terminalCalls); }
    }

    private static final class Capture implements AutoCloseable {
        final java.util.concurrent.CopyOnWriteArrayList<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<org.apache.logging.log4j.core.Logger> loggers = List.of(
                (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(AgentLoop.class),
                (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(PackAnalysisDiagnostics.class));
        final org.apache.logging.log4j.core.appender.AbstractAppender appender = new org.apache.logging.log4j.core.appender.AbstractAppender(
                "safeAnalysisDiagnostics", null, org.apache.logging.log4j.core.layout.PatternLayout.createDefaultLayout(), true,
                org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
            public void append(org.apache.logging.log4j.core.LogEvent event) { lines.add(event.getMessage().getFormattedMessage()); }
        };
        Capture() { appender.start(); loggers.forEach(logger -> logger.addAppender(appender)); }
        public void close() { loggers.forEach(logger -> logger.removeAppender(appender)); appender.stop(); }
    }

    @Test void failureSignatureUsesBoundedCompleteTokensAndNeverProseUrlOrMalformedBody() {
        String accepted = PackAnalysisDiagnostics.errorSignature(new java.io.IOException(
                "HTTP 400 from LLM (https://api.example/v1): {\"error\":{\"message\":\"秘密的路线正文\",\"type\":\"invalid_request_error\",\"code\":\"context_length_exceeded\"}}"));
        assertTrue(accepted.contains("error=IOException") && accepted.contains("http=400"), accepted);
        assertTrue(accepted.contains("type=invalid_request_error") && accepted.contains("code=context_length_exceeded"), accepted);
        assertFalse(accepted.contains("秘密") || accepted.contains("example"), accepted);

        String malformed = PackAnalysisDiagnostics.errorSignature(new java.io.IOException(
                "HTTP 429 from LLM (https://private.invalid/path): {\"error\":{\"type\":\"rate_limit_error private-token\",\"code\":\""
                        + "c".repeat(49) + "\",\"request\":\"PRIVATE_REQUEST_BODY\"}} trailing PRIVATE_PROSE"));
        assertTrue(malformed.contains("http=429"), malformed);
        assertFalse(malformed.contains("type=") || malformed.contains("code=") || malformed.contains("private")
                || malformed.contains("PRIVATE"), malformed);

        String lenientJson = PackAnalysisDiagnostics.errorSignature(new java.io.IOException(
                "HTTP 400 from LLM (https://private.invalid): {error:{type:private_token}}"));
        assertTrue(lenientJson.contains("http=400"), lenientJson);
        assertFalse(lenientJson.contains("type=") || lenientJson.contains("private_token"), lenientJson);

        String oversized = PackAnalysisDiagnostics.errorSignature(new java.io.IOException(
                "HTTP 503 from LLM (https://private.invalid): {\"error\":{\"type\":\"safe_token\",\"message\":\""
                        + "x".repeat(9_000) + "\"}}"));
        assertTrue(oversized.contains("http=503"), oversized);
        assertFalse(oversized.contains("safe_token") || oversized.contains("x".repeat(100)), oversized);
        assertEquals("error=IOException cause=EOFException", PackAnalysisDiagnostics.errorSignature(
                new java.io.IOException("stream closed PRIVATE_BODY", new java.io.EOFException("PRIVATE_CAUSE"))));
        assertEquals("error=none", PackAnalysisDiagnostics.errorSignature(null));
    }
}
