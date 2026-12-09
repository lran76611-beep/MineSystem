package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** The three-step route analysis as AgentLoop runs it (docs/HANDOFF_ROUTE_THREE_STEPS.md). */
class RouteAnalysisLoopTest {
    @TempDir Path dir;

    private CompanionState state;
    private GoalSet set;

    private void pack() {
        state = CompanionState.load(dir.toFile());
        set = new GoalSet();
        set.id = "ROUTE_LOOP_FIXTURE";
        set.chapters.add(new GoalSet.Chapter("CHAPTER_ONLY_0001", "唯一一章", 0));
        BaseGoal first = new BaseGoal();
        first.id = "GOAL_FIRST_00000001"; first.title = "起步"; first.chapter = "CHAPTER_ONLY_0001";
        BaseGoal last = new BaseGoal();
        last.id = "GOAL_LAST_000000002"; last.title = "收尾"; last.chapter = "CHAPTER_ONLY_0001";
        last.requires.add(first.id);
        set.nodes.add(first);
        set.nodes.add(last);
        state.setGoals(new GoalProgress(set.id));
    }

    private AgentLoop loop(ChatStore store, LlmClient main, LlmClient analysis, AtomicBoolean sameOwner) {
        ProviderSpec spec = ProviderSpec.defaults("custom");
        return new AgentLoop(store, new ToolRegistry(), main) {
            @Override protected ProviderSpec providerForTurn() { return spec; }
            @Override protected LlmClient createPackAnalysisClient() { return analysis; }
            @Override protected CompanionState planningState() { return sameOwner.get() ? state : null; }
            @Override protected GoalSet planningGoalSet(CompanionState owner) { return set; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
        };
    }

    private static JsonArray array(String... values) {
        JsonArray out = new JsonArray();
        for (String value : values) out.add(value);
        return out;
    }

    static String answer(String tool) {
        JsonObject args = new JsonObject();
        switch (tool) {
            case "route_structure" -> {
                JsonObject roles = new JsonObject();
                roles.addProperty("c1", "主线");
                JsonObject stage = new JsonObject();
                stage.addProperty("name", "全程");
                stage.add("chapters", array("c1"));
                stage.addProperty("end_goal", "g2");
                stage.addProperty("note", "从起步一路做到收尾，只有这一章，所以只有一个阶段。");
                JsonArray stages = new JsonArray();
                stages.add(stage);
                args.add("roles", roles);
                args.add("stages", stages);
            }
            case "route_main_line" -> {
                args.add("main_path", array("g1", "g2"));
                args.addProperty("main_path_note", "先完成起步，再完成收尾，两步就是整条主线。");
                args.addProperty("opening", "进入世界后先做起步目标，它没有前置条件。");
            }
            default -> {
                args.addProperty("overview", "只有一章两个目标的测试整合包，用来检查路线分析流程。");
                args.addProperty("bottlenecks", "无，两个目标之间只有一条前置关系，没有瓶颈。");
                args.addProperty("optional", "无，这个整合包没有支线或可选内容。");
                args.addProperty("risks", "无，目标图完整，没有未知的完成条件。");
            }
        }
        return args.toString();
    }

    /** Answers every forced request with its step's arguments; can hold a request until released. */
    private static class Analyst extends LlmClient {
        final CopyOnWriteArrayList<String> forced = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<Integer> limits = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean hold;
        volatile boolean cancelled;

        @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                         StreamCallback stream) throws Exception {
            JsonObject body = buildRequestBody(spec, messages, tools);
            limits.add(body.get("max_tokens").getAsInt());
            assertEquals(3, tools.size(), "all 3 analysis tools stay fixed across steps for prompt cache stability");
            assertTrue(body.has("tool_choice") && body.get("tool_choice").isJsonObject(), "every step forces its tool");
            String tool = body.getAsJsonObject("tool_choice").getAsJsonObject("function").get("name").getAsString();
            forced.add(tool);
            entered.countDown();
            if (hold) assertTrue(release.await(10, TimeUnit.SECONDS));
            if (cancelled) throw new java.io.IOException("cancelled");
            return new ChatResult("", List.of(new ToolCall("call-" + tool, tool, answer(tool))));
        }

        @Override public void cancel() {
            cancelled = true;
            release.countDown();
        }
    }

