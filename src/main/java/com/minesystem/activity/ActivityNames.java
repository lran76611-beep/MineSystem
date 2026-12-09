package com.minesystem.activity;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/** Registry-backed game names are resolved on the client thread and frozen for worker rendering. */
public final class ActivityNames implements ActivityTimeline.Names {
    public static final ActivityNames GAME = new ActivityNames();
    private final Map<String, String> things, biomes, dimensions, structures;

    private ActivityNames() { this(Map.of(), Map.of(), Map.of(), Map.of()); }

    private ActivityNames(Map<String, String> things, Map<String, String> biomes,
                          Map<String, String> dimensions, Map<String, String> structures) {
        this.things = Map.copyOf(things);
        this.biomes = Map.copyOf(biomes);
        this.dimensions = Map.copyOf(dimensions);
        this.structures = Map.copyOf(structures);
    }

    /** Resolves only identifiers present in this immutable archive snapshot, on the client thread. */
    static ActivityNames snapshot(ActivityHistoryArchive archive) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !minecraft.isSameThread() || minecraft.level == null || archive == null)
            return GAME;
        Map<String, String> things = new HashMap<>(), biomes = new HashMap<>(), dimensions = new HashMap<>(), structures = new HashMap<>();
        for (ActivityHistoryEntry row : archive.raw()) {
            if (row.event() != null) things.computeIfAbsent(row.event().subject(), ActivityNames::resolveThing);
            ActivityEnvironmentSample sample = row.environment();
            if (sample != null) {
                biomes.computeIfAbsent(sample.biome(), id -> resolveKeyed("biome", id));
                dimensions.computeIfAbsent(sample.dimension(), ActivityNames::resolveDimension);
                if (sample.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN)
                    for (String id : sample.structures()) structures.computeIfAbsent(id, key -> resolveKeyed("structure", key));
            }
        }
        return new ActivityNames(things, biomes, dimensions, structures);
    }

    /** Immutable synthetic snapshot for unit tests; production uses {@link #snapshot(ActivityHistoryArchive)}. */
    static ActivityNames frozen(Map<String, String> things, Map<String, String> biomes,
                                Map<String, String> dimensions, Map<String, String> structures) {
        return new ActivityNames(things, biomes, dimensions, structures);
    }

    @Override public String thing(String id) { return things.getOrDefault(id, id); }
    @Override public String biome(String id) { return biomes.getOrDefault(id, id); }
    @Override public String dimension(String id) {
        String vanilla = ActivityTimeline.vanillaDimension(id, null);
        return vanilla != null ? vanilla : dimensions.getOrDefault(id, id);
    }
    @Override public String structure(String id) { return structures.getOrDefault(id, id); }

    private static String resolveThing(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) return id;
        net.minecraft.world.item.Item item = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(key);
        if (item != null && item != net.minecraft.world.item.Items.AIR)
            return localized(net.minecraft.network.chat.Component.translatable(item.getDescriptionId()).getString(), item.getDescriptionId(), key, id);
        net.minecraft.world.level.block.Block block = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(key);
        if (block != null && block != net.minecraft.world.level.block.Blocks.AIR)
            return localized(net.minecraft.network.chat.Component.translatable(block.getDescriptionId()).getString(), block.getDescriptionId(), key, id);
        net.minecraft.world.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getValue(key);
        if (type != null)
            return localized(type.getDescription().getString(), type.getDescriptionId(), key, id);
        String menuKey = "container." + key.getPath();
        String menu = translated(menuKey);
        return menu == null ? id : modSuffix(menu, key, id);
    }

    private static String resolveDimension(String id) {
        String vanilla = ActivityTimeline.vanillaDimension(id, null);
        return vanilla != null ? vanilla : resolveKeyed("dimension", id);
    }

    private static String resolveKeyed(String prefix, String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) return id;
        String translationKey = prefix + "." + key.getNamespace() + "." + key.getPath().replace('/', '.');
        String name = translated(translationKey);
        return name == null ? id : modSuffix(name, key, id);
    }

    static String localized(String name, String key, ResourceLocation idKey, String id) {
        return name == null || name.equals(key) ? id : modSuffix(name, idKey, id);
    }

    private static String translated(String key) {
        net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
        if (language == null || !language.has(key)) return null;
        String value = language.getOrDefault(key);
        return value == null || value.equals(key) ? null : value;
    }

    private static String modSuffix(String name, ResourceLocation key, String id) {
        return "minecraft".equals(key.getNamespace()) ? name : name + "（" + id + "）";
    }
}
