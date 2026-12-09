package com.minesystem.avatar;

/** Normalises the optional presentation settings; unreadable values fall back to the bubble HUD. */
public final class HudSettings {
    private HudSettings() { }

    /**
     * Bumped when a stored presentation must be moved once: 1 = files written with the old bubble default
     * move to subtitle; 2 = files written with the old "HUD off" default switch the HUD on.
     */
    public static final int PRESENTATION_REVISION = 2;

    public static String mode(String value) {
        return value != null && "subtitle".equalsIgnoreCase(value.trim()) ? "subtitle" : "bubble";
    }

    public static int subtitleSpeed(int value) {
        return Math.max(4, Math.min(16, value));
    }

    public static String pinSide(String value) {
        return value != null && "left".equalsIgnoreCase(value.trim()) ? "left" : "right";
    }

    /** AUI paints complete side declarations, not the browser-only side-color override. */
    public static String subtitleBorder(boolean alert) {
        return "3px solid " + (alert ? "#e05b63" : "#e3c77a");
    }
}
