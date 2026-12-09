package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.element.Svg;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class NativeChatIconsTest {
    @TempDir Path directory;
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void dayAndMoonAreNativeVectorsAndSwitchWithoutDestroyingTheirNodes() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            Element button = document.getElementById("themeToggle");
            Element day = button.querySelector(".theme-day"), moon = button.querySelector(".theme-night");
            assertInstanceOf(Svg.class, day);
            assertInstanceOf(Svg.class, moon);
            assertNotNull(day.querySelector("circle"));
            assertNotNull(moon.querySelector("path"));
            for (boolean night : new boolean[]{true, false, true, false}) {
                AisysPageTheme.apply(document, night);
                document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
                assertTrue(button.getTextContent().isBlank(), "no visible day/night words");
                assertSame(day, button.querySelector(".theme-day"));
                assertSame(moon, button.querySelector(".theme-night"));
                assertEquals(night ? "none" : "block", day.getComputedStyle().get("display"));
                assertEquals(night ? "block" : "none", moon.getComputedStyle().get("display"));
                Element visible = night ? moon : day;
                assertTrue(visible.getBoundingClientRect().width > 0);
                assertEquals(button.getAttribute("aria-label"), button.getAttribute("title"));
                assertFalse(button.getAttribute("aria-label").isBlank());
            }
            assertNull(document.getElementById("webChatToggle"));
            assertFalse(Files.readString(Path.of("src/main/java/com/minesystem/client/AisysChatScreen.java"))
                    .contains("getElementById(\"webChatToggle\")"), "removed UI cannot still bind a trial action");
        }
    }

    @Test void cardsGroupsAndIndividualToolsUseImageChevronsNotExpandWords() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        KnowledgeCard card = new KnowledgeCard(); card.id = "chevron-card"; card.title = "真实知识卡"; card.summary = "完整摘要";
        CardStore.save(card);
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            AisysChatUi.renderEntries(document, List.of(new TranscriptPlan.Tool("lookup A", "A"),
                    new TranscriptPlan.Tool("lookup B", "B")), null);
            Element group = document.getElementById("messages").getChildren().get(0);
            Element single = AisysChatUi.appendToolStatus(document, "lookup", false, "完整输出");
            Element cardRow = AisysChatUi.appendCard(document, card.id);
            for (Element head : List.of(group.querySelector(".tool-group-head"),
                    group.querySelector(".tool-head"), single.querySelector(".tool-head"))) {
                Element icon = head.querySelector(".disclosure-chevron");
                assertInstanceOf(Svg.class, icon);
                assertNotNull(icon.querySelector("path"));
                assertEquals("M 6 3 L 11 8 L 6 13", icon.querySelector("path").getAttribute("d"));
                assertEquals("true", icon.getAttribute("aria-hidden"));
                assertTrue(icon.getTextContent().isBlank(), "vector, not an expand/collapse word or font glyph");
                assertEquals("false", head.getAttribute("aria-expanded"));
            }
            assertEquals("", group.querySelector(".tool-body").getTextContent(), "icons do not materialize lazy output");
            assertEquals("", single.querySelector(".tool-body").getTextContent());
            assertEquals("真实知识卡", cardRow.querySelector(".card-title").getTextContent());
            assertNull(cardRow.querySelector(".disclosure-chevron"), "a card row is a link, with no expand chevron");
            assertNotNull(cardRow.querySelector(".card-go"));
        }
    }
}
