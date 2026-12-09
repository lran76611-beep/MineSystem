package com.minesystem.client.ui;

import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Native geometry and hover contract for the shipped chat composer controls. */
class ChatComposerOrderTest {
    @AfterEach void resetViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
        com.sighs.apricityui.layout.Size.clearViewportOverride();
    }

    @Test void plusComesFirstAndTheRingFollowsTheReasoningPicker() throws Exception {
        for (int width : new int[]{320, 480, 854}) {
            Document document = ScreenThemeDomTest.page("chat", width);
            try {
                Element.DOMRect add = rect(document, "referenceAdd");
                Element.DOMRect model = rect(document, AisysChatUi.MODEL_PICKER_ID);
                Element.DOMRect reasoning = rect(document, AisysChatUi.REASONING_PICKER_ID);
                Element.DOMRect ring = rect(document, AisysChatUi.CTX_RING_ID);
                Element.DOMRect send = rect(document, "send");
                assertTrue(add.left + add.width <= model.left + 1, width + ": + before model");
                assertTrue(model.left + model.width <= reasoning.left + 1, width + ": model before reasoning");
                assertTrue(reasoning.left + reasoning.width <= ring.left + 1, width + ": ring after reasoning");
                assertTrue(ring.left + ring.width <= send.left + 1, width + ": send stays last");
                assertEquals(18, add.width, 0.01, width + ": plus width");
                assertEquals(18, add.height, 0.01, width + ": plus height");
                assertEquals(18, ring.width, 0.01, width + ": ring width");
                assertEquals(18, ring.height, 0.01, width + ": ring height");
                double addMid = add.top + add.height / 2, ringMid = ring.top + ring.height / 2;
                assertEquals(ringMid, addMid, 0.5, width + ": + and ring align");
                Element.DOMRect glyph = rect(document, "referenceAdd", ".reference-add-glyph");
                assertEquals(add.left + add.width / 2, glyph.left + glyph.width / 2, 0.5, width + ": plus centered horizontally");
                assertEquals(addMid, glyph.top + glyph.height / 2, 0.5, width + ": plus centered vertically");
                assertTrue(document.getElementById("referenceAdd").getTextContent().isBlank(), "plus is drawn, not text");
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test void referenceCloseIsAnEighteenPixelCenteredDrawnCross() throws Exception {
        for (int width : new int[]{480, 854}) {
            Document document = ScreenThemeDomTest.page("chat", width);
            try {
                document.getElementById("referencePanel").setInlineStyleProperty("display", "flex");
                layout(document);
                Element.DOMRect close = rect(document, "referenceClose");
                Element.DOMRect glyph = rect(document, "referenceClose", ".ref-close-glyph");
                assertEquals(18, close.width, 0.01);
                assertEquals(18, close.height, 0.01);
                assertTrue(document.getElementById("referenceClose").getTextContent().isBlank(), "no text glyph");
                assertEquals(close.left + close.width / 2, glyph.left + glyph.width / 2, 0.5, "cross centered horizontally");
                assertEquals(close.top + close.height / 2, glyph.top + glyph.height / 2, 0.5, "cross centered vertically");
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test void nativeHoverShowsFreshThemeAwareTooltipAboveRingWithoutBlockingInput() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try {
            Element ring = document.getElementById(AisysChatUi.CTX_RING_ID);
            Element tip = document.getElementById(AisysChatUi.CTX_TIP_ID);
            assertEquals("none", tip.getInlineStylePropertyValue("display"), "hidden before hover");
            String[] current = {"Context 1 / 10"};
            AisysChatUi.bindContextTooltip(document, () -> current[0]);
            ring.dispatchEvent(new Event(ring, "mouseenter", false));
            layout(document);
            assertEquals("block", tip.getInlineStylePropertyValue("display"));
            assertEquals("Context 1 / 10", tip.getTextContent());
            var card = tip.getBoundingClientRect();
            var ringBox = ring.getBoundingClientRect();
            assertTrue(card.top + card.height <= ringBox.top + 1, "tooltip is above ring");
            assertTrue(card.left <= ringBox.left && card.left + card.width >= ringBox.left + ringBox.width,
                    "tooltip overlaps ring horizontally");
            assertEquals("none", tip.getComputedStyle().get("pointer-events"), "tooltip cannot intercept pointer");
            assertEquals("20", tip.getComputedStyle().get("z-index"), "tooltip stacks above page content");
            current[0] = "Context 2 / 10";
            ring.dispatchEvent(new Event(ring, "mouseleave", false));
            assertEquals("none", tip.getInlineStylePropertyValue("display"));
            ring.dispatchEvent(new Event(ring, "mouseenter", false));
            assertEquals("Context 2 / 10", tip.getTextContent(), "hover reads latest value");
            AisysPageTheme.apply(document, false);
            String dayPaper = tip.getComputedStyle().get("background-color");
            AisysPageTheme.apply(document, true);
            assertNotEquals(dayPaper, tip.getComputedStyle().get("background-color"), "tooltip theme colors refresh");
            ring.dispatchEvent(new Event(ring, "mouseleave", false));
            assertEquals("none", tip.getInlineStylePropertyValue("display"));
        } finally {
            document.disposeLifecycle();
        }
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static Element.DOMRect rect(Document document, String id, String selector) {
        Element element = document.getElementById(id).querySelector(selector);
        assertTrue(element != null, "missing #" + id + " " + selector);
        return element.getBoundingClientRect();
    }

    private static Element.DOMRect rect(Document document, String id) {
        Element element = document.getElementById(id);
        assertTrue(element != null, "missing #" + id);
        return element.getBoundingClientRect();
    }
}
