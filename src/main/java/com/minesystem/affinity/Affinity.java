package com.minesystem.affinity;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The companion's standing opinion of the player, across five dimensions.
 *
 * <p>Each dimension is bounded to {@code [0, 100]}. Zero means just met, not hostility.
 * Negative changes remain meaningful but floor at zero. Two dimensions (regard,
 * curiosity) are effectively one-directional in play - see {@link #apply} for why regard only accrues positively.
 *
 *
 * <p>Dimensions sit in three layers that must not be conflated:
 * <ul>
 *   <li><b>Evaluation</b> - closeness (warmth), regard (competence), trust (integrity)</li>
 *   <li><b>Familiarity</b> - how much evidence backs the evaluation above; it moderates
 *       confidence rather than being a fourth opinion</li>
 *   <li><b>Vitality</b> - curiosity, whether the relationship still expands</li>
 * </ul>
 */
public class Affinity {

    public static final String CLOSENESS = "closeness";
    public static final String REGARD = "regard";
    public static final String TRUST = "trust";
    public static final String FAMILIARITY = "familiarity";
    public static final String CURIOSITY = "curiosity";

    /** Display order, and the order used when rendering. */
    public static final String[] DIMENSIONS = {CLOSENESS, REGARD, TRUST, FAMILIARITY, CURIOSITY};

    public static final int MIN = 0;
    public static final int MAX = 100;

    /** Tier boundaries from the bottom, as (upperBoundExclusive, name). */
    private static final int[] TIER_EDGES = {10, 30, 55, 80};
    public static final String VERY_LOW = "very_low";
    public static final String LOW = "low";
    public static final String NEUTRAL = "neutral";
    public static final String HIGH = "high";
    public static final String VERY_HIGH = "very_high";

    private final Map<String, Integer> values = new LinkedHashMap<>();

    public Affinity() {
        // Zero means just met, not a negative judgment or hostility.
        values.put(CLOSENESS, 0);
        values.put(REGARD, 0);
        values.put(TRUST, 0);
        values.put(FAMILIARITY, 0);
        values.put(CURIOSITY, 0);
    }

    public int get(String dimension) {
        synchronized (values) {
            Integer value = values.get(dimension);
            return value == null ? 0 : value;
        }
    }

    public void set(String dimension, int value) {
        synchronized (values) {
            if (!values.containsKey(dimension)) return;
            values.put(dimension, clamp(value));
        }
    }

    /** All dimensions in display order. */
    public Map<String, Integer> snapshot() {
        synchronized (values) {
            return new LinkedHashMap<>(values);
        }
    }

    /** Qualitative tier for a dimension, e.g. {@link #HIGH}. */
    public String tier(String dimension) {
        return tierOf(get(dimension));
    }

    /** Qualitative tier for a raw value. */
    public static String tierOf(int value) {
        if (value < TIER_EDGES[0]) return VERY_LOW;
        if (value < TIER_EDGES[1]) return LOW;
        if (value < TIER_EDGES[2]) return NEUTRAL;
        if (value < TIER_EDGES[3]) return HIGH;
        return VERY_HIGH;
    }

    /** Shared model-facing dimension labels. */
    public static String dimensionLabel(String dimension) {
        return switch (dimension == null ? "" : dimension) {
            case CLOSENESS -> "亲近";
            case REGARD -> "认可";
            case TRUST -> "信任";
            case FAMILIARITY -> "熟悉";
            case CURIOSITY -> "好奇";
            default -> dimension;
        };
    }

    /** Shared qualitative tier wording; never exposes the underlying score. */
    public static String tierLabel(String tier) {
        return switch (tier == null ? "" : tier) {
            case VERY_LOW -> "刚开始";
            case LOW -> "初步";
            case NEUTRAL -> "一般";
            case HIGH -> "较高";
            case VERY_HIGH -> "很高";
            default -> tier;
        };
    }

    /**
     * Applies a relationship change and returns the amount actually applied.
     *
     * <p>Negative trust is amplified. Regard normally does not fall; the policy may
     * explicitly allow a small exceptional loss when repeated disregard is evidenced.
     */
    public int apply(String dimension, int delta, boolean amplifyNegative) {
        return apply(dimension, delta, amplifyNegative, false);
    }

    /** Applies a policy-approved exceptional regard loss. */
    public int apply(String dimension, int delta, boolean amplifyNegative, boolean allowRegardLoss) {
        synchronized (values) {
            if (!values.containsKey(dimension) || delta == 0) return 0;
            if (REGARD.equals(dimension) && delta < 0 && !allowRegardLoss) return 0;

            int effective = delta;
            if (amplifyNegative && delta < 0) {
                effective = -Math.min(Math.abs(delta) * TRUST_LOSS_MULTIPLIER, MAX_STEP);
            }
            if (effective > MAX_STEP) effective = MAX_STEP;
            if (effective < -MAX_STEP) effective = -MAX_STEP;

            int before = get(dimension);
            int after = clamp(before + effective);
            values.put(dimension, after);
            return after - before;
        }
    }

    public int apply(String dimension, int delta) {
        return apply(dimension, delta, TRUST.equals(dimension), false);
    }

    /** Trust falls faster than it rises, but must always be able to recover. */
    private static final int TRUST_LOSS_MULTIPLIER = 3;
    /** Hard per-change cap, so no single event can swing a relationship. */
    private static final int MAX_STEP = 8;

    public static int clamp(int value) {
        return Math.max(MIN, Math.min(MAX, value));
    }

    /** True when nothing has been recorded yet (all dimensions still neutral). */
    public boolean isEmpty() {
        for (String dimension : DIMENSIONS) {
            if (get(dimension) != 0) return false;
        }
        return true;
    }
}
