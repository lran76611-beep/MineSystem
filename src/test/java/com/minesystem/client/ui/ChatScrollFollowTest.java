package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChatScrollFollowTest {
    @Test
    void explicitReplayFollowsAllLayoutCommitsEvenBeforeGeometryExists() {
        ChatScrollFollow follow = new ChatScrollFollow();
        follow.requestBottom();
        assertIdle(follow.update(0, 0, 0));
        assertEquals(800, follow.update(1000, 200, 0));
        assertEquals(1800, follow.update(2000, 200, 800));
        assertEquals(7800, follow.update(8000, 200, 1800));
        assertIdle(follow.update(8000, 200, 7800));
    }

    @Test
    void initialNearBottomReaderFollowsButOlderHistoryReaderDoesNot() {
        ChatScrollFollow near = new ChatScrollFollow();
        assertEquals(800, near.update(1000, 200, 780));
        assertEquals(900, near.update(1100, 200, 800));

        ChatScrollFollow older = new ChatScrollFollow();
        assertIdle(older.update(1000, 200, 300));
        assertIdle(older.update(1100, 200, 300));
    }

    @Test
    void upwardTargetDisengagesBeforeAnimationAndDespiteSimultaneousGrowth() {
        ChatScrollFollow follow = new ChatScrollFollow();
        follow.requestBottom();
        assertEquals(800, follow.update(1000, 200, 0));
        // AUI changes the target immediately, while its animated offset may still be at zero.
        assertIdle(follow.update(1500, 200, 760));
        assertIdle(follow.update(1700, 200, 760));
        assertIdle(follow.update(1700, 200, 760));
    }

    @Test
    void evenASmallUpwardScrollIsNotUndoneOnTheNextAppend() {
        ChatScrollFollow follow = new ChatScrollFollow();
        assertEquals(800, follow.update(1000, 200, 800));
        assertIdle(follow.update(1000, 200, 790));
        assertIdle(follow.update(1100, 200, 790));
    }

    @Test
    void returningNearBottomResumesButScrollingDownInOldHistoryDoesNot() {
        ChatScrollFollow follow = new ChatScrollFollow();
        assertIdle(follow.update(1000, 200, 300));
        assertIdle(follow.update(1000, 200, 450));
        assertEquals(800, follow.update(1000, 200, 785));
        assertEquals(1800, follow.update(2000, 200, 800));
    }

    @Test
    void explicitCommandResumesFollowingAfterScrollingAway() {
        ChatScrollFollow follow = new ChatScrollFollow();
        assertIdle(follow.update(1000, 200, 300));
        follow.requestBottom();
        assertEquals(800, follow.update(1000, 200, 300));
        assertEquals(1800, follow.update(2000, 200, 800));
    }

    @Test
    void shrinksAndViewportChangesUseExactLimitsWithoutOverscrollOrFalseDisengagement() {
        ChatScrollFollow follow = new ChatScrollFollow();
        assertEquals(800, follow.update(1000, 200, 800));
        assertEquals(400, follow.update(600, 200, 400));
        assertEquals(300, follow.update(600, 300, 400));
        assertEquals(900, follow.update(1200, 300, 300));
        assertEquals(0, follow.update(100, 300, 0));
        assertEquals(700, follow.update(1000, 300, 0));
    }

    @Test
    void documentsHaveIndependentFollowStateAndUnknownGeometryDoesNotLoseIntent() {
        ChatScrollFollow older = new ChatScrollFollow();
        ChatScrollFollow replay = new ChatScrollFollow();
        replay.requestBottom();
        assertIdle(replay.update(1000, Double.NaN, 0));
        assertIdle(older.update(1000, 200, 100));
        assertEquals(800, replay.update(1000, 200, 0));
        assertIdle(older.update(2000, 200, 100));
        assertEquals(1800, replay.update(2000, 200, 800));
    }

    @Test
    void theAnchoredRowIsTrackedAcrossSeveralDeferredLayoutSteps() {
        ChatScrollFollow follow = new ChatScrollFollow();
        follow.requestAnchor(0, 100);
        // The prepend has not been laid out yet: nothing above the reader's row has moved,
        // so the offset is left alone and adopted as the one to compare against.
        assertIdle(follow.anchorTarget(100, 0));
        // The page is measured: the row it was anchored to has moved 240px down.
        assertEquals(240, follow.anchorTarget(340, 0));
        follow.anchorMoved(340, 240);
        assertIdle(follow.anchorTarget(340, 240));
        // A collapsed group inside the page is measured on the commit after that.
        assertEquals(390, follow.anchorTarget(490, 240));
        follow.anchorMoved(490, 390);
        assertIdle(follow.anchorTarget(490, 390));
        // Growth below the anchored row - a streaming reply - must not pull the reader
        // down to the bottom of the transcript.
        assertIdle(follow.update(1000, 200, 390));
        assertIdle(follow.update(4000, 200, 390));
    }

    @Test
    void aReaderWhoMovesTheOffsetThemselvesTakesTheAnchorOverAndFollowResumes() {
        ChatScrollFollow follow = new ChatScrollFollow();
        follow.requestAnchor(0, 100);
        assertIdle(follow.anchorTarget(100, 0));
        assertEquals(240, follow.anchorTarget(340, 0));
        follow.anchorMoved(340, 240);

        // Wheeling away from the pinned offset is the reader's move, not a layout step.
        assertIdle(follow.anchorTarget(340, 100));
        assertFalse(follow.anchoring(), "the reader's own scrolling releases the anchor");
        assertIdle(follow.anchorTarget(340, 100));

        // Back near the bottom, the ordinary follow rule picks the transcript up again.
        assertIdle(follow.update(1000, 200, 100));
        assertEquals(1800, follow.update(2000, 200, 790));
    }

    @Test
    void anExplicitCommandClearsAStaleAnchor() {
        ChatScrollFollow follow = new ChatScrollFollow();
        follow.requestAnchor(120, 300);
        assertIdle(follow.anchorTarget(300, 120));
        assertEquals(180, follow.anchorTarget(360, 120));
        follow.anchorMoved(360, 180);

        follow.requestBottom();
        assertFalse(follow.anchoring());
        assertIdle(follow.anchorTarget(360, 180));
        assertEquals(800, follow.update(1000, 200, 180));
    }

    private static void assertIdle(double target) {
        assertTrue(Double.isNaN(target), "must preserve the reader's target, got " + target);
    }
}
