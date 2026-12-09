package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.PlanningOutcome;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Automatic planning ends when its work is done and steps aside for the user (docs/HANDOFF_PLANNING_YIELD.md). */
class PlanningYieldTest {
    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status;
        public void onChunk(String delta) { }
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(15, TimeUnit.SECONDS)); }
    }

    private static AgentLoop fixture(LlmClient client, List<String> executed) {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.minesystem.goals.GoalTools.Query());
        registry.register(new com.minesystem.goals.GoalGuidanceSkill());
        registry.register(new com.minesystem.goals.PackRouteTool());
        com.minesystem.tasks.QuestTools.registerTools(registry);
        return new AgentLoop(ChatStore.memoryOnly(), registry, client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected com.minesystem.state.CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(com.minesystem.state.CompanionState owner,
                                                          com.minesystem.goals.GoalSet set) { return "SYNTHETIC ROUTE"; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                if (!call.id().startsWith("brief-")) executed.add(call.name());
                if ("create_quest".equals(call.name()))
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created") + "\nTask A";
                if ("goal_guidance".equals(call.name())) return "路线摘要已保存。请检查已有任务。";
                return "Synthetic result for " + call.name();
            }
        };
    }

    private static boolean announcement(List<JsonObject> tools) {
        return tools.stream().anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
    }

    private static LlmClient.ChatResult call(String id, String name) {
        JsonObject args = new JsonObject();
        if ("goal_guidance".equals(name)) { args.addProperty("action", "save"); args.addProperty("goal_id", "goal-a"); }
        if ("create_quest".equals(name)) { args.addProperty("goal_id", "goal-a"); args.addProperty("title", "Task A"); }
        return new LlmClient.ChatResult("", List.of(new LlmClient.ToolCall(id, name, args.toString())));
    }

    @Test void planningEndsAsSoonAsThePlanIsSavedAndTheTaskPublished() throws Exception {
        AtomicInteger planningRequests = new AtomicInteger();
        List<String> executed = new CopyOnWriteArrayList<>();
        List<String> announced = new CopyOnWriteArrayList<>();
        AgentLoop loop = fixture(new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (announcement(tools)) { announced.add(messages.toString()); return SpeakCalls.answer(stream, "say", "去做吧。"); }
                return switch (planningRequests.incrementAndGet()) {
                    case 1 -> call("r1", "goal_guidance");
                    case 2 -> call("r2", "create_quest");
                    default -> call("r" + planningRequests.get(), "query_goals");   // the model would go on looking
                };
            }
        }, executed);
        try {
            Callback cb = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, cb));
            cb.await();
            assertEquals("complete", cb.status);
            assertEquals(2, planningRequests.get(), "the turn ends as soon as the task is published");
            assertEquals(List.of("goal_guidance", "create_quest"), executed);
            assertEquals(1, announced.size());
        } finally { loop.shutdown(); }
    }

    @Test void backgroundPlanningDoesNotBlockMainChatAndHandsOffAfterUserReply() throws Exception {
        AtomicInteger planningRequests = new AtomicInteger();
        CountDownLatch inPlanning = new CountDownLatch(1);
        CountDownLatch releasePlanning = new CountDownLatch(1);
        List<String> executed = new CopyOnWriteArrayList<>();
        List<String> replies = new CopyOnWriteArrayList<>();
        AgentLoop[] holder = new AgentLoop[1];
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream)
                    throws Exception {
                String payload = messages.toString();
                if (announcement(tools)) {
                    replies.add(payload);
                    return SpeakCalls.answer(stream, "say", payload.contains("工作台怎么做不出来") ? "先放下原木。" : "下一步发好了。");
                }
                int request = planningRequests.incrementAndGet();
                if (request == 1) {
                    return call("r1", "goal_guidance");
                }
                if (request == 2) {
                    AgentLoop.PlanningActivity activity = holder[0].planningActivity();
                    assertNotNull(activity);
                    assertEquals(2, activity.round());
                    inPlanning.countDown();
                    assertTrue(releasePlanning.await(15, TimeUnit.SECONDS));
                    return call("r2", "create_quest");
                }
                return new ChatResult("完成。", List.of());
            }
        };
        AgentLoop loop = fixture(client, executed);
        holder[0] = loop;
        try {
            Callback planning = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, planning));
            assertTrue(inPlanning.await(15, TimeUnit.SECONDS));
            assertTrue(loop.isPackPlanningBusy(), "background planning reports busy on its own channel");
            assertFalse(loop.isBusy(), "background planning must not block main chat or trigger subtitle WORKING");

            Callback user = new Callback();
            loop.sendUserMessage("工作台怎么做不出来", user);
            user.await();
            assertEquals("complete", user.status, "user message completes immediately while planning runs");
            assertEquals(1, replies.size(), "only the user reply ran while background planning was still working");
            assertTrue(loop.isPackPlanningBusy(), "user message did not cancel background planning");

            releasePlanning.countDown();
            planning.await();
            assertEquals("complete", planning.status, "background planning finishes cleanly without restarting");
            assertNull(loop.planningActivity());
            assertFalse(loop.isPackPlanningBusy());
            assertEquals(List.of("goal_guidance", "create_quest"), executed);
            assertEquals(2, replies.size());
            assertTrue(replies.get(1).contains("保存了这个目标的执行计划") && replies.get(1).contains("Task A"), replies.get(1));
        } finally {
            releasePlanning.countDown();
            loop.shutdown();
        }
    }

    @Test void theInterruptedNoteKeepsTheNewestCallsWithinItsBound() {
        List<PlanningOutcome.Call> calls = new java.util.ArrayList<>();
        for (int i = 0; i < 40; i++) {
            JsonObject args = new JsonObject();
            args.addProperty("query", "item-" + i);
            calls.add(new PlanningOutcome.Call("find_recipes", args, "结果" + i + " " + "x".repeat(800)));
        }
        String note = AgentLoop.interruptedPlanningNote(calls);
        assertTrue(note.length() < 9600, String.valueOf(note.length()));
        assertTrue(note.contains("item-39") && !note.contains("item-0\""), "newest calls are kept");
        assertEquals("", AgentLoop.interruptedPlanningNote(List.of()));
    }

    @Test void workIsDoneOnlyWithASavedPlanAndAPublishedTask() {
        JsonObject save = new JsonObject();
        save.addProperty("action", "save");
        JsonObject quest = new JsonObject();
        quest.addProperty("title", "Task A");
        var plan = new PlanningOutcome.Call("goal_guidance", save, "路线摘要已保存。");
        var task = new PlanningOutcome.Call("create_quest", quest,
                com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created") + "\nTask A");
        assertFalse(PlanningOutcome.from(List.of(plan), null).workDone());
        assertFalse(PlanningOutcome.from(List.of(task), null).workDone());
        assertTrue(PlanningOutcome.from(List.of(plan, task), null).workDone());
    }

    @Test void userMessageDuringTaskPublicationRunsConcurrentlyAndAnnouncementStillDelivers() throws Exception {
        AtomicInteger planningRequests = new AtomicInteger();
        List<String> executed = new CopyOnWriteArrayList<>();
        List<String> announced = new CopyOnWriteArrayList<>();
        AgentLoop[] holder = new AgentLoop[1];
        CountDownLatch userDone = new CountDownLatch(1);
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                if (announcement(tools)) {
                    announced.add(messages.toString());
                    return SpeakCalls.answer(stream, "say", messages.toString().contains("工作台呢") ? "马上。" : "任务发好了。");
                }
                return switch (planningRequests.incrementAndGet()) {
                    case 1 -> call("r1", "goal_guidance");
                    case 2 -> call("r2", "create_quest");
                    default -> call("r" + planningRequests.get(), "query_goals");
                };
            }
        };
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.minesystem.goals.GoalTools.Query());
        registry.register(new com.minesystem.goals.GoalGuidanceSkill());
        registry.register(new com.minesystem.goals.PackRouteTool());
        com.minesystem.tasks.QuestTools.registerTools(registry);
        AgentLoop loop = new AgentLoop(ChatStore.memoryOnly(), registry, client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected com.minesystem.state.CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(com.minesystem.state.CompanionState owner,
                                                          com.minesystem.goals.GoalSet set) { return "SYNTHETIC ROUTE"; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                if (call.id().startsWith("brief-")) return "Synthetic result for " + call.name();
                executed.add(call.name());
                if ("goal_guidance".equals(call.name())) return "路线摘要已保存。请检查已有任务。";
                if ("create_quest".equals(call.name())) {
                    // The user writes while the task is being published in the background: neither cancels the other.
                    holder[0].sendUserMessage("工作台呢", new Callback() {
                        @Override public void onComplete(String text) { userDone.countDown(); }
                    });
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created") + "\nTask A";
                }
                return "Synthetic result for " + call.name();
            }
        };
        holder[0] = loop;
        try {
            Callback first = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, first));
            assertTrue(userDone.await(15, TimeUnit.SECONDS));
            first.await();
            assertEquals("complete", first.status, "background planning finishes and queues its handoff cleanly");
            assertEquals(2, planningRequests.get());
            assertEquals(List.of("goal_guidance", "create_quest"), executed);
            assertTrue(announced.stream().anyMatch(s -> s.contains("Task A")), "she still says what was done");
        } finally { loop.shutdown(); }
    }
}
