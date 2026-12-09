package com.minesystem.conditions;

/**
 * How an observation merges with the progress already recorded.
 *
 * <p>The distinction is not cosmetic: it decides what happens to stored progress when the
 * world stops agreeing with it. "Have 64 stone" must not roll back because the player spent
 * the stone. "Kill 10 zombies" has no state to observe at all - nothing in the world says
 * how many zombies have been killed - so it can only ever move forward. "Have been to the
 * nether" is a fact that, once true, stays true.
 *
 * <p>This is what lets one engine serve both goal nodes and quest steps without either of
 * them re-implementing "what does this number mean".
 */
public enum ConditionKind {

    /** How much the player has right now; progress keeps the highest reached. */
    STATE,

    /** How many times something happened; progress grows by whatever each event credits. */
    COUNTER,

    /** Whether something has happened at all. */
    FLAG
}