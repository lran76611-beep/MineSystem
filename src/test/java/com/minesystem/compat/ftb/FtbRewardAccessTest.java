package com.minesystem.compat.ftb;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FtbRewardAccessTest {
    @Test void completionUsesClaimabilityWithTerminalAndRewardlessFallbacks() {
        assertTrue(FtbRewardAccess.completion(true, false, true, false));
        // FTB completion is authoritative even when rewards are still locked or unclaimed.
        assertTrue(FtbRewardAccess.completion(true, false, false, false));
        assertTrue(FtbRewardAccess.completion(true, false, false, true));
        assertTrue(FtbRewardAccess.completion(true, true, false, false));
        assertFalse(FtbRewardAccess.completion(false, true, false, false));
        assertFalse(FtbRewardAccess.completion(false, false, false, true));
        assertFalse(FtbRewardAccess.completion(false, false, true, false));
    }

    @Test void blockedRewardsAreNotClaimable() {
        assertEquals(FtbRewardAccess.Status.BLOCKED, FtbRewardAccess.status("CAN_CLAIM", true));
        assertEquals(FtbRewardAccess.Status.READY, FtbRewardAccess.status("CAN_CLAIM", false));
        assertEquals(FtbRewardAccess.Status.CLAIMED, FtbRewardAccess.status("CLAIMED", true));
        assertEquals(FtbRewardAccess.Status.LOCKED, FtbRewardAccess.status("CANT_CLAIM", false));
    }

}
