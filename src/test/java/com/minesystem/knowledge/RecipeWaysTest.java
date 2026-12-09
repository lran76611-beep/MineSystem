package com.minesystem.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The parts of the recipe layer that can be pinned without a running game: where a recipe type
 * happens, and what the reader does when a recipe will not say what it produces.
 *
 * <p>The station mapping is what answers "where do I make this", and the vanilla types are the
 * ones with a certain answer. There is no registry of these - JEI learns them from each mod's own
 * integration - so an unknown type is reported by its own name rather than a guessed machine, and
 * that edge is tested too because inventing a block name is worse than saying nothing.
 */
class RecipeWaysTest {

    @Test
    void theVanillaStationsAreNamed() {
        assertEquals("Crafting table (or 2x2 grid)", RecipeTool.station("crafting"));
        assertEquals("Furnace", RecipeTool.station("smelting"));
        assertEquals("Blast furnace", RecipeTool.station("blasting"));
        assertEquals("Smoker", RecipeTool.station("smoking"));
        assertEquals("Campfire", RecipeTool.station("campfire_cooking"));
        assertEquals("Stonecutter", RecipeTool.station("stonecutting"));
        assertEquals("Smithing table", RecipeTool.station("smithing"));
    }

    @Test
    void aSpecialCraftingRecipeStillHappensAtACraftingTable() {
        // Dyeing armour, cloning a book, decorating a shield: all crafted, none of them an
        // ordinary grid recipe, and all of them at the same block.
        for (String type : new String[]{"crafting_special_armordye", "crafting_special_bookcloning",
                "crafting_special_shielddecoration", "crafting_special_repairitem"}) {
            assertEquals("Crafting table (special recipe)", RecipeTool.station(type), type);
        }
    }

    @Test
    void aModdedStationIsNamedByItsOwnType() {
        // No registry exists for these, so the honest answer is the type's own name. Guessing a
        // block would be inventing a fact about a mod.
        assertEquals("create_mixing", RecipeTool.station("create_mixing"));
        assertEquals("unknown_mod_machine", RecipeTool.station("unknown_mod_machine"));
        assertEquals("unknown", RecipeTool.station(null));
    }

    @Test
    void everyVanillaTypeHasAStation() {
        // The types the game ships with, so a new one cannot be added without being noticed here.
        for (String type : new String[]{"crafting", "smelting", "blasting", "smoking",
                "campfire_cooking", "stonecutting", "smithing"}) {
            String station = RecipeTool.station(type);
            assertFalse(station.equals(type), type + " is a vanilla type and needs a real station");
            assertTrue(station.length() > 1, station);
        }
    }
}