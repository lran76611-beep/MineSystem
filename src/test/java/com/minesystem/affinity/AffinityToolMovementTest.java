package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class AffinityToolMovementTest {
    @Test void aiToolChargesClampedActualMovementAtTheBoundary(@TempDir Path root) {
        CompanionState state = CompanionState.load(root.toFile());
        state.affinity().set(Affinity.FAMILIARITY, 88);
        for (int i = 0; i < 11; i++) assertTrue(AffinityPolicy.apply(state,
                new AffinityEvent("prior-" + i, AffinityPolicy.SOURCE_AI, Affinity.FAMILIARITY, 1, "fact")).changed());
        assertEquals(99, state.affinity().get(Affinity.FAMILIARITY));
        JsonObject args = new JsonObject(); args.addProperty("dimension", Affinity.FAMILIARITY);
        args.addProperty("delta", 5); args.addProperty("reason", "boundary fact"); args.addProperty("eventId", "boundary");
        assertTrue(new AffinityTools.Adjust().executeForState(state, args).startsWith("OK:"));
        assertEquals(100, state.affinity().get(Affinity.FAMILIARITY));
        assertEquals(12, state.affinityLog().sourceMovementSince(AffinityPolicy.SOURCE_AI, Affinity.FAMILIARITY,
                System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS));
    }
}
