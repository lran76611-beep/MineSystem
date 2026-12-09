package com.minesystem.goals;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GoalGuidanceSkillTest {
    @Test void routePersistsWithoutBecomingCompletionEvidence() {
        GoalProgress progress = new GoalProgress("route");
        progress.routeGoalId = "g";
        progress.routeSummary = "先查配方，再收集矿石，最后合成。";
        GoalProgress loaded = GoalProgress.fromJson(progress.toJson());
        assertEquals("route", loaded.goalSetId);
        assertEquals("g", loaded.routeGoalId);
        assertEquals(progress.routeSummary, loaded.routeSummary);
        assertFalse(loaded.isCompleted("g"));
        assertTrue(GoalGuidanceSkill.context(loaded).contains("（进行中）"));
        loaded.complete("g");
        assertTrue(GoalGuidanceSkill.context(loaded).contains("（已完成）"));
    }
    @Test void workflowPlansPackRouteFirstAndKeepsTaskAndFtbAuthoritiesSeparate() {
        String workflow = new GoalGuidanceSkill().execute(null);
        assertTrue(workflow.indexOf("pack_route read") < workflow.indexOf("create_quest"));
        assertTrue(workflow.contains("整合包路线") && workflow.contains("发展路线分析"));
        assertTrue(workflow.contains("所有章节和目标的 inspect 页面"));
        assertTrue(workflow.contains("analysis_running"));
        assertTrue(workflow.contains("不在主对话 inspect/save"));
        assertTrue(workflow.contains("另开一次主对话"));
        assertTrue(workflow.contains("find_recipes 是配方的最终依据"));
        assertTrue(workflow.contains("查询覆盖不足不等于没有配方"));
        assertTrue(workflow.contains("只有没有当前目标时"));
        assertTrue(workflow.contains("pack_route pause"));
        assertTrue(workflow.contains("玩家明确选择的目标"));
        assertTrue(workflow.contains("自动路线分析不得用它代替 pack_route save"));
        assertTrue(workflow.contains("查询已有任务避免重复"));
        assertTrue(workflow.contains("任务都不是目标完成证据"));
        assertTrue(workflow.indexOf("query_quests") < workflow.indexOf("abandon_quest"));
        assertTrue(workflow.indexOf("abandon_quest") < workflow.indexOf("delete_quest"));
        assertTrue(workflow.indexOf("等待权威快照确认已放弃") < workflow.indexOf("delete_quest"));
        assertTrue(workflow.indexOf("delete_quest") < workflow.indexOf("等待权威快照确认原任务消失"));
        assertTrue(workflow.contains("用新 ID 创建替代任务"));
        assertTrue(workflow.contains("FTB 实际完成状态由服务器读取"));
        assertTrue(workflow.contains("ftb_task") && workflow.contains("ftb_quest"));
        assertTrue(workflow.contains("奖励是否可领取"));
        assertTrue(workflow.contains("FTB 奖励仍由 FTB 领取"));
        assertTrue(GoalGuidanceSkill.context(new GoalProgress()).contains("goal_guidance"));
    }
    @Test void missingCurrentSetDoesNotQueryOrSaveAgainstAnotherAvailableSet(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var cache = GoalRegistry.class.getDeclaredField("cache");
        cache.setAccessible(true);
        Object previous = cache.get(null);
        GoalSet other = new GoalSet(); other.id = "other";
        BaseGoal goal = new BaseGoal(); goal.id = "same-id"; goal.title = "Unrelated target";
        other.nodes.add(goal);
        cache.set(null, new java.util.LinkedHashMap<>(java.util.Map.of(other.id, other)));
        try {
            assertSame(other, GoalRegistry.get("missing"), "fixture exposes the fallback trap");
            var state = com.minesystem.state.CompanionState.load(root.toFile());
            state.setGoals(new GoalProgress("missing"));
            var args = new com.google.gson.JsonObject();
            args.addProperty("goal_id", "same-id"); args.addProperty("route_summary", "wrong plan");
            byte[] before = java.nio.file.Files.readAllBytes(root.resolve("goals.json"));
            assertEquals("There is no active goal line.", GoalTools.Query.execute(state, args));
            assertEquals("Error: unknown goal.", GoalGuidanceSkill.save(state, args));
            assertEquals("", state.goals().routeGoalId);
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(root.resolve("goals.json")));
        } finally { cache.set(null, previous); }
    }

}
