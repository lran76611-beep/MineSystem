package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Pure regression coverage for the production snapshot merge, typed matching, and formatting helpers. */
class RecipeQueryTest {
    private static RecipeQuery.Value item(String id, int amount) {
        return new RecipeQuery.Value(RecipeQuery.Kind.ITEM, id, amount);
    }
    private static RecipeQuery.Value fluid(String id, int amount) {
        return new RecipeQuery.Value(RecipeQuery.Kind.FLUID, id, amount);
    }
    private static RecipeQuery.Slot one(RecipeQuery.Value value) {
        return new RecipeQuery.Slot(List.of(value), null, true);
    }
    private static RecipeQuery.Recipe recipe(String identity, String id, String label,
                                             List<RecipeQuery.Slot> inputs, List<RecipeQuery.Slot> outputs,
                                             boolean jei, boolean inputsComplete, List<String> notices) {
        return new RecipeQuery.Recipe(identity, id, "create:mixing", label, inputs, outputs,
                "create:mechanical_mixer", inputsComplete, true, jei, notices);
    }

    @Test
    void focusedSupplementFindsSecondaryOutputWhenNativePrimaryWasReadable() {
        RecipeQuery.Recipe nativePrimary = recipe("recipe:create:mixing/one", "create:mixing/one", "Mixing",
                List.of(one(item("minecraft:water_bucket", 1))),
                List.of(one(item("create:primary", 1))), false, true, List.of());
        RecipeQuery.Recipe focusedJei = recipe("recipe:create:mixing/one", "create:mixing/one", "Mixing",
                List.of(one(item("minecraft:water_bucket", 1))),
                List.of(one(item("create:primary", 1)), one(item("create:byproduct/secondary", 2))), true, true, List.of("layout only"));

        RecipeQuery.Selection result = RecipeQuery.select(List.of(nativePrimary), List.of(focusedJei),
                item("create:byproduct/secondary", 1), null);
        assertEquals(1, result.matches().size());
        assertEquals(2, result.matches().get(0).outputs().size());
        assertTrue(result.matches().get(0).outputs().stream().anyMatch(slot -> slot.matches(item("create:primary", 1))));
        assertTrue(result.matches().get(0).outputs().stream().anyMatch(slot -> slot.matches(item("create:byproduct/secondary", 1))));
        assertEquals("create:mixing/one", result.matches().get(0).recipeId());
    }

    @Test
    void jeiCategoryRegistryIdentityRepresentsANonMinecraftWrapperWithoutInventingIds() {
        RecipeQuery.Recipe wrapper = recipe("recipe:modded:wrapper/path", "modded:wrapper/path", "Same title",
                List.of(), List.of(one(item("modded:finished/item", 1))), true, false, List.of());
        RecipeQuery.Selection result = RecipeQuery.select(List.of(), List.of(wrapper),
                item("modded:finished/item", 1), null);
        assertEquals(1, result.matches().size());
        assertEquals("modded:wrapper/path", result.matches().get(0).recipeId());
        assertTrue(result.matches().get(0).fromJei());
        RecipeQuery.Recipe ephemeral = recipe("jei-ephemeral:create:mixing:1", null, "same",
                List.of(), List.of(one(item("modded:display_only", 1))), true, false, List.of());
        assertNull(RecipeQuery.select(List.of(), List.of(ephemeral), item("modded:display_only", 1), null)
                .matches().get(0).recipeId());
    }

    @Test
    void slashPathIdsRemainWholeAndEveryOutputAlternativeMatches() {
        String idWithSlash = "create:recipes/precision/mechanical_press";
        RecipeQuery.Slot alternatives = new RecipeQuery.Slot(List.of(
                item("create:results/first", 1), item(idWithSlash, 3), item("other:result", 1)), null, true);
        RecipeQuery.Recipe entry = recipe("recipe:create:press", "create:press", "Press",
                List.of(), List.of(alternatives), true, true, List.of());

        assertTrue(RecipeQuery.select(List.of(), List.of(entry), item(idWithSlash, 1), null).matches().size() == 1);
        assertTrue(RecipeQuery.select(List.of(), List.of(entry), item("other:result", 1), null).matches().size() == 1);
        assertEquals("create:results/first / create:recipes/precision/mechanical_press x3 / other:result",
                RecipeQuery.describe(alternatives, id -> id));
    }

    @Test
    void repeatedCellsAndMulticountStacksRetainExactAmounts() {
        RecipeQuery.Slot stone = one(item("minecraft:stone", 1));
        RecipeQuery.Slot folded = RecipeQuery.fold(List.of(stone, stone, stone, stone)).get(0);
        assertEquals(4, folded.choices().get(0).amount());
        assertEquals("石头 x4", RecipeQuery.describe(folded, id -> id.equals("minecraft:stone") ? "石头" : id));
        RecipeQuery.Slot stacks = RecipeQuery.fold(List.of(one(item("minecraft:iron_ingot", 2)),
                one(item("minecraft:iron_ingot", 3)))).get(0);
        assertEquals(5, stacks.choices().get(0).amount());
    }

