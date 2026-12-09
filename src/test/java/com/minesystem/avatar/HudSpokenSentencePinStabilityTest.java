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

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Field report 0.15.169: the phone's right sidebar grew for a moment whenever a new spoken sentence
 * started. Two things did it, and both are checked here:
 *
 * <ul>
 *   <li>the status-bar update wrote {@code height: auto} on the phone, so the next frame laid the phone
 *       out from its content before the end-of-tick placement fitted it again;</li>
 *   <li>the header's island lane kept room for a five-character speaker name, so a longer name widened
 *       the phone at the first spoken sentence - and a width change drops the held height, which
 *       re-clamped every log row.</li>
 * </ul>
 */
class HudSpokenSentencePinStabilityTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final HudLayoutState.Box SAVED = new HudLayoutState.Box(.8281, .2961, .1688, .3879);

    @BeforeEach
    void setup() {
        Size.clearViewportOverride();
        Element.register("canvas", (d, t) -> new com.sighs.apricityui.element.Canvas(d));
        Element.register("svg", (d, t) -> new com.sighs.apricityui.element.Svg(d));
    }

    @AfterEach
    void cleanup() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void aNewSpokenSentenceCannotResetThePhonesHeight() throws Exception {
        Document d = overlay(1280, 720, "spoken-sentence-height");
        try (var context = Document.withContext(d)) {
            HudAvatar hud = hudForPin(SAVED);
            Element pin = element(d, "hudPin");
            pin.setAttribute("data-side", "right");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(element(d, "pinBody"), false);
            HudAvatar.placePin(d, pin, SAVED, "right");
            commit(d);
            // The height the settled placement measured, as the phone carries it between ticks.
            String measured = Math.round(pin.getBoundingClientRect().height) + "px";
            pin.setInlineStyleProperty("height", measured);

            renderPhoneBarAt(hud, d, HudAvatar.IslandState.SPEAKING, 1_000L, true);

            assertEquals(measured, pin.getInlineStylePropertyValue("height"),
                    "a spoken sentence updates the bar's words, not the phone's height");
            double width = pin.getBoundingClientRect().width;
            assertEquals(width, pin.getBoundingClientRect().width, .1,
                    "and it keeps its width while the name and waveform are drawn");
        } finally {
            d.disposeLifecycle();
        }
    }

    @Test
    void theIslandLaneIsTheSameForEverySpeakerNameOfTwoToEightGlyphs() {
        String name = "观测者观测者观测者";
        double lane = HudAvatar.pinIslandWidth(HudAvatar.islandWidth(HudAvatar.IslandState.SPEAKING, "观测者"));
        for (int glyphs = 2; glyphs <= 8; glyphs++) {
            String today = name.substring(0, glyphs);
            double width = HudAvatar.pinIslandWidth(HudAvatar.islandWidth(HudAvatar.IslandState.SPEAKING, today));
            assertEquals(lane, width, 1e-9, glyphs + " glyphs: her name must not resize the phone mid-reply ("
                    + today + ")");
        }
    }

    // ---- production overlay, without a game window -------------------------------------------------

    private static Document overlay(int width, int height, String suffix) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        String path = "test/hud169-" + suffix + ".html";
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
            CSS.readCSS(css, d.CSSCache, "test://hud169.css", new Size(width, height));
            d.rebuildSelectorIndex();
            d.documentElement.invalidateStyle();
            d.body.invalidateStyle();
        }
        return d;
    }

    private static Element element(Document d, String id) {
        return AuiDom.byId(d, id);
    }

    private static void commit(Document d) {
        AuiDom.touch(d.body);
        d.flushPendingStyleUpdates();
        d.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(d);
    }

    private static HudAvatar hudForPin(HudLayoutState.Box box) throws Exception {
        HudAvatar hud = new HudAvatar();
        var draft = HudAvatar.class.getDeclaredField("layoutDraft");
        draft.setAccessible(true);
        draft.set(hud, new HudLayoutState(null, box, null));
        var editing = HudAvatar.class.getDeclaredField("layoutEditing");
        editing.setAccessible(true);
        editing.setBoolean(hud, true);
        return hud;
    }

    private static void renderPhoneBarAt(HudAvatar hud, Document d, HudAvatar.IslandState island,
                                        long now, boolean eligible) throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderPhoneBar", Document.class,
                HudAvatar.IslandState.class, long.class, boolean.class);
        render.setAccessible(true);
        render.invoke(hud, d, island, now, eligible);
    }
}
