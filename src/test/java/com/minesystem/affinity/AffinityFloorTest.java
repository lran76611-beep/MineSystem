package com.minesystem.affinity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AffinityFloorTest {
    @Test void clampAndTierEdgesUseTheZeroToOneHundredScale() {
        int[] values = {-1, 0, 9, 10, 29, 30, 54, 55, 79, 80, 100, 101};
        int[] clamped = {0, 0, 9, 10, 29, 30, 54, 55, 79, 80, 100, 100};
        String[] tiers = {Affinity.VERY_LOW, Affinity.VERY_LOW, Affinity.VERY_LOW,
                Affinity.LOW, Affinity.LOW, Affinity.NEUTRAL, Affinity.NEUTRAL,
                Affinity.HIGH, Affinity.HIGH, Affinity.VERY_HIGH, Affinity.VERY_HIGH,
                Affinity.VERY_HIGH};
        for (int i = 0; i < values.length; i++) {
            assertEquals(clamped[i], Affinity.clamp(values[i]));
            assertEquals(tiers[i], Affinity.tierOf(values[i]));
        }
    }

    @Test void negativeMovementFloorsAtZeroButReportsActualMovement() {
        Affinity affinity = new Affinity();
        affinity.set(Affinity.TRUST, 6);
        assertEquals(-6, affinity.apply(Affinity.TRUST, -2));
        assertEquals(0, affinity.get(Affinity.TRUST));
        assertEquals(0, affinity.apply(Affinity.TRUST, -2));
        assertEquals("认可", Affinity.dimensionLabel(Affinity.REGARD));
        assertArrayEquals(new String[]{"刚开始", "初步", "一般", "较高", "很高"},
                new String[]{Affinity.tierLabel(Affinity.VERY_LOW), Affinity.tierLabel(Affinity.LOW),
                        Affinity.tierLabel(Affinity.NEUTRAL), Affinity.tierLabel(Affinity.HIGH),
                        Affinity.tierLabel(Affinity.VERY_HIGH)});
    }
}
