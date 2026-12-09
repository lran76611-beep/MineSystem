package com.minesystem.server;

import com.minesystem.activity.ActivityEnvironmentSample;
import com.minesystem.activity.ActivityEvent;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Server-thread-only sampler. Every structure read is sourced from an already-loaded chunk. */
public final class ActivityEnvironmentCollector {
    static final int MAX_STRUCTURE_CANDIDATES = 64;
    static final int MAX_STRUCTURE_REFERENCES = 64;

    private static final Pattern REGISTRY_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private ActivityEnvironmentCollector() { }

    public static ActivityEnvironmentSample sample(ServerPlayer player, long now) {
        if (player == null || now < 0 || player.getServer() == null || player.level().isClientSide)
            throw new IllegalArgumentException("Environment sampling requires a live server player and time");
        MinecraftServer server = player.getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Environment sampling must run on the server thread");
        ServerLevel level = player.serverLevel();
        BlockPos position = BlockPos.containing(player.getX(), player.getY(), player.getZ());
        ServerChunkCache chunks = level.getChunkSource();
        LevelChunk current = chunks.getChunkNow(position.getX() >> 4, position.getZ() >> 4);

        String biome = "unknown";
        String footBlock = "unknown";
        ActivityEnvironmentSample.Sky sky = ActivityEnvironmentSample.Sky.UNKNOWN;
        ActivityEnvironmentSample.StructureStatus structureStatus = ActivityEnvironmentSample.StructureStatus.UNKNOWN;
        List<String> structures = List.of();
        if (current != null && current.getStatus().isOrAfter(ChunkStatus.FULL)) {
            try {
                Holder<Biome> holder = current.getNoiseBiome(position.getX() >> 2, position.getY() >> 2,
                        position.getZ() >> 2);
                String id = holder.unwrapKey().map(key -> key.location().toString()).orElse("unknown");
                if (validRegistryId(id)) biome = id;
            } catch (RuntimeException unavailable) {
                biome = "unknown";
            }
            try {
                BlockPos foot = player.getOnPos();
                LevelChunk footChunk = chunks.getChunkNow(foot.getX() >> 4, foot.getZ() >> 4);
                if (footChunk != null) {
                    BlockState state = footChunk.getBlockState(foot);
                    ResourceLocation key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                    if (key != null && validRegistryId(key.toString())) footBlock = key.toString();
                }
            } catch (RuntimeException unavailable) {
                footBlock = "unknown";
            }
            try {
                BlockPos eye = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());
                sky = readSky(level, current, eye);
            } catch (RuntimeException unavailable) {
                sky = ActivityEnvironmentSample.Sky.UNKNOWN;
            }
            StructureScan scan = readStructures(level, chunks, current, position);
            structureStatus = scan.status();
            structures = scan.structures();
        }
        return new ActivityEnvironmentSample(now, level.dimension().location().toString(), biome,
                player.getX(), player.getY(), player.getZ(), footBlock, sky, structureStatus,
                structures, ActivityEvent.Source.SERVER, false);
    }

    private static ActivityEnvironmentSample.Sky readSky(ServerLevel level, LevelChunk chunk, BlockPos position) {
        if (!level.dimensionType().hasSkyLight()) return ActivityEnvironmentSample.Sky.NOT_APPLICABLE;
        int minY = level.dimensionType().minY();
        int maxY = minY + level.dimensionType().height();
        if (position.getY() < minY || position.getY() >= maxY)
            return ActivityEnvironmentSample.Sky.UNKNOWN;
        if (!chunk.isLightCorrect()) return ActivityEnvironmentSample.Sky.UNKNOWN;
        // Match Minecraft's sky-light visibility semantics, not an opaque surface-height guess.
        return level.canSeeSky(position) ? ActivityEnvironmentSample.Sky.VISIBLE
                : ActivityEnvironmentSample.Sky.OBSTRUCTED;
    }

    private static StructureScan readStructures(ServerLevel level, ServerChunkCache chunks,
                                                LevelChunk current, BlockPos position) {
        if (!current.getStatus().isOrAfter(ChunkStatus.STRUCTURE_REFERENCES))
            return new StructureScan(ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of());
        Registry<Structure> registry;
        try {
            registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        } catch (RuntimeException unavailable) {
            return new StructureScan(ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of());
        }

        ArrayList<StructureReference> checked = new ArrayList<>(MAX_STRUCTURE_REFERENCES);
        Set<StartKey> visited = new HashSet<>();
        boolean truncated = false;
        int referenceChecks = 0;
        try {
            Map<Structure, StructureStart> starts = current.getAllStarts();
            if (starts.size() > MAX_STRUCTURE_CANDIDATES) truncated = true;
            int candidates = 0;
            for (Map.Entry<Structure, StructureStart> entry : starts.entrySet()) {
                if (candidates++ >= MAX_STRUCTURE_CANDIDATES || checked.size() >= MAX_STRUCTURE_REFERENCES) {
                    truncated = true;
                    break;
                }
                Structure structure = entry.getKey();
                long startChunk = current.getPos().toLong();
                if (!visited.add(new StartKey(structure, startChunk))) continue;
                addStartProbe(registry, structure, startChunk, entry.getValue(), true, position, checked);
            }

            Map<Structure, LongSet> references = current.getAllReferences();
            if (references.size() > MAX_STRUCTURE_CANDIDATES) truncated = true;
            int candidateKinds = 0;
            for (Map.Entry<Structure, LongSet> entry : references.entrySet()) {
                if (candidateKinds++ >= MAX_STRUCTURE_CANDIDATES) {
                    truncated = true;
                    break;
                }
                Structure structure = entry.getKey();
                LongSet startChunks = entry.getValue();
                if (startChunks == null) {
                    if (checked.size() < MAX_STRUCTURE_REFERENCES)
                        checked.add(new StructureReference(null, false, false, false));
                    truncated = true;
                    break;
                }
                if (startChunks.size() > MAX_STRUCTURE_REFERENCES) truncated = true;
                LongIterator iterator = startChunks.iterator();
                while (iterator.hasNext()) {
                    if (referenceChecks++ >= MAX_STRUCTURE_REFERENCES
                            || checked.size() >= MAX_STRUCTURE_REFERENCES) {
                        truncated = true;
                        break;
                    }
                    long startChunk = iterator.nextLong();
                    if (!visited.add(new StartKey(structure, startChunk))) continue;
                    ChunkPos chunkPos = new ChunkPos(startChunk);
                    LevelChunk loaded = chunks.getChunkNow(chunkPos.x, chunkPos.z);
                    if (loaded == null || !loaded.getStatus().isOrAfter(ChunkStatus.STRUCTURE_STARTS)) {
                        addStartProbe(registry, structure, startChunk, null, false, position, checked);
                    } else {
                        StructureStart start = loaded.getStartForStructure(structure);
                        addStartProbe(registry, structure, startChunk, start, true, position, checked);
                    }
                }
                if (checked.size() >= MAX_STRUCTURE_REFERENCES && iterator.hasNext()) {
                    truncated = true;
                    break;
                }
            }
        } catch (RuntimeException unavailableOrMalformed) {
            truncated = true;
        }
        return scanStructureReferences(checked, truncated);
    }

    private static void addStartProbe(Registry<Structure> registry, Structure structure, long startChunk,
                                      StructureStart start, boolean loaded, BlockPos position,
                                      List<StructureReference> checked) {
        if (checked.size() >= MAX_STRUCTURE_REFERENCES) return;
        ResourceLocation key = structure == null ? null : registry.getKey(structure);
        if (key == null || !loaded || start == null || !start.isValid()) {
            checked.add(new StructureReference(key == null ? null : key.toString(), loaded, false, false));
            return;
        }
        BoundingBox range = start.getBoundingBox();
        checked.add(new StructureReference(key.toString(), true, range != null,
                range != null && range.isInside(position)));
    }

    /** Pure bounded reducer shared with offline tests; omitted/unloaded starts can never imply an empty result. */
    static StructureScan scanStructureReferences(List<StructureReference> references, boolean truncated) {
        if (references == null) return new StructureScan(ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of());
        boolean partial = truncated || references.size() > MAX_STRUCTURE_REFERENCES;
        TreeSet<String> matches = new TreeSet<>();
        int limit = Math.min(references.size(), MAX_STRUCTURE_REFERENCES);
        for (int i = 0; i < limit; i++) {
            StructureReference reference = references.get(i);
            if (reference == null || !validRegistryId(reference.id()) || !reference.loaded() || !reference.valid()) {
                partial = true;
            } else if (reference.containsPoint()) {
                matches.add(reference.id());
            }
        }
        ArrayList<String> result = new ArrayList<>(Math.min(matches.size(), ActivityEnvironmentSample.MAX_STRUCTURES));
        for (String id : matches) {
            if (result.size() == ActivityEnvironmentSample.MAX_STRUCTURES) {
                partial = true;
                break;
            }
            result.add(id);
        }
        return new StructureScan(partial ? ActivityEnvironmentSample.StructureStatus.PARTIAL
                : ActivityEnvironmentSample.StructureStatus.KNOWN, List.copyOf(result));
    }

    private static boolean validRegistryId(String id) {
        return id != null && id.length() <= ActivityEnvironmentSample.MAX_ID && REGISTRY_ID.matcher(id).matches();
    }
    record StructureReference(String id, boolean loaded, boolean valid, boolean containsPoint) { }
    record StructureScan(ActivityEnvironmentSample.StructureStatus status, List<String> structures) {
        StructureScan { structures = List.copyOf(structures); }
    }
    private record StartKey(Structure structure, long chunk) { }
}
