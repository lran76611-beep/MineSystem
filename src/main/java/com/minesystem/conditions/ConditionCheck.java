package com.minesystem.conditions;

import net.minecraft.world.entity.player.Player;

/**
 * One kind of condition, and its own way of being detected.
 *
 * <p>Deliberately the shape FTB Quests gives its tasks: the type owns the check, rather
 * than one central switch knowing about every kind (see {@code Task.submitTask} and
 * {@code autoSubmitOnPlayerTick} in refs/FTB-Quests). Adding a kind means adding one entry
 * to {@link Checks}, not editing the trackers that consume them.
 *
 * <p>The two halves are mutually exclusive. A counter cannot be polled - nothing in the
 * world reports how many times something happened - and a state cannot be credited from an
 * event, because an event says what changed, not what the player now holds.
 */
public interface ConditionCheck {

    /** Stable id, as written in goal/quest data. */
    String id();

    ConditionKind kind();

    /**
     * Seconds between polls of the world, or 0 for a kind that is only learned from
     * events. Kept coarse on purpose: this runs on the client thread while the player
     * plays, so a poll is something to spend carefully.
     */
    default int pollSeconds() {
        return 0;
    }

    /** What the world says right now. Only meaningful for {@code STATE} and {@code FLAG}. */
    default long observe(Player player, String target) {
        return 0;
    }

    /**
     * True when this kind is advanced by gameplay events. Counters can only be learned
     * that way; a flag normally is polled, but one that has a dedicated event - an
     * advancement being earned - says so here instead of being asked every second.
     */
    default boolean eventDriven() {
        return kind() == ConditionKind.COUNTER;
    }

    /**
     * What one gameplay event is worth. Only meaningful for {@code COUNTER} kinds, and
     * the reason a craft of 4 planks credits 4 rather than 1.
     */
    default long credit(Object event, Player player, String target) {
        return 0;
    }
}