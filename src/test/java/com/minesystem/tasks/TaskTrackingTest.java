package com.minesystem.tasks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskTrackingTest {
    @Test
    void explicitSelectionRoundTripsSeparatelyAndIsolatedPerDirectory(@TempDir Path directory) {
        Path slotA = directory.resolve("slot-a");
        Path slotB = directory.resolve("slot-b");
        QuestStore first = QuestStore.load(slotA.toFile());
        Quest taskA = quest("shared-id");
        first.put(taskA);
        first.save();

        assertNull(first.trackedTaskId(), "loading or inspecting a task never selects it");
        assertEquals(QuestStore.TrackingResult.TRACKED,
                first.toggleTrackedTask(taskA.id, first.taskToken(taskA)));
        assertTrue(Files.exists(slotA.resolve("tracked-task.json")));

        QuestStore restored = QuestStore.load(slotA.toFile());
        assertEquals("shared-id", restored.trackedTaskId());
        assertEquals("shared-id", restored.trackedTask().id);

        QuestStore otherSlot = QuestStore.load(slotB.toFile());
        Quest taskB = quest("shared-id");
        otherSlot.put(taskB);
        otherSlot.save();
        assertNull(otherSlot.trackedTaskId(), "the same task id in another slot is not selected");
        assertEquals(QuestStore.TrackingResult.TRACKED,
                otherSlot.toggleTrackedTask(taskB.id, otherSlot.taskToken(taskB)));
        assertEquals("shared-id", QuestStore.load(slotB.toFile()).trackedTaskId());
        assertEquals("shared-id", QuestStore.load(slotA.toFile()).trackedTaskId());
    }

    @Test
    void inspectingTasksNeverAutoSelectsAndStaleTokensAreRejected(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q1");
        store.put(task);
        long oldToken = store.taskToken(task);

        assertSame(task, store.get("q1"));
        assertEquals(List.of(task), store.list());
        assertNull(store.trackedTask());
        assertFalse(store.matchesTask("q1", oldToken - 1));
        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask("q1", oldToken));

        Quest replacement = quest("q1");
        store.put(replacement);
        assertFalse(store.matchesTask("q1", oldToken), "replacement invalidates old DOM tokens");
        assertTrue(store.matchesTask("q1", store.taskToken(replacement)));
        assertSame(replacement, store.trackedTask(), "same stable task id retains player preference");
    }

    @Test
    void explicitSelectionIsIdempotentAndResumesOnlyOnAnExplicitRequest(@TempDir Path directory) throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q-explicit");
        store.put(task);
        long token = store.taskToken(task);

        assertTrue(store.selectTrackedTask(task.id, token));
        long selectedRevision = store.taskRevision();
        assertTrue(store.selectTrackedTask(task.id, token), "selecting the current task must remain idempotent");
        assertEquals(task.id, store.trackedTaskId(), "a repeat call must never toggle the choice off");
        assertFalse(store.trackingPaused());
        assertEquals(selectedRevision, store.taskRevision(), "an unchanged selection does not revise the HUD");

        assertEquals(QuestStore.TrackingResult.UNTRACKED, store.toggleTrackedTask(task.id, token));
        assertTrue(store.trackingPaused(), "the existing UI toggle still means a local pause");
        assertTrue(store.selectTrackedTask(task.id, token), "an explicit model request may resume that pause");
        assertEquals(task.id, store.trackedTaskId());
        assertFalse(store.trackingPaused());
        assertTrue(Files.readString(directory.resolve("tracked-task.json")).contains("\"paused\":false"));
    }

    @Test
    void invalidMissingAndAbandonedSelectionsAreClearedWithoutDeletingAbandonedHistory(@TempDir Path directory)
            throws Exception {
        Path missingDir = directory.resolve("missing");
        Files.createDirectories(missingDir);
        Files.writeString(missingDir.resolve("tracked-task.json"), "{\"taskId\":\"gone\"}");
        QuestStore missing = QuestStore.load(missingDir.toFile());
        assertNull(missing.trackedTaskId());
        assertFalse(Files.exists(missingDir.resolve("tracked-task.json")));

        Path abandonedDir = directory.resolve("abandoned");
        QuestStore abandonedStore = QuestStore.load(abandonedDir.toFile());
        Quest abandoned = quest("q-abandoned");
        abandoned.abandonedAt = 1_700_000_000_000L;
        abandonedStore.put(abandoned);
        abandonedStore.save();
        Files.writeString(abandonedDir.resolve("tracked-task.json"), "{\"taskId\":\"q-abandoned\"}");

        QuestStore restored = QuestStore.load(abandonedDir.toFile());
        assertNull(restored.trackedTaskId());
        assertNotNull(restored.get("q-abandoned"), "clearing the preference preserves task history");
        assertTrue(restored.get("q-abandoned").isAbandoned());
        assertFalse(Files.exists(abandonedDir.resolve("tracked-task.json")));
    }

    @Test
    void authoritativeRemovalAbandonmentAndCompletionReleaseSelection(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q1");
        store.put(task);
        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(task.id, store.taskToken(task)));

        Quest abandoned = quest("q1");
        abandoned.abandonedAt = 1_700_000_000_000L;
        store.replaceFromServer(List.of(abandoned));
        assertNull(store.trackedTaskId());
        assertSame(abandoned, store.get("q1"), "server-abandoned history remains stored");
        assertFalse(Files.exists(directory.resolve("tracked-task.json")));

        Quest active = quest("q2");
        store.replaceFromServer(List.of(active));
        assertFalse(store.isServerSettled(active), "an active server snapshot has not settled this task");
        Quest settled = quest("q2");
        settled.doneAt = 1_700_000_000_001L;
        store.replaceFromServer(List.of(settled));
        assertTrue(store.isServerSettled(settled), "settlement status requires server-snapshot evidence");
        assertNull(store.trackedTaskId(), "server settlement releases the selection for a successor");
        assertEquals(QuestStore.TrackingResult.NOT_TRACKABLE,
                store.toggleTrackedTask("q2", store.taskToken(settled)));
        assertFalse(store.selectTrackedTask("q2", store.taskToken(settled)),
                "a server-settled task cannot be selected");

        Quest removable = quest("q3");
        store.put(removable);
        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(removable.id, store.taskToken(removable)));
        store.replaceFromServer(List.of());
        assertNull(store.trackedTaskId(), "an authoritative snapshot missing the selection clears it");
        assertFalse(Files.exists(directory.resolve("tracked-task.json")));
    }
    @Test
    void lockedAndLocallyCompletedTasksCannotBeSelected(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest prerequisite = quest("prerequisite");
        Quest locked = quest("locked");
        locked.requires.add(prerequisite.id);
        store.put(prerequisite);
        store.put(locked);
        assertFalse(store.selectTrackedTask(locked.id, store.taskToken(locked)));

        Quest completed = quest("completed");
        completed.steps.get(0).status = Step.DONE;
        store.put(completed);
        assertFalse(store.selectTrackedTask(completed.id, store.taskToken(completed)));
        assertNull(store.trackedTaskId());
    }


    @Test
    void persistenceFailureDoesNotClaimTheChoiceWasSaved(@TempDir Path directory) throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q1");
        store.put(task);
        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(task.id, store.taskToken(task)));

        Path preference = directory.resolve("tracked-task.json");
        Files.delete(preference);
        Files.createDirectory(preference);
        Files.writeString(preference.resolve("block"), "keep directory non-empty");
        assertEquals(QuestStore.TrackingResult.PERSISTENCE_FAILED,
                store.toggleTrackedTask(task.id, store.taskToken(task)));
        assertEquals("q1", store.trackedTaskId(), "failed untracking keeps the previously saved in-memory choice");
        assertTrue(store.trackingPersistenceError());
    }


    @Test
    void hudRevisionChangesForSelectionProgressAndServerSnapshots(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q-revision");
        Step step = task.steps.get(0);
        store.put(task);

        Quest locallyDone = quest("q-local-done");
        locallyDone.doneAt = 1_700_000_000_000L;
        store.put(locallyDone);
        assertFalse(store.isServerSettled(locallyDone), "cached/local doneAt cannot claim server settlement");
        long afterPut = store.taskRevision();

        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(task.id, store.taskToken(task)));
        assertTrue(store.taskRevision() > afterPut, "selection invalidates the cached HUD projection");
        long afterSelection = store.taskRevision();

        assertTrue(store.setProgress(step, 2));
        assertTrue(store.taskRevision() > afterSelection, "recorded progress invalidates the projection");
        long afterProgress = store.taskRevision();

        Quest snapshot = quest("q-revision");
        snapshot.steps.get(0).progress = 3;
        store.replaceFromServer(List.of(snapshot));
        assertTrue(store.taskRevision() > afterProgress, "authoritative snapshots invalidate the projection");
    }

    @Test
    void missingServerTasksAreArchivedWithoutInventingCompletionOrReturningAsActive(@TempDir Path directory)
            throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest removed = quest("removed-task");
        store.put(removed);

        store.save();

        store.replaceFromServer(List.of());
        assertTrue(store.list().isEmpty(), "the authoritative snapshot remains the active task set");
        String archived = Files.readString(directory.resolve("removed-quests.json"));
        assertTrue(archived.contains("removed-task"), "removed task history is retained separately");
        assertTrue(archived.contains("pending"), "absence from a snapshot does not fabricate completion");

        QuestStore restored = QuestStore.load(directory.toFile());
        assertTrue(restored.list().isEmpty(), "archived history is not resurrected as an active task");
    }

    @Test
    void cachedActiveSlotQueriesKeepRenderedActionsAndDoNotWriteOrRevise(@TempDir Path directory)
            throws Exception {
        assertCachedQueriesAreReadOnly(directory, false);
    }

    @Test
    void cachedFallbackQueriesKeepRenderedActionsAndDoNotWriteOrRevise(@TempDir Path directory)
            throws Exception {
        assertCachedQueriesAreReadOnly(directory, true);
    }

    private static void assertCachedQueriesAreReadOnly(Path directory, boolean fallback) throws Exception {
        var linesField = QuestLines.class.getDeclaredField("cache");
        linesField.setAccessible(true);
        Object previousLines = linesField.get(null);
        var storeField = QuestStore.class.getDeclaredField("cached");
        storeField.setAccessible(true);
        Object previousStore = storeField.get(null);
        QuestLine line = new QuestLine();
        line.id = "pack";
        line.quests.add(quest("q1"));
        try {
            linesField.set(null, java.util.Map.of(line.id, line));
            QuestStore.invalidate();
            java.io.File slot = fallback ? null : directory.toFile();
            QuestStore store = QuestStore.forSlot(slot, directory.toFile());
            Quest rendered = store.get("pack:q1");
            assertNotNull(rendered, "the test includes a real merged quest line");
            long renderedToken = store.taskToken(rendered);
            long revision = store.taskRevision();
            Path cache = directory.resolve("quests.json");
            String contents = Files.readString(cache);
            var stamp = java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L);
            Files.setLastModifiedTime(cache, stamp);

            for (int tick = 0; tick < 40; tick++) {
                assertSame(store, QuestStore.forSlot(slot, directory.toFile()));
                assertSame(rendered, store.get(rendered.id));
                assertTrue(store.matchesTask(rendered.id, renderedToken));
            }

            assertEquals(revision, store.taskRevision(), "HUD reads do not invalidate their own projection");
            assertEquals(contents, Files.readString(cache));
            assertEquals(stamp, Files.getLastModifiedTime(cache), "cache hits never rewrite quest lines");
            assertEquals(QuestStore.TrackingResult.TRACKED,
                    store.toggleTrackedTask(rendered.id, renderedToken), "the rendered action is still current");
        } finally {
            linesField.set(null, previousLines);
            storeField.set(null, previousStore);
        }
    }

    private static Quest quest(String id) {
        Quest quest = new Quest(id, "Task " + id, "", "ai", "");
        quest.steps.add(new Step("step", Step.CUSTOM, "", 1, "Talk to the guide"));
        return quest;
    }
    @Test
    void persistenceFailureOnAnIdempotentSelectionKeepsMemoryAndReportsFailure(@TempDir Path directory)
            throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest task = quest("q-idempotent");
        store.put(task);
        assertTrue(store.selectTrackedTask(task.id, store.taskToken(task)));

        Path preference = directory.resolve("tracked-task.json");
        Files.delete(preference);
        Files.createDirectory(preference);
        Files.writeString(preference.resolve("block"), "keep directory non-empty");
        assertFalse(store.selectTrackedTask(task.id, store.taskToken(task)));
        assertEquals(task.id, store.trackedTaskId(), "failure leaves the existing in-memory selection intact");
        assertFalse(store.trackingPaused());
        assertTrue(store.trackingPersistenceError());
    }
}
