package com.minesystem.goals;

import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteAnalyzerTest {
    @Test void theStructureStepSaysWhatEachRoleMeansAndThatTheOpeningChapterIsMainLine() {
        String prompt = PackRouteAnalyzer.stepPrompt(1);
        assertTrue(prompt.contains("先读完每一章的标题") && prompt.contains(PackRouteAnalyzer.ROLE_MEANINGS), prompt);
        assertTrue(PackRouteAnalyzer.ROLE_MEANINGS.contains("开局章节也是主线"));
        assertTrue(PackRouteAnalyzer.ROLE_MEANINGS.contains("教程＝只有说明页、勾选页，没有推进所需的实际目标"));
        assertFalse(PackRouteAnalyzer.ROLE_MEANINGS.contains("玩家"), "model-facing text says 用户");
    }

    @TempDir Path dir;

    /** Answers from a script, one entry per request, and records which tool each request forced. */
    private static class Scripted implements PackRouteAnalyzer.Model {
        final Deque<Supplier<LlmClient.ChatResult>> replies = new ArrayDeque<>();
        final List<String> forced = new ArrayList<>();
        final List<String> lastUserText = new ArrayList<>();
        final List<String> toolDigests = new ArrayList<>();
        int requests;

        Scripted then(Supplier<LlmClient.ChatResult> reply) { replies.add(reply); return this; }

        @Override public LlmClient.ChatResult call(List<JsonObject> messages, List<JsonObject> tools, String toolName) {
            requests++;
            forced.add(toolName);
            assertEquals(3, tools.size(), "all three route tools must stay declared in fixed order for cache stability");
            toolDigests.add(tools.toString());
            JsonObject last = messages.get(messages.size() - 1);
            lastUserText.add(last.has("content") && last.get("content").isJsonPrimitive() ? last.get("content").getAsString() : "");
            assertNoTwoUserTurnsInARow(messages);
            Supplier<LlmClient.ChatResult> reply = replies.poll();
            assertNotNull(reply, "unexpected request for " + toolName);
            return reply.get();
        }
    }

    private static void assertNoTwoUserTurnsInARow(List<JsonObject> messages) {
        for (int i = 1; i < messages.size(); i++)
            assertFalse("user".equals(role(messages.get(i))) && "user".equals(role(messages.get(i - 1))), "two user turns at " + i);
    }

    private static String role(JsonObject message) {
        return message.has("role") ? message.get("role").getAsString() : "";
    }

    private static Supplier<LlmClient.ChatResult> call(String tool, JsonObject args) {
        return () -> new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall("call-" + tool, tool, args.toString())));
    }

    private static Supplier<LlmClient.ChatResult> truncated() {
        return () -> new LlmClient.ChatResult("", List.of(), true);
    }

    private static Supplier<LlmClient.ChatResult> prose() {
        return () -> new LlmClient.ChatResult("我先想一想……", List.of());
    }

    private static PackRouteAnalyzer analyzer(RouteFixture fixture, Scripted model, List<String> notices) {
        return new PackRouteAnalyzer(fixture.state, fixture.set, () -> true, model, () -> { }, notices::add);
    }

    @Test void threeStepsSaveTheRoute() throws Exception {
        RouteFixture fixture = new RouteFixture(dir);
        Scripted model = new Scripted()
                .then(call("route_structure", RouteFixture.structureAliases()))
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_notes", RouteFixture.notesArgs()));
        List<String> notices = new ArrayList<>();
        PackRouteAnalyzer.Outcome outcome = analyzer(fixture, model, notices).run();
        assertEquals(PackRouteAnalyzer.Phase.DONE, outcome.phase(), outcome.failure());
        assertTrue(outcome.saved());
        assertEquals(List.of("route_structure", "route_main_line", "route_notes"), model.forced);
        assertEquals(model.toolDigests.get(0), model.toolDigests.get(1), "step 2 must share exact tool prefix with step 1");
        assertEquals(model.toolDigests.get(0), model.toolDigests.get(2), "step 3 must share exact tool prefix with step 1");
        assertEquals(3, notices.size());
        String summary = PackRouteTool.store(fixture.state).snapshot().summary();
        assertTrue(summary.contains("【主线顺序】"), summary);
        assertEquals(PackRouteAnalyzer.Phase.DONE, PackRouteAnalyzer.progress(fixture.state).phase());
    }

    @Test void truncationAndProseAreRetriedWithANote() {
        RouteFixture fixture = new RouteFixture(dir);
        Scripted model = new Scripted()
                .then(truncated())
                .then(prose())
                .then(call("route_structure", RouteFixture.structureAliases()))
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_notes", RouteFixture.notesArgs()));
        PackRouteAnalyzer.Outcome outcome = analyzer(fixture, model, new ArrayList<>()).run();
        assertEquals(PackRouteAnalyzer.Phase.DONE, outcome.phase(), outcome.failure());
        assertTrue(model.lastUserText.get(1).contains("截断"), model.lastUserText.get(1));
        assertTrue(model.lastUserText.get(2).contains("必须调用工具 route_structure"), model.lastUserText.get(2));
    }

    @Test void validationErrorsGoBackInAliases() {
        RouteFixture fixture = new RouteFixture(dir);
        JsonObject bad = RouteFixture.mainLineAliases();
        bad.add("main_path", RouteFixture.array("g1", "g99"));
        List<List<JsonObject>> seen = new ArrayList<>();
        Scripted model = new Scripted() {
            @Override public LlmClient.ChatResult call(List<JsonObject> messages, List<JsonObject> tools, String toolName) {
                seen.add(new ArrayList<>(messages));
                return super.call(messages, tools, toolName);
            }
        };
        model.then(call("route_structure", RouteFixture.structureAliases()))
                .then(call("route_main_line", bad))
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_notes", RouteFixture.notesArgs()));
        assertEquals(PackRouteAnalyzer.Phase.DONE, analyzer(fixture, model, new ArrayList<>()).run().phase());
        List<JsonObject> retry = seen.get(2);
        String toolReply = retry.get(retry.size() - 1).toString();
        assertTrue(toolReply.contains("没有保存"), toolReply);
        assertTrue(toolReply.contains("g99"), toolReply);
        assertFalse(toolReply.contains(RouteFixture.G1), "ids must be shown as aliases: " + toolReply);
    }

    @Test void threeFailuresStopAndKeepEarlierSteps() {
        RouteFixture fixture = new RouteFixture(dir);
        Scripted model = new Scripted()
                .then(call("route_structure", RouteFixture.structureAliases()))
                .then(truncated()).then(truncated()).then(truncated());
        PackRouteAnalyzer.Outcome outcome = analyzer(fixture, model, new ArrayList<>()).run();
        assertEquals(PackRouteAnalyzer.Phase.FAILED, outcome.phase());
        assertFalse(outcome.saved());
        assertEquals(4, model.requests, "a failed step stops after three attempts");
        PackRouteAnalyzer.Progress progress = PackRouteAnalyzer.progress(fixture.state);
        assertEquals(1, progress.stepsDone());
        assertNotNull(progress.failure());
        String line = PackRouteAnalyzer.describe(progress, System.currentTimeMillis());
        assertFalse(line.isBlank());

        // The next run resumes at step 2 and does not ask for the structure again.
        Scripted resumed = new Scripted()
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_notes", RouteFixture.notesArgs()));
        assertEquals(PackRouteAnalyzer.Phase.DONE, analyzer(fixture, resumed, new ArrayList<>()).run().phase());
        assertEquals(List.of("route_main_line", "route_notes"), resumed.forced);
    }

    @Test void aStoppedAnalysisKeepsItsReasoningUntilTheRouteIsSaved() throws Exception {
        RouteFixture fixture = new RouteFixture(dir);
        java.util.function.Supplier<LlmClient.ChatResult> thoughtful = () -> new LlmClient.ChatResult("", List.of(
                new LlmClient.ToolCall("call-route_structure", "route_structure", RouteFixture.structureAliases().toString())),
                false, LlmClient.Usage.NONE, null, "两章都是主线，先开局再打首领。");
        Scripted model = new Scripted().then(thoughtful).then(truncated()).then(truncated()).then(truncated());
        assertEquals(PackRouteAnalyzer.Phase.FAILED, analyzer(fixture, model, new ArrayList<>()).run().phase());
        java.nio.file.Path file = PackRouteDraft.file(fixture.state.worldDir()).toPath();
        assertTrue(java.nio.file.Files.readString(file).contains("两章都是主线"), "kept while the route is unfinished");

        List<String> sent = new ArrayList<>();
        Scripted resumed = new Scripted() {
            @Override public LlmClient.ChatResult call(List<JsonObject> messages, List<JsonObject> tools, String toolName) {
                sent.add(messages.toString());
                return super.call(messages, tools, toolName);
            }
        };
        resumed.then(call("route_main_line", RouteFixture.mainLineAliases())).then(call("route_notes", RouteFixture.notesArgs()));
        assertEquals(PackRouteAnalyzer.Phase.DONE, analyzer(fixture, resumed, new ArrayList<>()).run().phase());
        assertTrue(sent.get(0).contains("\"reasoning_content\":\"两章都是主线，先开局再打首领。\""),
                "the resumed analysis continues from what it had worked out: " + sent.get(0));
        assertFalse(java.nio.file.Files.readString(file).contains("两章都是主线"), "dropped once the route is saved");
    }

    @Test void aStaleOwnerCancelsWithoutSaving() {
        RouteFixture fixture = new RouteFixture(dir);
        boolean[] current = {true};
        Scripted model = new Scripted()
                .then(() -> { current[0] = false; return call("route_structure", RouteFixture.structureAliases()).get(); });
        PackRouteAnalyzer analyzer = new PackRouteAnalyzer(fixture.state, fixture.set, () -> current[0], model, () -> { }, s -> { });
        PackRouteAnalyzer.Outcome outcome = analyzer.run();
        assertEquals(PackRouteAnalyzer.Phase.CANCELLED, outcome.phase());
        assertEquals(1, PackRouteDraft.load(fixture.state.worldDir(), PackRouteTool.fingerprint(fixture.set), fixture.graph()).nextStep());
    }

    @Test void wrongStepToolCallInAutoFallbackGetsTargetedCorrection() {
        RouteFixture fixture = new RouteFixture(dir);
        Scripted model = new Scripted()
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_structure", RouteFixture.structureAliases()))
                .then(call("route_main_line", RouteFixture.mainLineAliases()))
                .then(call("route_notes", RouteFixture.notesArgs()));
        PackRouteAnalyzer.Outcome outcome = analyzer(fixture, model, new ArrayList<>()).run();
        assertEquals(PackRouteAnalyzer.Phase.DONE, outcome.phase(), outcome.failure());
        assertTrue(model.lastUserText.get(1).contains("你刚才调用了 route_main_line"), model.lastUserText.get(1));
        assertTrue(model.lastUserText.get(1).contains("必须调用工具 route_structure"), model.lastUserText.get(1));
    }

    @Test void modelFacingTextIsChineseAndSaysUser() {
        for (int step = 1; step <= 3; step++) {
            assertTrue(PackRouteAnalyzer.stepPrompt(step).startsWith("第 " + step + "/3 步"));
            assertTrue(PackRouteAnalyzer.tool(step).toString().contains(PackRouteAnalyzer.TOOLS[step - 1]));
        }
        assertFalse(PackRouteAnalyzer.RULES.contains("玩家"));
    }
}
