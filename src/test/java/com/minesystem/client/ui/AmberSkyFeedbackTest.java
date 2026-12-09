package com.minesystem.client.ui;

import com.minesystem.client.AmberChatBackdrop.Mode;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AmberSkyFeedbackTest {
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void fire(Element button, String event) {
        button.dispatchEvent(new Event(button, event, false));
    }

    @Test void hoverPressLeaveAndFocusAreVisibleWithoutChangingModeOrHistory() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            int[] changes = {0};
            AmberSkyControls.bind(document, Mode.FLOW, mode -> changes[0]++);
            Element history = AisysChatUi.appendMessage(document, "ai", "unchanged");
            Element draw = document.getElementById("skyDRAW");
            for (boolean night : new boolean[]{true, false}) {
                AisysPageTheme.apply(document, night);
                String rest = draw.getComputedStyle().get("background-color");
                fire(draw, "mouseenter");
                assertEquals(night ? "#4a3d24" : "#f5e6c4", draw.getComputedStyle().get("background-color"));
                assertEquals(night ? "#f0c66d" : "#795016", draw.querySelector(".sky-mode-label").getComputedStyle().get("color"));
                assertEquals("#d9a441", draw.getComputedStyle().get("border-color"));
                fire(draw, "mousedown");
                assertEquals(night ? "#614a23" : "#edd49d", draw.getComputedStyle().get("background-color"));
                fire(draw, "mouseup");
                assertEquals(night ? "#4a3d24" : "#f5e6c4", draw.getComputedStyle().get("background-color"));
                fire(draw, "mouseleave");
                assertEquals(rest, draw.getComputedStyle().get("background-color"));
                fire(draw, "focus");
                assertNotEquals(rest, draw.getComputedStyle().get("background-color"));
                fire(draw, "blur");
                assertEquals(rest, draw.getComputedStyle().get("background-color"));
                assertEquals("false", draw.getAttribute("aria-pressed"));
                assertEquals("true", document.getElementById("skyFLOW").getAttribute("aria-pressed"));
                assertEquals(0, changes[0]);
                assertSame(history, document.getElementById("messages").getChildren().get(0));
            }
        }
    }

    @Test void selectedHoverSurvivesThemeChangeThenRestoresSelectedState() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            AmberSkyControls.bind(document, Mode.FLOW, mode -> {});
            Element flow = document.getElementById("skyFLOW");
            fire(flow, "mouseenter");
            AisysPageTheme.apply(document, false);
            assertEquals("#f5e6c4", flow.getComputedStyle().get("background-color"));
            assertEquals("true", flow.getAttribute("aria-pressed"));
            fire(flow, "mousedown");
            fire(flow, "mouseleave");
            assertEquals("#fcfbfa", flow.getComputedStyle().get("background-color"));
            fire(flow, "mouseenter");
            assertEquals("#f5e6c4", flow.getComputedStyle().get("background-color"), "leaving cancels pressed state");
            fire(flow, "mouseleave");
            AisysPageTheme.apply(document, true);
            assertEquals("#242a3c", flow.getComputedStyle().get("background-color"));
            document.disposeLifecycle();
            assertDoesNotThrow(() -> fire(flow, "mouseenter"));
        }
    }
}
