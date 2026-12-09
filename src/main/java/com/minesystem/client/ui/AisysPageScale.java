package com.minesystem.client.ui;

import com.minesystem.config.AisysConfig;
import com.sighs.apricityui.init.Document;

import java.util.List;

/**
 * Adaptive local viewport scaling for this mod's pages and overlays.
 *
 * <p>Rather than following Minecraft's global GUI scale (which shrinks 1080p/1440p pages to
 * 480–512 px wide under Auto) or hard-locking every monitor to 2x (which makes 4K microscopic
 * and 720p/854x480 cramped), this computes a crisp resolution-adaptive physical scale around
 * a 960x540 logical design baseline and applies the player's own mod UI scale preference
 * ({@code auto / small / large / xlarge}), clamped so pages always remain readable.
 */
public final class AisysPageScale {
    /** Reference 1080p physical scale (2 framebuffer pixels per document pixel). */
    public static final double SCALE = 2.0;
    public static final double TARGET_WIDTH = 960.0;
    public static final double TARGET_HEIGHT = 540.0;
    public static final double MIN_SCALE = 1.0;
    public static final double MAX_SCALE = 4.0;
    public static final double MIN_ZOOM = 0.25;
    public static final double MAX_ZOOM = 4.0;
    private static final double AUI_GUI_CAP = 5.0;
    private static final double MIN_SAFE_LOGICAL_WIDTH = 640.0;
    private static final double MIN_SAFE_LOGICAL_HEIGHT = 360.0;

    public static final String PRESET_SMALL = "small";
    public static final String PRESET_AUTO = "auto";
    public static final String PRESET_LARGE = "large";
    public static final String PRESET_XLARGE = "xlarge";
    public static final List<String> PRESETS = List.of(PRESET_SMALL, PRESET_AUTO, PRESET_LARGE, PRESET_XLARGE);

    private AisysPageScale() {}

    public static String normalizePreset(String raw) {
        if (raw == null) return PRESET_AUTO;
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case PRESET_SMALL -> PRESET_SMALL;
            case PRESET_LARGE -> PRESET_LARGE;
            case PRESET_XLARGE -> PRESET_XLARGE;
            default -> PRESET_AUTO;
        };
    }

    public static double presetMultiplier(String preset) {
        return switch (normalizePreset(preset)) {
            case PRESET_SMALL -> 0.85;
            case PRESET_LARGE -> 1.15;
            case PRESET_XLARGE -> 1.30;
            default -> 1.0;
        };
    }

    public static String configuredPreset() {
        try {
            return normalizePreset(AisysConfig.HUD_UI_SCALE.get());
        } catch (RuntimeException | LinkageError unavailable) {
            return PRESET_AUTO;
        }
    }

    /**
     * Resolution-adaptive physical pixels per document pixel for the given framebuffer dimensions,
     * quantized down to 0.25 steps so monitors >= 960x540 never get a logical viewport tighter
     * than the 960x540 design baseline.
     */
    public static double autoPhysicalScale(int fbWidth, int fbHeight) {
        if (fbWidth <= 0 || fbHeight <= 0) return SCALE;
        double raw = Math.min(fbWidth / TARGET_WIDTH, fbHeight / TARGET_HEIGHT);
        double quantized = Math.floor(raw * 4.0 + 1.0e-9) / 4.0;
        return clamp(quantized, MIN_SCALE, MAX_SCALE);
    }

    /** Desired physical scale after applying the player's preset and minimum logical-size safety ceiling. */
    public static double targetPhysicalScale(int fbWidth, int fbHeight, String preset) {
        double desired = autoPhysicalScale(fbWidth, fbHeight) * presetMultiplier(preset);
        if (fbWidth <= 0 || fbHeight <= 0) return clamp(desired, MIN_SCALE, MAX_SCALE);
        double safeCeiling = Math.max(MIN_SCALE,
                Math.min(fbWidth / MIN_SAFE_LOGICAL_WIDTH, fbHeight / MIN_SAFE_LOGICAL_HEIGHT));
        return clamp(desired, MIN_SCALE, Math.min(MAX_SCALE, safeCeiling));
    }

    /** Legacy fixed-2x zoom helper retained for headless tests without framebuffer dimensions. */
    public static double zoomForGuiScale(double guiScale) {
        double safeScale = Double.isFinite(guiScale) && guiScale >= 1.0 ? guiScale : 1.0;
        // AUI's GUI viewport caps its base scale at five, before applying page zoom.
        return SCALE / Math.min(AUI_GUI_CAP, safeScale);
    }

    /** Adaptive AUI page zoom compensating Minecraft's GUI scale for the actual framebuffer size and preset. */
    public static double zoomForViewport(double guiScale, int fbWidth, int fbHeight, String preset) {
        double safeScale = Double.isFinite(guiScale) && guiScale >= 1.0 ? guiScale : 1.0;
        double base = Math.min(AUI_GUI_CAP, safeScale);
        return clamp(targetPhysicalScale(fbWidth, fbHeight, preset) / base, MIN_ZOOM, MAX_ZOOM);
    }

    public static void apply(Document document, double guiScale) {
        applyZoom(document, zoomForGuiScale(guiScale));
    }

    public static void apply(Document document, double guiScale, int fbWidth, int fbHeight) {
        apply(document, guiScale, fbWidth, fbHeight, configuredPreset());
    }

    public static void apply(Document document, double guiScale, int fbWidth, int fbHeight, String preset) {
        applyZoom(document, zoomForViewport(guiScale, fbWidth, fbHeight, preset));
    }

    private static void applyZoom(Document document, double zoom) {
        if (document == null || document.isDisposed()) return;
        if (Math.abs(document.getViewport().zoom() - zoom) >= 1.0e-6) {
            // AUI owns layout, hit testing, clipping and document/GUI conversion together.
            // Its zoom store is page-path scoped; Minecraft's global options stay untouched.
            document.setViewportZoom(zoom);
        }
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
