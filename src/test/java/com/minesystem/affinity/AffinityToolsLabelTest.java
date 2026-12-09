package com.minesystem.affinity;

import com.minesystem.agent.PromptBuilder;
import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AffinityToolsLabelTest {
    @Test void queryToolRendersSharedLabelsWithoutScores(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.REGARD, 55);
        String rendered = AffinityTools.Query.render(state);
        assertTrue(rendered.contains("认可：较高"));
        assertTrue(rendered.contains("亲近：刚开始"));
        assertFalse(rendered.contains("55"));
        assertFalse(rendered.contains("敬重"));
    }

    @Test void migrationAuditNeverLeaksIntoPromptOrToolAndDoesNotCountAsMovement(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.TRUST, 55);
        state.affinityLog().recordLegacyFloorMigration(java.util.Map.of(Affinity.TRUST, -987));
        state.affinityLog().record(Affinity.TRUST, 1, "a real event", "gameplay", "real-event", 55, 56);
        String situation = PromptBuilder.situation(null, null, java.util.List.of(), state.affinityLog());
        String query = AffinityTools.Query.render(state);
        assertTrue(situation.contains("信任"));
        assertTrue(query.contains("信任：较高"));
        for (String rendered : new String[]{situation, query}) {
            assertFalse(rendered.contains("Legacy affinity"));
            assertFalse(rendered.contains("-987"));
            assertFalse(rendered.contains("55"));
            assertFalse(rendered.contains("56"));
        }
        assertEquals(1, state.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.TRUST, 0), "only the real event counts toward gameplay movement");
    }
}
