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
import com.sighs.apricityui.render.Drawer;
import com.sighs.apricityui.render.RenderNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class RadialDayNightThemeTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");

    @AfterEach
    void cleanup() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void radialHtmlDefaultsToNightTranslucentTokensAndNeverOpaqueWhite() throws Exception {
        String html = Files.readString(ASSETS.resolve("screens/radial.html"));
        assertTrue(html.contains(":root, html.theme-dark"), "radial.html must default :root to theme-dark");
        assertTrue(html.contains("html.theme-light"), "radial.html must define html.theme-light");
        assertFalse(html.contains("#FCFBFA"), "radial.html must not contain opaque #FCFBFA");
        assertFalse(html.contains("background-color: var(--paper)"), "radial.html must not use opaque --paper");

        Matcher opacity = Pattern.compile("opacity\\s*:\\s*([0-9]*\\.?[0-9]+)").matcher(html);
        while (opacity.find()) {
            double v = Double.parseDouble(opacity.group(1));
            assertFalse(v > 0.0 && v < 1.0, "radial.html must not use fractional CSS opacity: " + opacity.group(0));
        }
        Matcher transition = Pattern.compile("transition(?:-[a-z-]+)?\\s*:\\s*([^;}{]+)").matcher(html);
        while (transition.find()) {
            assertFalse(transition.group(1).contains("border-color"),
                    "radial.html must not transition border-color: " + transition.group(1));
        }
    }

    @Test
    void radialWheelPaintsDistinctTranslucentDayAndNightSurfaces() throws Exception {
        Document document = loadRadial(640, 360);
        try (var ctx = Document.withContext(document)) {
            var items = AisysRadial.ENTRIES.stream()
                    .map(e -> new AisysRadialUi.Item(e.id(), e.id())).toList();
            var ui = new AisysRadialUi(items, id -> "test:radial/" + id, () -> "test:radial/portrait");
            ui.build(document, AisysRadial.wheel(640, 360));

            // Night theme
            AisysPageTheme.apply(document, true);
            assertTrue(AisysPageTheme.isNight(document));
            ui.paintSelection(document, 0);
            commit(document);
            List<Element> discs = document.getElementById("wheelNodes").querySelectorAll(".disc");
            List<Element> labels = document.getElementById("wheelNodes").querySelectorAll(".label");
            String nightHotBg = discs.get(0).getComputedStyle().get("background-color").replace(" ", "");
            String nightDiscBg = discs.get(1).getComputedStyle().get("background-color").replace(" ", "");
            assertTrue(nightHotBg.startsWith("rgba(") && !nightHotBg.equals("#fcfbfa"), "night selected disc translucent: " + nightHotBg);
            assertTrue(nightDiscBg.startsWith("rgba(") && !nightDiscBg.equals("#fcfbfa"), "night disc translucent: " + nightDiscBg);
            assertEquals("#ece7dc", labels.get(0).getComputedStyle().get("color").toLowerCase());

            // Day theme
            AisysPageTheme.apply(document, false);
            assertFalse(AisysPageTheme.isNight(document));
            ui.paintSelection(document, 0);
            commit(document);
            String dayHotBg = discs.get(0).getComputedStyle().get("background-color").replace(" ", "");
            String dayDiscBg = discs.get(1).getComputedStyle().get("background-color").replace(" ", "");
            assertTrue(dayHotBg.startsWith("rgba(") && !dayHotBg.equals("#fcfbfa"), "day selected disc translucent: " + dayHotBg);
            assertTrue(dayDiscBg.startsWith("rgba(") && !dayDiscBg.equals("#fcfbfa"), "day disc translucent: " + dayDiscBg);
            assertEquals("#2f2b33", labels.get(0).getComputedStyle().get("color").toLowerCase());
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void radialKeyBadgeAndLabelStackAboveDiscAndKeyFillIsOpaque() throws Exception {
        Document document = loadRadial(640, 360);
        try (var ctx = Document.withContext(document)) {
            var items = AisysRadial.ENTRIES.stream()
                    .map(e -> new AisysRadialUi.Item(e.id(), e.id())).toList();
            var ui = new AisysRadialUi(items, id -> "test:radial/" + id, () -> "test:radial/portrait");
            ui.build(document, AisysRadial.wheel(640, 360));

            for (boolean night : List.of(true, false)) {
                AisysPageTheme.apply(document, night);
                ui.paintSelection(document, 0);
                commit(document);

                List<Element> nodes = document.getElementById("wheelNodes").querySelectorAll(".node");
                assertEquals(AisysRadial.ENTRIES.size(), nodes.size());
                for (int i : List.of(0, 1)) {
                    Element node = nodes.get(i);
                    Element disc = node.querySelector(".disc");
                    Element key = node.querySelector(".key");
                    Element badge = node.querySelector(".badge");
                    Element label = node.querySelector(".label");
                    int discZ = Integer.parseInt(disc.getComputedStyle().get("z-index"));
                    int keyZ = Integer.parseInt(key.getComputedStyle().get("z-index"));
                    int badgeZ = Integer.parseInt(badge.getComputedStyle().get("z-index"));
                    int labelZ = Integer.parseInt(label.getComputedStyle().get("z-index"));
                    assertTrue(keyZ > discZ, ".key z-index must exceed .disc z-index");
                    assertTrue(badgeZ > discZ, ".badge z-index must exceed .disc z-index");
                    assertTrue(labelZ > discZ, ".label z-index must exceed .disc z-index");

                    String keyBg = key.getComputedStyle().get("background-color").replace(" ", "").toLowerCase();
                    assertEquals(night ? "#181e34" : "#f7f0e2", keyBg, ".key background must be 100% opaque");
                    assertEquals(night ? "#ece7dc" : "#2f2b33",
                            key.getComputedStyle().get("color").toLowerCase());

                    List<RenderNode> paintList = Drawer.createPaintList(node);
                    int lastDiscIdx = -1;
                    int firstKeyIdx = Integer.MAX_VALUE;
                    for (int p = 0; p < paintList.size(); p++) {
                        Element owner = RenderNode.getRenderNodeTarget(paintList.get(p));
                        if (owner == disc) lastDiscIdx = Math.max(lastDiscIdx, p);
                        if (owner == key) firstKeyIdx = Math.min(firstKeyIdx, p);
                    }
                    assertTrue(lastDiscIdx >= 0 && firstKeyIdx < Integer.MAX_VALUE && firstKeyIdx > lastDiscIdx,
                            "Drawer must paint .key after .disc even when selected=" + (i == 0));
                }
            }
        } finally {
            document.disposeLifecycle();
        }
    }

    private static Document loadRadial(int width, int height) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        Element.register(Svg.TAG_NAME, (doc, tag) -> new Svg(doc));
        Element.register("texture", (doc, tag) -> new Texture(doc));
        String html = Files.readString(ASSETS.resolve("screens/radial.html"));
        HTML.putTemple(AisysRadialScreen.PAGE, html);
        Document document = new Document(AisysRadialScreen.PAGE, false);
        try (var ctx = Document.withContext(document)) {
            AisysPageScale.apply(document, 2.0);
            document.applyViewport(false);
            var parsed = HTML.create(document, AisysRadialScreen.PAGE);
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
            commit(document);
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
}
