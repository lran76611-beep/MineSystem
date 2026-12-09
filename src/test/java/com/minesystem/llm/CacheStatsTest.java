package com.minesystem.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The number the hover shows.
 *
 * <p>Two ways to get it wrong, and both are quiet. The denominator can be the prompt size instead of
 * the pair the provider billed against, which under-reports a cache that is working; or a source
 * that says nothing can be read as a source that missed, which reports a broken cache where there is
 * only silence. A third is a rate printed as a whole number, which hides the step a change makes -
 * so one decimal is asserted too.
 */
class CacheStatsTest {

    private static LlmClient.Usage reported(int prompt, int cached, int miss) {
        return new LlmClient.Usage(prompt, 10, cached, miss);
    }

    @Test
    void theRateIsComputedOverWhatWasBilled() {
        CacheStats stats = new CacheStats();
        stats.record(reported(1000, 900, 100));
        stats.record(reported(2000, 1000, 1000));

        assertEquals(2, stats.rounds());
        assertEquals(1900, stats.cached());
        assertEquals(1100, stats.miss());
        assertEquals(3000, stats.prompt());
        assertEquals(1900.0 / 3000.0, stats.hitRate(), 1e-9);
        assertEquals(0.5, stats.lastHitRate(), 1e-9, "the last round, not the average");
    }

    @Test
    void aSourceThatReportsNothingLeavesTheRateUnknown() {
        CacheStats stats = new CacheStats();
        stats.record(new LlmClient.Usage(2235, 98, -1, -1));

        assertEquals(1, stats.rounds(), "the request still happened");
        assertEquals(2235, stats.prompt());
        assertFalse(stats.cacheReported());
        assertEquals(-1, stats.hitRate(), "unknown must not be a number");
        assertEquals(-1, stats.lastHitRate());
        assertEquals("", CacheStats.percent(stats.hitRate()), "and must not print as 0.0");
    }

    @Test
    void aRoundWithNoAccountingAtAllChangesNothing() {
        CacheStats stats = new CacheStats();
        stats.record(LlmClient.Usage.NONE);
        stats.record(null);

        assertEquals(0, stats.rounds());
        assertFalse(stats.cacheReported());
        assertEquals("", CacheStats.percent(stats.hitRate()));
    }

    @Test
    void silenceAfterAReportedRoundDoesNotEraseTheLastRate() {
        // A source does not change whether it reports a cache halfway through a conversation, so a
        // blank must not be shown where the previous round had a number.
        CacheStats stats = new CacheStats();
        stats.record(reported(1000, 800, 200));
        stats.record(new LlmClient.Usage(500, 20, -1, -1));

        assertEquals(0.8, stats.hitRate(), 1e-9, "the reported round still counts");
        assertEquals(0.8, stats.lastHitRate(), 1e-9);
        assertTrue(stats.cacheReported());
    }

    @Test
    void explicitZeroHitAndMissIsARealZero() {
        CacheStats stats = new CacheStats();
        stats.record(reported(0, 0, 0));

        assertTrue(stats.cacheReported());
        assertEquals(0.0, stats.hitRate(), 1e-9);
        assertEquals("0.0", CacheStats.percent(stats.hitRate()));
    }

    @Test
    void resetForgetsTheOtherConversation() {
        CacheStats stats = new CacheStats();
        stats.record(reported(1000, 900, 100));

        stats.reset();

        assertEquals(0, stats.rounds());
        assertEquals(0, stats.prompt());
        assertFalse(stats.cacheReported());
        assertEquals(-1, stats.hitRate());
    }

    @Test
    void aRateIsShownWithOneDecimal() {
        assertEquals("89.3", CacheStats.percent(0.8932));
        assertEquals("100.0", CacheStats.percent(1.0));
        assertEquals("0.0", CacheStats.percent(0.0), "a real zero is a number, unlike an unknown");
        assertEquals("0.1", CacheStats.percent(0.0005), "rounded, not truncated");
        assertEquals("", CacheStats.percent(-1));
    }
}
