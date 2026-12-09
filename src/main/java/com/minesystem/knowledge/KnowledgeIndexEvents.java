package com.minesystem.knowledge;

import com.minesystem.AisysMod;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Invalidates localized name metadata when client language or resource packs reload. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class KnowledgeIndexEvents {
    private KnowledgeIndexEvents() { }

    @SubscribeEvent
    public static void registerReloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager ->
                KnowledgeSupport.invalidateResourceIndexes());
    }
}
