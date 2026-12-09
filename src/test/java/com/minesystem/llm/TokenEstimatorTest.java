package com.minesystem.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TokenEstimatorTest {

    @Test
    void longCountersUseTheSameCompactNotation() {
        assertEquals("1.2k", TokenEstimator.format(1234L));
        assertEquals("2147484k", TokenEstimator.format(2_147_484_000L));
    }

    @Test
    void intFormattingDelegatesToTheLongPath() {
        assertEquals(TokenEstimator.format(999L), TokenEstimator.format(999));
        assertEquals(TokenEstimator.format(100_000L), TokenEstimator.format(100_000));
    }
}
