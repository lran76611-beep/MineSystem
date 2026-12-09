package com.minesystem.client;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class AmberSkyParallaxTest {
    @Test void followsOppositeMouseWithBoundedSmoothMotion() {
        var motion = new AmberSkyParallax();
        assertEquals(AmberSkyParallax.Offset.ZERO, motion.update(1000, 600, 1000, 600, 0, true));
        var first = motion.update(1000, 600, 1000, 600, 16_000_000, true);
        assertTrue(first.x() < 0 && first.x() > -7);
        assertTrue(first.y() < 0 && first.y() > -5);
        var next = motion.update(1000, 600, 1000, 600, 32_000_000, true);
        assertTrue(next.x() < first.x() && next.y() < first.y());
        for (int i = 1; i <= 100; i++) next = motion.update(1000, 600, -10000, -10000, 32_000_000L + i * 16_000_000L, true);
        assertTrue(next.x() > 0 && next.x() <= 7);
        assertTrue(next.y() > 0 && next.y() <= 5);
    }
    @Test void easingDependsOnElapsedTimeNotFrameCount() {
        var slow = new AmberSkyParallax();
        var fast = new AmberSkyParallax();
        slow.update(1000, 600, 1000, 600, 0, true);
        fast.update(1000, 600, 1000, 600, 0, true);
        AmberSkyParallax.Offset a = null, b = null;
        for (int i = 1; i <= 30; i++) a = slow.update(1000, 600, 1000, 600, i * 1_000_000_000L / 30, true);
        for (int i = 1; i <= 120; i++) b = fast.update(1000, 600, 1000, 600, i * 1_000_000_000L / 120, true);
        assertEquals(a.x(), b.x(), 1e-10);
        assertEquals(a.y(), b.y(), 1e-10);
    }
    @Test void stillModeAndResizeResetMotionWithoutMovingHitboxes() {
        var motion = new AmberSkyParallax();
        motion.update(1000, 600, 1000, 600, 0, true);
        assertTrue(motion.update(1000, 600, 1000, 600, 100_000_000, true).x() < 0);
        assertEquals(AmberSkyParallax.Offset.ZERO, motion.update(1000, 600, 0, 0, 200_000_000, false));
        assertEquals(AmberSkyParallax.Offset.ZERO, motion.update(1000, 600, 0, 0, 300_000_000, true));
        motion.update(1000, 600, 0, 0, 400_000_000, true);
        assertEquals(AmberSkyParallax.Offset.ZERO, motion.update(320, 180, 0, 0, 500_000_000, true));
    }
    @Test void smallGuiAndInvalidInputStaySafe() {
        var motion = new AmberSkyParallax();
        motion.update(320, 180, 320, 180, 0, true);
        var offset = motion.update(320, 180, 320, 180, 100_000_000, true);
        assertTrue(offset.x() > -3.84 && offset.y() > -2.16);
        offset = motion.update(320, 180, Double.NaN, Double.POSITIVE_INFINITY, 200_000_000, true);
        assertTrue(Double.isFinite(offset.x()) && Double.isFinite(offset.y()));
        assertEquals(AmberSkyParallax.Offset.ZERO, motion.update(0, 0, 0, 0, 0, true));
    }
    @Test void pausedOrNonAdvancingClockCannotSnapToTarget() {
        var motion = new AmberSkyParallax();
        motion.update(1000, 600, 1000, 600, 0, true);
        var a = motion.update(1000, 600, 1000, 600, 0, true);
        assertEquals(AmberSkyParallax.Offset.ZERO, a);
        var b = motion.update(1000, 600, 1000, 600, 60_000_000_000L, true);
        assertTrue(b.x() < 0 && b.x() > -4);
        assertEquals(b, motion.update(1000, 600, 1000, 600, 60_000_000_000L, true));
    }
    @Test void onlySkyGeometryIsTranslatedAndPoseIsRestoredBeforeForeground() throws Exception {
        String backdrop = Files.readString(Path.of("src/main/java/com/minesystem/client/AmberChatBackdrop.java"));
        int gradient = backdrop.indexOf("graphics.fillGradient");
        int push = backdrop.indexOf("graphics.pose().pushPose()", gradient);
        int translate = backdrop.indexOf("graphics.pose().translate(offset.x(), offset.y(), 0)", push);
        int draw = backdrop.indexOf("renderSky(graphics", translate);
        int restore = backdrop.indexOf("graphics.pose().popPose()", draw);
        assertTrue(gradient >= 0 && push > gradient && translate > push && draw > translate && restore > draw);
        assertTrue(backdrop.substring(draw, restore).contains("finally"));
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysChatScreen.java"));
        assertTrue(screen.contains("skyParallax.update(width, height, mouseX, mouseY, nowNanos"));
        assertTrue(screen.contains("skyMode != AmberChatBackdrop.Mode.STATIC"));
        assertTrue(screen.indexOf("AmberChatBackdrop.render(graphics") < screen.indexOf("super.render(graphics"));
    }
}
