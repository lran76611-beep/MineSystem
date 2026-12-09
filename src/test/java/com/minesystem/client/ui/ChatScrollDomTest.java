package com.minesystem.client.ui;

import com.google.gson.JsonObject;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatScrollDomTest {
    private static Document page() {
        Document document = new Document("test://chat-scroll", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);
        Element messages = new Element(document, "div");
        messages.setAttribute("id", AisysChatUi.MESSAGES_ID);
        messages.setInlineStyleProperty("width", "300px");
        messages.setInlineStyleProperty("height", "200px");
        messages.setInlineStyleProperty("overflow-y", "auto");
        document.body.appendChild(messages);
        Element loading = new Element(document, "div");
        loading.setAttribute("id", AisysChatUi.LOADING_ID);
        loading.setInlineStyleProperty("display", "none");
        document.body.appendChild(loading);
        return document;
    }

    @Test
    void automaticMutationPathsPreserveAnUpwardScrollTarget() {
        Document document = page();
        Element messages = AisysChatUi.byId(document, AisysChatUi.MESSAGES_ID);
        // Use a real DOM spacer so ApricityUI 1.3.x's geometry synchronization on setScrollTop
        // measures the true content height rather than overwriting a synthetic scrollHeight field.
        Element spacer = new Element(document, "div");
        spacer.setInlineStyleProperty("height", "1000px");
        spacer.setInlineStyleProperty("flex", "0 0 auto");
        Document.runWithContext(document, () -> {
            messages.appendChild(spacer);
            AuiDom.inserted(spacer);
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            AuiDom.commitLayout(document);
        });
        assertEquals(200, Box.of(messages).innerSize().height());
        assertEquals(1000, messages.scrollHeight, 1.0);
        AisysChatUi.scrollToBottom(document);
        assertEquals(800, messages.getTargetScrollTop(), 1.0, "exact limit, not overscrolled content height");
        messages.targetScrollTop = 300;

        Element reply = AisysChatUi.appendMessage(document, "ai", "reply");
        assertEquals(300, messages.getTargetScrollTop());
        AisysChatUi.appendThinkingMessage(document, "ai", "thinking");
        assertEquals(300, messages.getTargetScrollTop());
        AisysChatUi.appendToolStatus(document, "lookup", true);
        assertEquals(300, messages.getTargetScrollTop());
        AisysChatUi.setMessageText(document, reply, "longer streamed reply");
        assertEquals(300, messages.getTargetScrollTop());
        Document.runWithContext(document, () -> {
            spacer.setInlineStyleProperty("height", "2000px");
            AuiDom.touch(spacer);
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            AuiDom.commitLayout(document);
        });
        AisysChatUi.keepScrolledToBottom(document);
        assertEquals(300, messages.getTargetScrollTop());
        document.disposeLifecycle();
    }

    @Test
    void replayRendersMoreThanSixtyRowsAndPinsAcrossSubsequentLayoutGrowth() {
        Document document = page();
        Element messages = AisysChatUi.byId(document, AisysChatUi.MESSAGES_ID);
        Element loading = AisysChatUi.byId(document, AisysChatUi.LOADING_ID);
        List<JsonObject> history = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            JsonObject message = new JsonObject();
            message.addProperty("role", "user");
            message.addProperty("content", "record-" + i);
            history.add(message);
        }
        AisysChatUi.replayHistory(document, history);
        assertEquals(130, messages.getChildren().size());
        assertEquals("0", messages.getInlineStylePropertyValue("opacity"), "replayed history stays hidden until layout settles");
        assertEquals("none", loading.getInlineStylePropertyValue("display"));

        // Drive the real AUI layout lifecycle; assigning scrollHeight directly is invalid here because the
        // production settle pass commits layout and recalculates it from the DOM before measuring the bottom.
        for (int frame = 0; frame < 5 && AisysChatUi.loading(document); frame++)
            AisysChatUi.keepScrolledToBottom(document);
        assertFalse(AisysChatUi.loading(document), "stable real DOM layout closes the loading gate");
        assertEquals("1", messages.getInlineStylePropertyValue("opacity"));
        assertEquals("none", loading.getInlineStylePropertyValue("display"));
        assertEquals(Math.max(0, messages.scrollHeight - Box.of(messages).innerSize().height()),
                messages.getTargetScrollTop(), 1.0, "the long replay ends at its actual committed bottom");

        double oldBottom = Math.max(0, messages.scrollHeight - Box.of(messages).innerSize().height());
        AisysChatUi.appendMessage(document, "user", "a later row grows the transcript");
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
        AisysChatUi.keepScrolledToBottom(document);
        double newBottom = Math.max(0, messages.scrollHeight - Box.of(messages).innerSize().height());
        assertTrue(newBottom > oldBottom, "the fixture has actual DOM-driven content growth");
        assertEquals(newBottom, messages.getTargetScrollTop(), 1.0,
                "an already settled reader following the bottom remains pinned through later layout growth");
        document.disposeLifecycle();
    }

    @Test
    void settleCommitsInitialLayoutAndNeverSettlesAtZeroScrollHeight() {
        Document document = page();
        Element messages = AisysChatUi.byId(document, AisysChatUi.MESSAGES_ID);
        List<JsonObject> history = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            JsonObject message = new JsonObject();
            message.addProperty("role", "user");
            message.addProperty("content", "record-" + i);
            history.add(message);
        }
        AisysChatUi.replayHistory(document, history);
        assertEquals(0.0, messages.scrollHeight, 0.1, "layout has not committed yet immediately after replay");
        assertTrue(AisysChatUi.loading(document));

        AisysChatUi.keepScrolledToBottom(document);
        assertTrue(messages.scrollHeight > 0.0,
                "first settle frame commits initial layout without needing a wheel event");
        for (int frame = 0; frame < 5 && AisysChatUi.loading(document); frame++) {
            AisysChatUi.keepScrolledToBottom(document);
        }
        assertFalse(AisysChatUi.loading(document));
        assertEquals("1", messages.getInlineStylePropertyValue("opacity"));
        assertEquals(Math.max(0.0, messages.scrollHeight - Box.of(messages).innerSize().height()),
                messages.getTargetScrollTop(), 1.0);
        document.disposeLifecycle();
    }

    @Test
    void needsOlderHistoryFillTracksViewportCoverage() {
        Document document = page();
        Element messages = AisysChatUi.byId(document, AisysChatUi.MESSAGES_ID);
        assertTrue(AisysChatUi.needsOlderHistoryFill(document), "empty transcript needs older history");

        AisysChatUi.appendMessage(document, "user", "short line");
        Document.runWithContext(document, () -> {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
        assertTrue(messages.scrollHeight > 0.0);
        assertTrue(messages.scrollHeight <= Box.of(messages).innerSize().height() + 24.0);
        assertTrue(AisysChatUi.needsOlderHistoryFill(document), "short transcript still needs older history");

        for (int i = 0; i < 40; i++) {
            AisysChatUi.appendMessage(document, "user", "filling line " + i);
        }
        Document.runWithContext(document, () -> {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
        assertTrue(messages.scrollHeight > Box.of(messages).innerSize().height() + 24.0);
        assertFalse(AisysChatUi.needsOlderHistoryFill(document), "full transcript does not need auto-fill");
        document.disposeLifecycle();
    }
}
