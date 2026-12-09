package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FtbStepBindingTest {
    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "ftb-test";
        BaseGoal goal = new BaseGoal();
        goal.id = "g1";
        goal.ftbQuestId = "00000000000000A1";
        BaseGoal.Completion checkmark = new BaseGoal.Completion();
        checkmark.type = Step.FTB_TASK;
        checkmark.target = "00000000000000B2";
        checkmark.amount = 1;
        checkmark.originalType = "checkmark";
        goal.completions.add(checkmark);
        set.nodes.add(goal);
        return set;
    }

    private static Quest quest(GoalSet set) {
        Quest quest = new Quest("q", "Task", "", "ai", "");
        quest.goalSetId = set.id;
        quest.goalId = "g1";
        return quest;
    }

    @Test void normalizesOnlyNonzeroUnsignedHexIds() {
        assertEquals("A", FtbStepBinding.normalizeId("000a"));
        assertEquals("FFFFFFFFFFFFFFFF", FtbStepBinding.normalizeId("ffffffffffffffff"));
        for (String invalid : new String[]{null, "", "0", "0000", " 1", "1 ", "+1", "-1",
                "10000000000000000", "not-an-id", "Ａ"})
            assertNull(FtbStepBinding.normalizeId(invalid), String.valueOf(invalid));
    }

    @Test void bindsOnlyExactGoalAndImportedCheckmarkIdentity() {
        GoalSet set = set();
        Quest quest = quest(set);
        Step task = new Step("s1", Step.FTB_TASK, "b2", 1, "");
        var binding = FtbStepBinding.binding(quest, task, set);
        assertNotNull(binding);
        assertEquals("A1", binding.questId());
        assertEquals("B2", binding.taskId());
        assertEquals(FtbStepBinding.Kind.TASK, binding.kind());

        Step differentlyCased = new Step("s-uppercase", Step.CUSTOM, "B2", 1, "");
        differentlyCased.type = " FTB_TASK ";
        assertTrue(FtbStepBinding.isNewFtbType(differentlyCased));
        assertNotNull(FtbStepBinding.binding(quest, differentlyCased, set));
        assertTrue(FtbStepBinding.isExternallyOwned(quest, differentlyCased, set));
        assertNull(FtbStepBinding.binding(quest, new Step("s2", Step.FTB_TASK, "C3", 1, ""), set));
        assertNull(FtbStepBinding.binding(quest, new Step("s3", Step.FTB_TASK, "B2", 2, ""), set));
        Step consuming = new Step("s4", Step.FTB_TASK, "B2", 1, "");
        consuming.consume = true;
        assertNull(FtbStepBinding.binding(quest, consuming, set));
        assertNull(FtbStepBinding.binding(quest, task, new GoalSet()));
    }

    @Test void wholeQuestAndLegacyAliasesNeedPreciseBindings() {
        GoalSet set = set();
        Quest quest = quest(set);
        Step whole = new Step("s1", Step.FTB_QUEST, "a1", 1, "");
        assertEquals(FtbStepBinding.Kind.QUEST, FtbStepBinding.binding(quest, whole, set).kind());
        assertNull(FtbStepBinding.binding(quest, new Step("s2", Step.FTB_QUEST, "B2", 1, ""), set));

        for (String alias : new String[]{Step.CUSTOM, Step.CHAT, "manual"}) {
            Step legacy = new Step("s3", alias, "", 1, "old imported step");
            legacy.sourceId = "000b2";
            var binding = FtbStepBinding.binding(quest, legacy, set);
            assertNotNull(binding, alias);
            assertTrue(binding.legacy());
            assertTrue(FtbStepBinding.isExternallyOwned(quest, legacy, set));
        }
        Step textOnly = new Step("s4", Step.CUSTOM, "", 1, "click the FTB button");
        assertNull(FtbStepBinding.binding(quest, textOnly, set));
        assertFalse(FtbStepBinding.isExternallyOwned(quest, textOnly, set));
        Step forged = new Step("s5", Step.CUSTOM, "B2", 1, "");
        forged.sourceId = "not-hex";
        assertNull(FtbStepBinding.binding(quest, forged, set));
        assertNull(FtbStepBinding.binding(quest, new Step("s6", Step.COLLECT, "B2", 1, ""), set));
    }

    @Test void malformedLegacyAliasesCannotAcquireExternalOwnership() {
        GoalSet set = set();
        Quest quest = quest(set);
        for (String alias : new String[]{Step.CUSTOM, Step.CHAT, "manual"}) {
            Step legacy = new Step("legacy", alias, "", 1, "old imported step");
            legacy.sourceId = "000b2";
            legacy.amount = 2;
            assertNull(FtbStepBinding.binding(quest, legacy, set));
            assertFalse(FtbStepBinding.isExternallyOwned(quest, legacy, set), alias + " amount");
            legacy.amount = 1;
            legacy.consume = true;
            assertNull(FtbStepBinding.binding(quest, legacy, set));
            assertFalse(FtbStepBinding.isExternallyOwned(quest, legacy, set), alias + " consume");
            legacy.consume = false;
            assertNotNull(FtbStepBinding.binding(quest, legacy, set));
            assertTrue(FtbStepBinding.isExternallyOwned(quest, legacy, set));
        }
    }

    @Test void wrongSetNodeAndNativeQuestNeverResolveByFallback() {
        GoalSet set = set();
        Quest quest = quest(set);
        quest.goalSetId = "other";
        assertNull(FtbStepBinding.binding(quest, new Step("s", Step.FTB_TASK, "B2", 1, ""), set));
        quest.goalSetId = set.id;
        quest.goalId = "missing";
        assertNull(FtbStepBinding.binding(quest, new Step("s", Step.FTB_TASK, "B2", 1, ""), set));
        quest.goalId = "g1";
        assertNull(FtbStepBinding.binding(quest, new Step("s", Step.FTB_QUEST, "A2", 1, ""), set));
    }
}
