package com.minesystem.client;

import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** Compatibility entrypoint: the former story page now opens the shared shell on its story tab. */
@OnlyIn(Dist.CLIENT)
public final class AisysStoryScreen {
    public static final String PAGE = "screens/story.html";
    private AisysStoryScreen() { }
    public static void open() { Minecraft.getInstance().execute(AisysAffinityScreen::openStory); }
}
