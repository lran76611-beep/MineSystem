package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ReferenceDrafts;
import com.minesystem.client.reference.ReferenceCatalog;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ChatReferenceDomTest {
    @AfterEach void resetViewport() {
        Size.clearViewportOverride(); System.clearProperty("aui.test.viewport.width"); System.clearProperty("aui.test.viewport.height");
    }
    private static ChatReference ref(int i) {
        return ChatReference.of(ChatReference.Kind.ITEM, "synthetic:item_" + i, "registry", "<button>对象" + i + "</button>", "Literal snapshot");
    }
    private static void click(Element element) { element.dispatchEvent(new Event(element, "click", true)); }
    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> { document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document); });
    }
    @Test void shippedPlusTypeSearchPagingAndRemovableDraftUseNativeDom() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            Document document = ScreenThemeDomTest.page("chat", width, 540);
            Object conversation = new Object();
            try (var ignored = Document.withContext(document)) {
                ChatReferenceUi picker = new ChatReferenceUi(document, conversation, 0, () -> true,
                        (kind, query, offset) -> ReferenceCatalog.page(java.util.stream.IntStream.range(0, 14).mapToObj(ChatReferenceDomTest::ref).toList(), query, offset, 12, "jei", ""));
                click(document.getElementById(ChatReferenceUi.ADD)); layout(document);
                assertTrue(picker.isOpen());
                assertNotNull(document.getElementById(ChatReferenceUi.TYPE));
                assertNotNull(document.getElementById(ChatReferenceUi.SEARCH));
                assertEquals(12, document.getElementById(ChatReferenceUi.RESULTS).querySelectorAll("button").size());
                click(document.getElementById(ChatReferenceUi.RESULTS).querySelector("button"));
                assertEquals(1, picker.references().size());
                assertEquals(ReferenceDrafts.AddResult.DUPLICATE, picker.add(ref(0)));
                Element draft = document.getElementById(ChatReferenceUi.DRAFT);
                assertNull(draft.querySelector("button button"), "labels are not parsed as markup");
                click(draft.querySelector("button")); assertTrue(picker.references().isEmpty());
                click(document.getElementById("referenceNext"));
                assertEquals(2, document.getElementById(ChatReferenceUi.RESULTS).querySelectorAll("button").size());
                for (int i = 0; i < 8; i++) assertEquals(ReferenceDrafts.AddResult.ADDED, picker.add(ref(i)));
                assertEquals(ReferenceDrafts.AddResult.FULL, picker.add(ref(8)));
                layout(document);
                assertTrue(draft.getBoundingClientRect().width <= document.body.getBoundingClientRect().width + 1);
                picker.accepted(); assertTrue(picker.references().isEmpty()); assertFalse(picker.isOpen());
            } finally { document.disposeLifecycle(); }
        }
    }
    @Test void compositionAndLongQueryNeverInvokeSearchAndStaleBindingCannotAdd() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 540);
        AtomicBoolean live = new AtomicBoolean(true); AtomicInteger calls = new AtomicInteger();
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, live::get,
                    (kind, query, offset) -> { calls.incrementAndGet(); return new ReferenceCatalog.Page(List.of(), 0, 0, 12, "registry", "fallback"); });
            picker.open(); assertEquals(1, calls.get());
            Element field = document.getElementById(ChatReferenceUi.SEARCH);
            field.dispatchEvent(new Event(field, "compositionstart", true)); picker.searchNow(); assertEquals(1, calls.get());
            AuiDom.setControlValue(field, "😀".repeat(129));
            field.dispatchEvent(new Event(field, "compositionend", true)); picker.searchNow(); assertEquals(1, calls.get());
            assertTrue(document.getElementById(ChatReferenceUi.STATUS).getTextContent().contains("128"));
            live.set(false); picker.tick(); assertFalse(picker.isOpen());
            assertThrows(IllegalStateException.class, () -> picker.add(ref(0))); assertTrue(picker.references().isEmpty());
        } finally { document.disposeLifecycle(); }
    }
    @Test void sentAndReplayedReferenceOnlyMessagesRenderLiteralChips() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 540);
        try (var ignored = Document.withContext(document)) {
            var message = com.minesystem.chat.reference.ChatReferences.userMessage("", List.of(ref(0)));
            AisysChatUi.replayHistory(document, List.of(message)); layout(document);
            Element bubble = document.getElementById(AisysChatUi.MESSAGES_ID).querySelector(".msg.user");
            assertNotNull(bubble); assertNotNull(bubble.querySelector(".reference-chip"));
            assertTrue(bubble.getTextContent().contains("<button>对象0</button>"));
            assertNull(bubble.querySelector("button"));
            assertFalse(bubble.getTextContent().contains("Literal snapshot"));
        } finally { document.disposeLifecycle(); }
    }
    @Test void repeatedSearchSendAndReopenKeepResultsAndFooterVisible() throws Exception {
        for (int width : List.of(360, 640, 1000)) {
            Document document = ScreenThemeDomTest.page("chat", width, 360);
            try (var ignored = Document.withContext(document)) {
                ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                        (kind, query, offset) -> ReferenceCatalog.page(java.util.stream.IntStream.range(0, 28)
                                .mapToObj(ChatReferenceDomTest::ref).toList(), query, offset, 12, "jei", ""));
                Element field = document.getElementById(ChatReferenceUi.SEARCH);
                AisysChatUi.replayHistory(document, java.util.stream.IntStream.range(0, 20)
                        .mapToObj(i -> com.minesystem.chat.reference.ChatReferences.userMessage(
                                "Synthetic history " + i + " 正文".repeat(30), List.of())).toList());
                for (String query : List.of("对象0", "对象1", "")) {
                    picker.open();
                    AuiDom.setControlValue(field, query);
                    field.dispatchEvent(new Event(field, "input", true));
                    picker.searchNow(); layout(document);
                    Element results = document.getElementById(ChatReferenceUi.RESULTS);
                    Element first = results.querySelector("button");
                    assertNotNull(first);
                    var viewport = results.getBoundingClientRect();
                    var row = first.getBoundingClientRect();
                    assertTrue(viewport.height >= 36, "result viewport collapsed at " + width + ": " + viewport.height);
                    assertTrue(row.bottom > viewport.top && row.top < viewport.bottom, "nonempty results must be visible");
                    var panel = document.getElementById(ChatReferenceUi.PANEL).getBoundingClientRect();
                    var footer = document.getElementById("referenceNext").getBoundingClientRect();
                    assertTrue(footer.bottom <= panel.bottom + 1, "paging must remain inside the panel");
                    assertTrue(panel.bottom <= document.getElementById("composer").getBoundingClientRect().top + 1,
                            "picker must not overlap the composer");
                    click(first); picker.accepted(); layout(document);
                }
            } finally { document.disposeLifecycle(); }
        }
    }
    @Test void closingDuringCompositionDoesNotLeaveTheReopenedSearchLatched() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 360);
        AtomicInteger calls = new AtomicInteger();
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> { calls.incrementAndGet(); return ReferenceCatalog.page(List.of(ref(0)), query, offset, 12, "jei", ""); });
            picker.open();
            Element field = document.getElementById(ChatReferenceUi.SEARCH);
            field.dispatchEvent(new Event(field, "compositionstart", true));
            picker.accepted(); picker.open();
            assertEquals(2, calls.get(), "composition state from a closed picker must not suppress reopening");
            AuiDom.setControlValue(field, "");
            field.dispatchEvent(new Event(field, "input", true)); picker.searchNow();
            assertEquals(3, calls.get());
        } finally { document.disposeLifecycle(); }
    }
    @Test void replacementResultsResetBothScrollOffsetsAndReopenAtTheFirstPage() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 360);
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> ReferenceCatalog.page(java.util.stream.IntStream.range(0, 28)
                            .mapToObj(ChatReferenceDomTest::ref).toList(), query, offset, 12, "jei", ""));
            picker.open(); layout(document);
            Element results = document.getElementById(ChatReferenceUi.RESULTS);
            click(document.getElementById("referenceNext")); layout(document);
            results.scrollTop = 200; results.targetScrollTop = 200;
            picker.close(); picker.open(); layout(document);
            assertEquals(0, results.getScrollTop(), 0.001);
            assertEquals(0, results.getTargetScrollTop(), 0.001);
            assertTrue(results.querySelector("button").getTextContent().contains("对象0"));
            results.scrollTop = 200; results.targetScrollTop = 200;
            Element field = document.getElementById(ChatReferenceUi.SEARCH);
            AuiDom.setControlValue(field, "对象0");
            field.dispatchEvent(new Event(field, "input", true)); picker.searchNow(); layout(document);
            assertEquals(0, results.getScrollTop(), 0.001);
            assertEquals(0, results.getTargetScrollTop(), 0.001);
        } finally { document.disposeLifecycle(); }
    }
    @Test void fourIllustratedKindsHaveVisibleIconsInResultsDraftsAndReplayedMessages() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 640, 540);
        List<ChatReference> references = List.of(ChatReference.Kind.ITEM, ChatReference.Kind.BLOCK,
                        ChatReference.Kind.FLUID, ChatReference.Kind.CARD).stream()
                .map(kind -> ChatReference.of(kind, "synthetic:" + kind.key(), kind == ChatReference.Kind.CARD ? "library" : "registry",
                        "<button>" + kind.label() + "</button>", "Literal data")).toList();
        try (var ignored = Document.withContext(document)) {
            ChatReferenceUi picker = new ChatReferenceUi(document, new Object(), 0, () -> true,
                    (kind, query, offset) -> ReferenceCatalog.page(references, "", 0, 12, "jei", ""));
            picker.open();
            for (ChatReference reference : references) picker.add(reference);
            AisysChatUi.replayHistory(document, List.of(com.minesystem.chat.reference.ChatReferences.userMessage("", references)));
            layout(document);
            for (String id : List.of(ChatReferenceUi.RESULTS, ChatReferenceUi.DRAFT, AisysChatUi.MESSAGES_ID)) {
                Element container = document.getElementById(id);
                assertEquals(4, container.querySelectorAll(".reference-icon").size(), id);
                for (Element icon : container.querySelectorAll(".reference-icon")) {
                    var box = icon.getBoundingClientRect();
                    assertTrue(box.width >= 16 && box.height >= 16, "real icon geometry in " + id);
                }
                assertTrue(container.getTextContent().contains("<button>知识卡</button>"));
            }
        } finally { document.disposeLifecycle(); }
    }
    @Test void webReferenceEntryReturnsToNativeAndNeverAcceptsBrowserObjectPayloads() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/assets/minesystem/webchat/chat.js"));
        String host = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysChatScreen.java"));
        assertTrue(js.contains("type: 'references', value: input.value"));
        assertTrue(js.contains("chip.textContent = String(label)"));
        assertTrue(host.contains("ReferenceCatalog.resolveAll(references)"));
        assertTrue(host.contains("loop.sendReferencedMessage(text, resolved"));
        assertTrue(host.contains("case \"references\" ->"));
    }
}
