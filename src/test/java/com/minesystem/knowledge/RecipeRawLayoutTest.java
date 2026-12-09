package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeRawLayoutTest {
    @Test
    void retainsRawSlotOrderDuplicatesEmptyUnknownRolesAndLayoutsAcrossMerge() {
        var ingredient = new RecipeQuery.RawIngredient("demo:thing", "unsupported", "", "", "", null);
        var slots = List.of(
                new RecipeQuery.RawSlot(0, "INPUT", "", "readable", List.of(ingredient)),
                new RecipeQuery.RawSlot(1, "INPUT", "", "readable", List.of(ingredient)),
                new RecipeQuery.RawSlot(2, "CATALYST", "tool", "empty", List.of()),
                new RecipeQuery.RawSlot(3, "RENDER_ONLY", "", "unreadable-ingredients", List.of()));
        var raw = new RecipeQuery.RawLayout("demo:category", "focused", slots);
        var output = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:out", 1)), null, true);
        var a = new RecipeQuery.Recipe("recipe:demo:r", "demo:r", "demo:type", "", List.of(), List.of(output), "", true, true, true, List.of(), List.of(raw));
        var b = new RecipeQuery.Recipe("recipe:demo:r", "demo:r", "demo:type", "", List.of(), List.of(output), "", true, true, false, List.of(), List.of(new RecipeQuery.RawLayout("demo:category", "neutral", slots)));
        var merged = RecipeQuery.merge(List.of(a), List.of(b)).get(0);
        assertEquals(2, merged.rawLayouts().size());
        assertEquals(List.of(0, 1, 2, 3), merged.rawLayouts().get(0).slots().stream().map(RecipeQuery.RawSlot::ordinal).toList());
        assertEquals("INPUT", merged.rawLayouts().get(0).slots().get(1).role());
        assertEquals(4, merged.rawLayouts().get(0).slots().size());
        List<String> rendered = RecipeQuery.describeRawLayouts(merged.rawLayouts());
        assertTrue(String.join("\n", rendered).contains("[CATALYST] tool — empty"));
        assertTrue(String.join("\n", rendered).contains("[RENDER_ONLY] — unreadable-ingredients"));
        assertTrue(String.join("\n", rendered).contains("slot #1 [INPUT]"));
    }
    @Test
    void mergeReconcilesEvidenceWithoutAddingNativeAndJeiQuantities() {
        var nativeInput = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:ore", 2)), null, true);
        var jeiInput = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:ore", 3)), null, true);
        var output = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:ingot", 1)), null, true);
        var nativeRecipe = new RecipeQuery.Recipe("recipe:demo:r", "demo:r", "demo:type", "", List.of(nativeInput), List.of(output), "", true, true, false, List.of());
        var jeiRecipe = new RecipeQuery.Recipe("recipe:demo:r", "demo:r", "demo:type", "", List.of(jeiInput), List.of(output), "", true, true, true, List.of());
        var merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiRecipe)).get(0);
        assertEquals(1, merged.inputs().size());
        assertEquals(3, merged.inputs().get(0).choices().get(0).amount());
    }

    @Test
    void repeatedJeiInputsContributeTheirTotalWithoutDuplicatingNativeEvidence() {
        var ore = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:ore", 1)), null, true);
        var out = new RecipeQuery.Slot(List.of(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:out", 1)), null, true);
        var nativeRecipe = new RecipeQuery.Recipe("r", "demo:r", "demo:type", "", List.of(ore), List.of(out), "", true, true, false, List.of());
        var jei = new RecipeQuery.Recipe("r", "demo:r", "demo:type", "", List.of(ore, ore), List.of(out), "", true, true, true, List.of());
        assertEquals(2, RecipeQuery.merge(List.of(nativeRecipe), List.of(jei)).get(0).inputs().get(0).choices().get(0).amount());
    }

    @Test
    void focusedUnreadableRecipeSurvivesSelectionAndActualTextAndCardProjection() {
        var focus = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:result", 1);
        var slots = java.util.stream.IntStream.range(0, 48).mapToObj(i ->
                new RecipeQuery.RawSlot(i, i % 2 == 0 ? "CATALYST" : "RENDER_ONLY", "original-" + i, "empty", List.of())).toList();
        var raw = new RecipeQuery.RawLayout("demo:category", "neutral", slots, focus, true);
        var recipe = new RecipeQuery.Recipe("r", "demo:r", "demo:category", "", List.of(), List.of(), "", false, false, true,
                List.of("Unresolved typed output; focused membership only"), List.of(raw));
        assertEquals(List.of(recipe), RecipeQuery.select(List.of(), List.of(recipe), focus, null).matches());
        var unrelated = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:other", 1);
        assertTrue(RecipeQuery.select(List.of(), List.of(recipe), unrelated, null).matches().isEmpty());
        assertTrue(RecipeQuery.select(List.of(), List.of(recipe), focus, unrelated).matches().isEmpty());
        String text = RecipeTool.render(List.of(recipe), recipe.notices(), focus, null, Pagination.of(null), false, id -> id);
        List<String> defaultCard = RecipeTool.cardSlotLines(recipe);
        List<String> detailCard = RecipeTool.cardSlotLines(recipe, true);
        for (String line : RecipeQuery.describeRawLayouts(List.of(raw))) {
            assertFalse(text.contains(line), "default receipt must not leak debug layout: " + line);
            assertFalse(defaultCard.contains(line), "default card must not leak debug layout: " + line);
            assertTrue(detailCard.contains(line), line);
        }
        assertFalse(text.contains("{id:"), text);
        assertFalse(text.contains("slot #"), text);
        assertTrue(text.contains("Some slots could not be read"), text);
        String detail = RecipeTool.render(List.of(recipe), recipe.notices(), focus, null, Pagination.of(null), true, id -> id);
        for (String line : RecipeQuery.describeRawLayouts(List.of(raw))) assertTrue(detail.contains(line), line);
        assertTrue(detail.contains("{id: demo:r}"), detail);
        assertTrue(detail.contains("slot #47"), detail);
        assertEquals("demo:category", RecipeTool.cardRecipeLabel(recipe, false));
        assertEquals("demo:category：demo:r", RecipeTool.cardRecipeLabel(recipe, true));
    }

    @Test
    void detailLayoutListsAtMostFiveAlternativesPerSlotWithOverflowCount() {
        var many = java.util.stream.IntStream.range(0, 200).mapToObj(i ->
                new RecipeQuery.RawIngredient("ITEM", "readable", "Member " + i, "uid" + i, "demo:m" + i, null)).toList();
        var slot = new RecipeQuery.RawSlot(0, "INPUT", "", "readable", many);
        String text = String.join("\n", RecipeQuery.describeRawLayouts(
                List.of(new RecipeQuery.RawLayout("demo:category", "neutral", List.of(slot)))));
        assertEquals(5, text.split("uid=", -1).length - 1, text);
        assertTrue(text.contains("Member 4") && !text.contains("Member 5 "), text);
        assertTrue(text.contains("…(200)"), text);
    }

    @Test
    void oversizedDetailResultIsCutAtALineBoundaryWithANotice() {
        var focus = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "demo:result", 1);
        var slots = java.util.stream.IntStream.range(0, 40).mapToObj(i ->
                new RecipeQuery.RawSlot(i, "INPUT", "slot-name-" + "x".repeat(60), "readable", List.of())).toList();
        var recipes = java.util.stream.IntStream.range(0, 40).mapToObj(r ->
                new RecipeQuery.Recipe("r" + r, "demo:r" + r, "demo:category", "", List.of(), List.of(), "", false, false, true,
                        List.of(), List.of(new RecipeQuery.RawLayout("demo:category", "neutral", slots)))).toList();
        String detail = RecipeTool.render(recipes, List.of(), focus, null, Pagination.of(null), true, id -> id);
        assertTrue(detail.contains("detail output cut at 12000 characters"), detail.substring(Math.max(0, detail.length() - 300)));
        assertTrue(detail.length() <= 12_000 + 200, "length " + detail.length());
        String normal = RecipeTool.render(recipes, List.of(), focus, null, Pagination.of(null), false, id -> id);
        assertFalse(normal.contains("detail output cut"), "normal output is not capped by the detail cap");
    }
}
