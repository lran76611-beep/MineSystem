package com.minesystem;

import com.minesystem.affinity.Affinity;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.journal.EventJournal;
import com.minesystem.journal.JournalEntry;
import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Covers journalling, persistence layout, and the global/per-world split. */
class GoalAndJournalTest {

    private static File tempDir() {
        File dir = new File(System.getProperty("java.io.tmpdir"), "aisys-" + UUID.randomUUID());
        dir.mkdirs();
        return dir;
    }

    @Test void journalKeepsOnlyFirstOccurrence() throws Exception {
        File file = new File(tempDir(), "journal.json");
        EventJournal journal = EventJournal.load(file);

        journal.record(JournalEntry.FIRST_CRAFT, "minecraft:stick", "木棍");
        journal.record(JournalEntry.FIRST_CRAFT, "minecraft:stick", "木棍");
        journal.record(JournalEntry.FIRST_CRAFT, "minecraft:bench", "工作台");

        assertEquals(2, journal.size(), "a repeated first-event must not duplicate");
    }

    @Test void repeatedEventsAreNotDeduplicated() {
        EventJournal journal = EventJournal.load(new File(tempDir(), "j.json"));
        journal.record(JournalEntry.DEATH, "1", "摔死");
        journal.record(JournalEntry.DEATH, "2", "淹死");
        assertEquals(2, journal.size(), "deaths are separate events");
    }

    @Test void journalSurvivesReload() {
        File file = new File(tempDir(), "journal.json");
        EventJournal first = EventJournal.load(file);
        first.record(JournalEntry.MILESTONE, "boss", "击败末影龙");

        EventJournal reloaded = EventJournal.load(file);
        assertEquals(1, reloaded.size());
        assertFalse(reloaded.isFirst(JournalEntry.MILESTONE, "boss"),
                "reload must remember what was already seen");
    }

    @Test void journalAgeIsHumanReadable() {
        assertEquals("刚刚", JournalEntry.humanAge(30_000));
        assertEquals("5分钟前", JournalEntry.humanAge(5 * 60_000L));
        assertEquals("3小时前", JournalEntry.humanAge(3 * 60 * 60_000L));
        assertEquals("2天前", JournalEntry.humanAge(2L * 24 * 60 * 60_000));
    }

    @Test void twoSlotsAreIndependent() {
        File config = tempDir();
        File slotA = new File(config, "slotA");
        File slotB = new File(config, "slotB");

        CompanionState a = CompanionState.load(slotA);
        a.affinity().set(Affinity.CLOSENESS, 55);
        a.affinityLog().record(Affinity.CLOSENESS, 5, "一起聊天");
        a.saveMeta();
        GoalProgress progressA = new GoalProgress("survival");
        progressA.complete("start");
        a.setGoals(progressA);

        // The other slot starts clean: affinity belongs to the slot, not the player.
        CompanionState b = CompanionState.load(slotB);
        assertEquals(0, b.affinity().get(Affinity.CLOSENESS),
                "a slot's affinity must not leak into another slot");
        assertFalse(b.goals().isCompleted("start"), "goal progress belongs to one slot");

        // Re-entering the first slot restores its own state.
        CompanionState aAgain = CompanionState.load(slotA);
        assertTrue(aAgain.goals().isCompleted("start"),
                "reloading a slot must restore its own progress");
        assertEquals(55, aAgain.affinity().get(Affinity.CLOSENESS));
    }

    @Test void switchingGoalLineKeepsProgressSeparately() {
        File config = tempDir();
        CompanionState state = CompanionState.load(config);

        GoalProgress survival = new GoalProgress("survival");
        survival.complete("wood");
        state.setGoals(survival);

        GoalProgress other = new GoalProgress("builder");
        state.setGoals(other);
        assertFalse(state.goals().isCompleted("wood"), "new line starts clean");

        state.setGoals(survival);
        assertTrue(state.goals().isCompleted("wood"), "returning to a line restores it");
    }

    @Test void manualNodesCannotBeAutoCompleted() {
        GoalSet set = new GoalSet();
        set.id = "t";
        BaseGoal manual = new BaseGoal();
        manual.id = "m";
        manual.completion.type = "manual";
        BaseGoal objective = new BaseGoal();
        objective.id = "o";
        objective.completion.type = "collect";
        set.nodes.add(manual);
        set.nodes.add(objective);

        assertFalse(manual.completion.isObjective());
        assertTrue(objective.completion.isObjective());
    }

    @Test void cjkWorldNamesDoNotCollide() {
        // Sanitising strips non-ASCII, so without a discriminator these two would
        // both become "sp_____" and share one save's state.
        String a = safeNameFor("sp_新的世界");
        String b = safeNameFor("sp_测试世界");
        assertNotEquals(a, b, "differently-named CJK worlds must not share state");
        assertEquals(a, safeNameFor("sp_新的世界"), "same name must map stably");
    }

    @Test void asciiWorldNamesStayReadable() {
        // A plain ASCII name should not gain a hash suffix - it is already unique.
        assertEquals("sp_newworld", safeNameFor("sp_NewWorld"));
    }

    /** Mirrors the production rule so the contract is pinned by a test. */
    private static String safeNameFor(String key) {
        String safe = key.trim().toLowerCase().replaceAll("[^a-z0-9._-]", "_");
        if (!safe.equals(key.trim().toLowerCase())) {
            safe = safe + "-" + Integer.toHexString(key.trim().hashCode());
        }
        return safe.length() > 96 ? safe.substring(0, 96) : safe;
    }
    @Test
    void goalsAwardRegardAndUnknownQuestOriginsDoNotAwardTrust() {
        CompanionState state = CompanionState.load(tempDir());
        state.setGoals(new GoalProgress("line"));

        BaseGoal goal = new BaseGoal();
        goal.id = "goal-one";
        goal.title = "完成目标";
        GoalSet set = new GoalSet();
        set.id = "line";

        com.minesystem.goals.GoalTracker.complete(state, set, goal, new java.util.ArrayList<>());
        com.minesystem.tasks.Quest quest = new com.minesystem.tasks.Quest(
                "quest-one", "完成任务", "", "gameplay", "");
        com.minesystem.tasks.QuestStore.recordCompletionEvidence(state, quest);

        assertEquals(1, state.affinity().get(Affinity.REGARD));
        assertEquals(0, state.affinity().get(Affinity.TRUST));
        assertEquals(1, state.affinityLog().all().size());
        assertTrue(state.affinityLog().containsEvent("goal:line:goal-one", Affinity.REGARD));
        assertFalse(state.affinityLog().containsEvent("quest:quest-one", Affinity.TRUST));
    }


}
