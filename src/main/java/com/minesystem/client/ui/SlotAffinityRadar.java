package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.sighs.apricityui.canvas.CanvasRenderingContext2D;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.LinkedHashMap;
import java.util.Map;

/** Small native canvas projection for the five stored affinity dimensions. */
@OnlyIn(Dist.CLIENT)
final class SlotAffinityRadar {
    // The icon shows at 32 CSS px, about 64 framebuffer px at the pages' fixed scale. The texture is
    // sampled without mipmaps, so a 320 px surface shrunk five times dropped stroke pixels and looked
    // ragged in game; twice the shown size keeps the lines whole and still smooth.
    static final int BITMAP_SIZE = 128;
    private static final double LOGICAL_SIZE = 160.0;
    private static final double OUTER_RADIUS = 58.0;
    private static final double[] GRID_FRACTIONS = {.25, .5, .75, 1.0};
    private static final String ZERO_RING = "#b6a0b0";

    private SlotAffinityRadar() { }

    /** The one scale contract shared by the canvas, range copy, and accessible label. */
    record Scale(int upperBound, boolean signed) {
        Scale {
            upperBound = Math.max(1, Math.min(Affinity.MAX, upperBound));
        }

        int minimum() {
            return signed ? -upperBound : 0;
        }

        int maximum() {
            return upperBound;
        }

        String rangeText() {
            return signed
                    ? "\u2212" + upperBound + "\u2013" + upperBound
                    : "0\u2013" + upperBound;
        }

        /** Maps a real stored value linearly onto the radial interval [0, 1]. */
        double radiusFraction(int value) {
            int bounded = Math.max(Affinity.MIN, Math.min(Affinity.MAX, value));
            double fraction = signed
                    ? (bounded - minimum()) / (double) (maximum() - minimum())
                    : bounded / (double) maximum();
            return Math.max(0.0, Math.min(1.0, fraction));
        }
    }

    static Scale deriveScale(Map<String, Integer> values) {
        int magnitude = 0;
        boolean signed = false;
        if (values != null) {
            for (String dimension : Affinity.DIMENSIONS) {
                Integer value = values.get(dimension);
                if (value == null) continue;
                signed |= value < 0;
                long absolute = Math.abs((long) value);
                magnitude = Math.max(magnitude, (int) Math.min(Affinity.MAX, absolute));
            }
        }
        return new Scale(readableUpperBound(magnitude), signed);
    }

    private static int readableUpperBound(int magnitude) {
        int required = Math.max(1, Math.min(Affinity.MAX, magnitude));
        for (int place = 1; place <= Affinity.MAX; place *= 10) {
            for (int factor : new int[]{1, 2, 5, 10}) {
                int candidate = place * factor;
                if (candidate >= required) return Math.min(Affinity.MAX, candidate);
            }
            if (place > Affinity.MAX / 10) break;
        }
        return Affinity.MAX;
    }

    static void render(Document document, Element host, Map<String, Integer> values) {
        if (document == null || host == null || values == null) return;
        Map<String, Integer> safe = new LinkedHashMap<>();
        for (String dimension : Affinity.DIMENSIONS) safe.put(dimension, values.get(dimension));
        Document.runWithContext(document, () -> {
            Scale scale = deriveScale(safe);
            Element chart = AuiDom.create(document, "canvas", "mini-radar");
            chart.setAttribute("width", String.valueOf(BITMAP_SIZE));
            chart.setAttribute("height", String.valueOf(BITMAP_SIZE));
            chart.setAttribute("role", "img");
            String label = accessibleLabel(safe, scale);
            chart.setAttribute("aria-label", label);
            chart.setAttribute("title", label);
            chart.setAttribute("data-values", serializedValues(safe));
            chart.setAttribute("data-scale", scale.rangeText());
            chart.setAttribute("data-radar", "five-axis");

            Element copy = AuiDom.create(document, "div", "radar-copy");
            Element top = AuiDom.create(document, "b", "radar-top");
            top.setTextContent(topDimension(safe));
            Element note = AuiDom.create(document, "small", "radar-note");
            note.setTextContent(scaleNote(scale));
            copy.appendChild(top);
            copy.appendChild(note);
            host.appendChild(chart);
            host.appendChild(copy);
            draw(canvasOf(chart), safe, scale);
        });
    }