    @Test
    void mixedFluidAndItemSlotsKeepAmountsAndTypedIdentity() {
        RecipeQuery.Slot mixed = new RecipeQuery.Slot(List.of(
                item("minecraft:water", 4), fluid("minecraft:water", 250)), null, true);
        assertTrue(mixed.matches(item("minecraft:water", 1)));
        assertTrue(mixed.matches(fluid("minecraft:water", 1)));
        assertFalse(item("minecraft:water", 1).matches(fluid("minecraft:water", 1)));
        assertEquals("minecraft:water x4 / fluid minecraft:water 250 mB",
                RecipeQuery.describe(mixed, id -> id));
        RecipeQuery.Recipe entry = recipe("recipe:fluid", "recipe:fluid", "Fluid blend",
                List.of(mixed), List.of(one(item("create:result", 1))), true, true, List.of());
        assertEquals(1, RecipeQuery.select(List.of(), List.of(entry), null,
                fluid("minecraft:water", 1)).matches().size());
    }

    @Test
    void outputAndIngredientFiltersAreConjunctive() {
        RecipeQuery.Recipe expected = recipe("recipe:expected", "recipe:expected", "Same label",
                List.of(one(item("minecraft:iron_ingot", 1))), List.of(one(item("create:gear", 1))), false, true, List.of());
        RecipeQuery.Recipe otherInput = recipe("recipe:other", "recipe:other", "Same label",
                List.of(one(item("minecraft:copper_ingot", 1))), List.of(one(item("create:gear", 1))), false, true, List.of());
        RecipeQuery.Selection selected = RecipeQuery.select(List.of(expected, otherInput), List.of(),
                item("create:gear", 1), item("minecraft:iron_ingot", 1));
        assertEquals(List.of("recipe:expected"), selected.matches().stream().map(RecipeQuery.Recipe::recipeId).toList());
    }

