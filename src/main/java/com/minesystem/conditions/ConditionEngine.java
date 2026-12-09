package com.minesystem.conditions;

import net.minecraft.world.entity.player.Player;

/**
 * The one place a condition's progress is decided.
 *
 * <p>Both consumers - goal nodes and quest steps - store a number per condition, and this
 * is what that number becomes when the world or an event speaks. Keeping it here is what
 * stops the two from drifting apart: the rule for "have 64 stone" is written once.
 *
 * <p>The merge depends on {@link ConditionKind}, which is the whole reason the kind exists:
 *
 * <ul>
 *   <li>{@code STATE} - the highest count ever seen wins, so spending the items later
 *       cannot take a step back;</li>
 *   <li>{@code COUNTER} - progress grows by what the event credits, and nothing else;</li>
 *   <li>{@code FLAG} - once true, true.</li>
 * </ul>
 */
public final class ConditionEngine {

    private ConditionEngine() {
    }

    /** What the world says about a condition right now; 0 for kinds that are event-only. */
    public static long observed(String type, String target, Player player) {
        return Checks.of(type).observe(player, target);
    }

    /** What one gameplay event is worth for a condition. */
    public static long credited(String type, String target, Object event, Player player) {
        return Checks.of(type).credit(event, player, target);
    }

    /**
     * The progress to store after a pass.
     *
     * @param stored   what was recorded before
     * @param observed what the world says now (0 when this pass had nothing to observe)
     * @param credited what events in this pass were worth
     */
    public static long merge(String type, long stored, long observed, long credited) {
        long base = Math.max(0L, stored);
        return switch (Checks.of(type).kind()) {
            case STATE -> Math.max(base, Math.max(0L, observed));
            case COUNTER -> base + Math.max(0L, credited);
            case FLAG -> Math.max(base, Math.max(0L, observed) > 0 || credited > 0 ? 1L : 0L);
        };
    }

    /** True when this condition is met by the given progress. */
    public static boolean satisfied(String type, int amount, long progress) {
        if (!Checks.isDetected(type)) return false;
        return progress >= Math.max(1, amount);
    }

    /** True when a condition of this type can be learned from a gameplay event. */
    public static boolean wantsEvent(String type) {
        return Checks.isEventDriven(Checks.of(type));
    }

    /**
     * Whether a poll would tell us anything. Counters answer no: nothing in the world
     * reports how many zombies have been killed, so polling them is pure cost.
     */
    public static boolean worthPolling(String type) {
        ConditionCheck check = Checks.of(type);
        return check.pollSeconds() > 0 && !check.eventDriven();
    }

    /** Starts a detection pass, so repeated questions about one item are asked once. */
    public static void beginPass() {
        Targets.beginPass();
    }
}