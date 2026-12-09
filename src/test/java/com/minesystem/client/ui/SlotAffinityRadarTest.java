package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.sighs.apricityui.canvas.OffscreenCanvas;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the radar's actual canvas geometry, signed scale, and redraw clearing. */
class SlotAffinityRadarTest {
    @Test
    void derivesReadableScaleForZeroLowMediumAndMaximumValues() {
        assertScale(values(0, 0, 0, 0, 0), 1, false);
        assertScale(values(2, 0, 0, 0, 0), 2, false);
        assertScale(values(3, 0, 0, 0, 0), 5, false);
        assertScale(values(20, 0, 0, 0, 0), 20, false);
        assertScale(values(100, 0, 0, 0, 0), 100, false);
        assertScale(values(-3, 0, 0, 0, 0), 5, true);
    }

    @Test
    void lowValueUsesTheCurrentOuterScaleOnTheRealCanvas() {
        OffscreenCanvas canvas = logicalCanvas();
        SlotAffinityRadar.draw(canvas, values(2, 0, 0, 0, 0));

        BufferedImage surface = canvas.getSurface();
        assertTrue(hasAmberNear(surface, 80, 30, 3), "trust-like low value should be visible near the current outer radius");
        assertEquals("0\u20132", SlotAffinityRadar.deriveScale(values(2, 0, 0, 0, 0)).rangeText(),
                "range copy uses the same upper bound as the canvas");
    }

    @Test
    void readableRoundingPlacesThreeAtThreeFifthsAndTwentyAtTheOuterRing() {
        OffscreenCanvas three = logicalCanvas();
        SlotAffinityRadar.draw(three, values(3, 0, 0, 0, 0));
        assertTrue(hasAmberNear(three.getSurface(), 80, 45, 4), "3 uses the readable 0-5 scale");
        assertFalse(hasAmberNear(three.getSurface(), 80, 30, 3), "3 does not reach the 5 outer ring");

        OffscreenCanvas twenty = logicalCanvas();
        SlotAffinityRadar.draw(twenty, values(20, 0, 0, 0, 0));
        assertTrue(hasAmberNear(twenty.getSurface(), 80, 30, 3), "20 reaches the readable 0-20 outer ring");

        OffscreenCanvas hundred = logicalCanvas();
        SlotAffinityRadar.draw(hundred, values(100, 0, 0, 0, 0));
        assertTrue(hasAmberNear(hundred.getSurface(), 80, 30, 3), "100 still reaches the capped outer ring");
    }

    @Test
    void backendSnapshotFloorsLegacyNegativesBeforeTheUnchangedRadar() {
        Affinity affinity = new Affinity();
        affinity.set(Affinity.CLOSENESS, -2);
        affinity.set(Affinity.REGARD, 5);
        Map<String, Integer> snapshot = affinity.snapshot();
        OffscreenCanvas canvas = logicalCanvas();
        SlotAffinityRadar.draw(canvas, snapshot);
        assertEquals(0, snapshot.get(Affinity.CLOSENESS));
        assertFalse(hasRedNear(canvas.getSurface(), 80, 63, 5), "no negative relationship is plotted");
        assertTrue(hasAmberNear(canvas.getSurface(), 135, 62, 4), "positive endpoint remains visible");
        SlotAffinityRadar.Scale scale = SlotAffinityRadar.deriveScale(snapshot);
        assertFalse(scale.signed());
        assertEquals("0\u20135", scale.rangeText());
    }

    @Test
    void allZeroValuesRemainKnownAndProduceOnlyAZeroMarker() {
        OffscreenCanvas canvas = logicalCanvas();
        SlotAffinityRadar.draw(canvas, values(0, 0, 0, 0, 0));

        BufferedImage surface = canvas.getSurface();
        assertTrue(hasAmberNear(surface, 80, 80, 3), "known zero values retain a visible zero marker");
        assertFalse(hasAmberNear(surface, 80, 30, 3), "all-zero data does not fabricate a nonzero outer shape");
        assertEquals("0\u20131", SlotAffinityRadar.deriveScale(values(0, 0, 0, 0, 0)).rangeText());
    }

    @Test
    void missingDimensionStaysUnknownAndDoesNotCreateAPlottedZero() {
        Map<String, Integer> values = values(0, 2, 0, 0, 0);
        values.put(Affinity.CLOSENESS, null);
        OffscreenCanvas canvas = logicalCanvas();
        SlotAffinityRadar.draw(canvas, values);

        assertEquals(2, SlotAffinityRadar.deriveScale(values).upperBound(),
                "known values still determine the current scale");
        assertFalse(hasAmberNear(canvas.getSurface(), 135, 62, 5),
                "an incomplete snapshot has no fabricated polygon or zero for the missing dimension");
        assertTrue(hasInkNear(canvas.getSurface(), 80, 22, 2), "the grid remains available for an unknown snapshot");
    }

