package com.minesystem.client.ui;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The chat page has to work at every viewport an AUI page is actually given.
 *
 * <p>Since 0.15.63 the companion fixes page zoom to a physical scale of two.
 * The follow-global examples below explain the original regression; this test
 * retains that broad layout coverage and adds fixed-two desktop viewports.
 *
 * <p>In {@code mode=gui} the layout viewport is {@code screenSize / min(guiScale, 5)},
 * so it is a function of the display and the scale, not a fixed width that happens to
 * shrink on small monitors. Measured for the screens this is likely to run on:
 *
 * <pre>
 * 2560x1440 desktop (the common case)   -> 512x288
 * 1920x1080                             -> 480x270
 * 3840x2160                             -> 768x432
 * 1280x720, or a small window           -> 427x240
 * phone landscape 2400x1080             -> 600x270
 * phone portrait 1080x2400              -> 360x800
 * </pre>
 *
 * <p>Two things follow, and both are counter-intuitive enough to be worth stating. A
 * higher-resolution desktop can give a NARROWER viewport than a lower-resolution one
 * (2560x1440 lands at 512 while 1920x1080 lands at 480), and a phone in landscape is
 * wider than either. So "narrow" here is not a small-screen property - it is what the
 * mainstream desktop default looks like.
 *
 * <p>That is what broke: a {@code @media (max-width: 520px)} rule hid the portrait, and
 * 512 - just under the threshold - is what a 2560x1440 fullscreen client produces. The
 * companion's face disappeared on the most ordinary setup, and the rule read as harmless
 * because 512 sounds narrow without the context that in this mode it is the default.
 *
 * <p>These tests therefore pin the principle rather than a case: functional UI is never
 * hidden at any scale, and the layout holds across the whole range. The CSS is read from
 * the shipped files, so a rule added to the page is covered without restating it here.
 */
class UIScaleRangeTest {

    /** [width, height] of the layout viewport, from the auto floor to a large desktop. */
    private static final int[][] VIEWPORTS = {
            {320, 240},    // the auto-scale floor: 320x240 is MC's minimum target
            {360, 800},    // phone portrait
            {384, 216},    // 1920x1080 at scale 5
            {427, 240},    // 1280x720, and any 854x480 window
            {480, 270},    // 1920x1080 at auto
            {512, 288},    // 2560x1440 at auto - the case that was broken
            {600, 270},    // phone landscape 2400x1080
            {640, 360},    // previous fixed-three coverage retained
            {853, 480},    // previous fixed-three coverage retained
            {768, 432},    // 4K at the document cap
            {960, 540},    // 1920x1080 at fixed two
            {1280, 720},   // 2560x1440 at fixed two
            {1920, 1080},
    };

