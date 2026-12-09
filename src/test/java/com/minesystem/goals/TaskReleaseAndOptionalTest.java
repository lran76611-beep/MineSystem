package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Dropping the guidance task releases its goal (0.15.160), and optional nodes are marked for planning. */
class TaskReleaseAndOptionalTest {
    private static GoalSet set() {
        GoalSet set = new GoalSet(); set.id = "rel-pack";
        BaseGoal ore = new BaseGoal(); ore.id = "ore"; ore.title = "矿物"; ore.optional = Boolean.TRUE;
        BaseGoal ingot = new BaseGoal(); ingot.id = "ingot"; ingot.title = "矿物锭";
        set.nodes.add(ore); set.nodes.add(ingot);
        return set;
    }

    private static Quest quest(String set, String goal, String source) {
        Quest q = new Quest("q-" + goal, "task", "", source, ""); q.goalSetId = set; q.goalId = goal; return q;
    }

    private static CompanionState state(Path root, GoalProgress progress) {
        CompanionState state = CompanionState.load(root.toFile());
        state.setGoals(progress);
        return state;
    }

    @Test void abandoningTheCurrentGuidanceTaskReleasesAndSkipsItsGoal(@TempDir Path root) {
        GoalProgress progress = new GoalProgress("rel-pack");
        progress.routeGoalId = "ore"; progress.routeSummary = "plan for ore";
        CompanionState state = state(root, progress);
        assertTrue(GoalGuidanceSkill.releaseForAbandoned(state, quest("rel-pack", "ore", "ai")));
        assertEquals("", progress.routeGoalId);
        assertEquals("", progress.routeSummary);
        assertTrue(progress.isSkipped("ore"));
        GoalProgress reloaded = CompanionState.load(root.toFile()).goals();
        assertEquals("", reloaded.routeGoalId);
        assertTrue(reloaded.isSkipped("ore"), "the skip is persisted in goals.json");
    }

    @Test void otherTasksReleaseNothing(@TempDir Path root) {
        GoalProgress progress = new GoalProgress("rel-pack");
        progress.routeGoalId = "ore"; progress.routeSummary = "plan";
        CompanionState state = state(root, progress);
        assertFalse(GoalGuidanceSkill.releaseForAbandoned(state, quest("rel-pack", "ore", "player")), "not an ai task");
        assertFalse(GoalGuidanceSkill.releaseForAbandoned(state, quest("rel-pack", "ore", "ftb")));
        assertFalse(GoalGuidanceSkill.releaseForAbandoned(state, quest("rel-pack", "ingot", "ai")), "not the current goal");
        assertFalse(GoalGuidanceSkill.releaseForAbandoned(state, quest("other-set", "ore", "ai")), "another goal set");
        assertFalse(GoalGuidanceSkill.releaseForAbandoned(state, quest("rel-pack", "", "ai")), "no goal link");
        assertEquals("ore", progress.routeGoalId);
        assertEquals("plan", progress.routeSummary);
        assertTrue(progress.skippedGoals.isEmpty());
    }

    @Test void skippedGoalsRoundTripAndOldFilesLoadWithoutThem() {
        GoalProgress progress = new GoalProgress("rel-pack");
        progress.skippedGoals.add("ore"); progress.skippedGoals.add("x");
        GoalProgress loaded = GoalProgress.fromJson(progress.toJson());
        assertEquals(progress.skippedGoals, loaded.skippedGoals);
        JsonObject old = progress.toJson();
        old.remove("skippedGoals");
        GoalProgress legacy = GoalProgress.fromJson(old);
        assertTrue(legacy.skippedGoals.isEmpty());
        assertFalse(legacy.isSkipped("ore"));
    }

