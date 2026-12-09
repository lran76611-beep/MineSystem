package com.minesystem.server;

import com.minesystem.activity.ActivityEnvironmentSample;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityEnvironmentCollectorTest {
    @Test void footAndSkyReadsUseLoadedLandingBlockAndEyeLevelLightSemantics() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/server/ActivityEnvironmentCollector.java"));
        assertTrue(source.contains("BlockPos foot = player.getOnPos()"));
        assertTrue(source.contains("footChunk.getBlockState(foot)"));
        assertTrue(source.contains("chunks.getChunkNow(foot.getX() >> 4, foot.getZ() >> 4)"));
        assertTrue(source.contains("player.getEyeY()"));
        assertTrue(source.contains("!chunk.isLightCorrect()"));
        assertTrue(source.contains("level.canSeeSky(position)"));
        assertFalse(source.contains("WORLD_SURFACE"));
        assertFalse(source.contains("current.getBlockState(position)"));
    }
    @Test void anActuallyCheckedEmptyReferenceSetIsKnownEmpty() {
        ActivityEnvironmentCollector.StructureScan empty =
                ActivityEnvironmentCollector.scanStructureReferences(List.of(), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.KNOWN, empty.status());
        assertTrue(empty.structures().isEmpty());

        ActivityEnvironmentCollector.StructureScan checkedNonMatches =
                ActivityEnvironmentCollector.scanStructureReferences(List.of(
                        reference("minecraft:village_plains", true, true, false)), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.KNOWN, checkedNonMatches.status());
        assertTrue(checkedNonMatches.structures().isEmpty());
    }

    @Test void loadedRegisteredRangesContainingThePointAreUniqueAndSorted() {
        ActivityEnvironmentCollector.StructureScan scan = ActivityEnvironmentCollector.scanStructureReferences(List.of(
                reference("minecraft:village_plains", true, true, true),
                reference("minecraft:desert_pyramid", true, true, true),
                reference("minecraft:village_plains", true, true, true),
                reference("minecraft:stronghold", true, true, false)), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.KNOWN, scan.status());
        assertEquals(List.of("minecraft:desert_pyramid", "minecraft:village_plains"), scan.structures());
    }

    @Test void unresolvedUnloadedOrInvalidStartsNeverBecomeKnownEmpty() {
        ActivityEnvironmentCollector.StructureScan unloaded = ActivityEnvironmentCollector.scanStructureReferences(List.of(
                reference("minecraft:village_plains", false, false, false)), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL, unloaded.status());
        assertTrue(unloaded.structures().isEmpty());

        ActivityEnvironmentCollector.StructureScan mixed = ActivityEnvironmentCollector.scanStructureReferences(List.of(
                reference("minecraft:desert_pyramid", true, true, true),
                reference("minecraft:village_plains", false, false, false)), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL, mixed.status());
        assertEquals(List.of("minecraft:desert_pyramid"), mixed.structures());

        ActivityEnvironmentCollector.StructureScan unregistered = ActivityEnvironmentCollector.scanStructureReferences(List.of(
                reference(null, true, true, false), reference("bad ID", true, true, false),
                reference("x".repeat(ActivityEnvironmentSample.MAX_ID + 1) + ":path", true, true, true)), false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL, unregistered.status());
        assertEquals(ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                ActivityEnvironmentCollector.scanStructureReferences(null, false).status());
    }

    @Test void allCandidateAndOutputBoundsProduceExplicitPartialCoverage() {
        List<ActivityEnvironmentCollector.StructureReference> tooManyReferences = new ArrayList<>();
        for (int i = 0; i < ActivityEnvironmentCollector.MAX_STRUCTURE_REFERENCES + 1; i++)
            tooManyReferences.add(reference("test:structure_" + i, true, true, false));
        ActivityEnvironmentCollector.StructureScan overflow =
                ActivityEnvironmentCollector.scanStructureReferences(tooManyReferences, false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL, overflow.status());
        assertTrue(overflow.structures().isEmpty());

        List<ActivityEnvironmentCollector.StructureReference> tooManyMatches = new ArrayList<>();
        for (int i = 0; i < ActivityEnvironmentSample.MAX_STRUCTURES + 1; i++)
            tooManyMatches.add(reference("test:structure_" + i, true, true, true));
        ActivityEnvironmentCollector.StructureScan capped =
                ActivityEnvironmentCollector.scanStructureReferences(tooManyMatches, false);
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL, capped.status());
        assertEquals(ActivityEnvironmentSample.MAX_STRUCTURES, capped.structures().size());
        assertEquals(tooManyMatches.stream().map(ActivityEnvironmentCollector.StructureReference::id)
                .distinct().sorted().limit(ActivityEnvironmentSample.MAX_STRUCTURES).toList(), capped.structures());
        assertEquals(ActivityEnvironmentSample.StructureStatus.PARTIAL,
                ActivityEnvironmentCollector.scanStructureReferences(List.of(), true).status());
    }

    @Test void bytecodeUsesNonLoadingChunkLookupAndHasNoClientOnlyReferences() throws Exception {
        ClassNode node;
        try (var in = getClass().getResourceAsStream("/com/minesystem/server/ActivityEnvironmentCollector.class")) {
            assertTrue(in != null, "collector class resource");
            node = new ClassNode();
            new ClassReader(in).accept(node, 0);
        }
        boolean usesLoadedOnlyLookup = false;
        for (var method : node.methods) {
            for (var instruction : method.instructions) {
                if (!(instruction instanceof MethodInsnNode call)) continue;
                String name = call.name.toLowerCase(java.util.Locale.ROOT);
                assertFalse(name.equals("getchunk") || name.equals("getchunkat"),
                        "collector must not call chunk APIs that can load or generate chunks");
                assertFalse(name.contains("locate") || name.equals("findnearestmapstructure"),
                        "collector must not search/generate a structure");
                assertFalse(name.equals("getstructurewithpieceat") || name.equals("startsforstructure"),
                        "StructureManager helpers may implicitly load referenced start chunks");
                if (call.name.equals("getChunkNow")) usesLoadedOnlyLookup = true;
                assertFalse(call.owner.startsWith("net/minecraft/client/"), "dedicated server classloading");
            }
        }
        assertTrue(usesLoadedOnlyLookup);

        String source = Files.readString(Path.of("src/main/java/com/minesystem/server/ActivityEnvironmentCollector.java"));
        assertTrue(source.contains("MAX_STRUCTURE_CANDIDATES = 64"));
        assertTrue(source.contains("MAX_STRUCTURE_REFERENCES = 64"));
        assertTrue(source.contains("getChunkNow"));
        assertFalse(source.contains(".locate("));
        assertFalse(source.contains("findNearestMapStructure("));
    }

    private static ActivityEnvironmentCollector.StructureReference reference(
            String id, boolean loaded, boolean valid, boolean containsPoint) {
        return new ActivityEnvironmentCollector.StructureReference(id, loaded, valid, containsPoint);
    }
}