    private static final String[] SHIPPED_CSS = {
            "assets/apricityui/apricity/aisys/tokens.css",
            "assets/apricityui/apricity/aisys/ui.css",
            "assets/apricityui/apricity/aisys/amber.css",
    };
    private static final String CHAT_PAGE = "assets/apricityui/apricity/screens/chat.html";

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
    }

    @Test
    void noRuleHidesThePortrait() throws Exception {
        // The portrait is the companion's face, so nothing may take it off the page.
        // (.portrait-figure and .portrait-empty may yield once art is present - that is
        // the placeholder stepping aside, not a hide.)
        Matcher portrait = Pattern.compile(
                "\\.portrait\\s*(,[^{}]*)?\\{[^{}]*display\\s*:\\s*none",
                Pattern.CASE_INSENSITIVE).matcher(shippedCss());
        assertTrue(!portrait.find(), "the portrait must never be display:none");
    }

    @Test
    void noBreakpointHidesFunctionalUI() throws Exception {
        // The defect itself: a @media rule removed a functional container, and the width
        // it tripped at was a shipped default rather than an edge case. Breakpoints may
        // tighten spacing; they may not remove anything the player needs.
        List<String> blocks = mediaBlocks(shippedCss());
        assertTrue(!blocks.isEmpty(),
                "precondition: the page is expected to have breakpoints at all");
        for (String block : blocks) {
            for (String selector : new String[]{
                    ".portrait", ".main", ".messages", ".composer", ".composer-bar", ".msg"}) {
                Matcher hidden = Pattern.compile(Pattern.quote(selector)
                                + "(?![\\w-])[^{}]*\\{[^{}]*display\\s*:\\s*none",
                        Pattern.CASE_INSENSITIVE).matcher(block);
                assertTrue(!hidden.find(),
                        "a breakpoint hides " + selector + ", needed at every scale:"
                                + System.lineSeparator() + block.trim());
            }
        }
    }

    @Test
    void theLayoutHoldsAcrossTheWholeRange() {
        StringBuilder report = new StringBuilder();
        for (int[] viewport : VIEWPORTS) {
            int width = viewport[0];
            int height = viewport[1];
            Document document = chatDocument(width, height);

            Element body = byClass(document, "body");
            Element main = byClass(document, "main");
            Element portrait = byClass(document, "portrait");
            assertTrue(body != null && main != null && portrait != null,
                    "the chat page must contain .body, .main and .portrait");

            double bodyWidth = Size.of(body).width();
            double mainWidth = Size.of(main).width();
            double portraitWidth = Size.of(portrait).width();
            report.append(String.format("%n  %4dx%-5d body=%-6.0f main=%-6.0f portrait=%.0f",
                    width, height, bodyWidth, mainWidth, portraitWidth));

            // Both columns present at every scale. This is the assertion that catches 512.
            assertTrue(portraitWidth > 0, "portrait collapsed at " + width + "x" + height);
            assertTrue(mainWidth > 0, "conversation collapsed at " + width + "x" + height);

            // Inside the viewport: the two columns and their gap may not exceed the body.
            assertTrue(mainWidth + portraitWidth <= bodyWidth + 1,
                    String.format("columns overflow the body at %dx%d: %.1f + %.1f > %.1f",
                            width, height, mainWidth, portraitWidth, bodyWidth));

            // And the conversation keeps enough room to actually be read.
            assertTrue(mainWidth >= 150,
                    String.format("conversation too narrow to use at %dx%d: %.1f",
                            width, height, mainWidth));

            // The crowded row: its children plus gaps must fit the bar, or the dropdowns
            // and send button run off the edge. .mini is min-width:0 precisely so they can
            // give up room, and this is what proves they do.
            Element bar = byClass(document, "composer-bar");
            assertTrue(bar != null, "the composer bar must be present");
            double barWidth = Size.of(bar).width();
            double needed = 0;
            int visible = 0;
            for (Element child : bar.getChildren()) {
                double childWidth = Size.of(child).width();
                if (childWidth > 0) {
                    needed += childWidth;
                    visible++;
                }
            }
            needed += Math.max(0, visible - 1) * 6;   // the row's gap
            assertTrue(needed <= barWidth + 1,
                    String.format("composer row overflows at %dx%d: %.1f > %.1f",
                            width, height, needed, barWidth));
        }
        System.out.println("[minesystem] chat layout across scales:" + report);
    }

    // ---- harness -----------------------------------------------------------

    /** The shipped stylesheets plus the page's own style block, in load order. */
    private static String shippedCss() throws Exception {
        StringBuilder css = new StringBuilder();
        for (String path : SHIPPED_CSS) css.append(resource(path)).append('\n');
        css.append(styleBlock(resource(CHAT_PAGE)));
        return css.toString();
    }

    private static String resource(String path) throws Exception {
        try (InputStream in = UIScaleRangeTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing shipped resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String styleBlock(String html) {
        Matcher m = Pattern.compile("<style[^>]*>(.*?)</style>", Pattern.DOTALL).matcher(html);
        return m.find() ? m.group(1) : "";
    }

    /** The body of every {@code @media} block, brace-matched so nesting cannot fool it. */
    private static List<String> mediaBlocks(String css) {
        List<String> blocks = new ArrayList<>();
        Matcher start = Pattern.compile("@media[^{]*\\{").matcher(css);
        while (start.find()) {
            int depth = 1;
            int i = start.end();
            while (i < css.length() && depth > 0) {
                char c = css.charAt(i);
                if (c == '{') depth++;
                else if (c == '}') depth--;
                i++;
            }
            blocks.add(css.substring(start.end(), Math.max(start.end(), i - 1)));
        }
        return blocks;
    }

    /** The real page structure, with the real stylesheet, at one viewport. */
    private static Document chatDocument(int width, int height) {
        Document document = new Document("test://chat-scale", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        try {
            Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
            CSS.readCSS(shippedCss(), cache, "test://chat-scale.css");
            document.CSSCache.putAll(cache);
            document.rebuildSelectorIndex();
        } catch (Exception e) {
            throw new IllegalStateException("cannot load the shipped CSS", e);
        }

        Element app = div(document, "app");
        Element body = div(document, "body");
        Element main = div(document, "main");
        Element messages = div(document, "messages");
        Element portrait = div(document, "portrait");
        document.body.appendChild(app);
        app.appendChild(body);
        body.appendChild(main);
        main.appendChild(messages);
        body.appendChild(portrait);

        // The composer, because its bar is the most crowded row on the page: a ring, two
        // dropdowns, a spacer and the send button. It is the row most likely to overflow
        // first when the viewport narrows.
        Element composer = div(document, "composer");
        Element bar = div(document, "composer-bar");
        main.appendChild(composer);
        composer.appendChild(bar);
        bar.appendChild(new Element(document, "canvas"));
        for (int i = 0; i < 2; i++) {
            Element select = new Element(document, "select");
            select.setAttribute("class", "mini aisys-select");
            bar.appendChild(select);
        }
        bar.appendChild(new Element(document, "span"));
        bar.appendChild(new Element(document, "button"));

        Size.setViewportOverride(width, height);
        return document;
    }

    private static Element div(Document document, String classes) {
        Element element = new Element(document, "div");
        element.setAttribute("class", classes);
        return element;
    }

    private static Element byClass(Document document, String className) {
        return find(document.body, className);
    }

    private static Element find(Element element, String className) {
        if (element == null) return null;
        String classes = element.getAttribute("class");
        if (classes != null) {
            for (String part : classes.split("\\s+")) {
                if (part.equals(className)) return element;
            }
        }
        for (Element child : element.getChildren()) {
            Element hit = find(child, className);
            if (hit != null) return hit;
        }
        return null;
    }
}
