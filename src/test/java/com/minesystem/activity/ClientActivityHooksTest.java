package com.minesystem.activity;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClientActivityHooksTest {
    @Test void unreadyLocalLightIsUnknownAndDoesNotReadSkyVisibility() {
        java.util.function.BooleanSupplier unexpectedRead = () -> { throw new AssertionError("unready light queried"); };
        assertEquals(ActivityEnvironmentSample.Sky.NOT_APPLICABLE,
                ClientActivityHooks.skyStatus(false, false, unexpectedRead));
        assertEquals(ActivityEnvironmentSample.Sky.NOT_APPLICABLE,
                ClientActivityHooks.skyStatus(false, true, unexpectedRead));
        assertEquals(ActivityEnvironmentSample.Sky.UNKNOWN,
                ClientActivityHooks.skyStatus(true, false, unexpectedRead));
        assertEquals(ActivityEnvironmentSample.Sky.VISIBLE,
                ClientActivityHooks.skyStatus(true, true, () -> true));
        assertEquals(ActivityEnvironmentSample.Sky.OBSTRUCTED,
                ClientActivityHooks.skyStatus(true, true, () -> false));
    }

    @Test void environmentCadenceAndInterruptionsAreIndependentOfLegacyRegions() {
        var gaps = new java.util.concurrent.atomic.AtomicInteger();
        var sampler = new ClientActivityHooks.EnvironmentSampler(gaps::incrementAndGet);
        assertTrue(sampler.sample(10_000));
        assertFalse(sampler.due(14_999));
        assertTrue(sampler.due(15_000));
        assertFalse(sampler.sample(15_000));
        assertTrue(sampler.sample(40_000));
        assertEquals(1, gaps.get());
        sampler.pause();
        assertEquals(2, gaps.get());
        assertTrue(sampler.sample(45_000));
        assertTrue(sampler.sample(44_000));
        assertEquals(3, gaps.get());
        sampler.reset();
        assertTrue(sampler.sample(100_000));
    }

    @Test void runtimeUsesNewHistoryOnlyAndSamplesLoadedOwnerEnvironment() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/minesystem/activity/ClientActivityHooks.java"));
        String runtime = source.substring(0, source.indexOf("static final class Sampler"));
        assertTrue(runtime.contains("ActivityHistoryController.observeEnvironment"));
        assertTrue(runtime.contains("player.getOnPos()"));
        assertTrue(runtime.contains("minecraft.level.hasChunkAt(position)"));
        assertTrue(runtime.contains("minecraft.level.canSeeSky(skyPosition)"));
        assertTrue(runtime.contains("skyChunk != null && skyChunk.isLightCorrect()"));
        assertTrue(runtime.contains("net.minecraft.world.level.chunk.ChunkStatus.FULL, false"));
        assertTrue(runtime.contains("StructureStatus.UNKNOWN"));
        assertFalse(runtime.contains("ClientActivityController.observe("));
        assertFalse(runtime.contains("ClientActivityController.update("));
        assertFalse(runtime.contains("SAMPLER.sample(subject"));
    }
    @Test void activationBaselineAndFailedOrInventoryTransitionsAreNotNewOpenings() {
        Object inventory = new Object(), menu = new Object(), next = new Object();
        assertFalse(ClientActivityHooks.confirmedMenuTransition(null, menu, inventory));
        assertFalse(ClientActivityHooks.confirmedMenuTransition(menu, menu, inventory));
        assertFalse(ClientActivityHooks.confirmedMenuTransition(menu, inventory, inventory));
        assertFalse(ClientActivityHooks.confirmedMenuTransition(menu, null, inventory));
        assertTrue(ClientActivityHooks.confirmedMenuTransition(inventory, menu, inventory));
        assertTrue(ClientActivityHooks.confirmedMenuTransition(menu, next, inventory));
    }

    @Test void onlyContinuousSameRegionSamplesCreditObservedTime() {
        var sampler = new ClientActivityHooks.Sampler();
        assertTrue(sampler.due(10_000));
        assertEquals(0, sampler.sample("region-a", 10_000).amount());
        assertFalse(sampler.due(14_999));
        assertTrue(sampler.due(15_000));
        ActivityEvent continuous = sampler.sample("region-a", 15_000);
        assertEquals(5_000, continuous.amount());
        assertEquals(10_000, continuous.firstAt());
        assertEquals(ActivityEvent.Source.CLIENT, continuous.source());
        assertEquals(0, sampler.sample("region-b", 20_000).amount(), "a jump does not prove where the interval was spent");
        assertEquals(0, sampler.sample("region-b", 90_000).amount(), "sampling gaps are not observed activity");
    }

    @Test void pauseResetAndClockRollbackDoNotInventDuration() {
        var sampler = new ClientActivityHooks.Sampler();
        sampler.sample("region", 50_000);
        sampler.reset();
        assertEquals(0, sampler.sample("region", 100_000).amount());
        assertTrue(sampler.due(40_000));
        assertEquals(0, sampler.sample("region", 40_000).amount());
        assertEquals(5_000, sampler.sample("region", 45_000).amount());
    }

    @Test void explorationUsesCoarseRegionsAndPreservesDimensionAndBiome() {
        String a = ClientActivityHooks.explorationSubject("minecraft:overworld", "minecraft:plains", 1, 127);
        assertEquals(a, ClientActivityHooks.explorationSubject("minecraft:overworld", "minecraft:plains", 126, 1));
        assertNotEquals(a, ClientActivityHooks.explorationSubject("minecraft:overworld", "minecraft:plains", 128, 1));
        assertNotEquals(a, ClientActivityHooks.explorationSubject("minecraft:the_nether", "minecraft:plains", 1, 127));
        assertNotEquals(a, ClientActivityHooks.explorationSubject("minecraft:overworld", "minecraft:forest", 1, 127));
        assertTrue(ClientActivityHooks.explorationSubject("d", "b", -1, -129).endsWith("区域:-1,-2"));
        assertFalse(a.contains("127"));
    }

    @Test void samplingInterruptionsReachSnapshotsAndSummary() {
        for (boolean pause : new boolean[]{false, true}) {
            var accumulator = new ActivityAccumulator(10_000);
            var sampler = new ClientActivityHooks.Sampler(accumulator::markIncomplete);
            accumulator.add(sampler.sample("region", 10_000), 10_000);
            assertFalse(accumulator.snapshot(10_000).incomplete());
            if (pause) sampler.pause();
            ActivityEvent after = sampler.sample("region", 90_000);
            accumulator.add(after, 90_000);
            assertEquals(0, after.amount());
            ActivitySnapshot snapshot = accumulator.snapshot(90_000);
            assertTrue(snapshot.incomplete(), pause ? "pause must report coverage gap" : "long sampling gap must report coverage gap");
            assertTrue(ActivitySummary.render(snapshot, null, 90_000, false, false).contains("采样缺口"));
        }
    }

    @Test void sharedRecordsRejectMalformedValuesButAllowPairedUnicode() {
        assertDoesNotThrow(() -> new ActivityEvent(ActivityEvent.Kind.OPEN, "mod:😀", 1, 2, 0, 1, ActivityEvent.Source.CLIENT));
        for (String bad : new String[]{"", "bad\nsubject", "bad\uD800", "x".repeat(193)})
            assertThrows(IllegalArgumentException.class, () -> new ActivityEvent(ActivityEvent.Kind.OPEN, bad, 1, 2, 0, 1, ActivityEvent.Source.CLIENT));
        assertThrows(IllegalArgumentException.class, () -> new ActivityEvent(ActivityEvent.Kind.OPEN, "a", 2, 1, 0, 1, ActivityEvent.Source.CLIENT));
        assertThrows(IllegalArgumentException.class, () -> new ActivityEvent(ActivityEvent.Kind.OPEN, "a", 1, 2, 0, 0, ActivityEvent.Source.CLIENT));
        assertThrows(IllegalArgumentException.class, () -> new ActivityEvent(ActivityEvent.Kind.OPEN, "a", 1, 2, ActivityEvent.MAX_COUNT + 1, 1, ActivityEvent.Source.CLIENT));
    }
}
