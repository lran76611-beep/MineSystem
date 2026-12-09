package com.minesystem.goals;

import com.minesystem.agent.AgentLoop;
import com.minesystem.agent.PlanningWindow;
import com.minesystem.agent.SpeakTool;
import com.minesystem.agent.ToolRegistry;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.QuestTools;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class MultiGoalQueueAndPrefetchTest {
    @TempDir Path temp;

    @AfterEach
    void cleanupRegistry() {
        GoalRegistry.clearInjected();
    }

    private static BaseGoal goal(GoalSet set, String id, String title, String chapter, String... requires) {
        BaseGoal g = new BaseGoal();
        g.id = id;
        g.title = title;
        g.chapter = chapter;
        g.requires = new ArrayList<>(List.of(requires));
        set.nodes.add(g);
        return g;
    }

    private static GoalSet chainSet() {
        GoalSet set = new GoalSet();
        set.id = "multi-goal-pack";
        set.title = "Multi Goal Pack";
        set.chapters.add(new GoalSet.Chapter("c1", "开局", 0));
        goal(set, "g1", "采集原木", "c1");
        goal(set, "g2", "制作木板", "c1", "g1");
        goal(set, "g3", "烧制木炭", "c1", "g2");
        goal(set, "gParallel", "顺路探索", "c1");
        return set;
    }

    private CompanionState stateWithSavedRoute(String name, GoalSet set) throws Exception {
        GoalRegistry.inject(java.util.Map.of(set.id, new com.google.gson.Gson().toJson(set)));
        CompanionState state = CompanionState.load(temp.resolve(name).toFile());
        GoalProgress progress = new GoalProgress(set.id);
        state.setGoals(progress);
        state.saveWorld();
        String fp = PackRouteTool.fingerprint(set);
        String rev = PackRouteTool.store(state).snapshot().revision();
        assertTrue(PackRouteTool.store(state).update(rev, "1. 开局：采集原木 -> 制作木板 -> 烧制木炭", fp, false));
        return state;
    }

    private static JsonObject step(String type, String target, int amount, boolean consume, String desc) {
        JsonObject s = new JsonObject();
        s.addProperty("type", type);
        s.addProperty("target", target);
        s.addProperty("amount", amount);
        s.addProperty("consume", consume);
        s.addProperty("desc", desc);
        return s;
    }

    private static JsonObject nextGoalEntry(String goalId, String summary, String title, JsonArray steps) {
        JsonObject entry = new JsonObject();
        entry.addProperty("goal_id", goalId);
        entry.addProperty("route_summary", summary);
        entry.addProperty("title", title);
        entry.add("steps", steps);
        return entry;
    }

    @Test
    void goalGuidanceNextGoalsPersistsNormalizesAndRejectsUncheckableSteps() throws Exception {
        GoalSet set = chainSet();
        CompanionState state = stateWithSavedRoute("guidance-next-goals", set);

        JsonArray g2Steps = new JsonArray();
        g2Steps.add(step("smelt", "minecraft:oak_planks", 4, false, "准备木板"));
        JsonArray g3Steps = new JsonArray();
        g3Steps.add(step("ftb_task", "11223344AABBCCDD", 1, false, "勾选任务书"));

        JsonArray nextGoals = new JsonArray();
        nextGoals.add(nextGoalEntry("g2", "制作木板计划", "制作木板任务", g2Steps));
        nextGoals.add(nextGoalEntry("g3", "烧制木炭计划", "烧制木炭任务", g3Steps));

        JsonObject saveArgs = new JsonObject();
        saveArgs.addProperty("action", "save");
        saveArgs.addProperty("goal_id", "g1");
        saveArgs.addProperty("route_summary", "先采集原木");
        saveArgs.add("next_goals", nextGoals);

        String receipt = GoalGuidanceSkill.save(state, saveArgs);
        assertTrue(receipt.startsWith("路线摘要已保存。"), receipt);
        assertTrue(receipt.contains("\nqueued_goals=g2,g3"), receipt);

        List<GoalProgress.PlannedSegment> queue = state.goals().plannedQueueSnapshot();
        assertEquals(2, queue.size());
        assertEquals("g2", queue.get(0).goalId);
        assertEquals("collect", queue.get(0).steps.get(0).type, "smelt normalizes to collect");
        assertEquals("g3", queue.get(1).goalId);
        assertEquals("ftb_task", queue.get(1).steps.get(0).type);

        // Round-trip through JSON persistence
        GoalProgress reloaded = GoalProgress.fromJson(state.goals().toJson());
        assertEquals(2, reloaded.plannedQueueSnapshot().size());
        assertEquals("g2", reloaded.plannedQueueSnapshot().get(0).goalId);
        assertEquals("collect", reloaded.plannedQueueSnapshot().get(0).steps.get(0).type);

        // Rejects uncheckable step without mutating existing queue
        JsonArray badSteps = new JsonArray();
        badSteps.add(step("read", "book", 1, false, "阅读说明"));
        JsonArray badNext = new JsonArray();
        badNext.add(nextGoalEntry("g2", "bad", "bad", badSteps));
        JsonObject badArgs = new JsonObject();
        badArgs.addProperty("action", "save");
        badArgs.addProperty("goal_id", "g1");
        badArgs.addProperty("route_summary", "先采集原木");
        badArgs.add("next_goals", badNext);
        String badReceipt = GoalGuidanceSkill.save(state, badArgs);
        assertTrue(badReceipt.startsWith("Error: next_goals"), badReceipt);
        assertEquals(2, state.goals().plannedQueueSnapshot().size(), "failed validation must not mutate queue");

        // CreateQuest schema exposes track boolean, and PlanningOutcome parses tracked_created + queued_goals
        JsonObject createSchema = new QuestTools.CreateQuest().parametersSchema();
        assertTrue(createSchema.getAsJsonObject("properties").has("track"));
        assertEquals("boolean", createSchema.getAsJsonObject("properties").getAsJsonObject("track").get("type").getAsString());

        JsonObject createArgs = new JsonObject();
        createArgs.addProperty("goal_id", "g1");
        createArgs.addProperty("title", "采集原木任务");
        PlanningOutcome outcome = PlanningOutcome.from(List.of(
                new PlanningOutcome.Call("goal_guidance", saveArgs, receipt),
                new PlanningOutcome.Call("create_quest", createArgs,
                        com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created")
                                + "\n采集原木任务 (id=q-1)\ntracked_created=q-1")
        ), id -> {
            BaseGoal node = set.node(id);
            return node == null ? id : node.title;
        });
        assertTrue(outcome.workDone());
        assertTrue(outcome.observation("").contains("已设为追踪任务"), outcome.observation(""));
        assertTrue(outcome.observation("").contains("并预排了后续目标「制作木板」「烧制木炭」"), outcome.observation(""));
        assertTrue(outcome.receiptText().contains("预排了后续目标「制作木板」「烧制木炭」"), outcome.receiptText());
    }

    @Test
    void zeroRoundQueueContinuationPromotesSkipsCompletedPreservesOnParallelAndFallsBackWhenLocked() throws Exception {
        GoalSet set = chainSet();
        CompanionState state = stateWithSavedRoute("zero-round", set);
        QuestStore store = QuestStore.load(temp.resolve("quests-zero-round").toFile());

        // Queue g2 and g3 behind g1
        state.goals().routeGoalId = "g1";
        state.goals().routeSummary = "先采集原木";
        state.goals().replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("g2", "制作木板计划", "制作木板任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:oak_planks", 4, false, "合成木板"))),
                new GoalProgress.PlannedSegment("g3", "烧制木炭计划", "烧制木炭任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:charcoal", 2, false, "烧木炭")))
        ));

        // Completing unrelated parallel goal MUST NOT clear plannedQueue
        assertTrue(state.goals().completeIfFirst("gParallel"));
        assertEquals(2, state.goals().plannedQueueSnapshot().size(), "parallel goal completion keeps plannedQueue");

        // Complete g1 -> g2 is now unlocked, g1 is completed so hasCurrentGoal is false
        assertTrue(state.goals().completeIfFirst("g1"));
        PlanningOutcome promotedG2 = PackPlanningController.tryPromotePlannedQueueOnClient(
                state, set, () -> true, () -> true, store,
                args -> com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created")
                        + "\n" + args.get("title").getAsString() + " (id=q-g2)\ntracked_created=q-g2");
        assertNotNull(promotedG2);
        assertTrue(promotedG2.workDone());
        assertEquals("g2", state.goals().routeGoalId);
        assertEquals(1, state.goals().plannedQueueSnapshot().size());
        assertEquals("g3", state.goals().plannedQueueSnapshot().get(0).goalId);
        assertTrue(promotedG2.observation("").contains("制作木板任务"), promotedG2.observation(""));
        assertTrue(promotedG2.observation("").contains("并预排了后续目标「烧制木炭」"), promotedG2.observation(""));

        // Now test skipping already-completed head: reset to g2 completed AND g2 queued before g3
        state.goals().completeIfFirst("g2");
        state.goals().routeGoalId = "";
        state.goals().replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("g2", "制作木板计划", "制作木板任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:oak_planks", 4, false, "合成木板"))),
                new GoalProgress.PlannedSegment("g3", "烧制木炭计划", "烧制木炭任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:charcoal", 2, false, "烧木炭")))
        ));
        PlanningOutcome promotedG3 = PackPlanningController.tryPromotePlannedQueueOnClient(
                state, set, () -> true, () -> true, store,
                args -> com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created")
                        + "\n" + args.get("title").getAsString() + " (id=q-g3)\ntracked_created=q-g3");
        assertNotNull(promotedG3);
        assertEquals("g3", state.goals().routeGoalId);
        assertTrue(state.goals().plannedQueueSnapshot().isEmpty());

        // Locked head -> clears queue and returns null to fall back to normal LLM planning
        GoalSet lockedSet = chainSet();
        CompanionState lockedState = stateWithSavedRoute("locked-fallback", lockedSet);
        lockedState.goals().replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("g2", "制作木板计划", "制作木板任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:oak_planks", 4, false, "合成木板")))
        ));
        assertNull(PackPlanningController.tryPromotePlannedQueueOnClient(
                lockedState, lockedSet, () -> true, () -> true, store, args -> "should not run"));
        assertTrue(lockedState.goals().plannedQueueSnapshot().isEmpty());

        // AgentLoop 0-round continuation + 1-round companion announcement
        state.goals().routeGoalId = "";
        ChatStore chat = ChatStore.memoryOnly();
        AtomicInteger llmCalls = new AtomicInteger();
        LlmClient announceOnlyClient = new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                llmCalls.incrementAndGet();
                boolean hasSpeak = tools != null && tools.stream()
                        .anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
                assertTrue(hasSpeak, "queued continuation must only call LLM for the 1-round companion announcement");
                return new ChatResult("", List.of(new ToolCall("s1", SpeakTool.NAME, "{\"text\":\"接下来我们去做制作木板吧！\"}")));
            }
        };
        AgentLoop loop = new AgentLoop(chat, new ToolRegistry(), announceOnlyClient) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return state; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner, GoalSet goalSet) { return "saved route"; }
            @Override protected PlanningOutcome promotePlannedGoal(CompanionState owner, GoalSet goalSet, BooleanSupplier current) {
                return promotedG2;
            }
        };
        try {
            CountDownLatch done = new CountDownLatch(1);
            StringBuilder status = new StringBuilder();
            assertTrue(loop.sendPackPlanning(() -> true, new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) {}
                @Override public void onComplete(String text) { status.append("complete"); done.countDown(); }
                @Override public void onError(String error) { status.append("error:").append(error); done.countDown(); }
                @Override public void onCancelled(String text) { status.append("cancelled"); done.countDown(); }
            }));
            assertTrue(done.await(15, TimeUnit.SECONDS));
            assertEquals("complete", status.toString());
            assertEquals(1, llmCalls.get(), "0 planning rounds + 1 announcement round");
            assertTrue(chat.transcriptHistory().stream().anyMatch(ChatStore::isPlanningReceipt));
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void explicitUserOverridesClearPlannedQueue() throws Exception {
        GoalSet set = chainSet();
        CompanionState state = stateWithSavedRoute("overrides", set);
        List<GoalProgress.PlannedSegment> sample = List.of(
                new GoalProgress.PlannedSegment("g2", "plan", "title", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:oak_planks", 1, false, "step")))
        );

        // 1. releaseForAbandoned clears plannedQueue
        state.goals().routeGoalId = "g1";
        state.goals().routeSummary = "summary";
        state.goals().replacePlannedQueue(sample);
        Quest quest = new Quest("q-1", "t", "d", "ai", "");
        quest.goalId = "g1";
        quest.goalSetId = set.id;
        assertTrue(GoalGuidanceSkill.releaseForAbandoned(state, quest));
        assertTrue(state.goals().plannedQueueSnapshot().isEmpty());

        // 2. manual goal_guidance(save) without next_goals clears plannedQueue
        state.goals().skippedGoals.clear();
        state.goals().routeGoalId = "g1";
        state.goals().replacePlannedQueue(sample);
        JsonObject manualSave = new JsonObject();
        manualSave.addProperty("action", "save");
        manualSave.addProperty("goal_id", "g1");
        manualSave.addProperty("route_summary", "手动更新计划");
        assertTrue(GoalGuidanceSkill.save(state, manualSave).startsWith("路线摘要已保存。"));
        assertTrue(state.goals().plannedQueueSnapshot().isEmpty());

        // 3. pack_route(select) clears plannedQueue
        state.goals().routeGoalId = "";
        state.goals().replacePlannedQueue(sample);
        JsonObject selectArgs = new JsonObject();
        selectArgs.addProperty("action", "select");
        selectArgs.addProperty("goal_id", "g1");
        String selected = PackRouteTool.execute(state, set, selectArgs);
        assertTrue(selected.contains("planning_selection=selected; goal_id=g1"), selected);
        assertTrue(state.goals().plannedQueueSnapshot().isEmpty());
    }

    @Test
    void planningBriefCandidateChainPrefetchesFtbTasksAndFirstOrderRecipesWithoutQueryGoals() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "prefetch-pack";
        set.chapters.add(new GoalSet.Chapter("c1", "工业", 0));

        BaseGoal g1 = goal(set, "g1", "矿石粉碎", "c1");
        BaseGoal.Completion c1 = new BaseGoal.Completion();
        c1.type = "collect";
        c1.target = "minecraft:iron_ingot";
        c1.amount = 4;
        BaseGoal.Completion c2 = new BaseGoal.Completion();
        c2.type = com.minesystem.tasks.Step.FTB_TASK;
        c2.target = "AABBCCDD11223344";
        g1.completions = new ArrayList<>(List.of(c1, c2));

        BaseGoal g2 = goal(set, "g2", "制造铁板", "c1", "g1");
        BaseGoal.Completion c3 = new BaseGoal.Completion();
        c3.type = "craft";
        c3.target = "minecraft:heavy_weighted_pressure_plate";
        g2.completions = new ArrayList<>(List.of(c3));

        CompanionState state = stateWithSavedRoute("brief-prefetch", set);
        List<String> reads = new ArrayList<>();
        String brief = PlanningBrief.build(state, set, List.of(), List.of(), List.of(), (name, args) -> {
            reads.add(name + args);
            return "result of " + name;
        });

        assertTrue(brief.contains("候选链节点详情"), brief);
        assertTrue(brief.contains("\"type\":\"ftb_task\",\"target\":\"AABBCCDD11223344\""), brief);
        assertTrue(brief.contains("配方：minecraft:iron_ingot"), brief);
        assertTrue(brief.contains("配方：minecraft:heavy_weighted_pressure_plate"), brief);
        assertFalse(reads.stream().anyMatch(r -> r.startsWith("query_goals")), "no extra query_goals calls: " + reads);
        assertTrue(reads.contains("find_recipes{\"output\":\"minecraft:iron_ingot\"}"), reads.toString());
        assertTrue(reads.contains("find_recipes{\"output\":\"minecraft:heavy_weighted_pressure_plate\"}"), reads.toString());
    }

    @Test
    void planningWindowFinishHighLowWatermark() {
        // 20 runs * 4 messages = 80 messages <= 120 -> untouched (preserves KV cache)
        ChatStore under = ChatStore.memoryOnly();
        for (int i = 0; i < 20; i++) {
            under.add(PlanningWindow.briefMsg("brief " + i));
            under.add(LlmClient.assistantMsg("ok " + i));
            under.add(PlanningWindow.noteMsg("note " + i));
            under.add(LlmClient.assistantMsg("done " + i));
        }
        int beforeUnder = under.history().size();
        assertEquals(80, beforeUnder);
        PlanningWindow.finish(under, beforeUnder - 1, "done 19");
        assertEquals(80, under.history().size(), "window <= 120 messages stays untouched");

        // 32 runs * 4 messages = 128 messages > 120 -> compacted down to <= 48 messages
        ChatStore over = ChatStore.memoryOnly();
        for (int i = 0; i < 32; i++) {
            over.add(PlanningWindow.briefMsg("brief " + i));
            over.add(LlmClient.assistantMsg("ok " + i));
            over.add(PlanningWindow.noteMsg("note " + i));
            over.add(LlmClient.assistantMsg("done " + i));
        }
        assertEquals(128, over.history().size());
        PlanningWindow.finish(over, 127, "done 31");
        assertTrue(over.history().size() <= 48, "trimmed down to <= 48, got " + over.history().size());
        assertTrue(PlanningWindow.isBrief(over.history().get(0)), "starts on a brief boundary");
    }

    @Test
    void cancelActivePlanningAbortsInFlightPlanningWithoutCancellingUserChat() throws Exception {
        ChatStore chat = ChatStore.memoryOnly();
        CountDownLatch planningEntered = new CountDownLatch(1);
        CountDownLatch planningRelease = new CountDownLatch(1);
        LlmClient client = new LlmClient() {
            @Override
            public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback stream) {
                boolean hasGuidance = tools != null && tools.stream()
                        .anyMatch(t -> "goal_guidance".equals(t.getAsJsonObject("function").get("name").getAsString()));
                boolean hasSpeak = tools != null && tools.stream()
                        .anyMatch(t -> SpeakTool.NAME.equals(t.getAsJsonObject("function").get("name").getAsString()));
                if (hasGuidance && !hasSpeak) {
                    planningEntered.countDown();
                    try { planningRelease.await(5, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    return new ChatResult("cancelled planning", List.of());
                }
                return new ChatResult("", List.of(new ToolCall("s2", SpeakTool.NAME, "{\"text\":\"普通聊天回复正常\"}")));
            }
        };
        ToolRegistry registry = new ToolRegistry();
        registry.register(new GoalGuidanceSkill());
        AgentLoop loop = new AgentLoop(chat, registry, client) {
            @Override protected ProviderSpec providerForTurn() { return ProviderSpec.defaults("custom"); }
            @Override protected CompanionState planningState() { return null; }
            @Override protected String buildSituation(boolean story) { return ""; }
            @Override protected JsonObject routeMessage() { return null; }
            @Override protected String savedPlanningRoute(CompanionState owner, GoalSet set) { return "saved route"; }
        };
        try {
            CountDownLatch planDone = new CountDownLatch(1);
            StringBuilder planStatus = new StringBuilder();
            assertTrue(loop.sendPackPlanning(() -> true, new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) {}
                @Override public void onComplete(String text) { planStatus.append("complete"); planDone.countDown(); }
                @Override public void onError(String error) { planStatus.append("error:").append(error); planDone.countDown(); }
                @Override public void onCancelled(String text) { planStatus.append("cancelled"); planDone.countDown(); }
            }));
            assertTrue(planningEntered.await(10, TimeUnit.SECONDS));
            loop.cancelActivePlanning();
            planningRelease.countDown();
            assertTrue(planDone.await(10, TimeUnit.SECONDS));
            assertEquals("cancelled", planStatus.toString());

            // Ordinary user chat must NOT be cancelled
            CountDownLatch chatDone = new CountDownLatch(1);
            StringBuilder chatStatus = new StringBuilder();
            StringBuilder chatReply = new StringBuilder();
            loop.sendUserMessage("你好", new AgentLoop.AgentCallback() {
                @Override public void onChunk(String delta) {}
                @Override public void onComplete(String text) { chatStatus.append("complete"); chatReply.append(text); chatDone.countDown(); }
                @Override public void onError(String error) { chatStatus.append("error:").append(error); chatDone.countDown(); }
                @Override public void onCancelled(String text) { chatStatus.append("cancelled"); chatDone.countDown(); }
            });
            assertTrue(chatDone.await(10, TimeUnit.SECONDS));
            assertEquals("complete", chatStatus.toString());
            assertEquals("普通聊天回复正常", chatReply.toString());
        } finally {
            loop.shutdown();
        }
    }

    @Test
    void promotedPlannedQuestRecordsPublishedAdviceAndEarnsTrustOnCompletion() throws Exception {
        GoalSet set = chainSet();
        CompanionState state = stateWithSavedRoute("promote-trust", set);
        QuestStore store = QuestStore.load(temp.resolve("promote-trust-quests").toFile());
        assertTrue(state.goals().completeIfFirst("g1"));
        state.goals().replacePlannedQueue(List.of(
                new GoalProgress.PlannedSegment("g2", "制作木板计划", "制作木板任务", "", "", true,
                        List.of(new GoalProgress.PlannedStep("collect", "minecraft:oak_planks", 4, false, "合成木板")))
        ));
        PlanningOutcome promoted = PackPlanningController.tryPromotePlannedQueueOnClient(
                state, set, () -> true, () -> true, store,
                args -> {
                    Quest created = new Quest("q-promoted-g2", args.get("title").getAsString(), "", "ai", "");
                    created.goalSetId = set.id;
                    created.goalId = "g2";
                    created.steps.add(new com.minesystem.tasks.Step("s1", com.minesystem.tasks.Step.COLLECT, "minecraft:oak_planks", 4, "合成木板"));
                    store.put(created);
                    return com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.created")
                            + "\n" + created.title + " (id=" + created.id + ")\ntracked_created=" + created.id;
                });
        assertNotNull(promoted);
        Quest quest = store.get("q-promoted-g2");
        assertNotNull(quest);
        quest.steps.get(0).status = com.minesystem.tasks.Step.DONE;
        quest.doneAt = System.currentTimeMillis() + 1;
        CompanionState reloaded = CompanionState.load(state.worldDir());
        assertTrue(reloaded.publishedAdviceEvidence().confirmsQuest(reloaded.affinityOwnerKey(), quest),
                "0-round promoted planned quest must persist a companion advice receipt");
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.APPLIED,
                QuestStore.recordCompletionEvidence(reloaded, quest).status());
        assertEquals(1, reloaded.affinity().get(com.minesystem.affinity.Affinity.TRUST));
    }
}
