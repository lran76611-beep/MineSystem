package com.minesystem.llm;

import java.util.Locale;

/**
 * What the provider's cache has done for this conversation, accumulated round by round.
 *
 * <p>Kept out of the loop and out of the screen so the arithmetic can be tested on its own: the
 * number the player sees is the share of billed prompt tokens that came from cache, and a wrong
 * denominator makes a working cache look broken or hides a broken one. The denominator is the
 * provider's own pair - {@code cached + miss} - because those are the two numbers it charges
 * against, and a source that reports neither leaves the rate unknown rather than zero.
 *
 * <p>Both a cumulative and a last-round rate are kept. The cumulative one is what the arrangement
 * is judged by; the last round's is what shows a compaction, a changed persona or a fresh goal line
 * the moment it costs something.
 */
public final class CacheStats {

    // Written on the agent thread and read on the render thread when the hover is drawn, so every
    // accessor is synchronized: a non-volatile long or double may be read half-updated, which here
    // would print a rate assembled from two different rounds. Cheap - one uncontended lock per
    // request, and one per hover.
    private int rounds;
    private int cacheRounds;
    private long prompt;
    private long cached;
    private long miss;
    private double lastRate = -1;

    /** Folds one round's accounting in. A round that reported nothing changes nothing. */
    public synchronized void record(LlmClient.Usage usage) {
        if (usage == null || !usage.reported()) return;
        rounds++;
        prompt += usage.prompt();
        if (!usage.cacheReported()) return;
        cacheRounds++;
        cached += usage.cached();
        miss += usage.miss();
        // Kept, not cleared, when a later round says nothing: an endpoint does not change whether it
        // reports a cache halfway through a conversation, and blanking the number would look like a
        // miss rather than like silence.
        lastRate = usage.hitRate();
    }

    /**
     * Forgets everything.
     *
     * <p>Called when the loop is pointed at another world's conversation: a cache belongs to one
     * prompt in one conversation, and averaging two of them would describe neither.
     */
    public synchronized void reset() {
        rounds = 0;
        cacheRounds = 0;
        prompt = 0;
        cached = 0;
        miss = 0;
        lastRate = -1;
    }

    /** Rounds that reported anything at all, which is every request against a cooperating source. */
    public synchronized int rounds() {
        return rounds;
    }

    /** Prompt tokens billed over those rounds. */
    public synchronized long prompt() {
        return prompt;
    }

    /** Tokens served from the provider's cache. */
    public synchronized long cached() {
        return cached;
    }

    /** Tokens charged at full price. */
    public synchronized long miss() {
        return miss;
    }

    /** True once a source that reports cache hits has answered at least once. */
    public synchronized boolean cacheReported() {
        return cacheRounds > 0;
    }

    public synchronized double hitRate() {
        if (!cacheReported()) return -1;
        if (cached + miss == 0) return 0.0;
        return (double) cached / (cached + miss);
    }

    /** The last round that reported a cache, or -1. */
    public synchronized double lastHitRate() {
        return cacheRounds > 0 ? lastRate : -1;
    }

    /**
     * One decimal of a rate, for display: {@code 0.8932} becomes {@code "89.3"}.
     *
     * <p>An unknown rate is the empty string rather than {@code "0.0"}, so a caller cannot print a
     * miss where the source simply said nothing.
     */
    public static String percent(double rate) {
        if (rate < 0) return "";
        return String.format(Locale.ROOT, "%.1f", rate * 100);
    }
}
