package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.chat.ContextManager;
import com.minesystem.goals.PackPlanningController;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestTools;
import com.minesystem.tasks.Step;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 0.15.227 planning zero-tool hallucination recovery, cross-wave assistant closure in
 * {@code planning-chat.jsonl}, {@code pack_route(action="plan")} labels/docs, and duplicate active quest protection.
 */
class PlanningRecoveryAndRelaunchTest {

    private static final String ROUTE = "SYNTHETIC SAVED ROUTE";
    private static final String PLAN_RESULT = "路线摘要已保存。";
    private static final String QUEST_RESULT = com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created")
            + "\n基础采集 (id=q_flint)";

    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status;
        volatile String detail = "";

        @Override public void onChunk(String delta) {}
        @Override public void onComplete(String text) { status = "complete"; done.countDown(); }
        @Override public void onError(String error) { status = "error"; detail = error == null ? "" : error; done.countDown(); }
        @Override public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        @Override public void onTruncated(String partial) { status = "truncated"; done.countDown(); }

        void await() throws Exception {
            assertTrue(done.await(15, TimeUnit.SECONDS), "planning turn did not finish");
        }
    }

    private static Tool stubTool(String name) {
        return new Tool() {
            @Override public String name() { return name; }
            @Override public String description() { return "stub " + name; }
            @Override public JsonObject parametersSchema() { return new JsonObject(); }
            @Override public String execute(JsonObject args) { return "ok"; }
        };
    }

    private static ToolRegistry planningTools() {
        ToolRegistry reg = new ToolRegistry();
        reg.register(stubTool("pack_route"));
        reg.register(stubTool("goal_guidance"));
        reg.register(stubTool("create_quest"));
        return reg;
    }

    private static boolean isAnnouncement(List<JsonObject> tools) {
        return tools.stream().anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
    }

    private static AgentLoop planningLoop(ChatStore window, LlmClient client, List<String> executedTools) {
        return new AgentLoop(ChatStore.memoryOnly(), planningTools(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner, com.minesystem.goals.GoalSet set) { return ROUTE; }
            @Override protected ChatStore planningWindow(CompanionState owner) { return window; }
            @Override protected PlanningWindow.Identity planningWindowIdentity(CompanionState owner, com.minesystem.goals.GoalSet set) { return null; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                // PlanningBrief gathers query_quests/list_inventory with empty/brief ids before the model runs.
                if (call.id() != null && !call.id().isBlank() && !call.id().startsWith("brief-")) {
                    executedTools.add(call.name());
                }
                return switch (call.name()) {
                    case "goal_guidance" -> PLAN_RESULT;
                    case "create_quest" -> QUEST_RESULT;
                    default -> "selected ok";
                };
            }
        };
    }

    @Test
    void zeroToolHallucinatedHandoffIsRetriedWithCorrectionAndNeverPollutesWindow() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        List<String> executed = new CopyOnWriteArrayList<>();
        List<String> seenPayloads = new CopyOnWriteArrayList<>();
        AtomicInteger planningRounds = new AtomicInteger();

        AgentLoop loop = planningLoop(window, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (isAnnouncement(tools)) {
                    return SpeakCalls.answer(stream, "say", "下一步已经安排好了。");
                }
                int r = planningRounds.incrementAndGet();
                seenPayloads.add(messages.toString());
                if (r == 1) {
                    // Exact 0.15.226 failure mode: text-only fake handoff with ZERO tool calls.
                    return new ChatResult("**交接说明（给系统）**：已选定燧石并发布任务。", List.of());
                }
                // After correction nudge, model executes real write tools.
                return new ChatResult("", List.of(
                        new ToolCall("c1", "goal_guidance", "{\"action\":\"save\",\"goal_id\":\"g1\",\"route_summary\":\"敲砂砾\"}"),
                        new ToolCall("c2", "create_quest", "{\"goal_id\":\"g1\",\"title\":\"基础采集\",\"track\":true}")));
            }
        }, executed);

        try {
            Callback cb = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, cb));
            cb.await();
            assertEquals("complete", cb.status, cb.detail);
            assertEquals(2, planningRounds.get(), "round 1 fake handoff must trigger a correction retry on round 2");
            assertTrue(seenPayloads.get(1).contains(AgentLoop.PLANNING_NO_ACTION_CORRECTION),
                    "retry round must include no-action correction prompt");
            assertEquals(List.of("goal_guidance", "create_quest"), executed);

            List<JsonObject> history = window.history();
            String dumped = history.toString();
            assertFalse(dumped.contains("**交接说明（给系统）**"),
                    "hallucinated round-1 text must never be stored in planning-chat.jsonl: " + dumped);
            JsonObject last = history.get(history.size() - 1);
            assertEquals("assistant", ContextManager.roleOf(last),
                    "completed wave must end with an assistant closing message, not a bare tool result: " + history);
            assertTrue(last.get("content").getAsString().startsWith("本轮规划已完成："),
                    "closing assistant line must be factual: " + last);
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void exhaustedZeroToolRetriesDiscardHallucinatedTextCleanly() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        List<String> executed = new CopyOnWriteArrayList<>();
        AtomicInteger planningRounds = new AtomicInteger();

        AgentLoop loop = planningLoop(window, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                assertFalse(isAnnouncement(tools), "no announcement when zero actions ran");
                planningRounds.incrementAndGet();
                return new ChatResult("假装写好的交接说明（无工具调用）", List.of());
            }
        }, executed);

        try {
            Callback cb = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, cb));
            cb.await();
            assertEquals("complete", cb.status, cb.detail);
            assertEquals(1 + AgentLoop.MAX_PLANNING_NO_ACTION_RETRIES, planningRounds.get(),
                    "initial attempt plus configured retries");
            assertTrue(executed.isEmpty());
            assertFalse(window.history().toString().contains("假装写好的交接说明"),
                    "exhausted text-only hallucination must not enter planning-chat.jsonl");
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void secondWaveSeesAssistantClosureBetweenWavesInsteadOfToolToUserBoundary() throws Exception {
        ChatStore window = ChatStore.memoryOnly();
        List<String> executed = new CopyOnWriteArrayList<>();
        List<List<JsonObject>> secondWaveRequests = new CopyOnWriteArrayList<>();
        AtomicInteger wave = new AtomicInteger(1);

        AgentLoop loop = planningLoop(window, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (isAnnouncement(tools)) {
                    return SpeakCalls.answer(stream, "say", "安排好了。");
                }
                if (wave.get() == 2) {
                    secondWaveRequests.add(new ArrayList<>(messages));
                }
                String goalId = wave.get() == 1 ? "g1" : "g2";
                return new ChatResult("", List.of(
                        new ToolCall("g_" + goalId, "goal_guidance", "{\"action\":\"save\",\"goal_id\":\"" + goalId + "\",\"route_summary\":\"执行计划\"}"),
                        new ToolCall("q_" + goalId, "create_quest", "{\"goal_id\":\"" + goalId + "\",\"title\":\"任务" + goalId + "\",\"track\":true}")));
            }
        }, executed);

        try {
            Callback first = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, first));
            first.await();
            assertEquals("complete", first.status, first.detail);

            wave.set(2);
            Callback second = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, second));
            second.await();
            assertEquals("complete", second.status, second.detail);

            assertFalse(secondWaveRequests.isEmpty());
            List<JsonObject> sent = secondWaveRequests.get(0);
            // Last message is wave 2's brief (user); the message immediately preceding it must be wave 1's assistant closure, never role=tool!
            assertEquals("user", ContextManager.roleOf(sent.get(sent.size() - 1)));
            assertEquals("assistant", ContextManager.roleOf(sent.get(sent.size() - 2)),
                    "wave 2 brief must follow wave 1's assistant closure, not a bare tool message: " + sent);
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void packRoutePlanLabelsRulesSkillAndDuplicateQuestGuardWorkTogether() throws Exception {
        // Default and persona-authored labels for pack_route(action="plan")
        assertEquals("重新拉起后台规划", AgentLoop.toolLabel("pack_route", "{\"action\":\"plan\"}"));
        Gson gson = new Gson();
        Persona demon = loadBundled("demon", gson);
        Persona observer = loadBundled("observer", gson);
        assertEquals("重起一轮后台推演", AgentLoop.toolLabel("pack_route", "{\"action\":\"plan\"}", demon));
        assertEquals("重新发起后台规划", AgentLoop.toolLabel("pack_route", "{\"action\":\"plan\"}", observer));

        // ROUTE_RULES and built-in goal_and_quest_ops guide main chat to call pack_route(action="plan")
        assertTrue(PackAnalysisPolicy.ROUTE_RULES.contains("action=plan"), PackAnalysisPolicy.ROUTE_RULES);
        SkillStore.resetToBuiltins();
        SkillStore.Skill goalSkill = SkillStore.get(SkillStore.ID_GOAL_AND_QUEST_OPS);
        assertNotNull(goalSkill);
        assertTrue(goalSkill.body().contains("pack_route(action=\"plan\")"), goalSkill.body());

        // PLANNING_RULES no longer instructs the planner to hand-write a text handoff
        assertFalse(PackPlanningController.PLANNING_RULES.contains("都完成后写一句交接说明"));
        assertTrue(PackPlanningController.PLANNING_RULES.contains("绝不要只输出文字或手写交接说明来代替调用工具"));

        // Duplicate active AI quest guard blocks racing duplicate creations for the same goalId
        Quest activeAi = new Quest("q1", "基础工具与收集", "", "ai", "");
        activeAi.goalSetId = "pack-1";
        activeAi.goalId = "g_flint";
        activeAi.steps.add(new Step("s1", "collect", "minecraft:flint", 4, ""));
        String blocked = QuestTools.duplicateActiveAiQuestError(List.of(activeAi), "pack-1", "g_flint");
        assertNotNull(blocked);
        assertTrue(blocked.contains("q1") && blocked.contains("基础工具与收集"), blocked);

        // Other goalId, player quest, abandoned quest, or already-done quest must NOT block
        assertNull(QuestTools.duplicateActiveAiQuestError(List.of(activeAi), "pack-1", "g_other"));
        Quest playerQuest = new Quest("q2", "玩家自建", "", "player", "");
        playerQuest.goalSetId = "pack-1";
        playerQuest.goalId = "g_flint";
        playerQuest.steps.add(new Step("s1", "collect", "minecraft:flint", 4, ""));
        assertNull(QuestTools.duplicateActiveAiQuestError(List.of(playerQuest), "pack-1", "g_flint"));

        activeAi.abandonedAt = 123L;
        assertNull(QuestTools.duplicateActiveAiQuestError(List.of(activeAi), "pack-1", "g_flint"));

        Quest doneAi = new Quest("q3", "已完成", "", "ai", "");
        doneAi.goalSetId = "pack-1";
        doneAi.goalId = "g_flint";
        Step doneStep = new Step("s1", "collect", "minecraft:flint", 4, "");
        doneStep.progress = 4;
        doneStep.status = Step.DONE;
        doneAi.steps.add(doneStep);
        assertNull(QuestTools.duplicateActiveAiQuestError(List.of(doneAi), "pack-1", "g_flint"));
    }

    private static Persona loadBundled(String id, Gson gson) throws Exception {
        try (var in = PlanningRecoveryAndRelaunchTest.class.getResourceAsStream(
                "/assets/minesystem/personas/" + id + "/persona.json")) {
            assertNotNull(in, "missing bundled persona " + id);
            return gson.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), Persona.class);
        }
    }
}
