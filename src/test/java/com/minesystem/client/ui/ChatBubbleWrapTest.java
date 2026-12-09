package com.minesystem.client.ui;

import com.google.gson.JsonObject;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.style.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Checks the same wrapped lines consumed by Element's text painter, not just its box. */
class ChatBubbleWrapTest {
    private static final String REPLY = "不过我拿不准你那句「很难找到」指的是这个图标，还是别的东西——是在问图标，还是想找什么没找到？";

    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static Document page(int width) throws Exception {
        Document d = ScreenThemeDomTest.page("chat", 1000);
        d.getElementById("messages").setInlineStyleProperty("width", width + "px");
        return d;
    }

    private static void assertContained(Element bubble, String content) {
        Element painter = bubble.querySelector(".message-content");
        assertNotNull(painter, "the percentage-width text layer must remain present");
        Text text = Text.of(painter);
        Box box = Box.of(painter);
        double inner = box.innerSize().width();
        var lines = Text.wrap(painter, text).lines();
        assertFalse(lines.isEmpty());
        for (String line : lines) assertTrue(Text.measureLine(text, line) <= inner + .01,
                () -> "Painted line exceeds content box: " + Text.measureLine(text, line) + " > " + inner);
        assertEquals(content.replace("\n", ""), String.join("", lines), "wrapping must not drop text");
        assertEquals(content, bubble.getTextContent(), "top-level transcript text stays intact");
        assertTrue(content.isEmpty() || box.innerSize().height() + .01 >= lines.size() * text.lineHeight,
                "all wrapped lines need height: height=" + box.innerSize().height()
                        + " lines=" + lines.size() + " lineHeight=" + text.lineHeight);
        assertTrue(Box.of(bubble).innerSize().height() + .01 >= box.elementSize().height(),
                "the outer bubble must retain the full text layer");
        assertEquals(lines, painter.resolveRenderedLines(text, inner, box.innerSize().height()),
                "the actual painter must retain every wrapped line");
    }

    @Test void screenshotReplyAndThresholdLengthsStayWithinActualInsets() throws Exception {
        for (int width : List.of(220, 400, 650)) {
            Document d = page(width);
            Document.runWithContext(d, () -> {
                for (String role : List.of("ai", "user", "error")) {
                    Element bubble = AisysChatUi.appendMessage(d, role, REPLY);
                    assertContained(bubble, REPLY);
                    assertTrue(Box.of(bubble).elementSize().width() <= Math.min(width,
                            (role.equals("user") ? 34 : 46) * 9) + .01);
                    for (int length = 1; length <= 75; length++) {
                        String value = "中".repeat(length);
                        AisysChatUi.setMessageText(d, bubble, value);
                        assertContained(bubble, value);
                    }
                }
            });
        }
    }

    @Test void longBubblesHonorTheReferenceCapsRatherThanTheOldEightyFourPercent() throws Exception {
        for (int width : List.of(220, 400, 650, 1000)) {
            Document d = page(width);
            Document.runWithContext(d, () -> {
                assertEquals("9px", d.documentElement.getComputedStyle().get("font-size"));
                for (String role : List.of("ai", "user")) {
                    String content = REPLY.repeat(5);
                    Element bubble = AisysChatUi.appendMessage(d, role, content);
                    double cap = (role.equals("user") ? 34 : 46) * 9;
                    double pane = Box.of(d.getElementById("messages")).innerSize().width();
                    assertTrue(pane > 0 && pane <= width + .01 && pane >= width - 16.01,
                            "pane inner width reflects width minus optional scrollbar gutter: " + pane + " / " + width);
                    assertEquals(Math.min(pane, cap), Box.of(bubble).elementSize().width(), 1.01,
                            "the definite wrap width must honor both pane and rem cap");
                    assertEquals(9.45, Text.of(bubble.querySelector(".message-content")).fontSize, .001);
                    assertContained(bubble, content);
                }
            });
        }
    }

    @Test void shortAndMultilineMessagesStillHugTheirLongestLine() throws Exception {
        Document d = page(650);
        Document.runWithContext(d, () -> {
            for (String value : List.of("好", "第一行\n第二行稍长", "", "OK")) {
                Element bubble = AisysChatUi.appendMessage(d, "user", value);
                assertContained(bubble, value);
                Element painter = bubble.querySelector(".message-content");
                double longest = value.lines().mapToDouble(line -> Size.measureText(painter, line)).max().orElse(0);
                Box box = Box.of(bubble);
                assertEquals(Math.ceil(longest + box.getPaddingHorizontal() + box.getBorderHorizontal()),
                        box.elementSize().width(), 1.01, "short replies must not become full-width cards");
            }
        });
    }

    @Test void streamedTextAndExistingBubblesReflowWhenThePaneShrinks() throws Exception {
        Document d = page(650);
        Document.runWithContext(d, () -> {
            Element bubble = AisysChatUi.appendMessage(d, "ai", "好");
            String value = "Minecraft:" + "unbroken_identifier_".repeat(8) + REPLY;
            AisysChatUi.setMessageText(d, bubble, value);
            assertContained(bubble, value);
            for (int width : List.of(220, 500, 300)) {
                d.getElementById("messages").setInlineStyleProperty("width", width + "px");
                assertContained(bubble, value);
                assertTrue(Box.of(bubble).elementSize().width() <= Math.min(width, 414) + .01);
            }
            AisysChatUi.setMessageText(d, bubble, "完成");
            assertContained(bubble, "完成");
        });
    }

