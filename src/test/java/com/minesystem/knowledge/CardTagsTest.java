package com.minesystem.knowledge;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class CardTagsTest {
    private static KnowledgeCard card(String kind, List<String> tags) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = "test";
        card.kind = kind;
        card.tags = tags;
        return card;
    }

    @Test void everyCardHasOneKindAndAtLeastOneMod() {
        for (String kind : List.of("item", "recipe", "mob", "structure", "event", "enchantment",
                "potion", "mechanic", "wiki", "mod", "note")) {
            KnowledgeCard card = card(kind, null);
            CardTags.normalize(card);
            assertEquals(List.of("category:" + kind, "mod:unknown"), card.tags);
        }
    }

    @Test void nullAndUnknownKindsStayReadable() {
        assertEquals(List.of("category:other", "mod:unknown"),
                KnowledgeCard.fromJson("{\"id\":\"x\",\"kind\":null,\"tags\":null}").tags);
        KnowledgeCard card = card("invalid", List.of("category:mob"));
        CardTags.normalize(card);
        assertTrue(card.tags.contains("category:other"));
        assertFalse(card.tags.contains("category:mob"));
    }

    @Test void normalizesDeduplicatesAndReservesRequiredFacets() {
        KnowledgeCard card = card("ITEM", Arrays.asList(null, " ", " mod:minecraft ",
                "MOD: Minecraft", " category:mob ", " Automation ", "automation", "mod:unknown"));
        CardTags.normalize(card);
        assertEquals(List.of("category:item", "mod:Minecraft", "Automation"), card.tags);
        List<String> once = List.copyOf(card.tags);
        CardTags.normalize(card);
        assertEquals(once, card.tags);
    }

    @Test void authorTopicsCannotOverrideModsOrKind() {
        KnowledgeCard card = card("mechanic", CardTags.authorTags(List.of("Create", "Botania"),
                List.of("Automation", "mod:minecraft", "category:mob")));
        CardTags.normalize(card);
        assertEquals(List.of("category:mechanic", "mod:Create", "mod:Botania", "Automation"), card.tags);
    }

    @Test void truncatesExtrasWithoutLosingRequiredTags() {
        List<String> tags = new ArrayList<>();
        tags.add("mod:Minecraft");
        for (int i = 0; i < 100; i++) tags.add(i + "x".repeat(100));
        KnowledgeCard card = card("recipe", tags);
        CardTags.normalize(card);
        assertEquals(CardTags.MAX_TAGS, card.tags.size());
        assertEquals("category:recipe", card.tags.get(0));
        assertEquals("mod:Minecraft", card.tags.get(1));
        assertTrue(card.tags.stream().allMatch(t -> t.length() <= CardTags.MAX_LENGTH));
    }

    @Test void neverCutsASurrogatePairAtTheLengthLimit() {
        KnowledgeCard card = card("item", List.of("x".repeat(63) + "\uD83D\uDE80"));
        CardTags.normalize(card);
        assertEquals("x".repeat(63), card.tags.get(2));
    }

    @Test void modPrefixFitsWithinTheTagLengthLimit() {
        KnowledgeCard card = card("item", List.of("mod:" + "x".repeat(100)));
        CardTags.normalize(card);
        assertEquals(CardTags.MAX_LENGTH, card.tags.get(1).length());
        List<String> once = List.copyOf(card.tags);
        CardTags.normalize(card);
        assertEquals(once, card.tags);
    }

    @Test void requiredTagsSurviveSerializationAndReload() {
        KnowledgeCard card = card("item", CardTags.authorTags(List.of("minecraft"), List.of("Mining")));
        KnowledgeCard read = KnowledgeCard.fromJson(card.toJson());
        assertEquals(List.of("category:item", "mod:Minecraft", "Mining"), read.tags);
        assertTrue(card.toJsonObject().getAsJsonArray("tags").size() >= 2);
    }

    @Test void legacyRegistryCardInfersModWithoutChangingDisk(@TempDir Path dir) throws Exception {
        String original = "{\"id\":\"old\",\"kind\":\"item\",\"icon\":\"minecraft:stone\","
                + "\"source\":\"\u6e38\u620f\u5185\u7269\u54c1\u6ce8\u518c\u8868\",\"tags\":null}";
        Path file = dir.resolve("old.json");
        Files.writeString(file, original, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);
        CardStore.init(dir.toFile());
        assertEquals(List.of("category:item", "mod:Minecraft"), CardStore.get("old").tags);
        assertEquals(1, CardStore.search("", List.of("mod:Minecraft")).size());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void decorativeIconAndIngredientIconDoNotMisclassifyOldCards() {
        for (String source : List.of("\u7531\u5bf9\u8bdd\u6574\u7406", "\u6e38\u620f\u5185\u914d\u65b9\u7d22\u5f15")) {
            KnowledgeCard card = card("mechanic", List.of());
            card.source = source;
            card.icon = "minecraft:book";
            CardTags.normalize(card);
            assertEquals(List.of("category:mechanic", "mod:unknown"), card.tags);
        }
    }

    @Test void matchingRequiresEverySelectedTagAndUsesExactKeys() {
        KnowledgeCard card = card("mechanic", List.of("mod:Create", "Automation"));
        assertTrue(CardTags.matches(card, List.of(" CATEGORY:MECHANIC ", "MOD:create", "automation")));
        assertFalse(CardTags.matches(card, List.of("mod:Cre")));
        assertFalse(CardTags.matches(card, List.of("mod:Create", "category:item")));
        assertTrue(CardTags.matches(card, List.of()));
    }

    @Test void keyNormalizationIsIndependentOfSystemLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("mining", CardTags.key(" MINING "));
            assertTrue(CardTags.matches(card("item", List.of("MINING")), List.of("mining")));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test void availableTagsAreSortedDistinctAndNotLimitedToASelectedSubset() {
        KnowledgeCard a = card("item", List.of("mod:Minecraft", "Mining"));
        KnowledgeCard b = card("recipe", List.of("MOD:minecraft", "mining", "Automation"));
        List<String> tags = CardTags.available(List.of(a, b));
        assertEquals(5, tags.size());
        assertTrue(tags.containsAll(List.of("category:item", "category:recipe", "mod:Minecraft")));
    }

    @Test void searchCombinesBodyTextAndTagsWithoutChangingOrder(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        for (int i = 0; i < 3; i++) {
            KnowledgeCard card = card(i == 2 ? "recipe" : "item", List.of("mod:Create", i == 0 ? "Mining" : "Automation"));
            card.id = "c" + i;
            card.title = "Title";
            card.summary = i == 0 ? "stone" : "iron";
            card.createdAt = i + 1;
            CardStore.save(card);
        }
        assertEquals(List.of("c2", "c1"), CardStore.search("iron", List.of("mod:create", "Automation"))
                .stream().map(c -> c.id).toList());
        assertEquals(List.of("c1"), CardStore.search("iron", List.of("category:item", "Automation"))
                .stream().map(c -> c.id).toList());
        assertTrue(CardStore.search("stone", List.of("Automation")).isEmpty());
        assertEquals(2, CardStore.search("Automation").size());
    }

    @Test void modelCardsRequireConfirmedModsEvenWithAnIcon(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        for (String mods : List.of("", ",\"mods\":null", ",\"mods\":[]", ",\"mods\":[\" \"]",
                ",\"mods\":[\"mod:\"]", ",\"mods\":[\"MOD:  \"]", ",\"mods\":[\"unknown\"]",
                ",\"mods\":[12]", ",\"mods\":\"Minecraft\"")) {
            var args = JsonParser.parseString("{\"kind\":\"item\",\"title\":\"x\",\"icon\":\"minecraft:stone\",\"fields\":[]"
                    + mods + "}").getAsJsonObject();
            assertTrue(new Cards.Make().execute(args).startsWith("Error:"), mods);
        }
        assertTrue(CardStore.all().isEmpty());
    }

    @Test void modelCardPersistsAllModAndGroundedTopicTags(@TempDir Path dir) {
        CardStore.init(dir.toFile());
        var args = JsonParser.parseString("{\"kind\":\"mechanic\",\"title\":\"Cross mod\",\"mods\":[\"Create\",\"Botania\"],"
                + "\"tags\":[\"Automation\",\"automation\",\"category:mob\",\"mod:Fake\"],\"fields\":[]}").getAsJsonObject();
        assertTrue(new Cards.Make().execute(args).contains("Card created"));
        assertEquals(List.of("category:mechanic", "mod:Create", "mod:Botania", "Automation"), CardStore.all().get(0).tags);
        assertTrue(new Cards.Find().execute(JsonParser.parseString("{\"query\":\"Automation\"}").getAsJsonObject())
                .contains("mod:Botania"));
    }

    @Test void schemaAndDescriptionRequireModsAndExplainGrounding() {
        var tool = new Cards.Make();
        assertTrue(tool.parametersSchema().getAsJsonArray("required").asList().stream()
                .anyMatch(v -> v.getAsString().equals("mods")));
        assertEquals(1, tool.parametersSchema().getAsJsonObject("properties").getAsJsonObject("mods")
                .get("minItems").getAsInt());
        assertTrue(tool.description().contains("不要凭装饰图标推断模组"));
        assertTrue(tool.description().contains("mods 填资料里确认过的模组名"));
    }
}
