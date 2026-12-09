package com.minesystem.avatar;

import com.minesystem.client.ui.AuiDom;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression test for 0.15.173:
 * While DevTools (or another 16px persistent Document) is open ahead of overlays/avatar.html
 * and inspects #hudPin outside avatar.html's Document context, #hudPin's RenderElement/Box cache
 * can be populated with 16px-root-font / raw-window dimensions (~821px instead of ~353px).
 * On the next 250ms keepHeld() check or holdPinHeight() pass, HudAvatar must not trust the
 * poisoned foreign-context measurement and must not shrink pickupScale down to 1.0 or ratchet
 * pinHeldHeight to 600+px.
 */
class HudDevToolsContextStabilityTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final HudLayoutState.Box SAVED = new HudLayoutState.Box(.8281, .2961, .1688, .3879);

    @BeforeEach
    void setup() {
        HudAvatar.testCoveredOverride = false;
        Size.clearViewportOverride();
        Element.register("canvas", (d, t) -> new com.sighs.apricityui.element.Canvas(d));
        Element.register("svg", (d, t) -> new com.sighs.apricityui.element.Svg(d));
    }

    @AfterEach
    void cleanup() {
        HudAvatar.testCoveredOverride = null;
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void keepHeldIgnoresForeign16pxDevToolsCachePoisoning() throws Exception {
        Document devtools = persistent16pxDoc("devtools-first");
        Document avatar = overlay(1280, 720, "keep-held-devtools");
        try {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", avatar);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "mouseMode", true);

            Element pin;
            double restWidth;
            double restHeight;
            try (var ctx = Document.withContext(avatar)) {
                pin = AuiDom.byId(avatar, "hudPin");
                assertNotNull(pin);
                pin.setAttribute("data-side", "right");
                pin.setInlineStyleProperty("display", "flex");
                HudAvatar.applyPinFoldState(AuiDom.byId(avatar, "pinBody"), false);
                HudAvatar.placePin(avatar, pin, SAVED, "right");
                commit(avatar);

                restWidth = pin.getOffsetWidth();
                restHeight = pin.getOffsetHeight();
                assertTrue(restWidth > 0 && restHeight > 0 && restHeight < 500.0,
                        "Expected 9px rest phone height < 500px, got " + restHeight);

                Method beginPickup = HudAvatar.class.getDeclaredMethod("beginPickup", Document.class, long.class);
                beginPickup.setAccessible(true);
                beginPickup.invoke(hud, avatar, 1_000L);
                Method drawPick = HudAvatar.class.getDeclaredMethod("drawPick", Document.class, Element.class, double.class);
                drawPick.setAccessible(true);
                drawPick.invoke(hud, avatar, pin, 0.5);
                avatar.flushPendingStyleUpdates();
                avatar.commitRenderState();
            }

            double initialScale = getDoubleField(hud, "pickupScale");
            assertTrue(initialScale > 1.0, "Expected initial held pickupScale > 1.0, got " + initialScale);
            String initialTransform = pin.getInlineStylePropertyValue("transform");

            // Simulate DevTools inspecting #hudPin outside avatar's Document context (with devtools.html first in Document.getAll())
            try (var foreignCtx = Document.withContext(devtools)) {
                invalidateSubtree(pin);
                avatar.flushPendingStyleUpdates();
                double poisonedHeight = pin.getOffsetHeight();
                assertTrue(poisonedHeight > restHeight * 1.5,
                        "Precondition: foreign 16px context should inflate #hudPin height (got "
                                + poisonedHeight + " vs rest " + restHeight + ")");
            }

            // Now keepHeld runs on the 250ms tick. Even if DevTools poisoned the cache,
            // keepHeld must re-measure in avatar's 9px context and keep pickupScale > 1.0!
            Method keepHeld = HudAvatar.class.getDeclaredMethod("keepHeld", Document.class, Element.class);
            keepHeld.setAccessible(true);
            try (var ctx = Document.withContext(avatar)) {
                keepHeld.invoke(hud, avatar, pin);
            }

            double afterScale = getDoubleField(hud, "pickupScale");
            assertEquals(initialScale, afterScale, 1e-4,
                    "pickupScale must not jump/shrink to 1.0 when DevTools inspects #hudPin");
            assertEquals(initialTransform, pin.getInlineStylePropertyValue("transform"),
                    "transform must remain stable after foreign-context inspection");
        } finally {
            avatar.disposeLifecycle();
            devtools.disposeLifecycle();
        }
    }

    @Test
    void holdPinHeightCannotRatchetFromForeign16pxCache() throws Exception {
        Document devtools = persistent16pxDoc("devtools-hold");
        Document avatar = overlay(1280, 720, "hold-pin-devtools");
        try {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", avatar);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);

            Element pin;
            double restHeight;
            try (var ctx = Document.withContext(avatar)) {
                pin = AuiDom.byId(avatar, "hudPin");
                assertNotNull(pin);
                pin.setAttribute("data-side", "right");
                pin.setInlineStyleProperty("display", "flex");
                HudAvatar.applyPinFoldState(AuiDom.byId(avatar, "pinBody"), false);
                HudAvatar.placePin(avatar, pin, SAVED, "right");
                commit(avatar);
                restHeight = pin.getOffsetHeight();

                Method holdPinHeight = HudAvatar.class.getDeclaredMethod("holdPinHeight", Document.class);
                holdPinHeight.setAccessible(true);
                // Tick 1 baselines pinHeldWidth, Tick 2 sets pinHoldCandidate, Tick 3 commits pinHeldHeight
                holdPinHeight.invoke(hud, avatar);
                holdPinHeight.invoke(hud, avatar);
                holdPinHeight.invoke(hud, avatar);
            }

            double baselineHeld = getDoubleField(hud, "pinHeldHeight");
            assertTrue(baselineHeld > 0 && baselineHeld < 500.0,
                    "Expected normal pinHeldHeight < 500px, got " + baselineHeld);

            // Simulate foreign 16px DevTools inspection for two ticks
            Method holdPinHeight = HudAvatar.class.getDeclaredMethod("holdPinHeight", Document.class);
            holdPinHeight.setAccessible(true);
            for (int i = 0; i < 2; i++) {
                try (var foreignCtx = Document.withContext(devtools)) {
                    invalidateSubtree(pin);
                    avatar.flushPendingStyleUpdates();
                    pin.getBoundingClientRect();
                }
                try (var ctx = Document.withContext(avatar)) {
                    holdPinHeight.invoke(hud, avatar);
                }
            }

            double afterHeld = getDoubleField(hud, "pinHeldHeight");
            assertEquals(baselineHeld, afterHeld, 1.0,
                    "pinHeldHeight must not ratchet to 600+px from foreign 16px cache");
        } finally {
            avatar.disposeLifecycle();
            devtools.disposeLifecycle();
        }
    }

    @Test
    void entryPointsBindAvatarContextEvenWhen16pxDocIsFirstInDocumentList() throws Exception {
        Document devtools = persistent16pxDoc("devtools-entry");
        Document avatar = overlay(1280, 720, "entry-points-devtools");
        try {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", avatar);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);

            Element pin;
            double restHeight;
            try (var ctx = Document.withContext(avatar)) {
                pin = AuiDom.byId(avatar, "hudPin");
                assertNotNull(pin);
                pin.setAttribute("data-side", "right");
                pin.setInlineStyleProperty("display", "flex");
                HudAvatar.applyPinFoldState(AuiDom.byId(avatar, "pinBody"), false);
                HudAvatar.placePin(avatar, pin, SAVED, "right");
                commit(avatar);
                restHeight = pin.getOffsetHeight();
            }

            // Outside any Document context (Document.getContextDocument() == null):
            // ApricityUI's Size.getRootFontSize(null) would pick devtools (16px) if HudAvatar
            // did not bind avatar's Document.ContextScope.
            assertNull(Document.getContextDocument());
            setField(hud, "mouseMode", true);
            assertTrue(hud.hasMouseTargets());
            hud.composeBoxFraction();

            Method beginPickup = HudAvatar.class.getDeclaredMethod("beginPickup", Document.class, long.class);
            beginPickup.setAccessible(true);
            Method drawPick = HudAvatar.class.getDeclaredMethod("drawPick", Document.class, Element.class, double.class);
            drawPick.setAccessible(true);
            try (var ctx = Document.withContext(avatar)) {
                beginPickup.invoke(hud, avatar, 1_000L);
                drawPick.invoke(hud, avatar, pin, 1.0);
                avatar.flushPendingStyleUpdates();
                avatar.commitRenderState();
            }
            double initialScale = getDoubleField(hud, "pickupScale");
            assertTrue(initialScale > 1.0);

            Method keepHeld = HudAvatar.class.getDeclaredMethod("keepHeld", Document.class, Element.class);
            keepHeld.setAccessible(true);
            for (int cycle = 0; cycle < 4; cycle++) {
                // Foreign inspection between ticks
                try (var foreignCtx = Document.withContext(devtools)) {
                    invalidateSubtree(pin);
                    avatar.flushPendingStyleUpdates();
                    pin.getBoundingClientRect();
                }
                // Next 250ms keepHeld check inside avatar's context
                try (var ctx = Document.withContext(avatar)) {
                    keepHeld.invoke(hud, avatar, pin);
                }
                assertEquals(initialScale, getDoubleField(hud, "pickupScale"), 1e-4,
                        "pickupScale must stay rock-solid across repeated 250ms+ cycles (cycle " + cycle + ")");
                double deckH = HudCommandDeck.DeckMetrics.compute(1280, 720).hD();
                assertEquals(deckH, pin.getOffsetHeight(), 2.0,
                        "pin height must remain at Deck H_D in 9px scale, not 16px");
            }
        } finally {
            avatar.disposeLifecycle();
            devtools.disposeLifecycle();
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private static Document persistent16pxDoc(String suffix) throws Exception {
        String path = "test/devtools-" + suffix + ".html";
        HTML.putTemple(path, "<!DOCTYPE html><html><head><style>html { font-size: 16px; }</style></head><body><div>devtools</div></body></html>");
        Document d = new Document(path, false);
        d.setReloadPersistent(true);
        try (var ctx = Document.withContext(d)) {
            d.applyViewport(false);
            var parsed = HTML.create(d, path);
            d.documentElement = parsed.documentElement();
            d.head = parsed.head();
            d.body = parsed.body();
            CSS.readCSS("html { font-size: 16px; }", d.CSSCache, "test://devtools.css", new Size(640, 360));
            d.rebuildSelectorIndex();
            d.documentElement.invalidateStyle();
            d.body.invalidateStyle();
        }
        return d;
    }

    private static Document overlay(int width, int height, String suffix) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        String path = "test/hud173-" + suffix + ".html";
        HTML.putTemple(path, Files.readString(ASSETS.resolve("overlays/avatar.html")));
        Document d = new Document(path, false);
        try (var context = Document.withContext(d)) {
            d.applyViewport(false);
            var parsed = HTML.create(d, path);
            d.documentElement = parsed.documentElement();
            d.head = parsed.head();
            d.body = parsed.body();
            d.body.setInlineStyleProperty("width", width + "px");
            d.body.setInlineStyleProperty("height", height + "px");
            String html = Files.readString(ASSETS.resolve("overlays/avatar.html"));
            String css = Files.readString(ASSETS.resolve("aisys/tokens.css"))
                    + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
            CSS.readCSS(css, d.CSSCache, "test://hud173.css", new Size(width, height));
            d.rebuildSelectorIndex();
            d.documentElement.invalidateStyle();
            d.body.invalidateStyle();
        }
        return d;
    }

    private static void commit(Document d) {
        AuiDom.touch(d.body);
        d.flushPendingStyleUpdates();
        d.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(d);
    }

    private static void invalidateSubtree(Element el) {
        el.invalidateStyle();
        for (Element child : el.getChildren()) invalidateSubtree(child);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static double getDoubleField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.getDouble(target);
    }
}
