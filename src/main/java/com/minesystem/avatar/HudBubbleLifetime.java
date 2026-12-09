package com.minesystem.avatar;

/** Zero seconds means an actual persistent bubble, not the hidden-state sentinel (zero). */
public final class HudBubbleLifetime {
    private HudBubbleLifetime() { }

    public static long deadline(long nowMillis, int seconds) {
        if (seconds <= 0) return Long.MAX_VALUE;
        long duration = seconds * 1000L;
        return nowMillis > Long.MAX_VALUE - duration ? Long.MAX_VALUE : nowMillis + duration;
    }

    /** Presentation may finish while a persistent bubble stays painted until its replacement. */
    public static long presentationDwellMillis(int seconds) {
        return seconds <= 0 ? 5000L : seconds * 1000L;
    }
}
