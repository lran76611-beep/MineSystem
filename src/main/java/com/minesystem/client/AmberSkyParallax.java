package com.minesystem.client;

/** Screen-local reverse mouse motion in GUI coordinates; never transforms interactive content. */
public final class AmberSkyParallax {
    public record Offset(double x, double y) {
        public static final Offset ZERO = new Offset(0, 0);
    }
    private double x, y;
    private long previousNanos;
    private int previousWidth, previousHeight;
    private boolean started;

    public Offset update(int width, int height, double mouseX, double mouseY,
                         long nowNanos, boolean animated) {
        if (!animated || width <= 0 || height <= 0) {
            x = y = 0;
            started = false;
            return Offset.ZERO;
        }
        if (!started || width != previousWidth || height != previousHeight) {
            previousWidth = width;
            previousHeight = height;
            previousNanos = nowNanos;
            x = y = 0;
            started = true;
            return Offset.ZERO;
        }
        // Time-based easing has the same feel at different frame rates. A stalled
        // frame cannot jump directly to the target when the window resumes.
        double dt = Math.max(0, Math.min(.1, (nowNanos - previousNanos) / 1_000_000_000.0));
        previousNanos = nowNanos;
        double blend = -Math.expm1(-dt / .18);
        double targetX = -normalized(mouseX, width) * Math.min(7, width * .012);
        double targetY = -normalized(mouseY, height) * Math.min(5, height * .012);
        x += (targetX - x) * blend;
        y += (targetY - y) * blend;
        return new Offset(x, y);
    }

    private static double normalized(double mouse, int extent) {
        return Double.isFinite(mouse) ? Math.max(-1, Math.min(1, mouse / extent * 2 - 1)) : 0;
    }
}
