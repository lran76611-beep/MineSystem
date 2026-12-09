package com.minesystem.client;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every native page keeps AUI's hit-test cache fresh while it settles, so the hand cursor appears on
 * buttons from the first hover instead of only after a click rebuilds the cache.
 */
class PageHitTestSettleTest {
    @Test
    void theSharedPageHostMarksTheHitTestDirtyWhileThePageSettles() throws Exception {
        String host = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysGuiScreen.java"))
                .replace("\r\n", "\n");
        int render = host.indexOf("public void render(GuiGraphics graphics");
        assertTrue(render > 0);
        assertTrue(host.indexOf("settleHitTest();", render) > render, "each frame settles the hit test before drawing");
        assertTrue(host.contains("document.markHitTestDirtyAll()"), "the cache is only flagged; AUI rebuilds it lazily");
        assertTrue(host.contains("hitTestSettle.restart(System.nanoTime())"), "each init restarts settling");
        assertFalse(host.contains("document.hitTest("), "marking dirty never eagerly rebuilds the cache");
    }

    @Test
    void firstThreeSecondsInvalidateEveryFrameThenOnlyEveryThirtyFrames() {
        var policy = new AisysGuiScreen.HitTestSettle();
        policy.restart(10_000);
        assertTrue(policy.invalidate(10_000));
        assertTrue(policy.invalidate(3_000_009_999L));
        assertFalse(policy.invalidate(3_000_010_000L));
        for (int frame = 3; frame < 30; frame++) assertFalse(policy.invalidate(4_000_010_000L));
        assertTrue(policy.invalidate(4_000_010_000L));
        assertFalse(policy.invalidate(4_000_010_000L));
    }

    @Test
    void reinitializingAnExistingScreenRestartsItsSettlingWindow() {
        var policy = new AisysGuiScreen.HitTestSettle();
        policy.restart(0);
        assertTrue(policy.invalidate(4_000_000_000L));
        assertFalse(policy.invalidate(4_000_000_000L));
        policy.restart(8_000_000_000L);
        assertTrue(policy.invalidate(8_000_000_000L));
        assertTrue(policy.invalidate(10_999_999_999L));
        assertFalse(policy.invalidate(11_000_000_000L));
    }
}
