package com.minesystem.conditions;

/**
 * Something the detection engine can check: a goal node's completion condition, or one
 * step of a quest.
 *
 * <p>Both already carried {@code {type, target, amount}} - this only names the shape, so
 * that there is one checker registry rather than two. Nothing about the stored JSON
 * changes; the fields stay where they are and are read through this interface.
 */
public interface ConditionSource {

    /** The kind of condition, as written in goal/persona/quest data. */
    String conditionType();

    /** What it applies to: an id, a {@code #tag}, or a recognised phrase. */
    String conditionTarget();

    /** How much of the target is needed; at least 1. */
    int conditionAmount();
}