package com.minesystem.tasks;

import com.minesystem.agent.ToolRegistry;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QuestTrackingToolsTest {
    @Test
    void toolIsRegisteredLastWithRequiredOpaqueReferenceArguments() {
        ToolRegistry registry = new ToolRegistry();
        QuestTools.registerTools(registry);
        List<JsonObject> definitions = registry.toOpenAiTools();
        List<String> names = definitions.stream()
                .map(item -> item.getAsJsonObject("function").get("name").getAsString()).toList();
        assertEquals(List.of("create_quest", "query_quests", "update_quest", "complete_step",
                "claim_rewards", "abandon_quest", "delete_quest", "track_quest"), names);

        JsonObject schema = new QuestTools.TrackQuest().parametersSchema();
        JsonObject properties = schema.getAsJsonObject("properties");
        assertTrue(properties.has("id"));
        assertTrue(properties.has("task_token"));
        JsonArray required = schema.getAsJsonArray("required");
        assertTrue(required.toString().contains("\"id\""));
        assertTrue(required.toString().contains("\"task_token\""));
        assertTrue(new QuestTools.TrackQuest().description().contains("重复调用"));
        assertTrue(new QuestTools.CreateQuest().description().contains("make_card"));
    }

    @Test
    void requiredQuestToolFieldsAreDeclaredIncludingCreateGoalId() {
        ToolRegistry registry = new ToolRegistry();
        QuestTools.registerTools(registry);
        for (JsonObject definition : registry.toOpenAiTools()) {
            JsonObject function = definition.getAsJsonObject("function");
            JsonObject schema = function.getAsJsonObject("parameters");
            JsonObject properties = schema.getAsJsonObject("properties");
            if (!schema.has("required")) continue;
            for (var required : schema.getAsJsonArray("required")) {
                String field = required.getAsString();
                assertTrue(properties.has(field),
                        function.get("name").getAsString() + " must declare required property " + field);
            }
        }
        JsonObject schema = new QuestTools.CreateQuest().parametersSchema();
        JsonObject goal = schema.getAsJsonObject("properties").getAsJsonObject("goal_id");
        assertNotNull(goal);
        assertEquals("string", goal.get("type").getAsString());
        assertFalse(goal.get("description").getAsString().isBlank());
        assertTrue(schema.getAsJsonArray("required").asList().stream()
                .anyMatch(value -> "goal_id".equals(value.getAsString())));
    }

    @Test
    void trackingUsesExactStoreAndVersionWithoutChangingTaskDataOrLifecycle(@TempDir Path directory)
            throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-local");
        quest.goalSetId = "route-untouched";
        quest.goalId = "goal-untouched";
        quest.steps.get(0).progress = 6;
        quest.steps.get(0).startedAt = 1234L;
        store.put(quest);
        store.save();
        byte[] questFile = Files.readAllBytes(directory.resolve("quests.json"));
        String definition = quest.toJson().toString();
        String reference = QuestTools.taskReference(store, quest);

        String selected = QuestTools.TrackQuest.trackWithStore(arguments(quest.id, reference), store);
        assertTrue(selected.contains("now tracked on the HUD"), selected);
        assertEquals(quest.id, store.trackedTaskId());
        assertEquals(6L, quest.steps.get(0).progress);
        assertEquals(1234L, quest.steps.get(0).startedAt);
        assertEquals(0L, quest.doneAt);
        assertEquals(Quest.ACTIVE, quest.status());
        assertEquals("route-untouched", quest.goalSetId);
        assertEquals("goal-untouched", quest.goalId);
        assertEquals(definition, quest.toJson().toString());
        assertArrayEquals(questFile, Files.readAllBytes(directory.resolve("quests.json")),
                "selection writes only the local preference, not task definitions or progress");

        long revision = store.taskRevision();
        assertTrue(QuestTools.TrackQuest.trackWithStore(arguments(quest.id, reference), store)
                .contains("now tracked on the HUD"));
        assertEquals(quest.id, store.trackedTaskId(), "repeating the tool must not toggle tracking off");
        assertEquals(revision, store.taskRevision(), "repeated selection is projection-idempotent");
        assertTrue(Files.exists(directory.resolve("tracked-task.json")));

        QuestStore restarted = QuestStore.load(directory.toFile());
        assertEquals(quest.id, restarted.trackedTaskId(), "the selected task persists across reload");
        assertFalse(restarted.trackingPaused());
    }

    @Test
    void staleForeignReplacedMissingLockedAbandonedAndSettledTasksAreRejected(@TempDir Path directory) {
        QuestStore first = QuestStore.load(directory.resolve("first").toFile());
        Quest original = task("shared");
        first.put(original);
        String firstReference = QuestTools.taskReference(first, original);

        QuestStore foreign = QuestStore.load(directory.resolve("foreign").toFile());
        Quest sameId = task("shared");
        foreign.put(sameId);
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments("shared", firstReference), foreign));
        assertNull(foreign.trackedTaskId());

        Quest replacement = task("shared");
        first.put(replacement);
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments("shared", firstReference), first));
        assertNull(first.trackedTaskId());
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments("absent", firstReference), first));
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments("shared", ""), first));

        Quest prerequisite = task("unfinished");
        first.put(prerequisite);
        Quest locked = task("locked");
        locked.requires.add(prerequisite.id);
        first.put(locked);
        String lockedReference = QuestTools.taskReference(first, locked);
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments(locked.id, lockedReference), first));

        Quest abandoned = task("abandoned");
        abandoned.abandonedAt = 100L;
        first.put(abandoned);
        String abandonedReference = QuestTools.taskReference(first, abandoned);
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments(abandoned.id, abandonedReference), first));

        Quest completed = task("settled");
        completed.doneAt = 200L;
        first.replaceFromServer(List.of(completed));
        String settledReference = QuestTools.taskReference(first, completed);
        assertRejected(QuestTools.TrackQuest.trackWithStore(arguments(completed.id, settledReference), first));
        assertNull(first.trackedTaskId());
    }

    @Test
    void manualPauseIsVisibleAndAnExplicitToolRequestResumesIt(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-pause");
        store.put(quest);
        store.save();
        String reference = QuestTools.taskReference(store, quest);
        assertTrue(QuestTools.TrackQuest.trackWithStore(arguments(quest.id, reference), store)
                .contains("now tracked on the HUD"));
        assertEquals(QuestStore.TrackingResult.UNTRACKED,
                store.toggleTrackedTask(quest.id, store.taskToken(quest)));
        assertTrue(store.trackingPaused());
        assertTrue(store.trackedTaskId() == null);

        QuestStore restoredPause = QuestStore.load(directory.toFile());
        assertTrue(restoredPause.trackingPaused(), "manual pause survives a local-store restart");
        String resumed = QuestTools.TrackQuest.trackWithStore(arguments(quest.id,
                QuestTools.taskReference(restoredPause, restoredPause.get(quest.id))), restoredPause);
        assertTrue(resumed.contains("local pause is lifted"), resumed);
        assertEquals(quest.id, restoredPause.trackedTaskId());
        assertFalse(restoredPause.trackingPaused());
    }

    @Test
    void failedPreferenceWriteDoesNotClaimTrackingSucceeded(@TempDir Path directory) throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-write-fail");
        store.put(quest);
        Path preference = directory.resolve("tracked-task.json");
        Files.createDirectory(preference);
        Files.writeString(preference.resolve("block"), "prevent replacement");

        String response = QuestTools.TrackQuest.trackWithStore(
                arguments(quest.id, QuestTools.taskReference(store, quest)), store);
        assertRejected(response);
        assertNull(store.trackedTaskId());
        assertTrue(store.trackingPersistenceError());
    }

    @Test
    void queryStateLineExposesCurrentSelectionAndManualPause(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-query-state");
        store.put(quest);
        assertEquals("tracking_state=not_tracked; tracking_paused=false",
                QuestTools.QueryQuests.trackingStateLine(store, quest));
        assertEquals("tracking_state=not_tracked; tracking_paused=false",
                QuestTools.QueryQuests.trackingStateLine(store, null),
                "empty query results still expose the local tracking state");

        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(quest.id, store.taskToken(quest)));
        assertEquals("tracking_state=tracked; tracking_paused=false",
                QuestTools.QueryQuests.trackingStateLine(store, quest));
        assertEquals(QuestStore.TrackingResult.UNTRACKED,
                store.toggleTrackedTask(quest.id, store.taskToken(quest)));
        assertEquals("tracking_state=not_tracked; tracking_paused=true",
                QuestTools.QueryQuests.trackingStateLine(store, quest));
    }

    private static void assertRejected(String response) {
        assertTrue(response.contains("未能跟踪") || response.contains("引用已过期")
                || response.contains("task_token") || response.contains("Error"), response);
    }

    private static JsonObject arguments(String id, String token) {
        JsonObject args = new JsonObject();
        if (id != null) args.addProperty("id", id);
        if (token != null) args.addProperty("task_token", token);
        return args;
    }

    private static Quest task(String id) {
        Quest quest = new Quest(id, "Task " + id, "", "ai", "");
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:stone", 8, "Gather stone"));
        return quest;
    }
}
