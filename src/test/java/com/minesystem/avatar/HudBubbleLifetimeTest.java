package com.minesystem.avatar;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudBubbleLifetimeTest {
    @Test void keepUntilNextRemainsVisibleWithoutTheUnreadBadgeOrVoice() {
        long deadline = HudBubbleLifetime.deadline(10_000, 0);
        assertNotEquals(0L, deadline, "zero is the existing HUD hidden-state sentinel");
        assertEquals(Long.MAX_VALUE, deadline);
        assertTrue(10_000L + 365L * 24 * 60 * 60 * 1000 < deadline);
    }

    @Test void finiteLifetimeUsesTheConfiguredCountdownAndCannotOverflow() {
        assertEquals(22_000L, HudBubbleLifetime.deadline(10_000, 12));
        assertEquals(310_000L, HudBubbleLifetime.deadline(10_000, 300));
        assertEquals(Long.MAX_VALUE, HudBubbleLifetime.deadline(Long.MAX_VALUE - 100, 12));
    }

    @Test void persistentVisibilityDoesNotStrandTheSilentGreetingHandoff() {
        long dwell = HudBubbleLifetime.presentationDwellMillis(0);
        assertEquals(5000L, dwell);
        assertFalse(HudAvatar.replyPresentationFinished("greeting", "greeting", 1000, 5999, dwell));
        assertTrue(HudAvatar.replyPresentationFinished("greeting", "greeting", 1000, 6000, dwell));
        assertEquals(Long.MAX_VALUE, HudBubbleLifetime.deadline(1000, 0),
                "finishing presentation does not hide the persistent bubble");
        assertEquals(12000L, HudBubbleLifetime.presentationDwellMillis(12));
    }
}