    @Test void releasingReopensPlanningWithANewKeyAndANeedForGuidance() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        progress.routeGoalId = "ore"; progress.routeSummary = "plan";
        var route = new PackRouteStore.Snapshot("Synthetic route", PackRouteTool.fingerprint(set), "revision", false);
        String before = PackPlanningController.readyKey(route, "graph", progress, "slot");
        var followups = new PackPlanningController.Gate();
        assertTrue(followups.claim(before, true, false, false, 0));
        followups.finish(before, 1, true);
        assertFalse(followups.claim(before, true, false, false, 900_000), "the finished key stays closed");
        Quest guidance = quest(set.id, "ore", "ai");
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of(guidance)));
        guidance.abandonedAt = 5L;
        assertTrue(progress.releaseCurrentGoal("ore"));
        String after = PackPlanningController.readyKey(route, "graph", progress, "slot");
        assertNotEquals(before, after, "skipping must reopen the follow-up gate");
        assertTrue(followups.claim(after, true, false, false, 2));
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of(guidance)),
                "no current goal and no live guidance task: planning is needed again");
    }

    @Test void theBriefMarksOptionalAndSkippedNodes() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        progress.skippedGoals.add("ore");
        String nodes = PlanningBrief.bearings(set, progress, null).nodes();
        String oreLine = nodes.lines().filter(l -> l.contains("[ore]")).findFirst().orElseThrow();
        String ingotLine = nodes.lines().filter(l -> l.contains("[ingot]")).findFirst().orElseThrow();
        assertTrue(oreLine.contains("｜可选"), oreLine);
        assertTrue(oreLine.contains("｜用户已跳过"), oreLine);
        assertFalse(ingotLine.contains("可选") || ingotLine.contains("已跳过"), ingotLine);
        String status = PlanningBrief.status(null, set, progress, null);
        assertTrue(status.contains("用户已跳过的目标") && status.contains("[ore]"), status);
    }

    @Test void planningRulesSkipOptionalAndSkippedNodes() {
        String rules = PackPlanningController.PLANNING_RULES;
        assertTrue(rules.contains("标了“可选”的节点"), rules);
        assertTrue(rules.contains("标了“用户已跳过”的节点"), rules);
        assertFalse(rules.contains("玩家"));
    }

    @Test void optionalFlagIsNotPartOfTheRouteFingerprint() {
        String plain = PackRouteTool.fingerprint(set());
        GoalSet flagged = set();
        flagged.nodes.get(0).optional = null;
        assertEquals(plain, PackRouteTool.fingerprint(flagged), "a flag set on a node must not stale a saved analysis");
        GoalSet otherFlag = set();
        otherFlag.nodes.get(1).optional = Boolean.TRUE;
        assertEquals(plain, PackRouteTool.fingerprint(otherFlag));
    }

    @Test void savingASkippedGoalExplicitlyUnskipsIt(@TempDir Path root) throws Exception {
        var cache = GoalRegistry.class.getDeclaredField("cache");
        cache.setAccessible(true);
        Object previous = cache.get(null);
        GoalSet set = set();
        cache.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(set.id, set)));
        try {
            GoalProgress progress = new GoalProgress(set.id);
            progress.skippedGoals.add("ore"); progress.skippedGoals.add("ingot");
            CompanionState state = state(root, progress);
            JsonObject args = new JsonObject();
            args.addProperty("goal_id", "ore"); args.addProperty("route_summary", "back to ore");
            assertEquals("路线摘要已保存。请检查已有任务，再按路线发布可验证的小步骤；不要重复发布。", GoalGuidanceSkill.save(state, args));
            assertEquals("ore", progress.routeGoalId);
            assertFalse(progress.isSkipped("ore"));
            assertTrue(progress.isSkipped("ingot"), "other skips are kept");
            assertFalse(CompanionState.load(root.toFile()).goals().isSkipped("ore"));
        } finally { cache.set(null, previous); }
    }

    @Test void chatPromptTellsTheModelToActWhenTheUserDropsTheTask() {
        var persona = new com.minesystem.persona.Persona(); persona.name = "offline";
        String prompt = com.minesystem.agent.PromptBuilder.build(persona, null, null);
        assertTrue(prompt.contains("用户要换掉或放弃当前任务时"), prompt);
        assertTrue(prompt.contains("不要只说“先放下”"));
        assertTrue(prompt.indexOf("query_quests", prompt.indexOf("用户要换掉或放弃当前任务时"))
                < prompt.indexOf("abandon_quest", prompt.indexOf("用户要换掉或放弃当前任务时")));
        assertTrue(prompt.contains("goal_guidance save") && prompt.contains("非可选"));
        assertTrue(new GoalGuidanceSkill().execute(null).contains("放弃当前引导任务会同时释放其目标"));
    }
}
