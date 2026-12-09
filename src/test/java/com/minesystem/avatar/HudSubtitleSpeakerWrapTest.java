package com.minesystem.avatar;

import com.minesystem.client.ui.AuiDom;
import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.style.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Field report 0.15.169 (screenshot 2026-11-16_22.18.10.png): after addressing {@code @观测者 ...}
 * from vanilla {@code ChatScreen} in read-aloud mode, the gold speaker name {@code "观测者"} above the
 * subtitle wrapped into two lines ({@code "观测"} / {@code "者"}), with {@code "者"} colliding downward
 * onto {@code "天是真的要黑了，这跟谁催谁没关系。"}.
 */
class HudSubtitleSpeakerWrapTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final String SCREENSHOT_SINGLE_CLIP = "天是真的要黑了，这跟谁催谁没关系。";
    private static final String MULTI_CLIP_FIRST = "先把木头砍好，然后把工作台做出来，";
    private static final String MULTI_CLIP_SECOND = "再去做木镐，最后下矿洞挖铁，";
    private static final String MULTI_CLIP_THIRD = "回来的时候记得带上火把。";

    @BeforeEach
    void setup() {
        Size.clearViewportOverride();
        HudAvatar.testCoveredOverride = false;
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);
        Element.register("canvas", (d, t) -> new com.sighs.apricityui.element.Canvas(d));
        Element.register("svg", (d, t) -> new com.sighs.apricityui.element.Svg(d));
    }

    @AfterEach
    void cleanup() {
        HudAvatar.testCoveredOverride = null;
        AisysConfig.SPEC.setConfig(null);
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void speakerNameNeverWrapsOrOverlapsSubtitleTextInSingleOrMultiClipReplies() throws Exception {
        Document d = overlay(1280, 720, "subtitle-speaker-wrap");
        try (var context = Document.withContext(d)) {
            HudAvatar hud = new HudAvatar();
            attachDocument(hud, d);
            HudSentenceTimeline timeline = timelineOf(hud);

            // Baseline 1-glyph height for single-line comparison.
            hud.testSpeakerOverride = "观";
            HudAvatar.testCoveredOverride = false;
            showSingleClip(timeline, 1L, SCREENSHOT_SINGLE_CLIP);
            invokeRenderSubtitle(hud);
            commit(d);
            Element nameEl = AuiDom.byId(d, "hudSubtitleName");
            Element countEl = AuiDom.byId(d, "hudSubtitleCount");
            Element wordsEl = AuiDom.byId(d, "hudSubtitleText");
            double oneGlyphHeight = nameEl.getBoundingClientRect().height;
            double nameFont = Text.of(nameEl).fontSize;
            assertTrue(oneGlyphHeight > 0.0 && oneGlyphHeight < 1.8 * nameFont,
                    "1-glyph baseline height must be a single line: " + oneGlyphHeight + " (font=" + nameFont + ")");

            String longPool = "观测者观测者观测者";
            List<String> speakers = List.of(
                    "观测者",
                    longPool.substring(0, 2),
                    longPool.substring(0, 3),
                    longPool.substring(0, 4),
                    longPool.substring(0, 5),
                    longPool.substring(0, 6),
                    longPool.substring(0, 7),
                    longPool.substring(0, 8)
            );

            long replySeq = 10L;
            for (String speaker : speakers) {
                hud.testSpeakerOverride = speaker;

                // 1) Single-clip reply initiated while covered by vanilla ChatScreen, then uncovered.
                long singleId = replySeq++;
                HudAvatar.testCoveredOverride = true;
                showSingleClip(timeline, singleId, SCREENSHOT_SINGLE_CLIP);
                invokeRenderSubtitle(hud);
                assertEquals("none", AuiDom.byId(d, "hudSubtitle").getInlineStylePropertyValue("display"),
                        "subtitle stays hidden while ChatScreen covers the HUD");

                HudAvatar.testCoveredOverride = false;
                invokeRenderSubtitle(hud);
                commit(d);
                assertEquals("none", countEl.getInlineStylePropertyValue("display"),
                        "single-clip subtitle hides #hudSubtitleCount");
                assertSingleLineNonOverlappingName(speaker, "single-clip", nameEl, wordsEl, oneGlyphHeight);

                // 2) Multi-clip reply ("1 / 3") initiated while covered by ChatScreen, then uncovered.
                long multiId = replySeq++;
                HudAvatar.testCoveredOverride = true;
                showMultiClipFirstOfThree(timeline, multiId);
                invokeRenderSubtitle(hud);
                assertEquals("none", AuiDom.byId(d, "hudSubtitle").getInlineStylePropertyValue("display"));

                HudAvatar.testCoveredOverride = false;
                invokeRenderSubtitle(hud);
                commit(d);
                assertEquals("block", countEl.getInlineStylePropertyValue("display"),
                        "multi-clip subtitle shows #hudSubtitleCount");
                assertEquals("1 / 3", countEl.getTextContent(),
                        "multi-clip subtitle renders '1 / 3'");
                assertSingleLineNonOverlappingName(speaker, "multi-clip (1 / 3)", nameEl, wordsEl, oneGlyphHeight);
                Element.DOMRect nameRect = nameEl.getBoundingClientRect();
                Element.DOMRect countRect = countEl.getBoundingClientRect();
                assertTrue(nameRect.left + nameRect.width <= countRect.left + 0.5,
                        "speaker='" + speaker + "': #hudSubtitleName (" + (nameRect.left + nameRect.width)
                                + ") must not overlap #hudSubtitleCount (" + countRect.left + ")");
            }
        } finally {
            d.disposeLifecycle();
        }
    }

    private static void assertSingleLineNonOverlappingName(String speaker, String mode,
                                                           Element nameEl, Element wordsEl,
                                                           double oneGlyphHeight) {
        String context = "speaker='" + speaker + "' [" + mode + "]";
        Text nameText = Text.of(nameEl);
        double font = nameText.fontSize;
        assertTrue(font > 0.0, context + ": resolved fontSize > 0");

        Element.DOMRect nameRect = nameEl.getBoundingClientRect();
        Element.DOMRect wordsRect = wordsEl.getBoundingClientRect();
        assertTrue(nameRect.width > 0.0 && nameRect.height > 0.0, context + ": #hudSubtitleName has a positive box");
        assertTrue(wordsRect.width > 0.0 && wordsRect.height > 0.0, context + ": #hudSubtitleText has a positive box");
        assertTrue(nameRect.height < 1.8 * font,
                context + ": #hudSubtitleName height (" + nameRect.height + ") must be single-line (< " + (1.8 * font) + ")");
        assertEquals(oneGlyphHeight, nameRect.height, 0.5,
                context + ": #hudSubtitleName height (" + nameRect.height + ") must match 1-glyph height (" + oneGlyphHeight + ")");
        assertTrue(nameRect.top + nameRect.height <= wordsRect.top + 0.5,
                context + ": #hudSubtitleName bottom (" + (nameRect.top + nameRect.height)
                        + ") must never overlap #hudSubtitleText top (" + wordsRect.top + ")");

        var wrapped = Text.wrap(nameEl, nameText);
        assertEquals(List.of(speaker), wrapped.lines(),
                context + ": AUI Text.wrap must keep the speaker name on a single line (rect="
                        + nameRect.width + "x" + nameRect.height + ")");
        double innerWidth = Box.of(nameEl).innerSize().width();
        double lineMeasure = Text.measureLine(nameText, speaker);
        assertTrue(lineMeasure <= innerWidth + 0.5,
                context + ": measured glyph+spacing run (" + lineMeasure
                        + ") must fit inside #hudSubtitleName inner width (" + innerWidth + ")");

        Map<String, String> computed = nameEl.getComputedStyle();
        String whiteSpace = nameEl.getInlineStylePropertyValue("white-space");
        if (whiteSpace == null || whiteSpace.isBlank()) {
            whiteSpace = computed == null ? null : computed.get("white-space");
        }
        assertEquals("nowrap", whiteSpace, context + ": #hudSubtitleName must enforce white-space: nowrap");

        String flex = nameEl.getInlineStylePropertyValue("flex");
        String flexShrink = nameEl.getInlineStylePropertyValue("flex-shrink");
        if ((flexShrink == null || flexShrink.isBlank()) && computed != null) {
            flexShrink = computed.get("flex-shrink");
        }
        boolean nonShrinking = "0".equals(flexShrink) || "0.0".equals(flexShrink)
                || (flex != null && flex.startsWith("0 "));
        assertTrue(nonShrinking, context + ": #hudSubtitleName must not shrink in .sub-head (flex="
                + flex + ", flex-shrink=" + flexShrink + ")");
    }

    private static void showSingleClip(HudSentenceTimeline timeline, long replyId, String clip) {
        timeline.begin(replyId, true);
        timeline.append(clip, 0L, 8, 1600L);
        timeline.end(1L, 8, 1600L);
        timeline.speechSentence(clip);
    }

    private static void showMultiClipFirstOfThree(HudSentenceTimeline timeline, long replyId) {
        String full = MULTI_CLIP_FIRST + MULTI_CLIP_SECOND + MULTI_CLIP_THIRD;
        timeline.begin(replyId, true);
        timeline.append(full, 0L, 8, 1600L);
        timeline.end(1L, 8, 1600L);
        timeline.speechSentence(MULTI_CLIP_FIRST);
    }

    private static void attachDocument(HudAvatar hud, Document d) throws Exception {
        Field field = HudAvatar.class.getDeclaredField("document");
        field.setAccessible(true);
        field.set(hud, d);
    }

    private static HudSentenceTimeline timelineOf(HudAvatar hud) throws Exception {
        Field field = HudAvatar.class.getDeclaredField("sentenceTimeline");
        field.setAccessible(true);
        return (HudSentenceTimeline) field.get(hud);
    }

    private static void invokeRenderSubtitle(HudAvatar hud) throws Exception {
        Method method = HudAvatar.class.getDeclaredMethod("renderSubtitle");
        method.setAccessible(true);
        method.invoke(hud);
    }

    private static void commit(Document d) {
        AuiDom.touch(d.body);
        d.flushPendingStyleUpdates();
        d.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(d);
    }

    private static Document overlay(int width, int height, String suffix) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        String path = "test/hud169-" + suffix + ".html";
        String html = Files.readString(ASSETS.resolve("overlays/avatar.html"));
        HTML.putTemple(path, html);
        Document d = new Document(path, false);
        try (var context = Document.withContext(d)) {
            d.applyViewport(false);
            var parsed = HTML.create(d, path);
            d.documentElement = parsed.documentElement();
            d.head = parsed.head();
            d.body = parsed.body();
            d.body.setInlineStyleProperty("width", width + "px");
            d.body.setInlineStyleProperty("height", height + "px");
            String css = Files.readString(ASSETS.resolve("aisys/tokens.css"))
                    + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
            CSS.readCSS(css, d.CSSCache, "test://hud169-wrap.css", new Size(width, height));
            d.rebuildSelectorIndex();
            d.documentElement.invalidateStyle();
            d.body.invalidateStyle();
        }
        return d;
    }
}
