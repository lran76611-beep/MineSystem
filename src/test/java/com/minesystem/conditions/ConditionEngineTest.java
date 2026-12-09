package com.minesystem.conditions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The rule that decides what a condition's recorded progress becomes.
 *
 * <p>This is the part taken from FTB Quests' {@code TeamData.setProgress}, and the reason
 * its {@code ConditionKind} exists: the same storage has to behave differently depending on
 * what the number means. Losing this distinction is not a cosmetic bug - it either erases
 * work the player really did, or hands them progress they never made.
 */
class ConditionEngineTest {

    @Test
    void aStateNeverRollsBack() {
        // "Have 64 stone" then spend the stone: the step stays earned. FTB gets this by
        // keeping the highest count reached, and it is why a STATE is not simply re-read.
        assertEquals(64, ConditionEngine.merge(Checks.COLLECT, 64, 3, 0));
        // Still growing when the player has more than before.
        assertEquals(70, ConditionEngine.merge(Checks.COLLECT, 64, 70, 0));
        assertEquals(0, ConditionEngine.merge(Checks.COLLECT, 0, 0, 0));
    }

    @Test
    void aCounterOnlyGrowsByWhatEventsCredit() {
        // Nothing about the world says how many zombies have been killed, so a poll must not
        // be able to move this number at all - observed is ignored even if it is large.
        assertEquals(7, ConditionEngine.merge(Checks.KILL, 4, 999, 3));
        assertEquals(4, ConditionEngine.merge(Checks.KILL, 4, 999, 0));
        // A craft of four planks is worth four, which is why credit is a count, not a flag.
        assertEquals(4, ConditionEngine.merge(Checks.CRAFT, 0, 0, 4));
    }

    @Test
    void aFlagOnceTrueStaysTrue() {
        assertEquals(1, ConditionEngine.merge(Checks.VISIT, 1, 0, 0));
        assertEquals(0, ConditionEngine.merge(Checks.VISIT, 0, 0, 0));
        // Arriving again is the same fact as arriving once; the number stays 1 rather than
        // counting visits.
        assertEquals(1, ConditionEngine.merge(Checks.VISIT, 1, 1, 1));
    }

    @Test
    void aManualConditionIsNeverSatisfiedByProgress() {
        // The safe direction: an author's typo must not create a condition that completes
        // itself. A manual node is confirmed, not detected.
        assertFalse(ConditionEngine.satisfied("custom", 1, 99));
        assertFalse(ConditionEngine.satisfied("chat", 1, 99), "the old name still means manual");
        assertFalse(ConditionEngine.satisfied("not_a_kind", 1, 99));
        assertFalse(ConditionEngine.satisfied(Checks.MANUAL, 1, 99));
    }

    @Test
    void anAmountIsRespected() {
        assertFalse(ConditionEngine.satisfied(Checks.KILL, 10, 9));
        assertTrue(ConditionEngine.satisfied(Checks.KILL, 10, 10));
        assertTrue(ConditionEngine.satisfied(Checks.KILL, 10, 40));
        // An amount below one would otherwise make a condition true before anything happened.
        assertFalse(ConditionEngine.satisfied(Checks.KILL, 0, 0));
        assertTrue(ConditionEngine.satisfied(Checks.KILL, 0, 1));
    }

    @Test
    void countersAreNeverPolled() {
        // The cost lesson from FTB's autoSubmitOnPlayerTick: a poll that cannot change
        // anything is pure cost, and this runs on the client thread while the player plays.
        assertFalse(ConditionEngine.worthPolling(Checks.KILL));
        assertFalse(ConditionEngine.worthPolling(Checks.CRAFT));
        assertFalse(ConditionEngine.worthPolling(Checks.SMELT));
        assertFalse(ConditionEngine.worthPolling(Checks.PLACE));
        // A flag with its own event is not polled either.
        assertFalse(ConditionEngine.worthPolling(Checks.ADVANCEMENT));

        assertTrue(ConditionEngine.worthPolling(Checks.COLLECT));
        assertTrue(ConditionEngine.worthPolling(Checks.VISIT));
    }

    @Test
    void eventsAreOfferedToTheKindsThatWantThem() {
        assertTrue(ConditionEngine.wantsEvent(Checks.KILL));
        assertTrue(ConditionEngine.wantsEvent(Checks.PLACE));
        assertTrue(ConditionEngine.wantsEvent(Checks.CRAFT));
        assertTrue(ConditionEngine.wantsEvent(Checks.ADVANCEMENT));
        // A state has no event to be credited from, and a manual kind has nothing at all.
        assertFalse(ConditionEngine.wantsEvent(Checks.COLLECT));
        assertFalse(ConditionEngine.wantsEvent(Checks.MANUAL));
    }

    @Test
    void theKindRegistryRecognisesWhatItDeclaresAndNothingElse() {
        for (String id : Checks.detectedIds()) {
            assertTrue(Checks.isDetected(id), id + " must be detected");
            assertEquals(id, Checks.of(id).id(), "lookup must be case-stable for " + id);
        }
        assertTrue(Checks.isDetected(Checks.COLLECT.toUpperCase()), "ids are matched loosely");
        assertFalse(Checks.isDetected(""));
        assertFalse(Checks.isDetected(null));
        assertFalse(Checks.isDetected(Checks.MANUAL));
        assertEquals(Checks.MANUAL, Checks.of("something_invented").id());
    }
}