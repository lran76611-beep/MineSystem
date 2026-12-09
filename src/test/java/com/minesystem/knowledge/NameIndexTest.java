package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a query reaches, which is the whole point of the name index.
 *
 * <p>Written because the tools used to understand only an id or a name in the player's current
 * language, so a model working in English answered "Diamond Sword" for an item whose id is
 * {@code diamond_sword} and found nothing. The cases below are the ones that failure came from:
 * the same item written four ways, and the separators between its words written two ways.
 *
 * <p>Pure: strings in, strings out, no game. The index holds no Minecraft types, so the rules can be
 * checked here; the part that reads the registry and the language files is not testable off-game and
 * stays in {@link KnowledgeSupport}.
 */
class NameIndexTest {

    @Test
    void separatorsAndCaseDoNotChangeAKey() {
        // One item is written diamond_sword in its id and "Diamond Sword" as its English name. A
        // search that treats those as different strings can only find the one the player happened
        // to use, which is what made the model translate in the first place.
        assertEquals("diamond sword", NameIndex.normalize("Diamond Sword"));
        assertEquals("diamond sword", NameIndex.normalize("diamond_sword"));
        assertEquals("diamond sword", NameIndex.normalize("diamond-sword"));
        assertEquals("diamond sword", NameIndex.normalize("  Diamond   Sword  "));
        assertEquals("minecraft diamond sword", NameIndex.normalize("minecraft:diamond_sword"));
        assertEquals("item minecraft diamond sword",
                NameIndex.normalize("item.minecraft.diamond_sword"));
    }

    @Test
    void aNameWithNoSeparatorsIsLeftAlone() {
        // Chinese item names have no word boundaries to flatten, and mangling them would break the
        // one form the player actually types.
        assertEquals("钻石剑", NameIndex.normalize("钻石剑"));
        assertEquals("蛙明灯", NameIndex.normalize("  蛙明灯  "));
    }

    @Test
    void nothingIsAKeyForNothing() {
        assertEquals("", NameIndex.normalize(null));
        assertEquals("", NameIndex.normalize(""));
        assertEquals("", NameIndex.normalize("   "));
        assertEquals("", NameIndex.normalize("___"));
    }

    @Test
    void everySpellingOfOneItemResolvesToIt() {
        NameIndex index = sample();
        String expected = "minecraft:diamond_sword";
        // In the order the forms arrive in practice: the model's English guess, the player's Chinese,
        // the id from a log, the translation key from a config file, and the bare path.
        assertEquals(expected, index.resolve("Diamond Sword"));
        assertEquals(expected, index.resolve("diamond sword"));
        assertEquals(expected, index.resolve("钻石剑"));
        assertEquals(expected, index.resolve("minecraft:diamond_sword"));
        assertEquals(expected, index.resolve("item.minecraft.diamond_sword"));
        assertEquals(expected, index.resolve("diamond_sword"));
    }

    @Test
    void aFamilyNameIsRefusedRatherThanGuessed() {
        // 「蛙明灯」 is three items. Answering with one of them would be an invention, and answering
        // "not found" would be wrong too - the caller lists candidates instead.
        NameIndex index = sample();
        assertNull(index.resolve("蛙明灯"), "three items share that name");
        assertEquals(3, index.candidateCount("蛙明灯"));
    }

    @Test
    void onePathInTwoNamespacesIsRefused() {
        // Two mods can both have a "cogwheel". The bare path is an exact hit for both, so it resolves
        // to neither - the id still works, and that is how the model is meant to disambiguate.
        NameIndex index = sample();
        assertNull(index.resolve("cogwheel"));
        assertEquals("create:cogwheel", index.resolve("create:cogwheel"));
        assertEquals(2, index.candidateCount("cogwheel"));
    }

    @Test
    void aQueryThatMatchesNothingOrNothingUsableResolvesToNull() {
        NameIndex index = sample();
        assertNull(index.resolve("完全不存在的东西"));
        assertNull(index.resolve(""));
        assertNull(index.resolve("   "));
        assertNull(index.resolve(null));
        // "sword" alone matches both swords in the fixture, so it is a family and not an answer.
        assertNull(index.resolve("sword"));
    }

    @Test
    void thePerItemTestAnswersTheSameQuestionAsResolve() {
        // list_items walks the registry and needs this per item, so the two must agree about what a
        // query reaches: a listing that matched less than resolve does would hide items the model
        // could otherwise have named.
        NameIndex index = sample();
        assertTrue(index.matches("minecraft:diamond_sword", "钻石剑"));
        assertTrue(index.matches("minecraft:diamond_sword", "diamond sword"));
        assertTrue(index.matches("minecraft:diamond_sword", "sword"));
        assertFalse(index.matches("minecraft:diamond_sword", "pickaxe"));
        assertTrue(index.matches("minecraft:diamond_sword", ""), "an empty query filters nothing");
        assertFalse(index.matches("minecraft:not_in_the_index", "sword"),
                "an item the index does not know matches nothing but an empty query");
    }

    @Test
    void candidatesAreOrderedAndCappedButTheCountIsNot() {
        // Order matters because this list is shown to the model: the same query answering in a
        // different order reads as a different answer. The cap is a page, so the count still tells
        // the truth about how many there are.
        NameIndex index = sample();
        List<String> first = index.candidates("sword", 1);
        assertEquals(List.of("minecraft:diamond_sword"), first);
        assertEquals(2, index.candidateCount("sword"));

        List<String> all = index.candidates("蛙明灯", 10);
        assertEquals(List.of("minecraft:ochre_froglight", "minecraft:pearlescent_froglight",
                "minecraft:verdant_froglight"), all, "sorted by id");
        assertEquals(all, index.candidates("蛙明灯", 10), "and the same twice");
        assertEquals(1, index.candidates("蛙明灯", 1).size());
    }

