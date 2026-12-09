package com.minesystem.avatar;

/**
 * The waveform under the subtitle and in the phone's island (docs/DESIGN_HUD_PHONE.html).
 *
 * <p>Not a test pattern: each revealed character picks its own loudness and two or three narrow bumps at
 * places of its own along the bar; every bar has some grain, now and then one spikes or drops out, the
 * shape is smoothed between neighbours like real audio, and a fifth of the previous shape lingers so the
 * bar does not jump all at once. Punctuation and spaces fall back to a near-flat line. Deterministic for a
 * given character and position, so a replayed line draws the same, and free of Minecraft and AUI types.
 */
public final class HudWave {
    private final int bars;
    private final double[] last;

    public HudWave(int bars) {
        this.bars = Math.max(1, bars);
        this.last = new double[this.bars];
    }

    public int bars() {
        return bars;
    }

    /** Levels 0..1 for the character just revealed at {@code position} of the line. */
    public double[] kick(int codePoint, int position) {
        double[] target = shape(bars, codePoint, position, quiet(codePoint));
        for (int i = 0; i < bars; i++) {
            last[i] = target[i] * 0.8 + last[i] * 0.2;
        }
        return last.clone();
    }

    /** Back to a flat line: the line has finished, or nothing is being said. */
    public double[] rest() {
        java.util.Arrays.fill(last, 0.0);
        return last.clone();
    }

    /** Pauses, punctuation and whitespace: the voice drops here. */
    static boolean quiet(int codePoint) {
        if (Character.isWhitespace(codePoint)) return true;
        return "，。、…！？,.!?；;：:—-~～「」『』“”\"'（）()《》".indexOf(codePoint) >= 0;
    }

    static double[] shape(int n, int codePoint, int position, boolean quiet) {
        long[] seed = {(codePoint * 7919L + position * 104729L) & 0xffffffffL};
        double loud = quiet ? 0.08 + next(seed) * 0.1 : 0.5 + next(seed) * 0.8;
        int bumpCount = 2 + (int) (next(seed) * 2);
        double[] at = new double[bumpCount], width = new double[bumpCount], height = new double[bumpCount];
        for (int b = 0; b < bumpCount; b++) {
            at[b] = next(seed);
            width[b] = 0.02 + next(seed) * 0.08;
            height[b] = 0.3 + next(seed) * 0.7;
        }
        double[] raw = new double[n];
        for (int i = 0; i < n; i++) {
            double x = n == 1 ? 0.5 : (double) i / (n - 1);
            double v = 0;
            for (int b = 0; b < bumpCount; b++) {
                double d = x - at[b];
                v += height[b] * Math.exp(-(d * d) / (2 * width[b] * width[b]));
            }
            v = v * (0.3 + next(seed)) + next(seed) * 0.08;
            if (next(seed) < 0.10) v *= 2.2;
            if (next(seed) < 0.18) v *= 0.1;
            raw[i] = Math.pow(Math.min(1.2, v), 1.4) * loud;
        }
        double[] smooth = new double[n];
        for (int i = 0; i < n; i++) {
            double left = i > 0 ? raw[i - 1] : raw[i];
            double right = i < n - 1 ? raw[i + 1] : raw[i];
            smooth[i] = Math.min(1.0, (raw[i] * 4 + left + right) / 6);
        }
        return smooth;
    }

    /** A small linear congruential step, so the shape needs no Random instance. */
    private static double next(long[] seed) {
        seed[0] = (seed[0] * 1664525L + 1013904223L) & 0xffffffffL;
        return seed[0] / 4294967296.0;
    }
}
