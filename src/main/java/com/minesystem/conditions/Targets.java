package com.minesystem.conditions;

import net.minecraft.network.chat.Component;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What a condition's target refers to, shared by every check.
 *
 * <p>A target is written as a registry id ({@code minecraft:oak_log}), a tag
 * ({@code #minecraft:logs}), or - for items only - a bare name like {@code diamond},
 * because that is how a model writes it when it does not know the namespace. A target that
 * resolves to nothing simply never matches: the safe direction for something that can
 * complete content, and the reason a typo in a goal file cannot silently pass a node.
 */
public final class Targets {

    private Targets() {
    }

    // ---- items -------------------------------------------------------------

    /** True when {@code spec} names a virtual FTB/ItemFilters placeholder rather than a real item. */
    public static boolean isFilterPlaceholder(String spec) {
        if (spec == null || spec.isBlank()) return false;
        String lower = spec.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("itemfilters:") || lower.startsWith("ftbfiltersystem:");
    }

    /** True when any alternative inside {@code target} is a virtual FTB/ItemFilters placeholder. */
    public static boolean containsFilterPlaceholder(String target) {
        for (String alt : alternatives(target)) {
            if (isFilterPlaceholder(alt)) return true;
        }
        return false;
    }

    /** Splits a pipe-separated OR target ({@code a:x|b:y}) into trimmed non-blank alternatives. */
    public static java.util.List<String> alternatives(String target) {
        if (target == null || target.isBlank()) return java.util.List.of();
        if (target.indexOf('|') < 0) return java.util.List.of(target.trim());
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (String raw : target.split("\\|")) {
            String trimmed = raw.trim();
            if (!trimmed.isEmpty()) parts.add(trimmed);
        }
        return parts;
    }

    /** Counts a target in the player's main inventory. */
    public static int countItems(Player player, String target) {
        if (player == null) return 0;
        int total = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (matchesItem(stack, target)) total += stack.getCount();
        }
        return total;
    }

    /** True when a stack matches the target: an id, a #tag, a bare name, or any pipe-separated OR alternative. */
    public static boolean matchesItem(ItemStack stack, String target) {
        if (stack == null || stack.isEmpty() || target == null || target.isBlank()) return false;
        if (target.indexOf('|') >= 0) {
            for (String alt : alternatives(target)) {
                if (matchesSingleItem(stack, alt)) return true;
            }
            return false;
        }
        return matchesSingleItem(stack, target.trim());
    }

    private static boolean matchesSingleItem(ItemStack stack, String spec) {
        if (spec.isEmpty() || isFilterPlaceholder(spec)) return false;
        if (spec.startsWith("#")) {
            TagKey<Item> tag = itemTag(spec);
            return tag != null && stack.is(tag);
        }
        Item item = itemFor(spec);
        return item != null && stack.is(item);
    }

    /** Takes up to {@code amount} of a target out of the inventory. */
    public static int takeItems(Player player, String target, int amount) {
        if (player == null || amount <= 0) return 0;
        int taken = 0;
        for (ItemStack stack : player.getInventory().items) {
            if (taken >= amount) break;
            if (!matchesItem(stack, target)) continue;
            int take = Math.min(stack.getCount(), amount - taken);
            stack.shrink(take);
            taken += take;
        }
        return taken;
    }

    private static Item itemFor(String target) {
        if (target == null || target.isBlank() || target.startsWith("#")) return null;
        String spec = target.trim();
        Item item = registeredItem(spec);
        if (item != null || spec.indexOf(':') >= 0) return item;
        Item unique = null;
        for (ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
            if (!id.getPath().equals(spec)) continue;
            Item candidate = registeredItem(id.toString());
            if (candidate == null) continue;
            if (unique != null && unique != candidate) return null;
            unique = candidate;
        }
        if (unique != null) return unique;
        // Authored IDs and bare paths must never load the client-only name index on a server.
        return FMLEnvironment.dist == Dist.CLIENT ? ClientItemNames.resolve(spec) : null;
    }

    private static Item registeredItem(String spec) {
        ResourceLocation id = ResourceLocation.tryParse(spec);
        Item item = id == null ? null : BuiltInRegistries.ITEM.getOptional(id).orElse(null);
        return item == Items.AIR ? null : item;
    }

    // Referenced only after the physical-side guard; common matching never resolves this adapter.
    private static final class ClientItemNames {
        private static Item resolve(String spec) {
            return com.minesystem.knowledge.KnowledgeSupport.resolve(spec);
        }
    }

    private static TagKey<Item> itemTag(String spec) {
        ResourceLocation id = ResourceLocation.tryParse(spec.substring(1));
        return id == null ? null : TagKey.create(Registries.ITEM, id);
    }

    // ---- blocks ------------------------------------------------------------

    /** Matches a placed block against an id ({@code minecraft:furnace}), a #tag, or pipe-separated alternatives. */
    public static boolean matchesBlock(BlockState state, String target) {
        if (state == null || target == null || target.isBlank()) return false;
        if (target.indexOf('|') >= 0) {
            for (String alt : alternatives(target)) {
                if (matchesSingleBlock(state, alt)) return true;
            }
            return false;
        }
        return matchesSingleBlock(state, target.trim());
    }

    private static boolean matchesSingleBlock(BlockState state, String spec) {
        if (spec.isEmpty() || isFilterPlaceholder(spec)) return false;
        if (spec.startsWith("#")) {
            ResourceLocation id = ResourceLocation.tryParse(spec.substring(1));
            if (id == null) return false;
            return state.is(TagKey.create(Registries.BLOCK, id));
        }
        ResourceLocation id = ResourceLocation.tryParse(spec);
        if (id == null) return false;
        ResourceLocation actual = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.equals(actual);
    }

    // ---- entities ----------------------------------------------------------

    /** Phrases a target may use instead of an entity id. */
    public static final String ANY_HOSTILE = "any_hostile";
    /** Any living thing - "kill something", which some packs ask for. */
    public static final String ANY = "any";

    /**
     * Matches a killed entity against an entity id, a {@code #tag}, or one of the
     * recognised phrases. {@code any_hostile} uses vanilla's own notion of hostile - the
     * {@link Enemy} marker - rather than a hand-written list that would miss modded mobs.
     */
    public static boolean matchesEntity(Entity entity, String target) {
        if (entity == null || target == null || target.isBlank()) return false;
        String spec = target.trim().toLowerCase();

        if (ANY_HOSTILE.equals(spec)) return entity instanceof Enemy;
        if (ANY.equals(spec)) return true;

        EntityType<?> type = entity.getType();
        if (spec.startsWith("#")) {
            ResourceLocation id = ResourceLocation.tryParse(spec.substring(1));
            return id != null && entityInTag(type, id);
        }

        ResourceLocation actual = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        return matchesEntityId(actual, spec);
    }

    static boolean matchesEntityId(ResourceLocation actual, String target) {
        if (actual == null || target == null || target.isBlank()) return false;
        String spec = target.trim().toLowerCase();
        if (spec.startsWith("#") || ANY.equals(spec) || ANY_HOSTILE.equals(spec)) return false;
        if (spec.indexOf(':') >= 0) {
            ResourceLocation id = ResourceLocation.tryParse(spec);
            return id != null && id.equals(actual);
        }
        return spec.equals(actual.getPath());
    }

    private static boolean entityInTag(EntityType<?> type, ResourceLocation tagId) {
        Registry<EntityType<?>> registry = BuiltInRegistries.ENTITY_TYPE;
        return registry.getTag(TagKey.create(Registries.ENTITY_TYPE, tagId))
                .map(holders -> {
                    for (Holder<EntityType<?>> holder : holders) {
                        if (holder.value() == type) return true;
                    }
                    return false;
                })
                .orElse(false);
    }

    // ---- places ------------------------------------------------------------
    /**
     * Visit targets: a dimension id, a biome (as {@code biome:minecraft:plains}), a bare biome
     * path fragment, or {@code y_below_N} for depth.
     */
    public static boolean matchesVisit(Player player, String target) {
        if (player == null || target == null || target.isBlank()) return false;
        String spec = target.trim().toLowerCase();

        if (spec.startsWith("y_below_")) {
            try {
                int limit = Integer.parseInt(spec.substring("y_below_".length()));
                return player.getY() < limit;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        if (spec.startsWith(BIOME_PREFIX)) {
            String wanted = spec.substring(BIOME_PREFIX.length());
            return matchesBiomeId(biomeId(player), wanted);
        }

        String dimension = player.level().dimension().location().toString().toLowerCase();
        if (dimension.equals(spec)) return true;
        if (!spec.contains(":") && dimension.endsWith(":" + spec)) return true;
        if (spec.contains(":")) return false;
        return matchesBiomeId(biomeId(player), spec);
    }

    static boolean matchesBiomeId(String actual, String target) {
        if (actual == null || target == null || target.isBlank()) return false;
        String wanted = target.trim().toLowerCase();
        String biome = actual.trim().toLowerCase();
        if (wanted.isBlank()) return false;
        return wanted.indexOf(':') >= 0 ? wanted.equals(biome) : biome.contains(wanted);
    }

    /** How a biome target is written when it must not be mistaken for a dimension. */
    public static final String BIOME_PREFIX = "biome:";

    private static String biomeId(Player player) {
        var biome = player.level().getBiome(player.blockPosition());
        return biome.unwrapKey().map(key -> key.location().toString().toLowerCase()).orElse("");
    }

    /** A short display form of a target, for progress lines. */
    public static String describe(String target) {
        if (target == null || target.isBlank()) return "?";
        if (target.indexOf('|') >= 0) {
            java.util.List<String> names = new java.util.ArrayList<>();
            for (String alt : alternatives(target)) names.add(describe(alt));
            return String.join(" / ", names);
        }
        String spec = target.trim();
        if (spec.startsWith("#")) return spec;
        if (ANY_HOSTILE.equalsIgnoreCase(spec)) return "任何敌对生物";
        if (ANY.equalsIgnoreCase(spec)) return "任何生物";
        Item item = registeredItem(spec);
        return item == null ? spec : Component.translatable(item.getDescriptionId()).getString();
    }


    // ---- per-pass cache ----------------------------------------------------

    /**
     * Counts are cached for the length of one detection pass.
     *
     * <p>Straight from FTB Quests ({@code FTBQuestsInventoryListener.inventorySummaryCache}):
     * several steps usually ask about the same item, and walking the inventory once per
     * question is work the player pays for in frame time. A pass is short - one tick's
     * worth of checks - so the cache cannot go stale in a way that matters.
     *
     * <p><b>One cache per thread, deliberately.</b> The original was a single static map, and that
     * crashed the game: a pass runs on the render thread (the client tick) and also on the server
     * thread (gameplay events such as crafting or a kill), so one thread's {@code clear()} landed
     * inside the other's {@code computeIfAbsent} and {@code HashMap} threw
     * {@code ConcurrentModificationException} — a hard crash in the middle of a tick. FTB's own copy
     * is an instance field on a per-team listener and never had the problem; sharing one across
     * threads is what introduced it.
     *
     * <p>{@code ThreadLocal} rather than synchronising: a pass belongs to one thread by definition,
     * two threads never want to share their answers, and this keeps the hot path lock-free.
     */
    private static final ThreadLocal<Map<String, Integer>> passCounts =
            ThreadLocal.withInitial(HashMap::new);

    /** Starts a pass on the calling thread. Called by each tracker before it asks the engine anything. */
    public static void beginPass() {
        passCounts.get().clear();
    }

    /** Counts through the calling thread's pass cache. */
    static int countItemsCached(Player player, String target, Supplier<Integer> count) {
        return passCounts.get().computeIfAbsent(target, key -> count.get());
    }
}