package com.minesystem.tasks;

import com.minesystem.agent.Tool;
import com.minesystem.agent.ToolRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QuestLifecycleToolsTest {
    private static Quest quest(String id, String source) {
        Quest quest = new Quest(id, "Task", "", source, "");
        quest.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Manual task"));
        return quest;
    }

    private static boolean required(JsonArray required, String name) {
        for (var element : required) if (name.equals(element.getAsString())) return true;
        return false;
    }

    @Test
    void lifecycleToolsAreRegisteredWithBoundedSchemas() {
        ToolRegistry registry = new ToolRegistry();
        QuestTools.registerTools(registry);
        List<JsonObject> definitions = registry.toOpenAiTools();
        assertTrue(definitions.stream().anyMatch(item -> "abandon_quest".equals(
                item.getAsJsonObject("function").get("name").getAsString())));
        assertTrue(definitions.stream().anyMatch(item -> "delete_quest".equals(
                item.getAsJsonObject("function").get("name").getAsString())));

        List<Tool> tools = List.of(new QuestTools.AbandonQuest(), new QuestTools.DeleteQuest());
        for (Tool tool : tools) {
            JsonObject schema = tool.parametersSchema();
            JsonObject properties = schema.getAsJsonObject("properties");
            assertTrue(properties.has("id"));
            assertTrue(properties.has("task_token"));
            JsonArray required = schema.getAsJsonArray("required");
            assertTrue(required(required, "id"));
            assertTrue(required(required, "task_token"));
        }
    }

    @Test
    void taskReferenceRejectsStaleVersionsAndDifferentStores(@TempDir Path directory) {
        QuestStore first = QuestStore.load(directory.resolve("slot-a").toFile());
        Quest firstTask = quest("shared-id", "ai");
        first.put(firstTask);
        String reference = QuestTools.taskReference(first, firstTask);
        assertTrue(QuestTools.matchesTaskReference(first, firstTask.id, reference));

        QuestStore otherSlot = QuestStore.load(directory.resolve("slot-b").toFile());
        Quest otherTask = quest("shared-id", "ai");
        otherSlot.put(otherTask);
        assertFalse(QuestTools.matchesTaskReference(otherSlot, otherTask.id, reference),
                "same id/token in another active slot cannot consume an old query result");

        Quest replacement = quest("shared-id", "ai");
        first.put(replacement);
        assertFalse(QuestTools.matchesTaskReference(first, replacement.id, reference),
                "replacing a task invalidates its previous version token");
        assertFalse(QuestTools.matchesTaskReference(first, replacement.id, "malformed"));
    }

    @Test
    void lifecycleGuardsRequireOwnIncompleteTaskAndCurrentServerAuthority() {
        Quest own = quest("own", "ai");
        assertNull(QuestTools.customTaskRefusal(own));
        assertNotNull(QuestTools.customTaskRefusal(quest("pack", QuestLine.SOURCE)),
                "line-authored tasks are rejected on the client");
        Quest external = quest("external", "ai");
        external.steps.get(0).sourceId = "ftb-task-id";
        assertNotNull(QuestTools.customTaskRefusal(external), "FTB step provenance is rejected");
        Quest sourcedReward = quest("external-reward", "ai");
        sourcedReward.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:stone", 1, ""));
        sourcedReward.rewards.get(0).sourceId = "ftb-reward-id";
        assertNotNull(QuestTools.customTaskRefusal(sourcedReward), "FTB reward provenance is rejected");
        assertNotNull(QuestTools.customTaskRefusal(quest("foreign", "external")),
                "non-agent source values are rejected");

        Quest done = quest("done", "ai");
        done.steps.get(0).status = Step.DONE;
        assertNotNull(QuestTools.customTaskRefusal(done));
        assertFalse(QuestTools.hasAuthoritativeSnapshot(false, 1));
        assertFalse(QuestTools.hasAuthoritativeSnapshot(true, 0));
        assertTrue(QuestTools.hasAuthoritativeSnapshot(true, 1));
        assertNotNull(QuestTools.deleteTaskRefusal(own, false));
        assertNotNull(QuestTools.deleteTaskRefusal(own, true), "active tasks cannot be deleted");
        own.abandonedAt = 1_700_000_000_000L;
        assertNull(QuestTools.deleteTaskRefusal(own, true));
    }

    @Test
    void toolDirectionsAndResponsesKeepServerConfirmationExplicit() {
        String abandonDescription = new QuestTools.AbandonQuest().description();
        String deleteDescription = new QuestTools.DeleteQuest().description();
        assertTrue(abandonDescription.indexOf("query_quests") < abandonDescription.indexOf("abandon_quest"));
        assertTrue(abandonDescription.contains("Wait for authoritative abandoned status"));
        assertTrue(deleteDescription.contains("authoritative snapshot"));
        assertTrue(deleteDescription.contains("abandon and delete dependent leaves first"));
        assertTrue(deleteDescription.contains("new id"));

        String abandonPending = QuestTools.abandonPendingResponse();
        String deletePending = QuestTools.deletePendingResponse();
        assertTrue(abandonPending.contains("not yet confirmed"));
        assertTrue(abandonPending.contains("waiting for the server snapshot"));
        assertTrue(deletePending.contains("not yet confirmed"));
        assertTrue(deletePending.contains("disappear"));
        assertFalse(deletePending.contains("Deleted"), "the client only submitted the request");
    }
}
