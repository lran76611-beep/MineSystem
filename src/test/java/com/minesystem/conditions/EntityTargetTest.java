package com.minesystem.conditions;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityTargetTest {
    @Test void explicitEntityIdsAndBarePathsHaveDistinctMatchingRules() {
        ResourceLocation naga = new ResourceLocation("twilightforest", "naga");
        ResourceLocation vanillaNaga = new ResourceLocation("minecraft", "naga");
        ResourceLocation segment = new ResourceLocation("twilightforest", "naga_segment");

        assertTrue(Targets.matchesEntityId(naga, "twilightforest:naga"));
        assertTrue(Targets.matchesEntityId(naga, "naga"));
        assertFalse(Targets.matchesEntityId(naga, "minecraft:naga"));
        assertFalse(Targets.matchesEntityId(vanillaNaga, "twilightforest:naga"));
        assertFalse(Targets.matchesEntityId(segment, "naga"));
        assertFalse(Targets.matchesEntityId(naga, "#minecraft:hostile"));
    }

    @Test void namespacedBiomeIdsAreExactButUnqualifiedFragmentsRemainSupported() {
        assertTrue(Targets.matchesBiomeId("minecraft:plains", "minecraft:plains"));
        assertFalse(Targets.matchesBiomeId("minecraft:old_growth_pine_taiga", "minecraft:taiga"));
        assertTrue(Targets.matchesBiomeId("minecraft:old_growth_pine_taiga", "taiga"));
        assertFalse(Targets.matchesBiomeId("twilightforest:enchanted_forest", "minecraft:forest"));
    }
}
