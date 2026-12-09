package com.minesystem.goals;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** What automatic planning may publish and where it points the user next (docs/HANDOFF_0_15_149.md). */
class PlanningTaskPolicyTest {
    @Test void aStepTheGameCannotCheckIsRefused() {
        String custom = PackPlanningController.initialTaskPolicyError(JsonParser.parseString(
                "{\"steps\":[{\"type\":\"custom\",\"desc\":\"打开任务书读完说明\"},{\"type\":\"ftb_task\",\"target\":\"488F3C92D7BEDBB4\",\"amount\":1,\"consume\":false}]}")
                .getAsJsonObject());
        assertNotNull(custom);
        assertTrue(custom.contains("custom") && custom.contains("任务说明"), custom);
        assertNotNull(PackPlanningController.initialTaskPolicyError(JsonParser.parseString(
                "{\"steps\":[{\"desc\":\"没写类型\"}]}").getAsJsonObject()), "a step without a type is custom");
        assertNull(PackPlanningController.initialTaskPolicyError(JsonParser.parseString(
                "{\"steps\":[{\"type\":\"craft\",\"target\":\"minecraft:crafting_table\"},{\"type\":\"ftb_task\",\"target\":\"488F3C92D7BEDBB4\",\"consume\":false}]}")
                .getAsJsonObject()));
        String filterErr = PackPlanningController.initialTaskPolicyError(JsonParser.parseString(
                "{\"steps\":[{\"type\":\"collect\",\"target\":\"itemfilters:tag\"}]}")
                .getAsJsonObject());
        assertNotNull(filterErr, "filter placeholder targets must be rejected in automatic initial tasks");
        assertTrue(filterErr.contains("itemfilters:tag"), filterErr);
        assertNull(PackPlanningController.initialTaskPolicyError(JsonParser.parseString(
                "{\"steps\":[{\"type\":\"collect\",\"target\":\"#minecraft:logs\",\"amount\":8},{\"type\":\"collect\",\"target\":\"gtceu:lv_mixer|ctnhcore:mechanical_mixer\"}]}")
                .getAsJsonObject()));
        assertTrue(PackPlanningController.PLANNING_RULES.contains("没法检测的事不写成步骤"));
    }

    private static BaseGoal goal(String id, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        goal.requires.addAll(List.of(requires));
        return goal;
    }

    private static BaseGoal in(String chapter, BaseGoal goal) {
        goal.chapter = chapter;
        return goal;
    }

    @Test void theBriefShowsTheLastTickedMainLineChapterNotTheTutorial() {
        GoalSet set = new GoalSet();
        set.id = "bearings";
        set.chapters.add(new GoalSet.Chapter("caves", "原始人", 0));
        set.chapters.add(new GoalSet.Chapter("intro", "存在即被感知", 1));
        BaseGoal flint = in("caves", goal("flint", "start"));
        flint.desc = "有很多你熟悉的东西需要燧石来合成";
        BaseGoal.Completion collect = new BaseGoal.Completion();
        collect.type = "collect"; collect.target = "minecraft:flint"; collect.amount = 4;
        flint.completions = new java.util.ArrayList<>(List.of(collect));
        set.nodes.addAll(List.of(in("caves", goal("start")), flint, in("caves", goal("table", "flint")),
                in("intro", goal("emi")), in("intro", goal("gt"))));
        GoalProgress progress = new GoalProgress(set.id);
        progress.completed.addAll(List.of("start", "emi", "gt"));
        PackRouteDraft.Structure structure = new PackRouteDraft.Structure(
                java.util.Map.of("caves", "主线", "intro", "教程"),
                List.of(new PackRouteDraft.Stage("开荒", List.of("caves", "intro"), "table", "")));

        PlanningBrief.Bearings b = PlanningBrief.bearings(set, progress, structure);
        assertEquals("原始人", b.chapterTitle(), "tutorial ticks are not progress");
        assertTrue(b.chapters().contains("- 原始人｜主线｜开荒｜完成 1/3｜可做 1 ← 最近打勾的主线章节"), b.chapters());
        assertTrue(b.chapters().contains("- 存在即被感知｜教程｜开荒｜完成 2/2｜可做 0 ← 最近打勾"), b.chapters());
        assertTrue(b.nodes().contains("- [可做] flint [flint]｜collect minecraft:flint×4｜前置：start｜有很多你熟悉的东西需要燧石来合成"), b.nodes());
        assertTrue(b.nodes().contains("- [未解锁] table [table]"), b.nodes());
        assertTrue(b.recent().endsWith("- gt（存在即被感知）"), b.recent());
    }

    @Test void aPlannedStretchHoldsTheNextPlanUntilItsCheckableStepsAreDone() {
        GoalSet set = new GoalSet();
        set.id = "stretch";
        set.nodes.addAll(List.of(goal("flint"), goal("table", "flint")));
        GoalProgress progress = new GoalProgress(set.id);
        progress.routeGoalId = "flint";
        progress.completed.add("flint");
        com.minesystem.tasks.Quest quest = new com.minesystem.tasks.Quest("q", "燧石到木镐", "", "ai", "");
        quest.goalSetId = set.id;
        quest.goalId = "flint";
        com.minesystem.tasks.Step craft = new com.minesystem.tasks.Step();
        craft.type = "craft"; craft.target = "minecraft:crafting_table";
        quest.steps.add(craft);
        assertFalse(PackPlanningController.needsGuidance(set, progress, List.of(quest)), "the stretch is not finished");
        craft.status = com.minesystem.tasks.Step.DONE;
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of(quest)));
        com.minesystem.tasks.Step custom = new com.minesystem.tasks.Step();
        custom.type = "custom";
        quest.steps.add(custom);
        assertTrue(PackPlanningController.needsGuidance(set, progress, List.of(quest)),
                "a step nobody can tick does not hold planning");
    }

    @Test void onlyAllCheckmarkGoalsAreCompletedByHand() {
        BaseGoal page = goal("page");
        BaseGoal.Completion checkmark = new BaseGoal.Completion();
        checkmark.type = com.minesystem.tasks.Step.FTB_TASK;
        checkmark.originalType = "checkmark";
        page.completions = new java.util.ArrayList<>(List.of(checkmark));
        assertTrue(page.completedByHand());
        BaseGoal.Completion item = new BaseGoal.Completion();
        item.type = "collect";
        item.target = "minecraft:iron_ingot";
        page.completions.add(item);
        assertFalse(page.completedByHand(), "a goal that also asks for items is not only a click");
        BaseGoal plain = goal("plain");
        plain.completions = new java.util.ArrayList<>(List.of(item));
        assertFalse(plain.completedByHand());
    }
}
