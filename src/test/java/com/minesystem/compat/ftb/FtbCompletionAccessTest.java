package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FtbCompletionAccessTest {
    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "ftb-completion";
        BaseGoal goal = new BaseGoal();
        goal.id = "node";
        goal.ftbQuestId = "A1";
        BaseGoal.Completion checkmark = new BaseGoal.Completion();
        checkmark.type = Step.FTB_TASK;
        checkmark.target = "B2";
        checkmark.amount = 1;
        checkmark.originalType = "checkmark";
        goal.completions.add(checkmark);
        set.nodes.add(goal);
        return set;
    }

    private static Quest quest(GoalSet set) {
        Quest quest = new Quest("q", "Task", "", "ai", "");
        quest.goalSetId = set.id;
        quest.goalId = "node";
        return quest;
    }

    public static final class NativeTaskType {
        private final String id;
        NativeTaskType(String id) { this.id = id; }
        public net.minecraft.resources.ResourceLocation getTypeId() {
            return new net.minecraft.resources.ResourceLocation(id);
        }
    }
    public static final class NativeTask {
        private final NativeTaskType type;
        NativeTask(String id) { type = new NativeTaskType(id); }
        public NativeTaskType getType() { return type; }
    }
    public static final class OpaqueTypeStub { }

    @Test void availableNativeTaskTypeMustMatchCheckmark() {
        assertTrue(FtbCompletionAccess.checkmarkTypeIfAvailable(new NativeTask("ftbquests:checkmark")));
        assertFalse(FtbCompletionAccess.checkmarkTypeIfAvailable(new NativeTask("ftbquests:fluid")),
                "a visible, non-checkmark native type must fail closed");
        assertFalse(FtbCompletionAccess.checkmarkTypeIfAvailable(new OpaqueTypeStub()),
                "unavailable native type information cannot establish checkmark identity");
    }

    @Test void nativeTaskTypeUsesItsRegisteredIdRatherThanObjectText() {
        NativeTask task = new NativeTask("ftbquests:checkmark");
        assertFalse(task.getType().toString().contains("checkmark"));
        assertTrue(FtbCompletionAccess.checkmarkTypeIfAvailable(task),
                "FTB TaskType exposes getTypeId and does not override Object.toString");
        assertFalse(FtbCompletionAccess.checkmarkTypeIfAvailable(new NativeTask("another:checkmark")));
        assertFalse(FtbCompletionAccess.checkmarkTypeIfAvailable(new NativeTask("ftbquests:checkmark_extra")));
    }

    @Test void taskAndWholeQuestUseIndependentAffirmativeEvidence() {
        var task = new FtbStepBinding.Binding("A1", "B2", FtbStepBinding.Kind.TASK, false);
        var wholeQuest = new FtbStepBinding.Binding("A1", null, FtbStepBinding.Kind.QUEST, false);

        assertTrue(FtbCompletionAccess.satisfied(task,
                new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true))));
        assertFalse(FtbCompletionAccess.satisfied(wholeQuest,
                new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true))),
                "a completed subtask does not manufacture whole-quest completion");
        assertTrue(FtbCompletionAccess.satisfied(wholeQuest,
                new FtbCompletionAccess.Snapshot(true, true, Map.of())));
        assertFalse(FtbCompletionAccess.satisfied(task,
                new FtbCompletionAccess.Snapshot(true, true, Map.of("B2", false))));
        assertFalse(FtbCompletionAccess.satisfied(task,
                new FtbCompletionAccess.Snapshot(null, null, Map.of())));
        assertFalse(FtbCompletionAccess.satisfied(task,
                new FtbCompletionAccess.Snapshot(true, false, Map.of("B2", true))),
                "native locked state fails closed");
    }

    @Test void unknownAndLockedTaskSnapshotsNeverSelectBoundSteps() {
        GoalSet set = set();
        Quest quest = quest(set);
        Step task = new Step("task", Step.FTB_TASK, "B2", 1, "");
        Step whole = new Step("whole", Step.FTB_QUEST, "A1", 1, "");
        quest.steps.add(task);
        quest.steps.add(whole);

        assertTrue(FtbCompletionAccess.completedSteps(quest, set,
                new FtbCompletionAccess.Snapshot(null, null, Map.of())).isEmpty());
        assertTrue(FtbCompletionAccess.completedSteps(quest, set,
                new FtbCompletionAccess.Snapshot(true, false, Map.of("B2", true))).isEmpty());
        assertEquals(List.of(task), FtbCompletionAccess.completedSteps(quest, set,
                new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true))),
                "task evidence is usable while another native task keeps the quest incomplete");
    }

    @Test void onlyPreciseNativeBindingsAreSelectedByTheLiveDecisionSeam() {
        GoalSet set = set();
        Quest quest = quest(set);
        Step task = new Step("task", Step.FTB_TASK, "B2", 1, "");
        Step wrongTask = new Step("wrong", Step.FTB_TASK, "C3", 1, "");
        Step legacy = new Step("legacy", Step.CUSTOM, "", 1, "old imported checkmark");
        legacy.sourceId = "000b2";
        Step textOnly = new Step("text", Step.CUSTOM, "", 1, "click the FTB button");
        Step objective = new Step("objective", Step.COLLECT, "minecraft:stone", 1, "");
        quest.steps.addAll(List.of(task, wrongTask, legacy, textOnly, objective));

        var snapshot = new FtbCompletionAccess.Snapshot(false, true, Map.of("B2", true));
        assertEquals(List.of(task, legacy), FtbCompletionAccess.completedSteps(quest, set, snapshot));
        assertFalse(textOnly.isDone());
        assertFalse(objective.isDone());
    }

    @Test void unavailablePlayerAndNullNativeDataRemainUnknown() {
        BaseGoal goal = set().node("node");
        var snapshot = FtbCompletionAccess.read(null, goal, List.of("B2"));
        assertNull(snapshot.completed());
        assertNull(snapshot.unlocked());
        assertTrue(snapshot.tasks().isEmpty());
        assertFalse(FtbCompletionAccess.satisfied(
                new FtbStepBinding.Binding("A1", "B2", FtbStepBinding.Kind.TASK, false), snapshot));
        assertNull(FtbRewardAccess.read(null, goal).completed());
    }

    @Test void nullTaskEntriesArePreservedAsUnknownNotAsCompletion() {
        Map<String, Boolean> tasks = new HashMap<>();
        tasks.put("B2", null);
        var snapshot = new FtbCompletionAccess.Snapshot(false, true, tasks);
        assertFalse(FtbCompletionAccess.satisfied(
                new FtbStepBinding.Binding("A1", "B2", FtbStepBinding.Kind.TASK, false), snapshot));
    }
}
