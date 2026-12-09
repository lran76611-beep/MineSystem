package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatDisclosureDomTest {
    @TempDir Path directory;
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void frame(Document document, double clock) {
        AisysDisclosure.frameAt(document, clock);
        document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
    }

    @Test void realCardAndToolGroupAnimateBothDirectionsAndReleaseTheirHeight() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        KnowledgeCard card = new KnowledgeCard(); card.id = "animated-card"; card.title = "完整知识卡";
        card.summary = "知识摘要与步骤。\n".repeat(16) + "CARD-LAST-LINE"; CardStore.save(card);
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            AisysChatUi.renderEntries(document, List.of(new TranscriptPlan.Tool("lookup A", "A"),
                    new TranscriptPlan.Tool("lookup B", "B")), null);
            Element group = document.getElementById("messages").getChildren().get(0);
            Element cardRow = AisysChatUi.appendCard(document, card.id);
            Element reply = AisysChatUi.appendMessage(document, "ai", "reply stays in the same DOM");
            frame(document, 0);
            double start = 1000;
            // A card is a link to the card page now, not an expanding entry (see ChatCardLinkDomTest).
            assertNull(cardRow.querySelector(".disclosure-clip"));
            for (Element entry : List.of(group)) {
                Element head = entry.querySelector(".tool-group-head");
                Element clip = entry.querySelector(".disclosure-clip");
                head.click();
                assertEquals("true", head.getAttribute("aria-expanded"));
                frame(document, start);
                frame(document, start + 90);
                double middle = clip.getBoundingClientRect().height;
                assertTrue(middle > 0, "real body has an intermediate positive height");
                Element plane = clip.querySelector(".disclosure-content");
                double alpha = Double.parseDouble(plane.getInlineStylePropertyValue("opacity"));
                assertTrue(alpha > 0 && alpha < 1, "content gradually appears while height expands");
                frame(document, start + 220);
                double full = clip.getBoundingClientRect().height;
                assertTrue(full > middle + 0.5, "intermediate frame is not already fully expanded: " + middle + " / " + full);
                assertEquals("auto", clip.getInlineStylePropertyValue("height"), "natural height after opening");
                assertSame(reply, document.getElementById("messages").getChildren().get(2));
                head.click();
                assertEquals("false", head.getAttribute("aria-expanded"));
                frame(document, start + 1000);
                frame(document, start + 1090);
                double closing = clip.getBoundingClientRect().height;
                assertTrue(closing > 0 && closing < full, "closing is visible, not an instant hide");
                assertTrue(Double.parseDouble(plane.getInlineStylePropertyValue("opacity")) < 1,
                        "closing content fades rather than disappearing in one step");
                frame(document, start + 1220);
                assertEquals("none", clip.getInlineStylePropertyValue("display"));
                assertEquals(0, clip.getBoundingClientRect().height, 0.5, "closed body occupies no layout space");
                start += 3000;
            }
            assertNull(cardRow.querySelector(".card-body"), "the transcript no longer previews the card's text");
        }
    }

    @Test void openingNestedToolKeepsOtherOutputsLazyAndAutoGroupCanGrowWithoutTruncation() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            String complete = "raw result line\n".repeat(60) + "RAW-LAST-LINE";
            AisysChatUi.renderEntries(document, List.of(new TranscriptPlan.Tool("first", complete),
                    new TranscriptPlan.Tool("second", "not loaded yet")), null);
            Element group = document.getElementById("messages").getChildren().get(0);
            Element clip = group.querySelector(".disclosure-clip");
            group.querySelector(".tool-group-head").click(); DisclosureTestFrames.finish(document);
            double before = clip.getBoundingClientRect().height;
            List<Element> tools = group.querySelectorAll(".tool-group-item");
            assertEquals("", tools.get(0).querySelector(".tool-body").getTextContent());
            tools.get(0).querySelector(".tool-head").click(); DisclosureTestFrames.finish(document);
            Element output = tools.get(0).querySelector(".tool-body");
            assertEquals(complete, output.getTextContent());
            assertEquals("", tools.get(1).querySelector(".tool-body").getTextContent());
            assertEquals("auto", clip.getInlineStylePropertyValue("height"));
            assertTrue(clip.getBoundingClientRect().height > before + 100);
            assertTrue(output.getBoundingClientRect().bottom <= clip.getBoundingClientRect().bottom + 1,
                    "open ancestor must not keep the old small height over a nested tool result");
            tools.get(0).querySelector(".tool-head").click(); DisclosureTestFrames.finish(document);
            assertEquals("none", output.getInlineStylePropertyValue("display"));
            assertEquals(complete, output.getTextContent(), "close retains the complete loaded output");
        }
    }
    @Test void movingOrClosedAncestorGatesNestedClicksButOwnHeaderCanReverse() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            AisysChatUi.renderEntries(document, List.of(new TranscriptPlan.Tool("first", "complete lazy result"),
                    new TranscriptPlan.Tool("second", "still lazy")), null);
            Element group = document.getElementById("messages").getChildren().get(0);
            Element groupHead = group.querySelector(".tool-group-head");
            Element toolHead = group.querySelector(".tool-head");
            Element output = group.querySelector(".tool-body");
            groupHead.click(); frame(document, 1000); frame(document, 1110);
            toolHead.click();
            assertEquals("false", toolHead.getAttribute("aria-expanded"), "ancestor opening gates nested action");
            assertEquals("", output.getTextContent(), "gated click must not invoke lazy loading");
            groupHead.click();
            assertEquals("false", groupHead.getAttribute("aria-expanded"), "outer header can reverse itself");
            frame(document, 1200); frame(document, 1260);
            toolHead.click();
            assertEquals("false", toolHead.getAttribute("aria-expanded"), "ancestor closing also gates nested action");
            frame(document, 1420); toolHead.click();
            assertEquals("", output.getTextContent(), "closed ancestor cannot activate hidden output");
            groupHead.click(); frame(document, 2000); frame(document, 2220);
            toolHead.click();
            assertEquals("true", toolHead.getAttribute("aria-expanded"), "settled ancestor restores nested action");
            assertEquals("complete lazy result", output.getTextContent());
            frame(document, 2300); frame(document, 2360);
            toolHead.click();
            assertEquals("false", toolHead.getAttribute("aria-expanded"), "own animated clip does not block its header");
            frame(document, 2400); frame(document, 2620);
            assertEquals("none", output.getInlineStylePropertyValue("display"));
            assertEquals("complete lazy result", output.getTextContent());
        }
    }
}
