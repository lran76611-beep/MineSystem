package com.minesystem.avatar;

import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Locates and decodes the companion's portrait art.
 *
 * <p>The art belongs to the persona and sits beside its descriptor, at
 * {@code portraits/avatar.png} inside the persona folder (both names are fields of
 * the persona, so a character can rename either). Any ordinary rectangular image
 * will do; rounding for the HUD frame is applied by the framework, not by the asset
 * (see {@link #load(Rounded)}), so an author never has to produce a shaped file.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysPortrait {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The file this was last decoded from, so a persona switch re-decodes. */
    private static File decodedFrom;
    private static BufferedImage decoded;
    private static boolean decodeFailed;
    /** Cached corners, keyed by radius, so a redraw at the same size is free. */
    private static final java.util.Map<Integer, BufferedImage> ROUNDED = new java.util.HashMap<>();

    private AisysPortrait() {
    }

    /** The still the active persona names, or null when it has none on disk. */
    @Nullable
    private static File file() {
        try {
            Persona persona = persona();
            if (persona == null) return null;
            String dir = persona.portraitDir == null || persona.portraitDir.isBlank()
                    ? "portraits" : persona.portraitDir;
            String name = persona.portraitFile == null || persona.portraitFile.isBlank()
                    ? "avatar.png" : persona.portraitFile;
            return PersonaRegistry.asset(persona, dir + "/" + name);
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the active persona ships a still portrait. */
    public static boolean available() {
        return file() != null;
    }

    /** The active persona's static still file, or null. */
    @Nullable
    public static File stillFile() {
        try {
            Persona persona = persona();
            return persona == null ? null : persona.still();
        } catch (Throwable t) {
            return null;
        }
    }

    /** True when the active persona ships a static still. */
    public static boolean stillAvailable() {
        return stillFile() != null;
    }

    /**
     * The static still uploaded as a texture, cached: this is what stands in for
     * the character while its animation is not running, and what the persona
     * chooser shows.
     */
    @Nullable
    public static synchronized String stillSrc() {
        File file = stillFile();
        if (file == null) {
            stillSrc = null;
            stillFrom = null;
            return null;
        }
        if (file.equals(stillFrom) && stillSrc != null) return stillSrc;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            com.mojang.blaze3d.platform.NativeImage image =
                    com.mojang.blaze3d.platform.NativeImage.read(
                            new java.io.ByteArrayInputStream(bytes));
            try {
                Persona persona = persona();
                String id = persona == null ? "still" : persona.id;
                var key = com.sighs.apricityui.spi.AuiServices.resources()
                        .locationOf("aisys-portrait/" + id + "/static");
                Object texture = com.sighs.apricityui.spi.AuiServices.render()
                        .createDynamicTexture(key.value(), image, true);
                if (texture == null) return null;
                var location = com.sighs.apricityui.spi.AuiServices.resources().textureLocation(key);
                com.sighs.apricityui.spi.AuiServices.render().registerTexture(texture, location);
                stillFrom = file;
                stillSrc = String.valueOf(location);
                return stillSrc;
            } finally {
                image.close();
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot upload static still {}: {}", file, t.toString());
            return null;
        }
    }

    private static String stillSrc;
    private static File stillFrom;

    /**
     * width / height of the active persona's static still, or 0 when unknown. The
     * chooser sizes its cards from this: a texture element fills its box, so a box
     * that does not match the picture's proportions squashes it.
     */
    public static synchronized double stillAspect() {
        File file = stillFile();
        if (file == null) return 0;
        if (file.equals(stillAspectFrom)) return stillAspect;
        try {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(file);
            if (image == null || image.getHeight() <= 0) return 0;
            stillAspect = (double) image.getWidth() / image.getHeight();
            stillAspectFrom = file;
            return stillAspect;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static double stillAspect;
    private static File stillAspectFrom;

    /**
     * The texture location a page should point a {@code <texture>} at, or null when
     * the persona ships no still.
     *
     * <p>The picture is uploaded from disk as a dynamic texture rather than named by
     * a resource path, because the persona lives under {@code config/} and AUI only
     * serves its own resource roots (plus {@code https://}). Registering the bytes
     * keeps the persona folder the single place the art lives, instead of copying it
     * into a servable directory that would then be a second version to keep in step.
     */
    @Nullable
    public static synchronized String textureSrc() {
        File file = file();
        if (file == null) {
            textureSrc = null;
            textureFrom = null;
            return null;
        }
        if (file.equals(textureFrom) && textureSrc != null) return textureSrc;

        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            com.mojang.blaze3d.platform.NativeImage image =
                    com.mojang.blaze3d.platform.NativeImage.read(
                            new java.io.ByteArrayInputStream(bytes));
            try {
                Persona persona = persona();
                String id = persona == null ? "portrait" : persona.id;
                var key = com.sighs.apricityui.spi.AuiServices.resources()
                        .locationOf("aisys-portrait/" + id + "/still");
                Object texture = com.sighs.apricityui.spi.AuiServices.render()
                        .createDynamicTexture(key.value(), image, true);
                if (texture == null) return null;
                var location = com.sighs.apricityui.spi.AuiServices.resources().textureLocation(key);
                com.sighs.apricityui.spi.AuiServices.render().registerTexture(texture, location);
                textureFrom = file;
                textureSrc = String.valueOf(location);
                return textureSrc;
            } finally {
                // The DynamicTexture keeps its own copy; the source is only for the upload.
                image.close();
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot upload portrait {}: {}", file, t.toString());
            return null;
        }
    }

    private static String textureSrc;
    private static File textureFrom;

    /** Use the same still/avatar fallback for both the upload and its native preview geometry. */
    @Nullable
    private static File chooserFile(Persona persona) {
        if (persona == null) return null;
        File still = persona.still();
        if (still != null && still.isFile()) return still;
        String dir = persona.portraitDir == null || persona.portraitDir.isBlank() ? "portraits" : persona.portraitDir;
        String name = persona.portraitFile == null || persona.portraitFile.isBlank() ? "avatar.png" : persona.portraitFile;
        return PersonaRegistry.asset(persona, dir + "/" + name);
    }

    /** Read the actual selected image header, not an optional or stale descriptor ratio. */
    public static synchronized double chooserAspect(Persona persona) {
        File file = chooserFile(persona);
        if (file == null || !file.isFile()) return 0;
        if (persona != null) {
            String key = persona.id + (persona.still() != null ? "/still" : "/portrait");
            Double uploadedAspect = perPersonaAspects.get(key);
            if (uploadedAspect != null) return uploadedAspect;
        }
        try (var input = ImageIO.createImageInputStream(file)) {
            if (input == null) return 0;
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return 0;
            var reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                return width > 0 && height > 0 ? (double) width / height : 0;
            } finally {
                reader.dispose();
            }
        } catch (Exception unreadable) {
            return 0;
        }
    }

    /** Per-persona texture cache, for surfaces that show several at once (the chooser). */
    private static final java.util.Map<String, String> perPersona = new java.util.HashMap<>();
    private static final java.util.Map<String, Double> perPersonaAspects = new java.util.HashMap<>();

    /**
     * The still texture for a named persona, uploaded on demand. The chooser page
     * shows every persona side by side, so this cannot go through the
     * active-persona {@link #textureSrc()}.
     */
    @Nullable
    public static synchronized String textureSrcFor(Persona persona) {
        if (persona == null) return null;
        // The chooser shows the static still; the head-and-shoulders still is only
        // the fallback for a persona that ships no `stillFile`.
        File file = chooserFile(persona);
        String cacheKey = persona.id + (persona.still() != null ? "/still" : "/portrait");
        if (file == null || !file.isFile()) return null;
        String cached = perPersona.get(cacheKey);
        if (cached != null) return cached;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            com.mojang.blaze3d.platform.NativeImage image =
                    com.mojang.blaze3d.platform.NativeImage.read(
                            new java.io.ByteArrayInputStream(bytes));
            try {
                var key = com.sighs.apricityui.spi.AuiServices.resources()
                        .locationOf("aisys-portrait/" + persona.id + "/chooser");
                Object texture = com.sighs.apricityui.spi.AuiServices.render()
                        .createDynamicTexture(key.value(), image, true);
                if (texture == null) return null;
                var location = com.sighs.apricityui.spi.AuiServices.resources().textureLocation(key);
                com.sighs.apricityui.spi.AuiServices.render().registerTexture(texture, location);
                String src = String.valueOf(location);
                perPersonaAspects.put(cacheKey, (double) image.getWidth() / image.getHeight());
                perPersona.put(cacheKey, src);
                return src;
            } finally {
                image.close();
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot upload chooser portrait {}: {}", file, t.toString());
            return null;
        }
    }

    /** Uploads the named persona's small avatar, falling back to its chooser still. */
    @Nullable
    public static synchronized String avatarSrcFor(Persona persona) {
        if (persona == null) return null;
        File file = avatarFileFor(persona);
        if (file == null) return fallbackAvatar(persona);
        String cacheKey = persona.id + "/avatar";
        String cached = perPersona.get(cacheKey);
        if (cached != null) return cached;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            com.mojang.blaze3d.platform.NativeImage image =
                    com.mojang.blaze3d.platform.NativeImage.read(new java.io.ByteArrayInputStream(bytes));
            try {
                var key = com.sighs.apricityui.spi.AuiServices.resources()
                        .locationOf("aisys-portrait/" + persona.id + "/avatar");
                Object texture = com.sighs.apricityui.spi.AuiServices.render()
                        .createDynamicTexture(key.value(), image, true);
                if (texture == null) return fallbackAvatar(persona);
                var location = com.sighs.apricityui.spi.AuiServices.resources().textureLocation(key);
                com.sighs.apricityui.spi.AuiServices.render().registerTexture(texture, location);
                String source = String.valueOf(location);
                perPersonaAspects.put(cacheKey, (double) image.getWidth() / image.getHeight());
                perPersona.put(cacheKey, source);
                return source;
            } finally {
                image.close();
            }
        } catch (Throwable failure) {
            LOGGER.warn("[minesystem] cannot upload persona avatar {}: {}", file, failure.toString());
            return fallbackAvatar(persona);
        }
    }

    /** Keeps fallback texture geometry paired with the image actually returned. */
    private static String fallbackAvatar(Persona persona) {
        String source = textureSrcFor(persona);
        String key = persona.id + "/avatar";
        perPersonaAspects.put(key, chooserAspect(persona));
        if (source != null) perPersona.put(key, source);
        return source;
    }

    /** The width/height ratio of the image returned by {@link #avatarSrcFor(Persona)}. */
    public static synchronized double avatarAspect(Persona persona) {
        if (persona == null) return 0;
        File file = avatarFileFor(persona);
        if (file == null) return chooserAspect(persona);
        Double uploaded = perPersonaAspects.get(persona.id + "/avatar");
        if (uploaded != null) return uploaded;
        try (var input = ImageIO.createImageInputStream(file)) {
            if (input == null) return 0;
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return 0;
            var reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                return width > 0 && height > 0 ? (double) width / height : 0;
            } finally {
                reader.dispose();
            }
        } catch (Exception unreadable) {
            return 0;
        }
    }

    @Nullable
    private static File avatarFileFor(Persona persona) {
        if (persona == null) return null;
        String dir = persona.portraitDir == null || persona.portraitDir.isBlank()
                ? "portraits" : persona.portraitDir;
        String name = persona.portraitFile == null || persona.portraitFile.isBlank()
                ? "avatar.png" : persona.portraitFile;
        File file = PersonaRegistry.asset(persona, dir + "/" + name);
        return file != null && file.isFile() ? file : null;
    }

    /** Drops the per-persona uploads (a persona's art may have been edited). */
    public static synchronized void invalidateChooser() {
        perPersona.clear();
        perPersonaAspects.clear();
    }

    @Nullable
    private static Persona persona() {
        try {
            var context = com.minesystem.AisysMod.companion();
            var state = context == null ? null : context.state();
            return PersonaRegistry.get(state == null ? null : state.personaId());
        } catch (Throwable t) {
            return null;
        }
    }

    /** How the art should be shaped for the frame it is going into. */
    public enum Rounded {
        /** The image as authored. */
        NO,
        /** Corners cut to a rounded square, transparent outside the curve. */
        YES
    }

    /**
     * The art, decoded once and cached.
     *
     * @return the image, or null when it is absent or unreadable. Never throws:
     *         portrait art is decoration, and a bad file must cost the picture and
     *         nothing more.
     */
    @Nullable
    /**
     * The static still decoded for the HUD, rounded the same way as the small
     * portrait. Cached against the file it came from.
     */
    public static synchronized BufferedImage loadStill(Rounded rounded) {
        File file = stillFile();
        if (file == null) {
            stillDecoded = null;
            stillDecodedFrom = null;
            return null;
        }
        if (file.equals(stillDecodedFrom) && stillDecoded != null) {
            return rounded == Rounded.YES ? roundCorners(stillDecoded, stillRadius) : stillDecoded;
        }
        try {
            stillDecoded = javax.imageio.ImageIO.read(file);
            stillDecodedFrom = file;
            if (stillDecoded == null) return null;
            stillRadius = Math.max(4, Math.round(Math.min(stillDecoded.getWidth(),
                    stillDecoded.getHeight()) * 0.06f));
            return rounded == Rounded.YES ? roundCorners(stillDecoded, stillRadius) : stillDecoded;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot decode static still {}: {}", file, t.toString());
            stillDecoded = null;
            stillDecodedFrom = null;
            return null;
        }
    }

    private static BufferedImage stillDecoded;
    private static File stillDecodedFrom;
    private static int stillRadius = 8;

    public static synchronized BufferedImage load(Rounded rounded) {
        File file = file();
        if (file == null) {
            decoded = null;
            decodedFrom = null;
            decodeFailed = false;
            return null;
        }
        // Re-decode when the persona changed the file out from under us; the rounded
        // cache is keyed by radius and the art may have a different size now.
        if (!file.equals(decodedFrom)) {
            decodedFrom = file;
            decoded = null;
            decodeFailed = false;
            ROUNDED.clear();
        }
        if (decoded == null && !decodeFailed) {
            try {
                decoded = ImageIO.read(file);
                if (decoded == null) {
                    decodeFailed = true;
                    LOGGER.warn("[minesystem] portrait at {} is not a readable image", file);
                    return null;
                }
            } catch (Throwable t) {
                decodeFailed = true;
                LOGGER.warn("[minesystem] cannot read portrait {}: {}", file, t.toString());
                return null;
            }
        }
        if (decoded == null) return null;
        if (rounded == Rounded.NO) return decoded;
        int radius = cornerRadius(decoded.getWidth());
        return ROUNDED.computeIfAbsent(radius, r -> roundCorners(decoded, r));
    }

    /**
     * Corner radius for a given image width.
     *
     * <p>Proportional to the image so the shape is identical at every resolution, and
     * a plain fraction of the width rather than a pixel value from the stylesheet —
     * the point is that the art looks the same whatever size it is drawn at.
     */
    private static int cornerRadius(int width) {
        return Math.max(2, Math.round(width * 0.15f));
    }

    /**
     * Cuts the image's corners to a rounded square, leaving everything outside the
     * curve transparent.
     *
     * <p>Done here rather than with CSS {@code border-radius} because rounding a box
     * in this engine goes through a mask, and the overlay's render target does not
     * reliably support the stencil that a non-rectangular mask needs — the mask then
     * degrades to a rectangle and the corner comes out square. Shaping the pixels
     * needs nothing from the renderer, so it behaves the same everywhere.
     *
     * <p>Drawn at 4x and downsampled: Java2D's clip edges are hard, and this is the
     * cheap way to get a smooth curve instead of a stair-stepped one.
     */
    private static BufferedImage roundCorners(BufferedImage source, int radius) {
        int w = source.getWidth();
        int h = source.getHeight();
        int ss = 4;
        BufferedImage mask = new BufferedImage(w * ss, h * ss, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = mask.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(java.awt.Color.WHITE);
            g.fillRoundRect(0, 0, w * ss, h * ss, radius * 2 * ss, radius * 2 * ss);
        } finally {
            g.dispose();
        }

        BufferedImage scaledMask = resize(mask, w, h);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D target = out.createGraphics();
        try {
            target.drawImage(source, 0, 0, null);
            // Keep the art only where the mask is opaque.
            target.setComposite(java.awt.AlphaComposite.DstIn);
            target.drawImage(scaledMask, 0, 0, null);
        } finally {
            target.dispose();
        }
        return out;
    }

    private static BufferedImage resize(BufferedImage source, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }
}
