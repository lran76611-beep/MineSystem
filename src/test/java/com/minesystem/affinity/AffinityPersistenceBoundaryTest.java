package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AffinityPersistenceBoundaryTest {
    @Test void saturatedFactRemainsConsumedAfterReload(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.CLOSENESS, 100);
        AffinityEvent event = new AffinityEvent("at-ceiling", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.CLOSENESS, 1, "one actual fact");
        assertEquals(AffinityPolicy.Status.NO_CHANGE, AffinityPolicy.apply(state, event).status());
        assertTrue(state.affinityLog().all().isEmpty());
        CompanionState loaded = CompanionState.load(root.toFile());
        loaded.affinity().set(Affinity.CLOSENESS, 90);
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(loaded, event).status());
        assertEquals(90, loaded.affinity().get(Affinity.CLOSENESS));
    }

    @Test void saturatedFactRollsBackWhenItsDedupeCannotPersist(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.CLOSENESS, 100);
        assertTrue(state.saveMeta());
        CompanionState readOnly = CompanionState.loadReadOnly(root.toFile(), root.getFileName().toString(), "observer");
        AffinityEvent event = new AffinityEvent("at-ceiling", AffinityPolicy.SOURCE_GAMEPLAY,
                Affinity.CLOSENESS, 1, "one actual fact");
        assertEquals(AffinityPolicy.Status.UNAVAILABLE, AffinityPolicy.apply(readOnly, event).status());
        assertFalse(readOnly.affinityLog().containsEvent(event.eventId(), event.dimension()));
        assertEquals(100, readOnly.affinity().get(Affinity.CLOSENESS));
    }

    @Test void clampedBossFactDoesNotConsumeOrdinaryQuotaIncludingLegacyLedgerRebuild(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.REGARD, 98);
        AffinityEvent event = new AffinityEvent("recognition:milestone:minecraft:wither",
                AffinityPolicy.SOURCE_GAMEPLAY, Affinity.REGARD, 8, "actual boss kill");
        assertEquals(2, AffinityPolicy.apply(state, event).applied());
        assertEquals(0, state.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY, Affinity.REGARD, 0));
        CompanionState loaded = CompanionState.load(root.toFile());
        AffinityLog rebuilt = new AffinityLog();
        rebuilt.restore(loaded.affinityLog().all());
        assertEquals(0, rebuilt.sourceMovementSince(AffinityPolicy.SOURCE_GAMEPLAY, Affinity.REGARD, 0));
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(loaded, event).status());
    }

    @Test void expiredMovementAllowsNewFactButNeverReplaysRejectedFact(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("full", AffinityPolicy.SOURCE_GOAL, Affinity.CURIOSITY, 3, "fact")).status());
        AffinityEvent rejected = new AffinityEvent("old-rejected", AffinityPolicy.SOURCE_QUEST,
                Affinity.CURIOSITY, 1, "fact");
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state, rejected).status());
        state.affinityLog().restoreSourceMovements(List.of(new AffinityLog.SourceMovement(
                System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS - 1000,
                AffinityPolicy.SOURCE_GAMEPLAY, Affinity.CURIOSITY, 3)));
        assertTrue(state.saveMeta());
        CompanionState loaded = CompanionState.load(root.toFile());
        assertEquals(AffinityPolicy.Status.DUPLICATE, AffinityPolicy.apply(loaded, rejected).status());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(loaded,
                new AffinityEvent("new", AffinityPolicy.SOURCE_GAMEPLAY, Affinity.CURIOSITY, 1, "new fact")).status());
    }

    @Test void negativeAndPositiveTrustConsumeAbsoluteCombinedQuota(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.TRUST, 8);
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state,
                new AffinityEvent("amplified-over", AffinityPolicy.SOURCE_GAMEPLAY, Affinity.TRUST, -2, "fact")).status());
        assertEquals(8, state.affinity().get(Affinity.TRUST));
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("loss", AffinityPolicy.SOURCE_GAMEPLAY, Affinity.TRUST, -1, "fact")).status());
        assertEquals(5, state.affinity().get(Affinity.TRUST));
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("gain", AffinityPolicy.SOURCE_QUEST, Affinity.TRUST, 1, "fact")).status());
        assertEquals(AffinityPolicy.Status.REJECTED, AffinityPolicy.apply(state,
                new AffinityEvent("over", AffinityPolicy.SOURCE_GOAL, Affinity.TRUST, 1, "fact")).status());
        assertEquals(AffinityPolicy.Status.APPLIED, AffinityPolicy.apply(state,
                new AffinityEvent("ai-independent", AffinityPolicy.SOURCE_AI, Affinity.TRUST, 1, "fact")).status());
    }
}
