package com.minesystem.client;

import com.mojang.math.Axis;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import net.minecraft.client.gui.GuiGraphics;
import java.util.ArrayList;
import java.util.List;

/** Cached geometry, animated only by the open screen's monotonic render clock. */
public final class AmberChatBackdrop {
    private AmberChatBackdrop() {}
    public enum Mode { FLOW, BREATHE, DRAW, STATIC }
    public record Star(int x, int y, boolean cross) {}
    public record Segment(int x1, int y1, int x2, int y2) {}
    public record Layout(List<Star> stars, List<Segment> segments) {}
    public record Beam(double x1, double y1, double x2, double y2, double width, double strength) {}
    private static final int BEAM_SEGMENTS = 12;
    private static final int BEAM_SIDES = 8;
    private static final int GLOW_COLUMNS = 10, GLOW_ROWS = 8;
    private static final int SHAFTS = 3;
    private static final double[][] SHAFTS_DATA = {{.98,.02,.40,.78, .085,.24}, {1.02,.18,.57,.91, .060,.17}, {.83,-.04,.24,.67, .045,.13}};
    private static final double[][][] CONSTELLATIONS = {
            {{.08,.78}, {.16,.70}, {.23,.74}, {.28,.62}, {.35,.66}},
            {{.44,.17}, {.48,.12}, {.53,.15}, {.56,.07}, {.61,.10}},
            {{.52,.39}, {.57,.45}, {.55,.54}, {.63,.51}, {.68,.57}}};

    /**
     * Extra sky drawn past every screen edge. The parallax moves the sky by up to 7 x 5 GUI pixels;
     * a layer exactly the size of the screen showed its own corners and the hard edge of its glow
     * mesh when it moved. Larger than the largest offset, so no edge ever comes into view.
     */
    public static final int OVERSCAN = 12;

    /** The geometry for a screen of this size, laid out over the overscanned sky it is drawn on. */
    public static Layout skyLayout(int width, int height) {
        return layout(Math.max(1, width) + 2 * OVERSCAN, Math.max(1, height) + 2 * OVERSCAN);
    }

    public static Layout layout(int width, int height) {
        int w = Math.max(1, width), h = Math.max(1, height);
        List<Star> stars = new ArrayList<>();
        int count = (int)Math.min(96L, Math.max(24L, (long) w * h / 6500L));
        java.util.Random random = new java.util.Random(0x414D424552L);
        for (int i = 0; i < count; i++) stars.add(new Star(random.nextInt(w), random.nextInt(h), false));
        List<Segment> segments = new ArrayList<>();
        for (double[][] constellation : CONSTELLATIONS) {
            Star previous = null;
            for (double[] point : constellation) {
                Star star = new Star(Math.min(w - 1, (int)(point[0] * w)), Math.min(h - 1, (int)(point[1] * h)), true);
                stars.add(star);
                if (previous != null) segments.add(new Segment(previous.x, previous.y, star.x, star.y));
                previous = star;
            }
        }
        return new Layout(List.copyOf(stars), List.copyOf(segments));
    }

