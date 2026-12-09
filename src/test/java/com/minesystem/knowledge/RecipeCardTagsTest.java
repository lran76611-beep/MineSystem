package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RecipeCardTagsTest {
    @Test void collectsOutputMachineAndEveryIngredientMod() {
        List<String> mods = RecipeTool.recipeMods("minecraft:stone", "create:mixing", List.of(
                new RecipeTool.Slot(List.of("botania:mana_ingot", "minecraft:iron_ingot"), "#forge:ingots"),
                new RecipeTool.Slot(List.of("create:brass_ingot"), null)));
        assertEquals(List.of("Minecraft", "create", "botania"), mods);
        assertFalse(mods.contains("forge"));
        assertFalse(mods.contains("unknown"));
        KnowledgeCard card = new KnowledgeCard();
        card.kind = "recipe";
        card.tags = CardTags.authorTags(mods, List.of());
        CardTags.normalize(card);
        assertEquals(List.of("category:recipe", "mod:Minecraft", "mod:create", "mod:botania"), card.tags);
    }

    @Test void missingMachineMetadataDoesNotAddAnUnknownFacetToKnownItems() {
        assertEquals(List.of("Minecraft"), RecipeTool.recipeMods("minecraft:stone", "crafting", List.of()));
        assertEquals(List.of("unknown"), RecipeTool.recipeMods("", "", List.of()));
    }
}