    private static Canvas canvasOf(Element element) {
        return element instanceof Canvas canvas ? canvas : null;
    }

    /** Draws into the actual AUI canvas surface so the chart remains native and testable. */
    static void draw(Element element, Map<String, Integer> values) {
        if (!(element instanceof Canvas canvas)) return;
        draw(canvas, values);
    }

    static void draw(Canvas canvas, Map<String, Integer> values) {
        if (canvas == null || values == null) return;
        draw(canvas, values, deriveScale(values));
    }

    private static void draw(Canvas canvas, Map<String, Integer> values, Scale scale) {
        if (canvas == null || values == null || scale == null) return;
        CanvasRenderingContext2D ctx = canvas.getContext("2d");
        if (ctx == null) return;
        double width = canvas.getWidth();
        double height = canvas.getHeight();
        ctx.clearRect(0, 0, width, height);
        ctx.save();
        // Keep geometry and stroke coverage in one logical space. AUI's
        // Graphics2D surface antialiases paths and the canvas texture uses
        // linear filtering; oversampling preserves those soft edge pixels.
        ctx.scale(width / LOGICAL_SIZE, height / LOGICAL_SIZE);
        double centerX = LOGICAL_SIZE / 2.0;
        double centerY = LOGICAL_SIZE / 2.0;
        double radius = OUTER_RADIUS;
        ctx.setLineCap("round");
        ctx.setLineJoin("round");
        for (double fraction : GRID_FRACTIONS) {
            ctx.setLineWidth(scale.signed() && fraction == .5 ? 3.5 : 2.5);
            ctx.setStrokeStyle(scale.signed() && fraction == .5 ? ZERO_RING : "#53617e");
            tracePolygon(ctx, centerX, centerY, radius * fraction);
            ctx.stroke();
        }
        ctx.setStrokeStyle("#928a9c");
        ctx.setLineWidth(2.0);
        for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
            double[] point = point(centerX, centerY, radius, i, Affinity.DIMENSIONS.length);
            ctx.beginPath();
            ctx.moveTo(centerX, centerY);
            ctx.lineTo(point[0], point[1]);
            ctx.stroke();
        }

        if (hasAllValues(values)) {
            ctx.beginPath();
            for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
                int value = value(values, Affinity.DIMENSIONS[i]);
                double plotted = scale.radiusFraction(value);
                double[] point = point(centerX, centerY, radius * plotted,
                        i, Affinity.DIMENSIONS.length);
                if (i == 0) ctx.moveTo(point[0], point[1]);
                else ctx.lineTo(point[0], point[1]);
            }
            ctx.closePath();
            ctx.setFillStyle("#d9a441");
            ctx.setGlobalAlpha(.34);
            ctx.fill();
            ctx.setGlobalAlpha(1.0);
            ctx.setStrokeStyle("#d9a441");
            ctx.setLineWidth(3.5);
            ctx.stroke();

