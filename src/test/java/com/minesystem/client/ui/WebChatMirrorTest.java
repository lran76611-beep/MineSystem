package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import com.minesystem.client.webchat.WebChatMirror;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WebChatMirrorTest {
    @AfterEach void reset() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void textIsDataWithoutMarkupExecutionOrDuplicatedDescendantText() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        String hostile = "<script>window.leaked=true</script> & 你好";
        AisysChatUi.appendMessage(document, "ai", hostile);
        var mirror = new WebChatMirror();
        var rows = mirror.rows(document.getElementById("messages"));
        assertEquals(hostile, flatten(rows.get(0).getAsJsonObject()));
        assertEquals(rows, mirror.rows(document.getElementById("messages")), "keys remain stable");
        assertFalse(mirror.click(document.getElementById("send").uuid.toString()));
    }

    @Test void realGroupedToolsStayLazyAndUseOriginalClickHandlers() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        AisysChatUi.renderEntries(document, List.of(
                new TranscriptPlan.Tool("lookup", "FULL-SECRET-OUTPUT", 1234L),
                new TranscriptPlan.Tool("failure", "Error: failed", null)), null);
        var mirror = new WebChatMirror();
        Element messages = document.getElementById("messages");
        JsonObject group = mirror.rows(messages).get(0).getAsJsonObject();
        assertFalse(flatten(group).contains("FULL-SECRET-OUTPUT"));
        JsonObject head = findClass(group, "tool-group-head");
        assertNotNull(head);
        assertTrue(mirror.click(head.get("action").getAsString()));
        DisclosureTestFrames.finish(document);
        group = mirror.rows(messages).get(0).getAsJsonObject();
        assertEquals("", findClass(group, "tool-group-body").get("display").getAsString());
        assertFalse(flatten(group).contains("FULL-SECRET-OUTPUT"), "group expansion does not load output");
        JsonObject toolHead = findClass(group, "tool-head");
        assertTrue(mirror.click(toolHead.get("action").getAsString()));
        group = mirror.rows(messages).get(0).getAsJsonObject();
        assertTrue(flatten(group).contains("FULL-SECRET-OUTPUT"));
        assertNotNull(findClass(group, "tool-failed"));
        String oldAction = head.get("action").getAsString();
        document.getElementById("messages").getFirstElementChild().remove();
        assertFalse(mirror.click(oldAction), "removed nodes cannot be invoked");
        mirror.rows(null);
        assertFalse(mirror.click(oldAction));
    }

    @Test void onlyCurrentPickerOptionsCanChangeNativeSelection() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        AisysChatUi.fillModelPicker(document, List.of("model-a", "model-b"), "model-a");
        Element picker = document.getElementById("modelPicker");
        var changed = new AtomicInteger();
        picker.addEventListener("change", event -> changed.incrementAndGet());
        assertEquals(2, WebChatMirror.options(picker).size());
        assertFalse(WebChatMirror.select(picker, "not-in-source"));
        assertEquals(0, changed.get());
        assertTrue(WebChatMirror.select(picker, "model-b"));
        assertEquals("model-b", picker.getValue());
        assertEquals(1, changed.get());
    }

    @Test void unchangedSubtreesReuseProjectionAndEveryVisibleMutationInvalidatesIt() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        AisysChatUi.appendMessage(document, "ai", "first");
        var messages = document.getElementById("messages");
        var row = messages.getFirstElementChild();
        var mirror = new WebChatMirror();
        var initial = mirror.rows(messages);
        long revision = mirror.revision();
        document.getElementById("status").setTextContent("other metadata");
        for (int i = 0; i < 100; i++) assertSame(initial, mirror.rows(messages));
        assertEquals(revision, mirror.revision(), "metadata never rebuilds transcript projection");
        AisysChatUi.setMessageText(document, row, "streamed text");
        var text = mirror.rows(messages);
        assertNotSame(initial, text);
        assertEquals("streamed text", flatten(text.get(0).getAsJsonObject()));
        row.setInlineStyleProperty("display", "none");
        var hidden = mirror.rows(messages);
        assertNotSame(text, hidden);
        assertEquals("none", hidden.get(0).getAsJsonObject().get("display").getAsString());
        row.setClassName("msg ai tool-failed");
        assertNotSame(hidden, mirror.rows(messages));
        AisysChatUi.appendMessage(document, "user", "next");
        assertEquals(2, mirror.rows(messages).size());
        row.remove();
        assertEquals(1, mirror.rows(messages).size());
        Document replacement = ScreenThemeDomTest.page("chat", 854);
        assertTrue(mirror.rows(replacement.getElementById("messages")).isEmpty());
        assertTrue(mirror.rows(null).isEmpty());
    }

    private static String flatten(JsonObject node) {
        StringBuilder text = new StringBuilder(node.get("text").getAsString());
        for (JsonElement child : node.getAsJsonArray("children")) text.append(flatten(child.getAsJsonObject()));
        return text.toString();
    }

    private static JsonObject findClass(JsonObject node, String name) {
        if (List.of(node.get("classes").getAsString().split(" ")).contains(name)) return node;
        for (JsonElement child : node.getAsJsonArray("children")) {
            var found = findClass(child.getAsJsonObject(), name);
            if (found != null) return found;
        }
        return null;
    }
}
