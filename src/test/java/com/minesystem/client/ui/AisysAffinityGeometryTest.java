package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Executable geometry and chronology checks for the impression chart's mapping. */
class AisysAffinityGeometryTest {
    @Test
    void chartPointsUseZeroAtCenterAndLinearHundredRadiusAtTierBoundaries() {
        double[] center = AisysAffinityUi.chartPoint(0, 0);
        assertEquals(210, center[0], 1e-9);
        assertEquals(200, center[1], 1e-9);
        for (int value : new int[]{10, 30, 55, 80, 100}) {
            double[] point = AisysAffinityUi.chartPoint(0, value);
            assertEquals(210, point[0], 1e-9);
            assertEquals(200 - 150.0 * value / 100, point[1], 1e-9);
        }
    }

    @Test
    void uiTierEdgesAndVoiceBoundariesMatchBackendStanding() {
        assertArrayEquals(new int[]{10, 30, 55, 80}, AisysAffinityUi.TIER_EDGES);
        assertEquals(30, AisysAffinityUi.NEUTRAL_EDGE);
        for (int edge : AisysAffinityUi.TIER_EDGES)
            assertNotEquals(Affinity.tierOf(edge - 1), Affinity.tierOf(edge));
        assertEquals(Affinity.NEUTRAL, Affinity.tierOf(AisysAffinityUi.NEUTRAL_EDGE));
        assertEquals("close", AisysAffinityUi.voiceKey(Map.of(Affinity.CLOSENESS, 55)));
        assertEquals("neutral", AisysAffinityUi.voiceKey(Map.of(Affinity.CLOSENESS, 54, Affinity.FAMILIARITY, 10)));
        assertEquals("formal", AisysAffinityUi.voiceKey(Map.of(Affinity.FAMILIARITY, 9)));
        assertEquals("formal", AisysAffinityUi.voiceKey(Map.of()));
    }

    @Test
    void paintedRingsDashesAndStarsUseTheZeroBasedGeometry() {
        var document = new com.sighs.apricityui.init.Document("test://affinity-geometry", false);
        try {
            var canvas = new com.sighs.apricityui.element.Canvas(document);
            canvas.setAttribute("width", "420");
            canvas.setAttribute("height", "420");
            var colors = new RelationshipPaint.Palette("#0000ff", "#ff0000", "#00ff00", "#000000", "#000000", "#000000", "#000000");
            AisysAffinityUi.drawChart(canvas, new int[5], colors);
            for (int ring : new int[]{10, 55, 80, 100}) {
                double r = 150.0 * ring / 100;
                double x = 210 + Math.sin(2 * Math.PI / 5) * r / 2;
                double y = 200 - (1 + Math.cos(2 * Math.PI / 5)) * r / 2;
                assertTrue(colorNear(canvas, x, y, 16, 2), "red grid edge away from axes at " + ring);
            }
            // Sample only the first edge of the 30 ring, away from axes and the centre star.
            double dx = Math.sin(2 * Math.PI / 5) * 45;
            double dy = (1 - Math.cos(2 * Math.PI / 5)) * 45;
            double length = Math.hypot(dx, dy);
            int painted = 0, gaps = 0;
            for (double t = 8; t < length - 8; t += 0.5) {
                if (colorNear(canvas, 210 + dx * t / length, 155 + dy * t / length, 8, 0)) painted++;
                else gaps++;
            }
            assertTrue(painted > 8, "green dashes must be on the 30 ring: " + painted);
            assertTrue(gaps > 8, "the 30 ring must have actual gaps: " + gaps);
            assertTrue(colorNear(canvas, 210, 200, 0, 1), "zero stars are at the centre");
            assertFalse(colorNear(canvas, 210, 125, 0, 2), "zero must not put a star at half radius");
            for (int value : new int[]{10, 30, 55, 80, 100}) {
                int[] values = new int[5];
                java.util.Arrays.fill(values, value);
                AisysAffinityUi.drawChart(canvas, values, colors);
                for (int axis = 0; axis < 5; axis++) {
                    double angle = -Math.PI / 2 + axis * 2 * Math.PI / 5;
                    assertTrue(colorNear(canvas, 210 + Math.cos(angle) * value * 1.5,
                            200 + Math.sin(angle) * value * 1.5, 0, 1), "blue star " + axis + " at " + value);
                }
            }
        } finally { document.disposeLifecycle(); }
    }

