package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AuiPageTransitionTest {

    private static long ms(long millis) {
        return millis * 1_000_000L;
    }

    @Test
    void coverHoldLayoutReadyAndPartProgressesThroughAllStages() {
        AuiPageTransition t = new AuiPageTransition();
        AtomicInteger opened = new AtomicInteger();

        t.start(opened::incrementAndGet, "Settings", 0.0f, true, AuiPageTransition.MotionMode.DEFAULT, ms(1000));
        assertEquals(AuiPageTransition.Phase.COVERING, t.phase());
        assertTrue(t.isBlockingInput() || t.isCoveringOrHolding());
        assertEquals(0, opened.get(), "target screen must not swap before Cover finishes");
        assertEquals(0.0f, t.washAlpha(ms(1000)), 1e-4f);
        assertTrue(t.washAlpha(ms(1055)) > 0.2f && t.washAlpha(ms(1055)) < 1.0f);

        // At 130ms Cover finishes and swaps target inside Holding.
        assertFalse(t.tick(ms(1130), false));
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());
        assertEquals(1, opened.get());
        assertEquals(1.0f, t.washAlpha(ms(1130)), 1e-4f);

        // At +100ms into Hold (1230ms), curtain must still be HOLDING with visible emblem & partial progress.
        assertFalse(t.tick(ms(1230), true));
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());
        assertTrue(t.emblemAlpha(ms(1230)) > 0.0f, "emblem must be visible immediately during Hold");
        float midProgress = t.progressRatio(ms(1230));
        assertTrue(midProgress > 0.08f && midProgress < 1.0f, "progress bar must sweep smoothly across MIN_HOLD_MS");

        // Frames 2..4 keep Holding until both MIN_HOLD_MS (380ms) and MIN_HOLD_FRAMES (5) are met.
        assertFalse(t.tick(ms(1300), true));
        assertFalse(t.tick(ms(1380), true));
        assertFalse(t.tick(ms(1450), true));
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());

        // Frame 5 at +380ms (1510ms) triggers Part.
        assertTrue(t.tick(ms(1510), true));
        assertEquals(AuiPageTransition.Phase.PARTING, t.phase());
        assertFalse(t.isCoveringOrHolding());
        assertEquals(1.0f, t.washAlpha(ms(1510)), 1e-4f);
        float midPart = t.washAlpha(ms(1640));
        assertTrue(midPart > 0.0f && midPart < 1.0f);

        // At +260ms Part completes and returns to IDLE.
        assertFalse(t.tick(ms(1770), true));
        assertEquals(AuiPageTransition.Phase.IDLE, t.phase());
        assertEquals(0.0f, t.washAlpha(ms(1770)), 1e-4f);
    }

    @Test
    void multiFrameStabilityRequiresFiveFramesAndThreeConsecutiveStableFrames() {
        AuiPageTransition t = new AuiPageTransition();
        t.start(() -> {}, "Goals", 0.0f, true, AuiPageTransition.MotionMode.DEFAULT, ms(0));
        assertFalse(t.tick(ms(130), false));
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());

        // Even past 380ms, 2 stable frames followed by an unstable frame reset the stability streak.
        assertFalse(t.tick(ms(530), true));
        assertFalse(t.tick(ms(546), true));
        assertFalse(t.tick(ms(562), false), "layout jump resets consecutive stable frame count");
        assertFalse(t.tick(ms(578), true));
        assertFalse(t.tick(ms(594), true), "only 2 consecutive stable frames so far");
        assertTrue(t.tick(ms(610), true), "5+ hold frames, 3 consecutive stable frames, >= 380ms -> Part");
        assertEquals(AuiPageTransition.Phase.PARTING, t.phase());
    }

    @Test
    void directHoldStartsOpaqueAndRespectsMinHoldAndStability() {
        AuiPageTransition t = new AuiPageTransition();
        t.startDirectHold("Shop", true, ms(100));
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());
        assertTrue(t.isCoveringOrHolding());
        assertEquals(1.0f, t.washAlpha(ms(100)), 1e-4f);

        assertFalse(t.tick(ms(200), true));
        assertTrue(t.emblemAlpha(ms(200)) > 0.0f);
        float ratio = t.progressRatio(ms(200));
        assertTrue(ratio > 0.08f && ratio < 1.0f);

        assertFalse(t.tick(ms(300), true));
        assertFalse(t.tick(ms(400), true));
        assertFalse(t.tick(ms(460), true));
        assertTrue(t.tick(ms(480), true));
        assertEquals(AuiPageTransition.Phase.PARTING, t.phase());
    }

    @Test
    void radialHandoffStartsAtVeilAlphaWithoutClearGap() {
        AuiPageTransition night = new AuiPageTransition();
        night.start(() -> {}, "Chat", AuiPageTransition.RADIAL_START_ALPHA_NIGHT, true,
                AuiPageTransition.MotionMode.DEFAULT, ms(0));
        assertEquals(0.46f, night.washAlpha(ms(0)), 1e-4f);
        assertTrue(night.washAlpha(ms(50)) > 0.46f);

        AuiPageTransition day = new AuiPageTransition();
        day.start(() -> {}, "Chat", AuiPageTransition.RADIAL_START_ALPHA_DAY, false,
                AuiPageTransition.MotionMode.DEFAULT, ms(0));
        assertEquals(0.16f, day.washAlpha(ms(0)), 1e-4f);
        assertTrue(day.washAlpha(ms(50)) > 0.16f);
    }

    @Test
    void holdShowsEmblemImmediatelyAndEnforces950msSafetyCap() {
        AuiPageTransition t = new AuiPageTransition();
        t.start(() -> {}, "A Very Long Screen Title That Exceeds Twenty Eight Characters", 0.0f, true,
                AuiPageTransition.MotionMode.DEFAULT, ms(0));
        assertEquals(28, t.caption().length());
        assertTrue(t.caption().endsWith("…"));

        // Enter HOLD at 130ms.
        t.tick(ms(130), false);
        assertEquals(AuiPageTransition.Phase.HOLDING, t.phase());
        assertTrue(t.emblemAlpha(ms(150)) > 0.0f, "emblem appears immediately upon entering Hold");

        // 950ms from Hold start (130 + 950 = 1080ms) triggers Part even if incomingReady is false.
        assertTrue(t.tick(ms(1080), false));
        assertEquals(AuiPageTransition.Phase.PARTING, t.phase());
        assertTrue(t.emblemAlpha(ms(1080)) > 0.5f);
        assertEquals(0.0f, t.emblemAlpha(ms(1220)), 1e-4f, "emblem fades in first 140ms of Part");
    }

    @Test
    void reducedAndOffMotionModesFollowContract() {
        AuiPageTransition reduced = new AuiPageTransition();
        AtomicInteger opened = new AtomicInteger();
        reduced.start(opened::incrementAndGet, "Goals", 0.0f, true, AuiPageTransition.MotionMode.REDUCED, ms(0));
        assertEquals(AuiPageTransition.Phase.COVERING, reduced.phase());
        assertEquals(0.492f, reduced.washAlpha(ms(32)), 0.02f, "65ms linear cover");
        reduced.tick(ms(65), false);
        assertEquals(AuiPageTransition.Phase.HOLDING, reduced.phase());
        assertEquals(1, opened.get());
        assertFalse(reduced.tick(ms(100), true));
        assertFalse(reduced.tick(ms(140), true));
        assertFalse(reduced.tick(ms(180), true));
        assertFalse(reduced.tick(ms(200), true));
        assertTrue(reduced.tick(ms(215), true));
        assertEquals(AuiPageTransition.Phase.PARTING, reduced.phase());
        assertEquals(0.5f, reduced.washAlpha(ms(280)), 0.02f, "130ms linear part");
        reduced.tick(ms(345), true);
        assertEquals(AuiPageTransition.Phase.IDLE, reduced.phase());

        AuiPageTransition off = new AuiPageTransition();
        AtomicInteger offOpened = new AtomicInteger();
        off.start(offOpened::incrementAndGet, "Shop", 0.0f, true, AuiPageTransition.MotionMode.OFF, ms(0));
        assertEquals(AuiPageTransition.Phase.HOLDING, off.phase());
        assertEquals(1, offOpened.get());
        assertFalse(off.tick(ms(16), true));
        assertTrue(off.tick(ms(32), true));
        assertEquals(AuiPageTransition.Phase.IDLE, off.phase());
    }

    @Test
    void headlessNavigateExecutesSynchronously() {
        AtomicInteger calls = new AtomicInteger();
        AuiPageTransition.navigateAction(calls::incrementAndGet, "Cards");
        assertEquals(1, calls.get());
    }

    @Test
    void renderOverlayTranslatesPoseZAboveGuiAndRestoresPoseStack() throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var unsafe = (sun.misc.Unsafe) field.get(null);
        var recordedZ = new java.util.ArrayList<Float>();
        var flushes = new AtomicInteger();
        var pose = new com.mojang.blaze3d.vertex.PoseStack();

        var graphics = (net.minecraft.client.gui.GuiGraphics) unsafe.allocateInstance(RecordingOverlayGraphics.class);
        ((RecordingOverlayGraphics) graphics).init(pose, recordedZ, flushes);

        AuiPageTransition t = new AuiPageTransition();
        t.startDirectHold("Settings", true, ms(100));
        t.renderOverlay(graphics, 640, 360, true, false, ms(150));

        assertFalse(recordedZ.isEmpty(), "renderOverlay must draw wash and emblem");
        for (float z : recordedZ) {
            assertTrue(z >= 900.0f, "curtain must draw above GUI/AUI Z layers, got z=" + z);
        }
        assertTrue(flushes.get() >= 2, "renderOverlay must flush before and after drawing");
        assertEquals(0.0f, pose.last().pose().m32(), 1e-4f, "PoseStack must be popped cleanly");
    }

    private static class RecordingOverlayGraphics extends net.minecraft.client.gui.GuiGraphics {
        private com.mojang.blaze3d.vertex.PoseStack pose;
        private java.util.List<Float> recordedZ;
        private AtomicInteger flushes;

        RecordingOverlayGraphics() { super(null, null); }

        void init(com.mojang.blaze3d.vertex.PoseStack pose, java.util.List<Float> recordedZ, AtomicInteger flushes) {
            this.pose = pose;
            this.recordedZ = recordedZ;
            this.flushes = flushes;
        }

        @Override public com.mojang.blaze3d.vertex.PoseStack pose() { return pose; }
        @Override public void flush() { flushes.incrementAndGet(); }
        @Override public void fill(int minX, int minY, int maxX, int maxY, int color) {
            recordedZ.add(pose.last().pose().m32());
        }
        @Override public void fillGradient(int minX, int minY, int maxX, int maxY, int colorFrom, int colorTo) {
            recordedZ.add(pose.last().pose().m32());
        }
    }
}
