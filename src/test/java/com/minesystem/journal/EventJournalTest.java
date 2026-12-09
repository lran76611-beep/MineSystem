package com.minesystem.journal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Journal de-duplication.
 *
 * <p>Worth a test because the failure is invisible: a duplicated entry still reads
 * fine in isolation, and only shows up as noise in the prompt — which is how the
 * goal-completion entries came to be recorded three times each. The check is
 * directly on the written entries rather than through gameplay, since reproducing
 * it by playing means holding a world in exactly the right state.
 */
class EventJournalTest {

    @Test
    void recordOnceKeepsOnlyTheFirst(@TempDir Path dir) {
        EventJournal journal = EventJournal.load(dir.resolve("journal.json").toFile());

        // A goal node re-evaluated by polling: the same (type, subject) repeatedly.
        assertTrue(journal.recordOnce(JournalEntry.GOAL_DONE, "wood", "取得第一块木头"));
        assertFalse(journal.recordOnce(JournalEntry.GOAL_DONE, "wood", "取得第一块木头"),
                "a repeat of the same node must not be recorded again");
        assertFalse(journal.recordOnce(JournalEntry.GOAL_DONE, "wood", "取得第一块木头"));

        // A different node is still its own entry.
        assertTrue(journal.recordOnce(JournalEntry.GOAL_DONE, "bench", "制作工作台"));

        assertEquals(2, journal.size(), "one entry per node, not one per poll");
    }

    @Test
    void plainRecordStillAccumulates(@TempDir Path dir) {
        // Deaths and similar are genuinely repeatable, so the plain path must not
        // start de-duplicating as a side effect of adding recordOnce.
        EventJournal journal = EventJournal.load(dir.resolve("journal.json").toFile());
        journal.record(JournalEntry.DEATH, "1", "被苦力怕炸死");
        journal.record(JournalEntry.DEATH, "2", "掉进岩浆");
        journal.record(JournalEntry.DEATH, "3", "摔死");
        assertEquals(3, journal.size());
    }

    @Test
    void seenKeysSurviveAReload(@TempDir Path dir) {
        // The de-duplication has to persist, or restarting the game re-records
        // everything the player already achieved.
        File file = dir.resolve("journal.json").toFile();
        EventJournal first = EventJournal.load(file);
        assertTrue(first.recordOnce(JournalEntry.GOAL_DONE, "wood", "取得第一块木头"));

        EventJournal reloaded = EventJournal.load(file);
        assertFalse(reloaded.recordOnce(JournalEntry.GOAL_DONE, "wood", "取得第一块木头"),
                "the subject must still count as seen after a reload");
        assertEquals(1, reloaded.size());
    }
}
