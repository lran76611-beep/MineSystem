package com.minesystem.item;

import com.minesystem.AisysMod;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Puts the terminal in the Tools and Utilities creative tab. JEI builds its item list from the creative tabs,
 * so without a tab the terminal showed up inside recipes but never in JEI's list or search.
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class TerminalCreativeTab {

    private TerminalCreativeTab() {
    }

    @SubscribeEvent
    public static void onBuildContents(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(AisysMod.SYSTEM_LINK);
        }
    }
}
