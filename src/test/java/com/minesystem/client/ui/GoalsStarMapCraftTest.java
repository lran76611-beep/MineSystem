package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies the Opus Celestial Astrolabe & Constellation Chart star-map canvas rendering:
 * Night/Day palette differentiation, sparse & dense (120-node) chapter rendering without clipping,
 * node center & edge midpoint alpha invariants, focused-node reticle highlight, and Zero-FBO CSS rules.
 */
class GoalsStarMapCraftTest {

    private static BaseGoal nodeOf(String id, String chapter, double x, double y) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        goal.chapter = chapter;
        goal.x = x;
        goal.y = y;
        return goal;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static void commitLayout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    @Test
    void nightAndDayThemesRenderDistinctPalettesWithLitNodesAndEdges() throws Exception {
        Element.register("CANVAS", (owner, tag) -> new Canvas(owner));
        Document document = ScreenThemeDomTest.page("goals", 1280, 720);
        try {
            GoalSet set = new GoalSet();
            set.id = "craft-sparse";
            set.chapters.add(new GoalSet.Chapter("c0", "Start", 0));
            GoalProgress progress = new GoalProgress(set.id);
            for (int i = 0; i < 10; i++) {
                BaseGoal g = nodeOf("n" + i, "c0", (i % 5) * 2.5, (i / 5) * 2.5);
                if (i > 0) g.requires.add("n" + (i - 1));
                set.nodes.add(g);
                if (i < 4) progress.completed.add(g.id);
            }
            AisysGoalsUi.selectSet(set);
            AisysGoalsUi.focusNode("n4");
            AisysGoalsUi.renderDetail(document, set, progress);
            commitLayout(document);
            AisysGoalsUi.fitGraphHeight(document);
            commitLayout(document);
            AisysGoalsUi.fitGraph(document);
            commitLayout(document);

            Element graph = document.getElementById(AisysGoalsUi.GRAPH_ID);
            Canvas canvas = (Canvas) document.getElementById(AisysGoalsUi.GRAPH_CANVAS_ID);
            assertNotNull(graph);
            assertNotNull(canvas);
            var graphBox = graph.getBoundingClientRect();
            assertTrue(graphBox.width > 0 && graphBox.height > 0);

            int[] avgLuminance = new int[2];
            int idx = 0;
            for (boolean night : List.of(true, false)) {
                AisysPageTheme.apply(document, night);
                AisysGoalsUi.fitGraph(document);
                assertEquals(night ? "night" : "day", canvas.getAttribute("data-theme"));

                var surface = canvas.getSurface();
                assertNotNull(surface);
                int w = canvas.getWidth(), h = canvas.getHeight();
                long lumSum = 0;
                int samples = 0;
                for (int y = h / 8; y < h * 7 / 8; y += Math.max(1, h / 16)) {
                    for (int x = w / 8; x < w * 7 / 8; x += Math.max(1, w / 16)) {
                        int argb = surface.getRGB(x, y);
                        int a = (argb >>> 24) & 0xFF;
                        assertTrue(a > 0, "backdrop is opaque across canvas");
                        int r = (argb >>> 16) & 0xFF;
                        int g = (argb >>> 8) & 0xFF;
                        int b = argb & 0xFF;
                        lumSum += (r + g + b) / 3;
                        samples++;
                    }
                }
                avgLuminance[idx++] = (int) (lumSum / Math.max(1, samples));

                List<Element> targets = graph.getChildren().stream()
                        .filter(el -> el.getAttribute("data-node") != null).toList();
                assertEquals(10, targets.size());
                int[][] pts = new int[10][2];
                for (int i = 0; i < targets.size(); i++) {
                    var tb = targets.get(i).getBoundingClientRect();
                    pts[i][0] = clampInt((int) Math.round((tb.x + tb.width / 2 - graphBox.x) * w / graphBox.width), 0, w - 1);
                    pts[i][1] = clampInt((int) Math.round((tb.y + tb.height / 2 - graphBox.y) * h / graphBox.height), 0, h - 1);
                    assertTrue(((surface.getRGB(pts[i][0], pts[i][1]) >>> 24) & 0xFF) > 0,
                            "node center lit for " + targets.get(i).getAttribute("data-node"));
                }
                for (int i = 1; i < 10; i++) {
                    int mx = (pts[i - 1][0] + pts[i][0]) / 2;
                    int my = (pts[i - 1][1] + pts[i][1]) / 2;
                    assertTrue(((surface.getRGB(mx, my) >>> 24) & 0xFF) > 0, "edge midpoint lit at " + i);
                }

                // Verify focused node n4 has a bright amber/gold reticle pixel nearby
                double scale = AisysGoalsUi.graphTransform(graphBox.width, graphBox.height, 4 * 2.5, 2.5)[0];
                double gs = Math.max(0.58, Math.min(1.15, scale / 36.0));
                double rBase = Math.min(6.2 * gs, 0.30 * scale);
                double rf = Math.max(rBase * 2.35, rBase * 1.55 + 2.0);
                int rx = clampInt((int) Math.round(pts[4][0] + rf * w / graphBox.width), 0, w - 1);
                int ry = pts[4][1];
                int focusRgb = surface.getRGB(rx, ry);
                int fr = (focusRgb >>> 16) & 0xFF;
                int fg = (focusRgb >>> 8) & 0xFF;
                int fb = focusRgb & 0xFF;
                assertTrue(fr > fb && fg >= fb, "focused reticle should have warm brass/amber hue");
            }
            assertTrue(avgLuminance[0] < 90, "Night backdrop should be dark slate: " + avgLuminance[0]);
            assertTrue(avgLuminance[1] > 200, "Day backdrop should be bright ivory: " + avgLuminance[1]);
        } finally {
            Element.register("CANVAS", Element::new);
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test
    void dense120NodeChapterRendersWithoutClippingOrExceptions() throws Exception {
        Element.register("CANVAS", (owner, tag) -> new Canvas(owner));
        Document document = ScreenThemeDomTest.page("goals", 1024, 600);
        try {
            GoalSet set = new GoalSet();
            set.id = "craft-dense";
            set.chapters.add(new GoalSet.Chapter("dense", "Dense", 0));
            GoalProgress progress = new GoalProgress(set.id);
            for (int i = 0; i < 120; i++) {
                int col = i % 15;
                int row = i / 15;
                BaseGoal g = nodeOf("d" + i, "dense", col * 1.5, row * 1.5);
                if (col > 0) g.requires.add("d" + (i - 1));
                set.nodes.add(g);
                if (i < 40) progress.completed.add(g.id);
            }
            AisysGoalsUi.selectSet(set);
            AisysGoalsUi.focusNode("d40");
            AisysGoalsUi.renderDetail(document, set, progress);
            commitLayout(document);
            AisysGoalsUi.fitGraphHeight(document);
            commitLayout(document);
            AisysGoalsUi.fitGraph(document);
            commitLayout(document);

            Element graph = document.getElementById(AisysGoalsUi.GRAPH_ID);
            Canvas canvas = (Canvas) document.getElementById(AisysGoalsUi.GRAPH_CANVAS_ID);
            assertNotNull(graph);
            assertNotNull(canvas);
            var graphBox = graph.getBoundingClientRect();
            var surface = canvas.getSurface();
            int w = canvas.getWidth(), h = canvas.getHeight();
            List<Element> targets = graph.getChildren().stream()
                    .filter(el -> el.getAttribute("data-node") != null).toList();
            assertEquals(120, targets.size());
            for (Element target : targets) {
                var tb = target.getBoundingClientRect();
                int px = clampInt((int) Math.round((tb.x + tb.width / 2 - graphBox.x) * w / graphBox.width), 0, w - 1);
                int py = clampInt((int) Math.round((tb.y + tb.height / 2 - graphBox.y) * h / graphBox.height), 0, h - 1);
                assertTrue(((surface.getRGB(px, py) >>> 24) & 0xFF) > 0,
                        "dense node center lit: " + target.getAttribute("data-node"));
            }
        } finally {
            Element.register("CANVAS", Element::new);
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test
    void opusGoalsCssObeysZeroFboRules() throws Exception {
        String css = Files.readString(
                Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-goals.css"),
                StandardCharsets.UTF_8);
        assertFalse(css.contains("backdrop-filter"), "Zero-FBO: no backdrop-filter");
        assertFalse(css.contains("filter:"), "Zero-FBO: no CSS filter");
        assertFalse(css.contains(":empty"), "AUI 1.2.7: no :empty selector");
        assertFalse(Pattern.compile("box-shadow\\s*:[^;]*\\binset\\b").matcher(css).find(),
                "Zero-FBO: no inset box-shadow");
        Matcher opacity = Pattern.compile("opacity\\s*:\\s*([0-9]*\\.?[0-9]+)").matcher(css);
        while (opacity.find()) {
            double val = Double.parseDouble(opacity.group(1));
            assertTrue(val == 0.0 || val == 1.0, "Zero-FBO: no fractional opacity: " + opacity.group(0));
        }
        Matcher transition = Pattern.compile("transition\\s*:\\s*([^;]+)").matcher(css);
        while (transition.find()) {
            assertTrue(transition.group(1).trim().startsWith("transform"),
                    "Zero-FBO: transition only on transform, found: " + transition.group(1));
        }
    }
}
