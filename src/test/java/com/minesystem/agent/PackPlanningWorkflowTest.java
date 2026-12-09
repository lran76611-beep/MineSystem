package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PackPlanningWorkflowTest {
    private static class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1); String status; String detail;
        public void onChunk(String delta) {}
        public void onComplete(String text) { status = "complete"; done.countDown(); }
        public void onError(String error) { status = "error"; detail = error; done.countDown(); }
        public void onCancelled(String partial) { status = "cancelled"; done.countDown(); }
        void await() throws Exception { assertTrue(done.await(15, TimeUnit.SECONDS)); }
    }
    private static final List<String> SCHEMA_ORDER = List.of("item_info", "list_items", "pack_info", "list_inventory",
            "make_card", "show_card", "find_cards", "find_recipes", "wiki_query", "mcmod_query",
            "query_goals", "goal_guidance", "pack_route", "confirm_goal", "claim_goal_reward",
            "query_affinity", "adjust_affinity", "pin_message", "list_pinned", "create_quest", "query_quests",
            "update_quest", "complete_step", "claim_rewards", "abandon_quest", "delete_quest", "track_quest",
            SpeakTool.NAME);
    /** What the lean planning request is offered (PackPlanningController.MODEL_TOOLS), in registry order. */
    private static final List<String> PLANNING_TOOLS = List.of("make_card", "show_card", "find_cards", "find_recipes",
            "wiki_query", "mcmod_query", "query_goals", "goal_guidance", "pack_route", "create_quest", "query_quests",
            "track_quest", "item_info", "list_items").stream()
            .sorted(java.util.Comparator.comparingInt(SCHEMA_ORDER::indexOf)).toList();
    private static final String ROUTE = "SYNTHETIC SAVED ROUTE";

    private static ToolRegistry registry() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.minesystem.knowledge.ItemInfoTool());
        registry.register(new com.minesystem.knowledge.ItemListTool());
        registry.register(new com.minesystem.knowledge.EnvironmentTool());
        registry.register(new com.minesystem.knowledge.InventoryTool());
        registry.register(new com.minesystem.knowledge.Cards.Make());
        registry.register(new com.minesystem.knowledge.Cards.Show());
        registry.register(new com.minesystem.knowledge.Cards.Find());
        registry.register(new com.minesystem.knowledge.RecipeTool());
        registry.register(new com.minesystem.knowledge.WikiTool());
        registry.register(new com.minesystem.knowledge.McModTool());
        registry.register(new com.minesystem.goals.GoalTools.Query());
        registry.register(new com.minesystem.goals.GoalGuidanceSkill());
        registry.register(new com.minesystem.goals.PackRouteTool());
        registry.register(new com.minesystem.goals.GoalTools.Confirm());
        registry.register(new com.minesystem.goals.GoalTools.ClaimReward());
        registry.register(new com.minesystem.affinity.AffinityTools.Query());
        registry.register(new com.minesystem.affinity.AffinityTools.Adjust());
        registry.register(new com.minesystem.chat.ChatTools.PinMessage());
        registry.register(new com.minesystem.chat.ChatTools.ListPinned());
        com.minesystem.tasks.QuestTools.registerTools(registry);
        return registry;
    }

    private static List<String> toolNames(List<JsonObject> tools) {
        return tools.stream().map(tool -> tool.getAsJsonObject("function").get("name").getAsString()).toList();
    }

    private static AgentLoop fixture(ChatStore store, LlmClient client, List<String> calls) {
        return fixture(store, client, calls, new java.util.concurrent.CopyOnWriteArrayList<>(),
                new java.util.concurrent.CopyOnWriteArrayList<>());
    }

    private static AgentLoop fixture(ChatStore store, LlmClient client, List<String> calls, List<String> workerThreads) {
        return fixture(store, client, calls, workerThreads, new java.util.concurrent.CopyOnWriteArrayList<>());
    }

    private static AgentLoop fixture(ChatStore store, LlmClient client, List<String> calls,
                                     List<String> workerThreads, List<JsonObject> arguments) {
        return fixture(store, client, calls, workerThreads, arguments, ROUTE);
    }

    private static AgentLoop fixture(ChatStore store, LlmClient client, List<String> calls,
                                     List<String> workerThreads, List<JsonObject> arguments, String route) {
        return new AgentLoop(store, registry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected com.minesystem.state.CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return "Synthetic environment"; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(com.minesystem.state.CompanionState owner,
                                                          com.minesystem.goals.GoalSet set) { return route; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                calls.add(call.name()); workerThreads.add(Thread.currentThread().getName()); arguments.add(args.deepCopy());
                if ("create_quest".equals(call.name()))
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created") + "\nTask A";
                if ("track_quest".equals(call.name()))
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.tracked", "task-1");
                if ("pack_route".equals(call.name()))
                    return "Selected unlocked goal goal-a.\nplanning_selection=selected; goal_id=goal-a";
                if ("goal_guidance".equals(call.name()))
                    return "路线摘要已保存。请检查已有任务，再按路线发布可验证的小步骤；不要重复发布。";
                if ("make_card".equals(call.name()))
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.card.created", "card-1", "铁器入门", "知识");
                return "query_quests".equals(call.name()) ? "id=task-1\ntask_token=123:7" : "Synthetic confirmed result";
            }
        };
    }

    private static boolean announcement(List<JsonObject> tools) {
        return toolNames(tools).contains(SpeakTool.NAME);
    }


    @Test void planningReadsTheBriefInCodeRunsLeanAndSheAnnouncesWhatWasActuallyDone() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); List<String> executed = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<String> workers = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<JsonObject> executedArguments = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicInteger planningRounds = new AtomicInteger();
        List<String> announcements = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<String> sequence = List.of("pack_route", "goal_guidance", "make_card", "create_quest", "track_quest");
        AgentLoop loop = fixture(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                String payload = messages.toString();
                if (announcement(tools)) {
                    announcements.add(payload);
                    return SpeakCalls.answer(stream, "say", "去把铁锭熔出来吧。");
                }
                // The planning request: its own rules and the saved route, the brief, no persona or chat.
                assertEquals(PLANNING_TOOLS, toolNames(tools));
                assertTrue(payload.contains("规划助手") && payload.contains(ROUTE), payload);
                assertTrue(payload.contains(com.minesystem.goals.PlanningBrief.HEADER), payload);
                assertFalse(payload.contains("Synthetic environment"), "no turn context in planning");
                int r = planningRounds.getAndIncrement();
                if (r == sequence.size()) return new ChatResult("选了目标，发布并追踪了首个任务。", List.of());
                String name = sequence.get(r);
                JsonObject args = new JsonObject();
                switch (name) {
                    case "pack_route" -> { args.addProperty("action", "select"); args.addProperty("goal_id", "goal-a"); }
                    case "goal_guidance" -> { args.addProperty("action", "save"); args.addProperty("goal_id", "goal-a"); }
                    case "make_card" -> args.addProperty("title", "铁器入门");
                    case "create_quest" -> { args.addProperty("goal_id", "goal-a"); args.addProperty("title", "Task A"); }
                    case "track_quest" -> { args.addProperty("id", "task-1"); args.addProperty("task_token", "created:1"); }
                    default -> { }
                }
                return new ChatResult("", List.of(new ToolCall("call-" + r, name, args.toString())));
            }
        }, executed, workers, executedArguments);
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); cb.await();
            assertEquals("complete", cb.status);
            // The brief's reads ran in code before the request, then the model's own calls.
            // Without a current goal or a goal set the brief has no chapters to show and suggests no goal.
            assertEquals(List.of("query_quests", "list_inventory"), executed.subList(0, 2));
            // Planning ends once the plan is saved and the task published; the model's later track_quest is not asked for.
            assertEquals(sequence.subList(0, 4), executed.subList(2, executed.size()));
            assertTrue(workers.stream().allMatch("Aisys-PackPlanning"::equals), "planning runs on its background worker: " + workers);
            assertEquals(1, announcements.size(), "one turn of hers after the plan");
            String said = announcements.get(0);
            assertTrue(said.contains("本地保存了任务「Task A」（服务端尚未确认）")
                    && said.contains("写了知识卡「铁器入门」") && said.contains("保存了这个目标的执行计划"), said);
            assertFalse(said.contains("发布了任务") || said.contains("选了目标，发布"), said);
            // The conversation keeps her line, not the planning's tool traffic or its handoff note.
            String history = store.history().toString();
            assertTrue(history.contains("去把铁锭熔出来吧"), history);
            assertFalse(history.contains("create_quest") || history.contains("选了目标，发布"), history);
            // What the planning did is kept as its receipt row, apart from her line.
            assertTrue(store.history().stream().anyMatch(m -> com.minesystem.chat.ChatStore.isPlanningReceipt(m)
                    && m.get("content").getAsString().contains("创建了任务「Task A」")
                    && m.get("content").getAsString().contains("写了知识卡「铁器入门」")), history);
        } finally { loop.shutdown(); }

    }
    @Test void automaticPlanningAddsWrapUpAtRoundTwentyAndNeverSendsRequestThirtyOne() throws Exception {
        AtomicInteger planningRequests = new AtomicInteger();
        List<String> payloads = new java.util.concurrent.CopyOnWriteArrayList<>();
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                assertFalse(announcement(tools), "a failed planner must not start an announcement turn");
                int round = planningRequests.incrementAndGet();
                payloads.add(messages.toString());
                return new ChatResult("", List.of(new ToolCall("budget-" + round, "query_goals", "{}")));
            }
        };
        AgentLoop loop = fixture(ChatStore.memoryOnly(), client, new java.util.concurrent.CopyOnWriteArrayList<>());
        try {
            Callback callback = new Callback();
            assertTrue(loop.sendPackPlanning(() -> true, callback)); callback.await();
            assertEquals("error", callback.status);
            assertEquals(AgentLoop.PLANNING_ROUNDS_EXHAUSTED, callback.detail);
            assertEquals(30, planningRequests.get(), "the 31st request must be rejected at the production request boundary");
            assertEquals(30, payloads.size());
            for (int round = 1; round <= payloads.size(); round++) {
                boolean wrapUp = payloads.get(round - 1).contains(AgentLoop.PLANNING_WRAP_UP);
                assertEquals(round >= 20, wrapUp, "wrap-up prompt at model round " + round);
            }
        } finally { loop.shutdown(); }
    }

    @Test void repeatedNoResultLookupStopsRunawayPlanningInsteadOfAskingTheModelAgain() throws Exception {
        AtomicInteger rounds = new AtomicInteger(), executions = new AtomicInteger();
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                int round = rounds.incrementAndGet();
                if (round <= 3) {
                    JsonObject args = new JsonObject();
                    args.addProperty("query", round == 2 ? " missing   page " : "missing page");
                    return new ChatResult("", List.of(new ToolCall("lookup-" + round, "wiki_query", args.toString())));
                }
                return new ChatResult("I found no verified page.", List.of());
            }
        };
        AgentLoop loop = new AgentLoop(ChatStore.memoryOnly(), registry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected com.minesystem.state.CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return "Synthetic environment"; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(com.minesystem.state.CompanionState owner,
                                                          com.minesystem.goals.GoalSet set) { return ROUTE; }
            @Override protected String executePackPlanningTool(LlmClient.ToolCall call, JsonObject args) {
                if ("wiki_query".equals(call.name())) executions.incrementAndGet();
                return "No wiki page found for this topic.";
            }
        };
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); cb.await();
            assertEquals("error", cb.status); assertTrue(cb.detail.contains("已停止"));
            assertTrue(cb.detail.contains("没有确认")); assertEquals(3, rounds.get());
            assertEquals(1, executions.get(), "canonical repeat must not execute the encyclopedia supplier again");
        } finally { loop.shutdown(); }
    }
    @Test void withoutASavedRouteSheOnlySaysTheRouteIsBeingWorkedOutAndOrdinaryTurnsKeepTheirFlags() throws Exception {
        ChatStore store = ChatStore.memoryOnly(); List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>(); AtomicInteger rounds = new AtomicInteger();
        AgentLoop loop = fixture(store, new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                rounds.incrementAndGet();
                assertTrue(announcement(tools), "no planning request without a route");
                if (messages.toString().contains("合成测试消息")) {
                    assertTrue(messages.toString().contains("analysis_running=false"));
                    return SpeakCalls.answer(stream, "reply", "收到。");
                }
                assertTrue(messages.toString().contains(com.minesystem.goals.PackPlanningController.WAITING_OBSERVATION));
                return SpeakCalls.answer(stream, "say", "路线还在整理，你先忙别的。");
            }
        }, calls, new java.util.concurrent.CopyOnWriteArrayList<>(), new java.util.concurrent.CopyOnWriteArrayList<>(), "");
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(() -> true, cb)); cb.await();
            assertEquals("complete", cb.status); assertTrue(calls.isEmpty(), "nothing was read or run");
            waitIdle(loop);
            Callback ordinary = new Callback(); loop.sendUserMessage("合成测试消息", ordinary); ordinary.await();
            assertEquals(0, store.history().stream().filter(ChatStore::isSituation).count(),
                    "the environment flags ride on the request-only turn context, not on stored situations");
        } finally { loop.shutdown(); }
    }
    @Test void ordinaryProactiveAndDangerousPlanningToolsRemainForbidden() throws Exception {
        for (boolean planning : List.of(false, true)) {
            AtomicInteger rounds = new AtomicInteger(); List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
            AgentLoop loop = fixture(ChatStore.memoryOnly(), new LlmClient() {
                @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                    if (rounds.incrementAndGet() == 1) return new ChatResult("", List.of(new ToolCall("forbidden", planning ? "claim_rewards" : "query_goals", "{}")));
                    assertTrue(messages.toString().contains("禁止完成"));
                    return new ChatResult("没有执行越权操作。", List.of());
                }
            }, calls);
            try {
                Callback cb = new Callback();
                if (planning) assertTrue(loop.sendPackPlanning(() -> true, cb)); else loop.sendProactive("synthetic", "synthetic", cb);
                cb.await(); assertEquals(planning ? "complete" : "error", cb.status);
                assertFalse(calls.contains("claim_rewards") || calls.contains("query_goals") && !planning, String.valueOf(calls));
            } finally { loop.shutdown(); }
        }
    }
    @Test void busySubmissionIsNotQueuedAndStaleBindingCannotExecuteTools() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1); AtomicBoolean current = new AtomicBoolean(true); List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        AgentLoop loop = fixture(ChatStore.memoryOnly(), new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                entered.countDown(); try { assertTrue(release.await(15, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new AssertionError(e); }
                return new ChatResult("", List.of(new ToolCall("stale", "create_quest", "{}")));
            }
        }, calls);
        try {
            Callback cb = new Callback(); assertTrue(loop.sendPackPlanning(current::get, cb)); assertTrue(entered.await(15, TimeUnit.SECONDS));
            assertFalse(loop.sendPackPlanning(() -> true, new Callback()));
            current.set(false); release.countDown(); cb.await(); assertEquals("cancelled", cb.status);
            assertFalse(calls.contains("create_quest"), "a stale binding runs nothing the model asked for: " + calls);
        } finally { release.countDown(); loop.shutdown(); }
    }
    private static void waitIdle(AgentLoop loop) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (loop.isBusy() && System.nanoTime() < end) Thread.sleep(5);
        assertFalse(loop.isBusy());
    }
}