    private static boolean colorNear(com.sighs.apricityui.element.Canvas canvas, double x, double y, int channel, int radius) {
        int px = (int) Math.round(x), py = (int) Math.round(y);
        for (int dy = -radius; dy <= radius; dy++) for (int dx = -radius; dx <= radius; dx++) {
            int pixel = canvas.getSurface().getRGB(px + dx, py + dy);
            int chosen = (pixel >>> channel) & 255;
            int otherA = (pixel >>> ((channel + 8) % 24)) & 255;
            int otherB = (pixel >>> ((channel + 16) % 24)) & 255;
            if ((pixel >>> 24) > 30 && chosen > 150 && chosen > otherA + 60 && chosen > otherB + 60) return true;
        }
        return false;
    }

    @Test
    void voiceToneUsesNewestAppendOrderedActualChangeAndIgnoresMaintenance() {
        Map<String, Integer> standing = Map.of(Affinity.CLOSENESS, 60, Affinity.FAMILIARITY, 20);
        AffinityLog.Entry trustLoss = entry(Affinity.TRUST, -2, "gameplay", "trust", 77);
        AffinityLog.Entry closeLoss = entry(Affinity.CLOSENESS, -1, "gameplay", "close", 77);
        assertEquals("distant", AisysAffinityUi.voiceKey(standing, List.of(trustLoss, closeLoss)),
                "recent list append order disambiguates equal timestamps");

        AffinityLog.Entry newestOther = entry(Affinity.REGARD, 1, "gameplay", "other", 1);
        assertEquals("close", AisysAffinityUi.voiceKey(standing, List.of(trustLoss, newestOther)),
                "recent's append order wins even if a restored timestamp is older");

        AffinityLog.Entry legacy = entry(Affinity.TRUST, -1, "legacy", "", 90);
        AffinityLog.Entry maintenance = entry("all", 0, "legacy", "migration", 91);
        maintenance.migrationBefore = Map.of(Affinity.TRUST, -4);
        assertEquals("wary", AisysAffinityUi.voiceKey(standing, List.of(trustLoss, legacy, maintenance)),
                "maintenance rows are skipped; the last actual loss remains the latest relationship event");
        assertEquals("close", AisysAffinityUi.voiceKey(standing, null));
        assertEquals("close", AisysAffinityUi.voiceKey(standing, List.of()));

    }
    @Test
    void bothLocalesContainAllTierKeysSelectedByBackendBoundaries() throws Exception {
        var zh = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"))).getAsJsonObject();
        var en = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/en_us.json"))).getAsJsonObject();
        for (String dimension : Affinity.DIMENSIONS) for (int value : new int[]{0, 9, 10, 29, 30, 54, 55, 79, 80, 100}) {
            String key = "minesystem.affinity.level." + dimension + "." + Affinity.tierOf(value);
            org.junit.jupiter.api.Assertions.assertTrue(zh.has(key), "missing zh key " + key + " for " + value);
            org.junit.jupiter.api.Assertions.assertTrue(en.has(key), "missing en key " + key + " for " + value);
            org.junit.jupiter.api.Assertions.assertFalse(zh.get(key).getAsString().isBlank());
            org.junit.jupiter.api.Assertions.assertFalse(en.get(key).getAsString().isBlank());
        }
        assertEquals("刚认识", zh.get("minesystem.affinity.level.closeness.very_low").getAsString());
        assertEquals("知根知底", zh.get("minesystem.affinity.level.familiarity.very_high").getAsString());
        assertEquals("Just met", en.get("minesystem.affinity.level.closeness.very_low").getAsString());
    }


    private static AffinityLog.Entry entry(String dimension, int delta, String source, String id, long at) {
        AffinityLog.Entry entry = new AffinityLog.Entry(dimension, delta, "reason", source, id, 10, 10 + delta);
        entry.at = at;
        return entry;
    }
}
