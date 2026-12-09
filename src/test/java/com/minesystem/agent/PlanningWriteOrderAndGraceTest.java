package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackPlanningController;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 0.15.172 Slice 2: anti-trivial stage-quest & 5-point pre-planning rules,
 * same-round planning write execution order independence, and 2-second FTB unlock sync grace.
 */
class PlanningWriteOrderAndGraceTest {
    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        String status;
        String detail;

        @Override public void onChunk(String delta) {}
        @Override public void onComplete(String text) { status = "complete"; done.countDown(); }
        @Override public void onError(String error) { status = "error"; detail = error; done.countDown(); }
        @Override public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }

        void await() throws Exception {
            assertTrue(done.await(15, TimeUnit.SECONDS));
        }
    }

    private static JsonObject generalTool(String name, String description) {
        JsonObject function = new JsonObject();
        function.addProperty("name", name);
        function.addProperty("description", description);
        function.add("parameters", new JsonObject());
        JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        tool.add("function", function);
        return tool;
    }

    private static BaseGoal goal(String id, String... requires) {
        BaseGoal g = new BaseGoal();
        g.id = id;
        g.title = id;
        g.requires.addAll(List.of(requires));
        return g;
    }

    @Test
    void planningRulesEnforceAntiTrivialStageQuestsFivePointPrePlanningAndKeepExistingContracts() {
        String rules = PackPlanningController.PLANNING_RULES;

        // Existing contracts from PlanningCharterTest, PlanningContinuationTest, PlanningTaskPolicyTest
        assertFalse(rules.contains("玩家"), "model-facing text must say 用户");
        assertFalse(rules.contains("最多 3 次"), "lookups are not capped");
        assertTrue(rules.contains("规划助手"));
        assertTrue(rules.contains("不能更换"));
        assertTrue(rules.contains("ftb_task"));
        assertTrue(rules.contains("一、认章节"));
        assertTrue(rules.contains("二、按解锁状况确定下一步"));
        assertTrue(rules.contains("三、弄清楚怎么完成"));
        assertTrue(rules.contains("四、写计划和任务"));
        assertTrue(rules.contains("一小段"));
        assertTrue(rules.contains("item_info"));
        assertTrue(rules.contains("make_card"));
        assertTrue(rules.contains("600 字以内"));
        assertTrue(rules.contains("每个勾选节点"));
        assertTrue(rules.contains("自己单独的 ftb_task 步骤"));
        assertTrue(rules.contains("不要把勾选折进别的步骤的说明里"));
        assertTrue(rules.contains("每个都要有自己的 ftb_task 步骤"));
        assertTrue(rules.contains("纯文字、不在这次规划链上的说明页不是目标"));
        assertTrue(rules.contains("没法检测的事不写成步骤"));
        assertTrue(rules.contains("consume"));
        assertTrue(rules.contains("只依据工具的真实回执"));

        int deliverablesIdx = rules.indexOf("## 你要交付的");
        int continuationIdx = rules.indexOf("## 接着上一段时");
        int stepFourIdx = rules.indexOf("### 四、写计划和任务");
        assertTrue(deliverablesIdx >= 0 && continuationIdx > deliverablesIdx && stepFourIdx > continuationIdx,
                "## 接着上一段时 must stay after ## 你要交付的 and before ### 四、写计划和任务");
        String continuationSection = rules.substring(continuationIdx);
        assertFalse(continuationSection.contains("玩家"));
        assertTrue(continuationSection.contains("【上一段（已完成）】")
                && continuationSection.contains("完成后")
                && continuationSection.contains("解锁路径")
                && continuationSection.contains("pack_route")
                && continuationSection.contains("find_recipes")
                && continuationSection.contains("create_quest")
                && continuationSection.contains("只查还缺的"));

        // New 0.15.172 Slice 2 requirements
        assertTrue(rules.contains("【首轮路线导航】"), "rules must reference 【首轮路线导航】");
        assertTrue(rules.contains("1 个零碎小节点 = 1 个单独任务"), "rules must forbid 1-node-1-quest");
        assertTrue(rules.contains("2～4 个连续小节点合并打包"), "rules must require merging 2-4 consecutive minor nodes");
        assertTrue(rules.contains("原版基础常识"), "QUEST_STEP_RULES must forbid trivial vanilla intermediate steps");
        assertTrue(rules.contains("2～6 个关键步骤"), "QUEST_STEP_RULES must recommend 2-6 key steps");
        assertTrue(rules.contains("最多 5 个阶段点") && rules.contains("最多 4 个"),
                "Step 4 must instruct pre-planning up to 5 stage points (1 current + up to 4 next_goals)");

        List<JsonObject> offered = PackPlanningController.modelTools(List.of(
                generalTool("goal_guidance", "action=read returns the workflow")));
        assertEquals(1, offered.size());
        String guidanceSchema = offered.get(0).toString();
        assertTrue(guidanceSchema.contains("\"enum\":[\"save\"]"), guidanceSchema);
        assertTrue(guidanceSchema.contains("600 字以内") && !guidanceSchema.contains("3000"), guidanceSchema);
        assertTrue(guidanceSchema.contains("1～4 个后续阶段目标，连同当前阶段共最多 5 个连续目标点"), guidanceSchema);

        assertTrue(AgentLoop.PLANNING_WRAP_UP.contains("1～4 个后续阶段目标")
                && AgentLoop.PLANNING_WRAP_UP.contains("最多 5 个连续目标点"));
    }

    @Test
    void reverseOrderPlanningCallsExecuteInCanonicalOrderWhilePreservingWireResultOrder() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        List<String> executedOrder = new CopyOnWriteArrayList<>();
        List<JsonObject> round2Messages = new CopyOnWriteArrayList<>();
        AtomicInteger roundCounter = new AtomicInteger();

        AgentLoop loop = new AgentLoop(store, new ToolRegistry(), new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                int round = roundCounter.incrementAndGet();
                if (round == 1) {
                    executedOrder.clear();
                    return new ChatResult("", List.of(
                            new ToolCall("call-track", "track_quest", "{\"quest_id\":\"q1\"}"),
                            new ToolCall("call-quest", "create_quest", "{\"goal_id\":\"g1\",\"title\":\"Stage 1\",\"steps\":[{\"type\":\"collect\",\"target\":\"minecraft:flint\",\"amount\":4}]}"),
                            new ToolCall("call-guidance", "goal_guidance", "{\"action\":\"save\",\"goal_id\":\"g1\",\"route_summary\":\"Plan\"}"),
                            new ToolCall("call-route", "pack_route", "{\"action\":\"select\",\"goal_id\":\"g1\"}"),
                            new ToolCall("call-info", "item_info", "{\"item\":\"minecraft:flint\"}")
                    ));
                }
                round2Messages.addAll(messages);
                return new ChatResult("已完成首段规划。", List.of());
            }
        }) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return "Synthetic"; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner, GoalSet set) { return "SYNTHETIC ROUTE"; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                executedOrder.add(call.name());
                return "ok:" + call.name();
            }
        };

        Callback cb = new Callback();
        assertTrue(loop.sendPackPlanning(() -> true, cb));
        cb.await();
        assertEquals("complete", cb.status);

        // Execution order: reads/lookups (0) -> pack_route (1) -> goal_guidance (2) -> create_quest (3) -> track_quest (4)
        assertEquals(List.of("item_info", "pack_route", "goal_guidance", "create_quest", "track_quest"), executedOrder);

        // Verify conversation history sent to round 2 preserves original assistant.tool_calls[i] <-> tool[i] order
        JsonObject assistantRow = round2Messages.stream()
                .filter(m -> "assistant".equals(m.get("role").getAsString()) && m.has("tool_calls"))
                .findFirst().orElseThrow();
        JsonArray toolCalls = assistantRow.getAsJsonArray("tool_calls");
        List<String> assistantCallIds = new ArrayList<>();
        for (var el : toolCalls) {
            assistantCallIds.add(el.getAsJsonObject().get("id").getAsString());
        }
        assertEquals(List.of("call-track", "call-quest", "call-guidance", "call-route", "call-info"), assistantCallIds);

        List<String> toolResultIds = round2Messages.stream()
                .filter(m -> "tool".equals(m.get("role").getAsString()))
                .map(m -> m.get("tool_call_id").getAsString())
                .toList();
        assertEquals(assistantCallIds, toolResultIds,
                "tool result rows must match assistant.tool_calls order 1-for-1");
    }

    @Test
    void queuedUnlockGraceWaitsUpToTwoSecondsAndClearsImmediatelyOnUnlock() {
        GoalSet set = new GoalSet();
        set.id = "grace-pack";
        set.nodes.addAll(List.of(goal("g1"), goal("g2", "g1")));

        GoalProgress progress = new GoalProgress(set.id);
        // g1 is not yet completed, so g2 is still locked
        progress.replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("unknown-id", "skip", "Skip", "", "", true, List.of()),
                new GoalProgress.PlannedSegment("g2", "Stage 2", "Stage 2", "", "", true, List.of())
        ));

        long t0 = 10_000L;
        assertTrue(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0),
                "should wait when queued goal g2 is not yet unlocked");
        assertTrue(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0 + 500L),
                "should still wait at 500ms");
        assertTrue(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0 + 1999L),
                "should still wait at 1999ms");

        // Case A: 2000ms elapses while g2 is still genuinely blocked -> stop waiting
        assertFalse(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0 + 2000L),
                "should stop waiting once >= 2000ms elapses");
        assertEquals(2, progress.plannedQueueSnapshot().size(),
                "shouldWaitForQueuedUnlock must not mutate plannedQueue");

        // Case B: Reset with a fresh goal g3, then unlock it mid-window -> immediately returns false
        set.nodes.add(goal("g3", "g2"));
        progress.replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("g3", "Stage 3", "Stage 3", "", "", true, List.of())
        ));
        assertTrue(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0 + 3000L));
        progress.completed.add("g1");
        progress.completed.add("g2");
        assertFalse(PackPlanningController.shouldWaitForQueuedUnlock(set, progress, t0 + 3100L),
                "must immediately return false as soon as the queued goal unlocks");
    }
}
