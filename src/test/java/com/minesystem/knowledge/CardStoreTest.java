package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The card library: storage, search and deletion.
 *
 * <p>Cards are the one artefact the player keeps, so the failure modes matter in a
 * way a transient UI glitch does not: a card that cannot be read is knowledge lost,
 * and a library that empties itself because one file is corrupt is worse than the
 * corrupt file. Both are covered here.
 */
class CardStoreTest {

    @Test
    void savesAndReadsBackACard(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "card-test-1";
        card.kind = KnowledgeCard.KIND_RECIPE;
        card.title = "石镐";
        card.summary = "两种做法";
        card.icon = "minecraft:stone_pickaxe";
        card.source = "游戏内配方索引";
        card.sections.add(KnowledgeCard.Section.of("crafting", List.of("圆石 x3", "木棍 x2")));
        card.sections.add(KnowledgeCard.Section.prose("说明", "挖石头类方块。"));

        CardStore.save(card);

        KnowledgeCard read = CardStore.get("card-test-1");
        assertNotNull(read);
        assertEquals("石镐", read.title);
        assertEquals(2, read.sections.size());
        assertEquals("圆石 x3", read.sections.get(0).items.get(0));
        assertEquals("挖石头类方块。", read.sections.get(1).text);
    }


    @Test
    void sectionKindsPersistOrderedStepsAndLegacySectionsDefaultToLists(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "sequence";
        card.sections.add(KnowledgeCard.Section.steps("How to", List.of("first", "second")));
        CardStore.save(card);
        assertEquals(KnowledgeCard.Section.KIND_STEPS,
                CardStore.get("sequence").sections.get(0).kind);

        java.nio.file.Files.writeString(dir.resolve("legacy.json"),
                "{\"id\":\"legacy\",\"sections\":[{\"heading\":\"Rules\",\"items\":[\"a\"]}]}",
                java.nio.charset.StandardCharsets.UTF_8);
        KnowledgeCard legacy = CardStore.get("legacy");
        assertNotNull(legacy);
        assertEquals(KnowledgeCard.Section.KIND_LIST, legacy.sections.get(0).kind);
        assertEquals(List.of("a"), legacy.sections.get(0).items);
    }
    @Test
    void searchMatchesTitleSummaryAndBody(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        save(dir, "a", "石镐", "两种做法", List.of("圆石"));
        save(dir, "b", "铁镐", "一种做法", List.of("铁锭"));
        save(dir, "c", "工作台", "基础", List.of("木板"));

        assertEquals(3, CardStore.search("").size(), "an empty query lists everything");
        assertEquals(2, CardStore.search("镐").size(), "title match");
        assertEquals(1, CardStore.search("铁锭").size(), "body match");
        assertEquals(1, CardStore.search("基础").size(), "summary match");
        assertEquals(0, CardStore.search("没有这个").size());
    }

    @Test
    void oneCorruptFileDoesNotEmptyTheLibrary(@TempDir Path dir) throws Exception {
        CardStore.init(dir.toFile());
        save(dir, "good", "石镐", "", List.of("圆石"));

        // A truncated write, which is what a crash mid-save leaves behind.
        java.nio.file.Files.writeString(dir.resolve("broken.json"), "{ not json",
                java.nio.charset.StandardCharsets.UTF_8);

        List<KnowledgeCard> cards = CardStore.all();
        assertEquals(1, cards.size(), "the readable card must survive");
        assertEquals("石镐", cards.get(0).title);
    }

    @Test
    void deleteRemovesOnlyThatCard(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        save(dir, "a", "石镐", "", List.of());
        save(dir, "b", "铁镐", "", List.of());

        assertTrue(CardStore.delete("a"));
        assertNull(CardStore.get("a"));
        assertNotNull(CardStore.get("b"), "deleting one card must not touch another");
    }

    @Test
    void idsAreFoldedBeforeBeingUsedAsFilenames(@TempDir Path dir) {
        // The id comes from this mod, but it becomes a filename, so anything outside a
        // safe set must not be able to escape the directory.
        CardStore.init(dir.toFile());
        KnowledgeCard card = new KnowledgeCard();
        card.id = "../../escape attempt";
        card.title = "x";
        CardStore.save(card);

        File[] files = dir.toFile().listFiles();
        assertNotNull(files);
        assertEquals(1, files.length, "the file must land inside the card directory");
        assertTrue(files[0].getName().matches("[A-Za-z0-9._-]+\\.json"),
                "filename was: " + files[0].getName());
    }

    @Test
    void postingACardAccumulatesNothingAndNeedsNoConsumer(@TempDir Path dir) {
        // The transcript is built from the chat history — each card writes a reference
        // there — so there is nothing to drain. What used to be a queue here grew without
        // bound whenever no chat page finalised the reply, which is why posting is now
        // only a note. Calling it repeatedly must leave no state behind.
        CardStore.init(dir.toFile());
        for (int i = 0; i < 100; i++) CardStore.post("card-" + i);
        // Blank or null ids are not references and must be tolerated.
        CardStore.post("");
        CardStore.post(null);
        // Nothing was created, and no exception was raised: posting is not a write.
        assertEquals(0, CardStore.all().size(),
                "posting must not create or queue anything the store has to hold");
    }

    @Test
    void existingCardsStartReadAndNewCardsSurviveWatermarkReload(@TempDir Path dir) throws Exception {
        KnowledgeCard legacy = new KnowledgeCard();
        legacy.id = "legacy";
        legacy.title = "legacy card";
        legacy.createdAt = System.currentTimeMillis();
        java.nio.file.Files.writeString(dir.resolve("legacy.json"), legacy.toJson(),
                java.nio.charset.StandardCharsets.UTF_8);

        CardStore.init(dir.toFile());
        assertEquals(0, CardStore.unreadCount(), "cards present during first load are already read");

        KnowledgeCard first = new KnowledgeCard();
        first.id = "first-new";
        first.title = "new card";
        first.createdAt = System.currentTimeMillis() + 1000;
        CardStore.save(first);
        assertEquals(1, CardStore.unreadCount());

        CardStore.markRead();
        assertEquals(0, CardStore.unreadCount());

        KnowledgeCard second = new KnowledgeCard();
        second.id = "second-new";
        second.title = "another new card";
        second.createdAt = System.currentTimeMillis() + 2000;
        CardStore.save(second);
        assertEquals(1, CardStore.unreadCount());

        CardStore.init(dir.toFile());
        assertEquals(1, CardStore.unreadCount(), "the read watermark must survive reinitialization");
        CardStore.markRead();
        CardStore.init(dir.toFile());
        assertEquals(0, CardStore.unreadCount());
    }

    @Test
    void asCardDefaultsToFalseAndOnlyAcceptsTrue() {
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        assertFalse(Cards.wantsCard(args), "absent means no card");
        args.addProperty("as_card", false);
        assertFalse(Cards.wantsCard(args));
        args.addProperty("as_card", true);
        assertTrue(Cards.wantsCard(args));
        // A relay that sends null rather than omitting the key must not trip it.
        args.add("as_card", com.google.gson.JsonNull.INSTANCE);
        assertFalse(Cards.wantsCard(args));
    }

    private static void save(Path dir, String id, String title, String summary, List<String> items) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.title = title;
        card.summary = summary;
        card.sections.add(KnowledgeCard.Section.of("s", items));
        CardStore.save(card);
    }
}
