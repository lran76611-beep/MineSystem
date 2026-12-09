package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Planning a light continuation of a finished segment (0.15.166). Field measurement: every guiding task
 * ticked started a full automatic planning run - the whole pack route in the system prompt, the chapter
 * table and every node of a chapter in the brief - about 245k prompt tokens over seven rounds, while the
 * previous plan's last line already said what comes next ("完成后：...接着做「铁板」").
 */
class PlanningContinuationTest {
    private static final String PLAN = "先做动力冲压机。完成后：回任务书勾「动力冲压机」，接着做「铁板」，再往下是焦炉→钢锭线";

    private static BaseGoal node(GoalSet set, String id, String title, String chapter, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id; goal.title = title; goal.chapter = chapter;
        goal.requires = new ArrayList<>(List.of(requires));
        set.nodes.add(goal);
        return goal;
    }

    /** 动力冲压机 finished; 铁板 and 焦炉 are the rest of its chapter, 钢锭 belongs to the next one. */
    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "continuation-pack";
        set.chapters.add(new GoalSet.Chapter("press-line", "工业", 0));
        set.chapters.add(new GoalSet.Chapter("steel-line", "钢铁", 1));
        node(set, "press", "动力冲压机", "press-line");
        node(set, "plate", "铁板", "press-line");
        node(set, "coke", "焦炉", "press-line", "plate");
        node(set, "decor", "装饰", "press-line").optional = Boolean.TRUE;
        node(set, "steel", "钢锭", "steel-line");
        return set;
    }

    /** The state the field report showed: the node just ticked, its plan still saved under it. */
    private static GoalProgress finished(GoalSet set) {
        GoalProgress progress = new GoalProgress(set.id);
        progress.completed.add("press");
        progress.routeGoalId = "press";
        progress.routeSummary = PLAN;
        return progress;
    }

    private static boolean doable(GoalSet set, GoalProgress progress, String id) {
        for (BaseGoal goal : progress.available(set)) if (id.equals(goal.id)) return true;
        return false;
    }

    @Test void aFinishedGoalWhosePlanIsSavedContinuesInItsOwnChapter() {
        GoalSet set = set();
        GoalProgress progress = finished(set);
        assertTrue(doable(set, progress, "plate"), "铁板 is doable: that is what makes a continuation possible");
        assertTrue(PlanningContinuation.applies(set, progress));
        assertEquals("press-line", PlanningContinuation.chapterId(set, progress));
    }

    @Test void aGoalThatIsStillCurrentHasNothingToContinue() {
        GoalSet set = set();
        GoalProgress progress = finished(set);
        progress.routeGoalId = "plate";
        assertTrue(doable(set, progress, "plate"));
        assertFalse(PlanningContinuation.applies(set, progress), "the selected goal is not finished yet");
    }

    @Test void withoutASavedPlanThereIsNothingToContinueFrom() {
        GoalSet set = set();
        GoalProgress progress = finished(set);
        progress.routeSummary = "   ";
        assertFalse(PlanningContinuation.applies(set, progress));
        progress.routeSummary = null;
        assertFalse(PlanningContinuation.applies(set, progress));
    }

    @Test void aChapterWhoseRemainingNodesAreAllBlockedIsNotContinued() {
        GoalSet set = new GoalSet();
        set.id = "blocked-pack";
        set.chapters.add(new GoalSet.Chapter("c1", "工业", 0));
        set.chapters.add(new GoalSet.Chapter("c2", "钢铁", 1));
        node(set, "press", "动力冲压机", "c1");
        node(set, "plate", "铁板", "c1", "steel");
        node(set, "steel", "钢锭", "c2");
        GoalProgress progress = new GoalProgress(set.id);
        progress.completed.add("press");
        progress.routeGoalId = "press";
        progress.routeSummary = PLAN;
        assertFalse(doable(set, progress, "plate"), "铁板 is blocked by another chapter's node");
        assertFalse(PlanningContinuation.applies(set, progress), "nothing doable is left in 工业");
    }

    @Test void onlyOptionalNodesLeftIsNotWorkToContinueWith() {
        GoalSet set = set();
        GoalProgress progress = finished(set);
        progress.completed.add("plate");
        progress.completed.add("coke");
        assertTrue(doable(set, progress, "decor"), "the optional node is available, which is not enough");
        assertFalse(PlanningContinuation.applies(set, progress));
    }

    @Test void theContinuationBriefCarriesThePreviousPlanAndItsChaptersUnlockPathOnly(@TempDir Path root) {
        GoalSet set = set();
        GoalProgress progress = finished(set);
        CompanionState state = CompanionState.load(root.toFile());
        state.setGoals(progress);
        List<String> reads = new ArrayList<>();
        String brief = PlanningBrief.buildContinuation(state, set, List.of(), List.of(), List.of(), (name, args) -> {
            reads.add(name + args);
            return "result of " + name;
        });
        assertTrue(brief.startsWith(PlanningBrief.HEADER), brief);
        assertTrue(brief.contains("## 上一段（已完成）：「动力冲压机」的执行计划"), brief);
        assertTrue(brief.contains("接着做「铁板」"), brief);
        assertTrue(brief.contains("「工业」解锁路径") && brief.contains("- 铁板｜可做"), brief);
        assertFalse(brief.contains("各章进度"), "the previous plan is the bearings now: " + brief);
        assertFalse(brief.contains("全部节点"), "no chapter's whole node list: " + brief);
        assertEquals(List.of("query_quests{}", "list_inventory{}", "find_cards{\"query\":\"工业 铁板 焦炉\"}"), reads);
    }

    @Test void theContinuationGuidanceRidesInTheOneRuleSetSayUserAndKeepTheQuestConstraints() {
        // 0.15.167: one rule set for both modes, so the system prompt (the cached prefix) never changes shape.
        String rules = PackPlanningController.PLANNING_RULES;
        String section = rules.substring(rules.indexOf("## 接着上一段时"));
        assertTrue(section.startsWith("## 接着上一段时"), section);
        assertFalse(section.contains("玩家"), "model-facing text says 用户");
        assertTrue(section.contains("【上一段（已完成）】") && section.contains("完成后") && section.contains("解锁路径"),
                section);
        assertTrue(section.contains("pack_route") && section.contains("find_recipes") && section.contains("create_quest"),
                section);
        assertTrue(section.contains("只查还缺的"), section);
        assertFalse(section.contains("## 你要交付的"), "the section ends where the four steps begin: " + section);
        assertTrue(rules.contains("consume") && rules.contains("ftb_task"), "the task constraints are unchanged");
        assertTrue(rules.contains("只依据工具的真实回执"), rules);
    }
}
