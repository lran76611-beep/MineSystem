package com.minesystem.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Uploads the wheel's PNGs through Minecraft's native image path.
 *
 * <p>The normal resource texture path also supports PNG files, but it leaves texture creation and
 * filtering to the resource reload pipeline. The HUD already proves that a decoded {@link NativeImage}
 * can be uploaded as a dynamic texture and then drawn as an ordinary texture. The wheel uses that same
 * path so its source pixels, alpha and filtering are explicit rather than implicit in the resource loader.
 *
 * <p>Creation happens lazily from {@link AisysRadialScreen#render}, which is the client render thread.
 * The cache keeps the dynamic texture alive for the client session; eight 256px images are small enough
 * that keeping the GPU uploads resident is preferable to recreating them every time the wheel opens.
 */
@OnlyIn(Dist.CLIENT)
final class AisysRadialTextures {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String DYNAMIC_DIR = "radial_dynamic/";
    private static final Map<String, ResourceLocation> LOCATIONS = new HashMap<>();
    private static final Map<String, DynamicTexture> TEXTURES = new HashMap<>();

    private AisysRadialTextures() {
    }

    /** Returns the uploaded texture for an entry, or null when its source cannot be decoded. */
    @SuppressWarnings({"deprecation", "removal"})
    static synchronized ResourceLocation texture(String id) {
        ResourceLocation known = LOCATIONS.get(id);
        if (known != null) return known;

        ResourceLocation source = AisysRadialIcons.texture(id);
        if (source == null) return null;

        Minecraft minecraft = Minecraft.getInstance();
        try (InputStream input = minecraft.getResourceManager().open(source)) {
            NativeImage image = NativeImage.read(input);
            DynamicTexture texture = new DynamicTexture(image);
            // This is the same setting used by the HUD portrait path: smooth reduction without mipmaps.
            texture.setFilter(true, false);

            ResourceLocation location = new ResourceLocation(
                    AisysRadialIcons.NAMESPACE, DYNAMIC_DIR + id);
            minecraft.getTextureManager().register(location, texture);
            TEXTURES.put(id, texture);
            LOCATIONS.put(id, location);
            return location;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot upload radial icon '{}': {}", id, t.toString());
            return null;
        }
    }
}
