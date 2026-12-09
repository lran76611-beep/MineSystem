package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ActivityContextPolicyTest {
    @Test
    void allowsOnlyRequestsThatAreNotPlanningAnalysisOrReview() {
        for (int mask = 0; mask < 8; mask++) {
            boolean planning = (mask & 1) != 0;
            boolean analysis = (mask & 2) != 0;
            boolean review = (mask & 4) != 0;
            assertEquals(mask == 0, ActivityContextPolicy.allowed(planning, analysis, review),
                    "unexpected policy for mask " + mask);
        }
    }
}
