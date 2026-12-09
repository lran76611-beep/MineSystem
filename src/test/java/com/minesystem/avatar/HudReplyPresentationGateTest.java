package com.minesystem.avatar;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudReplyPresentationGateTest {
    @Test
    void generatedButUnpresentedReplyDefersOrdinaryProactive() {
        HudSentenceTimeline timeline = new HudSentenceTimeline();
        timeline.begin(10L, false);
        timeline.append("A sentence. Another sentence.", 0L, 8, 0L);
        timeline.end(0L, 8, 0L);
        assertFalse(timeline.presentedAll(10L));
        assertTrue(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 10L,
                timeline.presentedAll(10L)));
        long now = 1_000_000L;
        for (int i = 0; i < 8 && !timeline.presentedAll(10L); i++, now += 1_000_000L) timeline.tick(now, 8, 0L);
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 10L,
                timeline.presentedAll(10L)));
    }

    @Test
    void pauseHoldAndSpeechFailureFallbackRemainPresentationOwned() {
        HudSentenceTimeline paused = new HudSentenceTimeline();
        paused.begin(11L, false);
        paused.append("Held text.", 0L, 8, 100L);
        paused.end(0L, 8, 100L);
        paused.togglePause(1L);
        assertFalse(paused.presentedAll(11L));
        assertTrue(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 11L, paused.presentedAll(11L)));
        paused.tick(100_000L, 8, 100L);
        assertFalse(paused.presentedAll(11L));
        paused.togglePause(2L);
        paused.hold(true, 2L);
        assertFalse(paused.presentedAll(11L));
        paused.tick(200_000L, 8, 100L);
        assertTrue(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 11L, paused.presentedAll(11L)));
        paused.hold(false, 200_001L);
        for (int i = 1; i <= 5; i++) paused.tick(200_001L + i * 100_000L, 8, 100L);
        assertTrue(paused.presentedAll(11L));

        HudSentenceTimeline fallback = new HudSentenceTimeline();
        fallback.begin(12L, true);
        fallback.append("Fallback text.", 0L, 8, 100L);
        fallback.end(0L, 8, 100L);
        assertTrue(fallback.speechFailure(0L, 8, 100L));
        assertFalse(fallback.presentedAll(12L));
        assertTrue(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 12L, fallback.presentedAll(12L)));
        for (int i = 1; i <= 5; i++) fallback.tick(i * 100_000L, 8, 100L);
        assertTrue(fallback.presentedAll(12L));
    }

    @Test
    void disabledHiddenAndUnownedHudDoNotBlock() {
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(false, true, 13L, false));
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(true, false, 13L, false));
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 0L, false));
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, Long.MIN_VALUE, false));
        assertFalse(HudReplyPresentationGate.blocksOrdinaryProactive(true, true, 13L, true));
    }

    @Test
    void finalUnpunctuatedTailAndWhitespaceAreConsumedOnlyOnce() {
        for (String text : new String[] {"A final tail without punctuation", "Complete。   ", "Only whitespace follows。\n\t"}) {
            HudSentenceTimeline timeline = new HudSentenceTimeline();
            timeline.begin(20L, false);
            timeline.append(text, 1000L, 8, 1600L);
            timeline.end(1001L, 8, 1600L);
            for (int i = 1; i <= 10; i++) timeline.tick(1001L + i * 100_000L, 8, 1600L);
            assertTrue(timeline.presentedAll(20L), text);
            timeline.end(2_000_000L, 8, 1600L);
            assertTrue(timeline.presentedAll(20L), "duplicate end must not restore the final tail");
        }
    }
}
