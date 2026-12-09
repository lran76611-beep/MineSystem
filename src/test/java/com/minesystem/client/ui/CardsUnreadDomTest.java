package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The card page marks unread cards plainly, and the chat links to a card instead of previewing it. */
class CardsUnreadDomTest {
    @TempDir Path temp;
    private net.minecraft.locale.Language previousLanguage;

    @BeforeEach
    void prepare() throws Exception {
        previousLanguage = net.minecraft.locale.Language.getInstance();
        var translations = com.google.gson.JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"))).getAsJsonObject();
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
        CardStore.init(temp.resolve("cards").toFile());
        AisysCardsUi.clearTags();
        AisysCardsUi.setQuery("");
        AisysCardsUi.resetVisit();
        AisysCardsUi.select(null);
    }

    @AfterEach
    void restore() {
        AisysCardsUi.resetVisit();
        AisysCardsUi.select(null);
        net.minecraft.locale.Language.inject(previousLanguage);
    }

    private static KnowledgeCard save(String id, String title) throws Exception {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.title = title;
        card.summary = "摘要";
        CardStore.save(card);
        Thread.sleep(3);
        return card;
    }

    @Test void unreadCardsComeFirstWithATagTheBarCountsThemAndTheFilterKeepsOnlyThem() throws Exception {
        save("read-one", "读过的卡");
        CardStore.markAllRead();
        save("new-one", "新的卡");
        save("changed", "改过的卡");
        CardStore.markRead("changed");
        Thread.sleep(3);
        KnowledgeCard changed = CardStore.get("changed");
        changed.summary = "新的摘要";
        CardStore.save(changed);

        Document document = ScreenThemeDomTest.parsedPage("cards", 854);
        try (var context = Document.withContext(document)) {
            AisysCardsUi.bindControls(document);
            AisysCardsUi.render(document, "");
            List<Element> rows = document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row");
            assertEquals(3, rows.size());
            assertEquals("updated", rows.get(0).getAttribute("data-unread"), "most recently changed unread card first");
            assertEquals("new", rows.get(1).getAttribute("data-unread"));
            assertNull(rows.get(2).getAttribute("data-unread"));
            assertEquals("更新", rows.get(0).querySelector(".row-flag").getTextContent());
            assertEquals("新", rows.get(1).querySelector(".row-flag").getTextContent());
            assertEquals("bold", rows.get(1).querySelector(".row-title").getInlineStylePropertyValue("font-weight"));
            assertNull(rows.get(2).querySelector(".row-flag"));
            assertNotNull(rows.get(2).querySelector(".row-date"), "a read card keeps its date");

            Element count = document.getElementById(AisysCardsUi.UNREAD_COUNT_ID);
            assertEquals("2 张未读", count.getTextContent());
            assertEquals("flex", count.getInlineStylePropertyValue("display"));
            assertNotNull(document.getElementById("detailUpdated"), "the changed card says it changed");

            document.getElementById(AisysCardsUi.UNREAD_FILTER_ID).click();
            AisysCardsUi.render(document, "");
            assertTrue(AisysCardsUi.unreadOnly());
            assertEquals(2, document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row").size());

            document.getElementById(AisysCardsUi.MARK_ALL_READ_ID).click();
            AisysCardsUi.render(document, "");
            assertFalse(AisysCardsUi.unreadOnly(), "nothing unread leaves the filter");
            assertEquals("none", count.getInlineStylePropertyValue("display"));
            assertTrue(document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".row-flag").isEmpty());
        }
    }

    @Test void aCardOpenedFromElsewhereSaysWhereFrom() throws Exception {
        save("linked", "链接的卡");
        AisysCardsUi.setOrigin("聊天记录");
        AisysCardsUi.select("linked");
        Document document = ScreenThemeDomTest.parsedPage("cards", 854);
        try (var context = Document.withContext(document)) {
            AisysCardsUi.render(document, "");
            assertEquals("来自：聊天记录", document.getElementById("detailOrigin").getTextContent());
        }
    }

