package com.minesystem.world;

import com.minesystem.affinity.Affinity;
import com.minesystem.state.CompanionState;

import java.util.List;

/**
 * The facts that come from the companion's own state rather than from the world.
 *
 * <p>Separate from the providers because it is never contributed by another mod —
 * it is this mod's own record, and giving it the same registration interface would
 * invite two sources of truth for the same numbers.
 */
final class CompanionFacts {

    private CompanionFacts() {
    }

    /** A short block describing the relationship and the most recent notes, or "". */
    static String describe(CompanionState state) {
        if (state == null) return "";
        StringBuilder sb = new StringBuilder();

        Affinity affinity = state.effectiveAffinity();
        if (affinity != null) {
            sb.append("相处概况：");
            List<String> notes = new java.util.ArrayList<>();
            for (String dimension : Affinity.DIMENSIONS) {
                notes.add(label(dimension) + label4Tier(affinity.tier(dimension)));
            }
            sb.append(String.join("，", notes)).append('\n');
        }

        if (state.journal() != null) {
            List<String> recent = state.journal().recentLines(4);
            if (!recent.isEmpty()) {
                sb.append("你最近记下的：");
                sb.append(String.join("；", recent)).append('\n');
            }
        }
        return sb.toString();
    }

    private static String label(String dimension) {
        return Affinity.dimensionLabel(dimension);
    }

    private static String label4Tier(String tier) {
        return Affinity.tierLabel(tier);
    }
}
