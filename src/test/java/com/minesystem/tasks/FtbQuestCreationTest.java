package com.minesystem.tasks;

import com.minesystem.compat.ftb.FtbStepBinding;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FtbQuestCreationTest {
    private static GoalSet set() {
        GoalSet set = new GoalSet();
        set.id = "ftb-created";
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

    @Test
    void createQuestSchemaExplainsExplicitServerOwnedFtbBindings() {
        QuestTools.CreateQuest tool = new QuestTools.CreateQuest();
        JsonObject step = tool.parametersSchema().getAsJsonObject("properties")
                .getAsJsonObject("steps").getAsJsonObject("items").getAsJsonObject("properties");
        String type = step.getAsJsonObject("type").get("description").getAsString();
        String target = step.getAsJsonObject("target").get("description").getAsString();
        assertTrue(type.contains("ftb_task") && type.contains("ftb_quest"), type);
        assertTrue(target.contains("原始 checkmark task id") && target.contains("原始 FTB quest id"), target);
        assertTrue(target.contains("custom") && target.contains("不会因关联目标而自动完成"), target);
        assertTrue(tool.description().contains("服务端核验"), tool.description());
    }

    @Test
    void explicitFtbFieldsAcceptOnlyRawHexTargetsUnitAmountAndNoConsumption() {
        assertTrue(QuestTools.validExplicitFtbFields(spec("B2", "1", "false")));
        assertTrue(QuestTools.validExplicitFtbFields(spec("00000000000000b2", null, null)));
        for (String target : new String[]{"", "0", "  B2", "B2 ", "+B2", "-1",
                "10000000000000000", "guess", "not-hex"})
            assertFalse(QuestTools.validExplicitFtbFields(spec(target, null, null)), target);
        assertFalse(QuestTools.validExplicitFtbFields(spec("B2", "2", "false")));
        assertFalse(QuestTools.validExplicitFtbFields(spec("B2", "1.5", "false")));
        assertFalse(QuestTools.validExplicitFtbFields(spec("B2", "1", "true")));
        assertFalse(QuestTools.validExplicitFtbFields(JsonParser.parseString(
                "{\"target\":123,\"amount\":1,\"consume\":false}").getAsJsonObject()));
        assertFalse(QuestTools.validExplicitFtbFields(JsonParser.parseString(
                "{\"target\":\"B2\",\"amount\":\"1\",\"consume\":false}").getAsJsonObject()));
    }

    @Test
    void serverBindingValidationRejectsForgedAndCrossGoalIds() throws ReflectiveOperationException {
        GoalSet set = set();
        var cache = GoalRegistry.class.getDeclaredField("cache");
        cache.setAccessible(true);
        Object previous = cache.get(null);
        cache.set(null, new LinkedHashMap<>(Map.of(set.id, set)));
        try {
            Quest quest = new Quest("q", "Task", "", "ai", "");
            quest.goalSetId = set.id;
            quest.goalId = "node";
            quest.steps.add(new Step("task", Step.FTB_TASK, "b2", 1, ""));
            quest.steps.add(new Step("whole", Step.FTB_QUEST, "000a1", 1, ""));
            assertNull(FtbStepBinding.validationRefusal(quest));

            quest.steps.get(0).target = "C3";
            assertNotNull(FtbStepBinding.validationRefusal(quest), "unimported task ids are forged");
            quest.steps.get(0).target = "B2";
            quest.goalSetId = "other";
            assertNotNull(FtbStepBinding.validationRefusal(quest), "a fallback set cannot validate an explicit id");
            quest.goalSetId = set.id;
            quest.steps.get(1).target = "B2";
            assertNotNull(FtbStepBinding.validationRefusal(quest), "whole-quest binding must match the native quest id");
        } finally {
            cache.set(null, previous);
        }
    }

    private static JsonObject spec(String target, String amount, String consume) {
        JsonObject spec = new JsonObject();
        if (target != null) spec.addProperty("target", target);
        if (amount != null) spec.add("amount", JsonParser.parseString(amount));
        if (consume != null) spec.addProperty("consume", Boolean.parseBoolean(consume));
        return spec;
    }
}
