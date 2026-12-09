package com.minesystem.goals;

import com.minesystem.agent.AgentLoop;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PackPlanningControllerTest {
    @Test void noSpamWhileInFlightAndRetryIsDelayed() {
        var gate = new PackPlanningController.Gate();
        assertTrue(gate.claim("slot-graph-revision", true, false, false, 10));
        assertFalse(gate.claim("slot-graph-revision", true, false, false, 11));
        gate.finish("slot-graph-revision", 20, false);
        assertFalse(gate.claim("slot-graph-revision", true, false, false, 300_019));
        assertTrue(gate.claim("slot-graph-revision", true, false, false, 300_020));
    }

    @Test void attemptBudgetPreservesFiveMinuteRetryThenStopsAtTheConfiguredCount() {
        var attempts = new PackPlanningController.Attempts();
        var gate = new PackPlanningController.Gate();
        String key = "slot-a:ready:r1:graph:[]";
        assertTrue(gate.claim(key, true, false, false, 10));
        assertEquals(0, attempts.finish(key, PackPlanningController.AttemptOutcome.NOT_ADMITTED, 2).attempts());
        gate.reject(key, 10); // admission rejection is delayed but is not charged as a paid attempt
        assertEquals(0, attempts.count(key));
        assertFalse(gate.claim(key, true, false, false, 300_009));
        assertTrue(gate.claim(key, true, false, false, 300_010));
        var first = attempts.finish(key, PackPlanningController.AttemptOutcome.FAILURE, 2);
        assertEquals(1, first.attempts()); assertFalse(first.atLimit());
        gate.finish(key, 300_010, false);
        assertFalse(gate.claim(key, true, false, false, 600_009));
        assertTrue(gate.claim(key, true, false, false, 600_010));
        var second = attempts.finish(key, PackPlanningController.AttemptOutcome.FAILURE, 2);
        assertEquals(2, second.attempts()); assertTrue(second.atLimit()); assertTrue(second.shouldNotify());
        gate.stopForAttemptLimit(key, 600_010);
        assertFalse(gate.claim(key, true, false, false, Long.MAX_VALUE - 1));
        var stale = attempts.finish(key, PackPlanningController.AttemptOutcome.STALE, 2);
        assertEquals(2, stale.attempts()); assertTrue(stale.atLimit()); assertFalse(stale.shouldNotify());
        assertEquals(2, attempts.finish(key, PackPlanningController.AttemptOutcome.WAITING, 2).attempts());
        assertEquals(0, attempts.finish(key, PackPlanningController.AttemptOutcome.SETTLED, 2).attempts());
        assertEquals(0, attempts.count(key));
        assertFalse(PackPlanningController.tooManyAttempts(100, 0), "zero disables the retry bound");
    }
    @Test void retryLimitUsesTheDefaultWhenConfigIsUnavailableAndZeroDisablesIt() {
        assertEquals(2, PackPlanningController.planningAttemptLimit(
                () -> { throw new IllegalStateException("config not loaded"); }, 2));
        assertEquals(2, PackPlanningController.planningAttemptLimit(
                () -> { throw new LinkageError("config class not available"); }, 2));
        assertEquals(0, PackPlanningController.planningAttemptLimit(() -> 0, 2));
        assertEquals(0, PackPlanningController.planningAttemptLimit(() -> -4, 2));
        assertFalse(PackPlanningController.tooManyAttempts(100, 0));
    }

    @Test void cancellationDoesNotSpendOrResetAttemptsAndKeepsItsStopLatch() {
        var attempts = new PackPlanningController.Attempts();
        var gate = new PackPlanningController.Gate();
        String key = "slot-a:ready:r1:graph:[]";
        assertEquals(1, attempts.finish(key, PackPlanningController.AttemptOutcome.FAILURE, 2).attempts());
        assertTrue(gate.claim(key, true, false, false, 5));
        assertEquals(1, attempts.finish(key, PackPlanningController.AttemptOutcome.CANCELLED, 2).attempts());
        gate.finish(key, 6, true);
        assertEquals(1, attempts.count(key));
        assertFalse(gate.claim(key, true, false, false, Long.MAX_VALUE - 1));
        String newRouteRevision = "slot-a:ready:r2:graph:[]";
        assertTrue(gate.claim(newRouteRevision, true, false, false, 7), "a new saved revision opens a new state");
        assertEquals(0, attempts.count(newRouteRevision));
        gate.finish("slot-a:ready:r1:graph:[]", 8, false);
        assertFalse(gate.claim(newRouteRevision, true, false, false, 9), "a stale callback cannot release the new binding");
    }

    @Test void existingGoalPauseAndBusyDoNotSchedule() {
        var gate = new PackPlanningController.Gate();
        assertFalse(gate.claim("key", false, false, false, 0));
        assertFalse(gate.claim("key", true, true, false, 0));
        assertFalse(gate.claim("key", true, false, true, 0));
        assertTrue(gate.claim("key", true, false, false, 0));
    }
    @Test void cancellationWaitsForAnExplicitRevisionOrNewBinding() {
        var gate = new PackPlanningController.Gate();
        assertTrue(gate.claim("old", true, false, false, 0));
        gate.finish("old", 1, true);
        assertFalse(gate.claim("old", true, false, false, Long.MAX_VALUE - 1));
        assertTrue(gate.claim("resumed-revision", true, false, false, 2));
        gate.finish("old", 3, false);
        assertFalse(gate.claim("resumed-revision", true, false, false, 4));
        gate.reset(); assertTrue(gate.claim("resumed-revision", true, false, false, 4));
    }
    @Test void waitingAndReadyHandoffsAreSeparateAndBusyDoesNotConsumeTheReadyEvent() {
        var gate = new PackPlanningController.Gate();
        assertTrue(gate.claim("waiting:graph", true, false, false, 0));
        gate.finish("waiting:graph", 1, true);
        assertFalse(gate.claim("waiting:graph", true, false, false, 900_000));
        assertFalse(gate.claim("ready:revision:graph", true, false, true, 2));
        assertTrue(gate.claim("ready:revision:graph", true, false, false, 3));
        gate.finish("ready:revision:graph", 4, true);
        assertFalse(gate.claim("ready:revision:graph", true, false, false, 900_000));
    }
    @Test void completedGoalReopensFollowupButSelectionAndExecutionPlanDoNot() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        var route = route(set, false); var gate = new PackPlanningController.Gate();
        String first = PackPlanningController.readyKey(route, "graph", progress);
        assertTrue(gate.claim(first, true, false, false, 0));
        progress.routeGoalId = "first"; progress.routeSummary = "Plan";
        assertEquals(first, PackPlanningController.readyKey(route, "graph", progress));
        gate.finish(first, 1, true);
        assertFalse(gate.claim(first, true, false, false, 900_000));
        progress.complete("first");
        String next = PackPlanningController.readyKey(route, "graph", progress);
        assertNotEquals(first, next);
        assertTrue(gate.claim(next, true, false, false, 2));
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of(task(set.id, "first", "ai"))));
    }

    @Test void attemptKeyResetsOnRouteProgressOrOwnerButNotSelectionOrPlanEdits() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        var route = route(set, false);
        String initial = PackPlanningController.readyKey(route, "graph", progress, "slot-a");
        var attempts = new PackPlanningController.Attempts();
        assertEquals(1, attempts.finish(initial, PackPlanningController.AttemptOutcome.FAILURE, 2).attempts());
        progress.routeGoalId = "first"; progress.routeSummary = "selected plan";
        assertEquals(initial, PackPlanningController.readyKey(route, "graph", progress, "slot-a"));
        var revised = new PackRouteStore.Snapshot("Synthetic route", PackRouteTool.fingerprint(set), "revision-2", false);
        String routeUpdate = PackPlanningController.readyKey(revised, "graph", progress, "slot-a");
        assertNotEquals(initial, routeUpdate); assertEquals(0, attempts.count(routeUpdate));
        progress.complete("first");
        String progressUpdate = PackPlanningController.readyKey(revised, "graph", progress, "slot-a");
        assertNotEquals(routeUpdate, progressUpdate); assertEquals(0, attempts.count(progressUpdate));
        String otherOwner = PackPlanningController.readyKey(revised, "graph", progress, "slot-b");
        assertNotEquals(progressUpdate, otherOwner); assertEquals(0, attempts.count(otherOwner));
        attempts.reset(); // production bind(owner/slot) invokes this at lifecycle boundaries
        assertEquals(0, attempts.count(initial));
    }

    @Test void completedNonAbandonedAiGuidanceCountsButAnAbandonedTaskDoesNot() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id); progress.routeGoalId = "first";
        Quest task = task(set.id, "first", "ai"); task.doneAt = 1L;
        assertTrue(PackPlanningController.hasGuidanceTask(set, progress, List.of(task)));
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of(task)));
        task.abandonedAt = 2L;
        assertFalse(PackPlanningController.hasGuidanceTask(set, progress, List.of(task)));
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of(task)));
    }

    @Test void paddedGuidanceSaveCannotBypassTheSelectedGoalWriteGuard() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        progress.routeGoalId = "locked"; progress.routeSummary = "Player choice";
        var args = JsonParser.parseString("{\"action\":\" save \",\"goal_id\":\"first\"}").getAsJsonObject();
        assertTrue(PackPlanningController.permitsPlanningTool("goal_guidance", args));
        assertTrue(PackPlanningController.isGuidanceWrite("goal_guidance", args));
        assertNotNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "first", false));
        assertEquals("locked", progress.routeGoalId); assertEquals("Player choice", progress.routeSummary);
    }
    @Test void savedEventWaitsForBusyMainEvenWhenGuidanceAlreadyExists() throws Exception {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id); progress.routeGoalId = "first";
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of(task(set.id, "first", "ai"))));
        var events = new PackPlanningController.PendingEvent<String>(); var gate = new PackPlanningController.Gate();
        String event = new String("ready:saved"); events.offer(event);
        assertFalse(gate.claim(events.peek(), true, false, true, 0));
        assertSame(event, events.peek(), "busy main must retain a completion event independently of task need");
        assertTrue(gate.claim(events.peek(), true, false, false, 1));
        events.acknowledge(new String(event)); assertSame(event, events.peek(), "stale callback cannot clear a later event");
        events.acknowledge(event); assertNull(events.peek());
        String source = Files.readString(Path.of("src/main/java/com/minesystem/goals/PackPlanningController.java"));
        assertTrue(source.contains("attempt(mc, state, loop, set, false);\n        retryPendingReady();"));
        assertTrue(source.contains("if (isGuidanceWrite(name, args))"));
        events.offer(event); events.reset(); assertNull(events.peek());
    }

    @Test void productionNotifiesBeforeSubmittingAndKeepsOwnerAndClientThreadGuards() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/goals/PackPlanningController.java"));
        assertTrue(source.indexOf("notice(mc, \"正在独立") < source.indexOf("loop.sendPackAnalysis"));
        assertTrue(source.contains("saved.summary().isBlank()"));
        assertTrue(source.contains("ticket.fingerprint.equals(saved.fingerprint())"));
        assertTrue(source.contains("if (missing && active == null"), "saved routes must not launch selection-only analysis sessions");
        assertTrue(source.contains("loop.isPackAnalysisBusy()"));
        assertTrue(source.contains("previous.loop.cancelPackAnalysis()"));
        assertFalse(source.contains("previous.loop.cancel()"));
        assertTrue(source.contains("context.state() != owner"));
        assertTrue(source.contains("executePlanningLookup"));
        assertTrue(source.contains("if (mc != null && mc.isSameThread())"));
        assertTrue(source.contains("automatic planning context changed during the encyclopedia lookup"));
        assertTrue(source.indexOf("String before = QuestStore.onClientThread") < source.indexOf("String output;"));
        assertTrue(source.contains("mc.execute(() ->"));
        assertTrue(source.contains("QuestStore.onClientThread"));
        assertTrue(source.contains("PackRouteTool.withTurnState(state, current, execute)"));
        assertTrue(source.contains("voice.gateReply(listener)"));
        String tick = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java"));
        assertTrue(tick.contains("PackPlanningController.tick()"));
    }
    @Test void encyclopediaSupplierRunsOnCallerThreadAndStaleContextDiscardsItsResult() {
        String caller = Thread.currentThread().getName();
        java.util.List<String> order = new java.util.ArrayList<>();
        String result = PackPlanningController.dispatchPlanningLookup(null, () -> {
            assertEquals(caller, Thread.currentThread().getName());
            order.add("lookup"); return "verified encyclopedia result";
        }, () -> { order.add("recheck"); return null; });
        assertEquals("verified encyclopedia result", result);
        assertEquals(List.of("lookup", "recheck"), order);

        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        String stale = PackPlanningController.dispatchPlanningLookup(null,
                () -> { calls.incrementAndGet(); return "private result body"; }, () -> "binding changed");
        assertEquals(1, calls.get());
        assertTrue(stale.contains("result was discarded"));
        assertFalse(stale.contains("private result body"));

        String rejected = PackPlanningController.dispatchPlanningLookup("Error: preflight refused.",
                () -> { calls.incrementAndGet(); return "must not run"; }, () -> null);
        assertTrue(rejected.contains("preflight refused"));
        assertEquals(1, calls.get());
    }
    @Test void terminalNoticesDistinguishNewSaveReuseAndPostSaveErrors() {
        // The three-step analysis stops after a failed step instead of retrying, and resumes from it later.
        for (var status : List.of(AgentLoop.TurnStatus.TRUNCATED, AgentLoop.TurnStatus.ERROR)) {
            var incomplete = PackPlanningController.terminalNotice(status, true, false);
            assertTrue(incomplete.contains("已停止自动重试"), incomplete);
            assertTrue(incomplete.contains("接着做"), incomplete);
            assertFalse(incomplete.contains("结果已保存"));
        }
        assertTrue(PackPlanningController.terminalNotice(AgentLoop.TurnStatus.CANCELLED, true, true).contains("已停止"));
        assertFalse(PackPlanningController.terminalNotice(AgentLoop.TurnStatus.COMPLETE, false, false).contains("结果已保存"));
        assertTrue(PackPlanningController.terminalNotice(AgentLoop.TurnStatus.COMPLETE, true, false).contains("未重新保存"));
        for (var status : List.of(AgentLoop.TurnStatus.COMPLETE, AgentLoop.TurnStatus.ERROR, AgentLoop.TurnStatus.TRUNCATED))
            assertTrue(PackPlanningController.terminalNotice(status, true, true).contains("结果已保存"));
    }
    private static GoalSet set() {
        GoalSet set = new GoalSet(); set.id = "synthetic-pack";
        BaseGoal a = new BaseGoal(); a.id = "first"; a.title = "First";
        BaseGoal b = new BaseGoal(); b.id = "locked"; b.requires.add("first");
        set.nodes.add(a); set.nodes.add(b); return set;
    }
    private static PackRouteStore.Snapshot route(GoalSet set, boolean paused) {
        return new PackRouteStore.Snapshot("Synthetic route", PackRouteTool.fingerprint(set), "revision", paused);
    }
    private static Quest task(String set, String goal, String source) {
        Quest q = new Quest("synthetic-task", "First task", "", source, ""); q.goalSetId = set; q.goalId = goal; return q;
    }
    @Test void firstTaskNeedsAnEligibleSelectedGoalExecutionPlanAndCurrentRoute() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of()));
        assertNotNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "first", true));
        progress.routeGoalId = "first";
        assertTrue(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "first", true).contains("execution plan"));
        progress.routeSummary = "Synthetic execution plan";
        assertNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "first", true));
        assertNotNull(PackPlanningController.guidanceWriteError(set, progress, route(set, true), List.of(), "first", true));
        assertNotNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "locked", true));
        assertNotNull(PackPlanningController.guidanceWriteError(set, progress,
                new PackRouteStore.Snapshot("old", "old-graph", "old", false), List.of(), "first", true));
    }
    @Test void duplicateGuidanceIsBlockedWithoutTreatingImportedOrOtherOwnerTasksAsOurs() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id); progress.routeGoalId = "first"; progress.routeSummary = "Plan";
        Quest existing = task(set.id, "first", "ai");
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of(existing)));
        assertTrue(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(existing), "first", true).contains("no duplicate"));
        assertNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(task("other", "first", "ai")), "first", true));
        assertNull(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(task(set.id, "first", "ftb")), "first", true));
    }
    @Test void temporarilyLockedPlayerGoalIsPreservedWithoutCreatingItsTaskOrReselecting() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id); progress.routeGoalId = "locked"; progress.routeSummary = "Player choice";
        assertTrue(PackRouteTool.hasCurrentGoal(set, progress));
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of()));
        assertTrue(PackPlanningController.guidanceWriteError(set, progress, route(set, false), List.of(), "locked", true).contains("preserved"));
        assertEquals("locked", progress.routeGoalId); assertEquals("Player choice", progress.routeSummary);
    }
    @Test void automaticFollowupAllowsKnowledgeCardsEncyclopediaAndTaskTrackingButNoLifecycleChanges() {
        for (String name : List.of("query_goals", "query_quests", "find_recipes", "item_info", "list_items",
                "list_inventory", "pack_info", "wiki_query", "mcmod_query", "find_cards", "show_card",
                "make_card", "track_quest", "create_quest"))
            assertTrue(PackPlanningController.permitsPlanningTool(name, new com.google.gson.JsonObject()), name);
        for (String name : List.of("complete_step", "claim_rewards", "abandon_quest", "delete_quest", "update_quest", "affinity"))
            assertFalse(PackPlanningController.permitsPlanningTool(name, new com.google.gson.JsonObject()), name);
        // The route's state is checked in code before planning (DESIGN_PLANNING_BRIEF): only select remains.
        assertTrue(PackPlanningController.permitsPlanningTool("pack_route", JsonParser.parseString("{\"action\":\"select\"}").getAsJsonObject()));
        for (String action : List.of("read", "begin", "save", "inspect", "edit", "delete", "pause", "resume"))
            assertFalse(PackPlanningController.permitsPlanningTool("pack_route", JsonParser.parseString("{\"action\":\"" + action + "\"}").getAsJsonObject()));
        // The workflow is in the planning rules; only saving the plan remains.
        assertTrue(PackPlanningController.permitsPlanningTool("goal_guidance", JsonParser.parseString("{\"action\":\"save\"}").getAsJsonObject()));
        for (String action : List.of("read", "inspect", "edit", "delete"))
            assertFalse(PackPlanningController.permitsPlanningTool("goal_guidance", JsonParser.parseString("{\"action\":\"" + action + "\"}").getAsJsonObject()));
        assertFalse(PackPlanningController.permitsPlanningTool("pack_route", JsonParser.parseString("{\"action\":null}").getAsJsonObject()));
    }
    @Test void automaticInitialTasksCannotGrantRewardsConsumeItemsOrPublishEmptySteps() {
        var args = JsonParser.parseString("{\"steps\":[{\"type\":\"collect\",\"target\":\"minecraft:stone\"}]}").getAsJsonObject();
        assertNull(PackPlanningController.initialTaskPolicyError(args));
        args.addProperty("rewards", "xp 30");
        assertTrue(PackPlanningController.initialTaskPolicyError(args).contains("rewards"));
        args.remove("rewards"); args.getAsJsonArray("steps").get(0).getAsJsonObject().addProperty("consume", true);
        assertTrue(PackPlanningController.initialTaskPolicyError(args).contains("consume"));
        args.getAsJsonArray("steps").get(0).getAsJsonObject().addProperty("consume", false);
        assertNull(PackPlanningController.initialTaskPolicyError(args));
        assertNotNull(PackPlanningController.initialTaskPolicyError(new com.google.gson.JsonObject()));
    }
    @Test void automaticCreateWithoutAuthorityDoesNotInvokeLocalWrite() {
        java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
        String refused = PackPlanningController.executeAutomaticQuestCreate(false, () -> {
            writes.incrementAndGet();
            return "local task was written";
        });
        assertTrue(refused.startsWith("Error:") && refused.contains("not created"), refused);
        assertEquals(0, writes.get(), "automatic preflight must reject before the local create tool runs");

        assertEquals("local task was written", PackPlanningController.executeAutomaticQuestCreate(true, () -> {
            writes.incrementAndGet();
            return "local task was written";
        }));
        assertEquals(1, writes.get());
    }

    @Test void environmentReportsMissingRunningAndSavedWithoutSummaryOrWorkingTokens(@TempDir Path root) throws Exception {
        CompanionState state = CompanionState.load(root.resolve("slot").toFile()); GoalSet set = set(); state.setGoals(new GoalProgress(set.id));
        var field = GoalRegistry.class.getDeclaredField("cache"); field.setAccessible(true); Object prior = field.get(null);
        field.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(set.id, set)));
        try {
            assertTrue(PackPlanningController.environmentContext(state, true).contains("saved_current_route=false; analysis_running=true"));
            var store = PackRouteTool.store(state); var before = store.snapshot();
            assertTrue(store.update(before.revision(), "SYNTHETIC_SUMMARY_MUST_NOT_ENTER_FLAGS", PackRouteTool.fingerprint(set), false));
            String flags = PackPlanningController.environmentContext(state, false);
            assertTrue(flags.contains("saved_current_route=true; analysis_running=false"));
            assertFalse(flags.contains("SYNTHETIC_SUMMARY")); assertFalse(flags.contains("analysis_token"));
            assertTrue(flags.contains("planning_paused=false")); assertFalse(flags.contains("每轮核实"));
            assertTrue(PackPlanningController.environmentContext(null, false).contains("saved_current_route=unknown"));
            state.setGoals(new GoalProgress("unavailable-set"));
            assertTrue(PackPlanningController.environmentContext(state, false).contains("saved_current_route=unknown"));
        } finally { field.set(null, prior); }
    }
}
