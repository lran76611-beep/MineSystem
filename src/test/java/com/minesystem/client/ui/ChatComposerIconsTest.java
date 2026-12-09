package com.minesystem.client.ui;

import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class ChatComposerIconsTest {
    private static final int AMBER = 0xd9a441;
    /** The band is the composer controls' fill edged with their border colour (amber.css tokens). */
    private static final int FILL_NIGHT = 0x323a50, EDGE_NIGHT = 0x3f4862;
    private static final int FILL_DAY = 0xe7e6ee, EDGE_DAY = 0xd5d4e0;
    /** Canvas px on the 144px bitmap (8 per CSS px): band centre and the middle of each 1px edge. */
    private static final int MID = 52, OUTER_EDGE = 64, INNER_EDGE = 40;

    private static int at(BufferedImage image, double degrees, int radius) {
        double angle = Math.toRadians(degrees - 90);
        int x = (int) Math.round(72 + radius * Math.cos(angle));
        int y = (int) Math.round(72 + radius * Math.sin(angle));
        return image.getRGB(x, y) & 0xffffff;
    }


    @org.junit.jupiter.api.BeforeEach void registerCanvas() {
        com.sighs.apricityui.init.Element.register("CANVAS", (doc, tag) -> new Canvas(doc));
    }
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        com.sighs.apricityui.init.Element.register("CANVAS", com.sighs.apricityui.init.Element::new);
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void ringHasOversampledAntialiasedPixelsButKeepsItsSmallLayout() throws Exception {
        Document doc = ScreenThemeDomTest.page("chat", 854);
        Canvas ring = (Canvas) doc.getElementById("ctxRing");
        assertEquals(144, ring.getWidth());
        assertEquals(144, ring.getHeight());
        assertEquals(18, ring.getBoundingClientRect().width, 0.01);
        assertEquals(18, ring.getBoundingClientRect().height, 0.01);
        AisysChatUi.drawContextRing(doc, 0, 100);
        BufferedImage image = ring.getSurface();
        int translucent = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int alpha = image.getRGB(x, y) >>> 24;
                if (alpha > 0 && alpha < 255) translucent++;
            }
        }
        assertTrue(translucent > 100, "real antialiased edge pixels, not a scaled 18px bitmap");
        assertEquals(0, image.getRGB(72, 72) >>> 24, "center remains hollow");
        assertEquals(0, image.getRGB(0, 0) >>> 24, "corners remain transparent");
    }

    @Test void usedArcMatchesAmberBorderAtEveryUsageAndClearsWhenUsageDrops() throws Exception {
        Document doc = ScreenThemeDomTest.page("chat", 854);
        Canvas ring = (Canvas) doc.getElementById("ctxRing");
        for (int used : new int[]{0, 1, 25, 50, 80, 100, 150, 0}) {
            AisysChatUi.drawContextRing(doc, used, 100);
            BufferedImage image = ring.getSurface();
            int fill = AisysPageTheme.isNight(doc) ? FILL_NIGHT : FILL_DAY;
            int edge = AisysPageTheme.isNight(doc) ? EDGE_NIGHT : EDGE_DAY;
            for (int degrees = 5; degrees < 360; degrees += 10) {
                double fraction = Math.min(used, 100) / 100.0;
                int expected = degrees < fraction * 360 ? AMBER : fill;
                assertEquals(expected, at(image, degrees, MID), "usage=" + used + " angle=" + degrees);
                assertEquals(edge, at(image, degrees, OUTER_EDGE), "outer edge, usage=" + used + " angle=" + degrees);
                assertEquals(edge, at(image, degrees, INNER_EDGE), "inner edge, usage=" + used + " angle=" + degrees);
            }
        }
        int[] empty = ring.getSurface().getRGB(0, 0, 144, 144, null, 0, 144);
        AisysChatUi.drawContextRing(doc, 1, 1000);
        int[] tiny = ring.getSurface().getRGB(0, 0, 144, 144, null, 0, 144);
        assertFalse(java.util.Arrays.equals(empty, tiny),
                "positive sub-percent usage is not rounded down to an empty track");
        var bubble = AisysChatUi.appendMessage(doc, "ai", "border comparison");
        assertTrue(bubble.getComputedStyle().get("border-left").toLowerCase().contains("#d9a441"));
    }

    @Test void sendAndStopGeometryStaysCenteredWithoutAFontAndDoesNotInterceptClicks() throws Exception {
        for (int width : new int[]{320, 480, 854}) {
            Document doc = ScreenThemeDomTest.page("chat", width);
            Canvas icon = (Canvas) doc.getElementById("sendIcon");
            var send = doc.getElementById("send");
            assertEquals("submit", send.getAttribute("type"));
            assertSame(send, icon.getParentElement());
            assertEquals("none", icon.getComputedStyle().get("pointer-events"));
            assertEquals(96, icon.getWidth());
            for (boolean stopping : new boolean[]{false, true, false}) {
                AisysChatUi.setStopping(doc, stopping);
                doc.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(doc);
                var outer = send.getBoundingClientRect();
                var inner = icon.getBoundingClientRect();
                assertEquals(12, inner.width, 0.01);
                assertEquals(12, inner.height, 0.01);
                assertEquals(outer.left + outer.width / 2, inner.left + inner.width / 2, 0.1);
                assertEquals(outer.top + outer.height / 2, inner.top + inner.height / 2, 0.1);
                assertEquals(stopping, send.getClassList().contains("stopping"));
                assertCenteredPixels(icon.getSurface());
                int color = stopping ? 0xeceef6 : 0x2f2b33;
                assertTrue(countColor(icon.getSurface(), color) > 500);
            }
        }
    }

    private static int countColor(BufferedImage image, int color) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++) {
                int pixel = image.getRGB(x, y);
                if ((pixel >>> 24) > 0 && (pixel & 0xffffff) == color) count++;
            }
        return count;
    }

    private static void assertCenteredPixels(BufferedImage image) {
        int minX = image.getWidth(), minY = image.getHeight(), maxX = -1, maxY = -1;
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) < 128) continue;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            }
        assertTrue(maxX > minX && maxY > minY);
        assertEquals(image.getWidth() - 1, minX + maxX, 1);
        assertEquals(image.getHeight() - 1, minY + maxY, 1);
    }

    @Test void theRingFollowsTheDayNightSwitchWithItsLastValues() throws Exception {
        Document doc = ScreenThemeDomTest.page("chat", 854);
        Canvas ring = (Canvas) doc.getElementById("ctxRing");
        AisysPageTheme.apply(doc, true);
        AisysChatUi.drawContextRing(doc, 30, 100);
        assertEquals(FILL_NIGHT, at(ring.getSurface(), 180, MID));
        assertEquals(EDGE_NIGHT, at(ring.getSurface(), 180, OUTER_EDGE));
        assertEquals(AMBER, at(ring.getSurface(), 45, MID));
        AisysPageTheme.apply(doc, false);
        assertEquals(FILL_DAY, at(ring.getSurface(), 180, MID), "repainted for day without a new draw call");
        assertEquals(EDGE_DAY, at(ring.getSurface(), 180, OUTER_EDGE));
        assertEquals(AMBER, at(ring.getSurface(), 45, MID), "the used fraction survives the repaint");
        AisysPageTheme.apply(doc, true);
    }
}
