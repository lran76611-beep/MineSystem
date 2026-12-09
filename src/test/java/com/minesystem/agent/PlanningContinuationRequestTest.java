package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackPlanningController;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The planning request's own mode (0.15.166). The field measurement: a finished segment re-read the whole pack
 * route in the system prompt and both chapter tables in the brief, every time a guiding task was ticked. When
 * the finished goal's saved plan already says what comes next, the request carries the short continuation rules
 * instead of the route, and a brief built from that plan alone.
 */
class PlanningContinuationRequestTest {
    private static final String ROUTE = "SYNTHETIC SAVED ROUTE";
    private static final String PLAN = "先做动力冲压机。完成后：回任务书勾「动力冲压机」，接着做「铁板」，再往下是焦炉→钢锭线";

    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1); String status; String detail;
        public void onChunk(String delta) { }
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; detail = error; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(15, TimeUnit.SECONDS)); }
    }

    private static BaseGoal node(GoalSet set, String id, String title, String chapter, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id; goal.title = title; goal.chapter = chapter;
        goal.requires = new ArrayList<>(List.of(requires));
        set.nodes.add(goal);
        return goal;
    }

    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "continuation-pack";
        set.chapters.add(new GoalSet.Chapter("press-line", "工业", 0));
        node(set, "press", "动力冲压机", "press-line");
        node(set, "plate", "铁板", "press-line");
        node(set, "coke", "焦炉", "press-line", "plate");
        return set;
    }

    /** The state the field report showed: 动力冲压机 ticked, its plan still saved under it. */
    private static GoalProgress finished(GoalSet set) {
        GoalProgress progress = new GoalProgress(set.id);
        progress.completed.add("press");
        progress.routeGoalId = "press";
        progress.routeSummary = PLAN;
        return progress;
    }

    private static AgentLoop loop(CompanionState state, GoalSet set, LlmClient client) {
        return new AgentLoop(ChatStore.memoryOnly(), new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return state; }
            @Override protected GoalSet planningGoalSet(CompanionState owner) { return set; }
            @Override protected String buildSituation(boolean story) { return "Synthetic environment"; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner, GoalSet goals) { return ROUTE; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                return "synthetic " + call.name();
            }
        };
    }

    private static LlmClient answering(List<String> payloads) {
        return new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                             StreamCallback stream) {
                payloads.add(messages.toString());
                return new ChatResult("接着做铁板。", List.of());
            }
        };
    }

    private static String plannedPayload(CompanionState state, GoalSet set) throws Exception {
        List<String> payloads = new CopyOnWriteArrayList<>();
        AgentLoop loop = loop(state, set, answering(payloads));
        try {
            Callback cb = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, cb));
            cb.await();
            assertEquals("complete", cb.status, cb.detail);
        } finally { loop.shutdown(); }
        assertEquals(1, payloads.size(), payloads.toString());
        // The payload is the JSON the provider receives: newlines and quotes in a prompt arrive escaped.
        return payloads.get(0).replace("\\n", "\n").replace("\\\"", "\"");
    }

    @Test void aFinishedSegmentPlansLightFromItsOwnPlanWhileTheRulesAndTheRouteStayTheSame(@TempDir Path dir) throws Exception {
        GoalSet set = set();
        CompanionState state = CompanionState.load(dir.toFile());
        state.setGoals(finished(set));
        String payload = plannedPayload(state, set);
        // 0.15.167: the system prompt no longer changes shape between modes, so the provider keeps its cache.
        assertTrue(payload.contains(PackPlanningController.PLANNING_RULES), payload);
        assertTrue(payload.contains(ROUTE), payload);
        // What a continuation saves is the brief: the saved plan, its chapter's unlocked path, no chapter tables.
        // The rules themselves name 【各章进度】 (step one reads it), so the brief is what has to be checked.
        String brief = payload.substring(payload.indexOf(com.minesystem.goals.PlanningBrief.HEADER));
        assertTrue(brief.contains("## 上一段（已完成）：「动力冲压机」的执行计划"), brief);
        assertTrue(brief.contains("接着做「铁板」"), brief);
        assertTrue(brief.contains("「工业」解锁路径"), brief);
        assertFalse(brief.contains("各章进度"), brief);
        assertFalse(brief.contains("全部节点"), brief);
        assertFalse(payload.contains("Synthetic environment"), "no turn context in planning");
    }

    @Test void anOrdinaryPlanningRunStillCarriesTheWholeRouteAndTheFullRules(@TempDir Path dir) throws Exception {
        GoalSet set = set();
        CompanionState state = CompanionState.load(dir.toFile());
        GoalProgress progress = finished(set);
        progress.routeGoalId = "plate";
        state.setGoals(progress);
        String payload = plannedPayload(state, set);
        assertTrue(payload.contains(ROUTE), payload);
        assertTrue(payload.contains(PackPlanningController.PLANNING_RULES), payload);
        assertTrue(payload.contains("## 当前目标"), payload);
        assertFalse(payload.contains("## 上一段（已完成）"), payload);
    }

    /** The two modes differ in the brief alone: the prompt in front of the window is the same bytes. */
    @Test void theSystemPromptIsTheRulesAndTheWholeRouteInBothModes(@TempDir Path dir) throws Exception {
        GoalSet set = set();
        CompanionState continuationState = CompanionState.load(dir.toFile());
        continuationState.setGoals(finished(set));
        String continuation = plannedPayload(continuationState, set);
        CompanionState fullState = CompanionState.load(dir.resolve("full").toFile());
        GoalProgress progress = finished(set);
        progress.routeGoalId = "plate";
        fullState.setGoals(progress);
        String full = plannedPayload(fullState, set);
        assertEquals(systemPromptOf(full), systemPromptOf(continuation),
                "a run must not change the prompt in front of its window");
        assertTrue(systemPromptOf(full).contains(PackPlanningController.PLANNING_RULES));
        assertTrue(systemPromptOf(full).contains(ROUTE));
    }

    /** The system message of the payload: everything before the first user line, unescaped. */
    private static String systemPromptOf(String payload) {
        int end = payload.indexOf("\"role\":\"user\"");
        return end < 0 ? payload : payload.substring(0, end);
    }

    @Test void thePromptIsTheRulesAndTheRouteAndNeverTheRouteAlone() throws Exception {
        AgentLoop loop = new AgentLoop(ChatStore.memoryOnly(), new ToolRegistry(), new LlmClient()) {
            @Override protected JsonObject routeMessage() { return null; }
        };
        try {
            Field route = AgentLoop.class.getDeclaredField("planningRoute");
            route.setAccessible(true);
            route.set(loop, ROUTE);
            Method prompt = AgentLoop.class.getDeclaredMethod("planningSystemPrompt");
            prompt.setAccessible(true);

            String full = (String) prompt.invoke(loop);
            assertTrue(full.startsWith(PackPlanningController.PLANNING_RULES), full);
            assertTrue(full.contains(ROUTE), full);
            assertFalse(PackPlanningController.PLANNING_RULES.contains("玩家"), "model-facing text says 用户");

            // Without a saved route the rules stand alone, and the run says the route is being worked out.
            route.set(loop, "");
            assertEquals(PackPlanningController.PLANNING_RULES, prompt.invoke(loop));
        } finally { loop.shutdown(); }
    }
}
