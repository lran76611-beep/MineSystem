package com.minesystem.client.ui;

import com.sighs.apricityui.element.Svg;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.style.Text;
import com.minesystem.persona.Persona;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
/** Exercises the shipped theme in AUI, not just in a desktop browser's CSS engine. */
class ScreenThemeDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static String content(String path) throws Exception {
        return Files.readString(ASSETS.resolve(path));
    }

    static Document page(String screen, int width) throws Exception {
        return page(screen, width, 360);
    }

    static Document page(String screen, int width, int height) throws Exception {
        Document document = parsedPage(screen, width, height);
        AisysPageTheme.apply(document, true);
        return document;
    }

    /** Full AUI template normalization, before the production host's compatibility policy. */
    static Document parsedPage(String screen, int width) throws Exception {
        return parsedPage(screen, width, 360);
    }

    static Document parsedPage(String screen, int width, int height) throws Exception {
        Element.register(Svg.TAG_NAME, (document, tag) -> new Svg(document));
        // Other native fixtures may leave a process-wide override; this page owns its requested viewport.
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        String html = content("screens/" + screen + ".html");
        String path = "test/theme-" + screen + "-" + width + "-" + height + ".html";
        HTML.putTemple(path, html);
        Document document = new Document(path, false);
        document.applyViewport(false);
        HTML.DocumentRoot parsed;
        try (var context = Document.withContext(document)) {
            parsed = HTML.create(document, path);
        }
        assertNotNull(parsed, "real AUI page parser");
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();
        document.body.setInlineStyleProperty("width", width + "px");
        document.body.setInlineStyleProperty("height", height + "px");
        reloadCss(document, screen, width, height);
        return document;
    }

    /** Loads the screen's linked and inline stylesheets into CSSCache for the given headless viewport size. */
    static void reloadCss(Document document, String screen, int width, int height) throws Exception {
        String html = content("screens/" + screen + ".html");
        // Do not supply ui.css implicitly: pages such as the shop intentionally omit it.
        String css = "";
        var links = java.util.regex.Pattern.compile("href=\"/aisys/([^\"]+)\"").matcher(html);
        while (links.find()) {
            css += content("aisys/" + links.group(1))
                    .replace("@import \"tokens.css\";", content("aisys/tokens.css"));
        }
        int inlineStart = html.indexOf("<style>");
        int inlineEnd = html.indexOf("</style>");
        if (inlineStart >= 0 && inlineEnd > inlineStart) css += html.substring(inlineStart + 7, inlineEnd);
        document.CSSCache.clear();
        CSS.readCSS(css, document.CSSCache, "test://theme.css", new Size(width, height));
        document.rebuildSelectorIndex();
        document.documentElement.invalidateStyle();
        document.body.invalidateStyle();
    }

    private static double luminance(String hex) {
        hex = hex == null ? "" : hex.trim();
        if (hex.matches("#[0-9a-fA-F]{3}")) {
            hex = "#" + hex.substring(1, 2) + hex.substring(1, 2)
                    + hex.substring(2, 3) + hex.substring(2, 3)
                    + hex.substring(3, 4) + hex.substring(3, 4);
        }
        if (!hex.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("expected #rgb or #rrggbb, got " + hex);
        double[] weights = {0.2126, 0.7152, 0.0722};
        double value = 0;
        for (int i = 0; i < 3; i++) {
            double channel = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            value += weights[i] * (channel <= 0.04045 ? channel / 12.92
                    : Math.pow((channel + 0.055) / 1.055, 2.4));
        }
        return value;
    }

    private static void assertReadableSurface(Element element) {
        String background = element.getComputedStyle().get("background-color");
        String ink = element.getComputedStyle().get("color");
        assertNotNull(background);
        assertNotNull(ink);
        assertTrue(background.matches("#[0-9a-fA-F]{6}"), "resolved flat surface: " + background);
        double a = luminance(ink), b = luminance(background);
        assertTrue((Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05) >= 4.5,
                "small label contrast on " + background);
    }

    /**
     * The reference amber CTA intentionally uses white lettering.  That pair is
     * below the generic 4.5:1 small-text threshold, so this parity assertion
     * records the exact reference styling instead of weakening the shared check.
     */
    private static void assertReferenceAmberConfirm(Element element) {
        var style = element.getComputedStyle();
        assertEquals("#D9A441", normalizedHex(style.get("background-color")),
                "persona confirm keeps the reference amber surface");
        assertEquals("#FFFFFF", normalizedHex(style.get("color")),
                "persona confirm keeps the reference white lettering");
        String opacity = style.get("opacity");
        if (opacity != null && !opacity.isBlank()) {
            assertEquals(1.0, Double.parseDouble(opacity), .0001,
                    "persona confirm remains opaque");
        }
        var rect = element.getBoundingClientRect();
        assertTrue(rect.width > 0 && rect.height > 0, "persona confirm has real native geometry");
        Text text = Text.of(element);
        assertNotNull(text.content);
        assertFalse(text.content.isBlank(), "persona confirm has localized visible text");
        var wrapped = Text.wrap(element, text);
        assertTrue(wrapped.width() <= rect.width + 1,
                "persona confirm text stays inside its button width");
        assertTrue(wrapped.lines().size() * text.lineHeight <= rect.height + 1,
                "persona confirm text stays inside its button height");
    }

    private static String normalizedHex(String color) {
        String hex = color == null ? "" : color.trim().toUpperCase(java.util.Locale.ROOT);
        if (hex.matches("#[0-9A-F]{3}")) {
            return "#" + hex.substring(1, 2) + hex.substring(1, 2)
                    + hex.substring(2, 3) + hex.substring(2, 3)
                    + hex.substring(3, 4) + hex.substring(3, 4);
        }
        assertTrue(hex.matches("#[0-9A-F]{6}"), "reference CTA uses an opaque flat color: " + color);
        return hex;
    }
    private static void assertReadableNightHeader(Element element) {
        String background = element.getComputedStyle().get("background-color").toLowerCase();
        String ink = element.getComputedStyle().get("color").toLowerCase();
        assertEquals("rgba(36,42,60,0.90)", background.replace(" ", ""));
        assertEquals("#eceef6", ink);
        double a = luminance("#242a3c");
        double b = luminance(ink);
        double ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
        assertTrue(ratio >= 4.5, "NIGHT header contrast: " + ratio);
    }

    @Test
    void requestedPageViewportDoesNotInheritAnotherFixturesOverride() throws Exception {
        Size.setViewportOverride(512, 288);
        Document document = page("personas", 1280, 720);
        try {
            assertEquals(1280, document.getViewportSize().width());
            assertEquals(720, document.getViewportSize().height());
        } finally {
            document.disposeLifecycle();
            Size.clearViewportOverride();
        }
    }


    @Test
    void everyScreenUsesSilkHeaderWithoutLoadingOpaqueSkinIntoHud() throws Exception {
        for (String screen : List.of("chat", "cards", "affinity", "story", "goals",
                "quests", "settings", "saves", "personas")) {
            String html = content("screens/" + screen + ".html");
            assertTrue(html.contains("href=\"/aisys/ui.css\""), screen);
            assertFalse(html.contains("const DEMO = true"), screen + " must use native live data");
            Document document = page(screen, 1000);
            try {
                assertNotNull(document.body.querySelector(".bar"), screen + " retains the shared header");
            } finally {
                document.disposeLifecycle();
            }
        }
        String host = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysGuiScreen.java"));
        assertTrue(host.contains("AmberChatBackdrop.render"), "native sky covers management pages without dummy particles");
        String overlay = content("overlays/avatar.html");
        assertTrue(overlay.contains("href=\"/aisys/tokens.css\""));
        assertFalse(overlay.contains("href=\"/aisys/ui.css\""));
        assertTrue(overlay.contains("background: transparent;"));
        assertTrue(overlay.contains("pointer-events: none;"));
        assertFalse(content("aisys/tokens.css").contains("body::before"));
    }

    @Test
    void realCssPreservesControlsAndGivesSmallElementsMotionAtBothGuiScales() throws Exception {
        for (int width : List.of(360, 1000)) {
            Document chat = page("chat", width);
            Element header = chat.body.querySelector(".bar");
            Element send = chat.getElementById("send");
            Element portrait = chat.getElementById("portrait");
            assertNotNull(header);
            assertNotNull(chat.getElementById("input"));
            assertNotNull(chat.getElementById("messages"));
            assertNotNull(portrait);
            assertNotNull(send);
            assertReadableNightHeader(header);
            assertReadableSurface(send);
            assertTrue(header.getComputedStyle().get("animation").contains("aisys-ribbon-arrive"));
            assertTrue(send.getComputedStyle().get("transition").contains("transform"));
            assertTrue(chat.getElementById("portraitFigure").getComputedStyle()
                    .get("animation").contains("aisys-placeholder-breathe"));

            Document cards = page("cards", width, 720);
            assertNotNull(cards.getElementById("search"));
            assertNotNull(cards.getElementById("clearTags"));
            assertNotNull(cards.getElementById("detail"));
            assertEquals(width == 360 ? "column" : "row",
                    cards.body.querySelector(".body").getComputedStyle().get("flex-direction"));
            Element browser = cards.getElementById("tagBrowser");
            assertEquals("none", browser.getComputedStyle().get("max-height"));
            assertEquals("visible", browser.getComputedStyle().get("overflow-y"));
            assertEquals("auto", cards.body.querySelector(".side").getComputedStyle().get("overflow-y"));
            assertEquals("visible", cards.getElementById("cards").getComputedStyle().get("overflow-y"));
            assertEquals("#242a3c", cards.getElementById("detail").getComputedStyle()
                    .get("background-color").toLowerCase());
        }
    }

    @Test
    void personaPickerGetsTheSameHeaderAndKeepsItsCardAndConfirmTargets() throws Exception {
        for (boolean dark : List.of(true, false)) {
            Document persona = page("personas", 360);
            AisysPageTheme.apply(persona, dark);
            AisysPersonaUi.localize(persona);
            Persona observer = new Persona();
            observer.id = "observer";
            observer.codename = "Observer";
            observer.name = "Observer";
            observer.speechExamples = new String[]{"A real public example."};
            AisysPersonaUi.render(persona, List.of(observer), observer.id, "");
            persona.flushPendingStyleUpdates();
            Document.runWithContext(persona, () -> {
                persona.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(persona);
            });
            Element ribbon = persona.body.querySelector(".app > .bar");
            assertNotNull(ribbon);
            assertEquals("head bar", ribbon.getAttribute("class"));
            assertTrue(ribbon.getComputedStyle().get("animation").contains("aisys-ribbon-arrive"));
            assertNotNull(persona.getElementById("cards"));
            assertNotNull(persona.getElementById("confirm"));
            assertNotNull(persona.getElementById("close"));
            assertReferenceAmberConfirm(persona.getElementById("confirm"));
            assertTrue(persona.getElementById("confirm").getComputedStyle().get("transition")
                    .contains("transform"));
            persona.disposeLifecycle();
        }
    }


    @Test
    void personaAndSaveStepsKeepNativePanelsAndActionsAcrossResponsiveWidths() throws Exception {
        for (int width : List.of(1280, 1000, 640, 360)) {
            for (String screen : List.of("personas", "saves")) {
                Document document = page(screen, width, 480);
                document.flushPendingStyleUpdates();
                Document.runWithContext(document, () -> {
                    document.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(document);
                });
                Element view = document.body.querySelector(screen.equals("personas") ? ".persona-view" : ".saves-view");
                assertNotNull(view, screen + " view at " + width);
                assertEquals(width <= 760 ? "column" : "row",
                        view.getComputedStyle().get("flex-direction"), screen + " layout at " + width);
                assertNotNull(document.getElementById("themeToggle"));
                assertNotNull(document.getElementById("close"));
                if (screen.equals("personas")) {
                    assertNotNull(document.getElementById("cards"));
                    assertNotNull(document.getElementById("about"));
                    assertNotNull(document.getElementById("confirm"));
                } else {
                    assertNotNull(document.getElementById("slots"));
                    assertNotNull(document.getElementById("slotName"));
                    assertNotNull(document.getElementById("remove"));
                    assertNotNull(document.getElementById("activate"));
                }
                document.disposeLifecycle();
            }
        }
    }
    @Test
    void libraryAndManagementRowsUseTheSamePaperSurface() throws Exception {
        for (String[] target : List.of(
                new String[]{"goals", "sets", "goal-set"},
                new String[]{"goals", "detail", "node"},
                new String[]{"quests", "quests", "task-card"},
                new String[]{"story", "chapters", "chapter"},
                new String[]{"settings", "sources", "source active selected"},
                new String[]{"settings", "models", "model current"},
                new String[]{"saves", "slots", "slot"})) {
            Document document = page(target[0], 360);
            Element parent = document.getElementById(target[1]);
            assertNotNull(parent, target[0] + "/" + target[1]);
            Element row = new Element(document, "div");
            row.setAttribute("class", target[2]);
            parent.appendChild(row);
            assertEquals("#242a3c", row.getComputedStyle().get("background-color").toLowerCase(),
                    target[0] + "/" + target[2]);
            assertReadableSurface(row);
        }
    }
}
