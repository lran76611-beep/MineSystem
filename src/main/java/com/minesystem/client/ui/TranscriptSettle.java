package com.minesystem.client.ui;

/**
 * The loading state of a transcript that is being filled from history: the chat page's message list and
 * the HUD's pinned window.
 *
 * <p>AUI lays a long history out over several frames (bubbles wrap, a collapsed tool group is measured a
 * frame later, images settle), and the list follows its bottom as it grows. Shown while that happens, the
 * messages visibly jumped. While this gate is open the list is kept hidden and a short loading line is
 * shown instead; it closes once the content height has held still for {@link #STABLE_FRAMES} frames with
 * the list at its bottom, or after {@link #TIMEOUT_MS} whatever happens, so nothing can stay hidden.
 *
 * <p>The loading line only appears after {@link #LOADER_DELAY_MS}: a short history settles before that and
 * should not flash it. No DOM here, so the rule can be exercised without a client.
 */
public final class TranscriptSettle {
    public static final int STABLE_FRAMES = 3;
    public static final long TIMEOUT_MS = 2000L;
    public static final long LOADER_DELAY_MS = 150L;
    private static final double EPSILON = 0.5;

    private boolean active;
    private long startedAt;
    private double lastHeight = Double.NaN;
    private int stable;

    /** Opens the gate: the list is about to be filled. */
    public void begin(long now) {
        active = true;
        startedAt = now;
        lastHeight = Double.NaN;
        stable = 0;
    }

    public boolean active() {
        return active;
    }

    /** Closes the gate without waiting, e.g. when the page goes away. */
    public void finish() {
        active = false;
    }

    /**
     * One frame's observation.
     *
     * @param contentHeight the list's scroll height after this frame's layout
     * @param atBottom      whether the offset on screen is at the bottom
     * @return true on the frame the gate closes, so the caller reveals the list exactly once
     */
    public boolean observe(double contentHeight, boolean atBottom, long now) {
        if (!active) return false;
        if (now - startedAt >= TIMEOUT_MS) {
            active = false;
            return true;
        }
        if (Double.isFinite(contentHeight) && Double.isFinite(lastHeight)
                && Math.abs(contentHeight - lastHeight) < EPSILON) stable++;
        else stable = 0;
        lastHeight = contentHeight;
        if (stable >= STABLE_FRAMES && atBottom) {
            active = false;
            return true;
        }
        return false;
    }

    /** Whether the loading line should be on screen now. */
    public boolean showLoader(long now) {
        return active && now - startedAt >= LOADER_DELAY_MS;
    }

    /** Whether an offset is at the bottom of content {@code contentHeight} tall in a {@code viewport} tall box. */
    public static boolean atBottom(double scrollTop, double contentHeight, double viewport) {
        if (!Double.isFinite(scrollTop) || !Double.isFinite(contentHeight) || !Double.isFinite(viewport)) return false;
        double bottom = Math.max(0.0, contentHeight - viewport);
        return Math.abs(scrollTop - bottom) <= 1.0 || scrollTop >= bottom;
    }
}
