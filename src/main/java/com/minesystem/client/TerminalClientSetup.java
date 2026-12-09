package com.minesystem.client;

import com.minesystem.AisysMod;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterItemDecorationsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Client registration for the system terminal: its two screen models and its slot decoration. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class TerminalClientSetup {

    private TerminalClientSetup() {
    }

    @SubscribeEvent
    public static void registerModels(ModelEvent.RegisterAdditional event) {
        event.register(TerminalItemRenderer.IDLE);
        event.register(TerminalItemRenderer.CALLING);
    }

    @SubscribeEvent
    public static void registerDecorations(RegisterItemDecorationsEvent event) {
        event.register(AisysMod.SYSTEM_LINK.get(), new TerminalDecorator());
    }
}
