package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextManager;
import com.minesystem.goals.PackPlanningController;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One planning window per slot (0.15.167).
 *
 * <p>0.15.166 gave every automatic planning run its own throwaway transcript and sent the brief as a request-only
 * line, so no run could see what the run before it had looked up and every round re-billed the brief. Now the
 * runs share one durable conversation: this run's brief is stored, every round extends the previous request, the
 * finished run's traffic is shortened by rule, and a route the window was not written for clears it.
 */
class PlanningWindowTest {
    private static final String ROUTE = "SYNTHETIC SAVED ROUTE";
    private static final String PLAN_RESULT = "路线摘要已保存。请检查已有任务，再按路线发布可验证的小步骤；不要重复发布。";
    /** The receipt a published task returns: the run is only finished when the plan and this receipt are in. */
    private static final String QUEST_RECEIPT =
            com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created");
    private static final String QUEST_RESULT = QUEST_RECEIPT + "\nTask A";
    /** Long enough to be cut, and recognisable in a payload. */
    private static final String LONG_LOOKUP = ("燧石=砂砾挖掘；工作台=木板×4；木镐=木板×3+木棍×2；").repeat(20);
    private static final String HANDOFF = "选了「铁板」，发布了 Task A，用户下一步收集 minecraft:flint×4。";

    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status;
        volatile String detail = "";
        public void onChunk(String delta) { }
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; detail = error == null ? "" : error; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        public void onTruncated(String partial) { status = "truncated"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(15, TimeUnit.SECONDS), "the run did not end"); }
    }

    /** One request as it went out: the window is what the model reads, so the requests are the evidence. */
    private record Sent(int run, List<JsonObject> messages, List<JsonObject> tools) {
        String payload() { return messages.toString(); }
    }

    /**
     * A model whose planning answers are scripted and whose announcement answers are speak calls. Records every
     * request with the run number the test is in.
     */
    private static class Model extends LlmClient {
        final List<Sent> sent = new CopyOnWriteArrayList<>();
        final List<LlmClient.ChatResult> script = new ArrayList<>();
        int next;
        volatile int run = 1;

        Model answers(LlmClient.ChatResult... results) {
            script.addAll(List.of(results));
            return this;
        }

        /** Starts the next run's script from its beginning, so both runs can be read back separately. */
        void nextRun(LlmClient.ChatResult... results) {
            run++;
            next = 0;
            script.clear();
            answers(results);
        }

        @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                         StreamCallback stream) throws Exception {
            if (announcement(tools)) return SpeakCalls.answer(stream, "say", "下一步发好了。");
            sent.add(new Sent(run, new ArrayList<>(messages), new ArrayList<>(tools)));
            if (next >= script.size()) return new ChatResult(HANDOFF, List.of());
            return script.get(next++);
        }

        List<Sent> during(int run) {
            List<Sent> kept = new ArrayList<>();
            for (Sent request : sent) if (request.run() == run) kept.add(request);
            return kept;
        }
    }

    private static boolean announcement(List<JsonObject> tools) {
        return tools.stream().anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
    }

    private static LlmClient.ChatResult call(String id, String name, String... keyValues) {
        JsonObject args = new JsonObject();
        for (int i = 0; i + 1 < keyValues.length; i += 2) args.addProperty(keyValues[i], keyValues[i + 1]);
        return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall(id, name, args.toString())));
    }

    private static AgentLoop loop(ChatStore window, LlmClient client, PlanningWindow.Identity[] identity) {
        return new AgentLoop(ChatStore.memoryOnly(), new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner,
                                                           com.minesystem.goals.GoalSet set) { return ROUTE; }
            @Override protected ChatStore planningWindow(CompanionState owner) { return window; }
            @Override protected PlanningWindow.Identity planningWindowIdentity(CompanionState owner,
                                                                              com.minesystem.goals.GoalSet set) {
                return identity[0];
            }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                return switch (call.name()) {
                    case "goal_guidance" -> PLAN_RESULT;
                    case "create_quest" -> QUEST_RESULT;
                    case "find_recipes" -> LONG_LOOKUP;
                    default -> "synthetic result for " + call.name();
                };
            }
        };
    }

    private static void planning(AgentLoop loop) throws Exception {
        Callback cb = new Callback();
        assertTrue(loop.sendPackPlanning(() -> true, cb), "planning was not admitted");
        cb.await();
        assertEquals("complete", cb.status, cb.detail);
    }

    /** The script that gets a run from nothing to a saved plan, a traced recipe and a published task. */
    private static LlmClient.ChatResult[] aFullRun() {
        return new LlmClient.ChatResult[] {
                call("p1", "goal_guidance", "action", "save", "goal_id", "goal-a"),
                call("p2", "find_recipes", "output", "minecraft:flint"),
                call("p3", "create_quest", "goal_id", "goal-a", "title", "Task A"),
        };
    }

    private static String content(JsonObject message) {
        return message.has("content") && !message.get("content").isJsonNull()
                ? message.get("content").getAsString() : "";
    }

    @Test void theSecondRunStartsWithEverythingTheFirstOneLeftInTheWindow() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        Model model = new Model().answers(aFullRun());
        AgentLoop loop = loop(window, model, new PlanningWindow.Identity[] { null });
        try {
            planning(loop);
            List<JsonObject> left = window.history();
            assertTrue(left.size() >= 5, "a run leaves its brief, its calls and their results: " + left);
            List<JsonObject> sentFirst = model.during(1).get(0).messages();

            model.nextRun(aFullRun());
            planning(loop);

            List<JsonObject> sentSecond = model.during(2).get(0).messages();
            assertEquals(sentFirst.get(0), sentSecond.get(0), "the same system prompt: the prefix is the cache");
            List<JsonObject> expected = left.stream().map(ChatStore::forModel).toList();
            assertEquals(expected, sentSecond.subList(1, 1 + expected.size()),
                    "the second run's first request begins with the window the first run left");
            // What the first run decided is legible to the second, receipts and arguments alike.
            String payload = sentSecond.toString();
            assertTrue(payload.contains(PLAN_RESULT), "the saved plan is still readable: " + payload);
            assertTrue(payload.contains(QUEST_RECEIPT), "the published task is still readable: " + payload);
            assertTrue(payload.contains("\"name\":\"create_quest\"") && payload.contains("\"name\":\"goal_guidance\""),
                    payload);
            assertEquals(3, model.during(2).size(), "the second run plans its own stretch: " + model.during(2));
        } finally {
            loop.shutdown();
        }
    }

    @Test void aFinishedRunPreservesCachedPrefixUntilWatermarkAndCompactsWhenOverLimit(@TempDir Path dir) throws Exception {
        File windowFile = new File(dir.toFile(), "planning-chat.jsonl");
        ChatStore window = new ChatStore(windowFile, PlanningWindow.REPLAY_MESSAGES);
        Model model = new Model().answers(aFullRun());
        AgentLoop loop = loop(window, model, new PlanningWindow.Identity[] { null });
        try {
            planning(loop);
        } finally {
            loop.shutdown();
        }
        // Under the high watermark, finish() stays strictly append-only so the provider KV-cache
        // prefix is never invalidated and full recipe lookups remain readable to the next run.
        List<JsonObject> held = window.history();
        String brief = content(held.get(0));
        assertTrue(PlanningWindow.isBrief(held.get(0)), held.get(0).toString());
        assertTrue(brief.startsWith(com.minesystem.goals.PlanningBrief.HEADER), brief);
        assertFalse(brief.endsWith(PlanningWindow.BRIEF_STALE), "brief stays verbatim under watermark");
        assertEquals(PLAN_RESULT, toolResult(held, "p1"), "what the run decided is kept verbatim");
        assertEquals(QUEST_RESULT, toolResult(held, "p3"), "and so is the task it published");
        assertEquals(LONG_LOOKUP, toolResult(held, "p2"),
                "lookup stays verbatim under watermark to preserve KV cache and cross-run dedup");
        assertTrue(held.stream().anyMatch(m -> "assistant".equals(ContextManager.roleOf(m))
                && m.toString().contains("\"name\":\"create_quest\"")), "the calls keep their arguments: " + held);
        assertEquals(held.size(), ContextManager.sendable(held).size(), held.toString());
        String file = Files.readString(window.file().toPath(), StandardCharsets.UTF_8);
        assertEquals(held.size(), file.strip().split("\n").length, file);

        // Once the window exceeds KEEP_MESSAGES, finish() compacts old briefs & lookups down to low water.
        ChatStore oversized = ChatStore.memoryOnly();
        for (int r = 0; r < 45; r++) {
            oversized.add(PlanningWindow.briefMsg("简报".repeat(400)));
            oversized.add(LlmClient.assistantMsgWithTools("", List.of(
                    new LlmClient.ToolCall("c" + r, "find_recipes", "{\"output\":\"minecraft:flint\"}"))));
            oversized.add(LlmClient.toolMsg("c" + r, LONG_LOOKUP));
        }
        assertTrue(oversized.history().size() > PlanningWindow.KEEP_MESSAGES);
        PlanningWindow.finish(oversized, oversized.history().size() - 3, HANDOFF);
        List<JsonObject> compacted = oversized.history();
        assertTrue(compacted.size() <= PlanningWindow.LOW_WATER_MESSAGES,
                "compacted back to low watermark: " + compacted.size());
        assertTrue(content(compacted.get(0)).endsWith(PlanningWindow.BRIEF_STALE),
                "high-water compaction tidies old briefs");
        assertTrue(content(compacted.get(2)).endsWith(PlanningWindow.RESULT_CUT),
                "high-water compaction tidies old lookups");
    }

    @Test void theTidyRulesShortenTheBriefAndTheLookupsButNotTheDecisions() {
        List<JsonObject> history = new ArrayList<>();
        history.add(PlanningWindow.briefMsg("简报".repeat(500)));
        history.add(LlmClient.assistantMsgWithTools("", List.of(
                new LlmClient.ToolCall("c1", "find_recipes", "{\"output\":\"minecraft:flint\"}"),
                new LlmClient.ToolCall("c2", "create_quest", "{\"title\":\"Task A\"}"))));
        history.add(LlmClient.toolMsg("c1", "查".repeat(900)));
        history.add(LlmClient.toolMsg("c2", QUEST_RESULT));

        List<JsonObject> tidied = PlanningWindow.tidy(history, 0, HANDOFF);

        String brief = content(tidied.get(0));
        assertEquals(PlanningWindow.BRIEF_KEEP + PlanningWindow.BRIEF_STALE.length(),
                brief.codePointCount(0, brief.length()), brief);
        assertTrue(brief.endsWith(PlanningWindow.BRIEF_STALE), brief);
        assertEquals(PlanningWindow.RESULT_KEEP + PlanningWindow.RESULT_CUT.length(),
                content(tidied.get(2)).codePointCount(0, content(tidied.get(2)).length()));
        assertTrue(content(tidied.get(2)).endsWith(PlanningWindow.RESULT_CUT));
        assertEquals(QUEST_RESULT, content(tidied.get(3)), "a decision is never cut");
        assertEquals(history.get(1).toString(), tidied.get(1).toString(), "the calls are untouched");
        assertEquals(HANDOFF, content(tidied.get(4)), "the handoff is stored when the turn did not store it");
        assertEquals(5, tidied.size());
        // Tidying twice adds nothing: the handoff is recognised the second time.
        assertEquals(5, PlanningWindow.tidy(tidied, 0, HANDOFF).size());
    }

    @Test void aRouteTheWindowWasNotWrittenForClearsIt(@TempDir Path dir) throws Exception {
        File windowFile = new File(dir.toFile(), "planning-chat.jsonl");
        ChatStore window = new ChatStore(windowFile);
        PlanningWindow.Identity[] identity = { new PlanningWindow.Identity("pack-a", "rev-1", "fp-1") };
        Model model = new Model().answers(aFullRun());
        AgentLoop loop = loop(window, model, identity);
        try {
            planning(loop);
            List<JsonObject> held = window.history();
            assertTrue(held.size() >= 5, held.toString());
            assertEquals(held.size(), rows(windowFile), "the window is durable");

            // The pack was analysed again: the route the window described is gone.
            identity[0] = new PlanningWindow.Identity("pack-a", "rev-2", "fp-2");
            model.nextRun(aFullRun());
            planning(loop);

            List<JsonObject> sent = model.during(2).get(0).messages();
            assertEquals(2, sent.size(), "the window was cleared: only the system prompt and this run's brief");
            String payload = sent.toString();
            assertFalse(payload.contains(PLAN_RESULT) || payload.contains(QUEST_RECEIPT),
                    "nothing of the old route's planning survives: " + payload);
            String meta = Files.readString(PlanningWindow.metaFileFor(windowFile).toPath(), StandardCharsets.UTF_8);
            assertTrue(meta.contains("rev-2") && meta.contains("fp-2"), meta);
        } finally {
            loop.shutdown();
        }
    }

    @Test void aUserMessageDuringBackgroundPlanningDoesNotInterruptOrDuplicateTheBrief() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Model model = new Model() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                             StreamCallback stream) throws Exception {
                if (!announcement(tools) && run == 1 && next == 1) {
                    blocked.countDown();
                    try {
                        assertTrue(release.await(15, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        throw new AssertionError(interrupted);
                    }
                    return call("r2", "create_quest", "goal_id", "goal-a", "title", "Task A");
                }
                return super.chat(spec, messages, tools, stream);
            }
        }.answers(call("r1", "goal_guidance", "action", "save", "goal_id", "goal-a"));
        AgentLoop loop = loop(window, model, new PlanningWindow.Identity[] { null });
        try {
            Callback first = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, first));
            assertTrue(blocked.await(15, TimeUnit.SECONDS));
            Callback user = new Callback();
            loop.sendUserMessage("工作台怎么做不出来", user);
            user.await();
            assertEquals("complete", user.status, "user chat completes immediately while planning runs in background");

            release.countDown();
            first.await();
            assertEquals("complete", first.status, "background planning finishes cleanly without restarting");

            List<JsonObject> held = window.history();
            assertEquals(1, held.stream().filter(PlanningWindow::isBrief).count(),
                    "background planning keeps exactly one brief in the window: " + held);
        } finally {
            release.countDown();
            loop.shutdown();
        }
    }

    @Test void everyRunCarriesTheSameRulesAndTheWholeRoute() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        Model model = new Model().answers(new LlmClient.ChatResult(HANDOFF, List.of()));
        AgentLoop loop = loop(window, model, new PlanningWindow.Identity[] { null });
        try {
            planning(loop);
            String system = content(model.during(1).get(0).messages().get(0));
            assertTrue(system.startsWith(PackPlanningController.PLANNING_RULES), system);
            assertTrue(system.contains(ROUTE), system);
            assertTrue(system.contains("## 接着上一段时"), "the continuation section rides in the same rules");

            model.nextRun(new LlmClient.ChatResult(HANDOFF, List.of()));
            planning(loop);
            assertEquals(system, content(model.during(2).get(0).messages().get(0)),
                    "a run must never change the shape of the prompt in front of its window");
        } finally {
            loop.shutdown();
        }
    }

    private static String toolResult(List<JsonObject> history, String callId) {
        for (JsonObject message : history) {
            if (!"tool".equals(ContextManager.roleOf(message))) continue;
            if (callId.equals(message.has("tool_call_id") ? message.get("tool_call_id").getAsString() : "")) {
                return content(message);
            }
        }
        return "<no result for " + callId + " in " + history + ">";
    }

    private static int rows(File file) throws Exception {
        return Files.readString(file.toPath(), StandardCharsets.UTF_8).strip().split("\n").length;
    }
}
