package com.minesystem.client.ui;

/**
 * Bottom-follow and prepend-anchor policy, driven by the intended offset rather than
 * AUI's lagging animated position.
 *
 * <p>The anchor is the transcript row the reader was looking at, tracked by its own
 * position in the transcript instead of by a content-height delta. AUI lays a prepended
 * page out over its own commit — and a collapsed tool group inside it can be measured a
 * frame later still — so a single height step compensates only the first of them and the
 * rest shows up as the transcript jumping. Tracking the row means every further layout
 * change above it is compensated for as long as the reader has not moved.
 *
 * <p>No DOM here: both rules are driven by numbers so they can be exercised without a
 * client.
 */
final class ChatScrollFollow {
    private static final double NEAR_BOTTOM = 24.0;
    private static final double EPSILON = 0.5;

    private boolean initialized;
    private boolean following;
    private boolean requested;
    private double previousBottom;
    private double previousTarget;

    /** Anchor state: the reader's row, where it was last seen, and the offset it asked for. */
    private boolean anchored;
    private boolean anchorHasBaseline;
    private double anchorScroll;
    private double anchorOffset;
    private double anchorApplied = Double.NaN;

    void requestBottom() {
        releaseAnchor();
        requested = true;
    }

    /**
     * Anchors the view to the row that sits at {@code contentOffset} while the reader's
     * offset is {@code scrollTop} (kept only for the case where AUI reports no offset).
     *
     * <p>{@code contentOffset} is the row's position in the transcript, measured before
     * the older history is inserted; a non-finite value (no geometry yet) is measured on
     * the first correction instead, which starts tracking from there.
     */
    void requestAnchor(double scrollTop, double contentOffset) {
        if (!Double.isFinite(scrollTop)) return;
        anchored = true;
        anchorHasBaseline = Double.isFinite(contentOffset);
        anchorScroll = Math.max(0.0, scrollTop);
        anchorOffset = contentOffset;
        anchorApplied = Double.NaN;
        following = false;
        requested = false;
    }

    boolean anchoring() {
        return anchored;
    }

    /** True when new content should settle layout and follow the transcript bottom. */
    boolean wantsBottom() {
        return !anchored && (following || requested);
    }

    /**
     * Adopts the scroll target AUI actually kept after clamping so a framework clamp never
     * reads as a manual upward scroll on the next frame.
     */
    void confirmTarget(double appliedTarget) {
        if (!Double.isFinite(appliedTarget) || anchored || !following) return;
        previousTarget = Math.max(0.0, appliedTarget);
    }

    /** Hands the offset back to the reader. */
    void releaseAnchor() {
        anchored = false;
        anchorHasBaseline = false;
        anchorApplied = Double.NaN;
    }

    /**
     * Returns the offset that keeps the anchored row where it was, or NaN when it has not
     * moved.
     *
     * <p>The correction is the row's movement added to the offset now in effect, so a
     * reader who has moved that offset themselves simply takes the anchor over: that is
     * judged against {@code target} before any correction overwrites it. Because the
     * movement is measured against the last observation rather than the captured offset,
     * the capture and the prepend are free to be a frame apart.
     *
     * @param contentOffset where the anchored row now sits in the transcript
     * @param target        the offset currently requested, which is what the reader's own
     *                      scrolling writes
     */
    double anchorTarget(double contentOffset, double target) {
        if (!anchored) return Double.NaN;
        if (Double.isFinite(anchorApplied) && Double.isFinite(target)
                && Math.abs(target - anchorApplied) > EPSILON) {
            releaseAnchor();
            return Double.NaN;
        }
        if (!Double.isFinite(contentOffset)) return Double.NaN;
        if (!anchorHasBaseline) {
            anchorHasBaseline = true;
            anchorOffset = contentOffset;
            if (Double.isFinite(target)) anchorApplied = target;
            return Double.NaN;
        }
        double moved = contentOffset - anchorOffset;
        if (Math.abs(moved) <= EPSILON) {
            // Nothing above the reader's row has moved yet. The offset in effect is adopted
            // as the one to compare against, so the reader's own scrolling still releases
            // the anchor even if AUI clamped the wheel to a slightly different value.
            if (Double.isFinite(target)) anchorApplied = target;
            return Double.NaN;
        }
        return Math.max(0.0, (Double.isFinite(target) ? target : anchorScroll) + moved);
    }

    /**
     * Confirms a correction: the anchored row now sits at {@code contentOffset}, and the
     * offset the transcript took is {@code appliedTarget} - AUI clamps, so that is not
     * necessarily the value asked for.
     */
    void anchorMoved(double contentOffset, double appliedTarget) {
        if (Double.isFinite(contentOffset)) anchorOffset = contentOffset;
        if (Double.isFinite(appliedTarget)) anchorApplied = appliedTarget;
    }

    /** Returns an exact bottom target, or NaN when the reader's offset should be left alone. */
    double update(double contentHeight, double viewportHeight, double target) {
        if (!Double.isFinite(contentHeight) || !Double.isFinite(viewportHeight)
                || !Double.isFinite(target) || viewportHeight <= 0) return Double.NaN;
        double bottom = Math.max(0.0, contentHeight - viewportHeight);
        if (anchored) {
            // The reader's row is pinned: growth below it - a streaming reply, the next
            // page - must not pull the reader down to the bottom. The bookkeeping is kept
            // current so handing the offset back later cannot produce a jump.
            initialized = true;
            following = false;
            requested = false;
            previousBottom = bottom;
            previousTarget = target;
            return Double.NaN;
        }
        boolean resumed = false;
        if (requested) {
            following = true;
        } else if (!initialized) {
            following = target >= bottom - NEAR_BOTTOM;
        } else if (following) {
            // Layout may clamp a target when content shrinks; that is not an upward gesture.
            if (target < Math.min(previousTarget, bottom) - EPSILON) following = false;
        } else if (target > previousTarget + EPSILON
                && target >= Math.min(previousBottom, bottom) - NEAR_BOTTOM) {
            following = true;
            resumed = true;
        }

        boolean scroll = following && (requested || !initialized || resumed
                || Math.abs(bottom - previousBottom) > EPSILON);
        initialized = true;
        requested = false;
        previousBottom = bottom;
        previousTarget = scroll ? bottom : target;
        return scroll ? bottom : Double.NaN;
    }
}
