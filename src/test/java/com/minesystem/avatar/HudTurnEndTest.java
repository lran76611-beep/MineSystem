package com.minesystem.avatar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.avatar.HudAvatar.Phase;
import org.junit.jupiter.api.Test;

/**
 * What the HUD owes the player when a turn ends.
 *
 * <p>Asked as "did any audio actually play", not "is the voice switched on", because the
 * two come apart exactly where it matters: a turn with speech enabled but synthesis
 * failing sounds like nothing, and so does a turn with speech off. In both cases there is
 * no audio to announce the reply, so the stream finishing is when its unread count and
 * truncated preview must go up - which is what the player asked for. A turn that WAS read
 * out ends holding its last sentence, and a preview there would replace what they just
 * heard.
 *
 * <p>The ordering bug behind this rule: the loop is still busy while the assistant message
 * is stored, so the store listener saw the reply inside the WORKING phase and stayed
 * quiet, and the tick's poller ran before the phase had been recomputed and skipped the
 * very reply it was looking at. Two paths, both missing, and the reply sat behind a
 * placeholder until the bubble's timeout. Handling the transition itself is the fix.
 */
class HudTurnEndTest {

    private static final Phase IDLE = Phase.IDLE;
    private static final Phase WORKING = Phase.WORKING;
    private static final Phase SPEAKING = Phase.SPEAKING;

    @Test
    void aTurnThatSaidNothingOwesItsPreview() {
        // Speech off: nothing played, so the ending is the announcement.
        assertTrue(HudAvatar.previewOwedAtTurnEnd(WORKING, IDLE, false));
        // Speech on but synthesis failed: also nothing played. The reply would otherwise
        // never be seen at all - not in the bubble, and marked read by the voice's own end
        // event, so not in the badge either.
        assertTrue(HudAvatar.previewOwedAtTurnEnd(WORKING, IDLE, false));
    }

    @Test
    void aSpokenTurnKeepsItsLastSentence() {
        // The reply was read out; the bubble holds its last sentence and retires on its
        // own timeout. A truncated preview would replace what was just heard.
        assertFalse(HudAvatar.previewOwedAtTurnEnd(SPEAKING, IDLE, true));
        // The same when the ending came after the gap that follows the last sentence.
        assertFalse(HudAvatar.previewOwedAtTurnEnd(WORKING, IDLE, true));
    }

    @Test
    void onlyTheEndOfWorkIsAnEnding() {
        assertFalse(HudAvatar.previewOwedAtTurnEnd(IDLE, WORKING, false), "a turn starting");
        assertFalse(HudAvatar.previewOwedAtTurnEnd(IDLE, SPEAKING, false), "speech starting");
        assertFalse(HudAvatar.previewOwedAtTurnEnd(WORKING, SPEAKING, false), "speech starting");
        assertFalse(HudAvatar.previewOwedAtTurnEnd(SPEAKING, WORKING, false), "between sentences");
    }

    @Test
    void aLookupsNameIsKeptAfterItReturns() {
        // The name answers "what is she doing" and the dots answer "is she still going", so the
        // name stays once a lookup has named itself: a newer lookup replaces it, and nothing
        // clears it but a new turn (which resets the latch in applyPhase's WORKING branch).
        //
        // Returning to plain dots when the call returned was the earlier rule, and it dropped
        // the name at exactly the wrong moment - the stretch after the last lookup is the
        // reasoning gap, the longest part of a turn, where a thinking model emits nothing.
        assertEquals("查 MC百科：幽冥锤", HudAvatar.thinkingPrefix("查 MC百科：幽冥锤", null));
        assertEquals("查 MC百科：幽冥锤", HudAvatar.thinkingPrefix(null, "查 MC百科：幽冥锤"),
                "a returned lookup keeps its name");
        assertEquals("查 MC百科：卷轴撰写台",
                HudAvatar.thinkingPrefix("查 MC百科：卷轴撰写台", "查 MC百科：幽冥锤"),
                "a newer lookup replaces the name");
        assertNull(HudAvatar.thinkingPrefix(null, null), "no lookup yet, so nothing to name");
        assertNull(HudAvatar.thinkingPrefix("  ", null), "a blank name is not a name");
    }

    @Test
    void theDotsKeepSteppingUnderTheName() {
        // A still line reads as a companion that has stopped, whatever it says - which is what a
        // frozen name looked like over the whole reasoning gap. So the dots are never dropped for
        // the name's sake.
        assertEquals("查 MC百科：幽冥锤 ·", HudAvatar.indicatorFrame("查 MC百科：幽冥锤", 0));
        assertEquals("查 MC百科：幽冥锤 · ·", HudAvatar.indicatorFrame("查 MC百科：幽冥锤", 1));
        assertEquals("查 MC百科：幽冥锤 · · ·", HudAvatar.indicatorFrame("查 MC百科：幽冥锤", 2));
        // Wraps, rather than running off the end of the frames.
        assertEquals("查 MC百科：幽冥锤 ·", HudAvatar.indicatorFrame("查 MC百科：幽冥锤", 3));

        // Before any lookup there is no name, and the dots carry the whole indicator - the
        // original behaviour, still what a turn looks like while the first call is chosen.
        assertEquals("·", HudAvatar.indicatorFrame(null, 0));
        assertEquals("· · ·", HudAvatar.indicatorFrame(null, 2));
        assertEquals("·", HudAvatar.indicatorFrame("  ", 0), "a blank name is not a name");
    }

    @Test void followupWaitsForTheCorrectGreetingToDwellOnScreen() {
        assertFalse(HudAvatar.replyPresentationFinished("问候", null, 0, 10_000, 5_000));
        assertFalse(HudAvatar.replyPresentationFinished("问候", "旧消息", 1_000, 10_000, 5_000));
        assertFalse(HudAvatar.replyPresentationFinished("问候", "问候", 1_000, 5_999, 5_000));
        assertTrue(HudAvatar.replyPresentationFinished("问候", "问候", 1_000, 6_000, 5_000));
    }
}
