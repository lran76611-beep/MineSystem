package com.minesystem.avatar;

import java.util.List;

/**
 * Pure rules for the HUD's interactive controls and its single key hint.
 *
 * <p>The overlay keeps {@code pointer-events: none} so play never loses a click to it; while Quick Chat
 * is open, {@link com.minesystem.client.HudComposeScreen} frees the cursor and corner HUD notice
 * controls are hit-tested from Java. Kept free of Minecraft and AUI types so the rules are checkable
 * without a client.
 */
public final class HudMouseTargets {
    /** How long the pin hint stays at full brightness after a new reply begins (the reference's 3.5 s). */
    public static final long HINT_FRESH_MS = 3500L;
    public static final String HINT_FRESH_OPACITY = "1";
    public static final String HINT_RESTING_OPACITY = "0.55";
    /** The amber the reference uses for a hovered control, with dark ink on it. */
    public static final String HOVER_FILL = "#e8b65a";
    public static final String HOVER_INK = "#2f2b33";

    /** A clickable element: its id in overlays/avatar.html, what it does, and whether it lives in the pin. */
    public record Control(String id, String action, boolean inPin) { }

    /**
     * The HUD's phone has no player buttons (docs/DESIGN_HUD_PHONE.html): only its island, which hides the
     * phone as P does (P brings it back). The subtitle strip has none either.
     */
    public static final List<Control> CONTROLS = List.of(
            new Control("pinIsland", "fold", true));

    /** Retired 3-column Command Deck controls (kept empty for source compatibility). */
    public static final List<Control> DECK_CONTROLS = List.of();

    private HudMouseTargets() { }

    /** Half-open box test in document coordinates; an unlaid-out (zero-size) box is never hit. */
    public static boolean contains(double left, double top, double width, double height, double x, double y) {
        if (!(width > 0.0) || !(height > 0.0)) return false;
        return x >= left && x < left + width && y >= top && y < top + height;
    }

    /** Only the first sentence of an ordinary reply re-arms the hint; alerts and later sentences do not. */
    public static boolean freshHintOwed(int sentenceIndex, boolean alert) {
        return sentenceIndex == 0 && !alert;
    }

    public static String hintOpacity(long now, long freshUntil) {
        return now < freshUntil ? HINT_FRESH_OPACITY : HINT_RESTING_OPACITY;
    }

    /** Wheel delta to {@code HudAvatar.scrollPin} direction: positive (away from the player) reads older. */
    public static int scrollDirection(double delta) {
        return delta > 0.0 ? 1 : delta < 0.0 ? -1 : 0;
    }
}
