package com.minesystem.client.ui;
import com.sighs.apricityui.layout.LayoutCommit;

import com.minesystem.chat.TranscriptPlan;
import com.google.gson.JsonObject;
import com.sighs.apricityui.element.Svg;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Guards zoomed chat screens (e.g. 2560x1440 guiScale=3 at zoom=0.833333) when streaming
 * {@code speak} updates mutate the transcript without an outer {@code Document.withContext}
 * while 20 Hz {@code Document.tickFrame} invalidates ancestor layout caches.
 */
class ChatSpeakZoomedStabilityDomTest {

    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final double PORTRAIT_ASPECT = 720.0 / 1142.0;

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @SuppressWarnings("unchecked")
    private static Map<Document, Double> aspects() throws Exception {
        var field = AisysPortraitStage.class.getDeclaredField("ASPECT");
        field.setAccessible(true);
        return (Map<Document, Double>) field.get(null);
    }

    private static void resolveAllStyles(Element el) {
        if (el == null) return;
        el.getComputedStyle();
        for (Element child : el.getChildren()) resolveAllStyles(child);
    }

    private static Document zoomedChatDocument(int guiWidth, int guiHeight, double zoom) throws Exception {
        Element.register(Svg.TAG_NAME, (document, tag) -> new Svg(document));
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(guiWidth));
        System.setProperty("aui.test.viewport.height", Integer.toString(guiHeight));

        String html = Files.readString(ASSETS.resolve("screens/chat.html"));
        String path = "test/zoomed-chat-" + guiWidth + "x" + guiHeight + "-" + zoom + ".html";
        HTML.putTemple(path, html);
        Document document = new Document(path, false);
        document.applyViewport(false);
        if (Math.abs(zoom - 1.0) > 1e-6) {
            document.setViewportZoom(zoom);
            document.applyViewport(false);
        }
        assertEquals((int) Math.round(guiWidth / zoom), document.getViewport().layoutWidth(),
                "zoomed document layoutWidth must diverge from unzoomed GUI width");
        assertEquals((int) Math.round(guiHeight / zoom), document.getViewport().layoutHeight(),
                "zoomed document layoutHeight must diverge from unzoomed GUI height");
        HTML.DocumentRoot parsed;
        try (var ignored = Document.withContext(document)) {
            parsed = HTML.create(document, path);
        }
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();

        StringBuilder linkCss = new StringBuilder();
        Matcher links = Pattern.compile("href=\"/aisys/([^\"]+)\"").matcher(html);
        while (links.find()) {
            linkCss.append(Files.readString(ASSETS.resolve("aisys/" + links.group(1)))
                    .replace("@import \"tokens.css\";", Files.readString(ASSETS.resolve("aisys/tokens.css"))));
        }
        String styleCss = "";
        int inlineStart = html.indexOf("<style>");
        int inlineEnd = html.indexOf("</style>");
        if (inlineStart >= 0 && inlineEnd > inlineStart) {
            styleCss = html.substring(inlineStart + 7, inlineEnd);
        }
        String uaCss = "body { width: 100%; height: 100%; } img, texture { overflow: hidden; }\n";
        CSS.readCSS(uaCss + styleCss + "\n" + linkCss, document.CSSCache, "test://zoomed-chat.css",
                new Size(document.getViewport().layoutWidth(), document.getViewport().layoutHeight()));
        document.rebuildSelectorIndex();