    private static double time(double seconds) {
        return Double.isFinite(seconds) ? Math.max(0, seconds) : 0;
    }
    private static double cycle(double seconds, double offset, double period) {
        return (time(seconds) + offset) % period;
    }
    public static double starBrightness(Mode mode, double seconds, int index) {
        if (mode == Mode.STATIC) return .82;
        long seed = (index * 0x9E3779B9L) ^ 0x414D424552L;
        double phase = ((seed >>> 8) & 0xFFFF) / 65535.0 * Math.PI * 2;
        double speed = .55 + ((seed >>> 24) & 0xFF) / 255.0 * .65;
        if (mode == Mode.BREATHE) speed *= .82;
        return .24 + .74 * (.5 + .5 * Math.sin(time(seconds) * speed + phase));
    }
    /** Slowly breathing atmospheric illumination; independent of constellation animation. */
    public static double lightingBrightness(Mode mode, double seconds) {
        if (mode == Mode.STATIC) return .72;
        return .55 + .45 * (.5 + .5 * Math.sin(time(seconds) * .16 + .4));
    }
    /** A fixed, resolution-scaled set of upper-right-to-lower-left feathered shafts. */
    public static List<Beam> beams(int width, int height) {
        double w = Math.max(1, width), h = Math.max(1, height), scale = Math.min(w, h);
        List<Beam> result = new ArrayList<>(SHAFTS);
        for (double[] shaft : SHAFTS_DATA)
            result.add(new Beam(shaft[0] * w, shaft[1] * h, shaft[2] * w, shaft[3] * h,
                    shaft[4] * scale, shaft[5]));
        return List.copyOf(result);
    }
    /** Fraction of one constellation's path revealed; hold before a clean redraw. */
    public static double reveal(Mode mode, double seconds, int constellation) {
        return mode == Mode.DRAW ? Math.min(1, cycle(seconds, constellation * 2.3, 12) / 7) : 1;
    }
    public static double constellationBrightness(Mode mode, double seconds, int constellation) {
        if (mode == Mode.BREATHE) return .35 + .65 * (.5 + .5 * Math.sin(time(seconds) * .7 + constellation * 2.1));
        if (mode == Mode.DRAW) return Math.min(1, (12 - cycle(seconds, constellation * 2.3, 12)) / 2);
        return 1;
    }
    /** The head travels the four edges; an extra edge-length lets its tail leave cleanly. */
    public static double flowHead(double seconds, int constellation) {
        return cycle(seconds, constellation * 2.3, 10) / 10 * 5;
    }
    /** One brief meteor per 23 seconds, absent in STATIC. No particles accumulate. */
    public static double meteorProgress(Mode mode, double seconds) {
        if (mode == Mode.STATIC) return -1;
        double phase = cycle(seconds, 0, 23);
        return phase >= 17 && phase < 18.2 ? (phase - 17) / 1.2 : -1;
    }
    private static int color(double alpha, int rgb) {
        return ((int)Math.round(Math.max(0, Math.min(1, alpha)) * 255) << 24) | rgb;
    }
    /** A transformed quad per line, not a per-pixel loop whose cost grows with resolution. */
    private static void line(GuiGraphics graphics, double x1, double y1, double x2, double y2, int color) {
        double dx = x2 - x1, dy = y2 - y1;
        int length = (int)Math.ceil(Math.hypot(dx, dy));
        if (length <= 0 || (color >>> 24) == 0) return;
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(x1, y1, 0);
        pose.mulPose(Axis.ZP.rotation((float)Math.atan2(dy, dx)));
        graphics.fill(0, 0, length, 1, color);
        pose.popPose();
    }
    private static void edge(GuiGraphics graphics, Segment edge, double from, double to, int color) {
        if (to <= from) return;
        line(graphics, edge.x1 + (edge.x2 - edge.x1) * from, edge.y1 + (edge.y2 - edge.y1) * from,
                edge.x1 + (edge.x2 - edge.x1) * to, edge.y1 + (edge.y2 - edge.y1) * to, color);
    }
    public static void render(GuiGraphics graphics, int width, int height, Layout layout) {
        render(graphics, width, height, layout, Mode.STATIC, 0);
    }
    public static void render(GuiGraphics graphics, int width, int height, Layout layout, Mode mode, double seconds) {
        render(graphics, width, height, layout, mode, seconds, AmberSkyParallax.Offset.ZERO);
    }
    public static void render(GuiGraphics graphics, int width, int height, Layout layout, Mode mode, double seconds,
                              AmberSkyParallax.Offset offset) {
        render(graphics, width, height, layout, mode, seconds, offset, true);
    }

    /**
     * Night: the starry sky. Day: a pale sky with a warm sun glow from the upper right and slow
     * clouds - no stars. {@code layout} comes from {@link #skyLayout}; the sky is drawn
     * {@link #OVERSCAN} past each edge so the parallax never shows a border.
     */
    public static void render(GuiGraphics graphics, int width, int height, Layout layout, Mode mode, double seconds,
                              AmberSkyParallax.Offset offset, boolean night) {
        if (night) graphics.fillGradient(0, 0, width, height, 0xFF121A2E, 0xFF1E1B2C);
        else graphics.fillGradient(0, 0, width, height, DAY_TOP, DAY_BOTTOM);
        graphics.pose().pushPose();
        try {
            graphics.pose().translate(offset.x(), offset.y(), 0);
            graphics.pose().translate(-OVERSCAN, -OVERSCAN, 0);
            int skyWidth = width + 2 * OVERSCAN, skyHeight = height + 2 * OVERSCAN;
            if (night) renderSky(graphics, skyWidth, skyHeight, layout, mode, seconds);
            else renderDaySky(graphics, skyWidth, skyHeight, mode, seconds);
        } finally {
            graphics.pose().popPose();
        }
    }

