package com.minesystem.avatar;

import com.minesystem.client.ui.AisysPageTheme;

import java.util.Locale;

/**
 * Day/Night Amber Companion Slate palette tokens for the HUD overlay (Opus Spec §1.1–§1.7).
 *
 * <p>All values are solid colors, rgba() backgrounds, 2-stop linear-gradients, or outer shadows
 * with blur &gt;= 10px so AUI 1.2.7 never allocates FBOs (no fractional opacity, no backdrop-filter,
 * no inset shadows).
 */
public final class HudPalette {
    public final boolean night;
    public final String glass;
    public final String glass2;
    public final String hair;
    public final String hairSoft;
    public final String hairHot;
    public final String ink;
    public final String inkSoft;
    public final String inkFaint;
    public final String amber;
    public final String amberDeep;
    public final String amberWash;
    public final String amberWashHot;
    public final String sage;
    public final String sageWash;
    public final String sky;
    public final String skyWash;
    public final String oxblood;
    public final String track;
    public final String shSlate;
    public final String shWing;
    public final String shHover;
    public final String topEdge;
    public final String amberGrad;
    public final String islandIdleBar;
    public final String homeBar;
    public final String settledBorder;
    public final String workingBorder;
    public final String warnWash;
    public final String warnHoverBg;
    public final String warnHoverBorder;
    public final String glyphOnAccent;
    public final String amberAccentText;
    public final String caret;
    public final String rwText;
    public final String rwBg;
    public final String rwBorder;
    public final String rootClass;

    public static final HudPalette DAY = new HudPalette(
            false,
            "linear-gradient(180deg, rgba(252,251,250,0.90) 0%, rgba(247,244,238,0.88) 100%)",
            "linear-gradient(180deg, rgba(255,253,248,0.94) 0%, rgba(249,244,234,0.92) 100%)",
            "1px solid rgba(180,123,32,0.34)",
            "rgba(180,123,32,0.18)",
            "rgba(180,123,32,0.56)",
            "#2F2B33",
            "#76748A",
            "#A19FAF",
            "#D9A441",
            "#B47B20",
            "rgba(217,164,65,0.16)",
            "rgba(217,164,65,0.24)",
            "#56846A",
            "rgba(86,132,106,0.14)",
            "#4D74A8",
            "rgba(77,116,168,0.14)",
            "#9A3442",
            "rgba(47,43,51,0.08)",
            "0 3px 14px rgba(60,42,12,0.16)",
            "0 4px 16px rgba(60,42,12,0.14)",
            "0 6px 16px rgba(180,123,32,0.18)",
            "rgba(217,164,65,0.55)",
            "linear-gradient(90deg, #D9A441, #B47B20)",
            "rgba(180,123,32,0.45)",
            "rgba(180,123,32,0.42)",
            "1px solid rgba(86,132,106,0.38)",
            "1px solid rgba(77,116,168,0.28)",
            "rgba(154,52,66,0.12)",
            "rgba(154,52,66,0.10)",
            "1px solid rgba(154,52,66,0.40)",
            "#FFFFFF",
            "#B47B20",
            "#B47B20",
            "#8E2F3A",
            "rgba(142,47,58,0.10)",
            "1px solid rgba(142,47,58,0.32)",
            "theme-light"
    );

