package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.minesystem.client.reference.ReferenceCatalog;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The 0.15.100 reference design on the shipped chat page: sent / replayed bubbles keep their text and
 * their reference list as separate blocks (the 0.15.99 overlap), reference titles wrap inside their
 * borders, kinds switch through the segmented row, and the picker shows what is already in the draft.
 */
class ChatReferenceDesignDomTest {
    @AfterEach void resetViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> { document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document); });
    }

    private static void click(Element element) { element.dispatchEvent(new Event(element, "click", true)); }

    private static ChatReference reference(int i, ChatReference.Kind kind, String label) {
        return ChatReference.of(kind, "synthetic:" + kind.key() + "_" + i,
                kind == ChatReference.Kind.CARD ? "library" : "registry", label, "Literal snapshot " + i);
    }

    /** Six kinds, long Chinese / English / emoji titles, cycled to the requested count. */
    private static List<ChatReference> references(int count) {
        ChatReference.Kind[] kinds = ChatReference.Kind.values();
        String[] titles = {
                "铁锭",
                "开局准备：凑一把铁镐和一颗钻石（第二阶段：熔炼与工具升级，以及之后去下界的准备）",
                "A very long English reference title that has to wrap inside its own border without spilling",
                "😀 Unicode 标题 with mixed scripts ✓ 第三行也要在框里",
        };
        List<ChatReference> out = new ArrayList<>();
        for (int i = 0; i < count; i++) out.add(reference(i, kinds[i % kinds.length], titles[i % titles.length]));
        return out;
    }

    private static boolean inside(Element.DOMRect inner, Element.DOMRect outer) {
        return inner.left >= outer.left - 1 && inner.top >= outer.top - 1
                && inner.left + inner.width <= outer.left + outer.width + 1
                && inner.top + inner.height <= outer.top + outer.height + 1;
    }

    @Test void textAndReferencesAreStackedAndEveryTitleStaysInsideItsBorder() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            for (int count : List.of(1, 3, 8)) {
                Document document = ScreenThemeDomTest.page("chat", width, 540);
                try (var ignored = Document.withContext(document)) {
                    String body = "第一行正文：这个任务下一步该做什么？\nSecond line of the message body, long enough to wrap at narrow widths.";
                    // Replayed history, then a freshly sent bubble, then a following reply.
                    AisysChatUi.replayHistory(document, List.of(ChatReferences.userMessage(body, references(count))));
                    Element sent = AisysChatUi.appendMessage(document, "user", body);
                    ChatReferenceUi.appendToMessage(document, sent, references(count));
                    AisysChatUi.appendMessage(document, "ai", "下一条消息");
                    layout(document);
                    List<Element> bubbles = document.getElementById(AisysChatUi.MESSAGES_ID).querySelectorAll(".msg");
                    assertEquals(3, bubbles.size());
                    for (int b = 0; b < 2; b++) {
                        Element bubble = bubbles.get(b);
                        String where = width + "px, " + count + " refs, bubble " + b;
                        Element text = bubble.querySelector(".message-text");
                        Element list = bubble.querySelector(".message-references");
                        assertNotNull(text, where);
                        assertNotNull(list, where);
                        var textBox = text.getBoundingClientRect();
                        var listBox = list.getBoundingClientRect();
                        var bubbleBox = bubble.getBoundingClientRect();
                        assertTrue(textBox.height > 0, where);
                        assertTrue(textBox.top + textBox.height <= listBox.top + 1,
                                where + ": text " + textBox.top + "+" + textBox.height + " overlaps references at " + listBox.top);
                        assertTrue(inside(listBox, bubbleBox), where + ": the bubble contains its reference list");
                        assertEquals(count, list.querySelectorAll(".reference-chip").size(), where);
                        for (Element chip : list.querySelectorAll(".reference-chip")) {
                            var chipBox = chip.getBoundingClientRect();
                            assertTrue(inside(chipBox, listBox), where + ": chip inside the list");
                            Element label = chip.querySelector(".ref-name");
                            assertTrue(inside(label.getBoundingClientRect(), chipBox),
                                    where + ": title stays inside its border: " + label.getTextContent());
                        }
                        Element next = bubbles.get(b + 1);
                        assertTrue(bubbleBox.top + bubbleBox.height <= next.getBoundingClientRect().top + 1,
                                where + ": the bubble does not run into the next message");
                        assertFalse(bubble.getTextContent().contains("Literal snapshot"), "details stay in titles only");
                        assertNull(bubble.querySelector("button"), "history references are not controls");
                    }
                } finally { document.disposeLifecycle(); }
            }
        }
    }

    @Test void aReferenceOnlyMessageHasNoTextBlockAndNoPlaceholder() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 540);
        try (var ignored = Document.withContext(document)) {
            List<ChatReference> refs = references(2);
            AisysChatUi.replayHistory(document, List.of(ChatReferences.userMessage("", refs)));
            layout(document);
            Element bubble = document.getElementById(AisysChatUi.MESSAGES_ID).querySelector(".msg.user");
            assertNull(bubble.querySelector(".message-text"));
            String shown = bubble.getTextContent();
            for (ChatReference ref : refs) assertTrue(shown.contains(ref.label()));
            String rest = shown;
            for (ChatReference ref : refs) rest = rest.replace(ref.label(), "").replace(ref.kind().label(), "");
            assertTrue(rest.isBlank(), "nothing but kind tags and titles: [" + rest + "]");
            assertTrue(bubble.getBoundingClientRect().width > 100, "a reference-only bubble is not collapsed");
        } finally { document.disposeLifecycle(); }
    }

    @Test void kindButtonsSwitchTheSearchAndTheHiddenSelect() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 540);
        AtomicReference<ChatReference.Kind> searched = new AtomicReference<>();
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> { searched.set(kind); return ReferenceCatalog.page(List.of(), query, offset, 12, "goals", ""); });
            picker.open();
            assertEquals(ChatReference.Kind.ITEM, searched.get());
            assertEquals("true", document.getElementById("referenceKindItem").getAttribute("aria-pressed"));
            click(document.getElementById("referenceKindQuest"));
            assertEquals(ChatReference.Kind.QUEST, picker.kind());
            assertEquals(ChatReference.Kind.QUEST, searched.get());
            assertEquals("quest", document.getElementById(ChatReferenceUi.TYPE).getValue());
            assertEquals("true", document.getElementById("referenceKindQuest").getAttribute("aria-pressed"));
            assertEquals("false", document.getElementById("referenceKindItem").getAttribute("aria-pressed"));
            assertTrue(document.getElementById(ChatReferenceUi.RESULTS).querySelectorAll("button").isEmpty());
            assertFalse(document.getElementById(ChatReferenceUi.RESULTS).getTextContent().isBlank(), "an empty page explains itself");
        } finally { document.disposeLifecycle(); }
    }

    @Test void thePickerShowsTheDraftCountAndMarksRowsAlreadyReferenced() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            Document document = ScreenThemeDomTest.page("chat", width, 540);
            List<ChatReference> items = IntStream.range(0, 14)
                    .mapToObj(i -> reference(i, ChatReference.Kind.ITEM, i == 1 ? references(2).get(1).label() : "对象" + i)).toList();
            try (var ignored = Document.withContext(document)) {
                ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                        (kind, query, offset) -> ReferenceCatalog.page(items, query, offset, 12, "registry", ""));
                picker.open();
                Element results = document.getElementById(ChatReferenceUi.RESULTS);
                click(results.querySelectorAll("button").get(1));
                layout(document);
                assertEquals("1 / 8", document.getElementById(ChatReferenceUi.COUNT).getTextContent());
                Element marked = document.getElementById(ChatReferenceUi.RESULTS).querySelectorAll("button").get(1);
                assertNotNull(marked.querySelector(".ref-added"), "the row already in the draft says so");
                assertTrue(document.getElementById(ChatReferenceUi.ENGINE).getTextContent().contains("仅名称与 ID"),
                        "the fallback engine is named honestly");
                Element draft = document.getElementById(ChatReferenceUi.DRAFT);
                assertTrue(draft.getTextContent().contains("引用 1/8"));
                assertTrue(draft.getTextContent().contains(items.get(1).label()), "the full literal label stays in the chip");
                Element chip = draft.querySelector("button");
                var chipBox = chip.getBoundingClientRect();
                assertTrue(chipBox.height < 30, width + ": a draft chip is one line: " + chipBox.height);
                assertTrue(inside(chipBox, draft.getBoundingClientRect()), width + ": chip inside the draft row");
                assertTrue(draft.getBoundingClientRect().width <= document.getElementById("composer").getBoundingClientRect().width + 1);
                var panel = document.getElementById(ChatReferenceUi.PANEL).getBoundingClientRect();
                for (String id : List.of("referenceKindGoal", "referenceClose", "referenceNext", "referencePrevious")) {
                    assertTrue(inside(document.getElementById(id).getBoundingClientRect(), panel), width + ": " + id + " inside the panel");
                }
            } finally { document.disposeLifecycle(); }
        }
    }
    /** Check the same wrapped lines and height that the native text painter consumes. */
    private static void assertPaintedText(Element element, String literal) {
        var text = com.sighs.apricityui.style.Text.of(element);
        var box = com.sighs.apricityui.layout.Box.of(element);
        var inner = box.innerSize();
        var lines = com.sighs.apricityui.style.Text.wrap(element, text).lines();
        // Normal white-space wrapping may fold spaces at line boundaries, but no glyph may be lost.
        assertEquals(literal.replaceAll("\\s", ""), String.join("", lines).replaceAll("\\s", ""), "no literal glyph is dropped");
        for (String line : lines) assertTrue(com.sighs.apricityui.style.Text.measureLine(text, line) <= inner.width() + .01,
                "every painted line fits its text column");
        assertTrue(inner.height() + .01 >= lines.size() * text.lineHeight, "all painted lines have height");
        assertEquals(lines, element.resolveRenderedLines(text, inner.width(), inner.height()), "the painter keeps every line");
    }

    @Test void nativePaintedLinesRemainWholeInBothThemesAndLocalScalePolicies() throws Exception {
        for (int width : List.of(360, 640, 1000)) for (boolean night : List.of(false, true)) {
            Document document = ScreenThemeDomTest.page("chat", width, 360);
            try (var ignored = Document.withContext(document)) {
                AisysPageTheme.apply(document, night);
                String body = "正文 <literal> 😀\n" + "long_unbroken_identifier_".repeat(8);
                List<ChatReference> refs = references(8);
                Element bubble = AisysChatUi.appendMessage(document, "user", body);
                ChatReferenceUi.appendToMessage(document, bubble, refs);
                for (int scale : List.of(2, 3, 4)) {
                    AisysPageScale.apply(document, scale);
                    layout(document);
                    assertPaintedText(bubble.querySelector(".message-text"), body);
                    List<Element> labels = bubble.querySelectorAll(".reference-label");
                    for (int i = 0; i < refs.size(); i++) assertPaintedText(labels.get(i), refs.get(i).label());
                }
            } finally { document.disposeLifecycle(); }
        }
    }

    @Test void addedIndicatorDoesNotPaintOverTheLiteralRegistryId() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 360, 360);
        try (var ignored = Document.withContext(document)) {
            ChatReference ref = reference(1, ChatReference.Kind.ITEM, "铁锭");
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> ReferenceCatalog.page(List.of(ref), query, offset, 12, "registry", ""));
            picker.open(); picker.add(ref); layout(document);
            Element sub = document.getElementById(ChatReferenceUi.RESULTS).querySelector(".ref-sub");
            assertEquals(ref.id() + "  · 已引用", sub.getTextContent());
            Element id = sub.querySelector(".ref-id");
            Element marker = sub.querySelector(".ref-added");
            assertNotNull(id);
            assertPaintedText(id, ref.id());
            assertPaintedText(marker, "  · 已引用");
            var idBox = id.getBoundingClientRect();
            var markerBox = marker.getBoundingClientRect();
            assertTrue(idBox.right <= markerBox.left + .01, "the literal ID and added mark do not overlap");
        } finally { document.disposeLifecycle(); }
    }

    @Test void searchEnterIsImmediateCompositionSafeAndCannotBubbleToChat() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 360);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var bubbled = new java.util.concurrent.atomic.AtomicInteger();
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> { calls.incrementAndGet(); return ReferenceCatalog.page(List.of(), query, offset, 12, "registry", ""); });
            document.body.addEventListener("keydown", event -> bubbled.incrementAndGet());
            picker.open();
            Element search = document.getElementById(ChatReferenceUi.SEARCH);
            assertSame(search, document.getFocusedElement());
            search.dispatchEvent(new Event(search, "input", true));
            search.dispatchEvent(new com.sighs.apricityui.event.KeyEvent(search, "keydown", 257, 0, 0, false, null));
            assertEquals(2, calls.get(), "Enter flushes a pending search immediately");
            assertEquals(0, bubbled.get(), "search Enter never reaches the chat ancestors");
            search.dispatchEvent(new Event(search, "compositionstart", true));
            search.dispatchEvent(new com.sighs.apricityui.event.KeyEvent(search, "keydown", 257, 0, 0, false, null));
            assertEquals(2, calls.get(), "composition Enter does not search");
            assertEquals(0, bubbled.get());
            click(document.getElementById(ChatReferenceUi.CLOSE));
            assertSame(document.getElementById(ChatReferenceUi.CHAT_INPUT), document.getFocusedElement());
        } finally { document.disposeLifecycle(); }
    }
}
