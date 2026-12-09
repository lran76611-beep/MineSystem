package com.minesystem.proactive;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * Holds back the companion's own unprompted speech (proactive lines and planning-result
 * announcements) while the client is still settling right after joining a world.
 *
 * <p>The gate opens for the rest of the session when any of these happens first: the frame rate has
 * been steady (every frame under {@link #FRAME_LIMIT_NANOS}) for {@link #STABLE_WINDOW_NANOS};
 * {@link #MAX_WAIT_MS} have passed since {@link #arm}; or the player spoke
 * ({@link #openForSession()}). A gate that was never armed (no world joined yet, unit tests) is open:
 * there is nothing to settle, and it must not silence anything outside a real world join.
 * Pure logic - callers pass the clock - so it is testable without a client.
 */
public final class ProactiveReadyGate {
    public static final long STABLE_WINDOW_NANOS = 3_000_000_000L;
    public static final long FRAME_LIMIT_NANOS = 50_000_000L;
    public static final long MAX_WAIT_MS = 45_000L;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ProactiveReadyGate SHARED = new ProactiveReadyGate();

    public static ProactiveReadyGate shared() { return SHARED; }

    private boolean open = true;
    private long armedAtMs;
    private long lastFrameNanos;
    private boolean haveFrame;
    private long stableSinceNanos;
    private boolean haveStable;
    private String reason = "never armed";

    /** A world was joined: close the gate and restart the stability window. */
    public synchronized void arm(long nowMs) {
        open = false;
        armedAtMs = nowMs;
        haveFrame = false;
        haveStable = false;
        reason = "armed";
    }

    /** Leaving the world: nothing to settle until the next join. */
    public synchronized void disarm() {
        open = true;
        reason = "no world";
    }

    /** One rendered frame; {@code nanoTime} is {@link System#nanoTime()} at that frame. */
    public synchronized void frame(long nanoTime) {
        if (open) return;
        if (haveFrame) {
            long delta = nanoTime - lastFrameNanos;
            if (delta >= FRAME_LIMIT_NANOS) {
                haveStable = false;
            } else if (!haveStable) {
                haveStable = true;
                stableSinceNanos = lastFrameNanos;
            }
            if (haveStable && nanoTime - stableSinceNanos >= STABLE_WINDOW_NANOS) openNow("frame rate stable");
        }
        lastFrameNanos = nanoTime;
        haveFrame = true;
    }

    /** The player started talking to her: from here on she may speak. */
    public synchronized void openForSession() {
        if (!open) openNow("player message");
    }

    public synchronized boolean ready(long nowMs) {
        if (!open && nowMs - armedAtMs >= MAX_WAIT_MS) openNow("max wait " + MAX_WAIT_MS / 1000 + "s reached");
        return open;
    }

    public synchronized String reason() { return reason; }

    private void openNow(String why) {
        open = true;
        reason = why;
        LOGGER.info("[minesystem] proactive speech enabled: {}", why);
    }
}
