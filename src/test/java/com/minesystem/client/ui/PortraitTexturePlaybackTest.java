package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Regression coverage for portrait clip frame-due scheduling and lookahead prefetch. */
class PortraitTexturePlaybackTest {

    @Test
    void lateDecodedFrameUnderSlowUiStillUploadsInsteadOfLivelockingAtZeroFps() {
        int steps = 121; // matches shipped 24fps demon/idle clip
        long durationMs = 5042L;

        // Simulate a slow render loop (55ms/frame > 41.67ms video frame interval) where
        // each decode completes ~1 frame after the playhead advances.
        int cursor = -1;
        int decodedIndex = -1;
        int requestedIndex = -1;
        int uploadedFrames = 0;

        for (int renderFrame = 0; renderFrame < 12; renderFrame++) {
            long now = 10_000L + renderFrame * 55L;
            int target = (int) (((now - 10_000L) * steps / durationMs) % steps);

            // Previous frame's background decode finishes before this render tick.
            if (requestedIndex >= 0) {
                decodedIndex = requestedIndex;
                requestedIndex = -1;
            }

            if (PortraitTexture.isDecodedFrameDue(decodedIndex, target, cursor, steps, true)) {
                cursor = decodedIndex;
                decodedIndex = -1;
                uploadedFrames++;
                int next = cursor != target ? target : PortraitTexture.nextFrameIndex(target, steps, true);
                if (next >= 0 && next != cursor && next != decodedIndex) requestedIndex = next;
            } else if (target != cursor && target != decodedIndex) {
                requestedIndex = target;
            }
        }

        assertTrue(uploadedFrames >= 10,
                "portrait must keep advancing under slow frames instead of livelocking; uploaded=" + uploadedFrames);
        assertTrue(cursor >= 10, "playhead cursor must track forward smoothly; cursor=" + cursor);
    }

    @Test
    void earlyPrefetchedFrameWaitsUntilItsTimestampAndWrapsCleanly() {
        int steps = 121;
        assertEquals(11, PortraitTexture.nextFrameIndex(10, steps, true));
        assertEquals(0, PortraitTexture.nextFrameIndex(120, steps, true), "looping clip prefetches frame 0 at end");

        // Early prefetch (1 step ahead of playhead) must NOT upload early.
        assertFalse(PortraitTexture.isDecodedFrameDue(11, 10, 10, steps, true));
        assertFalse(PortraitTexture.isDecodedFrameDue(0, 120, 120, steps, true), "wrap-around prefetch waits for frame 0");

        // Exact match uploads immediately.
        assertTrue(PortraitTexture.isDecodedFrameDue(11, 11, 10, steps, true));
        assertTrue(PortraitTexture.isDecodedFrameDue(0, 0, 120, steps, true));

        // Slightly late frame across wrap-around (decoded 120 while target already wrapped to 0 or 1) uploads immediately.
        assertTrue(PortraitTexture.isDecodedFrameDue(120, 0, 119, steps, true));
        assertTrue(PortraitTexture.isDecodedFrameDue(120, 1, 119, steps, true));

        // Already-displayed frame never re-uploads.
        assertFalse(PortraitTexture.isDecodedFrameDue(10, 10, 10, steps, true));
    }

    @Test
    void oneShotClipAdvancesThroughLateFramesAndStopsAtFinalFrame() {
        int steps = 39;
        assertEquals(1, PortraitTexture.nextFrameIndex(0, steps, false));
        assertEquals(-1, PortraitTexture.nextFrameIndex(38, steps, false), "one-shot stops prefetching on final frame");

        // Late frame behind playhead uploads; early prefetched frame waits.
        assertTrue(PortraitTexture.isDecodedFrameDue(10, 12, 9, steps, false));
        assertFalse(PortraitTexture.isDecodedFrameDue(11, 10, 10, steps, false));
        assertTrue(PortraitTexture.isDecodedFrameDue(38, 38, 37, steps, false));
        assertFalse(PortraitTexture.isDecodedFrameDue(38, 38, 38, steps, false));

        assertFalse(PortraitTexture.isFinished(1000L, 1625L, false, 2624L));
        assertTrue(PortraitTexture.isFinished(1000L, 1625L, false, 2625L));
        assertFalse(PortraitTexture.isFinished(1000L, 5042L, true, 999_999L));
    }
}
