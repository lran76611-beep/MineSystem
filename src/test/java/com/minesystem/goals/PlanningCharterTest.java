package com.minesystem.goals;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The planning request's rules, tool declarations and progress summary (docs/HANDOFF_PLANNING_CHARTER.md). */
class PlanningCharterTest {
    private static JsonObject general(String name, String description) {
        JsonObject function = new JsonObject();
        function.addProperty("name", name);
        function.addProperty("description", description);
        function.add("parameters", new JsonObject());
        JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        tool.add("function", function);
        return tool;
    }

    @Test void planningSeesPackRouteAsSelectOnlyAndGoalGuidanceAsSaveOnly() {
        List<JsonObject> offered = PackPlanningController.modelTools(List.of(
                general("pack_route", "begin inspect write_chapter finish"),
                general("goal_guidance", "action=read returns the workflow"),
                general("query_goals", "read goals"),
                general("adjust_affinity", "not for planning")));
        assertEquals(3, offered.size());
        String route = offered.get(0).toString(), guidance = offered.get(1).toString();
        assertTrue(route.contains("\"enum\":[\"select\"]") && !route.contains("write_chapter"), route);
        assertTrue(guidance.contains("\"enum\":[\"save\"]") && !guidance.contains("returns the workflow"), guidance);
        assertTrue(guidance.contains("route_summary") && guidance.contains("600 字以内") && !guidance.contains("3000"), guidance);
        assertEquals("read goals", offered.get(2).getAsJsonObject("function").get("description").getAsString());
    }

    @Test void theRulesNameTheTwoDeliverablesTheOrderAndTheCheckmarkCase() {
        String rules = PackPlanningController.PLANNING_RULES;
        assertTrue(rules.contains("规划助手"));
        assertTrue(rules.contains("不能更换") && rules.contains("ftb_task"), rules);
        assertFalse(rules.contains("最多 3 次"), "lookups are not capped: tracing a recipe chain is the point");
        assertTrue(rules.contains("一、认章节") && rules.contains("二、按解锁状况确定下一步")
                && rules.contains("三、弄清楚怎么完成") && rules.contains("四、写计划和任务"), rules);
        assertTrue(rules.contains("一小段") && rules.contains("item_info") && rules.contains("make_card")
                && rules.contains("600 字以内"), rules);
        assertFalse(rules.contains("玩家"), "model-facing text says 用户");
    }

    @Test void checkmarkNodesInTheSegmentGetTheirOwnFtbTaskStep() {
        String rules = PackPlanningController.PLANNING_RULES;
        assertFalse(rules.contains("提醒用户读完去勾即可"), rules);
        assertFalse(rules.contains("说明页不是目标。像「挖矿」"), rules);
        assertTrue(rules.contains("每个勾选节点") && rules.contains("自己单独的 ftb_task 步骤")
                && rules.contains("不要把勾选折进别的步骤的说明里"), rules);
        assertTrue(rules.contains("每个都要有自己的 ftb_task 步骤"), rules);
        assertTrue(rules.contains("纯文字、不在这次规划链上的说明页不是目标"), rules);
    }

    @Test void theStatusSaysTheGoalIsFixedHowItCompletesAndWhatComesNext() {
        GoalSet set = new GoalSet();
        set.id = "charter";
        BaseGoal goal = new BaseGoal();
        goal.id = "goal-start";
        goal.title = "从此开始";
        BaseGoal.Completion checkmark = new BaseGoal.Completion();
        checkmark.type = com.minesystem.tasks.Step.FTB_TASK;
        checkmark.target = "51D08D5ED0A791B8";
        goal.completions = new java.util.ArrayList<>(List.of(checkmark));
        set.nodes.add(goal);
        GoalProgress progress = new GoalProgress(set.id);
        progress.routeGoalId = goal.id;

        String unsaved = PlanningBrief.status(null, set, progress, goal);
        assertTrue(unsaved.contains("「从此开始」[goal-start]") && unsaved.contains("不能更换") && unsaved.contains("前置都已完成"), unsaved);
        assertTrue(unsaved.contains("\"type\":\"ftb_task\",\"target\":\"51D08D5ED0A791B8\""), unsaved);
        assertTrue(unsaved.contains("执行计划：还没有保存") && unsaved.contains("下一步：保存执行计划，紧接着发布首个任务"), unsaved);

        progress.routeSummary = "先做工作台。";
        assertTrue(PlanningBrief.status(null, set, progress, goal).contains("下一步：发布首个任务"));

        String none = PlanningBrief.status(null, set, progress, null);
        assertTrue(none.contains("还没有选定") && none.contains("pack_route(action=select"), none);
        assertFalse(none.contains("建议选"), "the program does not pick the goal: " + none);
    }

    @Test void theRouteExcerptIsTheStageAroundTheCurrentGoalNotTheWholePack(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        PackRouteDraft draft = new PackRouteDraft("fp");
        assertNull(draft.excerpt(fixture.graph(), RouteFixture.G2, id -> false, 6), "nothing before all three steps");
        draft.write(1, fixture.graph(), map.toReal(RouteFixture.structureAliases()));
        draft.write(2, fixture.graph(), map.toReal(RouteFixture.mainLineAliases()));
        draft.write(3, fixture.graph(), RouteFixture.notesArgs());
        String excerpt = draft.excerpt(fixture.graph(), RouteFixture.G2, RouteFixture.G1::equals, 6);
        assertTrue(excerpt.contains("【当前阶段】开局起步") && excerpt.contains("【下一阶段】首领"), excerpt);
        assertTrue(excerpt.contains("【主线接下来】铁器时代[" + RouteFixture.G2 + "] → 击败首领"), excerpt);
        assertFalse(excerpt.contains("砍树["), "a goal already done is not ahead: " + excerpt);
        assertFalse(excerpt.contains("【关键瓶颈】") || excerpt.contains("【各章定位】"), "not the whole route: " + excerpt);
        assertTrue(excerpt.contains("【开局指引】"), excerpt);
    }
}
