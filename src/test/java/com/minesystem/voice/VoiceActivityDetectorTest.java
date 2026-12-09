package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceActivityDetectorTest {

    private static VoiceActivityDetector detector() {
        // 60 ms (3 frames) of loudness to start, 900 ms (45 frames) of silence to end.
        return new VoiceActivityDetector(3, 45);
    }

    @Test
    void aShortBurstDoesNotStartCapture() {
        VoiceActivityDetector detector = detector();
        feed(detector, true, 2);
        assertFalse(detector.capturing(), "two loud frames (40 ms) are a click, not a word");
        assertEquals(0, feedAndCount(detector, false, 60));
    }

    @Test
    void sustainedLoudnessStartsCapture() {
        VoiceActivityDetector detector = detector();
        assertEquals(VoiceActivityDetector.Event.NONE, detector.feed(true));
        assertEquals(VoiceActivityDetector.Event.NONE, detector.feed(true));
        assertEquals(VoiceActivityDetector.Event.START, detector.feed(true), "the third loud frame starts it");
        assertTrue(detector.capturing());
    }

    @Test
    void silenceBetweenWordsDoesNotEndCapture() {
        VoiceActivityDetector detector = detector();
        feed(detector, true, 3);
        assertEquals(0, feedAndCount(detector, false, 44), "44 quiet frames stay inside the segment");
        assertTrue(detector.capturing());
        assertEquals(VoiceActivityDetector.Event.END, detector.feed(false), "the 45rd quiet frame ends it");
        assertFalse(detector.capturing());
    }

    @Test
    void aNewUtteranceCanStartAfterAnEnd() {
        VoiceActivityDetector detector = detector();
        feed(detector, true, 3);
        feed(detector, false, 45);
        assertFalse(detector.capturing());
        // The start condition is a fresh burst, not a leftover count.
        assertEquals(VoiceActivityDetector.Event.NONE, detector.feed(true));
        assertEquals(VoiceActivityDetector.Event.NONE, detector.feed(true));
        assertEquals(VoiceActivityDetector.Event.START, detector.feed(true));
        assertTrue(detector.capturing(), "the next utterance is a fresh segment");
    }

    @Test
    void resetDropsTheOpenSegment() {
        VoiceActivityDetector detector = detector();
        feed(detector, true, 3);
        assertTrue(detector.capturing());
        detector.reset();
        assertFalse(detector.capturing());
        // After a reset the start condition needs a full burst again.
        assertEquals(VoiceActivityDetector.Event.NONE, detector.feed(true));
    }

    @Test
    void framesConvertsMillisecondsUpward() {
        assertEquals(1, VoiceActivityDetector.frames(1, 20));
        assertEquals(1, VoiceActivityDetector.frames(20, 20));
        assertEquals(2, VoiceActivityDetector.frames(21, 20));
        assertEquals(45, VoiceActivityDetector.frames(900, 20));
    }

    private static void feed(VoiceActivityDetector detector, boolean loud, int frames) {
        for (int i = 0; i < frames; i++) detector.feed(loud);
    }

    private static int feedAndCount(VoiceActivityDetector detector, boolean loud, int frames) {
        int events = 0;
        for (int i = 0; i < frames; i++) {
            if (detector.feed(loud) != VoiceActivityDetector.Event.NONE) events++;
        }
        return events;
    }
}
