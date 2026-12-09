package com.minesystem.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.conditions.Checks;
import com.minesystem.conditions.ConditionEngine;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Quest steps as the engine sees them: which kinds are checkable, how progress is recorded,
 * and what finishing the last step of a quest means.
 *
 * <p>Steps used to be nothing but text the model confirmed. Only collect and craft were ever
 * looked at, and only to print a number - nothing completed on its own. These tests pin the
 * behaviour that replaced it, including the parts that cannot be recovered if they are lost:
 * a kill count exists only in the recorded progress, so a round trip that drops it loses
 * work the player really did.
 */
class QuestStepTest {

    private static final Gson GSON = new Gson();

    private static Step step(String id, String type, String target, int amount) {
        return new Step(id, type, target, amount, "");
    }

    private static Quest quest(String id, Step... steps) {
        Quest quest = new Quest(id, id, "", "ai", "");
        for (Step s : steps) quest.steps.add(s);
        return quest;
    }

    @Test
    void everyKindExceptManualIsTracked() {
        for (String type : new String[]{Checks.COLLECT, Checks.CRAFT, Checks.SMELT,
                Checks.KILL, Checks.PLACE, Checks.VISIT, Checks.ADVANCEMENT}) {
            assertTrue(step("s1", type, "minecraft:stone", 1).isTracked(),
                    type + " must be checkable by the engine");
        }
        assertFalse(step("s1", Step.CUSTOM, "问了才知道", 1).isTracked());
        assertFalse(step("s1", Step.CHAT, "聊到这个话题", 1).isTracked(),
                "the old chat kind is a manual step");
    }

    @Test
    void aQuestIsOnlyOpenWhenItsPrerequisitesAreFinished() {
        Quest first = quest("q1", step("s1", Checks.COLLECT, "minecraft:oak_log", 1));
        Quest second = quest("q2", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        second.requires.add("q1");
        List<Quest> all = List.of(first, second);

        assertTrue(first.unlockedBy(all));
        assertFalse(second.unlockedBy(all), "a chained quest waits");

        first.steps.get(0).status = Step.DONE;
        assertTrue(second.unlockedBy(all));
    }

    @Test
    void aPrerequisiteThatNoLongerExistsDoesNotLockTheQuestForever() {
        // A deleted quest would otherwise strand everything that named it.
        Quest orphan = quest("q2", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        orphan.requires.add("q_deleted");
        assertTrue(orphan.unlockedBy(List.of(orphan)));
    }

    @Test
    void recordedProgressIsWhatTheToolsReport() {
        Quest quest = quest("q1", step("s1", Checks.KILL, "minecraft:zombie", 10));
        Step kill = quest.steps.get(0);

        // Nothing in the world says how many zombies were killed, so progress comes only
        // from events - and a poll of it is never even attempted.
        assertFalse(ConditionEngine.worthPolling(kill.type));
        long progress = ConditionEngine.merge(kill.type, 0, 999, 4);
        assertEquals(4, progress);
    }

    @Test
    void theStoreRecordsProgressAndStampsWhenItStarted(@TempDir Path dir) {
        QuestStore store = QuestStore.load(dir.toFile());
        Quest quest = quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 64));
        store.put(quest);
        Step collect = quest.steps.get(0);

        assertEquals(-1, store.progressOf(step("s9", Step.CUSTOM, "x", 1)),
                "a manual step has no progress to report");
        assertEquals(0, store.progressOf(collect));

        assertTrue(store.setProgress(collect, 32));
        assertEquals(32, store.progressOf(collect));
        assertTrue(collect.startedAt > 0, "the first movement is the start");
        assertFalse(store.setProgress(collect, 32), "an unchanged value is not a change");
    }

    @Test
    void progressIsNotRecordedForAServerFinishedStep(@TempDir Path dir) {
        QuestStore store = QuestStore.load(dir.toFile());
        Quest quest = quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        Step collect = quest.steps.get(0);
        collect.status = Step.DONE;
        quest.doneAt = 1234L;
        store.replaceFromServer(List.of(quest));

        assertFalse(store.setProgress(collect, 5), "a server-finished step is not still counting");
        assertEquals(0, store.progressOf(collect));
    }