    @Test
    void anEmptyAliasIsNotStored() {
        // A missing translation must not make every item answer to the empty string, which is what
        // storing a blank alias would do.
        NameIndex index = new NameIndex.Builder()
                .add("minecraft:stone", "")
                .add("minecraft:stone", null)
                .add("", "stone")
                .add(null, "stone")
                .build();
        assertEquals(0, index.itemCount());
        assertNull(index.resolve(""));
    }

    // ---- ranking --------------------------------------------------------------------------------
    //
    // The order is not decoration: a search for "sword" matches two hundred things, the reply is
    // paged, and the page is all the model gets to see. Ranking by the registry would make that
    // order an accident of which mod loaded first.

    @Test
    void aNameOutranksAnIdAndAnIdOutranksAKey() {
        // The grade is what the match was on, so a name the player would recognise beats an id the
        // model had to already know, and both beat a translation key nobody types.
        NameIndex index = ranked();
        assertTrue(index.rank("t:exact", "sword") < index.rank("t:byid", "sword"),
                "an exact name must beat an id");
        assertTrue(index.rank("t:byid", "sword") < index.rank("t:bykey", "sword"),
                "an id must beat a translation key");
        assertEquals(NameIndex.UNRANKED, index.rank("t:byid", "pickaxe"),
                "an item that does not answer is not merely ranked last");
    }

    @Test
    void anExactHitBeatsAPrefixWhichBeatsAContainer() {
        // "sword" is the whole name of one item, the start of another's and the middle of a third's.
        // The exact one is the answer the player meant.
        NameIndex index = ranked();
        assertTrue(index.rank("t:exact", "sword") < index.rank("t:prefix", "sword"));
        assertTrue(index.rank("t:prefix", "sword") < index.rank("t:contains", "sword"));
    }

    @Test
    void aTieIsSettledSoTheSameQueryAnswersInTheSameOrder() {
        // This list is shown to the model, and a list that reorders between calls reads as a
        // different answer. Two names of equal strength are settled by the shorter spelling, and
        // then by the id.
        NameIndex index = ranked();
        List<String> first = index.rankedCandidates("sword", 10);
        assertEquals(first, index.rankedCandidates("sword", 10), "the same query, the same order");
        assertEquals("t:exact", first.get(0), "the exact name leads: " + first);
        assertEquals(List.of("t:exact"), index.rankedCandidates("sword", 1),
                "the cap takes the best, not the first registered");
    }

    @Test
    void rankingDoesNotChangeWhatMatches() {
        // Ranking is an ordering, not a filter: everything resolve and matches can find must still
        // be reachable through the ranked list, or a listing would hide items.
        NameIndex index = ranked();
        assertEquals(index.candidateCount("sword"), index.rankedCandidates("sword", 100).size());
        assertTrue(index.rankedCandidates("sword", 100).contains("t:bykey"),
                "a weaker match is still a match");
        assertEquals(List.of(), index.rankedCandidates("", 10), "an empty query ranks nothing");
        assertEquals(List.of(), index.rankedCandidates("完全没有", 10));
    }

    /** Four items that all answer to "sword", one at each strength, plus one that does not. */
    private static NameIndex ranked() {
        return new NameIndex.Builder()
                .add("t:exact", "Sword", NameIndex.Kind.NAME)
                .add("t:prefix", "Swordfish", NameIndex.Kind.NAME)
                .add("t:contains", "Broken Sword Hilt", NameIndex.Kind.NAME)
                .add("t:byid", "t:iron_sword", NameIndex.Kind.ID)
                .add("t:byid", "iron_sword", NameIndex.Kind.ID)
                .add("t:bykey", "item.t.iron_sword", NameIndex.Kind.KEY)
                .add("t:unrelated", "Pickaxe", NameIndex.Kind.NAME)
                .build();
    }

    /** Three items that share a name, two that share a path, and one that is written four ways. */
    private static NameIndex sample() {
        return new NameIndex.Builder()
                .add("minecraft:diamond_sword", "minecraft:diamond_sword")
                .add("minecraft:diamond_sword", "diamond_sword")
                .add("minecraft:diamond_sword", "item.minecraft.diamond_sword")
                .add("minecraft:diamond_sword", "Diamond Sword")
                .add("minecraft:diamond_sword", "钻石剑")
                .add("minecraft:iron_sword", "minecraft:iron_sword")
                .add("minecraft:iron_sword", "iron_sword")
                .add("minecraft:iron_sword", "Iron Sword")
                .add("minecraft:iron_sword", "铁剑")
                .add("minecraft:ochre_froglight", "minecraft:ochre_froglight")
                .add("minecraft:ochre_froglight", "Ochre Froglight")
                .add("minecraft:ochre_froglight", "赭色蛙明灯")
                .add("minecraft:verdant_froglight", "minecraft:verdant_froglight")
                .add("minecraft:verdant_froglight", "Verdant Froglight")
                .add("minecraft:verdant_froglight", "青翠蛙明灯")
                .add("minecraft:pearlescent_froglight", "minecraft:pearlescent_froglight")
                .add("minecraft:pearlescent_froglight", "Pearlescent Froglight")
                .add("minecraft:pearlescent_froglight", "珠光蛙明灯")
                .add("create:cogwheel", "create:cogwheel")
                .add("create:cogwheel", "cogwheel")
                .add("anothermod:cogwheel", "anothermod:cogwheel")
                .add("anothermod:cogwheel", "cogwheel")
                .build();
    }
}