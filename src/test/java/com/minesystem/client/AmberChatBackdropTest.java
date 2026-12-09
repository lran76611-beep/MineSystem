package com.minesystem.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AmberChatBackdropTest {
    @Test void geometryIsStableBoundedAndCappedAcrossGuiSizes() {
        for (int[] size : new int[][]{{1,1},{320,180},{480,270},{854,480},{3840,2160}}) {
            var layout = AmberChatBackdrop.layout(size[0],size[1]);
            assertEquals(layout, AmberChatBackdrop.layout(size[0],size[1]));
            assertTrue(layout.stars().size() <= 111);
            assertEquals(12,layout.segments().size());
            for (var star : layout.stars()) {
                assertTrue(star.x() >= 0 && star.x() < size[0]);
                assertTrue(star.y() >= 0 && star.y() < size[1]);
            }
            for (var edge : layout.segments()) {
                assertTrue(edge.x1() >= 0 && edge.x2() < size[0]);
                assertTrue(edge.y1() >= 0 && edge.y1() < size[1]);
                assertTrue(edge.y2() >= 0 && edge.y2() < size[1]);
            }
        }
    }
    @Test void staticModeIsIndependentOfClockAndNeverProducesMeteors() {
        var mode = AmberChatBackdrop.Mode.STATIC;
        for (double t : new double[]{0, 1, 17.5, 23, 100000}) {
            assertEquals(.82, AmberChatBackdrop.starBrightness(mode,t,5));
            assertEquals(1, AmberChatBackdrop.reveal(mode,t,1));
            assertEquals(1, AmberChatBackdrop.constellationBrightness(mode,t,1));
            assertEquals(-1, AmberChatBackdrop.meteorProgress(mode,t));
        }
    }
    @Test void animatedModesHaveDistinctBoundedClockDrivenPhases() {
        assertNotEquals(AmberChatBackdrop.flowHead(1,0),AmberChatBackdrop.flowHead(3,0));
        assertEquals(AmberChatBackdrop.flowHead(1,0),AmberChatBackdrop.flowHead(11,0));
        assertNotEquals(AmberChatBackdrop.constellationBrightness(AmberChatBackdrop.Mode.BREATHE,0,0),
                AmberChatBackdrop.constellationBrightness(AmberChatBackdrop.Mode.BREATHE,2,0));
        assertEquals(0,AmberChatBackdrop.reveal(AmberChatBackdrop.Mode.DRAW,0,0));
        assertEquals(.5,AmberChatBackdrop.reveal(AmberChatBackdrop.Mode.DRAW,3.5,0));
        assertEquals(1,AmberChatBackdrop.reveal(AmberChatBackdrop.Mode.DRAW,9,0));
        assertTrue(AmberChatBackdrop.constellationBrightness(AmberChatBackdrop.Mode.DRAW,11,0)<1);
        for (var mode : AmberChatBackdrop.Mode.values()) {
            for (double t : new double[]{-1,0,1,7,11.9,17.5,1e9,Double.NaN,Double.POSITIVE_INFINITY}) {
                double star=AmberChatBackdrop.starBrightness(mode,t,3);
                double line=AmberChatBackdrop.constellationBrightness(mode,t,2);
                double reveal=AmberChatBackdrop.reveal(mode,t,2);
                assertTrue(star>=0 && star<=1);
                assertTrue(line>=0 && line<=1);
                assertTrue(reveal>=0 && reveal<=1);
            }
        }
    }
    @Test void meteorIsBriefPeriodicAndDoesNotAccumulateState() {
        var mode=AmberChatBackdrop.Mode.FLOW;
        assertEquals(-1,AmberChatBackdrop.meteorProgress(mode,16));
        assertEquals(0,AmberChatBackdrop.meteorProgress(mode,17));
        assertEquals(.5,AmberChatBackdrop.meteorProgress(mode,17.6),1e-10);
        assertEquals(-1,AmberChatBackdrop.meteorProgress(mode,19));
        assertEquals(AmberChatBackdrop.meteorProgress(mode,17.6),AmberChatBackdrop.meteorProgress(mode,40.6),1e-10);
    }
    @Test void ordinaryStarsHaveVisibleIndependentTwinkleAndStaticModeFreezesIt() {
        var mode = AmberChatBackdrop.Mode.FLOW;
        double minimum = 1, maximum = 0;
        for (int i = 0; i < 96; i++) {
            minimum = Math.min(minimum, AmberChatBackdrop.starBrightness(mode, 0, i));
            maximum = Math.max(maximum, AmberChatBackdrop.starBrightness(mode, 0, i));
        }
        assertTrue(minimum <= .35 && maximum >= .90);
        assertNotEquals(AmberChatBackdrop.starBrightness(mode, 1, 3), AmberChatBackdrop.starBrightness(mode, 1, 4));
        assertNotEquals(AmberChatBackdrop.starBrightness(mode, 1, 3), AmberChatBackdrop.starBrightness(mode, 2, 3));
        assertEquals(.82, AmberChatBackdrop.starBrightness(AmberChatBackdrop.Mode.STATIC, 0, 3));
        assertEquals(.82, AmberChatBackdrop.starBrightness(AmberChatBackdrop.Mode.STATIC, 100, 3));
    }
    @Test void lightingBreathesInAnimatedModesAndIsFixedForStaticOrInvalidTime() {
        for (var mode : new AmberChatBackdrop.Mode[]{AmberChatBackdrop.Mode.FLOW, AmberChatBackdrop.Mode.BREATHE, AmberChatBackdrop.Mode.DRAW}) {
            assertNotEquals(AmberChatBackdrop.lightingBrightness(mode, 0), AmberChatBackdrop.lightingBrightness(mode, 20));
            for (double time : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY})
                assertTrue(AmberChatBackdrop.lightingBrightness(mode, time) >= .55);
        }
        assertEquals(.72, AmberChatBackdrop.lightingBrightness(AmberChatBackdrop.Mode.STATIC, 0));
        assertEquals(.72, AmberChatBackdrop.lightingBrightness(AmberChatBackdrop.Mode.STATIC, 100));
        assertEquals(AmberChatBackdrop.lightingBrightness(AmberChatBackdrop.Mode.FLOW, 0),
                AmberChatBackdrop.lightingBrightness(AmberChatBackdrop.Mode.FLOW, Double.NaN));
    }
    @Test void shaftsAreFewBoundedAndRunFromUpperRightDownLeft() {
        for (int[] size : new int[][]{{1, 1}, {320, 180}, {3840, 2160}}) {
            var beams = AmberChatBackdrop.beams(size[0], size[1]);
            assertEquals(3, beams.size());
            for (var beam : beams) {
                assertTrue(beam.x1() > beam.x2());
                assertTrue(beam.y1() < beam.y2());
                assertTrue(beam.width() > 0 && beam.width() <= Math.min(size[0], size[1]) * .085);
                assertTrue(beam.strength() > 0 && beam.strength() <= .24);
            }
        }
    }
    /** The parallax moves the sky up to 7 x 5 GUI px; the sky is drawn past each edge further than that. */
    @Test void skyIsDrawnPastEveryEdgeFurtherThanTheParallaxCanMoveIt() throws Exception {
        assertTrue(AmberChatBackdrop.OVERSCAN > 7, "wider than the largest horizontal offset");
        assertEquals(AmberChatBackdrop.layout(854 + 2 * AmberChatBackdrop.OVERSCAN, 480 + 2 * AmberChatBackdrop.OVERSCAN),
                AmberChatBackdrop.skyLayout(854, 480));
        String backdrop = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/minesystem/client/AmberChatBackdrop.java"));
        int shift = backdrop.indexOf("graphics.pose().translate(-OVERSCAN, -OVERSCAN, 0)");
        assertTrue(shift > backdrop.indexOf("graphics.pose().translate(offset.x(), offset.y(), 0)"));
        assertTrue(backdrop.indexOf("int skyWidth = width + 2 * OVERSCAN", shift) > shift);
        for (String screen : new String[]{"AisysGuiScreen", "AisysChatScreen"}) {
            String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/minesystem/client/" + screen + ".java"));
            assertTrue(source.contains("AmberChatBackdrop.skyLayout(width, height)"), screen + " lays out the overscanned sky");
            assertFalse(source.contains("AmberChatBackdrop.layout(width, height)"), screen);
            assertTrue(source.contains("AisysPageTheme.isNight("), screen + " picks the day or night sky");
        }
    }
    @Test void daySkyHasSlowWrappingCloudsAndNoStars() throws Exception {
        int width = 878;
        for (int i = 0; i < AmberChatBackdrop.cloudCount(); i++) {
            assertEquals(AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.STATIC, 0, i, width),
                    AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.STATIC, 1000, i, width), "still mode freezes clouds");
            assertNotEquals(AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.FLOW, 0, i, width),
                    AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.FLOW, 60, i, width), "clouds drift");
            for (double t : new double[]{0, 59, 600, 1e7, Double.NaN, -5}) {
                double x = AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.FLOW, t, i, width);
                assertTrue(Double.isFinite(x) && x >= -width && x < width, "cloud stays within one wrap: " + x);
            }
        }
        String backdrop = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/minesystem/client/AmberChatBackdrop.java"));
        int day = backdrop.indexOf("private static void renderDaySky(");
        String body = backdrop.substring(day, backdrop.indexOf("private static void ellipse(", day));
        assertFalse(body.contains("stars") || body.contains("meteor"), "the day sky has no stars or meteors");
        assertTrue(backdrop.contains("if (night) renderSky(") && backdrop.contains("else renderDaySky("));
    }
    /** The day sky has to read through the pages' glass: real colour, visibly moving clouds and dust. */
    @Test void daySkyIsVisibleAndMovesAtAWatchablePace() {
        int width = 878, height = 504;
        for (int i = 0; i < AmberChatBackdrop.cloudCount(); i++) {
            double moved = Math.abs(AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.FLOW, 30, i, width)
                    - AmberChatBackdrop.cloudX(AmberChatBackdrop.Mode.FLOW, 0, i, width));
            assertTrue(moved > 10, "a cloud moves noticeably in half a minute: " + moved);
        }
        int top = AmberChatBackdrop.DAY_TOP;
        assertTrue(((top >> 16) & 0xFF) < 0xC8, "the day sky is a real blue, not near-white");
        for (int i = 0; i < 22; i++) {
            double[] still = AmberChatBackdrop.mote(AmberChatBackdrop.Mode.STATIC, 0, i, width, height);
            assertArrayEquals(still, AmberChatBackdrop.mote(AmberChatBackdrop.Mode.STATIC, 500, i, width, height), 1e-9,
                    "still mode freezes the dust");
            for (double t : new double[]{0, 7, 61, 1e6, Double.NaN}) {
                double[] m = AmberChatBackdrop.mote(AmberChatBackdrop.Mode.FLOW, t, i, width, height);
                assertTrue(m[0] > -width * 0.05 && m[0] < width * 1.05 && m[1] >= 0 && m[1] <= height, "mote stays in the sky");
                assertTrue(m[2] >= 0 && m[2] <= 0.75);
            }
            assertNotEquals(AmberChatBackdrop.mote(AmberChatBackdrop.Mode.FLOW, 0, i, width, height)[1],
                    AmberChatBackdrop.mote(AmberChatBackdrop.Mode.FLOW, 20, i, width, height)[1], "dust rises");
        }
    }
}