    @Test
    void localCompletionCannotSettleStepsOrTheQuest(@TempDir Path dir) throws Exception {
        QuestStore store = QuestStore.load(dir.toFile());
        Quest quest = quest("q1",
                step("s1", Checks.COLLECT, "minecraft:oak_log", 1),
                step("s2", Checks.PLACE, "minecraft:torch", 1));
        quest.steps.forEach(step -> step.progress = step.amount);
        store.replaceFromServer(List.of(quest));
        String before = Files.readString(dir.resolve("quests.json"));
        long revision = store.taskRevision();

        store.completeStep(quest, quest.steps.get(0), null);
        store.completeStep(quest, quest.steps.get(1), null);
        store.completeStep(quest, quest.steps.get(1), null);

        assertEquals(Quest.ACTIVE, quest.status(), "local full progress is not server settlement");
        assertEquals(0L, quest.doneAt, "only an authoritative snapshot may set completion time");
        for (Step step : quest.steps) {
            assertFalse(step.isDone(), "the server still owns step confirmation");
            assertEquals(0L, step.completedAt);
        }
        assertFalse(store.isServerSettled(quest));
        assertEquals(revision, store.taskRevision(), "a request alone does not change the HUD projection");
        assertEquals(before, Files.readString(dir.resolve("quests.json")), "requests do not rewrite the cache");
    }

