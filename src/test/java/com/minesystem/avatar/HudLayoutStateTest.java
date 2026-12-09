package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudLayoutStateTest {

    @Test
    void automaticLayoutIsTheEmptyStringAndRoundTrips() {
        assertEquals("", HudLayoutState.AUTOMATIC.serialize());
        assertEquals(HudLayoutState.AUTOMATIC, HudLayoutState.parse(""));
        assertEquals(HudLayoutState.AUTOMATIC, HudLayoutState.parse(null));
        HudLayoutState placed = HudLayoutState.AUTOMATIC
                .withSubtitle(new HudLayoutState.Anchor(0.4, 0.2, 1.25))
                .withPin(new HudLayoutState.Box(0.05, 0.1, 0.3, 0.5));
        HudLayoutState again = HudLayoutState.parse(placed.serialize());
        assertEquals(0.4, again.subtitle().centerX(), 1e-4);
        assertEquals(1.25, again.subtitle().scale(), 1e-4);
        assertEquals(0.3, again.pin().width(), 1e-4);
        assertNull(again.chip(), "untouched parts stay automatic");
    }

    @Test
    void unreadablePartsFallBackAloneAndValuesAreClamped() {
        HudLayoutState parsed = HudLayoutState.parse("v1;sub=0.5,abc,1;pin=0.9,0.9,0.9,0.01;chip=2,-1,9;junk");
        assertNull(parsed.subtitle(), "a broken part is automatic, not an error");
        assertEquals(HudLayoutState.MAX_PIN_WIDTH, parsed.pin().width(), 1e-9);
        assertEquals(HudLayoutState.MIN_PIN_HEIGHT, parsed.pin().height(), 1e-9);
        assertEquals(1.0 - HudLayoutState.MAX_PIN_WIDTH, parsed.pin().left(), 1e-9, "the box stays on screen");
        assertEquals(1.0, parsed.chip().centerX(), 1e-9);
        assertEquals(0.0, parsed.chip().bottom(), 1e-9);
        assertEquals(HudLayoutState.MAX_SCALE, parsed.chip().scale(), 1e-9);
        assertEquals(HudLayoutState.MIN_SCALE, new HudLayoutState.Anchor(0.5, 0.5, Double.NaN).scale(), 1e-9);
    }

    @Test
    void dragArithmeticFollowsThePointer() {
        var anchor = new HudLayoutState.Anchor(0.5, 0.2, 1.0);
        var moved = HudLayoutState.moved(anchor, 96, 54, 960, 540);
        assertEquals(0.6, moved.centerX(), 1e-9);
        assertEquals(0.1, moved.bottom(), 1e-9, "dragging down lowers the bottom offset");
        assertEquals(1.5, HudLayoutState.scaled(anchor, 400, 100).scale(), 1e-9, "a centred widget widens by 2dx");
        var box = new HudLayoutState.Box(0.1, 0.1, 0.25, 0.5);
        assertEquals(0.2, HudLayoutState.moved(box, 96, 0, 960, 540).left(), 1e-9);
        assertEquals(0.35, HudLayoutState.resized(box, 96, 0, 960, 540).width(), 1e-9);
        var snapped = HudLayoutState.snappedToCentre(new HudLayoutState.Anchor(0.505, 0.2, 1), 960, 8);
        assertEquals(0.5, snapped.centerX(), 1e-9);
        var contained = HudLayoutState.contained(new HudLayoutState.Anchor(0.99, 0.99, 1), 192, 54, 960, 540);
        assertEquals(0.9, contained.centerX(), 1e-9, "half of a 192px widget stays inside 960px");
        assertEquals(0.9, contained.bottom(), 1e-9);
    }

    @Test
    void theNoticeDockIsAFourthPartThatOlderLayoutsLeaveAutomatic() {
        HudLayoutState old = HudLayoutState.parse("v1;sub=0.5,0.2,1;chip=0.5,0.3,1");
        assertNull(old.notice(), "a layout saved before the dock existed keeps it automatic");
        HudLayoutState placed = old.withNotice(new HudLayoutState.Anchor(0.1, 0.9, 1.4));
        assertTrue(placed.serialize().contains(";notice=0.1000,0.9000,1.4000"), placed.serialize());
        HudLayoutState again = HudLayoutState.parse(placed.serialize());
        assertEquals(0.1, again.notice().centerX(), 1e-4);
        assertEquals(1.4, again.notice().scale(), 1e-4);
        assertEquals(0.5, again.chip().centerX(), 1e-4, "the other parts are untouched");
        assertEquals(new HudLayoutState(null, null, null), HudLayoutState.AUTOMATIC);
    }
}