            for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
                int value = value(values, Affinity.DIMENSIONS[i]);
                double plotted = scale.radiusFraction(value);
                if (value < 0) {
                    drawNegativeMarker(ctx, centerX, centerY, radius * plotted,
                            i, Affinity.DIMENSIONS.length);
                } else {
                    double[] point = point(centerX, centerY, radius * plotted,
                            i, Affinity.DIMENSIONS.length);
                    ctx.setFillStyle("#d9a441");
                    ctx.beginPath();
                    ctx.arc(point[0], point[1], 3.0, 0, Math.PI * 2.0);
                    ctx.fill();
                }
            }
        }
        ctx.restore();
    }

    private static void tracePolygon(CanvasRenderingContext2D ctx, double centerX, double centerY, double radius) {
        ctx.beginPath();
        for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
            double[] point = point(centerX, centerY, radius, i, Affinity.DIMENSIONS.length);
            if (i == 0) ctx.moveTo(point[0], point[1]);
            else ctx.lineTo(point[0], point[1]);
        }
        ctx.closePath();
    }

    private static double[] point(double centerX, double centerY, double radius, int index, int count) {
        double angle = -Math.PI / 2.0 + index * Math.PI * 2.0 / count;
        return new double[]{centerX + Math.cos(angle) * radius, centerY + Math.sin(angle) * radius};
    }

    private static void drawNegativeMarker(CanvasRenderingContext2D ctx, double centerX, double centerY,
                                           double radialDistance, int index, int count) {
        double angle = -Math.PI / 2.0 + index * Math.PI * 2.0 / count;
        double ux = Math.cos(angle), uy = Math.sin(angle);
        double px = -uy, py = ux;
        double[] point = point(centerX, centerY, radialDistance, index, count);
        ctx.setStrokeStyle("#e58c97");
        ctx.setLineWidth(2.0);
        ctx.beginPath();
        ctx.moveTo(point[0] - ux * 3 - px * 3, point[1] - uy * 3 - py * 3);
        ctx.lineTo(point[0] + ux * 3 + px * 3, point[1] + uy * 3 + py * 3);
        ctx.stroke();
    }

    private static int value(Map<String, Integer> values, String dimension) {
        return values.get(dimension);
    }

    private static boolean hasAllValues(Map<String, Integer> values) {
        for (String dimension : Affinity.DIMENSIONS) {
            if (values.get(dimension) == null) return false;
        }
        return true;
    }

    private static String accessibleLabel(Map<String, Integer> values, Scale scale) {
        String description = Component.translatable("minesystem.saves.radar.description", scaleNote(scale)).getString();
        StringBuilder text = new StringBuilder(description).append(" ");
        for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
            if (i > 0) text.append("; ");
            String dimension = Affinity.DIMENSIONS[i];
            text.append(Component.translatable("minesystem.affinity.dimension." + dimension).getString())
                    .append(": ").append(values.get(dimension) == null
                            ? Component.translatable("minesystem.relationship.unknown").getString()
                            : signedValue(values.get(dimension)));
        }
        return text.toString();
    }

    private static String serializedValues(Map<String, Integer> values) {
        StringBuilder text = new StringBuilder();
        for (String dimension : Affinity.DIMENSIONS) {
            if (text.length() > 0) text.append(';');
            text.append(dimension).append('=').append(values.get(dimension) == null ? "?" : values.get(dimension));
        }
        return text.toString();
    }

    private static String topDimension(Map<String, Integer> values) {
        String top = null;
        int highest = Integer.MIN_VALUE;
        for (String dimension : Affinity.DIMENSIONS) {
            Integer value = values.get(dimension);
            if (value != null && value > highest) {
                highest = value;
                top = dimension;
            }
        }
        if (top == null) return Component.translatable("minesystem.relationship.unknown").getString();
        return Component.translatable("minesystem.saves.radar.highest",
                Component.translatable("minesystem.affinity.dimension." + top).getString(),
                signedValue(highest)).getString();
    }

    static String scaleNote(Map<String, Integer> values) {
        return scaleNote(deriveScale(values));
    }

    private static String scaleNote(Scale scale) {
        String range = scale.rangeText();
        if (scale.signed()) {
            range += " · " + Component.translatable("minesystem.saves.radar.zero").getString();
        }
        return Component.translatable("minesystem.saves.radar.scale", range).getString();
    }

    private static String signedValue(int value) {
        return value >= 0 ? "+" + value : String.valueOf(value);
    }
}
