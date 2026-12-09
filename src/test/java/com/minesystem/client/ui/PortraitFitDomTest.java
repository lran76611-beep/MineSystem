package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** The actual AUI layer, not only the fit calculation, must retain the frame aspect. */
class PortraitFitDomTest {
    @AfterEach void clearViewport() {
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

    private static void settle(Document document) {
        for (int i = 0; i < 6; i++) {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
            AisysPortraitStage.tick(document);
        }
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
    }

    @Test void nativeLayersStayCentredAndStableAcrossViewportShapesAndResize() throws Exception {
        double aspect = 720.0 / 1143.0;
        for (int[] viewport : new int[][]{{480, 360}, {854, 480}, {1280, 720}}) {
            Document document = ScreenThemeDomTest.page("chat", viewport[0], viewport[1]);
            Element portrait = document.getElementById("portrait");
            Element layers = AuiDom.create(document, "div", "portrait-layers");
            layers.setAttribute("id", "portraitLayers");
            Element idle = AuiDom.create(document, "div", "portrait-layer");
            Element expression = AuiDom.create(document, "div", "portrait-layer");
            Document.runWithContext(document, () -> {
                layers.appendChild(idle);
                layers.appendChild(expression);
                portrait.appendChild(layers);
            });
            AuiDom.inserted(layers);
            aspects().put(document, aspect);
            try {
                settle(document);
                assertFit(layers, idle, aspect);
                assertFit(layers, expression, aspect);
                String stableFlex = portrait.getInlineStylePropertyValue("flex");
                String stableWidth = idle.getInlineStylePropertyValue("width");
                settle(document);
                assertEquals(stableFlex, portrait.getInlineStylePropertyValue("flex"), "no frame-width oscillation");
                assertEquals(stableWidth, idle.getInlineStylePropertyValue("width"));

                int height = viewport[1] + 120;
                System.setProperty("aui.test.viewport.height", Integer.toString(height));
                document.body.setInlineStyleProperty("height", height + "px");
                document.applyViewport(false);
                // In AUI 1.3.x, applyViewport rebuilds CSSCache via StyleAsyncHandler, which has no
                // Minecraft ResourceManager in headless tests; re-apply the screen's CSS for the new size.
                ScreenThemeDomTest.reloadCss(document, "chat", viewport[0], height);
                AuiDom.touch(document.body);
                settle(document);
                assertFit(layers, idle, aspect);
                assertFit(layers, expression, aspect);
                AisysPortraitStage.uninstall(document);
                assertFalse(aspects().containsKey(document), "uninstall releases this document's aspect");
            } finally {
                AisysPortraitStage.uninstall(document);
                document.remove();
            }
        }
    }

    @Test void expandingToolGroupAndNestedOutputKeepsPortraitFrameStable() throws Exception {
        double aspect = 720.0 / 1142.0;
        Document document = ScreenThemeDomTest.page("chat", 1280, 720);
        try (var context = Document.withContext(document)) {
            Element portrait = document.getElementById("portrait");
            portrait.getClassList().add("has-art");
            Element layers = AuiDom.create(document, "div", "portrait-layers");
            layers.setAttribute("id", "portraitLayers");
            Element idle = AuiDom.create(document, "div", "portrait-layer");
            layers.appendChild(idle);
            portrait.appendChild(layers);
            AuiDom.inserted(layers);
            aspects().put(document, aspect);
            try {
                java.util.List<com.minesystem.chat.TranscriptPlan.Entry> entries = new java.util.ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    entries.add(new com.minesystem.chat.TranscriptPlan.Text("user", "聊天测试消息 " + i));
                    entries.add(new com.minesystem.chat.TranscriptPlan.Text("assistant", "回复测试消息内容，保证对话区已有真实滚动上下文 " + i));
                }
                entries.add(new com.minesystem.chat.TranscriptPlan.Tool("lookup recipe", "step line\n".repeat(40), 120L));
                entries.add(new com.minesystem.chat.TranscriptPlan.Tool("inspect quest", "quest details\n".repeat(30), 180L));
                entries.add(new com.minesystem.chat.TranscriptPlan.Receipt("自动规划", "plan line\n".repeat(25)));
                AisysChatUi.renderEntries(document, entries, null);
                document.flushPendingStyleUpdates();
                settle(document);
                Element messages = document.getElementById("messages");
                AisysChatUi.scrollImmediately(messages, Math.max(0.0, messages.scrollHeight));
                settle(document);
                var beforePortrait = portrait.getBoundingClientRect();
                var beforeIdle = idle.getBoundingClientRect();

                Element group = messages.querySelector(".tool-group");
                assertNotNull(group);
                group.querySelector(".tool-group-head").click();
                DisclosureTestFrames.finish(document);
                group.querySelectorAll(".tool-group-item").get(0).querySelector(".tool-head").click();
                DisclosureTestFrames.finish(document);
                document.flushPendingStyleUpdates();
                settle(document);
                AisysChatUi.scrollImmediately(messages, Math.max(0.0, messages.scrollHeight));
                settle(document);

                var afterPortrait = portrait.getBoundingClientRect();
                var afterIdle = idle.getBoundingClientRect();
                assertEquals(beforePortrait.width, afterPortrait.width, 1.0,
                        "expanding tool group must not resize portrait frame: before="
                                + beforePortrait.width + "x" + beforePortrait.height
                                + " after=" + afterPortrait.width + "x" + afterPortrait.height);
                assertEquals(beforePortrait.height, afterPortrait.height, 1.0, "expanding tool group must not change portrait height");
                assertEquals(beforeIdle.width, afterIdle.width, 1.0, "expanding tool group must not shift portrait layer width");
                assertEquals(beforeIdle.height, afterIdle.height, 1.0, "expanding tool group must not shift portrait layer height");
                assertFalse(ToolChainDecoration.visibleDashes(document).isEmpty(), "expanded tool group still paints chain rails");
            } finally {
                AisysPortraitStage.uninstall(document);
                document.remove();
            }
        }
    }

    private static void assertFit(Element slot, Element layer, double aspect) {
        var outer = slot.getBoundingClientRect();
        var box = layer.getBoundingClientRect();
        assertTrue(box.width > 0 && box.height > 0, "real layer has drawable dimensions");
        assertEquals(aspect, box.width / box.height, 0.005, "texture box is not stretched");
        assertEquals(outer.x + outer.width / 2, box.x + box.width / 2, 1.1, "centred horizontally");
        assertEquals(outer.y + outer.height / 2, box.y + box.height / 2, 1.1, "centred vertically");
        assertTrue(box.width <= outer.width + 1 && box.height <= outer.height + 1, "contained in the art slot");
    }
}
