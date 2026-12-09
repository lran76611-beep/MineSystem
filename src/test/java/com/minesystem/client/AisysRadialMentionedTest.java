package com.minesystem.client;

import com.minesystem.client.ui.AisysCardsUi;
import com.minesystem.client.ui.AisysRadialUi;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import net.minecraft.locale.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies radial wheel badges, hub copy, and auto-selection for MENTIONED knowledge cards. */
class AisysRadialMentionedTest {
    private static final Path RADIAL_PAGE = Path.of("src/main/resources/assets/apricityui/apricity/screens/radial.html");
    private Language previousLanguage;

    @BeforeEach
    void injectChineseLang() throws Exception {
        previousLanguage = Language.getInstance();
        JsonObject translations = JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/minesystem/lang/zh_cn.json"))).getAsJsonObject();
        Language.inject(new Language() {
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
    }

    @AfterEach
    void restore() {
        Size.clearViewportOverride();
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.select(null);
        if (previousLanguage != null) Language.inject(previousLanguage);
    }

    private static Document loadRadialDom(String virtualPath) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Element.register(com.sighs.apricityui.element.Svg.TAG_NAME, (d, t) -> new com.sighs.apricityui.element.Svg(d));
        String html = Files.readString(RADIAL_PAGE);
        HTML.putTemple(virtualPath, html);
        Document doc = new Document(virtualPath, false);
        try (var ignored = Document.withContext(doc)) {
            doc.applyViewport(false);
            var parsed = HTML.create(doc, virtualPath);
            assertNotNull(parsed);
            doc.documentElement = parsed.documentElement();
            doc.head = parsed.head();
            doc.body = parsed.body();
            if (html.contains("<style>")) {
                String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/tokens.css"))
                        + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
                CSS.readCSS(css, doc.CSSCache, "test://" + virtualPath, new Size(1280, 720));
            }
            doc.rebuildSelectorIndex();
        }
        return doc;
    }

    @Test
    void hubCaptionDistinguishesMentionedOnlyMixedAndFreshUnreadCards() {
        assertEquals("提及 1 张知识卡", AisysRadialScreen.cardsCenterBadgeText(1, 1));
        assertEquals("2 张未读 · 1 张提及", AisysRadialScreen.cardsCenterBadgeText(3, 1));
        assertEquals("2 张未读知识卡", AisysRadialScreen.cardsCenterBadgeText(2, 0));
        assertEquals("", AisysRadialScreen.cardsCenterBadgeText(0, 0));
    }

    @Test
    void radialWheelBadgeUsesSageMentionedTintAndResetsForUnreadOrEmpty() throws Exception {
        List<AisysRadialUi.Item> items = AisysRadial.ENTRIES.stream()
                .map(entry -> new AisysRadialUi.Item(entry.id(), entry.id())).toList();
        AisysRadialUi ui = new AisysRadialUi(items, id -> null, () -> null);
        Document doc = loadRadialDom("test/radial-mentioned-badge.html");
        try (var ignored = Document.withContext(doc)) {
            ui.build(doc, AisysRadial.wheel(1280, 720));
            Element cardsNode = doc.querySelector(".node[data-id=\"cards\"]");
            assertNotNull(cardsNode);
            Element badge = cardsNode.querySelector(".badge");
            assertNotNull(badge);

            // Day theme: mentioned-only cards show daylight sage badge (#3E8866) and data-badge-kind="mentioned".
            ui.paintBadges(doc, AisysRadial.badgeCounts(Map.of("cards", 1)), AisysRadial::badgeLabel, 1);
            assertEquals("flex", badge.getInlineStylePropertyValue("display"));
            assertEquals("1", badge.getTextContent());
            assertEquals("mentioned", badge.getAttribute("data-badge-kind"));
            assertEquals("#3E8866", badge.getInlineStylePropertyValue("background"));

            // Night theme: mentioned-only cards show night sage badge (#5FA886), mixed uses night amber (#D9A441).
            doc.documentElement.getClassList().add("theme-dark");
            ui.paintBadges(doc, AisysRadial.badgeCounts(Map.of("cards", 1)), AisysRadial::badgeLabel, 1);
            assertEquals("#5FA886", badge.getInlineStylePropertyValue("background"));

            ui.paintBadges(doc, AisysRadial.badgeCounts(Map.of("cards", 2)), AisysRadial::badgeLabel, 1);
            assertEquals("2", badge.getTextContent());
            assertEquals("unread", badge.getAttribute("data-badge-kind"));
            assertEquals("#D9A441", badge.getInlineStylePropertyValue("background"));

            // Reading all cards hides the badge cleanly.
            ui.paintBadges(doc, AisysRadial.badgeCounts(Map.of("cards", 0)), AisysRadial::badgeLabel, 0);
            assertEquals("none", badge.getInlineStylePropertyValue("display"));
            assertNull(badge.getAttribute("data-badge-kind"));
        }
    }

    @Test
    void openingCardsFromWheelAutoSelectsMostRecentlyMentionedCardAndClearsFilters(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        KnowledgeCard cardA = new KnowledgeCard();
        cardA.id = "card-a";
        cardA.title = "旧卡片 A";
        CardStore.save(cardA);
        Thread.sleep(3);
        KnowledgeCard cardB = new KnowledgeCard();
        cardB.id = "card-b";
        cardB.title = "旧卡片 B";
        CardStore.save(cardB);
        CardStore.markAllRead();

        // Simulate earlier browsing leaving filters and selection on card-b.
        AisysCardsUi.setQuery("不匹配的关键词");
        AisysCardsUi.setTagSelected("mod:Other", true);
        AisysCardsUi.select("card-b");

        // Companion mentions card-a.
        assertTrue(CardStore.markMentioned("card-a"));
        AisysRadial.prepareCardsSelectionForWheel();

        assertEquals("card-a", AisysCardsUi.selected(),
                "opening Cards from the radial wheel must land directly on the mentioned card");
        assertEquals("", AisysCardsUi.query(), "stale search query must be cleared so the mentioned card is visible");
        assertTrue(AisysCardsUi.selectedTags().isEmpty(), "stale tag filters must be cleared");
    }
}
