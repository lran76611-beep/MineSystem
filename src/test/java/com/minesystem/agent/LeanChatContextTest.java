package com.minesystem.agent;

import com.minesystem.affinity.Affinity;
import com.minesystem.chat.ChatStore;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.persona.Persona;
import com.minesystem.proactive.ProactiveReadyGate;
import com.minesystem.state.CompanionState;
import com.minesystem.world.WorldSnapshot;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class LeanChatContextTest {

    private static final String WORLD_MARKER = "玩家在主世界（X 777 Y 64 Z -888）";
    private static final String ACTIVITY_MARKER = "破坏 深板岩钻石矿石 ×4";
    private static final String JOURNAL_MARKER = "深暗之域首杀";
    private static final String ROUTE_BODY_MARKER = "MACRO_PACK_ROUTE_BODY_MARKER";
    private static final String GOAL_PLAN_MARKER = "当前目标执行计划正文：先挖铁矿再烧铁锭";
    private static final String REWARD_MARKER = "采矿入门（可领奖励）";
    private static final String SHOP_MARKER = "星币：120（可在商店兑换）";
    private static final String AFFINITY_REASON_MARKER = "遵守了约定";
    private static final String STORY_TEXT_MARKER = "那座铁匠铺在冬夜里一直亮着灯。";

    @TempDir
    Path tempDir;

    private CompanionState state;
    private Persona persona;
    private GoalSet set;
    private Object previousGoalCache;

    @BeforeEach
    void setUp() throws Exception {
        WorldSnapshot.reset();
        Field cached = WorldSnapshot.class.getDeclaredField("cached");
        cached.setAccessible(true);
        cached.set(null, "现在是深夜（第 9 天），雷雨\n" + WORLD_MARKER + "\n手持：钻石剑×1");
        Field cachedAt = WorldSnapshot.class.getDeclaredField("cachedAt");
        cachedAt.setAccessible(true);
        cachedAt.setLong(null, System.currentTimeMillis());

        state = CompanionState.load(tempDir.toFile());
        persona = new Persona();
        persona.id = "observer";
        persona.name = "观测者";
        persona.identity = "我是观测者。";
        Persona.Chapter chapter = new Persona.Chapter();
        chapter.id = "ch-secret";
        chapter.title = "旧日炉火";
        chapter.text = STORY_TEXT_MARKER;
        chapter.requires = new LinkedHashMap<>();
        persona.backstory.chapters.add(chapter);
        state.setPersonaId(persona.id);

        set = new GoalSet();
        set.id = "pack-lean-test";
        set.title = "整合包主线";
        set.chapters.add(new GoalSet.Chapter("ch-main", "第一章", 0));
        for (int i = 1; i <= 10; i++) {
            BaseGoal node = new BaseGoal();
            node.id = String.format("goal-node-%02d", i);
            node.title = "测试目标节点 " + i;
            node.chapter = "ch-main";
            set.nodes.add(node);
        }
        GoalProgress progress = new GoalProgress(set.id);
        progress.routeGoalId = "goal-node-01";
        progress.routeSummary = GOAL_PLAN_MARKER;

        Field goalCache = GoalRegistry.class.getDeclaredField("cache");
        goalCache.setAccessible(true);
        previousGoalCache = goalCache.get(null);
        goalCache.set(null, java.util.Map.of(set.id, set));

        state.setGoals(progress);

        String hugeRoute = ROUTE_BODY_MARKER + "\n" + "跨章节宏观路线内容 ".repeat(1750);
        assertTrue(hugeRoute.length() > 17_000);
        var routeStore = PackRouteTool.store(state);
        assertTrue(routeStore.update(routeStore.snapshot().revision(), hugeRoute, PackRouteTool.fingerprint(set), false));

        state.journal().record("first_kill", "监守者", JOURNAL_MARKER);
        state.affinityLog().record(Affinity.TRUST, 4, AFFINITY_REASON_MARKER);
        assertTrue(state.storyProgress().refresh(persona, state.effectiveAffinity()));
    }

    @AfterEach
    void tearDown() throws Exception {
        Field goalCache = GoalRegistry.class.getDeclaredField("cache");
        goalCache.setAccessible(true);
        goalCache.set(null, previousGoalCache);
        WorldSnapshot.reset();
    }

    private static final class Callback implements AgentLoop.AgentCallback {
        final CountDownLatch done = new CountDownLatch(1);
        volatile String status = "";
        volatile String detail = "";

        @Override public void onChunk(String delta) { }
        @Override public void onComplete(String fullText) { status = "complete"; detail = fullText; done.countDown(); }
        @Override public void onError(String error) { status = "error"; detail = error; done.countDown(); }
        @Override public void onCancelled(String partial) { status = "cancelled"; detail = partial; done.countDown(); }

        void await() throws InterruptedException {
            assertTrue(done.await(10, TimeUnit.SECONDS), "turn timed out");
        }
    }

    private AgentLoop createLoop(ChatStore store, LlmClient client, AtomicInteger activityCaptures, AtomicBoolean busyAnalysis) {
        return new AgentLoop(store, new ToolRegistry(), client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState activeCompanionState() { return state; }
            @Override protected CompanionState planningState() { return state; }
            @Override protected CompanionState conversationAffinityState() { return state; }
            @Override protected Persona activePersona(String personaId) { return persona; }
            @Override protected GoalSet activeSituationGoalSet(CompanionState owner) { return set; }
            @Override protected GoalSet planningGoalSet(CompanionState owner) { return set; }
            @Override protected String pendingRewardAndShopLine() {
                return "已完成未领奖任务：\n- " + REWARD_MARKER + "\n" + SHOP_MARKER;
            }
            @Override protected String rawActivityCapture() {
                activityCaptures.incrementAndGet();
                return "## 最近 30 分钟\n- 刚才到现在 · 主世界 · 平原｜(777, 64, -888)\n  " + ACTIVITY_MARKER;
            }
            @Override public boolean isPackAnalysisBusy() {
                return busyAnalysis.get() || super.isPackAnalysisBusy();
            }
        };
    }

    @Test
    void userInitiatedChatOmitsWorldActivityJournalAndFullPackRouteWhileKeepingCues() throws Exception {
        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger activityCaptures = new AtomicInteger();
        List<List<JsonObject>> sentRounds = new ArrayList<>();

        AgentLoop loop = createLoop(store, new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                sentRounds.add(messages.stream().map(JsonObject::deepCopy).toList());
                return SpeakCalls.answer(stream, "chat-1", "[e:idle] 今天确实挺适合歇会儿。");
            }
        }, activityCaptures, new AtomicBoolean(false));

        try {
            Callback cb = new Callback();
            loop.sendUserMessage("今天随便聊聊", cb);
            cb.await();
            assertEquals("complete", cb.status, cb.detail);
            assertEquals(1, sentRounds.size());
            assertEquals(0, activityCaptures.get(), "ordinary user chat must not capture activity timeline");

            List<JsonObject> sent = sentRounds.get(0);
            String system = sent.get(0).get("content").getAsString();
            assertTrue(system.contains("player_status"), "cached system prompt must guide on-demand player_status calls: " + system);
            assertTrue(system.contains("list_inventory"), system);
            assertTrue(system.contains("query_goals"), system);
            assertFalse(system.contains("pack_route"), "system prompt must keep route procedure out");

            String allMessages = sent.toString();
            assertFalse(allMessages.contains(WORLD_MARKER), "WorldSnapshot must not be forced into user chat");
            assertFalse(allMessages.contains("## 现在"), "NOW_HEADER must not appear in user chat");
            assertFalse(allMessages.contains(ACTIVITY_MARKER), "Activity timeline must not be forced into user chat");
            assertFalse(allMessages.contains(JOURNAL_MARKER), "Journal lines must not be forced into user chat");
            assertFalse(allMessages.contains("## 你记下的事"), "Journal section must not appear in user chat");
            assertFalse(allMessages.contains("目标预览"), "8-node unlocked goal preview must not be forced into user chat");
            assertFalse(allMessages.contains("goal-node-02"), "Unlocked goal catalogue must not be forced into user chat");
            assertFalse(allMessages.contains(ROUTE_BODY_MARKER), "17k pack-route summary must not be dumped into user chat");

            assertTrue(allMessages.contains(GOAL_PLAN_MARKER), "Current selected-goal plan must remain in route context");
            assertTrue(allMessages.contains("整包路线分析：已就绪"), "Compact 1-line route status hint must be present: " + allMessages);
            assertTrue(allMessages.contains("pack_route(action="), "Compact route hint should tell model how to read macro route");
            assertTrue(allMessages.contains(REWARD_MARKER), "Unclaimed server-confirmed rewards must remain");
            assertTrue(allMessages.contains(SHOP_MARKER), "Non-zero shop balance must remain");
            assertTrue(allMessages.contains(AFFINITY_REASON_MARKER), "Recent relationship evidence must remain");
            assertTrue(allMessages.contains(STORY_TEXT_MARKER), "Pending story chapter delivery must remain");
            assertTrue(state.storyProgress().isPresented(persona.id, "ch-secret"), "Spoken user turn must still commit pending story");
        } finally {
            waitIdle(loop);
            loop.shutdown();
        }
    }

    @Test
    void unpromptedProactiveTurnStillReceivesSituationalContextWithoutFullPackRouteDump() throws Exception {
        // Mark story already presented so we isolate proactive situational context.
        state.storyProgress().markPresented(persona.id, "ch-secret");
        ProactiveReadyGate.shared().openForSession();

        ChatStore store = ChatStore.memoryOnly();
        AtomicInteger activityCaptures = new AtomicInteger();
        List<List<JsonObject>> sentRounds = new ArrayList<>();

        AgentLoop loop = createLoop(store, new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                sentRounds.add(messages.stream().map(JsonObject::deepCopy).toList());
                return SpeakCalls.answer(stream, "proactive-1", "[e:idle] 雷雨挺大的，注意脚下。");
            }
        }, activityCaptures, new AtomicBoolean(false));

        try {
            Callback cb = new Callback();
            assertTrue(loop.sendProactive("外头正在打雷", "随口提醒一句", false, cb));
            cb.await();
            assertEquals("complete", cb.status, cb.detail);
            assertEquals(1, activityCaptures.get(), "proactive turn cannot call tools, so it captures activity");

            String allMessages = sentRounds.get(0).toString();
            assertTrue(allMessages.contains(WORLD_MARKER), "proactive turn keeps WorldSnapshot");
            assertTrue(allMessages.contains(ACTIVITY_MARKER), "proactive turn keeps activity timeline");
            assertTrue(allMessages.contains(JOURNAL_MARKER), "proactive turn keeps journal lines");
            assertFalse(allMessages.contains(ROUTE_BODY_MARKER), "proactive turn still omits 17k pack-route summary");
        } finally {
            waitIdle(loop);
            loop.shutdown();
        }
    }

    private static void waitIdle(AgentLoop loop) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (loop.isBusy() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
    }

    @Test
    void routeMessageStatesAndToolLabelFollowSpecification() throws Exception {
        AtomicBoolean busy = new AtomicBoolean(false);
        AgentLoop loop = createLoop(ChatStore.memoryOnly(), new LlmClient(), new AtomicInteger(), busy);
        try {
            assertEquals("查看玩家状态", AgentLoop.toolLabel("player_status", "{}"));
            assertEquals("查看玩家状态", AgentLoop.toolLabel("player_status", "{\"section\":\"now\"}"));

            String readyRoute = loop.routeMessage().get("content").getAsString();
            assertTrue(readyRoute.contains("整包路线分析：已就绪"), readyRoute);
            assertFalse(readyRoute.contains(ROUTE_BODY_MARKER), readyRoute);

            // Planning binding still receives the full PackRouteTool.context(...)
            Field planningField = AgentLoop.class.getDeclaredField("packPlanningBinding");
            planningField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<BooleanSupplier> planningBinding = (ThreadLocal<BooleanSupplier>) planningField.get(loop);
            planningBinding.set(() -> true);
            try {
                String planningRoute = loop.routeMessage().get("content").getAsString();
                assertTrue(planningRoute.contains(ROUTE_BODY_MARKER), "planning turn must retain full PackRouteTool.context");
            } finally {
                planningBinding.remove();
            }

            // Busy state when route is missing
            var routeStore = PackRouteTool.store(state);
            var snap = routeStore.snapshot();
            assertTrue(routeStore.update(snap.revision(), "", "", false));
            busy.set(true);
            String busyRoute = loop.routeMessage().get("content").getAsString();
            assertTrue(busyRoute.contains("整包路线分析：后台分析进行中。"), busyRoute);

            // Paused state
            busy.set(false);
            snap = routeStore.snapshot();
            assertTrue(routeStore.update(snap.revision(), "", "", true));
            String pausedRoute = loop.routeMessage().get("content").getAsString();
            assertTrue(pausedRoute.contains("整包路线分析：已暂停。"), pausedRoute);
        } finally {
            loop.shutdown();
        }
    }
}
