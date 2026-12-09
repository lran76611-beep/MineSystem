package com.minesystem.item;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The terminal's recipe, models and textures (docs/HANDOFF_FIRST_LINK.md). */
class TerminalAssetsTest {

    private static final Path RES = Path.of("src/main/resources");

    private static JsonObject json(String path) throws Exception {
        return JsonParser.parseString(Files.readString(RES.resolve(path), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    void theRecipeIsShapelessGuardedByTheConfigAndMakesTheTerminal() throws Exception {
        JsonObject recipe = json("data/minesystem/recipes/system_link.json");
        assertEquals("minecraft:crafting_shapeless", recipe.get("type").getAsString());
        assertEquals("minesystem:terminal_recipe_enabled",
                recipe.getAsJsonArray("conditions").get(0).getAsJsonObject().get("type").getAsString());
        assertEquals(TerminalRecipeCondition.ID.toString(),
                recipe.getAsJsonArray("conditions").get(0).getAsJsonObject().get("type").getAsString());
        assertEquals(3, recipe.getAsJsonArray("ingredients").size());
        assertEquals("minesystem:system_link", recipe.getAsJsonObject("result").get("item").getAsString());
    }

    @Test
    void theItemIsDrawnByItsRendererFromTwoAnimatedScreens() throws Exception {
        JsonObject outer = json("assets/minesystem/models/item/system_link.json");
        assertEquals("builtin/entity", outer.get("parent").getAsString());
        assertEquals("front", outer.get("gui_light").getAsString());
        for (String name : new String[]{"system_terminal", "system_terminal_calling"}) {
            JsonObject model = json("assets/minesystem/models/item/" + name + ".json");
            assertEquals("minesystem:item/" + name, model.getAsJsonObject("textures").get("layer0").getAsString());
            assertTrue(Files.isRegularFile(RES.resolve("assets/minesystem/textures/item/" + name + ".png")));
            assertTrue(json("assets/minesystem/textures/item/" + name + ".png.mcmeta").has("animation"));
        }
    }
}
