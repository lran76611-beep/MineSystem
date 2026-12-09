package com.minesystem.compat.ftb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestLine;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Map;

/**
 * Adopting what a player has already done.
 *
 * <p>The reason to read a pack's quests at all is a world that is already being played, and that
 * world has a history: chapters finished, tasks half-done. Without this the companion would ask a
 * player who has reached the endgame to please collect eight oak logs.
 *
 * <p>Two things must not happen on the way in. A quest the pack counts as done must not be paid
 * again - the player already received whatever FTB promised, and paying our version would be
 * inventing a debt - and a quest that was not done must not be marked done.
 */
class FtbProgressTest {

    private static final String QUEST_ID = "7942A6A571A4C5EB";
    private static final String TASK_ID = "1234567890ABCDEF";
    private static final String OTHER_QUEST = "58920EE9A298549B";

    /** An imported quest as the importer writes it: {@code ch<chapter>_<hex id>}. */
    private static Quest importedQuest() {
        Quest quest = new Quest("chTEST_" + QUEST_ID, "先找点木头", "", QuestLine.SOURCE, "");
        Step step = new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "");
        step.sourceId = TASK_ID;
        quest.steps.add(step);
        quest.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:bread", 3, ""));
        return quest;
    }

    @Test
    void theHexCodeAndTheLongAreTheSameId() {
        // FTB writes object ids as 16-character hex in its files and keys progress by the long the
        // same value is. Both notations have to meet in the middle.
        Long id = FtbProgress.idOf(QUEST_ID);
        assertEquals(Long.parseUnsignedLong(QUEST_ID, 16), id);
        assertEquals(id, FtbProgress.idOf(QUEST_ID.toLowerCase()), "hex case must not matter");
        assertNull(FtbProgress.idOf("not hex at all"));
        assertNull(FtbProgress.idOf(""));
        assertNull(FtbProgress.idOf(null));
    }

    @Test
    void aQuestThePackCountsAsDoneIsFinishedHereToo(@TempDir Path dir) {
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);

        FtbProgress progress = FtbProgress.ofCodes(Map.of(QUEST_ID, 1700000000000L), Map.of());
        assertEquals(1, progress.apply(store));

        assertEquals(Quest.DONE, quest.status(), "the pack says it is done, so it is done");
        assertEquals(1700000000000L, quest.doneAt, "and it keeps when the pack finished it");
        assertTrue(quest.steps.get(0).isDone(), "its steps are done, or the quest could not be");
    }

    @Test
    void anAlreadyDoneQuestIsNotPaidAgain(@TempDir Path dir) {
        // The player received whatever FTB promised. Paying our version too would invent a debt
        // the pack never had, and a second stack of bread is a real difference in the world.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);

        FtbProgress.ofCodes(Map.of(QUEST_ID, 1L), Map.of()).apply(store);

        assertEquals(0, quest.pendingRewards().size(), "nothing is owed for work done before us");
        assertTrue(quest.rewards.get(0).isClaimed(), "the reward is settled, not granted");
    }

    @Test
    void aTaskHalfDoneKeepsItsProgress(@TempDir Path dir) {
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);

        FtbProgress progress = FtbProgress.ofCodes(Map.of(), Map.of(TASK_ID, 5L));
        progress.apply(store);

        assertEquals(5, quest.steps.get(0).progress, "the five logs the pack counted are still counted");
        assertEquals(Step.PENDING, quest.steps.get(0).status, "but the step is not done");
        assertEquals(Quest.ACTIVE, quest.status());
    }

    @Test
    void progressThatIsBehindIsNotRolledBack(@TempDir Path dir) {
        // The player has done more here than the pack knew about; adopting the pack's number must
        // not take that away.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);
        store.setProgress(quest.steps.get(0), 7);

        FtbProgress.ofCodes(Map.of(), Map.of(TASK_ID, 3L)).apply(store);

        assertEquals(7, quest.steps.get(0).progress, "a lower number from the pack wins nothing");
    }

    @Test
    void nothingIsImportedFromAQuestThatDidNotComeFromAPack(@TempDir Path dir) {
        // A quest the companion wrote is the player's own work. A pack's history has no bearing on
        // it, and an id that merely looks like an imported one must not be adopted either.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest own = new Quest("q_mine", "自己写的", "", "ai", "");
        own.steps.add(new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, ""));
        store.put(own);

        FtbProgress.ofCodes(Map.of(QUEST_ID, 1L, "q_mine", 1L), Map.of()).apply(store);

        assertEquals(Quest.ACTIVE, own.status(), "the companion's own quest is untouched");
        assertFalse(own.steps.get(0).isDone());
    }

    @Test
    void anEmptyRecordChangesNothing(@TempDir Path dir) {
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);

        assertTrue(FtbProgress.of(null, null).isEmpty());
        assertEquals(0, FtbProgress.of(null, null).apply(store));
        assertEquals(Quest.ACTIVE, quest.status());
        assertEquals(0, quest.steps.get(0).progress);
    }

    @Test
    void theOtherTeamsProgressIsNotOurs(@TempDir Path dir) {
        // A record for a quest that is not in this save does nothing at all: reading a team file
        // that is not the player's must not mark their quests done.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = importedQuest();
        store.put(quest);

        FtbProgress.ofCodes(Map.of(OTHER_QUEST, 1L), Map.of(OTHER_QUEST, 4L)).apply(store);

        assertEquals(Quest.ACTIVE, quest.status());
        assertEquals(0, quest.steps.get(0).progress);
    }

    @Test
    void aBackfilledQuestSurvivesAReload(@TempDir Path dir) {
        File slot = new File(dir.toFile(), "slot");
        QuestStore store = QuestStore.load(slot);
        store.put(importedQuest());
        FtbProgress.ofCodes(Map.of(QUEST_ID, 42L), Map.of(TASK_ID, 6L)).apply(store);

        QuestStore reopened = QuestStore.load(slot);
        Quest quest = reopened.get("chTEST_" + QUEST_ID);
        assertEquals(Quest.DONE, quest.status());
        assertEquals(42L, quest.doneAt);
        assertEquals(0, quest.pendingRewards().size(), "and it is still not owed after a reload");
    }
}