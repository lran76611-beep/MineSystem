package com.minesystem.knowledge;

import com.minesystem.AisysMod;
import com.mojang.logging.LogUtils;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

/**
 * The hook JEI uses to hand a mod its runtime.
 *
 * <p>This is how the recipe reader gets its handle: JEI announces itself through a plugin, and the
 * plugin's {@code onRuntimeAvailable} is the only place that handle exists. Being a plugin is also why
 * JEI is in {@code compileOnly} and never shipped - if JEI is absent this class is never loaded,
 * because nothing but JEI ever looks for it.
 *
 * <p>It does nothing else. It is not a recipe category, it registers no ingredients, and it adds
 * nothing to JEI's interface: the mod is a consumer, and the whole point of reading JEI's layouts was
 * to stop writing a second one.
 */
@JeiPlugin
public final class AisysJeiPlugin implements IModPlugin {

    private static final Logger LOGGER = LogUtils.getLogger();
    // The two-argument constructor is deprecated for removal on a newer mapping; 1.20.1 has no
    // alternative, so both categories are suppressed with the reason (see AisysNetwork).
    @SuppressWarnings({"deprecation", "removal"})
    private static final ResourceLocation UID =
            new ResourceLocation(AisysMod.MODID, "recipe_reader");

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        try {
            // Loaded here rather than at the top: this class is only ever loaded BY JEI, so naming the
            // reader's type from here is as safe as naming it from inside the reader's own package.
            JeiLayoutReader.attach(jeiRuntime);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] could not take JEI's runtime: {}", t.toString());
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        JeiLayoutReader.detach();
    }
}
