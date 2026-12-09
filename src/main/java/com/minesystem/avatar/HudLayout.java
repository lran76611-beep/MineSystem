package com.minesystem.avatar;

import java.util.Map;

/**
 * Pure layout rules for the native HUD at its fixed physical scale.
 *
 * <p>The overlay is held at about two framebuffer pixels per document pixel (the pages' policy) and keeps
 * its own proportions: nothing here follows Minecraft's GUI scale setting.
 */
public final class HudLayout {
    /** Framebuffer pixels per document pixel; kept in step with {@code AisysPageScale.SCALE}. */
    public static final double DOCUMENT_SCALE = 2.0;
    /**
     * The automatic subtitle's bottom edge, as a share of the viewport height. Fixed, so the strip keeps
     * its place whatever the GUI scale; 22% clears the hotbar, hearts and armour at the usual scales and
     * the equipment columns mods such as Inventory HUD+ stand beside the hotbar (about 20% at GUI 4 on
     * a 1440p screen). A player who wants it elsewhere drags it in the layout editor.
     */
    public static final double SUBTITLE_BOTTOM_FRACTION = 0.22;
    /** Used only before the first layout, when the viewport height is still unknown. */
    private static final int UNKNOWN_VIEWPORT_BOTTOM = 32;

    private static final Map<String, String> VERB_KEYS = Map.of(
            "collect", "minesystem.hud.task.verb.collect",
            "craft", "minesystem.hud.task.verb.craft",
            "smelt", "minesystem.hud.task.verb.smelt",
            "visit", "minesystem.hud.task.verb.visit",
            "kill", "minesystem.hud.task.verb.kill",
            "place", "minesystem.hud.task.verb.place",
            "advancement", "minesystem.hud.task.verb.advancement",
            "xp", "minesystem.hud.task.verb.xp");

    private HudLayout() { }

    /** Subtitle bottom offset in document pixels: a fixed share of the viewport height. */
    public static int subtitleBottom(double viewportHeight) {
        if (!Double.isFinite(viewportHeight) || viewportHeight <= 0.0) return UNKNOWN_VIEWPORT_BOTTOM;
        return (int) Math.ceil(viewportHeight * SUBTITLE_BOTTOM_FRACTION);
    }

    /**
     * The subtitle strip's widest, in its own em: room for a typical sentence (about 36 characters at the
     * line's 1.6em, with the outline AUI counts when it breaks a line) on one line; longer ones are split
     * into even lines (HudAvatar.subtitleTextWidth).
     */
    public static final double SUBTITLE_MAX_EM = 80.0;

    /** The subtitle strip's width in document pixels: {@code min(66vw, 80em)} of its own font. */
    public static double subtitleWidth(double viewportWidth, double fontPx) {
        return Math.max(0.0, Math.min(viewportWidth * 0.66, SUBTITLE_MAX_EM * fontPx));
    }

    /** The overlay's rem, matching the pages: the reference's 18px nominal size at the fixed 2x scale. */
    public static final double REM = 9.0;

    /**
     * Explicit width for a right-aligned player message in the pinned window. AUI wraps text only against
     * an explicit width, and a right-aligned row otherwise shrinks to its unwrapped text. Short messages
     * get an estimate of their own width (CJK one em, ASCII about half, plus one em of slack so a
     * slightly wider glyph run does not wrap its last character); long ones get the reference's 85%.
     */
    public static double userBubbleWidth(String text, double viewportWidth) {
        return userBubbleWidthForPin(text, automaticPinWidth(viewportWidth));
    }

    /** The pinned window's automatic width, {@code min(20.5vw, 20rem)}, as the overlay's stylesheet sets it. */
    public static double automaticPinWidth(double viewportWidth) {
        double width = Double.isFinite(viewportWidth) && viewportWidth > 0 ? viewportWidth : 960.0;
        return Math.min(width * 0.205, 20 * REM);
    }

    /**
     * As {@link #userBubbleWidth}, against the window's actual width - the player can resize the window
     * in the layout editor, and a row sized for the automatic width would not match a narrower window.
     */
    public static double userBubbleWidthForPin(String text, double pinWidth) {
        double pin = Double.isFinite(pinWidth) && pinWidth > 0 ? pinWidth : automaticPinWidth(Double.NaN);
        double inner = pin - 2.0 - 2 * 0.9 * REM;
        double max = Math.max(4 * REM, inner * 0.85);
        double font = 0.9 * REM;
        double padding = 2 * 0.75 * REM;
        double longest = 0;
        for (String line : (text == null ? "" : text).split("\\n", -1)) {
            double ems = 0;
            for (int i = 0; i < line.length(); ) {
                int cp = line.codePointAt(i);
                i += Character.charCount(cp);
                ems += cp < 0x80 ? (cp == ' ' ? 0.3 : 0.56) : cp >= 0x2E80 ? 1.0 : 0.8;
            }
            longest = Math.max(longest, ems);
        }
        double natural = (longest + 1.0) * font + padding;
        return Math.min(max, Math.max(2 * font + padding, natural));
    }

    /**
     * A text run's width at {@code font} px by the same per-glyph estimate the player bubbles use (CJK one
     * em, ASCII about half). The fallback when native text measurement is unavailable.
     */
    public static double estimateTextWidth(String text, double font) {
        double ems = 0;
        String value = text == null ? "" : text;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            ems += cp < 0x80 ? (cp == ' ' ? 0.3 : 0.56) : cp >= 0x2E80 ? 1.0 : 0.8;
        }
        return ems * Math.max(0.0, font);
    }

    /** The subtitle bar's inline width for a remaining fraction, in whole percent. */
    public static String progressWidth(double fraction) {
        double clamped = Double.isFinite(fraction) ? Math.max(0.0, Math.min(1.0, fraction)) : 1.0;
        return Math.round(clamped * 100.0) + "%";
    }

    /**
     * The subtitle's "n / total" for line {@code index} (0-based) with {@code queued} lines still waiting:
     * empty for a one-line reply that has finished arriving, and marked with "…" while text is still
     * streaming in, because the total can still grow.
     */
    public static String sentenceCount(int index, int queued, boolean streaming) {
        int shown = Math.max(0, index) + 1;
        int total = shown + Math.max(0, queued);
        if (total <= 1 && !streaming) return "";
        return shown + " / " + total + (streaming ? "…" : "");
    }

    /** Whole-percent width of the task progress bar; an empty task is 0, never a division by zero. */
    public static int progressPercent(int done, int total) {
        if (total <= 0 || done <= 0) return 0;
        return (int) Math.round(Math.min(done, total) * 100.0 / total);
    }

    /** Translation key of the verb shown before the current step, or null when the type has none. */
    public static String verbKey(String type) {
        return type == null ? null : VERB_KEYS.get(type);
    }
}
