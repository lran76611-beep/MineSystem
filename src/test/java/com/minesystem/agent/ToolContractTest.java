package com.minesystem.agent;

import com.minesystem.affinity.AffinityTools;
import com.minesystem.goals.GoalTools;
import com.minesystem.knowledge.InventoryTool;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolContractTest {

    @Test
    void inventoryDescriptionUsesFieldsDeclaredByItsSchema() {
        InventoryTool tool = new InventoryTool();
        JsonObject properties = tool.parametersSchema().getAsJsonObject("properties");

        assertTrue(properties.has("by_slot"));
        assertFalse(tool.description().contains("'counts'"));
        assertTrue(tool.description().contains("'by_slot'"));
    }

    @Test
    void dynamicGoalAndAffinityFactsAreDescribedAsSituationData() {
        assertTrue(new GoalTools.Query().description().contains("situation message"));
        assertTrue(new AffinityTools.Query().description().contains("situation message"));
        assertFalse(new GoalTools.Query().description().contains("system prompt already"));
        assertFalse(new AffinityTools.Query().description().contains("system prompt already"));
    }
}
