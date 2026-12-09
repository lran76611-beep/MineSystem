package com.minesystem.client.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.render.Graph;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.render.ImageDrawer;
import com.sighs.apricityui.spi.AuiRenderService;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.MeshBuilder;
import com.sighs.apricityui.style.Background;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Captures the real AUI triangle stream without a GL context or stencil support. */
class RoundedThemeRenderTest {
    private static final List<String> SCREENS = List.of("chat", "cards", "affinity", "story",
            "goals", "quests", "settings", "saves", "personas");
    private final List<Vertex> vertices = new ArrayList<>();
    private AuiRenderService previous;
    private java.util.function.Consumer<com.sighs.apricityui.render.AABB> previousScissor;
    private record Vertex(float x, float y, int alpha) {}

    @BeforeEach
    void captureRenderService() {
        previous = AuiServices.render();
        previousScissor = com.sighs.apricityui.render.Mask.testScissorSink;
        com.sighs.apricityui.render.Mask.testScissorSink = clip -> {};
        com.sighs.apricityui.render.Mask.resetDepth(360, 360);
        AuiServices.setRender((AuiRenderService) Proxy.newProxyInstance(
                AuiRenderService.class.getClassLoader(), new Class<?>[]{AuiRenderService.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("beginMesh")) return MeshBuilder.of(new Object());
                    if (method.getName().equals("emitVertex")) {
                        vertices.add(new Vertex((float) args[2], (float) args[3], (int) args[8]));
                    }
                    if (method.getName().equals("getProjectionMatrix")) return new Matrix4f();
                    if (method.getName().equals("isOnRenderThread")) return true;
                    if (method.getName().equals("recordRenderCall")) ((Runnable) args[0]).run();
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == float.class) return 0f;
                    return null;
                }));
    }

    @AfterEach
    void restoreRenderService() {
        Graph.endBatch();
        Base.setMesh(null);
        com.sighs.apricityui.render.Mask.resetDepth(360, 360);
        com.sighs.apricityui.render.Mask.testScissorSink = previousScissor;
        AuiServices.setRender(previous);
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void addRows(Document document) {
        Element panel = new Element(document, "div");
        panel.setAttribute("class", "panel");
        document.body.appendChild(panel);
        for (String[] row : List.of(new String[]{"sets", "goal-set"}, new String[]{"detail", "node"},
                new String[]{"quests", "task-card"}, new String[]{"chapters", "chapter"},
                new String[]{"sources", "source"}, new String[]{"models", "model"},
                new String[]{"slots", "slot"}, new String[]{"cards", "card"})) {
            Element parent = document.getElementById(row[0]);
            if (parent == null) continue;
            Element element = new Element(document, "div");
            element.setAttribute("class", row[1]);
            parent.appendChild(element);
        }
    }

    private static void assertSafePaint(Element element, String label) {
        Background background = Background.of(element);
        for (Background.Layer layer : background.getLayers()) {
            if (layer.gradient == null) continue;
            assertFalse(ImageDrawer.resolveGradientTile(layer, 160, 60).repeats(), label);
            assertFalse(Graph.requiresStopGeometry(layer.gradient), label);
        }
        for (Box.Shadow shadow : Box.of(element).shadows) {
            if ((shadow.color().getValue() >>> 24) == 0) continue;
            assertFalse(shadow.inset(), "inset requires a rounded stencil mask: " + label);
            assertTrue(shadow.size() > 0, "zero-blur outer shadow draws square strips: " + label);
        }
    }

    @Test
    void shippedRoundedSurfacesAvoidStencilAndSquareShadowPathsInEveryState() throws Exception {
        int surfaces = 0;
        for (String screen : SCREENS) {
            Document document = ScreenThemeDomTest.page(screen, 360);
            addRows(document);
            for (Element element : document.body.querySelectorAll("*")) {
                String label = screen + "/" + element.getAttribute("class");
                assertSafePaint(element, label);
                surfaces++;
                element.setHover(true);
                assertSafePaint(element, label + ":hover");
                element.setHover(false);
                element.setFocus(true);
                assertSafePaint(element, label + ":focus");
                element.setFocus(false);
                element.setActive(true);
                assertSafePaint(element, label + ":active");
                element.setActive(false);
                for (String state : List.of("selected", "focused", "stopping", "disabled")) {
                    element.getClassList().add(state);
                    assertSafePaint(element, label + "." + state);
                    element.getClassList().remove(state);
                }
            }
        }
        assertTrue(surfaces >= 100, "must exercise the shipped surfaces, not an empty DOM");
    }

    private Rect sample(Element source, int width, int height) {
        Document document = new Document("test://rounded-paint", false);
        document.documentElement = new com.sighs.apricityui.element.Html(document);
        document.body = new com.sighs.apricityui.element.Body(document);
        document.documentElement.appendChild(document.body);
        document.body.setInlineStyleProperty("width", "360px");
        document.body.setInlineStyleProperty("height", "360px");
        Element element = new Element(document, "div");
        // Isolate paint from empty dynamic lists: their natural flex sizing is not the subject here.
        for (String property : List.of("background-image", "background-color", "background-repeat",
                "border-radius", "box-shadow", "border-top-width", "border-right-width",
                "border-bottom-width", "border-left-width", "border-top-color", "border-right-color",
                "border-bottom-color", "border-left-color", "border-top-style", "border-right-style",
                "border-bottom-style", "border-left-style")) {
            String value = source.getComputedStyle().get(property);
            if (value != null) element.setInlineStyleProperty(property, value);
        }
        element.setInlineStyleProperty("width", width + "px");
        element.setInlineStyleProperty("height", height + "px");
        element.setInlineStyleProperty("box-sizing", "border-box");
        document.body.appendChild(element);
        return new Rect(element);
    }

    private void assertCornerCoverage(Rect rect, String label) {
        vertices.clear();
        rect.drawBody(new PoseStack());
        Graph.endBatch();
        float x = (float) rect.getBodyRectPosition().x;
        float y = (float) rect.getBodyRectPosition().y;
        float w = (float) rect.getBodyRectSize().width();
        float h = (float) rect.getBodyRectSize().height();
        assertTrue(w > 0 && h > 0, label);
        assertFalse(vertices.isEmpty(), "real Rect.drawBody must emit geometry: " + label);
        assertEquals(0, vertices.size() % 3, "triangle stream: " + label);
        assertTrue(covers(x + w / 2, y + h / 2), "centre must be painted: " + label);
        for (float[] point : List.of(new float[]{x + .25f, y + .25f},
                new float[]{x + w - .25f, y + .25f}, new float[]{x + .25f, y + h - .25f},
                new float[]{x + w - .25f, y + h - .25f})) {
            assertFalse(covers(point[0], point[1]), "square background corner: " + label);
        }
        vertices.clear();
        rect.drawBorder(new PoseStack());
        Graph.endBatch();
        x = (float) (rect.position.x + rect.box.getMarginLeft());
        y = (float) (rect.position.y + rect.box.getMarginTop());
        w = (float) rect.getElementSize().width();
        h = (float) rect.getElementSize().height();
        for (float[] point : List.of(new float[]{x + .25f, y + .25f},
                new float[]{x + w - .25f, y + .25f}, new float[]{x + .25f, y + h - .25f},
                new float[]{x + w - .25f, y + h - .25f})) {
            assertFalse(covers(point[0], point[1]), "square border corner: " + label);
        }
    }

    private boolean covers(float x, float y) {
        for (int i = 0; i + 2 < vertices.size(); i += 3) {
            Vertex a = vertices.get(i), b = vertices.get(i + 1), c = vertices.get(i + 2);
            if (a.alpha == 0 && b.alpha == 0 && c.alpha == 0) continue;
            if (Math.abs(cross(a, b, c.x, c.y)) < .0001f) continue;
            float ab = cross(a, b, x, y), bc = cross(b, c, x, y), ca = cross(c, a, x, y);
            if ((ab >= 0 && bc >= 0 && ca >= 0) || (ab <= 0 && bc <= 0 && ca <= 0)) return true;
        }
        return false;
    }

    private static float cross(Vertex a, Vertex b, float x, float y) {
        return (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x);
    }

    @Test
    void actualAuiBodyAndBorderTrianglesLeaveAllFourRoundedCornersEmptyWithoutStencil() throws Exception {
        for (int width : List.of(360, 1000)) {
            Document chat = ScreenThemeDomTest.page("chat", width);
            for (String selector : List.of(".bar", ".close", ".composer", ".send", ".portrait")) {
                Element element = chat.body.querySelector(selector);
                assertNotNull(element, selector);
                assertCornerCoverage(sample(element, selector.equals(".send") ? 24 : 160,
                        selector.equals(".send") ? 24 : 60), width + selector);
            }
            for (String screen : SCREENS) {
                Document document = ScreenThemeDomTest.page(screen, width);
                addRows(document);
                Element element = document.body.querySelector(".panel");
                assertNotNull(element, screen);
                assertCornerCoverage(sample(element, 160, 60), width + "/" + screen + "/panel");
            }
        }
    }

    @Test
    void toolGroupPaintsOnlyOneRoundedSurfaceWhenCollapsedOrExpanded() throws Exception {
        for (int width : List.of(320, 854)) {
            Document document = ScreenThemeDomTest.page("chat", width);
            AisysChatUi.renderEntries(document, List.of(
                    new com.minesystem.chat.TranscriptPlan.Tool("lookup A", "full output A", 50L),
                    new com.minesystem.chat.TranscriptPlan.Tool("lookup B", "full output B", 60L)), null);
            Element group = document.body.querySelector(".tool-group");
            assertNotNull(group);
            for (int state = 0; state < 3; state++) {
                if (state > 0) group.querySelector(".tool-group-head").click();
                if (state == 1) group.querySelector(".tool-head").click();
                assertCornerCoverage(sample(group, 160, state == 1 ? 120 : 24), "tool group " + state);
                // A rounded outer box cannot hide a separately painted square child without stencil.
                for (String selector : List.of(".tool-group-head", ".tool-group-body",
                        ".tool-group-item", ".tool-head", ".tool-body")) {
                    for (Element child : group.querySelectorAll(selector)) {
                        vertices.clear();
                        sample(child, 160, 24).drawBody(new PoseStack());
                        Graph.endBatch();
                        assertFalse(vertices.stream().anyMatch(v -> v.alpha > 0),
                                "child paints outside the rounded parent: " + selector + " state=" + state);
                    }
                }
            }
        }
    }

    @Test
    void oldRepeatedGradientReproducesSquareCornersOnTheNoStencilBackend() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 360);
        Rect rect = sample(document.getElementById("send"), 24, 24);
        rect.element.setInlineStyleProperty("background-image", "linear-gradient(135deg, #F1BD58, #D9A441)");
        rect.element.setInlineStyleProperty("background-repeat", "repeat");
        rect = new Rect(rect.element);
        vertices.clear();
        rect.drawBody(new PoseStack());
        Graph.endBatch();
        assertTrue(covers((float) rect.getBodyRectPosition().x + .25f,
                (float) rect.getBodyRectPosition().y + .25f),
                "negative control must reproduce the old square fill, not silently skip drawing");
    }
}