    @Test
    void duplicatesMergeByRealIdAndTypedOutputWhileDistinctSameLabelRecipesRemain() {
        RecipeQuery.Recipe nativeRecipe = recipe("recipe:mod:press", "mod:press", "Press",
                List.of(one(item("minecraft:iron_ingot", 1))), List.of(one(item("mod:plate", 1))), false, true, List.of());
        RecipeQuery.Recipe jeiDuplicate = recipe("recipe:mod:press", "mod:press", "Press",
                List.of(one(item("minecraft:iron_ingot", 1))), List.of(one(item("mod:plate", 1))), true, true, List.of());
        RecipeQuery.Recipe distinct = recipe("recipe:other:press", "other:press", "Press",
                List.of(one(item("minecraft:iron_ingot", 1))), List.of(one(item("other:plate", 1))), true, true, List.of());
        RecipeQuery.Recipe sameIdDifferentOutput = recipe("recipe:mod:press", "mod:press", "Press",
                List.of(one(item("minecraft:gold_ingot", 1))), List.of(one(item("mod:gear", 1))), true, true, List.of());
        List<RecipeQuery.Recipe> merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiDuplicate, distinct, sameIdDifferentOutput));
        assertEquals(3, merged.size());
        assertEquals(1, merged.stream().filter(r -> "mod:press".equals(r.recipeId())
                && r.outputs().stream().anyMatch(slot -> slot.matches(item("mod:plate", 1)))).count());
        assertTrue(merged.stream().anyMatch(r -> "mod:press".equals(r.recipeId())
                && r.outputs().stream().anyMatch(slot -> slot.matches(item("mod:gear", 1)))));
        assertEquals(2, RecipeQuery.merge(List.of(), List.of(
                recipe("jei-ephemeral:a", null, "display", List.of(), List.of(one(item("a:out", 1))), true, true, List.of()),
                recipe("jei-ephemeral:b", null, "display", List.of(), List.of(one(item("b:out", 1))), true, true, List.of()))).size());
    }

    @Test
    void partialLayoutsAndCustomTypesRemainExplicitAndFallbackKeepsNativeData() {
        RecipeQuery.Slot unknown = new RecipeQuery.Slot(
                List.of(new RecipeQuery.Value(RecipeQuery.Kind.OTHER, "custom", 0)), null, false);
        RecipeQuery.Recipe partial = recipe("recipe:partial", "recipe:partial", "Partial",
                List.of(unknown, one(fluid("create:honey", 81))), List.of(one(item("create:result", 1))),
                true, false, List.of("category/layout failed", "custom ingredient"));
        List<String> notices = RecipeQuery.notices(List.of(partial));
        assertTrue(notices.contains("category/layout failed"));
        assertTrue(notices.contains("some recipes have unreadable input slots"));
        assertTrue(RecipeQuery.describe(unknown, id -> id).contains("unknown type"));
        RecipeQuery.Recipe outputIncomplete = new RecipeQuery.Recipe("recipe:output-gap", "output:gap",
                "create:mixing", "", List.of(), List.of(unknown), "", true, false, true, List.of("custom output"));
        assertTrue(RecipeQuery.notices(List.of(outputIncomplete)).contains("some recipes have unreadable output slots"));
        assertEquals(1, RecipeQuery.select(List.of(partial), null, item("create:result", 1), null).matches().size(),
                "unready/absent JEI must leave the current native result available");
        assertEquals("fluid create:honey 81 mB", RecipeQuery.describe(one(fluid("create:honey", 81)), id -> id));
    }

    @Test
    void bothOutputAndIngredientNoMatchesUseHonestCoverageText() {
        RecipeQuery.Value output = item("create:missing_output", 1);
        RecipeQuery.Value ingredient = fluid("create:missing_fluid", 1);
        RecipeQuery.Selection noOutput = RecipeQuery.select(List.of(), List.of(), output, null);
        RecipeQuery.Selection noIngredient = RecipeQuery.select(List.of(), List.of(), null, ingredient);
        assertTrue(noOutput.matches().isEmpty());
        assertTrue(noIngredient.matches().isEmpty());
        for (String text : List.of(RecipeQuery.formatNoMatch(output, null, List.of("JEI 未就绪")),
                RecipeQuery.formatNoMatch(null, ingredient, List.of("布局未能读取")))) {
            // One line naming the miss and the coverage as a note; that a miss covers only readable
            // data is said once in the find_recipes description, not on every empty result.
            assertTrue(text.startsWith("No recipes found"), text);
            assertTrue(text.contains("Note: "), text);
            assertFalse(text.contains("不代表"), text);
        }
    }

    @Test
    void nativeTagAndJeiAlternativesDescribeOneCountedInput() {
        var choices = List.of(item("minecraft:oak_planks", 4), item("minecraft:birch_planks", 4));
        var nativeRecipe = recipe("recipe:table", "minecraft:table", "",
                List.of(new RecipeQuery.Slot(choices, "#minecraft:planks", true)),
                List.of(one(item("minecraft:crafting_table", 1))), false, true, List.of());
        var jeiRecipe = recipe("recipe:table", "minecraft:table", "",
                List.of(new RecipeQuery.Slot(choices, null, true)),
                List.of(one(item("minecraft:crafting_table", 1))), true, true, List.of());
        var merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiRecipe)).get(0);
        assertEquals(1, merged.inputs().size(), "JEI expansion must not duplicate the native tag material");
        assertEquals("#minecraft:planks x4", RecipeQuery.describe(merged.inputs().get(0), id -> id));
    }

    @Test
    void repeatedOutputSlotsAndTheirAmountsAreNotCollapsedIntoOneOutcome() {
        var nativeRecipe = recipe("recipe:ore", "create:crushing/ore", "",
                List.of(), List.of(one(item("minecraft:diamond", 1))), false, true, List.of());
        var jeiRecipe = recipe("recipe:ore", "create:crushing/ore", "",
                List.of(), List.of(one(item("minecraft:diamond", 2)), one(item("minecraft:diamond", 1))),
                true, true, List.of("chance unknown"));
        var merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiRecipe)).get(0);
        assertEquals(2, merged.outputs().size(), "separate output slots are not a single guaranteed outcome");
        assertEquals(List.of(2, 1), merged.outputs().stream().map(s -> s.choices().get(0).amount()).toList());
    }

    @Test
    void emptyRegistryPathsCannotMasqueradeAsRealRecipeIds() {
        var display = recipe("jei-ephemeral:cutting:1", "minecraft:", "",
                List.of(), List.of(one(item("minecraft:stone", 1))), true, true, List.of());
        assertNull(display.recipeId(), "Create's condensed display uses an empty source path");
    }

    @Test
    void itemInventoryHintsNeverCountFluidsOrReuseOverlappingChoices() {
        var planks = new RecipeQuery.Slot(List.of(item("minecraft:oak_planks", 4), item("minecraft:birch_planks", 4)),
                "#minecraft:planks", true);
        assertTrue(RecipeQuery.itemShortfall(List.of(planks), java.util.Map.of("minecraft:oak_planks", 2))
                .contains("short 2 of 4"));
        assertTrue(RecipeQuery.itemShortfall(List.of(planks), java.util.Map.of("minecraft:oak_planks", 2, "minecraft:birch_planks", 2))
                .contains("have all items"));
        assertEquals("", RecipeQuery.itemShortfall(List.of(one(fluid("minecraft:water", 250))),
                java.util.Map.of("minecraft:water", 250)));
        assertEquals("", RecipeQuery.itemShortfall(List.of(planks, one(item("minecraft:oak_planks", 1))),
                java.util.Map.of("minecraft:oak_planks", 4)));
        assertEquals("", RecipeQuery.itemShortfall(List.of(new RecipeQuery.Slot(List.of(item("mod:nbt_item", 1)), null, false)),
                java.util.Map.of("mod:nbt_item", 5)));
    }

    @Test
    void revisionHelperChangesOnWorldOrReloadInvalidation() {
        long before = RecipeQuery.nextRevision(17);
        assertEquals(18, before);
        assertEquals(0, RecipeQuery.nextRevision(Long.MAX_VALUE));
    }
}
