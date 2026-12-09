package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless production-pipeline integration tests: native snapshots plus query-scoped JEI-shaped evidence
 * pass through the same merge, conjunctive matcher, and formatter used by RecipeTool. They do not prove
 * real Create rendering, JEI runtime lookup, or in-game machine semantics.
 */
class RecipeQueryIntegrationTest {
    private static RecipeQuery.Value item(String id, int amount) {
        return new RecipeQuery.Value(RecipeQuery.Kind.ITEM, id, amount);
    }
    private static RecipeQuery.Value fluid(String id, int amount) {
        return new RecipeQuery.Value(RecipeQuery.Kind.FLUID, id, amount);
    }
    private static RecipeQuery.Slot slot(RecipeQuery.Value... values) {
        return new RecipeQuery.Slot(List.of(values), null, true);
    }
    private static RecipeQuery.Recipe make(String id, List<RecipeQuery.Slot> inputs,
                                           List<RecipeQuery.Slot> outputs, boolean jei,
                                           boolean complete, List<String> notices) {
        return new RecipeQuery.Recipe("recipe:" + id, id, "create:mixing", "Mixing", inputs, outputs,
                "create:mechanical_mixer", complete, true, jei, notices);
    }

    @Test
    void focusedOutputSupplementAndNativeInputProduceOneAndConditionedCardSnapshot() {
        RecipeQuery.Recipe primaryReadable = make("create:mixing/batch",
                List.of(slot(item("minecraft:iron_ingot", 2))),
                List.of(slot(item("create:main", 1))), false, true, List.of());
        RecipeQuery.Recipe layout = make("create:mixing/batch",
                List.of(slot(item("minecraft:iron_ingot", 2), fluid("create:honey", 250))),
                List.of(slot(item("create:main", 1)), slot(item("create:secondary/byproduct", 3))),
                true, true, List.of("JEI slot layout only"));

        RecipeQuery.Selection query = RecipeQuery.select(List.of(primaryReadable), List.of(layout),
                item("create:secondary/byproduct", 1), fluid("create:honey", 1));
        assertEquals(1, query.matches().size());
        RecipeQuery.Recipe merged = query.matches().get(0);
        assertEquals(1, query.all().size(), "native and JEI representations share the same registered identity");
        assertTrue(merged.outputs().stream().anyMatch(slot -> slot.choices().stream()
                .anyMatch(value -> value.id().equals("create:secondary/byproduct") && value.amount() == 3)));
        assertTrue(merged.inputs().stream().anyMatch(input -> input.matches(fluid("create:honey", 1))));
        assertTrue(RecipeQuery.notices(query.all()).contains("JEI slot layout only"));
        assertTrue(RecipeQuery.notices(query.all()).contains("JEI 仅补充" ) == false,
                "query-scoped coverage wording is supplied by the live adapter, not invented by this fixture");
    }