    public static final HudPalette NIGHT = new HudPalette(
            true,
            "linear-gradient(180deg, rgba(36,42,60,0.92) 0%, rgba(24,28,46,0.90) 100%)",
            "linear-gradient(180deg, rgba(44,51,72,0.94) 0%, rgba(34,40,60,0.92) 100%)",
            "1px solid rgba(232,182,90,0.32)",
            "rgba(232,182,90,0.16)",
            "rgba(242,209,107,0.52)",
            "#ECEEF6",
            "#A3AAC2",
            "#6F7690",
            "#F2D16B",
            "#E8B65A",
            "rgba(232,182,90,0.16)",
            "rgba(232,182,90,0.24)",
            "#9ACA9F",
            "rgba(154,202,159,0.14)",
            "#8FB4E6",
            "rgba(143,180,230,0.14)",
            "#E58C97",
            "rgba(236,238,246,0.10)",
            "0 3px 14px rgba(0,0,0,0.34)",
            "0 4px 16px rgba(0,0,0,0.30)",
            "0 6px 18px rgba(232,182,90,0.16)",
            "rgba(242,209,107,0.50)",
            "linear-gradient(90deg, #E8B65A, #F2D16B)",
            "rgba(232,182,90,0.45)",
            "rgba(232,182,90,0.38)",
            "1px solid rgba(154,202,159,0.34)",
            "1px solid rgba(143,180,230,0.26)",
            "rgba(229,140,151,0.14)",
            "rgba(229,140,151,0.12)",
            "1px solid rgba(229,140,151,0.38)",
            "#1C2236",
            "#F2D16B",
            "#E8B65A",
            "#E79BC4",
            "rgba(231,155,196,0.12)",
            "1px solid rgba(231,155,196,0.40)",
            "theme-dark"
    );

    private HudPalette(
            boolean night,
            String glass,
            String glass2,
            String hair,
            String hairSoft,
            String hairHot,
            String ink,
            String inkSoft,
            String inkFaint,
            String amber,
            String amberDeep,
            String amberWash,
            String amberWashHot,
            String sage,
            String sageWash,
            String sky,
            String skyWash,
            String oxblood,
            String track,
            String shSlate,
            String shWing,
            String shHover,
            String topEdge,
            String amberGrad,
            String islandIdleBar,
            String homeBar,
            String settledBorder,
            String workingBorder,
            String warnWash,
            String warnHoverBg,
            String warnHoverBorder,
            String glyphOnAccent,
            String amberAccentText,
            String caret,
            String rwText,
            String rwBg,
            String rwBorder,
            String rootClass) {
        this.night = night;
        this.glass = glass;
        this.glass2 = glass2;
        this.hair = hair;
        this.hairSoft = hairSoft;
        this.hairHot = hairHot;
        this.ink = ink;
        this.inkSoft = inkSoft;
        this.inkFaint = inkFaint;
        this.amber = amber;
        this.amberDeep = amberDeep;
        this.amberWash = amberWash;
        this.amberWashHot = amberWashHot;
        this.sage = sage;
        this.sageWash = sageWash;
        this.sky = sky;
        this.skyWash = skyWash;
        this.oxblood = oxblood;
        this.track = track;
        this.shSlate = shSlate;
        this.shWing = shWing;
        this.shHover = shHover;
        this.topEdge = topEdge;
        this.amberGrad = amberGrad;
        this.islandIdleBar = islandIdleBar;
        this.homeBar = homeBar;
        this.settledBorder = settledBorder;
        this.workingBorder = workingBorder;
        this.warnWash = warnWash;
        this.warnHoverBg = warnHoverBg;
        this.warnHoverBorder = warnHoverBorder;
        this.glyphOnAccent = glyphOnAccent;
        this.amberAccentText = amberAccentText;
        this.caret = caret;
        this.rwText = rwText;
        this.rwBg = rwBg;
        this.rwBorder = rwBorder;
        this.rootClass = rootClass;
    }

    public static HudPalette forTheme(boolean night) {
        return night ? NIGHT : DAY;
    }

    public static HudPalette current() {
        return forTheme(AisysPageTheme.isNight());
    }

    public String dimRgba(double p) {
        return dimRgba(this.night, p);
    }

    public static String dimRgba(double p, boolean night) {
        return dimRgba(night, p);
    }

    public static String dimRgba(boolean night, double p) {
        double clamped = Math.max(0.0, Math.min(1.0, p));
        if (night) {
            return String.format(Locale.ROOT, "rgba(6, 8, 16, %.3f)", 0.48 * clamped);
        }
        return String.format(Locale.ROOT, "rgba(28, 24, 18, %.3f)", 0.34 * clamped);
    }
}
