package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * When a clip counts as finished, which is what drives the return to the resting pose.
 *
 * <p>The reported fault: switching expressions worked, but the expression stayed frozen
 * instead of settling back to the idle. An expression clip is a one-shot and holds its
 * last frame on purpose, so nothing in it signalled "done" and the stage had no way to know
 * the pose had arrived and could be returned from.
 *
 * <p>Tested against the real rule rather than a copy of it. Constructing a clip needs the
 * loader and a GL context, so the decision lives in a package-private static that both the
 * clip and this test call.
 */
class ExpressionReturnTest {

    private static final long DURATION = 4567L;

    @Test
    void aOneShotReportsFinishedOnlyAfterItsDuration() {
        assertFalse(PortraitTexture.isFinished(1_000L, DURATION, false, 1_000L), "just started");
        assertFalse(PortraitTexture.isFinished(1_000L, DURATION, false, 1_000L + DURATION - 1),
                "still playing");
        assertTrue(PortraitTexture.isFinished(1_000L, DURATION, false, 1_000L + DURATION),
                "exactly finished");
        assertTrue(PortraitTexture.isFinished(1_000L, DURATION, false, 1_000L + DURATION + 5_000),
                "held past the end");
    }

    @Test
    void aLoopingClipNeverFinishes() {
        // The idle loops. If it could report finished, the return logic would keep
        // re-triggering it against itself.
        assertFalse(PortraitTexture.isFinished(1_000L, DURATION, true, 1_000L));
        assertFalse(PortraitTexture.isFinished(1_000L, DURATION, true, 1_000_000L));
    }

    @Test
    void aClipThatNeverStartedIsNotFinished() {
        // startedAt == 0 means "not playing", which must not read as "done" — a layer that
        // was never shown would otherwise be replaced immediately.
        assertFalse(PortraitTexture.isFinished(0L, DURATION, false, 1_000_000L));
        assertFalse(PortraitTexture.isFinished(0L, DURATION, true, 1_000_000L));
    }

    @Test
    void aReplayRestartsTheWait() {
        // play() calls restart(), which moves startedAt forward, so a replayed expression
        // is not immediately finished.
        long restartedAt = 10_000L;
        assertFalse(PortraitTexture.isFinished(restartedAt, DURATION, false, restartedAt + 100),
                "a fresh replay must not inherit the previous play's completion");
        assertTrue(PortraitTexture.isFinished(restartedAt, DURATION, false,
                restartedAt + DURATION));
    }
}
