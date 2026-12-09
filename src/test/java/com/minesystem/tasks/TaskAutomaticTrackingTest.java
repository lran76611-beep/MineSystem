package com.minesystem.tasks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskAutomaticTrackingTest {
    @Test
    void firstAuthoritativeSnapshotChoosesTheOldestRunnableTaskNotTheListOrder(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest later = quest("later", 20);
        Quest first = quest("first", 10);
        store.put(first);
        store.save();
        assertNull(store.trackedTask(), "local creation and inspection do not claim server acceptance");
        assertNull(QuestStore.load(directory.toFile()).trackedTask());

        store.replaceFromServer(List.of(later, first));
        assertSame(first, store.trackedTask());
        assertEquals("first", QuestStore.load(directory.toFile()).trackedTaskId());
        long revision = store.taskRevision();
        assertSame(first, store.get("first"));
        store.list();
        store.unlocked(false);
        assertEquals(revision, store.taskRevision(), "reads never reselect or rewrite a task");
    }

    @Test
    void manualChoiceSurvivesNewTasksButConfirmedCompletionSelectsSuccessor(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest manual = quest("manual", 20);
        store.put(manual);
        assertEquals(QuestStore.TrackingResult.TRACKED,
                store.toggleTrackedTask(manual.id, store.taskToken(manual)));
        Quest older = quest("older", 10);
        store.replaceFromServer(List.of(older, manual));
        assertSame(manual, store.trackedTask(), "new tasks do not steal the player's selection");
        long before = store.taskRevision();
        Quest completed = quest("manual", 20);
        complete(completed);
        store.replaceFromServer(List.of(older, completed));
        assertTrue(store.isServerSettled(completed));
        assertSame(older, store.trackedTask());
        assertTrue(store.taskRevision() > before, "switching invalidates the independent HUD cache");
    }

    @Test
    void awaitingSettlementDoesNotSwitchButAuthoritativeCompletionUnlocksTheChain(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest current = quest("current", 10);
        Quest next = quest("next", 20);
        next.requires.add(current.id);
        store.put(current);
        store.put(next);
        store.toggleTrackedTask(current.id, store.taskToken(current));
        current.steps.get(0).status = Step.DONE;
        assertSame(current, store.trackedTask());
        assertFalse(store.isServerSettled(current));
        Quest pending = quest("current", 10);
        pending.steps.get(0).status = Step.DONE;
        store.replaceFromServer(List.of(next, pending));
        assertSame(pending, store.trackedTask(), "finished steps alone are not quest settlement");
        Quest settled = quest("current", 10);
        complete(settled);
        store.replaceFromServer(List.of(next, settled));
        assertSame(next, store.trackedTask());
    }

    @Test
    void abandonmentRemovalAndNoRemainingCandidateClearOrAdvance(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest first = quest("first", 10);
        Quest next = quest("next", 20);
        store.replaceFromServer(List.of(first, next));
        first.abandonedAt = 30;
        store.replaceFromServer(List.of(first, next));
        assertSame(next, store.trackedTask());
        Quest last = quest("last", 40);
        store.replaceFromServer(List.of(last));
        assertSame(last, store.trackedTask(), "removal of a tracked task also advances");
        complete(last);
        store.replaceFromServer(List.of(last));
        assertNull(store.trackedTask());
        assertEquals(QuestStore.TrackingResult.NOT_TRACKABLE,
                store.toggleTrackedTask(last.id, store.taskToken(last)));
    }

    @Test
    void explicitUntrackingPausesAcrossSyncReloadAndSlotsUntilManualSelection(@TempDir Path directory)
            throws Exception {
        Path slot = directory.resolve("one");
        QuestStore store = QuestStore.load(slot.toFile());
        Quest task = quest("task", 10);
        store.put(task);
        store.toggleTrackedTask(task.id, store.taskToken(task));
        assertEquals(QuestStore.TrackingResult.UNTRACKED,
                store.toggleTrackedTask(task.id, store.taskToken(task)));
        assertTrue(Files.isRegularFile(slot.resolve("tracked-task.json")), "untracking is a persisted intent");
        QuestStore restored = QuestStore.load(slot.toFile());
        restored.replaceFromServer(List.of(task));
        assertNull(restored.trackedTask());
        QuestStore other = QuestStore.load(directory.resolve("two").toFile());
        other.replaceFromServer(List.of(quest("task", 10)));
        assertEquals("task", other.trackedTaskId(), "pause belongs only to the owning directory");
        restored.toggleTrackedTask(task.id, restored.taskToken(task));
        Quest next = quest("next", 20);
        complete(task);
        restored.replaceFromServer(List.of(task, next));
        assertSame(next, restored.trackedTask(), "manual selection resumes future automatic continuation");
    }

    @Test
    void blockedAbandonedSettledAndEmptyTasksAreExcludedAndTiesUseStableIds(@TempDir Path directory) {
        QuestStore store = QuestStore.load(directory.toFile());
        Quest abandoned = quest("abandoned", 1);
        abandoned.abandonedAt = 99;
        Quest blocked = quest("blocked", 2);
        blocked.requires.add(abandoned.id);
        Quest done = quest("done", 3);
        complete(done);
        Quest empty = new Quest("empty", "Empty", "", "ai", "");
        empty.createdAt = 4;
        Quest b = quest("b", 10);
        Quest a = quest("a", 10);
        store.replaceFromServer(List.of(abandoned, blocked, done, empty, b, a));
        assertSame(a, store.trackedTask());
        assertEquals(QuestStore.TrackingResult.NOT_TRACKABLE,
                store.toggleTrackedTask(blocked.id, store.taskToken(blocked)));
    }

    @Test
    void failedAutomaticPersistenceDoesNotClaimASavedChoiceAndRetriesOnNextSnapshot(@TempDir Path directory)
            throws Exception {
        QuestStore store = QuestStore.load(directory.toFile());
        Path preference = directory.resolve("tracked-task.json");
        Files.createDirectory(preference);
        Files.writeString(preference.resolve("block"), "synthetic obstruction");
        Quest task = quest("task", 10);
        store.replaceFromServer(List.of(task));
        assertNull(store.trackedTask());
        assertTrue(store.trackingPersistenceError());
        Files.delete(preference.resolve("block"));
        Files.delete(preference);
        store.replaceFromServer(List.of(task));
        assertSame(task, store.trackedTask());
        assertFalse(store.trackingPersistenceError());
    }

    private static Quest quest(String id, long createdAt) {
        Quest quest = new Quest(id, "Task " + id, "", "ai", "");
        quest.createdAt = createdAt;
        quest.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Check the plan"));
        return quest;
    }

    private static void complete(Quest quest) {
        quest.doneAt = 100;
        quest.steps.get(0).status = Step.DONE;
    }
}
