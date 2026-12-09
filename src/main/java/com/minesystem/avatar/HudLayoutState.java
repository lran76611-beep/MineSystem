package com.minesystem.avatar;

import java.util.Locale;

/**
 * Where the player put the subtitle, the pinned window, the status chip and the notice dock, in fractions
 * of the HUD viewport so a layout survives window and GUI-scale changes.
 *
 * <p>A null part means "automatic": the subtitle sits centred above the vanilla HUD, the pinned window on
 * its configured side, the chip follows the subtitle, and the notice dock sits beside the portrait (or in
 * the HUD corner). Edited in game by dragging ({@code HudLayoutScreen}); stored as one compact string so
 * the config file stays readable:
 * {@code v1;sub=centerX,bottom,scale;pin=left,top,width,height;chip=centerX,bottom,scale;notice=centerX,bottom,scale}.
 *
 * <p>Pure and immutable, so parsing, clamping and the drag arithmetic are checkable without a client.
 */
public record HudLayoutState(Anchor subtitle, Box pin, Anchor chip, Anchor notice) {

    public static final double MIN_SCALE = 0.6, MAX_SCALE = 1.8;
    public static final double MIN_PIN_WIDTH = 0.12, MAX_PIN_WIDTH = 0.6;
    public static final double MIN_PIN_HEIGHT = 0.15, MAX_PIN_HEIGHT = 0.95;
    public static final HudLayoutState AUTOMATIC = new HudLayoutState(null, null, null, null);

    /** The layout before the notice dock existed; its dock stays automatic. */
    public HudLayoutState(Anchor subtitle, Box pin, Anchor chip) {
        this(subtitle, pin, chip, null);
    }

    /** A widget anchored at its bottom centre (it grows upwards as text wraps), plus a text scale. */
    public record Anchor(double centerX, double bottom, double scale) {
        public Anchor {
            centerX = clamp01(centerX);
            bottom = clamp01(bottom);
            scale = clamp(scale, MIN_SCALE, MAX_SCALE);
        }
    }

    /** A box by its top-left corner and size. */
    public record Box(double left, double top, double width, double height) {
        public Box {
            width = clamp(width, MIN_PIN_WIDTH, MAX_PIN_WIDTH);
            height = clamp(height, MIN_PIN_HEIGHT, MAX_PIN_HEIGHT);
            left = clamp(left, 0.0, 1.0 - width);
            top = clamp(top, 0.0, 1.0 - height);
        }
    }

    public HudLayoutState withSubtitle(Anchor value) { return new HudLayoutState(value, pin, chip, notice); }
    public HudLayoutState withPin(Box value) { return new HudLayoutState(subtitle, value, chip, notice); }
    public HudLayoutState withChip(Anchor value) { return new HudLayoutState(subtitle, pin, value, notice); }
    public HudLayoutState withNotice(Anchor value) { return new HudLayoutState(subtitle, pin, chip, value); }

    /** Lenient: anything unreadable falls back to automatic for that part only. */
    public static HudLayoutState parse(String text) {
        if (text == null || text.isBlank()) return AUTOMATIC;
        Anchor subtitle = null;
        Box pin = null;
        Anchor chip = null;
        Anchor notice = null;
        for (String part : text.trim().split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            double[] v = numbers(part.substring(eq + 1));
            if (v == null) continue;
            if (key.equals("sub") && v.length == 3) subtitle = new Anchor(v[0], v[1], v[2]);
            else if (key.equals("pin") && v.length == 4) pin = new Box(v[0], v[1], v[2], v[3]);
            else if (key.equals("chip") && v.length == 3) chip = new Anchor(v[0], v[1], v[2]);
            else if (key.equals("notice") && v.length == 3) notice = new Anchor(v[0], v[1], v[2]);
        }
        return new HudLayoutState(subtitle, pin, chip, notice);
    }

    public String serialize() {
        StringBuilder out = new StringBuilder("v1");
        if (subtitle != null) out.append(";sub=").append(join(subtitle.centerX(), subtitle.bottom(), subtitle.scale()));
        if (pin != null) out.append(";pin=").append(join(pin.left(), pin.top(), pin.width(), pin.height()));
        if (chip != null) out.append(";chip=").append(join(chip.centerX(), chip.bottom(), chip.scale()));
        if (notice != null) out.append(";notice=").append(join(notice.centerX(), notice.bottom(), notice.scale()));
        return this.equals(AUTOMATIC) ? "" : out.toString();
    }

    /** Moves an anchor by a pointer delta in viewport pixels (down the screen lowers the bottom offset). */
    public static Anchor moved(Anchor start, double dx, double dy, double viewportWidth, double viewportHeight) {
        return new Anchor(start.centerX() + dx / safe(viewportWidth), start.bottom() - dy / safe(viewportHeight),
                start.scale());
    }

    /**
     * Scales an anchored widget from its bottom-right handle. The widget is centred, so dragging the
     * handle by dx widens it by 2dx; the scale follows the width ratio.
     */
    public static Anchor scaled(Anchor start, double startWidthPx, double dx) {
        double width = Math.max(1.0, startWidthPx);
        return new Anchor(start.centerX(), start.bottom(), start.scale() * (width + 2.0 * dx) / width);
    }

    public static Box moved(Box start, double dx, double dy, double viewportWidth, double viewportHeight) {
        return new Box(start.left() + dx / safe(viewportWidth), start.top() + dy / safe(viewportHeight),
                start.width(), start.height());
    }

    public static Box resized(Box start, double dx, double dy, double viewportWidth, double viewportHeight) {
        return new Box(start.left(), start.top(), start.width() + dx / safe(viewportWidth),
                start.height() + dy / safe(viewportHeight));
    }

    /** Keeps an anchored widget of the given pixel size entirely inside the viewport. */
    public static Anchor contained(Anchor anchor, double widthPx, double heightPx,
                                   double viewportWidth, double viewportHeight) {
        double vw = safe(viewportWidth), vh = safe(viewportHeight);
        double half = Math.min(0.5, Math.max(0.0, widthPx) / 2.0 / vw);
        double high = Math.min(1.0, Math.max(0.0, heightPx) / vh);
        return new Anchor(clamp(anchor.centerX(), half, 1.0 - half), clamp(anchor.bottom(), 0.0, 1.0 - high),
                anchor.scale());
    }

    /** Snaps a centre within {@code tolerancePx} of the screen's middle onto it. */
    public static Anchor snappedToCentre(Anchor anchor, double viewportWidth, double tolerancePx) {
        double offset = Math.abs(anchor.centerX() - 0.5) * safe(viewportWidth);
        return offset <= tolerancePx ? new Anchor(0.5, anchor.bottom(), anchor.scale()) : anchor;
    }

    private static double[] numbers(String csv) {
        String[] parts = csv.split(",");
        double[] out = new double[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Double.parseDouble(parts[i].trim());
            } catch (NumberFormatException bad) {
                return null;
            }
            if (!Double.isFinite(out[i])) return null;
        }
        return out;
    }

    private static String join(double... values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) out.append(',');
            out.append(String.format(Locale.ROOT, "%.4f", values[i]));
        }
        return out.toString();
    }

    private static double safe(double size) {
        return Double.isFinite(size) && size > 0 ? size : 1.0;
    }

    private static double clamp01(double value) {
        return clamp(value, 0.0, 1.0);
    }

    private static double clamp(double value, double min, double max) {
        if (!Double.isFinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