    /**
     * A clearer blue than the pages' own day tint: the day sky sits behind glass panels at 88% opacity,
     * and the first pass (#D7E4F4 with faint clouds) all but vanished behind them.
     */
    static final int DAY_TOP = 0xFFB9D2F0, DAY_BOTTOM = 0xFFF3EADB;
    private static final int DAY_SUN = 0xFFDC96, DAY_SHAFT = 0xFFF6E2, CLOUD = 0xFFFFFF, CLOUD_SHADE = 0x9FB4D3;
    /** Sunlit dust: count, and the share of the sky's height a mote rises per minute. */
    private static final int MOTES = 22;
    private static final double MOTE_RISE_PER_MINUTE = 0.35;
    /** x, y, width, height (fractions of the sky), drift in sky-widths per minute, opacity. */
    private static final double[][] CLOUDS = {
            {.06, .10, .26, .12, .070, .85}, {.52, .05, .18, .09, .095, .75},
            {.70, .28, .28, .13, .055, .70}, {.18, .44, .22, .10, .080, .60},
            {.58, .64, .26, .11, .065, .50}};
    private static final int CLOUD_LOBES = 3, CLOUD_ROWS_MAX = 20;

    /** Horizontal position of a cloud's left edge; it wraps once it has fully left the sky. */
    static double cloudX(Mode mode, double seconds, int index, int width) {
        double[] cloud = CLOUDS[index];
        double span = 1 + cloud[2];
        double drift = mode == Mode.STATIC ? 0 : time(seconds) / 60 * cloud[4];
        double x = (cloud[0] + drift + cloud[2]) % span - cloud[2];
        return x * width;
    }

    static int cloudCount() { return CLOUDS.length; }

