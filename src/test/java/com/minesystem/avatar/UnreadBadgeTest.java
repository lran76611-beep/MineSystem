package com.minesystem.avatar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The unread badge's label.
 *
 * <p>A tag on the art can only be so wide before it covers the portrait, so the count is
 * capped — and past the cap the exact number stops meaning anything anyway. Tested as its
 * own rule so the cap is stated once rather than inlined where a change would be easy to
 * miss.
 */
class UnreadBadgeTest {

    @Test
    void nothingUnreadShowsNoBadge() {
        // Empty means "no tag", which the caller turns into display:none. Not "0" — a zero
        // would sit there claiming a message that does not exist.
        assertEquals("", HudAvatar.badgeLabel(0));
        assertEquals("", HudAvatar.badgeLabel(-1));
    }

    @Test
    void theCountIsShownUpToTheCap() {
        assertEquals("1", HudAvatar.badgeLabel(1));
        assertEquals("4", HudAvatar.badgeLabel(4));
        assertEquals("9", HudAvatar.badgeLabel(9));
    }

    @Test
    void pastTheCapItReadsAsNinePlus() {
        // A wider tag would sit over the art, and above single digits the exact value stops
        // being useful.
        assertEquals("9+", HudAvatar.badgeLabel(10));
        assertEquals("9+", HudAvatar.badgeLabel(137));
    }

    @Test
    void theLabelIsNeverWiderThanThreeCharacters() {
        for (int unread : new int[]{0, 1, 9, 10, 99, 12345}) {
            String label = HudAvatar.badgeLabel(unread);
            assertTrue(label.length() <= 3, "(" + unread + ") produced '" + label + "'");
        }
    }
}
