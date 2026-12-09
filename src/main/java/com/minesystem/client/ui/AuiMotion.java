package com.minesystem.client.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.init.Document;

/**
 * Pure-Java host motion helper for Zero-FBO PoseStack open/close choreography.
 *
 * <p>Drives gentle entrance and soft delayed-close curves around a screen's pivot without touching
 * DOM opacity or creating offscreen FBOs. Automatically bypasses when {@code html.motion-reduced}
 * or {@code html.motion-off} is active, or when running headless ({@code minecraft == null}).
 */
public final class AuiMotion {
    public enum Phase {
        OPENING,
        OPEN,
        CLOSING,
        CLOSED
    }

    public record Profile(
            long openDurationMs,
            float openTranslateY,
            float openScale,
            long closeDurationMs,
            float closeTranslateY,
            float closeScale) {
        public static final Profile PAGE = new Profile(250L, 8.0f, 0.985f, 190L, 6.0f, 0.98f);
        public static final Profile OVERLAY = new Profile(220L, 6.0f, 0.988f, 160L, 4.0f, 0.96f);
        public static final Profile RADIAL = new Profile(220L, 0.0f, 0.90f, 150L, 0.0f, 0.94f);
    }

    public record Frame(
            float scale,
            float translateY,
            float backdropFactor,
            boolean active,
            boolean closeFinished) {
        public static final Frame REST = new Frame(1.0f, 0.0f, 1.0f, false, false);
        public static final Frame CLOSED_INSTANT = new Frame(1.0f, 0.0f, 0.0f, false, true);
    }

    private final Profile profile;
    private Phase phase = Phase.OPENING;
    private long phaseStartNanos;

    public AuiMotion(Profile profile) {
        this.profile = profile == null ? Profile.PAGE : profile;
        this.phaseStartNanos = System.nanoTime();
    }

    public void startOpen() {
        startOpen(System.nanoTime());
    }

    public void startOpen(long nowNanos) {
        this.phase = Phase.OPENING;
        this.phaseStartNanos = nowNanos;
    }

    public boolean startClose() {
        return startClose(System.nanoTime());
    }

    public boolean startClose(long nowNanos) {
        if (phase == Phase.CLOSING || phase == Phase.CLOSED) return false;
        this.phase = Phase.CLOSING;
        this.phaseStartNanos = nowNanos;
        return true;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isClosingOrClosed() {
        return phase == Phase.CLOSING || phase == Phase.CLOSED;
    }

    public Frame sample(Document document, boolean headless) {
        return sample(System.nanoTime(), headless || isReduced(document));
    }

    public Frame sample(long nowNanos, boolean reduced) {
        if (reduced) {
            if (phase == Phase.CLOSING || phase == Phase.CLOSED) {
                phase = Phase.CLOSED;
                return Frame.CLOSED_INSTANT;
            }
            phase = Phase.OPEN;
            return Frame.REST;
        }
        if (phase == Phase.OPEN) {
            return Frame.REST;
        }
        if (phase == Phase.CLOSED) {
            return Frame.CLOSED_INSTANT;
        }
        if (phase == Phase.OPENING) {
            double rawT = progress(nowNanos, phaseStartNanos, profile.openDurationMs());
            double eased = easeGentle(rawT);
            float scale = lerp(profile.openScale(), 1.0f, (float) eased);
            float translateY = lerp(profile.openTranslateY(), 0.0f, (float) eased);
            if (rawT >= 1.0) {
                phase = Phase.OPEN;
                return Frame.REST;
            }
            return new Frame(scale, translateY, (float) eased, true, false);
        }
        double rawT = progress(nowNanos, phaseStartNanos, profile.closeDurationMs());
        double eased = easeSettle(rawT);
        float scale = lerp(1.0f, profile.closeScale(), (float) eased);
        float translateY = lerp(0.0f, profile.closeTranslateY(), (float) eased);
        float backdrop = 1.0f - (float) eased;
        boolean finished = rawT >= 1.0;
        if (finished) {
            phase = Phase.CLOSED;
        }
        return new Frame(scale, translateY, backdrop, !finished, finished);
    }

    /** Applies the sampled scale & vertical offset around {@code (pivotX, pivotY)}. */
    public static void applyPose(PoseStack pose, float pivotX, float pivotY, Frame frame) {
        if (pose == null || frame == null) return;
        if (Math.abs(frame.scale() - 1.0f) < 1e-5f && Math.abs(frame.translateY()) < 1e-4f) return;
        pose.translate(pivotX, pivotY + frame.translateY(), 0.0f);
        pose.scale(frame.scale(), frame.scale(), 1.0f);
        pose.translate(-pivotX, -pivotY, 0.0f);
    }

    public static boolean isReduced(Document document) {
        if (document == null || document.isDisposed() || document.documentElement == null) return false;
        String classes = document.documentElement.getAttribute("class");
        if (classes == null || classes.isBlank()) return false;
        for (String token : classes.trim().split("\\s+")) {
            if ("motion-reduced".equals(token) || "motion-off".equals(token)) return true;
        }
        return false;
    }

    public static double easeGentle(double t) {
        return cubicBezier(0.22, 1.0, 0.36, 1.0, t);
    }

    public static double easeSettle(double t) {
        return cubicBezier(0.4, 0.0, 0.6, 1.0, t);
    }

    public static double easeBloom(double t) {
        return cubicBezier(0.22, 1.12, 0.36, 1.0, t);
    }

    /** Evaluates a 1D cubic-bezier easing curve {@code (x1, y1, x2, y2)} at progress {@code t in [0, 1]}. */
    public static double cubicBezier(double x1, double y1, double x2, double y2, double t) {
        if (t <= 0.0) return 0.0;
        if (t >= 1.0) return 1.0;
        double u = t;
        for (int i = 0; i < 6; i++) {
            double x = sampleBezier(x1, x2, u) - t;
            double dx = sampleBezierDerivative(x1, x2, u);
            if (Math.abs(dx) < 1e-6) break;
            u -= x / dx;
            if (u < 0.0) u = 0.0;
            else if (u > 1.0) u = 1.0;
        }
        double lo = 0.0;
        double hi = 1.0;
        double err = sampleBezier(x1, x2, u) - t;
        if (Math.abs(err) > 1e-5) {
            u = t;
            for (int i = 0; i < 14; i++) {
                double x = sampleBezier(x1, x2, u);
                if (Math.abs(x - t) < 1e-6) break;
                if (x < t) lo = u;
                else hi = u;
                u = 0.5 * (lo + hi);
            }
        }
        return sampleBezier(y1, y2, u);
    }

    private static double sampleBezier(double p1, double p2, double u) {
        double inv = 1.0 - u;
        return 3.0 * inv * inv * u * p1 + 3.0 * inv * u * u * p2 + u * u * u;
    }

    private static double sampleBezierDerivative(double p1, double p2, double u) {
        double inv = 1.0 - u;
        return 3.0 * inv * inv * p1 + 6.0 * inv * u * (p2 - p1) + 3.0 * u * u * (1.0 - p2);
    }

    private static double progress(long nowNanos, long startNanos, long durationMs) {
        if (durationMs <= 0L) return 1.0;
        long elapsed = Math.max(0L, nowNanos - startNanos);
        return Math.min(1.0, elapsed / (durationMs * 1_000_000.0));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
