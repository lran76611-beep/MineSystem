package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AbandonConfirmationTest {
    @Test
    void confirmationMustBeTheSecondClickWithinThreeSeconds() {
        AbandonConfirmation confirmation = new AbandonConfirmation();
        assertFalse(confirmation.confirmOrArm("q1", 1_000L));
        assertTrue(confirmation.confirmOrArm("q1", 4_000L), "the exact three-second boundary is valid");
        assertFalse(confirmation.confirmOrArm("q1", 5_000L), "a new attempt must be armed again");
        assertFalse(confirmation.confirmOrArm("q1", 8_001L), "an expired arm cannot abandon");
    }

    @Test
    void confirmationsAreIsolatedAndCanBeClearedByAuthoritativeState() {
        AbandonConfirmation confirmation = new AbandonConfirmation();
        assertFalse(confirmation.confirmOrArm("q1", 10L));
        assertFalse(confirmation.confirmOrArm("q2", 10L));
        assertTrue(confirmation.confirmOrArm("q1", 20L));
        confirmation.retain(id -> !"q2".equals(id));
        assertFalse(confirmation.confirmOrArm("q2", 30L));
    }
}
