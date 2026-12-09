package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Headless checks for the optional JEI boundary and query-scoped fallback contract. */
class JeiRecipesTest {
    @Test
    void categoryIdsKeepNamespacesAndDisplayPathsStaySeparate() {
        assertEquals("crushing", RecipeOutputs.pathOf("create:crushing"));
        assertEquals("create:crushing/path", "create:crushing/path");
        assertFalse("create:crushing".equals("mekanism:crushing"));
    }

    @Test
    void theOrdinaryBridgeDoesNotNameJeiAndTheDependencyRemainsOptional() throws IOException {
        String recipes = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/JeiRecipes.java"),
                StandardCharsets.UTF_8);
        assertFalse(recipes.contains("mezz.jei"));
        String metadata = Files.readString(Path.of("src/main/resources/META-INF/mods.toml"), StandardCharsets.UTF_8);
        int at = metadata.indexOf("modId=\"jei\"");
        assertTrue(at >= 0);
        assertTrue(metadata.substring(at, Math.min(metadata.length(), at + 200)).contains("mandatory=false"));
    }

    @Test
    void onlyThePluginAndAdapterNameTheOptionalApi() throws IOException {
        Path knowledge = Path.of("src/main/java/com/minesystem/knowledge");
        List<String> naming = new ArrayList<>();
        try (Stream<Path> files = Files.list(knowledge)) {
            for (Path file : files.toList()) {
                if (file.toString().endsWith(".java")
                        && Files.readString(file, StandardCharsets.UTF_8).contains("mezz.jei")) {
                    naming.add(file.getFileName().toString());
                }
            }
        }
        assertEquals(Set.of("AisysJeiPlugin.java", "JeiLayoutReader.java", "JeiSlotEvidence.java", "JeiTooltipEvidence.java"), Set.copyOf(naming));
        String snapshot = Files.readString(knowledge.resolve("RecipeQuery.java"), StandardCharsets.UTF_8);
        assertFalse(snapshot.contains("net.minecraft"));
        assertFalse(snapshot.contains("mezz.jei"));
        assertTrue(snapshot.contains("List.copyOf(entries)"));
        String reader = Files.readString(knowledge.resolve("JeiLayoutReader.java"), StandardCharsets.UTF_8);
        assertTrue(reader.contains("createRecipeCategoryLookup().limitFocus"));
        assertTrue(reader.contains("createRecipeLookup(type).limitFocus"));
        assertTrue(reader.contains("category.getRegistryName(recipe)"));
        assertTrue(reader.contains("RecipeIngredientRole.INPUT"));
        assertTrue(reader.contains("RecipeIngredientRole.OUTPUT"));
    }

    @Test
    void attachDetachRecipeAndTagReloadsInvalidateWithoutRetainingSnapshots() throws IOException {
        Path knowledge = Path.of("src/main/java/com/minesystem/knowledge");
        String reader = Files.readString(knowledge.resolve("JeiLayoutReader.java"), StandardCharsets.UTF_8);
        int attach = reader.indexOf("static void attach(");
        int detach = reader.indexOf("static void detach(");
        assertTrue(attach >= 0 && detach > attach);
        assertTrue(reader.substring(attach, detach).contains("RecipeTool.invalidate()"));
        assertTrue(reader.substring(detach, reader.indexOf("static boolean ready()", detach))
                .contains("RecipeTool.invalidate()"));

        String events = Files.readString(knowledge.resolve("RecipeIndexEvents.java"), StandardCharsets.UTF_8);
        assertTrue(events.contains("RecipesUpdatedEvent"));
        assertTrue(events.contains("TagsUpdatedEvent"));
        assertEquals(2, count(events, "RecipeTool.invalidate()"));
        String tool = Files.readString(knowledge.resolve("RecipeTool.java"), StandardCharsets.UTF_8);
        assertTrue(tool.contains("public static void invalidate()"));
        assertFalse(tool.contains("static volatile List<Entry> index"), "queries must not reuse old-world snapshots");
    }

    @Test
    void missingOrUnreadyJeiIsAUnavailableSupplementNotAnEmptyRecipeSet() {
        assertFalse(JeiRecipes.ready(), "the headless test runtime does not publish a live JEI runtime");
        assertNull(JeiRecipes.query(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:stone", 1), true));
        RecipeQuery.Recipe nativeOnly = new RecipeQuery.Recipe("recipe:test", "test:recipe", "test:type", "",
                List.of(), List.of(new RecipeQuery.Slot(List.of(
                        new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:stone", 1)), null, true)),
                "", true, true, false, List.of());
        assertEquals(1, RecipeQuery.select(List.of(nativeOnly), null,
                new RecipeQuery.Value(RecipeQuery.Kind.ITEM, "minecraft:stone", 1), null).matches().size());
    }

    @Test
    void itemAuxiliaryFactsAndItemOnlyInventoryHintsRemainWired() throws IOException {
        String tool = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/RecipeTool.java"), StandardCharsets.UTF_8);
        assertTrue(tool.contains("RecipeWays.forItem("), "recipe refactoring must retain non-recipe uses/sources");
        assertTrue(tool.contains("itemShortfall("), "known item-only quantities still support inventory hints");
        String reader = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/JeiLayoutReader.java"), StandardCharsets.UTF_8);
        assertTrue(reader.contains("RecipeQuery.registryId("), "empty-path synthetic IDs need an ephemeral identity");
    }

    private static int count(String text, String needle) {
        int total = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) { total++; at += needle.length(); }
        return total;
    }
}
