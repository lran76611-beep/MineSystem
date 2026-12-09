package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A recipe's required amounts survive into the answer.
 *
 * <p>Written from a real answer that was wrong: asked how to craft a scroll forge, the tool reported
 * the inputs and "已有 0/2 种材料" - kinds, no amounts - and the model, having no number to use,
 * told the player "各一块" (one of each). The recipe was a 2x2 grid, so it may well have wanted four
 * of something.
 *
 * <p>The amount was in the data all along: a vanilla {@code Ingredient} carries no count, so a recipe
 * states "four deepslate" by listing that ingredient four times, one per grid cell. Folding those
 * repeats into a single slot - which the code did, to stop a 2x2 recipe printing its options four
 * times - threw the number away. Folding has to count.
 */
class RecipeAmountTest {

    /** A vanilla shaped recipe lists one Ingredient per grid cell; empty cells are dropped. */
    private static RecipeTool.Slot cell(String id) {
        return new RecipeTool.Slot(List.of(id), null, 1);
    }

    private static RecipeTool.Slot tag(String id) {
        return new RecipeTool.Slot(List.of(), id, 1);
    }

    @Test
    void theRealScrollForgeRecipeReportsThreeAndFour() {
        // The actual recipe, from irons_spellbooks-1.20.1-3.4.0.jar
        // (data/irons_spellbooks/recipes/scroll_forge.json), which the session that prompted this was
        // asking about:
        //
        //   DDD      D = minecraft:polished_deepslate  -> the top row, so 3
        //    O       O = minecraft:crying_obsidian     -> the middle row, so 1
        //   OOO                                            plus the bottom row, so 4
        //
        // getIngredients() returns those nine cells row-major with the two spaces empty, which is how
        // "3" and "4" are stated at all - the Ingredient objects carry no count. The tool reported the
        // two inputs with no amounts, and the model answered "各一块" (one of each). Both numbers are
        // wrong, which is what a guess looks like.
        List<RecipeTool.Slot> folded = RecipeTool.foldSlots(List.of(
                cell("minecraft:polished_deepslate"),
                cell("minecraft:polished_deepslate"),
                cell("minecraft:polished_deepslate"),
                cell("minecraft:crying_obsidian"),
                cell("minecraft:crying_obsidian"),
                cell("minecraft:crying_obsidian"),
                cell("minecraft:crying_obsidian")));

        assertEquals(2, folded.size(), "two distinct inputs");
        assertEquals(3, folded.get(0).count(), "磨制深板岩 x3");
        assertEquals(4, folded.get(1).count(), "哭泣的黑曜石 x4");
        // And what the player actually reads.
        assertEquals("磨制深板岩 x3",
                RecipeTool.withAmount("磨制深板岩", folded.get(0).count()));
        assertEquals("哭泣的黑曜石 x4",
                RecipeTool.withAmount("哭泣的黑曜石", folded.get(1).count()));
    }

    @Test
    void repeatedCellsBecomeAnAmount() {
        // A 2x2 recipe of one input: the same ingredient in all four cells.
        List<RecipeTool.Slot> folded = RecipeTool.foldSlots(List.of(
                cell("minecraft:stone"), cell("minecraft:stone"),
                cell("minecraft:stone"), cell("minecraft:stone")));

        assertEquals(1, folded.size(), "one input, not four rows");
        assertEquals(4, folded.get(0).count(), "and it must say four");
        // The rendering rule, driven directly: describe() resolves display names through the
        // registry, which cannot run off-game.
        assertEquals("石头 x4", RecipeTool.withAmount("石头", folded.get(0).count()));
    }

    @Test
    void differentInputsAreKeptApartAndEachCountsItsOwn() {
        // The scroll forge's shape as the tool saw it: two distinct inputs. Their amounts must not be
        // merged, and an input used once must not be reported as more than one.
        List<RecipeTool.Slot> folded = RecipeTool.foldSlots(List.of(
                cell("minecraft:polished_deepslate"), cell("minecraft:crying_obsidian"),
                cell("minecraft:polished_deepslate")));

        assertEquals(2, folded.size());
        // Order is first-seen, so the deepslate stays first.
        assertEquals(2, folded.get(0).count(), "deepslate appears twice");
        assertEquals(1, folded.get(1).count(), "obsidian appears once");
    }

    @Test
    void anAmountOfOneIsNotWrittenOut() {
        // "stone x1" is noise; the absence of a number already means one, and the recipe line is the
        // densest part of the answer.
        assertEquals("石头", RecipeTool.withAmount("石头", 1), "a single item must not carry x1");

        // The tag form carries its amount too, since a slot may be "any plank" times four.
        List<RecipeTool.Slot> planks = RecipeTool.foldSlots(List.of(
                tag("#minecraft:planks"), tag("#minecraft:planks"), tag("#minecraft:planks")));
        assertEquals(1, planks.size());
        assertEquals(3, planks.get(0).count());
        // A tag still displays as the tag, not as its members - and with its amount.
        assertEquals("#minecraft:planks x3",
                RecipeTool.withAmount("#minecraft:planks", planks.get(0).count()));
    }

    @Test
    void slotsThatDifferOnlyByTagAreNotFolded() {
        // The fold key is the slot's identity: a tag slot and an item slot are different inputs even
        // when one happens to accept the other's item.
        List<RecipeTool.Slot> folded = RecipeTool.foldSlots(List.of(
                tag("#minecraft:planks"), cell("minecraft:oak_planks")));

        assertEquals(2, folded.size(), "a tag and an item are different slots");
    }

    @Test
    void anEmptyIngredientListFoldsToNothing() {
        // Shaped recipes carry empty slots for the cells they do not use; toSlot already drops those,
        // and foldSlots must not invent a slot for a null.
        assertEquals(0, RecipeTool.foldSlots(List.of()).size());
        assertTrue(RecipeTool.foldSlots(java.util.Arrays.asList(null, cell("minecraft:stone")))
                .size() == 1, "a null slot is skipped, not counted");
    }
}