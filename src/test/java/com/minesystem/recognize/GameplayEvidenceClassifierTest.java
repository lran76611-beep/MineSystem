package com.minesystem.recognize;

import com.minesystem.affinity.Affinity;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GameplayEvidenceClassifierTest {
    @Test void typedTierBucketsArePositiveNamespaceKindAndLevel() {
        assertNull(GameplayEvidenceClassifier.meaningfulToolTier("minecraft:stick", "tiered_tool", 0));
        assertNull(GameplayEvidenceClassifier.meaningfulToolTier("broken", "tiered_tool", 4));
        assertEquals("equipment:minecraft:tiered_tool:tier:3",
                GameplayEvidenceClassifier.meaningfulToolTier("minecraft:diamond_pickaxe", "tiered_tool", 3));
        assertEquals(GameplayEvidenceClassifier.meaningfulToolTier("minecraft:sword", "tiered_tool", 3),
                GameplayEvidenceClassifier.meaningfulToolTier("minecraft:pickaxe", "tiered_tool", 3));
        assertNotEquals(GameplayEvidenceClassifier.meaningfulToolTier("minecraft:sword", "tiered_tool", 3),
                GameplayEvidenceClassifier.meaningfulToolTier("minecraft:chestplate", "armor", 3));
        assertEquals("equipment:example:tiered_tool:tier:4",
                GameplayEvidenceClassifier.meaningfulToolTier("example:tool", "tiered_tool", 4));
    }
    @Test void armorSemanticTagsRequireOneExplicitOrderedTier() {
        assertEquals(2, GameplayEvidenceClassifier.semanticTierLevel(false, true, false, false));
        assertEquals(0, GameplayEvidenceClassifier.semanticTierLevel(false, false, false, false));
        assertEquals(0, GameplayEvidenceClassifier.semanticTierLevel(true, true, false, false));
    }
    @Test void onlyCompletedModUseQualifiesAndCraftUseShareNamespaceKey() {
        assertNull(GameplayEvidenceClassifier.successfulModUseNamespace("example:thing", false));
        assertNull(GameplayEvidenceClassifier.successfulModUseNamespace("minecraft:apple", true));
        assertEquals("example", GameplayEvidenceClassifier.successfulModUseNamespace("example:thing", true));
        Recognition crafted = Recognition.note("first_craft", "example:item", "", "crafted")
                .withAffinity(Affinity.CURIOSITY, 1).withAffinityEventId(Affinity.CURIOSITY, "mod:first:example");
        Recognition used = Recognition.note("first_mod_use", "example", "", "used")
                .withAffinity(Affinity.CURIOSITY, 1).withAffinityEventId(Affinity.CURIOSITY, "mod:first:example");
        assertEquals(crafted.affinityEventIds().get(Affinity.CURIOSITY), used.affinityEventIds().get(Affinity.CURIOSITY));
        assertEquals(Map.of(Affinity.CURIOSITY, "mod:first:example"), crafted.affinityEventIds());
    }
    @Test void workstationRequiresKnownRegistryIdOrExplicitBlockTag() {
        assertTrue(GameplayEvidenceClassifier.isWorkstation("minecraft:crafting_table", false));
        assertTrue(GameplayEvidenceClassifier.isWorkstation("example:machine", true));
        assertFalse(GameplayEvidenceClassifier.isWorkstation("example:machine", false));
        assertFalse(GameplayEvidenceClassifier.isWorkstation("example:workstation_like", false));
        assertTrue(GameplayEvidenceClassifier.successfulPlacement(false, true));
        assertFalse(GameplayEvidenceClassifier.successfulPlacement(true, true));
        assertFalse(GameplayEvidenceClassifier.successfulPlacement(false, false));
    }
    @Test void queuedWorkRequiresCurrentOwnerAndExactWorld() {
        UUID owner = UUID.randomUUID(); Object world = new Object();
        assertTrue(GameplayEvidenceClassifier.sameSession(owner, owner, world, world));
        assertFalse(GameplayEvidenceClassifier.sameSession(owner, UUID.randomUUID(), world, world));
        assertFalse(GameplayEvidenceClassifier.sameSession(owner, owner, world, new Object()));
        assertFalse(GameplayEvidenceClassifier.sameSession(owner, owner, null, null));
    }
}