        try (var ignored = Document.withContext(document)) {
            resolveAllStyles(document.documentElement);
            AisysPageTheme.install(document);
            resolveAllStyles(document.documentElement);
        }
        return document;
    }

    private static void mountPortraitAndHistory(Document doc) throws Exception {
        try (var ignored = Document.withContext(doc)) {
            Element footer = doc.getElementById("portraitName");
            footer.setTextContent("恶魔");
            footer.setInlineStyleProperty("display", "block");
            AuiDom.touch(footer);
            Element portrait = doc.getElementById("portrait");
            Element layers = AuiDom.create(doc, "div", "portrait-layers");
            layers.setAttribute("id", "portraitLayers");
            portrait.appendChild(layers);
            AuiDom.inserted(layers);
            for (String expr : new String[]{"idle", "serious", "flustered"}) {
                Element layer = AuiDom.create(doc, "div", "portrait-layer");
                layer.setAttribute("id", "portraitLayer_" + expr);
                Element tex = AuiDom.create(doc, "texture", "portrait-art");
                tex.setAttribute("src", "apricityui:dynamic/test/" + expr);
                tex.setAttribute("blur", "true");
                layer.appendChild(tex);
                layers.appendChild(layer);
                AuiDom.inserted(layer);
            }
            aspects().put(doc, PORTRAIT_ASPECT);
            AisysPortraitStage.play(doc, "idle", 1000L);

            List<JsonObject> history = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                JsonObject user = new JsonObject();
                user.addProperty("role", "user");
                user.addProperty("content", "历史提问 " + i + "：这个生物蛋有什么机制需要注意？");
                history.add(user);
                JsonObject ai = new JsonObject();
                ai.addProperty("role", "assistant");
                ai.addProperty("content", "[e:idle] 历史回复 " + i + "：别在自家旁边摆，计时结束后会在附近刷新高威胁生物，记得拉到空地再试。");
                history.add(ai);
            }
            AisysChatUi.replayHistory(doc, history);
        }
    }

    private static void clientTickFrame(Document doc) {
        try (var ignored = Document.withContext(doc)) {
            doc.commitStyleRecalc();
            doc.tickElements();
            doc.commitStyleRecalc();
            doc.flushMutationObservers();
            doc.commitRenderState();
        }
    }

    private static void auiDrawFrame(Document doc) {
        Document.runWithContext(doc, () -> {
            LayoutCommit.beginInitialCommitFrame(doc);
            boolean styleRecalc = doc.commitPendingStyleRecalcForRender();
            LayoutCommit.advanceInitialCommitForRender(doc);
            boolean motionCommit = false;
            if (styleRecalc) {
                motionCommit = doc.commitRenderStateForMotion();
            } else if (doc.hasPendingRenderState()) {
                doc.commitRenderState();
            }
            boolean motionStepped = doc.stepMotionRender();
            boolean scrollStepped = doc.stepScrollRender();
            if (motionCommit) {
                var styleTransformRoots = doc.drainMotionGeometryRoots();
                var motionLayoutRoots = doc.drainMotionLayoutRoots();
                var motionGeometryRoots = doc.drainMotionGeometryRoots();
                if (styleTransformRoots == null || !motionLayoutRoots.isEmpty()
                        || (motionStepped && motionGeometryRoots.isEmpty())) {
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                } else {
                    if (scrollStepped) LayoutCommit.commitScrollTranslation(doc, doc.getScrollShifts());
                    LayoutCommit.commitTransforms(doc, styleTransformRoots);
                }
                doc.discardScrollShifts();
                doc.commitMotionHitTest();
            } else if (scrollStepped) {
                var motionLayoutRoots = doc.drainMotionLayoutRoots();
                var motionGeometryRoots = doc.drainMotionGeometryRoots();
                if (!motionLayoutRoots.isEmpty() || (motionStepped && motionGeometryRoots.isEmpty())) {
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                    doc.discardScrollShifts();
                } else {
                    LayoutCommit.commitScrollTranslation(doc, doc.getScrollShifts());
                    if (!motionGeometryRoots.isEmpty()) LayoutCommit.commitTransforms(doc, motionGeometryRoots);
                }
                doc.commitMotionHitTest();
            } else if (motionStepped) {
                var motionLayoutRoots = doc.drainMotionLayoutRoots();
                var motionGeometryRoots = doc.drainMotionGeometryRoots();
                if (!motionLayoutRoots.isEmpty() || motionGeometryRoots.isEmpty()) {
                    com.minesystem.client.ui.AuiDom.commitLayout(doc);
                } else {
                    LayoutCommit.commitTransforms(doc, motionGeometryRoots);
                }
                doc.commitMotionHitTest();
            }
        });
    }

    private static double exactBottom(Document doc, Element messages) {
        try (var ignored = Document.withContext(doc)) {
            return Math.max(0.0, messages.scrollHeight - Box.of(messages).innerSize().height());
        }
    }

    @Test
    void streamingSpeakAtNonUnitZoomKeepsPortraitStableAndFollowsToExactBottom() throws Exception {
        Document doc = zoomedChatDocument(853, 480, 0.833333);
        try {
            mountPortraitAndHistory(doc);
            Element portrait = doc.getElementById("portrait");
            Element layers = doc.getElementById("portraitLayers");
            Element messages = doc.getElementById("messages");

            long now = 1000L;
            for (int f = 0; f < 8; f++) {
                now += 17L;
                if (f % 3 == 0) clientTickFrame(doc);
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
            }

            double baselineWidth;
            double baselineHeight;
            String baselineFlex;
            try (var ignored = Document.withContext(doc)) {
                var rect = portrait.getBoundingClientRect();
                baselineWidth = rect.width;
                baselineHeight = rect.height;
                baselineFlex = portrait.getInlineStylePropertyValue("flex");
            }
            assertTrue(baselineHeight > 480.0, "zoom=0.833333 must lay out portrait in zoomed 576px viewport, got " + baselineHeight);

            // Simulate submit + live tool + 2 multi-chunk speak lines WITHOUT an outer Document.withContext,
            // exactly matching AisysChatScreen.render() interleaved with 20 Hz Document.tickFrame().
            AisysChatUi.appendMessage(doc, "user", "这个贪咀兽蛋是什么机制？");
            AisysChatUi.scrollToBottom(doc);
            Element streaming = AisysChatUi.appendThinkingMessage(doc, "ai", "思考中");
            AisysChatUi.LiveToolRow liveTool = new AisysChatUi.LiveToolRow();
            liveTool.update(doc, "翻查魔导百科：Species", true, streaming);

            for (int f = 0; f < 4; f++) {
                now += 17L;
                if (f % 2 == 0) clientTickFrame(doc);
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
                assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "think-" + f);
            }

            AisysPortraitStage.play(doc, "serious", now);
            String line1 = "裂缝和里头透出的蓝色，我没找到资料明写那是破壳前兆，不替它编。但计时是真的：摆下十五分钟以后，它每一 tick 有三十分之一的概率破，到十六分钟强制破。";
            for (int c = 1; c <= 12; c++) {
                now += 17L;
                if (c % 2 == 1) clientTickFrame(doc);
                AisysChatUi.setMessageText(doc, streaming, line1.substring(0, Math.min(line1.length(), c * 8)));
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
                assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "speak1-" + c);
                assertEquals(exactBottom(doc, messages), messages.getTargetScrollTop(), 1.0,
                        "speak line 1 chunk " + c + " must stay pinned to exact bottom");
            }

            // Line break: open second thinking bubble, replace live tool with durable tool group, then stream line 2.
            now += 17L;
            clientTickFrame(doc);
            streaming = AisysChatUi.appendThinkingMessage(doc, "ai", "思考中");
            AisysChatUi.renderEntries(doc, List.of(
                    new TranscriptPlan.Tool("翻查魔导百科：Species", "贪咀兽与蛋计时机制", 920L),
                    new TranscriptPlan.Tool("瞄一眼你眼下的状况", "坐标与血量正常", 65L)
            ), streaming);
            liveTool.clear(doc);
            AisysChatUi.keepScrolledToBottom(doc);
            AisysPortraitStage.tick(doc, now);
            auiDrawFrame(doc);
            assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "line2-break");
            assertEquals(exactBottom(doc, messages), messages.getTargetScrollTop(), 1.0,
                    "tool group + liveTool clear must not disengage bottom-follow");

            String line2 = "那个效果结束的时候，它会在你附近找地方生成，一级最大四十格，优先地表，可刷怪的地方都算，唯一不碰的是村庄。所以现在最该干的事是离这蛋远点。";
            for (int c = 1; c <= 12; c++) {
                now += 17L;
                if (c % 2 == 1) clientTickFrame(doc);
                AisysChatUi.setMessageText(doc, streaming, line2.substring(0, Math.min(line2.length(), c * 8)));
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
                assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "speak2-" + c);
                assertEquals(exactBottom(doc, messages), messages.getTargetScrollTop(), 1.0,
                        "speak line 2 chunk " + c + " must stay pinned to exact bottom");
            }

            // Settle easing frames and verify painted scrollTop reaches the exact bottom too.
            for (int f = 0; f < 40; f++) {
                now += 17L;
                if (f % 3 == 0) clientTickFrame(doc);
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
                assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "settle-" + f);
            }
            double finalBottom = exactBottom(doc, messages);
            assertTrue(finalBottom > 500.0, "transcript must actually overflow");
            assertEquals(finalBottom, messages.getTargetScrollTop(), 1.0, "target must stay at exact bottom");
            assertEquals(finalBottom, messages.getScrollTop(), 2.0, "painted scrollTop must reach exact bottom");
        } finally {
            AisysPortraitStage.uninstall(doc);
            doc.disposeLifecycle();
        }
    }

    @Test
    void manualUpwardScrollIsPreservedWhilePortraitStaysStableDuringZoomedSpeak() throws Exception {
        Document doc = zoomedChatDocument(853, 480, 0.833333);
        try {
            mountPortraitAndHistory(doc);
            Element portrait = doc.getElementById("portrait");
            Element layers = doc.getElementById("portraitLayers");
            Element messages = doc.getElementById("messages");

            long now = 1000L;
            for (int f = 0; f < 8; f++) {
                now += 17L;
                if (f % 3 == 0) clientTickFrame(doc);
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
            }
            double baselineWidth;
            double baselineHeight;
            String baselineFlex;
            try (var ignored = Document.withContext(doc)) {
                var rect = portrait.getBoundingClientRect();
                baselineWidth = rect.width;
                baselineHeight = rect.height;
                baselineFlex = portrait.getInlineStylePropertyValue("flex");
            }

            // Reader scrolls up to read older history.
            double readerOffset = 120.0;
            messages.targetScrollTop = readerOffset;
            messages.scrollTop = readerOffset;
            AisysChatUi.keepScrolledToBottom(doc);

            Element incoming = AisysChatUi.appendThinkingMessage(doc, "ai", "思考中");
            String text = "玩家主动向上翻历史时，新来的主动 speak 不得把视角强行拽回最底部，同时右侧立绘区域依然不能缩放抖动。";
            for (int c = 1; c <= 8; c++) {
                now += 17L;
                if (c % 2 == 1) clientTickFrame(doc);
                AisysChatUi.setMessageText(doc, incoming, text.substring(0, Math.min(text.length(), c * 8)));
                AisysChatUi.keepScrolledToBottom(doc);
                AisysPortraitStage.tick(doc, now);
                auiDrawFrame(doc);
                assertPortraitUnchanged(doc, portrait, layers, baselineWidth, baselineHeight, baselineFlex, "up-" + c);
                assertEquals(readerOffset, messages.getTargetScrollTop(), 0.5,
                        "manual upward scroll must be preserved during unrequested speak");
            }
        } finally {
            AisysPortraitStage.uninstall(doc);
            doc.disposeLifecycle();
        }
    }

    private static void assertPortraitUnchanged(Document doc, Element portrait, Element layers,
                                                double expectedWidth, double expectedHeight,
                                                String expectedFlex, String step) {
        try (var ignored = Document.withContext(doc)) {
            var rect = portrait.getBoundingClientRect();
            assertEquals(expectedWidth, rect.width, 1.0, "portrait width bounced at " + step);
            assertEquals(expectedHeight, rect.height, 1.0, "portrait height bounced at " + step);
            assertEquals(expectedFlex, portrait.getInlineStylePropertyValue("flex"),
                    "portrait flex changed at " + step);
            for (Element layer : layers.getChildren()) {
                if ("none".equalsIgnoreCase(layer.getInlineStylePropertyValue("display"))) continue;
                var box = layer.getBoundingClientRect();
                assertTrue(box.width > 0 && box.height > 0, "visible portrait layer lost size at " + step);
                assertEquals(PORTRAIT_ASPECT, box.width / box.height, 0.01, "portrait aspect drifted at " + step);
            }
        }
    }
}