    @Test
    void redrawClearsExpandedShapeAndShrinksTheScaleWithoutStalePixels() {
        OffscreenCanvas canvas = logicalCanvas();
        SlotAffinityRadar.draw(canvas, values(20, 20, 0, 0, 0));
        assertTrue(hasAmberNear(canvas.getSurface(), 135, 62, 4), "the expanded snapshot reaches the second outer axis");

        SlotAffinityRadar.draw(canvas, values(2, 0, 0, 0, 0));
        assertTrue(hasAmberNear(canvas.getSurface(), 80, 30, 3), "the returned low snapshot uses its smaller scale");
        assertFalse(hasAmberNear(canvas.getSurface(), 135, 62, 4), "the old expanded polygon is cleared before redraw");
    }

    @Test
    void denseProductionSurfaceKeepsGeometryAndSoftEdgesAtGuiScale() throws Exception {
        OffscreenCanvas canvas = new OffscreenCanvas(SlotAffinityRadar.BITMAP_SIZE, SlotAffinityRadar.BITMAP_SIZE);
        SlotAffinityRadar.draw(canvas, values(2, 1, 0, 1, 2));
        BufferedImage surface = canvas.getSurface();
        assertEquals(128, surface.getWidth(), "about twice the 64 framebuffer px it is shown at");
        assertTrue(hasAmberNear(surface, 64, 18, 3), "the denser surface keeps the real data endpoint");
        Map<String, Integer> gridOnly = values(0, 0, 0, 0, 0);
        gridOnly.put(Affinity.CLOSENESS, null);
        SlotAffinityRadar.draw(canvas, gridOnly);
        long softPixels = 0;
        for (int y = 0; y < surface.getHeight(); y++) {
            for (int x = 0; x < surface.getWidth(); x++) {
                int alpha = surface.getRGB(x, y) >>> 24;
                if (alpha > 0 && alpha < 255) softPixels++;
            }
        }
        assertTrue(softPixels > 250,
                "opaque grid strokes alone must have soft edges; translucent data fill is not AA evidence");
        System.out.println("SlotAffinityRadarTest grid-only soft-edge pixels=" + softPixels
                + " backing=128x128 displayed=32CSSpx GUI2=64px");
        SlotAffinityRadar.draw(canvas, values(2, 1, 0, 1, 2));
        // Save the real canvas pixels for visual review, including the 2x GUI
        // footprint of the compact 32px icon. This is not a Minecraft screenshot.
        java.nio.file.Path folder = java.nio.file.Path.of("build", "persona76-visual");
        java.nio.file.Files.createDirectories(folder);
        assertTrue(javax.imageio.ImageIO.write(surface, "png", folder.resolve("radar-backing.png").toFile()));
        BufferedImage thumbnail = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        var graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(surface, 0, 0, 64, 64, null);
        } finally {
            graphics.dispose();
        }
        assertTrue(javax.imageio.ImageIO.write(thumbnail, "png", folder.resolve("radar-gui2x.png").toFile()));
    }

    private static OffscreenCanvas logicalCanvas() {
        return new OffscreenCanvas(160, 160);
    }

    private static void assertScale(Map<String, Integer> values, int upperBound, boolean signed) {
        SlotAffinityRadar.Scale scale = SlotAffinityRadar.deriveScale(values);
        assertEquals(upperBound, scale.upperBound());
        assertEquals(signed, scale.signed());
    }

    private static Map<String, Integer> values(int closeness, int regard, int trust,
                                                int familiarity, int curiosity) {
        Map<String, Integer> values = new LinkedHashMap<>();
        values.put(Affinity.CLOSENESS, closeness);
        values.put(Affinity.REGARD, regard);
        values.put(Affinity.TRUST, trust);
        values.put(Affinity.FAMILIARITY, familiarity);
        values.put(Affinity.CURIOSITY, curiosity);
        return values;
    }

    private static boolean hasInkNear(BufferedImage image, int x, int y, int radius) {
        for (int yy = Math.max(0, y - radius); yy <= Math.min(image.getHeight() - 1, y + radius); yy++) {
            for (int xx = Math.max(0, x - radius); xx <= Math.min(image.getWidth() - 1, x + radius); xx++) {
                if ((image.getRGB(xx, yy) >>> 24) > 16) return true;
            }
        }
        return false;
    }

    private static boolean hasAmberNear(BufferedImage image, int x, int y, int radius) {
        return hasColorNear(image, x, y, radius, 0xD9A441, 28);
    }

    private static boolean hasRedNear(BufferedImage image, int x, int y, int radius) {
        return hasColorNear(image, x, y, radius, 0xE58C97, 28);
    }

    private static boolean hasColorNear(BufferedImage image, int x, int y, int radius, int expected, int tolerance) {
        int er = expected >> 16 & 0xFF, eg = expected >> 8 & 0xFF, eb = expected & 0xFF;
        for (int yy = Math.max(0, y - radius); yy <= Math.min(image.getHeight() - 1, y + radius); yy++) {
            for (int xx = Math.max(0, x - radius); xx <= Math.min(image.getWidth() - 1, x + radius); xx++) {
                int argb = image.getRGB(xx, yy);
                if ((argb >>> 24) <= 16) continue;
                int r = argb >> 16 & 0xFF, g = argb >> 8 & 0xFF, b = argb & 0xFF;
                if (Math.abs(r - er) <= tolerance && Math.abs(g - eg) <= tolerance
                        && Math.abs(b - eb) <= tolerance) return true;
            }
        }
        return false;
    }
}