    @Test void firstVisibleReplyAfterThinkingWrapsWithoutReopening() throws Exception {
        for (int width : List.of(220, 400, 650)) {
            Document d = page(width);
            try (var context = Document.withContext(d)) {
                Element bubble = AisysChatUi.appendThinkingMessage(d, "ai", "Thinking");
                commit(d);
                AisysChatUi.appendToolStatus(d, "Synthetic lookup", false, "Synthetic result", bubble);
                String value = "Synthetic answer: " + "twilightforest:twilight_forest ".repeat(5) + REPLY.repeat(2);
                AisysChatUi.setMessageText(d, bubble, value);
                commit(d);
                assertContained(bubble, value);
                assertNull(bubble.querySelector(".dots"), "the first text removes only the placeholder");
                assertFalse(bubble.getClassList().contains("thinking"));
                assertEquals(2, d.getElementById("messages").getChildren().size(),
                        "the tool row and stable reply bubble remain in order");
                assertSame(bubble, d.getElementById("messages").getChildren().get(1));
                assertEquals("block", bubble.getComputedStyle().get("display"),
                        "the old thinking flex layout must not survive the conversion");
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test void firstVisibleStreamKeepsItsTextLayerAcrossUpdatesAndPaneResize() throws Exception {
        Document d = page(650);
        try (var context = Document.withContext(d)) {
            Element bubble = AisysChatUi.appendThinkingMessage(d, "ai", "Thinking");
            commit(d);
            Element painter = null;
            for (String value : List.of("好", REPLY, REPLY.repeat(4), "完成\n下一行")) {
                AisysChatUi.setMessageText(d, bubble, value);
                commit(d);
                assertContained(bubble, value);
                Element current = bubble.querySelector(".message-content");
                if (painter != null) assertSame(painter, current, "stream updates retain the same text layer");
                painter = current;
                for (int width : List.of(220, 400, 650)) {
                    d.getElementById("messages").setInlineStyleProperty("width", width + "px");
                    commit(d);
                    assertContained(bubble, value);
                    assertTrue(Box.of(bubble).elementSize().width() <= Math.min(width, 414) + .01);
                    var outer = bubble.getBoundingClientRect();
                    var inner = painter.getBoundingClientRect();
                    assertTrue(inner.left >= outer.left - .01 && inner.right <= outer.right + .01,
                            "committed text layer stays horizontally inside the bubble");
                    assertTrue(inner.top >= outer.top - .01 && inner.bottom <= outer.bottom + .01,
                            "committed text layer stays vertically inside the bubble");
                }
            }
        } finally { d.disposeLifecycle(); }
    }

    private static void commit(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    @Test void replayBeforeFirstLayoutDoesNotNeedACommittedPaneWidth() throws Exception {
        Document d = page(0);
        Document.runWithContext(d, () -> {
            JsonObject message = new JsonObject();
            message.addProperty("role", "assistant");
            message.addProperty("content", REPLY);
            AisysChatUi.replayHistory(d, List.of(message));
            Element bubble = d.getElementById("messages").getChildren().get(0);
            d.getElementById("messages").setInlineStyleProperty("width", "400px");
            assertContained(bubble, REPLY);
        });
    }
    @Test void directFunctionWidthReproducesTheAuiNaturalHeightMismatch() throws Exception {
        Document d = page(220);
        Document.runWithContext(d, () -> {
            Element bubble = AisysChatUi.appendMessage(d, "ai", REPLY.repeat(5));
            bubble.setTextContent(REPLY.repeat(5));
            Text text = Text.of(bubble);
            int lines = Text.wrap(bubble, text).lines().size();
            assertTrue(lines > 1);
            assertTrue(Box.of(bubble).innerSize().height() < lines * text.lineHeight,
                    "negative control must catch the direct min() text-height mismatch");
        });
    }


    @Test void oldMaxWidthOnlyPathReproducesVisibleOverflow() throws Exception {
        Document d = page(400);
        Document.runWithContext(d, () -> {
            boolean overflow = false;
            for (int length = 1; length <= 75; length++) {
                Element bubble = AisysChatUi.appendMessage(d, "ai", "中".repeat(length));
                bubble.setTextContent("中".repeat(length));
                bubble.setInlineStyleProperty("width", "auto");
                bubble.setInlineStyleProperty("box-sizing", "content-box");
                bubble.setInlineStyleProperty("max-width", "84%");
                Text text = Text.of(bubble);
                overflow |= Text.wrap(bubble, text).lines().stream().anyMatch(line ->
                        Text.measureLine(text, line) > Box.of(bubble).innerSize().width() + .01);
            }
            assertTrue(overflow, "negative control must detect the old max-width/paint disagreement");
        });
    }
}
