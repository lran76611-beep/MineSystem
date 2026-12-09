package com.minesystem.activity;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ActivityEnvironmentSampleTest {
    private ActivityEnvironmentSample sample(long time, String dimension, String biome, double x, String foot,
                                             ActivityEnvironmentSample.StructureStatus status, List<String> structures) {
        return new ActivityEnvironmentSample(time, dimension, biome, x, 64, -1, foot,
                ActivityEnvironmentSample.Sky.VISIBLE, status, structures, ActivityEvent.Source.CLIENT, false);
    }
    @Test void sampleCopiesSortsAndFreezesStructureIds() {
        List<String> ids = new ArrayList<>(List.of("minecraft:village_plains", "minecraft:stronghold"));
        var value = sample(10, "minecraft:overworld", "minecraft:plains", 1, "minecraft:stone",
                ActivityEnvironmentSample.StructureStatus.KNOWN, ids);
        ids.clear();
        assertEquals(List.of("minecraft:stronghold", "minecraft:village_plains"), value.structures());
        assertThrows(UnsupportedOperationException.class, () -> value.structures().add("minecraft:igloo"));
        assertEquals(20, value.at(20).observedAt());
        assertEquals(10, value.observedAt());
        assertTrue(value.withDiscontinuity(true).discontinuity());
        assertFalse(value.discontinuity());
    }
    @Test void invalidCoordinatesTimesIdsAndUnknownCoverageAreRejected() {
        for (double x : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 30_000_001, -30_000_001})
            assertThrows(IllegalArgumentException.class, () -> sample(1, "minecraft:overworld", "unknown", x, "unknown",
                    ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of()));
        assertThrows(IllegalArgumentException.class, () -> sample(-1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of()));
        for (String id : new String[]{"unknown", "", "MINECRAFT:stone", "minecraft:bad\n", "a".repeat(193), "m:\uD800"})
            assertThrows(IllegalArgumentException.class, () -> sample(1, id, "unknown", 0, "unknown",
                    ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of()));
        assertThrows(IllegalArgumentException.class, () -> sample(1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of("minecraft:stronghold")));
        assertThrows(IllegalArgumentException.class, () -> sample(1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("m:a", "m:a")));
        assertThrows(IllegalArgumentException.class, () -> sample(1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.PARTIAL, java.util.stream.IntStream.range(0, 17).mapToObj(i -> "m:s" + i).toList()));
    }
    @Test void unknownAndNoRegisteredStructureAreDifferentFacts() {
        var unknown = sample(1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of());
        var checkedEmpty = sample(1, "minecraft:overworld", "unknown", 0, "unknown",
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of());
        assertNotEquals(unknown.structureStatus(), checkedEmpty.structureStatus());
        assertThrows(NullPointerException.class, () -> new ActivityEnvironmentSample(0, "m:d", "unknown", 0, 0, 0,
                "unknown", null, ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of(), ActivityEvent.Source.CLIENT, false));
    }
}
