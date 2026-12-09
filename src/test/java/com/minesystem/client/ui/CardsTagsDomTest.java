package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.CardTags;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.element.Input;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.event.KeyEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.style.Text;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the actual card page DOM, AUI key events, and the shipped native styles. */
class CardsTagsDomTest {
    @TempDir Path directory;
    private final List<Document> documents = new ArrayList<>();
    private Language previousLanguage;
    private Consumer<Boolean> shareCompletion;
    private boolean shareAccepted = true;

    @BeforeEach
    void reset() throws Exception {
        Element.register("INPUT", (document, tag) -> new Input(document));
        previousLanguage = Language.getInstance();
        useLanguage("zh_cn");
        AisysCardsUi.select("__cards_tag_reset__");
        AisysCardsUi.select(null);
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.resetTagExpansion();
        AisysCardsUi.onRepaint(null);
        CardStore.init(directory.resolve("cards").toFile());
        AisysCardsUi.setActions(new AisysCardsUi.Actions() {
            public boolean ask(KnowledgeCard card) { return false; }
            public boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
                shareCompletion = completion;
                return shareAccepted;
            }
            public boolean delete(String id) { return CardStore.delete(id); }
        });
    }

    private void useLanguage(String locale) throws Exception {
        var translations = com.google.gson.JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/minesystem/lang/" + locale + ".json"))).getAsJsonObject();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                    net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(),
                        net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    @AfterEach
    void cleanup() {
        for (Document document : documents) {
            AisysCardsUi.stopDetailReveal(document);
            if (!document.isDisposed()) document.disposeLifecycle();
        }
        if (previousLanguage != null) Language.inject(previousLanguage);
        AisysCardsUi.select("__cards_tag_reset__");
        AisysCardsUi.select(null);
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.resetTagExpansion();
        AisysCardsUi.onRepaint(null);
        AisysCardsUi.resetActions();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private Document page(int width) throws Exception {
        return page(width, 360);
    }

    private Document page(int width, int height) throws Exception {
        Document document = ScreenThemeDomTest.page("cards", width, height);
        documents.add(document);
        AisysCardsUi.onRepaint(() -> render(document));
        try (var context = Document.withContext(document)) {
            AisysCardsUi.bindControls(document);
            AisysCardsUi.render(document, AisysCardsUi.query());
        }
        return document;
    }

    private static void render(Document document) {
        if (document == null || document.isDisposed()) return;
        try (var context = Document.withContext(document)) {
            AisysCardsUi.render(document, AisysCardsUi.query());
        }
    }

    private static void commit(Document document) {
        document.flushPendingStyleUpdates();
        try (var context = Document.withContext(document)) {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        }
    }

    private static void scrollTo(Document document, Element element, double target) {
        try (var context = Document.withContext(document)) {
            element.setScrollTop(target);
            for (int frame = 0; frame < 2048; frame++) {
                if (!document.stepScrollRender()) break;
            }
            assertEquals(element.getTargetScrollTop(), element.getScrollTop(), 0.2,
                    "native sidebar scrolling settles");
            commit(document);
        }
    }

    private static KnowledgeCard save(String id, String title, String kind, String... tags) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.title = title;
        card.kind = kind;
        card.tags = new ArrayList<>(List.of(tags));
        card.createdAt = id.charAt(0);
        return CardStore.save(card);
    }

    private static Element input(Document document) {
        return AuiDom.byId(document, AisysCardsUi.SEARCH_ID);
    }

    private static Element tagChip(Document document, String tag) {
        Element chip = AuiDom.byId(document, AisysCardsUi.TAGS_ID)
                .querySelector(".tag-chip[data-tag='" + CardTags.key(tag) + "']");
        assertNotNull(chip, "tag chip " + tag);
        return chip;
    }

    private static List<Element> rows(Document document) {
        return AuiDom.byId(document, AisysCardsUi.CARDS_ID).querySelectorAll(".card-row");
    }

    private static void search(Document document, String value) {
        AuiDom.setControlValue(input(document), value);
        input(document).dispatchEvent(new Event(input(document), "input", true));
    }

    private static void key(Document document, int keyCode) {
        KeyEvent.triggerEvent(document, "keydown", keyCode, 0, 0, false, KeyEvent.Source.INPUT_EVENT);
    }

    private static String localized(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    private static Element moreButton(Document document, String group) {
        for (Element button : AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".group-more")) {
            if (group.equals(button.getAttribute("data-group"))) return button;
        }
        return null;
    }

    private static Element selectedChip(Document document, String tag) {
        return AuiDom.byId(document, "selectedTags")
                .querySelector(".selected-chip[data-tag='" + CardTags.key(tag) + "']");
    }

    @Test
    void groupsCountsAndDefaultSixAreStableAndExpansionSurvivesRebuilds() throws Exception {
        save("a", "Many tags", "item", "mod:Create", "alpha", "bravo", "charlie", "delta",
                "echo", "foxtrot", "golf", "golf");
        save("b", "Shared tag", "item", "mod:Create", "golf");
        Document wide = page(1000);

        List<String> groupLabels = AuiDom.byId(wide, AisysCardsUi.TAGS_ID).querySelectorAll(".group-label")
                .stream().map(Element::getTextContent).toList();
        assertEquals(List.of("分类", "模组", "其他"), groupLabels);
        Element otherRow = AuiDom.byId(wide, AisysCardsUi.TAGS_ID).querySelectorAll(".tag-group-row").get(2);
        List<Element> ordinary = otherRow.querySelectorAll(".tag-chip");
        assertEquals(6, ordinary.size(), "only six unselected topic tags show by default");
        assertEquals("golf", ordinary.get(0).querySelector(".tag-chip-value").getTextContent());
        assertEquals("2", ordinary.get(0).querySelector(".tag-count").getTextContent(),
                "a repeated tag counts once per card, but across both cards");
        assertEquals("还有 1 个", moreButton(wide, "other").getTextContent());

        moreButton(wide, "other").click();
        assertEquals(7, AuiDom.byId(wide, AisysCardsUi.TAGS_ID)
                .querySelectorAll(".tag-group-row").get(2).querySelectorAll(".tag-chip").size());
        assertEquals("收起", moreButton(wide, "other").getTextContent());
        moreButton(wide, "other").click();
        assertEquals(6, AuiDom.byId(wide, AisysCardsUi.TAGS_ID)
                .querySelectorAll(".tag-group-row").get(2).querySelectorAll(".tag-chip").size());

        AisysCardsUi.setTagSelected("golf", true);
        render(wide);
        assertNotNull(tagChip(wide, "golf"), "selected tags stay visible in the collapsed group");
        assertEquals("其他", selectedChip(wide, "golf").querySelector(".tag-chip-group").getTextContent());
        assertEquals("golf", selectedChip(wide, "golf").querySelector(".tag-chip-value").getTextContent());
        assertNotNull(selectedChip(wide, "golf").querySelector(".selected-remove"));

        AisysCardsUi.setTagSelected("foxtrot", true);
        render(wide);
        assertEquals(7, AuiDom.byId(wide, AisysCardsUi.TAGS_ID)
                .querySelectorAll(".tag-group-row").get(2).querySelectorAll(".tag-chip").size());
        assertNotNull(tagChip(wide, "foxtrot"), "a selected rare tag remains visible outside the top six");
        assertNull(moreButton(wide, "other"), "selected rare visibility reduces the hidden count");

        AisysCardsUi.clearTags();
        render(wide);
        moreButton(wide, "other").click();
        Document narrow = page(360);
        assertEquals(7, AuiDom.byId(narrow, AisysCardsUi.TAGS_ID)
                .querySelectorAll(".tag-group-row").get(2).querySelectorAll(".tag-chip").size(),
                "group expansion is state, not a property of the current DOM or viewport");
        assertEquals(2, rows(narrow).size());

    }

    @Test
    void suggestionsAreCountSortedCappedAtEightAndClickClearsAndRefocusesSearch() throws Exception {
        for (int i = 0; i < 9; i++) save("c" + (char) ('a' + i), "Plain card " + i,
                "item", "mod:Create", "blue" + i);
        save("z", "Another blue card", "item", "mod:Create", "blue0");
        save("zz", "Unsafe value", "item", "mod:Create", "<script>alert(1)</script>");
        Document document = page(1000);

        search(document, "BLUE");
        List<Element> suggestions = AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".suggestion");
        assertEquals(8, suggestions.size());
        assertEquals("blue0", suggestions.get(0).getAttribute("data-tag"));
        assertEquals("2", suggestions.get(0).querySelector(".tag-count").getTextContent());
        assertEquals("blue", suggestions.get(0).querySelector(".tag-match").getTextContent());
        assertTrue(AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".tag-group-row")
                .stream().allMatch(row -> row.getClassList().contains("suggestion-row")),
                "search suggestions replace ordinary group rows");
        assertEquals(10, rows(document).size(), "query and tag suggestion view do not narrow the library by themselves");

        suggestions.get(0).click();
        assertEquals(List.of("blue0"), AisysCardsUi.selectedTags().stream().map(CardTags::key).toList());
        assertEquals("", AisysCardsUi.query());
        assertEquals("", input(document).getValue());
        assertSame(input(document), document.getFocusedElement());
        assertEquals(2, rows(document).size());

        search(document, "<script>");
        Element unsafe = null;
        for (Element candidate : AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".suggestion")) {
            if (candidate.getAttribute("data-tag").contains("<script>")) unsafe = candidate;
        }
        assertNotNull(unsafe);
        assertNull(AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelector("script"),
                "value highlighting is built from text nodes, never parsed as markup");
        assertTrue(unsafe.getTextContent().contains("<script>alert(1)</script>"));
    }

    @Test
    void suggestionSearchMatchesLocalizedGroupAndValueAndLocalizedTagsFilterCards() throws Exception {
        save("m", "Mechanic note", "mechanic", "mod:Create", "rotation");
        save("i", "Item note", "item", "mod:Create", "rotation");
        Document document = page(1000);

        search(document, "机制");
        assertEquals(List.of("Mechanic note"), rows(document).stream()
                .map(row -> row.querySelector(".row-title").getTextContent()).toList());
        Element category = AuiDom.byId(document, AisysCardsUi.TAGS_ID)
                .querySelector(".tag-chip[data-tag='category:mechanic']");
        assertNotNull(category, "the displayed localized category value is searchable and suggested");
        assertEquals("机制", category.querySelector(".tag-match").getTextContent());

        search(document, "模组");
        assertTrue(AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".suggestion").stream()
                .anyMatch(chip -> chip.getAttribute("data-tag").equals("mod:create")),
                "a localized group name also matches all of its values");
        Element mod = AuiDom.byId(document, AisysCardsUi.TAGS_ID)
                .querySelector(".tag-chip[data-tag='mod:create']");
        assertEquals("模组", mod.querySelector(".tag-chip-group .tag-match").getTextContent());
    }

    @Test
    void tagSelectionAndTextAreAndFiltersAndEachSelectedFacetCanBeRemoved() throws Exception {
        save("a", "Wood reference", "item", "mod:Create", "alpha", "beta");
        save("b", "Wood common", "item", "mod:Create", "alpha");
        save("c", "Stone reference", "item", "mod:Create", "beta");
        Document document = page(1000);

        tagChip(document, "alpha").click();
        tagChip(document, "beta").click();
        assertEquals(List.of("Wood reference"), rows(document).stream()
                .map(row -> row.querySelector(".row-title").getTextContent()).toList(),
                "multiple selected topics in the same group intersect by exact identity");
        search(document, "Stone");
        assertTrue(rows(document).isEmpty(), "query further intersects the selected tag set");
        assertNotNull(AuiDom.byId(document, AisysCardsUi.CARDS_ID).querySelector("#emptyClearAll"));

        search(document, "");
        selectedChip(document, "alpha").querySelector(".selected-remove").click();
        assertEquals(List.of("beta"), AisysCardsUi.selectedTags().stream().map(CardTags::key).toList());
        assertEquals(2, rows(document).size());
        selectedChip(document, "beta").querySelector(".selected-remove").click();
        assertTrue(AisysCardsUi.selectedTags().isEmpty());
        assertEquals(3, rows(document).size());
    }

    @Test
    void clearAndEmptyStateClearBothQueryAndSelectionIncludingTheInputValue() throws Exception {
        save("a", "Blue note", "item", "mod:Create", "blue");
        save("b", "Other note", "note", "mod:Other", "other");
        Document document = page(1000);
        AisysCardsUi.setTagSelected("blue", true);
        search(document, "no match");
        assertTrue(rows(document).isEmpty());
        AuiDom.byId(document, "emptyClearAll").click();
        assertEquals("", AisysCardsUi.query());
        assertEquals("", input(document).getValue());
        assertTrue(AisysCardsUi.selectedTags().isEmpty());
        assertEquals(2, rows(document).size());

        AisysCardsUi.setTagSelected("blue", true);
        search(document, "Blue");
        AuiDom.byId(document, AisysCardsUi.CLEAR_TAGS_ID).click();
        assertEquals("", AisysCardsUi.query());
        assertEquals("", input(document).getValue());
        assertTrue(AisysCardsUi.selectedTags().isEmpty());
        assertEquals(2, rows(document).size());
    }

    @Test
    void focusedNativeKeyEventsSupportEnterBackspaceEscapeAndImeWithoutEatingTyping() throws Exception {
        save("a", "Tea note", "item", "mod:Create", "tea");
        save("b", "Herbal note", "item", "mod:Create", "herbal");
        Document document = page(1000);
        Element search = input(document);
        search.focus();

        search(document, "tea");
        search.focus();
        key(document, GLFW.GLFW_KEY_ENTER);
        assertEquals(List.of("tea"), AisysCardsUi.selectedTags().stream().map(CardTags::key).toList());
        assertEquals("", search.getValue());
        assertSame(search, document.getFocusedElement());

        AisysCardsUi.setTagSelected("herbal", true);
        render(document);
        search.focus();
        key(document, GLFW.GLFW_KEY_BACKSPACE);
        assertEquals(List.of("tea"), AisysCardsUi.selectedTags().stream().map(CardTags::key).toList(),
                "empty-input Backspace removes only the last selected facet");
        key(document, GLFW.GLFW_KEY_A);
        assertEquals("", AisysCardsUi.query(), "ordinary focused-field keys remain ordinary input events");

        search(document, "herbal");
        search.focus();
        search.dispatchEvent(new Event(search, "compositionstart", true));
        key(document, GLFW.GLFW_KEY_ENTER);
        assertEquals("herbal", AisysCardsUi.query(), "Enter during IME composition must not select a suggestion");
        assertEquals(List.of("tea"), AisysCardsUi.selectedTags().stream().map(CardTags::key).toList());
        assertTrue(AisysCardsUi.isSearchComposing());
        key(document, GLFW.GLFW_KEY_ESCAPE);
        assertEquals("herbal", AisysCardsUi.query(), "Escape during IME composition leaves composition text alone");
        assertEquals("herbal", search.getValue());
        assertFalse(AisysCardsUi.consumeEscapeClear());
        search.dispatchEvent(new Event(search, "compositionend", true));
        key(document, GLFW.GLFW_KEY_ESCAPE);
        assertEquals("", AisysCardsUi.query());
        assertEquals("", search.getValue());
        assertTrue(AisysCardsUi.consumeEscapeClear(),
                "the screen consumes the focused Escape once so vanilla cannot close the page");
        assertFalse(AisysCardsUi.consumeEscapeClear());
    }

    @Test
    void deletedSelectedTagsRemainZeroCountAndRemovableAndDeleteStillNeedsTwoClicks() throws Exception {
        save("a", "Rare card", "item", "mod:Create", "rare");
        save("b", "Other card", "note", "mod:Other", "common");
        Document document = page(1000);
        tagChip(document, "rare").click();
        assertEquals(1, rows(document).size());
        Element delete = AuiDom.byId(document, AisysCardsUi.DELETE_ID);
        delete.click();
        assertNotNull(CardStore.get("a"), "first click only arms the three-second confirmation");
        delete.click();
        assertNull(CardStore.get("a"));
        assertTrue(rows(document).isEmpty());
        Element unavailable = selectedChip(document, "rare");
        assertNotNull(unavailable);
        assertEquals("0", unavailable.querySelector(".tag-count").getTextContent(),
                "the selected facet shows an accurate zero count after its last card is deleted");
        assertTrue(AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelectorAll(".tag-chip").stream()
                .noneMatch(chip -> chip.getAttribute("data-tag").equals("rare")),
                "a missing tag is represented only by the removable selected facet");
        unavailable.querySelector(".selected-remove").click();
        assertTrue(AisysCardsUi.selectedTags().isEmpty());
        assertEquals(1, rows(document).size());
    }

    private static boolean overlaps(Element first, Element second) {
        var a = first.getBoundingClientRect();
        var b = second.getBoundingClientRect();
        return Math.min(a.right, b.right) - Math.max(a.left, b.left) > 1
                && Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > 1;
    }

    private static void assertContained(Element child, Element parent, String context) {
        var inner = child.getBoundingClientRect();
        var outer = parent.getBoundingClientRect();
        assertTrue(inner.width > 0 && inner.height > 0, context + " has measurable content");
        assertTrue(inner.left >= outer.left - 1 && inner.right <= outer.right + 1
                && inner.top >= outer.top - 1 && inner.bottom <= outer.bottom + 1,
                context + " is inside its parent: child=" + inner.left + "," + inner.top + ","
                        + inner.right + "," + inner.bottom + " parent=" + outer.left + "," + outer.top
                        + "," + outer.right + "," + outer.bottom);
        assertTextFits(child, context);
    }

    private static void assertTextFits(Element element, String context) {
        if (element.getChildren().isEmpty()) {
            Text text = Text.of(element);
            if (text.content != null && !text.content.isBlank()) {
                var wrapped = Text.wrap(element, text);
                var rect = element.getBoundingClientRect();
                assertTrue(wrapped.width() <= rect.width + 1,
                        context + " actual text width " + wrapped.width() + " fits " + rect.width);
                assertTrue(wrapped.lines().size() * text.lineHeight <= rect.height + 1,
                        context + " all text lines fit its committed height");
            }
        }
        for (Element child : element.getChildren()) assertTextFits(child, context);
    }

    private static void assertNoSiblingOverlap(List<Element> siblings, String context) {
        for (int i = 0; i < siblings.size(); i++) {
            for (int j = i + 1; j < siblings.size(); j++) {
                assertFalse(overlaps(siblings.get(i), siblings.get(j)),
                        context + " siblings overlap: " + siblings.get(i).getTextContent()
                                + " / " + siblings.get(j).getTextContent());
            }
        }
    }

    private static void assertTagParts(Element chip, String context) {
        Element group = chip.querySelector(".tag-chip-group");
        Element value = chip.querySelector(".tag-chip-value");
        Element count = chip.querySelector(".tag-count");
        assertNotNull(value, context + " value");
        assertNotNull(count, context + " count");
        List<Element> parts = new ArrayList<>();
        if (group != null) {
            assertContained(group, chip, context + " group label");
            parts.add(group);
        }
        assertContained(value, chip, context + " value");
        assertContained(count, chip, context + " count");
        parts.add(value);
        parts.add(count);
        assertNoSiblingOverlap(parts, context);
    }

    private static Element chipWithValue(Element row, String value) {
        return row.querySelectorAll(".tag-chip").stream()
                .filter(chip -> value.equalsIgnoreCase(chip.querySelector(".tag-chip-value").getTextContent()))
                .findFirst().orElse(null);
    }

    private void seedCrowdedTagFixture() {
        String noSpace64 = "z".repeat(64);
        List<String> extras = new ArrayList<>(List.of("Spice of Life: Carrot Edition", noSpace64,
                "香草农场", "boss", "Minecraft"));
        for (int i = 0; i < 22; i++) extras.add("folded-topic-" + String.format("%02d", i));
        String[] firstTopics = concat(new String[]{"frequent"}, extras.toArray(String[]::new));
        for (int i = 0; i < 17; i++) {
            String id = "u" + String.format("%02d", i);
            save(id, "Unknown record " + String.format("%02d", i), i == 0 ? "mechanic" : "note",
                    i == 0 ? firstTopics : new String[]{"frequent"});
        }
        save("tf01", "Forest record one", "structure", "mod:The Twilight Forest", "forest");
        save("tf02", "Forest record two", "structure", "mod:The Twilight Forest", "forest");
        save("ftb1", "Quest record", "note", "mod:FTB Quests", "quest");
        save("mc01", "Minecraft record", "item", "mod:Minecraft", "overworld");
    }

    @Test
    void nativeCrowdedTagTextFitsItsChipBesideShortNeighbors() throws Exception {
        seedCrowdedTagFixture();
        for (String locale : List.of("zh_cn", "en_us")) {
            useLanguage(locale);
            for (int width : List.of(1280, 360)) {
                AisysCardsUi.clearTags();
                AisysCardsUi.setQuery("");
                AisysCardsUi.resetTagExpansion();
                Document document = page(width, 720);
                commit(document);
                moreButton(document, "other").click();
                commit(document);
                Element longChip = tagChip(document, "Spice of Life: Carrot Edition");
                Element boss = tagChip(document, "boss");
                assertNotNull(longChip);
                assertNotNull(boss);
                assertEquals("Spice of Life: Carrot Edition",
                        longChip.querySelector(".tag-chip-value").getTextContent());
                assertTagParts(longChip, locale + " long topic at " + width);
                assertTagParts(boss, locale + " neighboring short topic at " + width);
                Element list = AuiDom.byId(document, AisysCardsUi.TAGS_ID)
                        .querySelectorAll(".tag-group-row").get(2).querySelector(".tag-chip-list");
                assertNoSiblingOverlap(list.querySelectorAll(".tag-chip"), "crowded topic chips");
                for (Element chip : list.querySelectorAll(".tag-chip")) {
                    assertTagParts(chip, "crowded topic " + chip.getAttribute("data-tag"));
                }
            }
        }
    }

    @Test
    void realNativeTagAndDetailTextWrapWithoutNestedScrollingAtWideAndNarrowSizes() throws Exception {
        seedCrowdedTagFixture();
        String noSpace64 = "z".repeat(64);

        for (String locale : List.of("zh_cn", "en_us")) {
            useLanguage(locale);
            String expectedMechanic = localized("minesystem.cards.category.mechanic");
            String expectedModGroup = localized("minesystem.cards.group.mod");
            for (int width : List.of(1280, 360)) {
                AisysCardsUi.clearTags();
                AisysCardsUi.setQuery("");
                AisysCardsUi.select(null);
                AisysCardsUi.resetTagExpansion();
                Document document = page(width, 720);
                commit(document);

                Element browser = AuiDom.byId(document, "tagBrowser");
                Element side = document.body.querySelector(".side");
                Element tagRoot = AuiDom.byId(document, AisysCardsUi.TAGS_ID);
                assertEquals("visible", AuiDom.byId(document, "selectedTags").getComputedStyle().get("overflow-y"));
                assertEquals("visible", tagRoot.getComputedStyle().get("overflow-y"));
                List<Element> groupRows = tagRoot.querySelectorAll(".tag-group-row");
                assertEquals(List.of(localized("minesystem.cards.group.category"), expectedModGroup,
                                localized("minesystem.cards.group.other")),
                        groupRows.stream().map(row -> row.querySelector(".group-label").getTextContent()).toList());

                Element modRow = groupRows.get(1);
                assertEquals("17", tagChip(document, "mod:unknown").querySelector(".tag-count").getTextContent());
                Element twilightMod = chipWithValue(modRow, "The Twilight Forest");
                Element ftbMod = chipWithValue(modRow, "FTB Quests");
                Element minecraftMod = chipWithValue(modRow, "Minecraft");
                assertNotNull(twilightMod);
                assertNotNull(ftbMod);
                assertNotNull(minecraftMod);
                assertEquals("2", twilightMod.querySelector(".tag-count").getTextContent());
                assertEquals("1", ftbMod.querySelector(".tag-count").getTextContent());
                assertEquals("1", minecraftMod.querySelector(".tag-count").getTextContent());

                Element otherRow = groupRows.get(2);
                assertEquals(6, otherRow.querySelectorAll(".tag-chip").size(),
                        "the default tag browser shows only its leading six facets");
                assertNotNull(moreButton(document, "other"));
                Element shortBoss = chipWithValue(otherRow, "boss");
                assertNotNull(shortBoss, "short neighboring values stay visible in the folded row");
                assertTagParts(shortBoss, "short topic chip");
                assertTrue(shortBoss.getBoundingClientRect().width < otherRow.querySelector(".tag-chip-list")
                                .getBoundingClientRect().width * 0.5,
                        "short chips remain compact rather than stretching to the row width");

                AisysCardsUi.setTagSelected(noSpace64, true);
                render(document);
                commit(document);
                Element selected = selectedChip(document, noSpace64);
                assertNotNull(selected, "selected rare topics are shown independently of the top six");
                assertEquals("1", selected.querySelector(".tag-count").getTextContent());
                assertEquals(noSpace64, selected.querySelector(".tag-chip-value").getTextContent());
                assertTagParts(selected, "selected rare topic chip");
                Element selectedFacet = tagChip(document, noSpace64);
                assertEquals("#2e3b58", selectedFacet.getComputedStyle().get("background-color").toLowerCase());
                assertEquals(0xFF9DB8E6, Box.of(selectedFacet).getBorderLeftSide().color().getValue());
                assertContained(selected.querySelector(".selected-remove"), selected, "selected remove control");
                assertNoSiblingOverlap(List.of(selected.querySelector(".tag-chip-group"),
                        selected.querySelector(".tag-chip-value"), selected.querySelector(".tag-count"),
                        selected.querySelector(".selected-remove")), "selected rare chip");
                assertEquals(7, AuiDom.byId(document, AisysCardsUi.TAGS_ID)
                        .querySelectorAll(".tag-group-row").get(2).querySelectorAll(".tag-chip").size());
                selected.querySelector(".selected-remove").click();
                commit(document);
                assertTrue(AisysCardsUi.selectedTags().isEmpty(), "the remove control toggles the exact selected tag");

                moreButton(document, "other").click();
                commit(document);
                groupRows = tagRoot.querySelectorAll(".tag-group-row");
                assertEquals(31, groupRows.get(2).querySelectorAll(".tag-chip").size(),
                        "expanded topic row exposes every persisted topic without an internal scroller");
                assertNoSiblingOverlap(groupRows, "tag group rows");
                for (Element groupRow : groupRows) {
                    assertContained(groupRow, browser, "tag group row");
                    Element list = groupRow.querySelector(".tag-chip-list");
                    assertNotNull(list);
                    Element label = groupRow.querySelector(".group-label");
                    Element stack = groupRow.querySelector(".tag-group-stack");
                    assertContained(label, groupRow, "tag group label");
                    if (stack != null) {
                        assertContained(stack, groupRow, "tag group chip stack");
                        assertNoSiblingOverlap(List.of(label, stack), "group label and chips");
                    } else {
                        assertNoSiblingOverlap(List.of(label, list), "suggestion label and chips");
                    }
                    assertEquals("visible", list.getComputedStyle().get("overflow-y"));
                    assertNoSiblingOverlap(list.querySelectorAll(".tag-chip"), "tag chips in "
                            + groupRow.querySelector(".group-label").getTextContent());
                    for (Element chip : list.querySelectorAll(".tag-chip")) {
                        assertContained(chip, list, "tag chip in its wrapping row");
                        assertTagParts(chip, "tag " + chip.getAttribute("data-tag"));
                    }
                }
                assertEquals("visible", browser.getComputedStyle().get("overflow-y"));
                assertEquals("none", browser.getComputedStyle().get("max-height"));
                assertEquals("0", groupRows.get(2).getComputedStyle().get("flex-shrink"));
                Element fullSpice = tagChip(document, "Spice of Life: Carrot Edition");
                Element fullNoSpace = tagChip(document, noSpace64);
                assertEquals("Spice of Life: Carrot Edition", fullSpice.querySelector(".tag-chip-value").getTextContent());
                assertEquals(noSpace64, fullNoSpace.querySelector(".tag-chip-value").getTextContent());
                assertEquals(64, fullNoSpace.querySelector(".tag-chip-value").getTextContent().length());
                assertNotNull(chipWithValue(groupRows.get(2), "Minecraft"),
                        "a topic named Minecraft remains honestly in the Other group");
                assertEquals("transparent", fullSpice.getComputedStyle().get("background-color"));

                search(document, "Carrot");
                commit(document);
                List<Element> suggestions = tagRoot.querySelectorAll(".suggestion");
                assertEquals(1, suggestions.size());
                Element carrot = suggestions.get(0);
                assertEquals("Carrot", carrot.querySelector(".tag-match").getTextContent());
                assertEquals("Spice of Life: Carrot Edition", carrot.querySelector(".tag-chip-value").getTextContent());
                assertTagParts(carrot, "highlighted long-value suggestion");
                assertContained(carrot.querySelector(".tag-match"), carrot.querySelector(".tag-chip-value"),
                        "highlighted substring in long suggestion value");
                List<Element> highlightParts = carrot.querySelector(".tag-chip-value").getChildren();
                for (Element part : highlightParts) assertContained(part, carrot.querySelector(".tag-chip-value"),
                        "suggestion highlight text piece");
                assertNoSiblingOverlap(highlightParts, "suggestion highlight pieces");

                search(document, expectedModGroup);
                commit(document);
                suggestions = tagRoot.querySelectorAll(".suggestion");
                assertEquals(4, suggestions.size(), "localized group labels drive tag suggestions");
                assertNoSiblingOverlap(suggestions, "localized group-label suggestions");
                for (Element suggestion : suggestions) {
                    assertTagParts(suggestion, "localized group-label suggestion");
                    Element groupMatch = suggestion.querySelector(".tag-chip-group .tag-match");
                    assertContained(groupMatch, suggestion.querySelector(".tag-chip-group"),
                            "localized highlighted group text");
                }
                assertEquals("mod:unknown", suggestions.get(0).getAttribute("data-tag"));
                assertEquals("17", suggestions.get(0).querySelector(".tag-count").getTextContent());
                assertEquals(expectedModGroup, suggestions.get(0).querySelector(".tag-chip-group .tag-match")
                        .getTextContent());
                assertTagParts(suggestions.get(0), "group-label suggestion");

                search(document, expectedMechanic);
                commit(document);
                assertEquals(List.of("Unknown record 00"), rows(document).stream()
                        .map(row -> row.querySelector(".row-title").getTextContent()).toList(),
                        "localized category values filter the real card list");
                Element mechanic = tagRoot.querySelector(".tag-chip[data-tag='category:mechanic']");
                assertNotNull(mechanic);
                assertEquals(expectedMechanic, mechanic.querySelector(".tag-match").getTextContent());
                assertTagParts(mechanic, "localized category suggestion");

                search(document, "");
                AisysCardsUi.select("u00");
                render(document);
                commit(document);
                Element detail = AuiDom.byId(document, AisysCardsUi.DETAIL_ID);
                List<Element> pills = detail.querySelectorAll(".detail-tag");
                assertEquals(30, pills.size());
                assertNoSiblingOverlap(pills, "detail metadata pills");
                for (Element pill : pills) {
                    assertContained(pill, detail.querySelector(".detail-tags"), "detail metadata pill");
                    Element group = pill.querySelector(".detail-tag-group");
                    Element value = pill.querySelector(".detail-tag-value");
                    assertContained(group, pill, "detail metadata group label");
                    assertContained(value, pill, "detail metadata value");
                    assertNoSiblingOverlap(List.of(group, value), "detail metadata pill text");
                }
                Element longPill = detail.querySelector(".detail-tag[data-tag='" + CardTags.key(noSpace64) + "']");
                assertNotNull(longPill);
                assertEquals(noSpace64, longPill.querySelector(".detail-tag-value").getTextContent());
                assertEquals(64, longPill.querySelector(".detail-tag-value").getTextContent().length(),
                        "64-character metadata remains untruncated");
                Element modPill = detail.querySelector(".detail-tag[data-tag='mod:unknown']");
                assertNotNull(modPill);
                assertTrue(modPill.getBoundingClientRect().width < detail.getBoundingClientRect().width * 0.9,
                        "short metadata remains a compact pill");
                String neutral = modPill.getComputedStyle().get("background-color").toLowerCase();
                assertEquals("#323a50", neutral);
                assertEquals("#eceef6", modPill.getComputedStyle().get("color").toLowerCase());
                assertEquals("#a3aac2", modPill.querySelector(".detail-tag-group")
                        .getComputedStyle().get("color").toLowerCase());

                Element active = rows(document).stream().filter(row -> row.getClassList().contains("active"))
                        .findFirst().orElseThrow();
                assertEquals("#242a3c", active.getComputedStyle().get("background-color").toLowerCase());
                assertEquals(0xFFD9A441, Box.of(active).getBorderLeftSide().color().getValue());
                assertEquals(0, Box.of(active).getBorderRightSide().color().getValue() >>> 24);

                assertEquals("auto", side.getComputedStyle().get("overflow-y"));
                assertEquals("visible", AuiDom.byId(document, AisysCardsUi.CARDS_ID)
                        .getComputedStyle().get("overflow-y"));
                assertNotNull(input(document));
                assertNotNull(AuiDom.byId(document, AisysCardsUi.CLEAR_TAGS_ID));
                assertTrue(side.scrollHeight > side.getBoundingClientRect().height,
                        "expanded tags and the card list scroll in the one outer sidebar, not nested tag panes");
                Element lastRow = rows(document).get(rows(document).size() - 1);
                scrollTo(document, side, side.scrollHeight);
                var visibleSide = side.getBoundingClientRect();
                var lastRowRect = lastRow.getBoundingClientRect();
                assertTrue(lastRowRect.top < visibleSide.bottom && lastRowRect.bottom > visibleSide.top,
                        "the list remains reachable at the outer sidebar's scroll end");
                scrollTo(document, side, 0);
                var searchRect = input(document).getBoundingClientRect();
                var topSide = side.getBoundingClientRect();
                assertTrue(searchRect.top >= topSide.top - 1 && searchRect.bottom <= topSide.bottom + 1,
                        "search is visible at the outer sidebar top: search=" + searchRect.top + ","
                                + searchRect.bottom + " sidebar=" + topSide.top + "," + topSide.bottom);
                var clearRect = AuiDom.byId(document, AisysCardsUi.CLEAR_TAGS_ID).getBoundingClientRect();
                assertTrue(clearRect.top >= topSide.top - 1 && clearRect.bottom <= topSide.bottom + 1,
                        "clear filters remains visible at the outer sidebar top");
            }
        }
    }

    @Test
    void explicitCardDeepLinkStillClearsFiltersBeforeSelecting() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysPanels.java"));
        String branch = source.substring(source.indexOf("PanelLink.CARDS.equals(panel)"),
                source.indexOf("} else {", source.indexOf("PanelLink.CARDS.equals(panel)")));
        int guard = branch.indexOf("if (entry != null)");
        int query = branch.indexOf("AisysCardsUi.setQuery(\"\")");
        int tags = branch.indexOf("AisysCardsUi.clearTags()");
        int select = branch.indexOf("AisysCardsUi.select(entry)");
        int screen = branch.indexOf("new AisysCardsScreen()");
        assertTrue(guard >= 0 && guard < query && query < select);
        assertTrue(tags > guard && tags < select && select < screen);
    }

    @Test
    void unicodeCaseExpansionHighlightsOriginalOffsetsWithoutThrowing() throws Exception {
        save("a", "Unicode note", "item", "mod:Create", "İX");
        Document document = page(1000);
        assertDoesNotThrow(() -> search(document, "x"));
        Element suggestion = AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelector(".suggestion");
        assertNotNull(suggestion);
        assertEquals("X", suggestion.querySelector(".tag-match").getTextContent());
        search(document, "i");
        suggestion = AuiDom.byId(document, AisysCardsUi.TAGS_ID).querySelector(".suggestion");
        assertEquals("İ", suggestion.querySelector(".tag-match").getTextContent());
    }

    @Test
    void rebuiltPageRetainsQuerySelectionAndDetailTagClicksStayIdempotent() throws Exception {
        save("a", "Iron note", "item", "mod:Create", "metal");
        save("b", "Copper note", "item", "mod:Create", "metal");
        Document original = page(1000);
        search(original, "Iron");
        Element detailMod = AuiDom.byId(original, AisysCardsUi.DETAIL_ID)
                .querySelector(".detail-tag[data-tag='mod:create']");
        detailMod.click();
        AuiDom.byId(original, AisysCardsUi.DETAIL_ID)
                .querySelector(".detail-tag[data-tag='mod:create']").click();
        assertEquals(1, AisysCardsUi.selectedTags().size());
        assertEquals("Iron", AisysCardsUi.query());
        Document rebuilt = page(360);
        assertEquals("Iron", input(rebuilt).getValue());
        assertEquals("a", AisysCardsUi.selected());
        assertEquals(1, rows(rebuilt).size());
        assertNotNull(selectedChip(rebuilt, "mod:create"));
        assertEquals("物品 · Create", rows(rebuilt).get(0).querySelector(".row-tags").getTextContent(),
                "list metadata is category/mod values only, without group prefixes or topic clutter");
    }

    @Test
    void detailRevealUsesNativeOpacityOnCompleteLogicalBlocksWithoutChangingLocalizedLayout() throws Exception {
        KnowledgeCard card = new KnowledgeCard();
        card.id = "reveal-card";
        card.tags = new ArrayList<>();
        CardStore.save(card);
        AisysCardsUi.select(card.id);

        for (String locale : List.of("en_us", "zh_cn")) {
            useLanguage(locale);
            boolean chinese = locale.equals("zh_cn");
            String title = chinese ? "完整知识卡标题会自然换行" : "A complete knowledge-card title wraps naturally";
            String summary = chinese ? "摘要会保留全部文字，并与正文一样逐块淡入。"
                    : "The complete summary stays present and fades in as a single logical block.";
            String heading = chinese ? "详细说明" : "Detailed information";
            String first = chinese ? "第一条事实完整显示！" : "First fact remains whole!";
            String second = chinese ? "第二条事实也完整显示？" : "Second fact remains whole?";
            String bulletOne = chinese ? "这条项目符号文本必须完整保留并逐步淡入。"
                    : "A complete bullet remains readable as it fades in.";
            String bulletTwo = chinese ? "第二条较长项目符号文字会在窄屏自然换行。"
                    : "A second complete bullet wraps naturally on narrow screens.";
            card.title = title;
            card.summary = summary;
            card.sections = new ArrayList<>(List.of(KnowledgeCard.Section.prose(heading,
                    first + " " + second + "\n- " + bulletOne + "\n- " + bulletTwo)));
            CardStore.save(card);

            for (int width : List.of(1280, 360)) {
                AisysCardsUi.setQuery("");
                Document document = page(width, 720);
                commit(document);
                Element detail = AuiDom.byId(document, AisysCardsUi.DETAIL_ID);
                List<Element> blocks = detail.querySelectorAll(".detail-reveal");
                assertEquals(title, detail.querySelector(".detail-title").getTextContent());
                assertEquals(summary, detail.querySelector(".detail-summary").getTextContent());
                assertEquals(heading, detail.querySelector(".section-heading").getTextContent());
                assertEquals(List.of(first, second), detail.querySelectorAll(".card-line").stream()
                        .map(Element::getTextContent).toList());
                assertEquals(List.of(bulletOne, bulletTwo), detail.querySelectorAll("li").stream()
                        .map(Element::getTextContent).toList());
                assertEquals(localized("minesystem.cards.share"),
                        AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());
                assertEquals("auto", detail.getComputedStyle().get("overflow-y"));
                assertTrue(blocks.stream().allMatch(block -> "visible".equals(
                        block.getComputedStyle().get("overflow-y"))), "content blocks do not create nested scrollers");
                for (Element block : blocks) {
                    String inlineOpacity = block.getInlineStylePropertyValue("opacity");
                    assertTrue(inlineOpacity == null || inlineOpacity.isEmpty(),
                            "Zero-FBO detail reveal must not set inline opacity");
                    assertEquals(1.0, Double.parseDouble(block.getComputedStyle().get("opacity")), 0.001);
                    assertEquals("translateY(6.000px)", block.getInlineStylePropertyValue("transform"));
                }
                List<double[]> geometry = blocks.stream().map(block -> {
                    var rect = block.getBoundingClientRect();
                    return new double[]{rect.left, rect.top, rect.width, rect.height};
                }).toList();

                AisysCardsUi.advanceDetailReveal(document, 10_000L);
                commit(document);
                assertEquals("translateY(6.000px)", blocks.get(0).getInlineStylePropertyValue("transform"));
                AisysCardsUi.advanceDetailReveal(document, 10_035L);
                commit(document);
                double mid0 = Double.parseDouble(blocks.get(0).getInlineStylePropertyValue("transform")
                        .replace("translateY(", "").replace("px)", ""));
                assertTrue(mid0 > 0.0 && mid0 < 6.0, "first block glides smoothly toward 0px");
                assertEquals("translateY(6.000px)", blocks.get(1).getInlineStylePropertyValue("transform"));
                AisysCardsUi.advanceDetailReveal(document, 10_240L);
                commit(document);
                assertEquals("translateY(0px)", blocks.get(0).getInlineStylePropertyValue("transform"));
                double mid1 = Double.parseDouble(blocks.get(1).getInlineStylePropertyValue("transform")
                        .replace("translateY(", "").replace("px)", ""));
                assertTrue(mid1 > 0.0 && mid1 < 6.0, "second block is still gliding after 35ms stagger");
                AisysCardsUi.advanceDetailReveal(document, 10_000L + (blocks.size() - 1) * 35L + 240L);
                commit(document);
                for (int i = 0; i < blocks.size(); i++) {
                    assertEquals("translateY(0px)", blocks.get(i).getInlineStylePropertyValue("transform"),
                            "all complete title/summary/heading/prose/bullet blocks finish gliding");
                    assertEquals(1.0, Double.parseDouble(blocks.get(i).getComputedStyle().get("opacity")), 0.001);
                    var rect = blocks.get(i).getBoundingClientRect();
                    assertArrayEquals(
                            new double[]{geometry.get(i)[0], geometry.get(i)[1] - 6.0, geometry.get(i)[2], geometry.get(i)[3]},
                            new double[]{rect.left, rect.top, rect.width, rect.height}, 0.05,
                            "detail reveal transform settles 6px up to exact layout geometry");
                }
            }
        }
    }

    @Test
    void detailRevealRetainsFilterProgressAndResetsForSelectionContentDocumentAndRemoval() throws Exception {
        KnowledgeCard first = new KnowledgeCard();
        first.id = "reveal-first";
        first.title = "First card";
        first.tags = new ArrayList<>(List.of("mod:Create"));
        KnowledgeCard second = new KnowledgeCard();
        second.id = "reveal-second";
        second.title = "Second card";
        second.summary = "Original summary";
        second.tags = new ArrayList<>();
        CardStore.save(first);
        CardStore.save(second);

        AisysCardsUi.select(first.id);
        Document document = page(1000, 720);
        Element firstBlock = AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        AisysCardsUi.advanceDetailReveal(document, 50_000L);
        AisysCardsUi.advanceDetailReveal(document, 50_060L);
        String midFirst = firstBlock.getInlineStylePropertyValue("transform");
        assertNotEquals("translateY(6.000px)", midFirst);
        assertNotEquals("translateY(0px)", midFirst);
        AisysCardsUi.setQuery("First");
        render(document);
        Element detailTag = AuiDom.byId(document, AisysCardsUi.DETAIL_ID)
                .querySelector(".detail-tag[data-tag='mod:create']");
        detailTag.click();
        firstBlock = AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        AisysCardsUi.advanceDetailReveal(document, 50_060L);
        assertEquals(midFirst, firstBlock.getInlineStylePropertyValue("transform"),
                "idempotent detail-tag clicks repaint without restarting the selected card reveal");
        detailTag = AuiDom.byId(document, AisysCardsUi.DETAIL_ID)
                .querySelector(".detail-tag[data-tag='mod:create']");
        detailTag.click();
        firstBlock = AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        AisysCardsUi.advanceDetailReveal(document, 50_060L);
        assertEquals(midFirst, firstBlock.getInlineStylePropertyValue("transform"));

        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.select(second.id);
        render(document);
        Element secondBlock = AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        assertEquals("Second card", secondBlock.getTextContent());
        assertEquals("translateY(6.000px)", secondBlock.getInlineStylePropertyValue("transform"),
                "a new selected card starts at initial reveal offset");
        AisysCardsUi.advanceDetailReveal(document, 60_000L);
        AisysCardsUi.advanceDetailReveal(document, 60_060L);
        String midSecond = secondBlock.getInlineStylePropertyValue("transform");
        assertNotEquals("translateY(6.000px)", midSecond);
        assertNotEquals("translateY(0px)", midSecond);

        second.summary = "Changed summary";
        CardStore.save(second);
        render(document);
        secondBlock = AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        assertEquals("translateY(6.000px)", secondBlock.getInlineStylePropertyValue("transform"),
                "changed card content starts a fresh reveal");

        Document rebuilt = page(360, 720);
        Element rebuiltBlock = AuiDom.byId(rebuilt, AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
        assertEquals("Second card", rebuiltBlock.getTextContent());
        assertEquals("translateY(6.000px)", rebuiltBlock.getInlineStylePropertyValue("transform"),
                "a rebuilt document starts a fresh reveal");
        AisysCardsUi.advanceDetailReveal(rebuilt, 70_000L);
        AisysCardsUi.stopDetailReveal(rebuilt);
        rebuilt.disposeLifecycle();
        assertDoesNotThrow(() -> AisysCardsUi.advanceDetailReveal(rebuilt, 100_000L),
                "removal and disposal leave no frame callback touching a dead document");
    }

    @Test
    void shareAcknowledgementControlsGreenNativeFeedbackAndExactOneSecondRestoration() throws Exception {
        save("share-feedback", "Shared card", "item", "topic");
        Document document = page(1000, 720);
        commit(document);
        Element share = AuiDom.byId(document, AisysCardsUi.SHARE_ID);
        String normalText = localized("minesystem.cards.share");
        var normalBounds = share.getBoundingClientRect();
        AisysCardsUi.advanceDetailReveal(document, 100_000L);

        share.click();
        AisysCardsUi.advanceDetailReveal(document, 101_000L);
        commit(document);
        assertEquals(normalText, AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "accepted request without a server acknowledgement never looks successful");
        shareCompletion.accept(false);
        AisysCardsUi.advanceDetailReveal(document, 101_010L);
        commit(document);
        assertEquals(normalText, AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());
        assertFalse(AuiDom.byId(document, AisysCardsUi.SHARE_ID).getClassList().contains("share-success"));

        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        shareCompletion.accept(true);
        AisysCardsUi.advanceDetailReveal(document, 101_020L);
        commit(document);
        Element success = AuiDom.byId(document, AisysCardsUi.SHARE_ID);
        assertEquals("√分享成功", success.getTextContent());
        assertTrue(success.getClassList().contains("share-success"));
        assertEquals("#68c987", success.getComputedStyle().get("color").toLowerCase());
        assertEquals(0.45, Double.parseDouble(success.getInlineStylePropertyValue("opacity")), 0.01);
        var successBounds = success.getBoundingClientRect();
        assertEquals(normalBounds.width, successBounds.width, 0.01, "the confirmation text does not resize the button");
        assertEquals(normalBounds.height, successBounds.height, 0.01, "the confirmation text does not move its row");

        AisysCardsUi.advanceDetailReveal(document, 101_140L);
        commit(document);
        assertEquals(1.0, Double.parseDouble(success.getInlineStylePropertyValue("opacity")), 0.001);
        AisysCardsUi.advanceDetailReveal(document, 102_019L);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "the label remains visible through 999 ms");
        AisysCardsUi.advanceDetailReveal(document, 102_020L);
        commit(document);
        Element restored = AuiDom.byId(document, AisysCardsUi.SHARE_ID);
        assertEquals(normalText, restored.getTextContent());
        assertFalse(restored.getClassList().contains("share-success"));
        assertTrue(restored.getInlineStylePropertyValue("opacity") == null
                        || restored.getInlineStylePropertyValue("opacity").isEmpty(),
                "inline animation state is removed when the normal style returns");
        assertEquals("#eceef6", restored.getComputedStyle().get("color").toLowerCase());
    }

    @Test
    void repeatedShareClicksKeepTheOriginalPendingAcknowledgementAcrossRepaint() throws Exception {
        save("share-pending", "Pending card", "item", "topic");
        int[] attempts = {0};
        AisysCardsUi.setActions(new AisysCardsUi.Actions() {
            public boolean ask(KnowledgeCard card) { return false; }
            public boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
                if (++attempts[0] > 1) return false;
                shareCompletion = completion;
                return true;
            }
            public boolean delete(String id) { return CardStore.delete(id); }
        });
        Document document = page(1000, 720);
        AisysCardsUi.advanceDetailReveal(document, 125_000L);
        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> original = shareCompletion;
        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        render(document);
        commit(document);
        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        assertEquals(1, attempts[0], "pending clicks do not replace the request or reach the occupied transport slot");
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());

        original.accept(true);
        AisysCardsUi.advanceDetailReveal(document, 125_020L);
        commit(document);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "the first actual publication still confirms after repeated clicks and repaint");
        AisysCardsUi.advanceDetailReveal(document, 126_020L);
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());
    }


    @Test
    void synchronousShareCompletionIsQueuedUntilTheNativeFrameTick() throws Exception {
        save("share-sync", "Synchronous response", "item", "topic");
        AisysCardsUi.setActions(new AisysCardsUi.Actions() {
            public boolean ask(KnowledgeCard card) { return false; }
            public boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
                completion.accept(true);
                return true;
            }
            public boolean delete(String id) { return CardStore.delete(id); }
        });
        Document document = page(1000, 720);
        AisysCardsUi.advanceDetailReveal(document, 150_000L);
        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "even a synchronous acknowledgement does not mutate AUI from inside the action callback");
        AisysCardsUi.advanceDetailReveal(document, 150_001L);
        commit(document);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());
    }

    @Test
    void shareSuccessKeepsItsDeadlineAcrossRepaintAndOnlyLatestGenerationOwnsTheTimeout() throws Exception {
        save("share-generation", "Generation card", "item", "topic");
        Document document = page(1000, 720);
        AisysCardsUi.advanceDetailReveal(document, 200_000L);

        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> first = shareCompletion;
        first.accept(true);
        AisysCardsUi.advanceDetailReveal(document, 200_000L);
        AisysCardsUi.advanceDetailReveal(document, 200_200L);

        AuiDom.byId(document, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> second = shareCompletion;
        first.accept(false);
        second.accept(true);
        AisysCardsUi.advanceDetailReveal(document, 200_300L);
        AisysCardsUi.advanceDetailReveal(document, 200_500L);
        render(document);
        commit(document);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());

        AisysCardsUi.advanceDetailReveal(document, 201_000L);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "the older success deadline cannot reset the newer generation");
        AisysCardsUi.advanceDetailReveal(document, 201_299L);
        assertEquals("√分享成功", AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent(),
                "same-card repaint retains the newer request's remaining duration");
        AisysCardsUi.advanceDetailReveal(document, 201_300L);
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(document, AisysCardsUi.SHARE_ID).getTextContent());
    }

    @Test
    void staleCardDocumentAndRemovedScreenAcknowledgementsAreIgnored() throws Exception {
        save("share-stale-a", "First", "item", "topic");
        save("share-stale-b", "Second", "item", "topic");
        AisysCardsUi.select("share-stale-a");
        Document firstDocument = page(1000, 720);
        AisysCardsUi.advanceDetailReveal(firstDocument, 300_000L);
        AuiDom.byId(firstDocument, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> staleCard = shareCompletion;

        AisysCardsUi.select("share-stale-b");
        render(firstDocument);
        staleCard.accept(true);
        AisysCardsUi.advanceDetailReveal(firstDocument, 300_010L);
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(firstDocument, AisysCardsUi.SHARE_ID).getTextContent());

        AuiDom.byId(firstDocument, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> staleDocument = shareCompletion;
        Document secondDocument = page(1000, 720);
        AisysCardsUi.advanceDetailReveal(secondDocument, 300_020L);
        staleDocument.accept(true);
        AisysCardsUi.advanceDetailReveal(secondDocument, 300_030L);
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(secondDocument, AisysCardsUi.SHARE_ID).getTextContent());

        AuiDom.byId(secondDocument, AisysCardsUi.SHARE_ID).click();
        Consumer<Boolean> removed = shareCompletion;
        AisysCardsUi.stopDetailReveal(secondDocument);
        removed.accept(true);
        AisysCardsUi.advanceDetailReveal(secondDocument, 300_040L);
        assertEquals(localized("minesystem.cards.share"),
                AuiDom.byId(secondDocument, AisysCardsUi.SHARE_ID).getTextContent());
    }

    @Test
    void selectedTagRemoveUsesScopedNativeRedHoverTextAndReturnsToNormal() throws Exception {
        save("hover", "Hover card", "item", "rare");
        AisysCardsUi.setTagSelected("rare", true);
        String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-cards.css"));
        assertTrue(css.contains(".selected-chip .selected-remove:hover"));
        assertFalse(css.contains("\n.selected-remove:hover"), "hover styling remains scoped to selected card tags");

        for (String locale : List.of("en_us", "zh_cn")) {
            useLanguage(locale);
            for (int width : List.of(1280, 360)) {
                Document document = page(width, 720);
                commit(document);
                Element remove = selectedChip(document, "rare").querySelector(".selected-remove");
                String normal = remove.getComputedStyle().get("color").toLowerCase();
                var before = remove.getBoundingClientRect();
                remove.setHover(true);
                commit(document);
                assertEquals("#e58c97", remove.getComputedStyle().get("color").toLowerCase());
                var hovered = remove.getBoundingClientRect();
                assertEquals(before.width, hovered.width, 0.01);
                assertEquals(before.height, hovered.height, 0.01);
                remove.setHover(false);
                commit(document);
                assertEquals(normal, remove.getComputedStyle().get("color").toLowerCase());
            }
        }
    }

    @Test
    void finalCardDeletionClearsDetailsAndAllFiltersReturnTheLibraryEmptyState() throws Exception {
        save("a", "Final note", "item", "mod:Create", "rare");
        Document document = page(1000);
        tagChip(document, "rare").click();
        Element delete = AuiDom.byId(document, AisysCardsUi.DELETE_ID);
        delete.click();
        assertNotNull(CardStore.get("a"));
        delete.click();
        assertNull(AisysCardsUi.selected());
        assertNull(AuiDom.byId(document, AisysCardsUi.DETAIL_ID).querySelector(".detail-title"));
        assertEquals("none", delete.getComputedStyle().get("display"));
        assertEquals(localized("minesystem.cards.noMatch"),
                AuiDom.byId(document, AisysCardsUi.CARDS_ID).querySelector(".empty-state").getTextContent());
        AuiDom.byId(document, "emptyClearAll").click();
        assertTrue(AuiDom.byId(document, AisysCardsUi.TAGS_ID).getChildren().isEmpty());
        assertEquals(localized("minesystem.cards.empty"),
                AuiDom.byId(document, AisysCardsUi.CARDS_ID).querySelector(".empty-state").getTextContent());
        assertEquals(localized("minesystem.cards.summary", 0),
                AuiDom.byId(document, AisysCardsUi.STATUS_ID).getTextContent());
    }

    private static String[] concat(String[] first, String[] rest) {
        String[] joined = new String[first.length + rest.length];
        System.arraycopy(first, 0, joined, 0, first.length);
        System.arraycopy(rest, 0, joined, first.length, rest.length);
        return joined;
    }
}
