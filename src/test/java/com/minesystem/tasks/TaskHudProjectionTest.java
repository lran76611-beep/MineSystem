package com.minesystem.tasks;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskHudProjectionTest {
    @Test
    void projectsPreviousCurrentAndNextIncludingManualStepsAndRecordedProgress() {
        Quest quest = quest("q1");
        Step previous = step("previous", Step.COLLECT, 3, "Already done");
        previous.status = Step.DONE;
        Step current = step("current", Step.CUSTOM, 1, "Talk to the guide");
        Step next = step("next", Step.COLLECT, 10, "Gather stone");
        next.progress = 4;
        Step later = step("later", Step.CRAFT, 2, "Make tools");
        quest.steps.addAll(List.of(previous, current, next, later));

        TaskHudProjection projection = TaskHudProjection.from(quest, false);
        assertEquals(1, projection.currentIndex());
        assertEquals(1, projection.doneCount());
        assertEquals(4, projection.totalCount());
        assertEquals(List.of(0, 1, 2), projection.steps().stream().map(TaskHudProjection.StepView::index).toList());
        assertTrue(projection.steps().get(0).done());
        assertEquals(3, projection.steps().get(0).progress(), "completed status carries its real completed count");
        assertEquals(3, projection.steps().get(0).count());
        assertFalse(projection.steps().get(1).done());
        assertTrue(projection.steps().get(1).label().contains("Talk to the guide"));
        assertEquals("Talk to the guide", projection.steps().get(1).label(), "the player's wording, no [type] tag");
        assertFalse(projection.steps().get(1).hasProgress(), "manual steps have no invented numeric progress");
        assertEquals(4, projection.steps().get(2).progress());
        assertEquals(10, projection.steps().get(2).count());
        assertTrue(projection.steps().get(2).hasProgress());
        assertFalse(projection.progressComplete());
        assertEquals(1, projection.remainingAfterWindow(), "the card can say how many real steps follow");
    }

    @Test
    void projectionWindowMovesWithTheFirstUnfinishedStep() {
        Quest quest = quest("q-window");
        for (int i = 0; i < 6; i++) {
            Step step = step("s" + i, Step.CUSTOM, 1, "Step " + i);
            if (i < 3) step.status = Step.DONE;
            quest.steps.add(step);
        }
        TaskHudProjection projection = TaskHudProjection.from(quest, false);
        assertEquals(3, projection.currentIndex());
        assertEquals(List.of(2, 3, 4), projection.steps().stream().map(TaskHudProjection.StepView::index).toList());
    }

    @Test
    void completeProgressDoesNotImplyServerSettlementAndSettledTasksRetainTheirLastSteps() {
        Quest quest = quest("q-complete");
        for (int i = 0; i < 4; i++) {
            Step step = step("s" + i, Step.CUSTOM, 1, "Finished " + i);
            step.status = Step.DONE;
            quest.steps.add(step);
        }

        TaskHudProjection progressOnly = TaskHudProjection.from(quest, false);
        assertEquals(-1, progressOnly.currentIndex());
        assertTrue(progressOnly.progressComplete());
        assertFalse(progressOnly.settled(), "all completed steps wait for authoritative settlement evidence");
        assertEquals(List.of(1, 2, 3), progressOnly.steps().stream().map(TaskHudProjection.StepView::index).toList());

        quest.doneAt = 1_700_000_000_000L;
        TaskHudProjection unconfirmed = TaskHudProjection.from(quest, false);
        assertFalse(unconfirmed.settled(), "a local doneAt value is not itself server confirmation");
        TaskHudProjection settled = TaskHudProjection.from(quest, true);
        assertTrue(settled.settled());
        assertTrue(settled.progressComplete());
        assertEquals(progressOnly.steps().stream().map(TaskHudProjection.StepView::index).toList(),
                settled.steps().stream().map(TaskHudProjection.StepView::index).toList());

        assertFalse(TaskHudProjection.from(quest("empty"), false).progressComplete(),
                "an empty task is not silently complete");
        Quest abandoned = quest("abandoned");
        abandoned.abandonedAt = 1_700_000_000_001L;
        assertNull(TaskHudProjection.from(abandoned, false));
    }

    @Test
    void titleAndStepLabelsAreBoundedByUnicodeCodePoints() {
        Quest quest = quest("unicode");
        quest.title = "😀".repeat(TaskHudProjection.TITLE_CODE_POINT_LIMIT + 10);
        quest.steps.add(step("s1", Step.CUSTOM, 1,
                "界".repeat(TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT + 20)));

        TaskHudProjection projection = TaskHudProjection.from(quest, false);
        String title = projection.title();
        String label = projection.steps().get(0).label();
        assertEquals(TaskHudProjection.TITLE_CODE_POINT_LIMIT,
                title.codePointCount(0, title.length()));
        assertEquals(TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT,
                label.codePointCount(0, label.length()));
        assertTrue(label.endsWith("…"), "long descriptions are truncated");
        assertEquals("😀".repeat(TaskHudProjection.TITLE_CODE_POINT_LIMIT - 1) + "…", title);
    }

    @Test
    void onlyTheCurrentStepCarriesItsRequirementAndTheRowStaysWithinTheLabelLimit() {
        Quest quest = quest("q-need");
        Step previous = step("s1", Step.CUSTOM, 1, "Talk to the guide");
        previous.status = Step.DONE;
        Step current = new Step("s2", Step.SMELT, "minecraft:copper_ingot", 16,
                "背包粗黄铜矿×24 全丢熔炉烧成 minecraft:copper_ingot（只需 16，多的留着）");
        Step later = new Step("s3", Step.SMELT, "minecraft:iron_ingot", 16, "minecraft:iron_ingot 全烧成铁锭");
        quest.steps.addAll(List.of(previous, current, later));

        TaskHudProjection projection = TaskHudProjection.from(quest, false, q -> null);
        assertEquals("", projection.steps().get(0).need(), "a finished row states no requirement");
        String need = projection.steps().get(1).need();
        assertTrue(need.contains("minecraft:copper_ingot ×16"), need);
        assertTrue(need.codePointCount(0, need.length()) <= TaskHudProjection.STEP_NEED_CODE_POINT_LIMIT, need);
        assertEquals("", projection.steps().get(2).need(), "only the current row is spelled out");

        String label = projection.steps().get(1).label();
        String row = TaskHudProjection.withNeed(label, need, 200);
        assertTrue(row.startsWith(label), row);
        assertTrue(row.contains(" · " + need), row);
        String bounded = TaskHudProjection.withNeed(label, need, TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT);
        assertTrue(bounded.startsWith(label) && bounded.contains(" · "), bounded);
        assertTrue(bounded.codePointCount(0, bounded.length()) <= TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT, bounded);
        assertEquals("short", TaskHudProjection.withNeed("short", "", 80), "nothing to add adds nothing");

        String crowded = TaskHudProjection.withNeed("界".repeat(60), "收集 铁锭 ×16、烧炼 铜锭 ×16", 80);
        assertTrue(crowded.codePointCount(0, crowded.length()) <= TaskHudProjection.STEP_LABEL_CODE_POINT_LIMIT, crowded);
        assertTrue(crowded.endsWith("…"), "the requirement is what gets shortened: " + crowded);
        assertTrue(crowded.startsWith("界".repeat(60)), crowded);
    }

    @Test
    void anFtbCurrentStepNeedsItsGoalsConditionsAndSaysNothingWithoutALookup() {
        Quest quest = quest("q-ftb");
        quest.goalSetId = "route-ingots";
        quest.goalId = "goal-ingots";
        quest.steps.add(new Step("s1", Step.FTB_QUEST, "5BA86B01337A91D5", 1, "回任务书确认「矿物锭」"));
        com.minesystem.goals.BaseGoal goal = new com.minesystem.goals.BaseGoal();
        goal.id = "goal-ingots";
        goal.ftbQuestId = "5BA86B01337A91D5";
        for (String[] pair : new String[][]{{Step.SMELT, "minecraft:iron_ingot"}, {Step.SMELT, "minecraft:copper_ingot"}}) {
            com.minesystem.goals.BaseGoal.Completion completion = new com.minesystem.goals.BaseGoal.Completion();
            completion.type = pair[0];
            completion.target = pair[1];
            completion.amount = 16;
            goal.completions.add(completion);
        }

        String need = TaskHudProjection.from(quest, false, q -> goal).steps().get(0).need();
        assertTrue(need.contains("minecraft:iron_ingot ×16"), need);
        assertTrue(need.contains("minecraft:copper_ingot ×16"), need);
        assertFalse(need.contains("5BA86B01337A91D5"), needle(need));
        assertEquals("", TaskHudProjection.from(quest, false).steps().get(0).need(),
                "without a lookup an FTB step says nothing rather than showing its id");
    }

    @Test
    void goalSetProjectionExposesCleanDescriptionAndFtbChapterQuestLocation() {
        com.minesystem.goals.GoalSet set = new com.minesystem.goals.GoalSet();
        set.id = "cnh";
        set.chapters.add(new com.minesystem.goals.GoalSet.Chapter("ch_intro", "新地平线", 0));
        com.minesystem.goals.BaseGoal welcome = new com.minesystem.goals.BaseGoal();
        welcome.id = "welcome";
        welcome.title = "欢迎来到CTNH!";
        welcome.chapter = "ch_intro";
        welcome.ftbQuestId = "1B4FFE71B4C66E14";
        com.minesystem.goals.BaseGoal.Completion check = new com.minesystem.goals.BaseGoal.Completion();
        check.type = Step.FTB_TASK;
        check.target = "5CE79CE60BD5FC4D";
        check.originalType = "checkmark";
        welcome.completions.add(check);
        set.nodes.add(welcome);

        Quest quest = quest("q-structured");
        quest.goalSetId = "cnh";
        quest.goalId = "welcome";
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:andesite", 4, "采安山岩×4"));
        quest.steps.add(new Step("s2", Step.FTB_TASK, "5CE79CE60BD5FC4D", 1, "点击任务书完成开局确认"));

        TaskHudProjection proj = TaskHudProjection.fromGoalSet(quest, false, id -> "cnh".equals(id) ? set : null);
        TaskHudProjection.StepView first = proj.steps().get(0);
        assertEquals("采安山岩×4", first.description(), "Line 1 stays pure description without inline target");
        assertTrue(first.need().contains("minecraft:andesite ×4"), "Line 2 carries concrete target: " + first.need());
        assertFalse(first.requiresConfirm());
        assertEquals("", first.ftbLocation());

        TaskHudProjection.StepView confirm = proj.steps().get(1);
        assertTrue(confirm.requiresConfirm());
        assertTrue(confirm.ftbLocation().contains("新地平线"), "chapter title included: " + confirm.ftbLocation());
        assertTrue(confirm.ftbLocation().contains("欢迎来到CTNH!"), "quest title included: " + confirm.ftbLocation());
        assertFalse(confirm.ftbLocation().contains("5CE79CE60BD5FC4D"), "never leak raw FTB task id");
    }

    @Test
    void deckProjectionShowsUpToSevenStepsCenteredAroundCurrentAndExposesRewards() {
        Quest small = quest("q-deck-small");
        small.reward = "铁锭 ×8";
        for (int i = 0; i < 5; i++) {
            Step s = step("s" + i, Step.CUSTOM, 1, "Step " + i);
            if (i < 2) s.status = Step.DONE;
            small.steps.add(s);
        }
        TaskHudProjection smallDeck = TaskHudProjection.fromDeck(small, false, null, 7);
        assertNotNull(smallDeck);
        assertEquals(List.of(0, 1, 2, 3, 4), smallDeck.steps().stream().map(TaskHudProjection.StepView::index).toList());
        assertEquals(0, smallDeck.remainingAfterWindow());
        assertEquals(List.of("铁锭 ×8"), smallDeck.rewards());

        Quest large = quest("q-deck-large");
        large.rewards.add(new Reward("r1", Reward.TEXT, "", 1, "经验 ×50"));
        large.rewards.add(new Reward("r2", Reward.TEXT, "", 1, "铜币 ×20"));
        for (int i = 0; i < 10; i++) {
            Step s = step("s" + i, Step.CUSTOM, 1, "Step " + i);
            if (i < 5) s.status = Step.DONE;
            large.steps.add(s);
        }
        TaskHudProjection largeDeck = TaskHudProjection.fromDeck(large, false, null, 7);
        assertNotNull(largeDeck);
        assertEquals(5, largeDeck.currentIndex());
        assertEquals(List.of(2, 3, 4, 5, 6, 7, 8),
                largeDeck.steps().stream().map(TaskHudProjection.StepView::index).toList());
        assertEquals(1, largeDeck.remainingAfterWindow());
        assertEquals(List.of("经验 ×50", "铜币 ×20"), largeDeck.rewards());
    }

    private static String needle(String text) {
        return "the quest id must not be the requirement: " + text;
    }

    private static Quest quest(String id) {
        return new Quest(id, id, "", "ai", "");
    }

    private static Step step(String id, String type, int amount, String label) {
        return new Step(id, type, "", amount, label);
    }
}