    @Test void theDwellRuleNeedsTheSameCardForASecond() {
        assertFalse(com.minesystem.client.AisysCardsScreen.dwellComplete("a", "a", 0, 999));
        assertTrue(com.minesystem.client.AisysCardsScreen.dwellComplete("a", "a", 0, 1000));
        assertFalse(com.minesystem.client.AisysCardsScreen.dwellComplete("a", "b", 0, 5000));
        assertFalse(com.minesystem.client.AisysCardsScreen.dwellComplete(null, null, 0, 5000));
    }

    @Test void theChatShowsACardAsALinkWithItsUnreadTag() throws Exception {
        save("chat-card", "聊天里的卡");
        Document document = ScreenThemeDomTest.page("chat", 854);
        try (var context = Document.withContext(document)) {
            Element row = AisysChatUi.appendCard(document, "chat-card");
            assertEquals("link", row.getAttribute("role"));
            assertNull(row.querySelector(".card-body"), "no preview of the card's text");
            assertNull(row.querySelector(".disclosure-clip"));
            assertEquals("新", row.querySelector(".card-flag").getTextContent());
            assertEquals("查看 ›", row.querySelector(".card-go").getTextContent());
            assertEquals(CardStore.ReadState.NEW, CardStore.readState("chat-card"), "seeing the row is not reading the card");
            CardStore.markRead("chat-card");
            Element again = AisysChatUi.appendCard(document, "chat-card");
            assertNull(again.querySelector(".card-flag"));
        }
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysCardsScreen.java"));
        assertFalse(screen.contains("CardStore.markRead();"), "opening the library no longer reads every card");
        assertTrue(screen.contains("minecraft.setScreen(new AisysChatScreen())"), "closing returns to the conversation");
    }

    @Test void mentionedCardFloatsToTopShowsMentionedTagAndBannerAndClearsOnRead() throws Exception {
        KnowledgeCard older = save("card-old", "较早读过的卡");
        KnowledgeCard later = save("card-later", "较晚读过的卡");
        CardStore.markAllRead();
        assertEquals(0, CardStore.unreadCount());

        // Companion mentions the older card: it must float to row #0 with "提及" tag and banner.
        assertTrue(CardStore.markMentioned(older.id));
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState(older.id));
        assertEquals(1, CardStore.mentionedCount());

        Document document = ScreenThemeDomTest.parsedPage("cards", 854);
        try (var context = Document.withContext(document)) {
            AisysCardsUi.bindControls(document);
            AisysCardsUi.render(document, "");
            List<Element> rows = document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row");
            assertEquals(2, rows.size());
            assertEquals(older.id, rows.get(0).getAttribute("data-card-id"), "mentioned card floats to row #0");
            assertEquals("mentioned", rows.get(0).getAttribute("data-unread"));
            assertEquals("提及", rows.get(0).querySelector(".row-flag").getTextContent());
            assertNull(rows.get(1).getAttribute("data-unread"));
            assertNotNull(document.getElementById("detailMentioned"), "detail pane explains why this card is highlighted");
            assertEquals("系统刚才提到了这张知识卡。", document.getElementById("detailMentioned").getTextContent());
            assertEquals(Long.toString(CardStore.activityAt(older)),
                    document.getElementById(AisysCardsUi.DETAIL_ID).getAttribute("data-card-revision"),
                    "dwell revision tracks activityAt so reading clears MENTIONED");

            // Chat transcript row also shows the sage "提及" tag.
            Document chatDoc = ScreenThemeDomTest.page("chat", 854);
            try (var chatCtx = Document.withContext(chatDoc)) {
                Element chatRow = AisysChatUi.appendCard(chatDoc, older.id);
                assertEquals("提及", chatRow.querySelector(".card-flag").getTextContent());
                assertEquals("mentioned", chatRow.querySelector(".card-flag").getAttribute("data-unread"));
            }

            // Reading the card clears MENTIONED -> READ and removes the banner and row flag.
            assertTrue(CardStore.markRead(older.id));
            AisysCardsUi.render(document, "");
            assertNull(document.getElementById("detailMentioned"));
            assertTrue(document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".row-flag").isEmpty());
        }
    }
}
