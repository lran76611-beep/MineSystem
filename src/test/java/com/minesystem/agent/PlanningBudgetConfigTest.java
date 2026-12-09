package com.minesystem.agent;

import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlanningBudgetConfigTest {
    @Test void defaultsRangesZeroAndRuntimeConfigValuesMatchThePlanningContract() {
        assertFalse(AisysConfig.SPEC.isLoaded(), "do not replace a live Forge configuration");
        assertEquals(20, AisysConfig.PLANNING_WRAP_UP_ROUND.getDefault());
        assertEquals(30, AisysConfig.PLANNING_MAX_ROUNDS.getDefault());
        assertEquals(2, AisysConfig.PLANNING_MAX_ATTEMPTS.getDefault());
        assertRange("planning.wrap_up_round", 500);
        assertRange("planning.max_rounds", 500);
        assertRange("planning.max_attempts", 100);

        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        try {
            AisysConfig.SPEC.setConfig(config);
            assertEquals(20, AisysConfig.PLANNING_WRAP_UP_ROUND.get());
            assertEquals(30, AisysConfig.PLANNING_MAX_ROUNDS.get());
            assertEquals(2, AisysConfig.PLANNING_MAX_ATTEMPTS.get());

            config.set("planning.wrap_up_round", 0);
            config.set("planning.max_rounds", 0);
            config.set("planning.max_attempts", 0);
            AisysConfig.SPEC.correct(config);
            AisysConfig.SPEC.afterReload();
            assertEquals(0, AisysConfig.PLANNING_WRAP_UP_ROUND.get());
            assertEquals(0, AisysConfig.PLANNING_MAX_ROUNDS.get());
            assertEquals(0, AisysConfig.PLANNING_MAX_ATTEMPTS.get());

            config.set("planning.wrap_up_round", 500);
            config.set("planning.max_rounds", 500);
            config.set("planning.max_attempts", 100);
            AisysConfig.SPEC.correct(config);
            AisysConfig.SPEC.afterReload();
            assertEquals(500, AisysConfig.PLANNING_WRAP_UP_ROUND.get());
            assertEquals(500, AisysConfig.PLANNING_MAX_ROUNDS.get());
            assertEquals(100, AisysConfig.PLANNING_MAX_ATTEMPTS.get());

            config.set("planning.wrap_up_round", -1);
            config.set("planning.max_rounds", 501);
            config.set("planning.max_attempts", 101);
            AisysConfig.SPEC.correct(config);
            AisysConfig.SPEC.afterReload();
            assertTrue(AisysConfig.PLANNING_WRAP_UP_ROUND.get() >= 0
                    && AisysConfig.PLANNING_WRAP_UP_ROUND.get() <= 500);
            assertTrue(AisysConfig.PLANNING_MAX_ROUNDS.get() >= 0
                    && AisysConfig.PLANNING_MAX_ROUNDS.get() <= 500);
            assertTrue(AisysConfig.PLANNING_MAX_ATTEMPTS.get() >= 0
                    && AisysConfig.PLANNING_MAX_ATTEMPTS.get() <= 100);
        } finally {
            AisysConfig.SPEC.setConfig(null);
        }
    }

    private static void assertRange(String path, int maximum) {
        net.minecraftforge.common.ForgeConfigSpec.ValueSpec value = AisysConfig.SPEC.getSpec().get(path);
        assertFalse(value.test(-1));
        assertTrue(value.test(0));
        assertTrue(value.test(maximum));
        assertFalse(value.test(maximum + 1));
    }

    @Test void fallbackAndZeroSemanticsAreExplicitForTheActualRoundPredicates() {
        assertEquals(12, AgentLoop.planningLimit(() -> { throw new IllegalStateException("not loaded"); }, 12));
        assertEquals(18, AgentLoop.planningLimit(() -> { throw new LinkageError("config class unavailable"); }, 18));
        assertEquals(0, AgentLoop.planningLimit(() -> 0, 12));
        assertEquals(0, AgentLoop.planningLimit(() -> -1, 12));
        assertTrue(AgentLoop.planningWrapUp(12, 12));
        assertFalse(AgentLoop.planningWrapUp(500, 0));
        assertFalse(AgentLoop.planningRoundsExhausted(18, 18));
        assertTrue(AgentLoop.planningRoundsExhausted(19, 18));
        assertFalse(AgentLoop.planningRoundsExhausted(501, 0));
    }
}
