package com.minesystem.tasks;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * create_quest hands the model what it needs to track the new task in the same breath: a reference
 * that survives the server's confirming snapshot, the current tracking state, and the rule to decide by.
 * docs/DESIGN_PLANNING_BRIEF.md section D.
 */
class QuestCreatedReferenceTest {

    @Test
    void theCreatedReferenceStillTracksAfterTheStoreRebuiltItsVersions(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-new");
        store.put(quest);
        String reference = QuestTools.createdReference(quest);
        String versioned = QuestTools.taskReference(store, quest);
        // The server's snapshot replaces the task and every version moves on.
        Quest confirmed = task("q-new");
        confirmed.createdAt = quest.createdAt;
        store.put(confirmed);
        assertFalse(versioned.equals(QuestTools.taskReference(store, confirmed)), "the ordinary token went stale");

        String result = QuestTools.TrackQuest.trackWithStore(arguments("q-new", reference), store);
        assertEquals("q-new", store.trackedTaskId(), result);
    }

    @Test
    void aCreatedReferenceForAnotherTaskOrTimeIsRefused(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest quest = task("q-new");
        store.put(quest);
        String wrongTime = QuestTools.CREATED_REFERENCE + (quest.createdAt + 1);
        assertTrue(QuestTools.TrackQuest.trackWithStore(arguments("q-new", wrongTime), store).startsWith("Error"));
        assertTrue(QuestTools.TrackQuest.trackWithStore(arguments("q-missing", QuestTools.createdReference(quest)), store)
                .startsWith("Error"));
        assertNull(store.trackedTaskId());
    }

    @Test
    void theHintCarriesTheReferenceTheCurrentStateAndTheRule(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest mine = task("q-player");
        mine.source = "player";
        store.put(mine);
        assertTrue(store.selectTrackedTask("q-player", store.taskToken(mine)));
        Quest created = task("q-new");
        store.put(created);

        String hint = QuestTools.trackingHint(store, created);
        assertTrue(hint.contains("q-new") && hint.contains(QuestTools.createdReference(created)), hint);
        assertTrue(hint.contains("q-player"), "names what is tracked now: " + hint);
        assertTrue(hint.contains("track_quest"), hint);

        Quest alone = task("q-solo");
        QuestStore empty = QuestStore.load(directory.resolve("other").toFile());
        empty.put(alone);
        String none = QuestTools.trackingHint(empty, alone);
        assertFalse(none.contains("q-player"), none);
        assertTrue(none.contains(QuestTools.createdReference(alone)), none);
    }

    private static JsonObject arguments(String id, String token) {
        JsonObject args = new JsonObject();
        args.addProperty("id", id);
        args.addProperty("task_token", token);
        return args;
    }

    private static Quest task(String id) {
        Quest quest = new Quest(id, "Task " + id, "", "ai", "");
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:stone", 8, "Gather stone"));
        return quest;
    }
}
