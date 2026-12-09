package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AffinityZeroNoopDedupeTest {
    @Test void negativeAtZeroIsNoopWithDurableDeduplicationAndNoMovement(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        AffinityEvent event = new AffinityEvent("zero-loss", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.TRUST, -1, "a loss at the floor");
        assertEquals(AffinityPolicy.Status.NO_CHANGE, AffinityPolicy.apply(state, event).status());
        assertEquals(0, state.affinity().get(Affinity.TRUST));
        assertEquals(0, state.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY, Affinity.TRUST, 0));
        assertTrue(state.saveMeta());
        CompanionState reloaded = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(reloaded, event).status());
        assertEquals(0, reloaded.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY, Affinity.TRUST, 0));
    }
}
