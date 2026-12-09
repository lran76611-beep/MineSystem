package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SourceConversationDomTest {
    @TempDir Path temp;
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void realChatPageBecomesReadOnlyAndItsNavigationActuallyInvokesCallbacks() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        AtomicInteger latest = new AtomicInteger();
        AtomicInteger close = new AtomicInteger();
        try (var context = Document.withContext(document)) {
            SourceConversationUi.prepare(document, latest::incrementAndGet, close::incrementAndGet);
            assertNull(document.querySelector("#composer"));
            assertNull(document.querySelector("#input"));
            assertNull(document.querySelector("#send"));
            assertNull(document.querySelector("#modelPicker"));
            assertNull(document.querySelector("#portrait"), "source reading never starts another portrait decoder");
            assertNotNull(document.getElementById("messages"));
            document.getElementById("sourceLatest").click();
            document.getElementById("close").click();
            assertEquals(1, latest.get());
            assertEquals(1, close.get());
        } finally { document.disposeLifecycle(); }
    }

    @Test void realCardIdPinsTheCorrectRowRatherThanTheNewestReply() throws Exception {
        CardStore.init(temp.resolve("cards").toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "source-target"; card.title = "The actual selected card";
        CardStore.save(card);
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            SourceConversationUi.prepare(document, () -> {}, () -> {});
            for (int i = 0; i < 35; i++) AisysChatUi.appendMessage(document, "user", "preceding record " + i);
            Element target = AisysChatUi.appendCard(document, card.id);
            for (int i = 0; i < 35; i++) AisysChatUi.appendMessage(document, "ai", "newer record " + i);
            document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            assertEquals(card.id, target.getAttribute("data-card-id"));
            assertTrue(AisysChatUi.focusCard(document, card.id));
            for (int i = 0; i < 3; i++) {
                AisysChatUi.keepScrolledToBottom(document);
                document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            }
            Element messages = document.getElementById("messages");
            assertTrue(target.getClassList().contains("selected"));
            assertEquals(0, target.getBoundingClientRect().top - messages.getBoundingClientRect().top, 1.5);
            assertFalse(AisysChatUi.focusCard(document, "not-a-real-card"));
        } finally { document.disposeLifecycle(); }
    }
}
