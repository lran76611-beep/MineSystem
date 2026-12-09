package com.minesystem.goals;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GoalAffinityEvidenceTest {
    @Test void onlyFreshPersonalTransitionsQualify() {
        assertTrue(GoalAffinityEvidence.newPersonalCompletion(true, false, true, false));
        assertFalse(GoalAffinityEvidence.newPersonalCompletion(false, false, true, false));
        assertFalse(GoalAffinityEvidence.newPersonalCompletion(true, true, true, false));
        assertFalse(GoalAffinityEvidence.newPersonalCompletion(true, false, false, false));
        assertFalse(GoalAffinityEvidence.newPersonalCompletion(true, false, true, true));
    }
}
