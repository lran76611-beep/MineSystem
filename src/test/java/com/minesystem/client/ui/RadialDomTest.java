package com.minesystem.client.ui;

import com.minesystem.client.AisysRadial;
import com.minesystem.client.AisysRadialScreen;
import com.sighs.apricityui.element.Svg;
import com.sighs.apricityui.element.Texture;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Commits the production radial DOM through native AUI at desktop, compact, and narrow viewports. */
class RadialDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final List<String> ENGLISH = List.of(
            "Chat", "Tasks", "Goals", "Impression", "Story", "Cards", "Settings", "System", "Shop", "Guide");
    private static final List<String> CHINESE = List.of(
            "对话", "任务", "目标", "印象", "故事", "知识卡", "设置", "系统", "商店", "指南");

    @AfterEach
    void clearViewportOverrides() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void productionWheelNodesAndCaptionsFitNativeAuiAtBothLocalesAndTargetViewports() throws Exception {
        for (int[] viewport : List.of(new int[]{960, 540}, new int[]{640, 360}, new int[]{360, 240})) {
            for (List<String> labels : List.of(ENGLISH, CHINESE)) {
                Document document = page(viewport[0], viewport[1]);
                try (var context = Document.withContext(document)) {
                    assertEquals(viewport[0], document.getViewportSize().width(), 0.01,
                            "test AUI viewport width is requested before CSS/layout");
                    assertEquals(viewport[1], document.getViewportSize().height(), 0.01,
                            "test AUI viewport height is requested before CSS/layout");
                    List<AisysRadialUi.Item> items = new ArrayList<>();
                    for (int i = 0; i < AisysRadial.ENTRIES.size(); i++) {
                        items.add(new AisysRadialUi.Item(AisysRadial.ENTRIES.get(i).id(), labels.get(i)));
                    }
                    // These deterministic sources exercise native Texture elements without runtime IO or GPU upload.
                    AisysRadialUi builder = new AisysRadialUi(items,
                            id -> "test:radial/" + id, () -> "test:radial/portrait");
                    AisysRadial.Wheel wheel = AisysRadial.wheel(viewport[0], viewport[1]);
                    Document.runWithContext(document, () -> {
                        builder.build(document, wheel);
                        builder.paintSelection(document, 0);
                    });
                    commit(document);

                    Element nodeLayer = document.getElementById("wheelNodes");
                    List<Element> nodes = nodeLayer.querySelectorAll(".node");
                    assertEquals(AisysRadial.ENTRIES.size(), nodes.size(), "production-built nodes at " + dimensions(viewport));
                    List<Element.DOMRect> nodeBoxes = new ArrayList<>();
                    List<Element.DOMRect> labelBoxes = new ArrayList<>();
                    for (int i = 0; i < nodes.size(); i++) {
                        Element node = nodes.get(i);
                        Element label = node.querySelector(".label");
                        assertNotNull(label, "node " + i + " has its production label");
                        assertEquals(labels.get(i), label.getTextContent());
                        Element.DOMRect nodeBox = node.getBoundingClientRect();
                        Element.DOMRect labelBox = label.getBoundingClientRect();
                        positive(nodeBox, "node " + i + " at " + dimensions(viewport));
                        positive(labelBox, "label " + i + " at " + dimensions(viewport));
                        inside(nodeBox, viewport, "node " + i);
                        inside(labelBox, viewport, "label " + i);
                        double hubX = viewport[0] / 2.0, hubY = viewport[1] / 2.0;
                        double nodeRadius = Math.hypot((nodeBox.left + nodeBox.right) / 2.0 - hubX,
                                (nodeBox.top + nodeBox.bottom) / 2.0 - hubY);
                        double labelRadius = Math.hypot((labelBox.left + labelBox.right) / 2.0 - hubX,
                                (labelBox.top + labelBox.bottom) / 2.0 - hubY);
                        assertTrue(labelRadius > nodeRadius,
                                "label " + i + " is positioned outward from its node: " + rect(labelBox));
                        nodeBoxes.add(nodeBox);
                        labelBoxes.add(labelBox);

                        Element texture = node.querySelector("texture");
                        assertNotNull(texture, "production icon Texture exists for node " + i);
                        positive(texture.getBoundingClientRect(), "icon Texture " + i);
                    }
                    for (int i = 0; i < nodes.size(); i++) {
                        for (int j = i + 1; j < nodes.size(); j++) {
                            assertFalse(overlaps(nodeBoxes.get(i), nodeBoxes.get(j)),
                                    "nodes " + i + " and " + j + " overlap at " + dimensions(viewport));
                            assertFalse(overlaps(labelBoxes.get(i), labelBoxes.get(j)),
                                    "labels " + i + " and " + j + " overlap at " + dimensions(viewport));
                        }
                        for (int j = 0; j < nodes.size(); j++) {
                            assertFalse(overlaps(labelBoxes.get(i), nodeBoxes.get(j)),
                                    "label " + i + " overlaps node " + j + " at " + dimensions(viewport));
                        }
                    }

                    Element hub = document.getElementById("hub");
                    Element.DOMRect hubBox = hub.getBoundingClientRect();
                    positive(hubBox, "hub at " + dimensions(viewport));
                    assertEquals(viewport[0] / 2.0, (hubBox.left + hubBox.right) / 2.0, 1.0,
                            "hub is horizontally centered at " + dimensions(viewport));
                    assertEquals(viewport[1] / 2.0, (hubBox.top + hubBox.bottom) / 2.0, 1.0,
                            "hub is vertically centered at " + dimensions(viewport));
                    Element.DOMRect rings = document.body.querySelector(".wheel-rings").getBoundingClientRect();
                    positive(rings, "native SVG rings at " + dimensions(viewport));
                    Element.DOMRect wedgeSvg = document.getElementById("wheelWedges").querySelector("svg")
                            .getBoundingClientRect();
                    positive(wedgeSvg, "native SVG selection layer at " + dimensions(viewport));
                    positive(document.getElementById("hubAvatar").getBoundingClientRect(),
                            "portrait Texture at " + dimensions(viewport));
                } finally {
                    document.disposeLifecycle();
                }
            }
        }
    }

    @Test
    void paintedRingsAndStarsAreConcentricWithTheHub() throws Exception {
        for (int[] viewport : List.of(new int[]{1280, 720}, new int[]{960, 540},
                new int[]{640, 360}, new int[]{360, 240})) {
            Document document = page(viewport[0], viewport[1]);
            try (var context = Document.withContext(document)) {
                buildWheel(document, viewport);
                commit(document);
                Svg rings = (Svg) document.getElementById("wheelRings").querySelector("svg");
                List<Element> stars = rings.querySelectorAll("path");
                assertEquals(AisysRadial.ENTRIES.size(), stars.size());
                for (Element star : stars) star.setAttribute("fill-opacity", "0");
                var ringImage = rasterize(rings);
                Element.DOMRect box = rings.getBoundingClientRect();
                int[] bounds = lightBounds(ringImage, false);
                assertEquals(viewport[0] / 2.0, box.left + (bounds[0] + bounds[2] + 1) * 0.5
                        * box.width / ringImage.getWidth(), 1.0, "painted ring center x at " + dimensions(viewport));
                assertEquals(viewport[1] / 2.0, box.top + (bounds[1] + bounds[3] + 1) * 0.5
                        * box.height / ringImage.getHeight(), 1.0, "painted ring center y at " + dimensions(viewport));
                for (Element star : stars) star.setAttribute("fill-opacity", "0.7");
                var image = rasterize(rings);
                int count = AisysRadial.ENTRIES.size();
                double step = 360.0 / count;
                for (int i = 0; i < count; i++) {
                    double angle = Math.toRadians(i * step + step / 2.0 - 90.0);
                    int x = (int) Math.round((0.5 + 0.38 * Math.cos(angle)) * image.getWidth());
                    int y = (int) Math.round((0.5 + 0.38 * Math.sin(angle)) * image.getHeight());
                    boolean lit = false;
                    int reach = Math.max(2, (int) Math.ceil(image.getWidth() * 0.008));
                    for (int yy = y - reach; yy <= y + reach; yy++) {
                        for (int xx = x - reach; xx <= x + reach; xx++) {
                            if (xx >= 0 && yy >= 0 && xx < image.getWidth() && yy < image.getHeight()) {
                                int argb = image.getRGB(xx, yy);
                                lit |= (argb >>> 24) > 0 && ((argb >>> 16) & 255) > 180;
                            }
                        }
                    }
                    assertTrue(lit, "actual star " + i + " is painted between its centered nodes");
                }
            } finally { document.disposeLifecycle(); }
        }
    }

    @Test
    void paintedSelectionBeamsPointFromTheSameCenterForEverySector() throws Exception {
        for (int[] viewport : List.of(new int[]{1280, 720}, new int[]{640, 360}, new int[]{360, 240})) {
            Document document = page(viewport[0], viewport[1]);
            try (var context = Document.withContext(document)) {
                AisysRadialUi builder = buildWheel(document, viewport);
                int count = AisysRadial.ENTRIES.size();
                double step = 360.0 / count;
                for (int index = 0; index < count; index++) {
                    builder.paintSelection(document, index);
                    commit(document);
                    Svg selection = (Svg) document.getElementById("wheelWedges").querySelector("svg");
                    var image = rasterize(selection);
                    int[] bounds = lightBounds(image, true);
                    Element.DOMRect box = selection.getBoundingClientRect();
                    double angle = Math.toRadians(index * step - 90.0);
                    // The bright beam runs from radius 35 to 60 in a zero-origin 200px viewBox.
                    assertEquals(viewport[0] / 2.0 + Math.cos(angle) * box.width * 47.5 / 200,
                            box.left + (bounds[0] + bounds[2] + 1) * 0.5 * box.width / image.getWidth(),
                            1.0, "painted beam x for sector " + index + " at " + dimensions(viewport));
                    assertEquals(viewport[1] / 2.0 + Math.sin(angle) * box.height * 47.5 / 200,
                            box.top + (bounds[1] + bounds[3] + 1) * 0.5 * box.height / image.getHeight(),
                            1.0, "painted beam y for sector " + index + " at " + dimensions(viewport));
                }
            } finally { document.disposeLifecycle(); }
        }
    }

    private static AisysRadialUi buildWheel(Document document, int[] viewport) {
        var items = AisysRadial.ENTRIES.stream()
                .map(entry -> new AisysRadialUi.Item(entry.id(), entry.id())).toList();
        var builder = new AisysRadialUi(items, id -> "test:radial/" + id, () -> "test:radial/portrait");
        builder.build(document, AisysRadial.wheel(viewport[0], viewport[1]));
        return builder;
    }

    /** Run AUI's actual vector rasterizer without drawing/uploading a Minecraft texture. */
    private static java.awt.image.BufferedImage rasterize(Svg svg) throws Exception {
        var method = Svg.class.getDeclaredMethod("renderVectorSurface");
        method.setAccessible(true);
        method.invoke(svg);
        return svg.getSurface();
    }

    private static int[] lightBounds(java.awt.image.BufferedImage image, boolean beam) {
        int left = image.getWidth(), top = image.getHeight(), right = -1, bottom = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y), alpha = argb >>> 24;
                int r = (argb >>> 16) & 255, g = (argb >>> 8) & 255, b = argb & 255;
                boolean lit = beam ? alpha >= 150 && r >= 150 && g >= 90 && b <= 150
                        : alpha > 0 && r > 80 && b > 140;
                if (lit) { left = Math.min(left, x); top = Math.min(top, y);
                    right = Math.max(right, x); bottom = Math.max(bottom, y); }
            }
        }
        assertTrue(right >= left && bottom >= top, "native raster contains visible " + (beam ? "beam" : "rings"));
        return new int[]{left, top, right, bottom};
    }

    private static Document page(int width, int height) throws Exception {
        // Set AUI's requested viewport before constructing the production-path Document or reading CSS.
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        Element.register(Svg.TAG_NAME, (document, tag) -> new Svg(document));
        Element.register("texture", (document, tag) -> new Texture(document));

        String html = Files.readString(ASSETS.resolve("screens/radial.html"));
        assertTrue(html.contains("href=\"/aisys/tokens.css\""));
        assertFalse(html.contains("/aisys/ui.css"), "radial page must not paint the world opaque");
        assertFalse(html.contains("aui-mouse-events"), "screen event routing must not be intercepted by page meta");
        HTML.putTemple(AisysRadialScreen.PAGE, html);
        Document document = new Document(AisysRadialScreen.PAGE, false);
        try (var context = Document.withContext(document)) {
            AisysPageScale.apply(document, 2.0);
            document.applyViewport(false);
            var parsed = HTML.create(document, AisysRadialScreen.PAGE);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.body.setInlineStyleProperty("width", width + "px");
            document.body.setInlineStyleProperty("height", height + "px");
            String css = Files.readString(ASSETS.resolve("aisys/tokens.css"));
            int inlineStart = html.indexOf("<style>");
            int inlineEnd = html.indexOf("</style>");
            assertTrue(inlineStart >= 0 && inlineEnd > inlineStart, "production radial inline stylesheet exists");
            css += html.substring(inlineStart + 7, inlineEnd);
            CSS.readCSS(css, document.CSSCache, "test://radial.css", new Size(width, height));
            document.rebuildSelectorIndex();
            document.documentElement.invalidateStyle();
            document.body.invalidateStyle();
        }
        return document;
    }

    private static void commit(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static void positive(Element.DOMRect rect, String message) {
        assertTrue(rect.width > 0 && rect.height > 0, message + " has positive native geometry: " + rect(rect));
    }

    private static void inside(Element.DOMRect rect, int[] viewport, String message) {
        assertTrue(rect.left >= -0.5 && rect.top >= -0.5
                        && rect.right <= viewport[0] + 0.5 && rect.bottom <= viewport[1] + 0.5,
                message + " stays inside " + dimensions(viewport) + ": " + rect(rect));
    }

    private static boolean overlaps(Element.DOMRect first, Element.DOMRect second) {
        return first.left < second.right - 0.5 && first.right > second.left + 0.5
                && first.top < second.bottom - 0.5 && first.bottom > second.top + 0.5;
    }

    private static String rect(Element.DOMRect rect) {
        return String.format(java.util.Locale.ROOT, "[%.2f,%.2f..%.2f,%.2f]", rect.left, rect.top, rect.right, rect.bottom);
    }

    private static String dimensions(int[] viewport) {
        return viewport[0] + "x" + viewport[1];
    }

    @Test
    void hubDescriptionWrapsInsideTheCircularHub() throws Exception {
        int[] viewport = {1280, 720};
        Document document = page(viewport[0], viewport[1]);
        try {
            List<AisysRadialUi.Item> items = new ArrayList<>();
            for (int i = 0; i < AisysRadial.ENTRIES.size(); i++) {
                items.add(new AisysRadialUi.Item(AisysRadial.ENTRIES.get(i).id(), CHINESE.get(i)));
            }
            AisysRadial.Wheel wheel = AisysRadial.wheel(viewport[0], viewport[1]);
            AisysRadialUi ui = new AisysRadialUi(items, id -> "test:radial/" + id, () -> "test:radial/portrait");
            Document.runWithContext(document, () -> {
                ui.build(document, wheel);
                ui.paintSelection(document, 9);
            });
            Element hub = document.getElementById("hub");
            Element desc = document.getElementById("hubDesc");
            assertNotNull(hub);
            assertNotNull(desc);
            AuiDom.setText(desc, "用系统积分兑换整合包准备的物品和礼包。");
            commit(document);
            Element.DOMRect hubBox = hub.getBoundingClientRect();
            Element.DOMRect descBox = desc.getBoundingClientRect();
            positive(descBox, "hubDesc");
            assertTrue(descBox.left >= hubBox.left + hubBox.width * 0.08 - 1.0,
                    "hubDesc must not overflow left edge of hub: " + rect(descBox) + " in " + rect(hubBox));
            assertTrue(descBox.right <= hubBox.right - hubBox.width * 0.08 + 1.0,
                    "hubDesc must not overflow right edge of hub: " + rect(descBox) + " in " + rect(hubBox));
            double hubCenter = (hubBox.left + hubBox.right) * 0.5;
            double descCenter = (descBox.left + descBox.right) * 0.5;
            assertTrue(Math.abs(descCenter - hubCenter) <= 2.0,
                    "hubDesc must stay horizontally centered inside hub: " + rect(descBox) + " in " + rect(hubBox));
            assertTrue(descBox.bottom <= hubBox.bottom + 1.0,
                    "hubDesc must stay vertically inside hub: " + rect(descBox) + " in " + rect(hubBox));
        } finally {
            document.disposeLifecycle();
        }
    }
}
