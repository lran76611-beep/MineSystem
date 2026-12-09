package com.minesystem.knowledge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies category-first recipe discovery, multi-catalyst preservation, deduplicated summary
 * merging, stock-first ordering, grouped rendering, and single-recipe detail inspection.
 */
class RecipeCategoryPresentationTest {
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("minecraft:iron_ingot", "铁锭"),
            Map.entry("minecraft:raw_iron", "粗铁"),
            Map.entry("minecraft:iron_nugget", "铁粒"),
            Map.entry("minecraft:andesite", "安山岩"),
            Map.entry("create:andesite_alloy", "安山合金"),
            Map.entry("minecraft:crafting_table", "工作台"),
            Map.entry("create:mechanical_crafter", "动力合成器"),
            Map.entry("minecraft:furnace", "熔炉"),
            Map.entry("minecraft:blast_furnace", "高炉"),
            Map.entry("create:mechanical_mixer", "动力搅拌器"),
            Map.entry("create:basin", "工作盆"),
            Map.entry("create:encased_fan", "鼓风机"),
            Map.entry("gtceu:lv_assembler", "基础组装机"),
            Map.entry("gtceu:mv_assembler", "进阶组装机"),
            Map.entry("gtceu:hv_assembler", "高级组装机"),
            Map.entry("gtceu:ev_assembler", "终极组装机"),
            Map.entry("gtceu:iv_assembler", "疯狂组装机"),
            Map.entry("gtceu:luv_assembler", "剧差组装机"),
            Map.entry("gtceu:zpm_assembler", "零点组装机")
    );
    private static final Function<String, String> NAMER = id -> NAMES.getOrDefault(id, id);

    private static RecipeQuery.Value item(String id, int amount) {
        return new RecipeQuery.Value(RecipeQuery.Kind.ITEM, id, amount);
    }

    private static RecipeQuery.Slot slot(String id, int amount) {
        return new RecipeQuery.Slot(List.of(item(id, amount)), null, true);
    }

    @Test
    void mergePreservesAllUsableCatalystsFromJeiAndFormatsOverflow() {
        var nativeRecipe = new RecipeQuery.Recipe("recipe:mod:alloy", "mod:alloy", "minecraft:crafting", "",
                List.of(slot("minecraft:andesite", 2), slot("minecraft:iron_nugget", 2)),
                List.of(slot("create:andesite_alloy", 1)), "", true, true, false, List.of());
        var jeiRecipe = new RecipeQuery.Recipe("recipe:mod:alloy", "mod:alloy", "minecraft:crafting", "Crafting",
                List.of(slot("minecraft:andesite", 2), slot("minecraft:iron_nugget", 2)),
                List.of(slot("create:andesite_alloy", 1)), "minecraft:crafting_table",
                List.of("minecraft:crafting_table", "create:mechanical_crafter"),
                true, true, true, List.of(), List.of());

        RecipeQuery.Recipe merged = RecipeQuery.merge(List.of(nativeRecipe), List.of(jeiRecipe)).get(0);
        assertEquals(List.of("minecraft:crafting_table", "create:mechanical_crafter"), merged.catalysts());
        assertEquals("工作台, 动力合成器", RecipeTool.formatCatalysts(merged.catalysts(), NAMER));

        List<String> sevenMachines = List.of(
                "gtceu:lv_assembler", "gtceu:mv_assembler", "gtceu:hv_assembler", "gtceu:ev_assembler",
                "gtceu:iv_assembler", "gtceu:luv_assembler", "gtceu:zpm_assembler");
        String folded = RecipeTool.formatCatalysts(sevenMachines, NAMER);
        assertTrue(folded.contains("基础组装机") && folded.contains("剧差组装机"), folded);
        assertFalse(folded.contains("零点组装机"), folded);
        assertTrue(folded.contains("7"), folded);
    }

    @Test
    void mergeCategoriesDeduplicatesVanillaAliasesWithoutDoubleCounting() {
        var nativeSmelt1 = new RecipeQuery.Recipe("recipe:minecraft:iron_from_raw", "minecraft:iron_from_raw",
                "minecraft:smelting", "", List.of(slot("minecraft:raw_iron", 1)),
                List.of(slot("minecraft:iron_ingot", 1)), "", true, true, false, List.of());
        var nativeSmelt2 = new RecipeQuery.Recipe("recipe:minecraft:iron_from_ore", "minecraft:iron_from_ore",
                "minecraft:smelting", "", List.of(slot("minecraft:raw_iron", 1)),
                List.of(slot("minecraft:iron_ingot", 1)), "", true, true, false, List.of());
        var jeiFurnace = new RecipeQuery.CategorySummary("minecraft:furnace", "Smelting", 3,
                List.of("minecraft:furnace"),
                List.of("minecraft:iron_from_raw", "minecraft:iron_from_ore", "mod:iron_from_dust"), 0);
        var jeiMixing = new RecipeQuery.CategorySummary("create:mixing", "Mixing", 2,
                List.of("create:mechanical_mixer", "create:basin"), List.of(), 2);

        List<RecipeQuery.CategorySummary> merged = RecipeQuery.mergeCategories(
                List.of(nativeSmelt1, nativeSmelt2), List.of(jeiFurnace, jeiMixing));
        assertEquals(2, merged.size());
        assertEquals("minecraft:smelting", merged.get(0).id());
        assertEquals("Smelting", merged.get(0).label());
        assertEquals(3, merged.get(0).count(), "Shared smelting recipe IDs must not be counted twice");
        assertEquals(List.of("minecraft:furnace"), merged.get(0).catalysts());
        assertEquals("create:mixing", merged.get(1).id());
        assertEquals(2, merged.get(1).count());
        assertEquals(List.of("create:mechanical_mixer", "create:basin"), merged.get(1).catalysts());
    }

    @Test
    void autoSummaryTriggersOnlyForLargeMultiCategoryResults() {
        var small = List.of(
                new RecipeQuery.CategorySummary("minecraft:crafting", "Crafting", 4, List.of("minecraft:crafting_table")),
                new RecipeQuery.CategorySummary("create:mixing", "Mixing", 6, List.of("create:mechanical_mixer")));
        assertFalse(RecipeTool.shouldAutoSummarize(small), "2 categories render recipes directly in 1 step");

        var fewAcrossThree = List.of(
                new RecipeQuery.CategorySummary("minecraft:crafting", "Crafting", 2, List.of()),
                new RecipeQuery.CategorySummary("minecraft:smelting", "Smelting", 3, List.of()),
                new RecipeQuery.CategorySummary("create:mixing", "Mixing", 3, List.of()));
        assertFalse(RecipeTool.shouldAutoSummarize(fewAcrossThree), "<= 8 recipes render directly in 1 step");

        var large = List.of(
                new RecipeQuery.CategorySummary("minecraft:crafting", "Crafting", 4, List.of("minecraft:crafting_table")),
                new RecipeQuery.CategorySummary("minecraft:smelting", "Smelting", 6, List.of("minecraft:furnace")),
                new RecipeQuery.CategorySummary("create:mixing", "Mixing", 5, List.of("create:mechanical_mixer", "create:basin")));
        assertTrue(RecipeTool.shouldAutoSummarize(large), "> 8 recipes across >= 3 categories auto-summarize first");

        String summaryText = RecipeTool.renderCategories(large, List.of(), item("minecraft:iron_ingot", 1),
                null, Pagination.of(null), NAMER);
        assertTrue(summaryText.contains("minecraft:crafting") && summaryText.contains("create:mixing"), summaryText);
        assertTrue(summaryText.contains("动力搅拌器") && summaryText.contains("工作盆"), summaryText);
    }

    @Test
    void categoryFilterMatchesIdsAliasesLabelsAndCatalystDisplayNames() {
        List<String> mixingBlocks = List.of("create:mechanical_mixer", "create:basin");
        assertTrue(RecipeTool.matchesCategoryFilter("create:mixing", "create:mixing", "搅拌", mixingBlocks, NAMER));
        assertTrue(RecipeTool.matchesCategoryFilter("mixing", "create:mixing", "搅拌", mixingBlocks, NAMER));
        assertTrue(RecipeTool.matchesCategoryFilter("搅拌", "create:mixing", "搅拌", mixingBlocks, NAMER));
        assertTrue(RecipeTool.matchesCategoryFilter("工作盆", "create:mixing", "搅拌", mixingBlocks, NAMER));
        assertTrue(RecipeTool.matchesCategoryFilter("minecraft:furnace", "minecraft:smelting", "烧炼",
                List.of("minecraft:furnace"), NAMER));
        assertFalse(RecipeTool.matchesCategoryFilter("blasting", "create:mixing", "搅拌", mixingBlocks, NAMER));
    }

    @Test
    void groupedRenderingListsCatalystsOncePerGroupAndStockOrderingPrioritizesCraftable() {
        var rMissing = new RecipeQuery.Recipe("recipe:c1", "mod:c1", "create:mixing", "搅拌",
                List.of(slot("minecraft:andesite", 4)), List.of(slot("create:andesite_alloy", 1)),
                "create:mechanical_mixer", List.of("create:mechanical_mixer", "create:basin"),
                true, true, true, List.of(), List.of());
        var rReady = new RecipeQuery.Recipe("recipe:c2", "mod:c2", "create:mixing", "搅拌",
                List.of(slot("minecraft:iron_nugget", 2)), List.of(slot("create:andesite_alloy", 1)),
                "create:mechanical_mixer", List.of("create:mechanical_mixer", "create:basin"),
                true, true, true, List.of(), List.of());
        var rCraft = new RecipeQuery.Recipe("recipe:v1", "minecraft:v1", "minecraft:crafting", "合成",
                List.of(slot("minecraft:andesite", 2)), List.of(slot("create:andesite_alloy", 1)),
                "minecraft:crafting_table", List.of("minecraft:crafting_table", "create:mechanical_crafter"),
                true, true, true, List.of(), List.of());

        List<RecipeQuery.Recipe> ordered = RecipeTool.orderGroupedByStock(
                List.of(rMissing, rCraft, rReady), Map.of("minecraft:iron_nugget", 4, "minecraft:andesite", 1));
        assertEquals(List.of("mod:c2", "mod:c1", "minecraft:v1"),
                ordered.stream().map(RecipeQuery.Recipe::recipeId).toList(),
                "Recipes stay grouped by category with craftable recipes sorted first within each group");

        String text = RecipeTool.render(ordered, List.of(), item("create:andesite_alloy", 1),
                null, Pagination.of(null), false, NAMER);
        assertEquals(1, countOccurrences(text, "动力搅拌器"), "Group catalysts are shown once per group: " + text);
        assertTrue(text.contains("工作盆") && text.contains("动力合成器"), text);
        assertTrue(text.contains("1. 铁粒 x2 → 安山合金"), text);
        assertTrue(text.contains("2. 安山岩 x4 → 安山合金"), text);

        String single = RecipeTool.renderSingle(rReady, 1, 3, List.of(), item("create:andesite_alloy", 1),
                null, true, NAMER);
        assertTrue(single.contains("动力搅拌器") && single.contains("工作盆") && single.contains("{id: mod:c2}"), single);
    }

    @Test
    void schemaExposesCategoryModeAndRecipeIndexParameters() {
        JsonObject props = new RecipeTool().parametersSchema().getAsJsonObject("properties");
        assertTrue(props.has("category"));
        assertTrue(props.has("mode"));
        assertTrue(props.has("recipe_index"));
    }

    private static int countOccurrences(String text, String needle) {
        int n = 0, idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            n++;
            idx += needle.length();
        }
        return n;
    }
}
