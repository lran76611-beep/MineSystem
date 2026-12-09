package com.minesystem.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CardReadDwellTest {
    @Test void onlyTheDisplayedRevisionCanComplete() {
        CardReadDwell dwell = new CardReadDwell();
        assertFalse(dwell.ready("a", 1, 5000));
        dwell.observe("a", 1, 100);
        assertFalse(dwell.ready("a", 1, 1099));
        assertTrue(dwell.ready("a", 1, 1100));
        assertFalse(dwell.ready("a", 2, 1100));
        dwell.observe("a", 2, 1100);
        assertFalse(dwell.ready("a", 2, 2099));
        assertTrue(dwell.ready("a", 2, 2100));
    }

    @Test void repeatedFramesDoNotRestartButSelectionAndRemovalDo() {
        CardReadDwell dwell = new CardReadDwell();
        dwell.observe("a", 1, 100);
        dwell.observe("a", 1, 900);
        assertTrue(dwell.ready("a", 1, 1100));
        dwell.observe("b", 1, 1100);
        assertFalse(dwell.ready("a", 1, 2100));
        assertTrue(dwell.ready("b", 1, 2100));
        dwell.reset();
        assertFalse(dwell.ready("b", 1, 3100));
        dwell.observe("b", 1, 3100);
        dwell.observe(null, 0, 3500);
        assertFalse(dwell.ready("b", 1, 4100));
    }

    @Test void clockRollbackCannotFinishADwell() {
        CardReadDwell dwell = new CardReadDwell();
        dwell.observe("a", 1, 2000);
        assertFalse(dwell.ready("a", 1, 1000));
        dwell.observe("a", 1, 1000);
        assertTrue(dwell.ready("a", 1, 2000));
    }
}
