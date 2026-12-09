package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The tracked task's step text is wrapped against a numeric width that fits inside the pinned window. */
class HudPinTaskWidthTest {
    @Test void numericWidthsAccountForPinChromeAndProgressCount() {
        assertEquals(261.45, HudAvatar.taskStepTextWidth(300, ""), 1e-9,
                "the no-count row has deterministic numeric room after redesigned task-row chrome");
        double counted = HudAvatar.taskStepTextWidth(300, "12/64");
        assertEquals(240.156, counted, 1e-9, "reserve the measured 12/64 count column and its 0.35rem gap");
        assertEquals(27.0, HudAvatar.taskStepTextWidth(10, "12/64"), 1e-9,
                "very narrow layouts retain the minimum readable label width");
    }
}
