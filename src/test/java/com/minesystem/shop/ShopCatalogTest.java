package com.minesystem.shop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopCatalogTest {
    private static final Path SEED = Path.of("src/main/resources/assets/minesystem/shop");

    @Test void theShippedFilesReadWithoutAProblem() throws Exception {
        List<String> problems = new ArrayList<>();
        ShopCatalog.Tiers tiers = ShopCatalog.parseTiers(Files.readString(SEED.resolve("tiers.json")), "tiers.json", problems);
        assertNotNull(tiers);
        assertEquals(List.of("small", "medium", "large", "milestone"), tiers.tiers.stream().map(t -> t.id).toList());
        assertFalse(tiers.ai.allowItemRewards, "the agent prices nothing itself by default");
        Map<String, ShopCatalog.Category> categories = new LinkedHashMap<>();
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        ShopCatalog.mergePage(Files.readString(SEED.resolve("catalog/00-vanilla.json")), "00-vanilla.json", categories, entries, problems);
        assertEquals(List.of(), problems);
        assertTrue(entries.size() >= 15, "a usable example, not a token one: " + entries.size());
        for (ShopCatalog.Entry entry : entries.values())
            assertTrue(categories.containsKey(entry.category), entry.id + " names a declared category");
        assertEquals(ShopCatalog.COMMAND, entries.get("starter_kit").type);
        assertEquals("day", entries.get("daily_supplies").limit.per);
        // The kits show what is inside and what she says about them (docs/DESIGN_SHOP_HUD_AMBER.html).
        assertEquals(List.of("minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel", "minecraft:bread"),
                entries.get("starter_kit").contents.stream().map(c -> c.item).toList());
        assertEquals(16, entries.get("starter_kit").contents.get(3).count);
        assertEquals("minesystem.shop.entry.starter_kit.line", entries.get("starter_kit").lineKey);
        for (String lang : new String[]{"zh_cn", "en_us"}) {
            String json = Files.readString(Path.of("src/main/resources/assets/minesystem/lang/" + lang + ".json"),
                    StandardCharsets.UTF_8);
            for (ShopCatalog.Entry entry : entries.values())
                if (!entry.lineKey.isBlank()) assertTrue(json.contains("\"" + entry.lineKey + "\""), lang + " has " + entry.lineKey);
        }
    }

    @Test void linesAndContentsAreOptionalAndChecked() {
        String page = """
                {"entries":[
                  {"id":"plain","price":5,"type":"item","item":"minecraft:stone"},
                  {"id":"kit","price":5,"type":"command","commands":["give @s minecraft:stone 2"],
                   "line":"拿着。","contents":[{"item":"Minecraft:Stone","count":2}]},
                  {"id":"badid","price":5,"type":"command","commands":["say hi"],"contents":[{"item":"stone"}]},
                  {"id":"badcount","price":5,"type":"command","commands":["say hi"],"contents":[{"item":"minecraft:stone","count":0}]}
                ]}""";
        List<String> problems = new ArrayList<>();
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        ShopCatalog.mergePage(page, "p.json", new LinkedHashMap<>(), entries, problems);
        assertEquals(List.of("plain", "kit"), new ArrayList<>(entries.keySet()));
        assertEquals(2, problems.size(), String.valueOf(problems));
        assertEquals("", entries.get("plain").line);
        assertTrue(entries.get("plain").contents.isEmpty());
        assertEquals("拿着。", entries.get("kit").line);
        assertEquals("minecraft:stone", entries.get("kit").contents.get(0).item, "ids are lower-cased like the item's");
        assertEquals(2, entries.get("kit").contents.get(0).count);
    }

    @Test void brokenEntriesAreSkippedOneByOne() {
        String page = """
                {"entries":[
                  {"id":"ok","price":5,"type":"item","item":"minecraft:stone","count":4},
                  {"id":"Bad Id","price":5,"type":"item","item":"minecraft:stone"},
                  {"id":"free","price":0,"type":"item","item":"minecraft:stone"},
                  {"id":"noitem","price":5,"type":"item","item":"stone"},
                  {"id":"nocmd","price":5,"type":"command","commands":["  ", "/"]},
                  {"id":"weird","price":5,"type":"xp"},
                  {"id":"period","price":5,"type":"item","item":"minecraft:stone","limit":{"count":1,"per":"week"}},
                  {"id":"cmd","price":5,"type":"command","commands":["/give @s minecraft:stone"]}
                ]}""";
        List<String> problems = new ArrayList<>();
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        ShopCatalog.mergePage(page, "p.json", new LinkedHashMap<>(), entries, problems);
        assertEquals(List.of("ok", "cmd"), new ArrayList<>(entries.keySet()));
        assertEquals(6, problems.size(), String.valueOf(problems));
        assertEquals(List.of("give @s minecraft:stone"), entries.get("cmd").commands, "a leading slash is dropped");
        assertEquals("minecraft:stone", entries.get("ok").iconId(), "an item entry's icon is its item");
    }

    @Test void malformedEntryDoesNotDiscardItsValidSiblings() {
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        ShopCatalog.mergePage("{\"entries\":["
                + "{\"id\":\"good\",\"price\":5,\"item\":\"minecraft:stone\"},"
                + "{\"id\":\"bad\",\"price\":\"not-a-number\",\"item\":\"minecraft:dirt\"},"
                + "{\"id\":\"also_good\",\"price\":7,\"item\":\"minecraft:dirt\"}]}",
                "mixed.json", new LinkedHashMap<>(), entries, problems);
        assertEquals(List.of("good", "also_good"), new ArrayList<>(entries.keySet()));
        assertEquals(1, problems.size());
    }

    @Test void aLaterFileRepricesAnEarlierEntryAndSaysSo() {
        List<String> problems = new ArrayList<>();
        Map<String, ShopCatalog.Entry> entries = new LinkedHashMap<>();
        ShopCatalog.mergePage("{\"entries\":[{\"id\":\"x\",\"price\":5,\"item\":\"minecraft:stone\"}]}", "a.json", new LinkedHashMap<>(), entries, problems);
        ShopCatalog.mergePage("{\"entries\":[{\"id\":\"x\",\"price\":9,\"item\":\"minecraft:stone\"}]}", "b.json", new LinkedHashMap<>(), entries, problems);
        assertEquals(9, entries.get("x").price);
        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("a.json"));
    }

    @Test void aBrokenTierTableYieldsNothingAndAnUnusableTierIsDropped() {
        List<String> problems = new ArrayList<>();
        assertNull(ShopCatalog.parseTiers("{not json", "t", problems));
        assertNull(ShopCatalog.parseTiers("{\"tiers\":[{\"id\":\"a\",\"points\":0}]}", "t", problems));
        ShopCatalog.Tiers tiers = ShopCatalog.parseTiers("{\"tiers\":[{\"id\":\"A\",\"points\":3},{\"id\":\"a\",\"points\":4}]}", "t", problems);
        assertEquals(1, tiers.tiers.size());
        assertEquals(3, tiers.find(" a ").points, "ids are case-folded and trimmed");
        assertNotNull(tiers.currency);
    }

    @Test void readingAFolderSortsFilesAndChecksItems(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("catalog"));
        Files.writeString(dir.resolve("tiers.json"), "{\"tiers\":[{\"id\":\"s\",\"points\":7}]}", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("catalog/20-b.json"), "{\"entries\":[{\"id\":\"x\",\"price\":2,\"item\":\"minecraft:dirt\"}]}");
        Files.writeString(dir.resolve("catalog/10-a.json"), "{\"entries\":[{\"id\":\"x\",\"price\":1,\"item\":\"minecraft:dirt\"},"
                + "{\"id\":\"gone\",\"price\":1,\"item\":\"mod:missing\"}]}");
        ShopCatalog catalog = ShopConfig.read(dir.toFile(), id -> !id.startsWith("mod:"), null);
        assertEquals(2, catalog.entries.get("x").price, "files are merged in name order");
        assertFalse(catalog.entries.containsKey("gone"), "an item that does not exist is not sold");
        assertEquals(7, catalog.tiers.find("s").points);
    }

    @Test void aMissingFolderIsSeededOnceAndNeverOverwritten(@TempDir Path root) throws Exception {
        if (ShopConfig.class.getResourceAsStream(ShopConfig.SEED_DIR + "tiers.json") == null) return;
        Path dir = root.resolve("shop");
        try {
            ShopCatalog first = ShopConfig.load(dir.toFile(), id -> true);
            assertTrue(Files.isRegularFile(dir.resolve("tiers.json")));
            assertTrue(Files.isRegularFile(dir.resolve("catalog/00-vanilla.json")));
            assertFalse(first.entries.isEmpty());
            Files.writeString(dir.resolve("tiers.json"), "{\"tiers\":[{\"id\":\"only\",\"points\":1}]}");
            Files.delete(dir.resolve("catalog/00-vanilla.json"));
            ShopCatalog second = ShopConfig.load(dir.toFile(), id -> true);
            assertEquals(1, second.tiers.tiers.size(), "the author's edit stands");
            assertTrue(second.entries.isEmpty(), "a deleted example is not written back");
        } finally {
            ShopConfig.reset();
        }
    }
}