    /**
     * One mote of sunlit dust: {x, y, alpha}. Motes drift up through the sunlight on the right and fade
     * in and out, wrapping at the top; in STATIC they hold still at a steady brightness.
     */
    static double[] mote(Mode mode, double seconds, int index, int width, int height) {
        long seed = (index * 0x9E3779B97F4A7C15L) ^ 0x5EED1E55L;
        double u = ((seed >>> 11) & 0xFFFF) / 65535.0, v = ((seed >>> 27) & 0xFFFF) / 65535.0;
        double phase = ((seed >>> 43) & 0xFFF) / 4095.0 * Math.PI * 2;
        double t = mode == Mode.STATIC ? 0 : time(seconds);
        double rise = (v + t / 60 * MOTE_RISE_PER_MINUTE * (0.6 + 0.8 * u)) % 1.0;
        double x = width * (0.38 + 0.6 * u) + Math.sin(t * 0.4 + phase) * width * 0.012;
        double y = height * (1.0 - rise);
        double edge = Math.min(1, Math.min(rise, 1 - rise) * 6);   // fade in at the bottom, out at the top
        double twinkle = mode == Mode.STATIC ? 0.7 : 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(t * (0.9 + u) + phase));
        return new double[]{x, y, 0.75 * edge * twinkle};
    }

    private static void renderMotes(GuiGraphics graphics, int width, int height, Mode mode, double seconds) {
        for (int i = 0; i < MOTES; i++) {
            double[] m = mote(mode, seconds, i, width, height);
            int x = (int) Math.round(m[0]), y = (int) Math.round(m[1]);
            graphics.fill(x, y, x + 2, y + 2, color(m[2], 0xFFF3D0));
            graphics.fill(x - 1, y, x + 3, y + 2, color(m[2] * 0.35, 0xFFF3D0));
        }
    }

    private static void renderDaySky(GuiGraphics graphics, int width, int height, Mode mode, double seconds) {
        emitLighting(graphics.bufferSource().getBuffer(RenderType.gui()), graphics.pose().last().pose(),
                width, height, mode, seconds, DAY_SUN, DAY_SHAFT, 3.6, 2.4);
        graphics.flush();
        renderMotes(graphics, width, height, mode, seconds);
        for (int i = 0; i < CLOUDS.length; i++) {
            double[] cloud = CLOUDS[i];
            double left = cloudX(mode, seconds, i, width), top = cloud[1] * height;
            double w = cloud[2] * width, h = Math.max(4, cloud[3] * height);
            // Three overlapping ellipses: a wide base and two crowns.
            double[][] lobes = {{0, .45, 1, .55}, {.12, .08, .40, .80}, {.44, .20, .34, .66}};
            // A blue-grey underside a little below, then the white body: the shade is what lets a
            // white cloud read against a pale sky at all.
            double drop = Math.max(1.5, h * 0.12);
            for (int lobe = 0; lobe < CLOUD_LOBES; lobe++) {
                double[] l = lobes[lobe];
                ellipse(graphics, left + l[0] * w, top + l[1] * h + drop, l[2] * w, l[3] * h, cloud[5] * .35, CLOUD_SHADE);
            }
            for (int lobe = 0; lobe < CLOUD_LOBES; lobe++) {
                double[] l = lobes[lobe];
                ellipse(graphics, left + l[0] * w, top + l[1] * h, l[2] * w, l[3] * h, cloud[5] * .8, CLOUD);
            }
        }
    }

    /** A soft ellipse as a bounded number of horizontal rows, each fading towards the rim. */
    private static void ellipse(GuiGraphics graphics, double x, double y, double w, double h, double alpha, int rgb) {
        int rows = (int) Math.max(4, Math.min(CLOUD_ROWS_MAX, Math.round(h)));
        double cx = x + w / 2, rowHeight = h / rows;
        for (int row = 0; row < rows; row++) {
            double t = (row + .5) / rows * 2 - 1;
            double half = w / 2 * Math.sqrt(Math.max(0, 1 - t * t));
            double fade = 1 - t * t;
            int y1 = (int) Math.floor(y + row * rowHeight), y2 = (int) Math.floor(y + (row + 1) * rowHeight);
            if (y2 <= y1 || half < 1) continue;
            graphics.fill((int) Math.round(cx - half), y1, (int) Math.round(cx + half), y2, color(alpha * fade, rgb));
        }
    }
    private static void renderSky(GuiGraphics graphics, int width, int height, Layout layout, Mode mode, double seconds) {
        renderLighting(graphics, width, height, mode, seconds);
        for (int i = 0; i < layout.segments.size(); i++) {
            Segment segment = layout.segments.get(i);
            int group = i / 4, index = i % 4;
            double brightness = constellationBrightness(mode, seconds, group);
            double visible = Math.max(0, Math.min(1, reveal(mode, seconds, group) * 4 - index));
            edge(graphics, segment, 0, visible, color(.30 * brightness, 0x7E96D2));
            if (mode == Mode.FLOW) {
                double head = flowHead(seconds, group) - index;
                // Four fading quads form a short amber trail, bounded independently of size.
                for (int tail = 3; tail >= 0; tail--) {
                    double end = Math.max(0, Math.min(1, head - tail * .13));
                    double start = Math.max(0, Math.min(1, head - (tail + 1) * .13));
                    edge(graphics, segment, start, end, color(.85 - tail * .18, 0xEBC478));
                }
            }
        }
        int ordinary = layout.stars.size() - CONSTELLATIONS.length * 5;
        for (int i = 0; i < layout.stars.size(); i++) {
            Star star = layout.stars.get(i);
            double alpha = starBrightness(mode, seconds, i);
            int rgb = 0xE6EEFF;
            if (star.cross) {
                int group = (i - ordinary) / 5, index = (i - ordinary) % 5;
                if (mode == Mode.DRAW && reveal(mode, seconds, group) * 4 < index) continue;
                alpha *= constellationBrightness(mode, seconds, group);
                if (mode == Mode.FLOW && Math.abs(flowHead(seconds, group) - index) < .3) {
                    alpha = 1;
                    rgb = 0xEBC478;
                }
            }
            graphics.fill(star.x, star.y, star.x + 1, star.y + 1, color(alpha, rgb));
            if (star.cross && width >= 320 && height >= 180) {
                graphics.fill(star.x - 2, star.y, star.x + 3, star.y + 1, color(alpha * .6, rgb));
                graphics.fill(star.x, star.y - 2, star.x + 1, star.y + 3, color(alpha * .6, rgb));
            }
        }
        double meteor = meteorProgress(mode, seconds);
        if (meteor >= 0) {
            double x = width * (.70 - meteor * .22), y = height * (.08 + meteor * .20);
            for (int tail = 0; tail < 6; tail++) {
                double fade = Math.sin(meteor * Math.PI) * (1 - tail / 6.0);
                line(graphics, x + tail * 3, y - tail * 1.5, x + (tail + 1) * 3, y - (tail + 1) * 1.5,
                        color(fade, 0xE6EEFF));
            }
        }
    }
    private static void renderLighting(GuiGraphics graphics, int width, int height, Mode mode, double seconds) {
        emitLighting(graphics.bufferSource().getBuffer(RenderType.gui()), graphics.pose().last().pose(),
                width, height, mode, seconds);
        // Submit before stars/foreground even if the supplied layout is empty.
        graphics.flush();
    }
    /** Shared corner values make a continuous fade, not stacked translucent rectangles. */
    static void emitLighting(VertexConsumer vertices, Matrix4f pose, int width, int height, Mode mode, double seconds) {
        emitLighting(vertices, pose, width, height, mode, seconds, NIGHT_LIGHT, NIGHT_LIGHT, 1, 1);
    }
    private static final int NIGHT_LIGHT = 0x91AED8;
    static void emitLighting(VertexConsumer vertices, Matrix4f pose, int width, int height, Mode mode, double seconds,
                             int glowRgb, int shaftRgb, double glowGain, double shaftGain) {
        if (width <= 0 || height <= 0) return;
        double brightness = lightingBrightness(mode, seconds);
        double glow = brightness * glowGain, shaft = brightness * shaftGain;
        for (int row = 0; row < GLOW_ROWS; row++) {
            for (int column = 0; column < GLOW_COLUMNS; column++) {
                glowVertex(vertices, pose, width, height, (double)column / GLOW_COLUMNS, (double)row / GLOW_ROWS, glow, glowRgb);
                glowVertex(vertices, pose, width, height, (double)column / GLOW_COLUMNS, (double)(row + 1) / GLOW_ROWS, glow, glowRgb);
                glowVertex(vertices, pose, width, height, (double)(column + 1) / GLOW_COLUMNS, (double)(row + 1) / GLOW_ROWS, glow, glowRgb);
                glowVertex(vertices, pose, width, height, (double)(column + 1) / GLOW_COLUMNS, (double)row / GLOW_ROWS, glow, glowRgb);
            }
        }
        for (Beam beam : beams(width, height)) {
            double dx = beam.x2 - beam.x1, dy = beam.y2 - beam.y1, length = Math.hypot(dx, dy);
            double nx = -dy / length, ny = dx / length;
            for (int segment = 0; segment < BEAM_SEGMENTS; segment++) {
                double a = (double)segment / BEAM_SEGMENTS, b = (double)(segment + 1) / BEAM_SEGMENTS;
                for (int side = 0; side < BEAM_SIDES; side++) {
                    double l = -1 + 2.0 * side / BEAM_SIDES, r = -1 + 2.0 * (side + 1) / BEAM_SIDES;
                    beamVertex(vertices, pose, beam, nx, ny, a, l, shaft, shaftRgb);
                    beamVertex(vertices, pose, beam, nx, ny, a, r, shaft, shaftRgb);
                    beamVertex(vertices, pose, beam, nx, ny, b, r, shaft, shaftRgb);
                    beamVertex(vertices, pose, beam, nx, ny, b, l, shaft, shaftRgb);
                }
            }
        }
    }
    private static void glowVertex(VertexConsumer vertices, Matrix4f pose, int width, int height,
                                   double u, double v, double brightness, int rgb) {
        double x = (u - .9) / .65, y = (v + .08) / .85;
        lightVertex(vertices, pose, u * width, v * height, .15 * brightness * Math.exp(-2 * (x * x + y * y)), rgb);
    }
    private static void beamVertex(VertexConsumer vertices, Matrix4f pose, Beam beam, double nx, double ny,
                                   double along, double across, double brightness, int rgb) {
        double spread = beam.width * (.55 + .65 * along) * across;
        double longitudinal = Math.sin(Math.PI * along);
        double feather = 1 - across * across;
        double alpha = beam.strength * brightness * longitudinal * longitudinal * feather * feather;
        lightVertex(vertices, pose, beam.x1 + (beam.x2 - beam.x1) * along + nx * spread,
                beam.y1 + (beam.y2 - beam.y1) * along + ny * spread, alpha, rgb);
    }
    private static void lightVertex(VertexConsumer vertices, Matrix4f pose, double x, double y, double alpha, int rgb) {
        vertices.vertex(pose, (float)x, (float)y, 0).color(color(alpha, rgb)).endVertex();
    }
}
