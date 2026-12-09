package com.minesystem.client;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Where the wheel's icons come from: one 256x256 PNG per entry, named after the entry's own id.
 *
 * <p>Each asset keeps a complete square canvas. The screen renders that canvas as one texture quad
 * instead of cutting a content rectangle out of it; this makes the image's authored proportions the
 * only proportions in play. The source contains genuine high-resolution colour and edge detail, while
 * the transparent margin keeps naturally wide or tall subjects centred without distortion.
 *
 * <p>Shipping the image files means the wheel can carry distinct colour and shape for every panel,
 * while the runtime still has one explicit resource path per entry. A missing file remains a real
 * loading failure rather than silently turning into an unrelated glyph.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysRadialIcons {

    /** An icon's source-image edge in pixels. The screen chooses its GUI destination independently. */
    public static final int SIZE = 256;

    /**
     * The namespace the icons are filed under.
     *
     * <p>Written out rather than read from {@code AisysMod}: that class registers content in its
     * static initialiser, so a unit test cannot load it, and this class is checked by a unit test.
     * {@code AisysRadialTest} pins the copy to the original instead.
     */
    static final String NAMESPACE = "minesystem";

    /** Where the files live, relative to the mod's asset root. */
    private static final String DIR = "textures/gui/wheel/";

    /** The ids that have art. Anything outside this set has none, and the caller draws its own. */
    private static final Set<String> SHIPPED =
            Set.of("chat", "quests", "goals", "affinity", "story", "cards", "settings", "persona", "shop", "guide");

    /** Non-transparent pixel bounds in each source image, retained for resource validation. */
    private static final Map<String, Bounds> BOUNDS = Map.of(
            "chat", new Bounds(16, 20, 224, 215),
            "quests", new Bounds(40, 16, 175, 224),
            "goals", new Bounds(17, 16, 221, 224),
            "affinity", new Bounds(16, 28, 224, 199),
            "story", new Bounds(16, 28, 224, 199),
            "cards", new Bounds(16, 17, 224, 222),
            "settings", new Bounds(16, 18, 224, 219),
            "persona", new Bounds(16, 26, 224, 203),
            // Placeholder coins until the shop's own icon is drawn; regenerate the bounds with it.
            "shop", new Bounds(31, 16, 193, 224),
            "guide", new Bounds(29, 16, 197, 224));

    /** The non-transparent crop for an icon, or null when the entry has no shipped art. */
    public static Bounds bounds(String id) {
        return id == null ? null : BOUNDS.get(id);
    }

    /** A source-image rectangle, in pixels. */
    public record Bounds(int x, int y, int width, int height) {
    }

    private static final Map<String, ResourceLocation> CACHE = new HashMap<>();

    private AisysRadialIcons() {
    }

    /**
     * The icon for a wheel entry, or null when there is none.
     *
     * <p>Null is a real answer, not a failure: it tells the caller to draw something of its own. An
     * entry with no icon must not become an unlabelled hole in the wheel, and a caller that skipped
     * it silently would do exactly that.
     *
     * <p>The two-argument constructor is deprecated for removal, and javac reports that under its
     * {@code removal} category, which {@code deprecation} alone does not silence - both are listed so
     * the reason holds whichever category the compiler names. Same note and same reason as
     * {@code AisysNetwork}: the warning is the price of the constructor existing, and a warning beats
     * the crash the alternative caused.
     */
    @SuppressWarnings({"deprecation", "removal"})
    public static ResourceLocation texture(String id) {
        if (id == null || !SHIPPED.contains(id)) return null;
        // Written out rather than through computeIfAbsent: a lambda body is its own method and the
        // annotation above does not reach inside one, which left the warning in place.
        ResourceLocation known = CACHE.get(id);
        if (known != null) return known;
        ResourceLocation built = new ResourceLocation(NAMESPACE, DIR + id + ".png");
        CACHE.put(id, built);
        return built;
    }
}