    @Test
    void customLayoutGapAndAbsentFocusStayVisibleInNoMatchFormatting() {
        RecipeQuery.Recipe incomplete = make("create:sequenced/incomplete",
                List.of(new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.OTHER, "custom", 0)), null, false)),
                List.of(slot(item("create:display_output", 1))), true, false,
                List.of("JEI category/layout failed", "custom ingredient type unresolved"));
        RecipeQuery.Selection noReadableInput = RecipeQuery.select(List.of(), List.of(incomplete), null,
                item("create:missing_ingredient", 1));
        assertTrue(noReadableInput.matches().isEmpty());
        String text = RecipeQuery.formatNoMatch(null, item("create:missing_ingredient", 1),
                RecipeQuery.notices(noReadableInput.all()));
        assertTrue(text.startsWith("No recipes found that use create:missing_ingredient"), text);
        // What could not be read comes first, so the two-note cap keeps it.
        assertTrue(text.contains("some recipes have unreadable input slots"), text);
        assertTrue(text.contains("JEI category/layout failed"), text);
        assertTrue(text.lines().filter(line -> line.startsWith("Note: ")).count() <= Receipt.MAX_NOTES, text);

        RecipeQuery.Selection nativeFallback = RecipeQuery.select(
                List.of(make("vanilla:primary", List.of(slot(item("minecraft:stick", 1))),
                        List.of(slot(item("minecraft:torch", 4))), false, true, List.of())),
                null, item("minecraft:torch", 1), null);
        assertEquals(1, nativeFallback.matches().size(), "an absent/unready JEI result cannot erase native data");
        assertEquals("minecraft:torch x4", RecipeQuery.describe(nativeFallback.matches().get(0).outputs().get(0), id -> id));
    }
    @Test
    void amountDistinctItemAndFluidAlternativesSurviveConversionMergeAndFormatting() throws Exception {
        var add = RecipeQuery.class.getDeclaredMethod("addAlternative", List.class, RecipeQuery.Value.class);
        var values = new java.util.ArrayList<RecipeQuery.Value>();
        for (var value : List.of(item("test:choice", 1), item("test:choice", 4),
                fluid("test:choice", 250), fluid("test:choice", 500), item("test:choice", 4))) {
            add.invoke(null, values, value);
        }
        assertEquals(List.of(item("test:choice", 1), item("test:choice", 4),
                fluid("test:choice", 250), fluid("test:choice", 500)), values);
        var alternatives = new RecipeQuery.Slot(values, null, true);
        assertEquals(2, RecipeQuery.fold(List.of(alternatives, alternatives)).size(),
                "amount variants must not be summed as if each alternative were consumed");
        var nativeRecipe = make("test:amounts", List.of(slot(item("test:choice", 1))),
                List.of(slot(item("test:choice", 1))), false, true, List.of());
        var layout = make("test:amounts", List.of(alternatives), List.of(alternatives), true, true, List.of());
        var selected = RecipeQuery.select(List.of(nativeRecipe), List.of(layout),
                fluid("test:choice", 1), item("test:choice", 1));
        assertEquals(1, selected.matches().size());
        var output = selected.matches().get(0).outputs().get(0);
        assertEquals(values, output.choices());
        assertEquals("test:choice / test:choice x4 / fluid test:choice 250 mB / fluid test:choice 500 mB",
                RecipeQuery.describe(output, id -> id));
        assertEquals("", RecipeQuery.itemShortfall(List.of(alternatives), java.util.Map.of("test:choice", 99)));
        String reader = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/knowledge/JeiSlotEvidence.java"));
        assertTrue(reader.contains("RecipeQuery.addAlternative(values, value)"),
                "the live JEI conversion must use the tested alternative rule");
    }

    @Test
    void taggedVariableAmountsRemainExplicitAndEvidenceMergeDoesNotDropChoices() {
        var variants = new RecipeQuery.Slot(List.of(item("test:choice", 1), item("test:choice", 4)),
                "#test:choices", true);
        assertEquals("#test:choices (test:choice / test:choice x4)", RecipeQuery.describe(variants, id -> id));
        var first = make("test:variants", List.of(variants), List.of(variants), true, true, List.of());
        var second = make("test:variants", List.of(variants), List.of(variants), true, true, List.of());
        var merged = RecipeQuery.merge(List.of(first), List.of(second)).get(0);
        assertEquals(variants.choices(), merged.inputs().get(0).choices());
        assertEquals(variants.choices(), merged.outputs().get(0).choices());
    }

    @Test
    void optionalCardFailuresPreserveTheAlreadyRenderedText() throws Exception {
        var method = RecipeTool.class.getDeclaredMethod("withOptionalCard", String.class, java.util.function.Supplier.class);
        method.setAccessible(true);
        String text = "配方正文与覆盖提示";
        assertEquals(text, method.invoke(null, text, (java.util.function.Supplier<String>) () -> {
            throw new IllegalStateException("synthetic card publication failure");
        }));
        assertEquals(text + " card", method.invoke(null, text, (java.util.function.Supplier<String>) () -> " card"));
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/knowledge/RecipeTool.java"));
        assertTrue(source.contains("withOptionalCard(text, () -> cardFor("));
    }

    @Test
    void throwingTypeLookupCannotAbortTheNextRecipeAndScannerUsesTheGuard() throws Exception {
        var method = RecipeTool.class.getDeclaredMethod("safeType", java.util.function.Supplier.class);
        method.setAccessible(true);
        assertEquals("unknown", method.invoke(null, (java.util.function.Supplier<String>) () -> {
            throw new IllegalStateException("synthetic broken recipe type");
        }));
        assertEquals("test:valid_neighbor", method.invoke(null,
                (java.util.function.Supplier<String>) () -> "test:valid_neighbor"));
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/knowledge/RecipeTool.java"));
        assertTrue(source.contains("safeType(() -> RecipeOutputs.typeOf(recipe))"));
        assertFalse(source.contains("recipe == null ? \"?\" : recipe.getId(), t.toString()"),
                "error reporting must not invoke another failing recipe getter");
    }

}
