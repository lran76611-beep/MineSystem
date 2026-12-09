package com.minesystem.compat.ftb;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FtbSharedTeamAttributionTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void soloPersonalTeamAndSingleMemberPartyAreAttributedToPlayer() {
        assertFalse(FtbTeamsResolver.isSharedTeamMembership(false, true, Set.of(ALICE), ALICE),
                "default personal player team belongs solely to this player");
        assertFalse(FtbTeamsResolver.isSharedTeamMembership(false, true, List.of(), ALICE),
                "personal player team is solo even if member collection is omitted");
        assertFalse(FtbTeamsResolver.isSharedTeamMembership(false, false, Set.of(ALICE), ALICE),
                "a 1-member party containing only this player is also solo");
    }

    @Test
    void multiMemberPartyServerTeamOrUnknownMembershipFailClosedAsShared() {
        assertTrue(FtbTeamsResolver.isSharedTeamMembership(false, false, Set.of(ALICE, BOB), ALICE),
                "multi-member party completions are shared and unattributed");
        assertTrue(FtbTeamsResolver.isSharedTeamMembership(true, false, Set.of(ALICE), ALICE),
                "server teams are shared");
        assertTrue(FtbTeamsResolver.isSharedTeamMembership(false, false, Set.of(BOB), ALICE),
                "party without the player as sole member fails closed");
        assertTrue(FtbTeamsResolver.isSharedTeamMembership(false, false, null, ALICE),
                "unknown party membership fails closed");
        assertTrue(FtbTeamsResolver.isSharedTeamMembership(false, true, Set.of(ALICE), null),
                "missing player uuid fails closed");
    }
}
