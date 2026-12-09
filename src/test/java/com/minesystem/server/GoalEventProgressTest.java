package com.minesystem.server;

import com.minesystem.conditions.Checks;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GoalEventProgressTest {
    @Test void eventAdvancementRequiresEveryConditionPrerequisitesAndNativeOwnership() {
        BaseGoal root = new BaseGoal();
        root.id = "root";
        root.branch = "route";
        BaseGoal.Completion craft = new BaseGoal.Completion();
        craft.type = Checks.CRAFT;
        craft.target = "minecraft:oak_planks";
        craft.amount = 2;
        BaseGoal.Completion manual = new BaseGoal.Completion();
        manual.type = Checks.MANUAL;
        root.completions = List.of(craft, manual);

        BaseGoal next = new BaseGoal();
        next.id = "next";
        next.requires.add("root");
        next.completion.type = Checks.KILL;
        next.completion.target = "minecraft:zombie";

        BaseGoal external = new BaseGoal();
        external.id = "external";
        external.ftbQuestId = "A1B2";
        external.completion.type = Checks.KILL;
        GoalSet set = new GoalSet();
        set.id = "set";
        set.nodes.addAll(List.of(root, next, external));
        GoalProgress progress = new GoalProgress(set.id);
        assertFalse(GoalAuthority.advance(progress, set, next, next.completion.key(), 1, false));

        assertTrue(GoalAuthority.advance(progress, set, root, craft.key(), 1, false));
        assertFalse(progress.isCompleted(root.id));
        assertTrue(GoalAuthority.advance(progress, set, root, craft.key(), 2, false));
        assertFalse(progress.isCompleted(root.id), "the manual condition remains outstanding");
        assertTrue(GoalAuthority.advance(progress, set, root, manual.key(), 1, true));
        assertTrue(progress.isCompleted(root.id));
        assertEquals("root", progress.chosen("route"));
        assertTrue(progress.available(set).contains(next));
        progress.ftbUnlocked.put(external.id, true);
        assertFalse(GoalAuthority.advance(progress, set, external, external.completion.key(), 1, false));
    }

    @Test void serverEventPathUsesOnlyTheSavedActiveSetAndSkipsFtbGoals() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/server/GoalAuthority.java"));
        assertTrue(source.contains("record.activeGoalSet"));
        assertTrue(source.contains("String saved = record.goalStates.get(set.id)"));
        assertTrue(source.contains("progress = new GoalProgress(set.id);"));
        assertFalse(source.contains("if (saved == null || saved.isBlank()) return false;"));
        assertTrue(source.contains("if (!set.id.equals(progress.goalSetId)) return false;"));
        assertTrue(source.contains("if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) continue;"));
        assertTrue(source.contains("ConditionEngine.wantsEvent(condition.type)"));
        assertTrue(source.contains("progress.recordCompletionActor(goal.id, QuestAuthority.completionActor(player))"));
    }
}
