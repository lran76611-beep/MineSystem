package com.minesystem.avatar;

import com.minesystem.client.NoticeFeed;
import com.minesystem.client.ui.AisysQuestUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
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

import static org.junit.jupiter.api.Assertions.*;

/** Real ApricityUI DOM verification of mentioned cards on HUD Notice Dock, non-clickable sidebar hygiene, and Quest Page card links. */
class KnowledgeCardReuseHudDomTest {
    private static final Path OVERLAY = Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html");
    private static final Path QUESTS_PAGE = Path.of("src/main/resources/assets/apricityui/apricity/screens/quests.html");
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
    void cleanup() {
        NoticeFeed.reset();
        Size.clearViewportOverride();
        if (previousLanguage != null) Language.inject(previousLanguage);
    }

    private static Document loadDom(Path htmlPath, String virtualPath) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Element.register(com.sighs.apricityui.element.Svg.TAG_NAME, (d, t) -> new com.sighs.apricityui.element.Svg(d));
        String html = Files.readString(htmlPath);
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
    void hudNoticeDockShowsMentionedCardWithHonestWheelHintAndNoReuseJargon(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        KnowledgeCard readCard = new KnowledgeCard();
        readCard.id = "card-read-1";
        readCard.title = "安山合金锭";
        readCard.icon = "minecraft:iron_ingot";
        CardStore.save(readCard);
        CardStore.markRead(readCard.id);

        KnowledgeCard unreadCard = new KnowledgeCard();
        unreadCard.id = "card-new-2";
        unreadCard.title = "焦炉搭建";
        CardStore.save(unreadCard);

        // Mention the already-read card after the new card so it becomes the latest entry.
        Thread.sleep(3);
        assertTrue(CardStore.markMentioned(readCard.id));
        assertEquals(CardStore.ReadState.MENTIONED, CardStore.readState(readCard.id));

        Document doc = loadDom(OVERLAY, "test/card-mentioned-dock.html");
        try (var ignored = Document.withContext(doc)) {
            HudNoticeDock dock = new HudNoticeDock();
            dock.attach();
            dock.phone(new HudNoticeDock.Phone(1018, 360, 250, 348, true, false, 1));
            for (long t = 1000L; t <= 15000L; t += 600L) {
                dock.tick(doc, "corner-bottom-right", false, null, false, true, false, t);
            }

            assertEquals("flex", AuiDom.byId(doc, "noticeCountCard").getInlineStylePropertyValue("display"));
            assertEquals("2", AuiDom.byId(doc, "noticeNumCard").getTextContent());
            assertEquals("提及知识卡", AuiDom.byId(doc, "noticeLatestTag").getTextContent(),
                    "must use natural '提及知识卡' wording instead of developer jargon");
            assertEquals("安山合金锭", AuiDom.byId(doc, "noticeLatestTitle").getTextContent());
            String hint = AuiDom.byId(doc, "noticeLatestHint").getTextContent();
            assertTrue(hint.startsWith("按 ") && hint.endsWith(" 打开「知识卡」查看"),
                    "corner HUD must point to the radial wheel rather than pretending the sidebar is clickable: " + hint);
            assertFalse(hint.contains("点通知"), hint);
            assertFalse(hint.contains("复用"), hint);

            Element row0 = AuiDom.byId(doc, HudNoticeDock.ROW_PREFIX + "0");
            assertEquals("flex", row0.getInlineStylePropertyValue("display"));
            assertEquals("CARD", row0.getAttribute("data-kind"));
            assertEquals(HudNoticeDock.ACTION_CARD + readCard.id, row0.getAttribute("data-action"));

            // Non-clickable corner HUD sidebar must not include a fake clickable card chip.
            assertNull(AuiDom.byId(doc, "pinTaskCard"));

            // Reading the mentioned card removes it from the dock cleanly.
            assertTrue(CardStore.markRead(readCard.id));
            for (long t = 16000L; t <= 20000L; t += 600L) {
                dock.tick(doc, "corner-bottom-right", false, null, false, true, false, t);
            }
            assertEquals("1", AuiDom.byId(doc, "noticeNumCard").getTextContent());
        }
    }

    @Test
    void questPageRendersOneClickCardLinksForExplicitIdsAndProseMentions(@TempDir Path dir) throws Exception {
        CardStore.init(dir.resolve("cards").toFile());
        KnowledgeCard explicitCard = new KnowledgeCard();
        explicitCard.id = "card-exp-1";
        explicitCard.title = "安山机壳配方";
        CardStore.save(explicitCard);

        KnowledgeCard proseCard = new KnowledgeCard();
        proseCard.id = "card-prose-2";
        proseCard.title = "找矿脉与挖矿（原始人，起洞！！）";
        CardStore.save(proseCard);

        QuestStore store = QuestStore.load(dir.resolve("quests").toFile());
        Quest q1 = new Quest("q_1", "制作安山机壳", "先准备去皮原木和安山合金", "ai", "");
        q1.cardIds = List.of("card-exp-1");
        q1.steps.add(new Step("s1", "collect", "minecraft:oak_log", 4, "准备原木"));
        store.put(q1);

        Quest q2 = new Quest("q_2", "探矿挖粗矿", "详见知识卡「找矿脉与挖矿（原始人，起洞！！）」。", "ai", "");
        q2.steps.add(new Step("s1", "collect", "minecraft:raw_iron", 16, "挖粗铁"));
        store.put(q2);

        Document doc = loadDom(QUESTS_PAGE, "test/card-reuse-quests.html");
        try (var ignored = Document.withContext(doc)) {
            AisysQuestUi.render(doc, store, id -> null);
            List<Element> chips = doc.querySelectorAll(".card-link");
            assertEquals(2, chips.size(), "both explicit cardIds and prose-mentioned cards must render 1-click links");
            List<String> ids = chips.stream().map(e -> e.getAttribute("data-card-id")).toList();
            assertTrue(ids.containsAll(List.of("card-exp-1", "card-prose-2")), "rendered card ids: " + ids);
        }
    }
}
