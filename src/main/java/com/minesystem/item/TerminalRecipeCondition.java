package com.minesystem.item;

import com.minesystem.AisysMod;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.common.crafting.conditions.IConditionSerializer;

/**
 * {@code "type": "minesystem:terminal_recipe_enabled"}: true unless {@link TerminalConfig#RECIPE_ENABLED}
 * is off. Guards the built-in terminal recipe so a pack can switch it off without a datapack override.
 */
public final class TerminalRecipeCondition implements ICondition {

    @SuppressWarnings({"deprecation", "removal"})
    public static final ResourceLocation ID = new ResourceLocation(AisysMod.MODID, "terminal_recipe_enabled");
    public static final TerminalRecipeCondition INSTANCE = new TerminalRecipeCondition();

    private TerminalRecipeCondition() {
    }

    @Override
    public ResourceLocation getID() {
        return ID;
    }

    @Override
    public boolean test(IContext context) {
        return TerminalConfig.recipeEnabled();
    }

    @Override
    public String toString() {
        return "terminal_recipe_enabled";
    }

    public static final IConditionSerializer<TerminalRecipeCondition> SERIALIZER = new IConditionSerializer<>() {
        @Override
        public void write(JsonObject json, TerminalRecipeCondition value) {
        }

        @Override
        public TerminalRecipeCondition read(JsonObject json) {
            return INSTANCE;
        }

        @Override
        public ResourceLocation getID() {
            return ID;
        }
    };
}