    @Test
    void unknownQuestProvenanceNeverInfersTrust(@TempDir Path dir) {
        com.minesystem.state.CompanionState state = com.minesystem.state.CompanionState.load(dir.toFile());
        Quest quest = quest("q1", step("s1", Checks.COLLECT, "minecraft:oak_log", 1));
        int before = state.affinity().get(com.minesystem.affinity.Affinity.TRUST);
        quest.doneAt = 1234L;
        quest.steps.get(0).status = Step.DONE;
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.NO_CHANGE,
                QuestStore.recordCompletionEvidence(state, quest).status());
        assertEquals(before, state.affinity().get(com.minesystem.affinity.Affinity.TRUST));
        assertTrue(journalled(state, "q1"));
    }

    @Test
    void confirmedCompanionAdviceGetsOneTrustAtAuthoritativeCompletion(@TempDir Path dir) {
        com.minesystem.state.CompanionState state = com.minesystem.state.CompanionState.load(dir.toFile());
        Quest quest = quest("advised", step("s1", Checks.COLLECT, "minecraft:oak_log", 1));
        state.publishedAdviceEvidence().questPublished(state.affinityOwnerKey(), quest, "published-turn", 1000L);
        assertTrue(state.saveMeta());
        quest.doneAt = 1234L;
        quest.steps.get(0).status = Step.DONE;
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.APPLIED,
                QuestStore.recordCompletionEvidence(state, quest).status());
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.DUPLICATE,
                QuestStore.recordCompletionEvidence(state, quest).status());
        assertEquals(1, state.affinity().get(com.minesystem.affinity.Affinity.TRUST));
    }

    @Test
    void localRequestsLeaveRewardsAndTrustUntouchedUntilTheServerSettles(@TempDir Path dir) {
        com.minesystem.state.CompanionState state =
                com.minesystem.state.CompanionState.load(dir.toFile());
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = quest("server-q", step("s1", Checks.COLLECT, "minecraft:oak_log", 1));
        quest.rewards.add(new Reward("xp", Reward.XP, "", 1, ""));
        store.put(quest);

        store.completeStep(quest, quest.steps.get(0), state);
        assertEquals(0L, quest.doneAt);
        assertEquals(0L, quest.rewards.get(0).claimedAt);
        assertTrue(state.affinityLog().all().isEmpty(), "unconfirmed completion cannot add relationship evidence");

        quest.doneAt = 1234L;
        QuestStore.recordCompletionEvidence(state, quest);
        com.minesystem.affinity.AffinityPolicy.Result repeatedSnapshot =
                QuestStore.recordCompletionEvidence(state, quest);
        assertEquals(com.minesystem.affinity.AffinityPolicy.Status.NO_CHANGE,
                repeatedSnapshot.status(), "unknown provenance earns no relationship reward");
        assertEquals(0, state.affinity().get(com.minesystem.affinity.Affinity.TRUST));
        assertTrue(state.affinityLog().all().isEmpty());
    }

    /** Whether a quest's completion line is in the journal. */
    private static boolean journalled(com.minesystem.state.CompanionState state, String questId) {
        for (var entry : state.journal().recent(50)) {
            if (com.minesystem.journal.JournalEntry.QUEST_DONE.equals(entry.type)
                    && questId.equals(entry.subject)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theNewFieldsSurviveAJsonRoundTrip() {
        Quest quest = quest("q1", step("s1", Checks.KILL, "minecraft:zombie", 10));
        quest.requires.add("q0");
        Step kill = quest.steps.get(0);
        kill.progress = 7;
        kill.startedAt = 1234L;
        kill.completedAt = 5678L;
        kill.consume = true;

        String json = GSON.toJson(quest);
        Quest restored = GSON.fromJson(json, Quest.class);

        assertNotNull(restored.steps);
        assertEquals(7, restored.steps.get(0).progress, "a kill count cannot be recomputed later");
        assertEquals(1234L, restored.steps.get(0).startedAt);
        assertEquals(5678L, restored.steps.get(0).completedAt);
        assertTrue(restored.steps.get(0).consume);
        assertEquals(List.of("q0"), restored.requires);
        assertTrue(restored.doneAt == 0L);
    }

    @Test
    void anOlderQuestFileStillLoads(@TempDir Path dir) throws Exception {
        // Written before any of this existed: no requires, no progress, no consume - and
        // the old "chat" step kind, which must still mean "manual" rather than "unknown".
        String legacy = "[{\"id\":\"q_old\",\"title\":\"旧任务\",\"source\":\"ai\","
                + "\"steps\":[{\"id\":\"s1\",\"type\":\"collect\",\"target\":\"minecraft:stone\","
                + "\"amount\":8,\"status\":\"pending\"},"
                + "{\"id\":\"s2\",\"type\":\"chat\",\"target\":\"聊聊\",\"status\":\"pending\"}]}]";
        File file = new File(dir.toFile(), "quests.json");
        Files.writeString(file.toPath(), legacy, StandardCharsets.UTF_8);

        QuestStore store = QuestStore.load(dir.toFile());
        List<Quest> quests = store.list();
        assertEquals(1, quests.size());
        Quest quest = quests.get(0);
        assertNotNull(quest.requires, "a missing requires must become an empty list");
        assertTrue(quest.requires.isEmpty());
        assertEquals(8, quest.steps.get(0).amount);
        assertEquals(0, quest.steps.get(0).progress);
        assertTrue(quest.steps.get(0).isTracked());
        assertFalse(quest.steps.get(1).isTracked(), "the old chat kind is still manual");
        assertTrue(quest.unlockedBy(quests));
    }

    @Test
    void aQuestWithNoStepsIsNotSilentlyComplete() {
        Quest empty = quest("q1");
        assertEquals(Quest.ACTIVE, empty.status());
        assertTrue(empty.pendingSteps().isEmpty());
    }

    @Test
    void theStoreIsCachedForTheActiveSlot(@TempDir Path dir) {
        // The engine asks for the store every second; reading the file each time would be a
        // disk hit per tick for a list only this class writes.
        QuestStore first = QuestStore.load(dir.toFile());
        first.put(quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1)));
        first.save();

        QuestStore second = QuestStore.load(dir.toFile());
        assertEquals(1, second.list().size(), "a reload sees what was saved");
        assertFalse(second.list().isEmpty());
        List<String> ids = new ArrayList<>();
        for (Quest q : second.list()) ids.add(q.id);
        assertEquals(List.of("q1"), ids);
    }
}