    private static final class Main extends LlmClient {
        final AtomicBoolean called = new AtomicBoolean();
        @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                         StreamCallback stream) {
            called.set(true);
            return SpeakCalls.answer(stream, "main-answer", "普通回答。");
        }
    }

    private static final class Done implements AgentLoop.AgentCallback {
        final AgentLoop owner;
        final CountDownLatch done = new CountDownLatch(1);
        volatile AgentLoop.TurnStatus status;
        volatile boolean saved;
        volatile boolean cleanedBeforeCallback;

        Done(AgentLoop owner) { this.owner = owner; }
        @Override public void onChunk(String chunk) { }
        @Override public void onComplete(String text) { }
        @Override public void onError(String error) { }
        @Override public void onPackAnalysisFinished(AgentLoop.TurnStatus value, boolean savedThisSession) {
            status = value;
            saved = savedThisSession;
            cleanedBeforeCallback = owner == null || !owner.isPackAnalysisBusy();
            done.countDown();
        }
        void await() throws InterruptedException { assertTrue(done.await(10, TimeUnit.SECONDS)); }
    }

    @Test void threeForcedStepsSaveTheRouteOutsideTheMainHistory() throws Exception {
        pack();
        ChatStore store = ChatStore.memoryOnly();
        Analyst analyst = new Analyst();
        Main main = new Main();
        AgentLoop loop = loop(store, main, analyst, new AtomicBoolean(true));
        try {
            Done done = new Done(loop);
            assertTrue(loop.sendPackAnalysis(() -> true, done));
            done.await();
            assertEquals(AgentLoop.TurnStatus.COMPLETE, done.status);
            assertTrue(done.saved);
            assertTrue(done.cleanedBeforeCallback);
            assertEquals(List.of("route_structure", "route_main_line", "route_notes"), analyst.forced);
            assertTrue(analyst.limits.stream().allMatch(limit -> limit >= 16_384), analyst.limits.toString());
            assertEquals(0, store.history().size(), "the analysis never enters the conversation");
            assertFalse(main.called.get());
            assertTrue(PackRouteTool.store(state).snapshot().summary().contains("【主线顺序】"));
        } finally {
            loop.shutdown();
        }
    }

    @Test void oneAnalysisAtATimeAndOrdinaryChatIsNotBlocked() throws Exception {
        pack();
        Analyst analyst = new Analyst();
        analyst.hold = true;
        Main main = new Main();
        AgentLoop loop = loop(ChatStore.memoryOnly(), main, analyst, new AtomicBoolean(true));
        try {
            Done done = new Done(loop);
            assertTrue(loop.sendPackAnalysis(() -> true, done));
            assertTrue(analyst.entered.await(10, TimeUnit.SECONDS));
            assertTrue(loop.isPackAnalysisBusy());
            assertFalse(loop.sendPackAnalysis(() -> true, new Done(loop)), "a second analysis is refused, not queued");

            CountDownLatch ordinary = new CountDownLatch(1);
            loop.sendUserMessage("普通问题。", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String chunk) { }
                @Override public void onComplete(String text) { ordinary.countDown(); }
                @Override public void onError(String error) { ordinary.countDown(); }
            });
            assertTrue(ordinary.await(10, TimeUnit.SECONDS), "ordinary chat runs while the analysis waits");
            assertTrue(main.called.get());

            analyst.hold = false;
            analyst.release.countDown();
            done.await();
            assertEquals(AgentLoop.TurnStatus.COMPLETE, done.status);
        } finally {
            loop.shutdown();
        }
    }

    @Test void ownerChangeCancelsWithoutSaving() throws Exception {
        pack();
        Analyst analyst = new Analyst();
        analyst.hold = true;
        AtomicBoolean sameOwner = new AtomicBoolean(true);
        AgentLoop loop = loop(ChatStore.memoryOnly(), new Main(), analyst, sameOwner);
        try {
            Done done = new Done(loop);
            assertTrue(loop.sendPackAnalysis(() -> true, done));
            assertTrue(analyst.entered.await(10, TimeUnit.SECONDS));
            sameOwner.set(false);
            analyst.release.countDown();
            done.await();
            assertEquals(AgentLoop.TurnStatus.CANCELLED, done.status);
            assertFalse(done.saved);
            assertTrue(PackRouteTool.store(state).snapshot().summary().isBlank());
        } finally {
            loop.shutdown();
        }
    }

    @Test void shutdownCancelsTheRequestInFlight() throws Exception {
        pack();
        Analyst analyst = new Analyst();
        analyst.hold = true;
        AgentLoop loop = loop(ChatStore.memoryOnly(), new Main(), analyst, new AtomicBoolean(true));
        Done done = new Done(loop);
        assertTrue(loop.sendPackAnalysis(() -> true, done));
        assertTrue(analyst.entered.await(10, TimeUnit.SECONDS));
        loop.shutdown();
        done.await();
        assertTrue(analyst.cancelled);
        assertEquals(AgentLoop.TurnStatus.CANCELLED, done.status);
        assertEquals(1, analyst.forced.size(), "no further step after shutdown");
    }
}
