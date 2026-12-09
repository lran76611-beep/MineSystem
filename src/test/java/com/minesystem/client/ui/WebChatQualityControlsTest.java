package com.minesystem.client.ui;

import com.sighs.apricityui.event.Event;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WebChatQualityControlsTest {
    @AfterEach void reset() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void codecSelectionIsSessionOnlyAndCannotTouchTranscript() throws Exception {
        var document = ScreenThemeDomTest.page("chat", 320);
        var row = AisysChatUi.appendMessage(document, "ai", "history stays here");
        var messages = document.getElementById("messages");
        boolean[] available = {true}, lossless = {false};
        WebChatQualityControls.bind(document, () -> available[0], () -> lossless[0],
                selected -> lossless[0] = selected, () -> "raster=800x600 format=png");
        var button = document.getElementById("webChatQuality");
        assertEquals("flex", button.getInlineStylePropertyValue("display"));
        for (boolean expected : new boolean[]{true, false, true}) {
            button.dispatchEvent(new Event(button, "click", true));
            assertEquals(expected, lossless[0]);
            assertEquals(Boolean.toString(expected), button.getAttribute("aria-pressed"));
            assertSame(row, messages.getFirstElementChild());
            assertEquals(1, messages.getChildren().size());
        }
        available[0] = false;
        WebChatQualityControls.refresh(document, false, true);
        assertEquals("none", button.getInlineStylePropertyValue("display"));
        button.dispatchEvent(new Event(button, "click", true));
        assertTrue(lossless[0], "hidden GUI-mode control cannot change the session preference");
    }
}
