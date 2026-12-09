package com.minesystem.knowledge;

import com.minesystem.AisysMod;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RecipesUpdatedEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Invalidates recipe-derived state after the client receives datapack recipes or registry tags. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class RecipeIndexEvents {
    private RecipeIndexEvents() { }

    @SubscribeEvent
    public static void onRecipesUpdated(RecipesUpdatedEvent event) {
        RecipeTool.invalidate();
    }

    @SubscribeEvent
    public static void onTagsUpdated(TagsUpdatedEvent event) {
        RecipeTool.invalidate();
        KnowledgeSupport.invalidateTagMetadata();
    }
}
