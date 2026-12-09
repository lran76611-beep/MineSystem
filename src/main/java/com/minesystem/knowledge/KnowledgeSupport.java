package com.minesystem.knowledge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;
import java.util.TreeMap;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Shared plumbing for the knowledge tools: safe client-thread access (the item
 * registry and level are client state, while tools execute on the agent thread)
 * and item lookup by id or display name.
 */
@OnlyIn(Dist.CLIENT)
public final class KnowledgeSupport {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Every spelling of an item that a query may use. Built once on first use, then reused. */
    private static volatile NameIndex nameIndex;

    private static final long MAX_METADATA_ITEMS = 20000;
    private static final AtomicLong RESOURCE_GENERATION = new AtomicLong();
    private static final AtomicLong TAG_REVISION = new AtomicLong();
    private static final KnowledgeQueryCache<MetadataSnapshot> METADATA_CACHE = new KnowledgeQueryCache<>();

    record ItemMetadata(Item item, String id, String namespace, int index) { }

    static final class MetadataSnapshot {
        private record TagMembership(BitSet members, boolean complete) { }

        private final List<ItemMetadata> entries;
        private final Map<String, Integer> namespaceCounts;
        private final boolean complete;
        private final LinkedHashMap<String, TagMembership> tagMembership = new LinkedHashMap<>(16, 0.75f, true);

        MetadataSnapshot(List<ItemMetadata> entries, Map<String, Integer> namespaceCounts, boolean complete) {
            this.entries = List.copyOf(entries);
            this.namespaceCounts = Map.copyOf(namespaceCounts);
            this.complete = complete;
        }

        List<ItemMetadata> entries() { return entries; }
        Map<String, Integer> namespaceCounts() { return namespaceCounts; }
        boolean complete() { return complete; }

        synchronized boolean matchesTag(ItemMetadata entry, TagKey<Item> tag) {
            return membership(tag).members().get(entry.index());
        }

        synchronized boolean tagComplete(TagKey<Item> tag) {
            return membership(tag).complete();
        }

        private TagMembership membership(TagKey<Item> tag) {
            String key = tag.location().toString();
            TagMembership cached = tagMembership.get(key);
            if (cached != null) return cached;
            BitSet members = new BitSet(entries.size());
            boolean allChecked = complete;
            for (ItemMetadata entry : entries) {
                try {
                    if (entry.item().getDefaultInstance().is(tag)) members.set(entry.index());
                } catch (Throwable failure) {
                    allChecked = false;
                }
            }
            TagMembership built = new TagMembership(members, allChecked);
            tagMembership.put(key, built);
            if (tagMembership.size() > 16) tagMembership.remove(tagMembership.keySet().iterator().next());
            return built;
        }
    }

    static MetadataSnapshot metadataSnapshot() {
        Minecraft minecraft = Minecraft.getInstance();
        Object level = minecraft == null ? null : minecraft.level;
        return METADATA_CACHE.get(level, RESOURCE_GENERATION.get(), TAG_REVISION.get(),
                KnowledgeSupport::buildMetadataSnapshot, MetadataSnapshot::complete);
    }

    private static MetadataSnapshot buildMetadataSnapshot() {
        List<ItemMetadata> entries = new ArrayList<>();
        Map<String, Integer> namespaces = new TreeMap<>();
        boolean complete = true;
        try {
            for (Item item : BuiltInRegistries.ITEM) {
                if (entries.size() >= MAX_METADATA_ITEMS) {
                    complete = false;
                    break;
                }
                if (item == null) {
                    complete = false;
                    continue;
                }
                ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
                if (key == null) {
                    complete = false;
                    continue;
                }
                String id = key.toString();
                entries.add(new ItemMetadata(item, id, key.getNamespace(), entries.size()));
                namespaces.merge(key.getNamespace(), 1, Integer::sum);
            }
        } catch (Throwable failure) {
            complete = false;
            LOGGER.warn("[minesystem] item metadata snapshot incomplete: {}", failure.getClass().getSimpleName());
        }
        return new MetadataSnapshot(entries, namespaces, complete);
    }

    static void invalidateResourceIndexes() {
        nameIndex = null;
        RESOURCE_GENERATION.incrementAndGet();
        METADATA_CACHE.invalidate();
    }

    static void invalidateTagMetadata() {
        TAG_REVISION.incrementAndGet();
        METADATA_CACHE.invalidate();
    }

    static long resourceGeneration() { return RESOURCE_GENERATION.get(); }
    static long tagRevision() { return TAG_REVISION.get(); }
    static void invalidateMetadataCache() { METADATA_CACHE.invalidate(); }

    private KnowledgeSupport() {
    }

    /**
     * Runs {@code supplier} on the client thread, blocking the caller. Tools run
     * on the agent thread, so any registry/level read has to hop across.
     */
    public static <T> T onClientThread(Supplier<T> supplier, T fallback) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return fallback;
        if (minecraft.isSameThread()) return guard(supplier, fallback);

        CompletableFuture<T> future = new CompletableFuture<>();
        minecraft.execute(() -> future.complete(guard(supplier, fallback)));
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] client-thread read failed: {}", e.toString());
            return fallback;
        }
    }

    private static <T> T guard(Supplier<T> supplier, T fallback) {
        try {
            return supplier.get();
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] knowledge read failed: {}", t.toString());
            return fallback;
        }
    }

    public static boolean hasWorld() {
        return Minecraft.getInstance() != null && Minecraft.getInstance().level != null;
    }

    public static Item byId(String id) {
        if (id == null || id.isBlank()) return null;
        ResourceLocation location = ResourceLocation.tryParse(id.trim());
        if (location == null) return null;
        Item item = BuiltInRegistries.ITEM.get(location);
        return item == null || item == Items.AIR ? null : item;
    }

    public static String idOf(Item item) {
        if (item == null) return "";
        ResourceLocation location = BuiltInRegistries.ITEM.getKey(item);
        return location == null ? "" : location.toString();
    }

    public static String idOf(ItemStack stack) {
        return stack == null || stack.isEmpty() ? "" : idOf(stack.getItem());
    }

    /** Localized display name for an item id, falling back to the id itself. */
    public static String displayName(String itemId) {
        try {
            Item item = byId(itemId);
            if (item == null) return itemId == null ? "" : itemId;
            return displayName(item);
        } catch (Throwable unavailable) {
            return itemId == null ? "" : itemId;
        }
    }

    public static String displayName(Item item) {
        if (item == null) return "";
        try {
            String name = com.minesystem.tasks.StepText.itemName(item);
            return name == null ? idOf(item) : name;
        } catch (Throwable t) {
            return idOf(item);
        }
    }

    /**
     * An item id to use as a card icon for a free-text query, or an empty string.
     *
     * <p>Returns empty rather than guessing when the text is not an item: a card about
     * a mechanic has no obvious icon, and drawing the wrong item's picture would be
     * worse than drawing none.
     */
    public static String iconFor(String query) {
        try {
            Item item = resolve(query);
            return item == null ? "" : idOf(item);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Resolves a player's or a model's item reference to an item.
     *
     * <p>An id is tried first, as given and then under {@code minecraft:}, because a bare name has
     * always meant the vanilla item and that answer must not change now that more spellings are
     * known. Everything else goes to {@link NameIndex}, which knows an item by its id, its bare
     * path, its translation key, its name in the loaded language and its English name, with the
     * separators flattened - so "Diamond Sword", "diamond_sword" and 「钻石剑」 all reach the same
     * item. Ambiguity still resolves to nothing rather than to a guess; the caller answers that case
     * with {@link #candidates}.
     */
    public static Item resolve(String query) {
        if (query == null || query.isBlank()) return null;
        String trimmed = query.trim();

        Item direct = byId(trimmed);
        if (direct != null) return direct;
        if (!trimmed.contains(":")) {
            direct = byId("minecraft:" + trimmed);
            if (direct != null) return direct;
        }

        String id = index().resolve(trimmed);
        return id == null ? null : byId(id);
    }

    /**
     * The index, built on first use. Held in a field because building it reads every lang file,
     * which is not something to do per query.
     */
    private static NameIndex index() {
        NameIndex index = nameIndex;
        if (index != null) return index;
        index = buildNameIndex();
        nameIndex = index;
        return index;
    }

    /**
     * Every way an item can be written down.
     *
     * <p>Five spellings per item, and each one is a way a real question arrives: the id from a log
     * line or a pack file, the bare path from a model that dropped the namespace, the translation
     * key from a player reading the files, the name in the loaded language from the player's own
     * sentence, and the English name from the model's own knowledge. The English names are read from
     * the resource packs rather than asked of the game, because {@code Language} holds one language
     * at a time: in a Chinese game the English name is not loaded anywhere else to be asked for.
     */
    private static NameIndex buildNameIndex() {
        Map<String, String> english = loadEnglishNames();
        NameIndex.Builder builder = new NameIndex.Builder();
        int items = 0;
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == null || item == Items.AIR) continue;
            String id = idOf(item);
            if (id.isEmpty()) continue;
            items++;

            // The id and its bare path are machine spellings: they find an item the model already
            // knows, and a query that reaches one this way is a weaker answer than a name would be.
            builder.add(id, id, NameIndex.Kind.ID);
            int colon = id.indexOf(':');
            if (colon >= 0 && colon + 1 < id.length()) {
                builder.add(id, id.substring(colon + 1), NameIndex.Kind.ID);
            }

            String key = "";
            try {
                key = item.getDescriptionId();
            } catch (Throwable ignored) {
                // One item without a description id must not cost the others their names.
            }
            if (!key.isBlank()) {
                builder.add(id, key, NameIndex.Kind.KEY);
                builder.add(id, english.get(key));
            }
            try {
                builder.add(id, Component.translatable(key).getString());
            } catch (Throwable ignored) {
                // Same: an untranslatable entry is one missing name, not a broken index.
            }
        }
        NameIndex index = builder.build();
        LOGGER.info("[minesystem] item name index: {} items, {} names, {} English names",
                items, index.aliasCount(), english.size());
        return index;
    }

    /**
     * The English name of every item and block that ships one, keyed by translation key.
     *
     * <p>Read from the packs rather than from the game, for the reason above. Only {@code item.*} and
     * {@code block.*} keys are kept: the rest of a lang file is interface text, and holding it would
     * multiply the index for nothing. A namespace whose file cannot be read is warned about and
     * skipped, so one broken pack does not cost every other mod its names.
     */
    private static Map<String, String> loadEnglishNames() {
        Map<String, String> names = new HashMap<>();
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) return names;
            ResourceManager resources = minecraft.getResourceManager();
            if (resources == null) return names;

            Map<ResourceLocation, Resource> files = resources.listResources("lang",
                    path -> path.getPath().endsWith("en_us.json"));
            for (Map.Entry<ResourceLocation, Resource> file : files.entrySet()) {
                try (BufferedReader reader = file.getValue().openAsReader()) {
                    JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                    for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
                        String key = entry.getKey();
                        if (!key.startsWith("item.") && !key.startsWith("block.")) continue;
                        if (!entry.getValue().isJsonPrimitive()) continue;
                        names.putIfAbsent(key, entry.getValue().getAsString());
                    }
                } catch (Throwable t) {
                    LOGGER.warn("[minesystem] English names from {} unreadable: {}",
                            file.getKey(), t.toString());
                }
            }
        } catch (Throwable t) {
            // No client, or no resource manager: the index keeps the names the game can give it and
            // loses only the English ones, which is a smaller index rather than a broken one.
            LOGGER.warn("[minesystem] English item names unavailable: {}", t.toString());
        }
        return names;
    }

    /**
     * Items whose any spelling contains {@code query}, for when {@link #resolve} refuses
     * to guess.
     *
     * <p>Returns empty for a query that matches nothing, and a single-element list for a
     * query that matches exactly one thing — the interesting case is several, where
     * "not found" is the wrong answer: the item exists, the name is just a family
     * (「蛙明灯」 is three separate items). Naming the candidates lets the model ask a
     * real question instead of apologising for a failure that did not happen.
     *
     * <p>Sorted by id, so the same query answers the same way twice — the list is shown to
     * the model, and a list that reorders between calls reads as a different answer.
     *
     * @param limit cap on returned candidates; the count is reported separately when it
     *              is exceeded, so the caller can still say "there are more"
     */
    public static List<Item> candidates(String query, int limit) {
        List<Item> found = new ArrayList<>();
        for (String id : index().candidates(query, Math.max(1, limit))) {
            Item item = byId(id);
            if (item != null) found.add(item);
        }
        return found;
    }

    /** How many distinct items match, for saying "还有更多" without listing them all. */
    public static int candidateCount(String query) {
        return index().candidateCount(query);
    }

    /**
     * A query's answers, best first, capped - the ordering {@link #resolve} cannot give.
     *
     * <p>Used by a listing that was asked for a name: the reply is paged, so the order decides what
     * the model gets to see. Ranking is a property of the name index, so it is asked of it rather
     * than re-derived here.
     */
    public static List<Item> rankedMatches(String query, int limit) {
        List<Item> found = new ArrayList<>();
        for (String id : index().rankedCandidates(query, Math.max(1, limit))) {
            Item item = byId(id);
            if (item != null) found.add(item);
        }
        return found;
    }

    /**
     * The namespace a mod query meant, or null when nothing plausible matches.
     *
     * <p>A mod's display name rarely equals its id - the pack says "Aether", the namespace is
     * {@code aether_legacy} - and the model has only the name the player used. An exact namespace is
     * returned as-is; otherwise the unique namespace containing the query does, which is the same
     * rule as an item name and for the same reason. Two matches is null, so the caller can list them
     * and let the model choose rather than picking one and being quietly wrong.
     */
    public static String resolveNamespace(String query) {
        if (query == null || query.isBlank()) return null;
        String trimmed = query.trim();
        String needle = NameIndex.normalize(trimmed);
        if (needle.isEmpty()) return null;
        Map<String, Integer> namespaces = metadataSnapshot().namespaceCounts();
        if (namespaces.containsKey(trimmed)) return trimmed;
        String match = null;
        for (String namespace : new TreeMap<>(namespaces).keySet()) {
            if (!NameIndex.normalize(namespace).contains(needle)) continue;
            if (match != null) return null;
            match = namespace;
        }
        return match;
    }

    /** Loaded namespaces containing a fragment, most item-rich first, for naming the alternatives. */
    public static List<String> namespacesLike(String fragment, int limit) {
        if (limit <= 0) return List.of();
        String needle = NameIndex.normalize(fragment);
        if (needle.isEmpty()) return List.of();
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(metadataSnapshot().namespaceCounts().entrySet());
        entries.removeIf(entry -> !NameIndex.normalize(entry.getKey()).contains(needle));
        entries.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey));
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : entries) {
            found.add(entry.getKey() + " (" + entry.getValue() + ")");
            if (found.size() >= Math.max(0, limit)) break;
        }
        return List.copyOf(found);
    }

    static List<String> namespaceSamples(int limit) {
        if (limit <= 0) return List.of();
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(metadataSnapshot().namespaceCounts().entrySet());
        entries.removeIf(entry -> "minecraft".equals(entry.getKey()));
        entries.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry::getKey));
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : entries) {
            result.add(entry.getKey());
            if (result.size() >= Math.max(0, limit)) break;
        }
        return List.copyOf(result);
    }

    static boolean matchesTag(MetadataSnapshot snapshot, ItemMetadata item, TagKey<Item> tag) {
        return snapshot.matchesTag(item, tag);
    }

    static boolean tagScanComplete(MetadataSnapshot snapshot, TagKey<Item> tag) {
        return snapshot.tagComplete(tag);
    }

    /**
     * Whether one item answers to a query, for a caller that is scanning the registry itself.
     *
     * <p>A listing needs the per-item test rather than the list of matches: it walks the registry
     * anyway and applies its own tag and namespace filters beside this one, and asking the index for
     * its answer first would mean walking everything twice.
     */
    public static boolean nameMatches(String itemId, String query) {
        return index().matches(itemId, query);
    }

    /**
     * How well one item answers a name query, for a caller that ranks a list itself.
     *
     * <p>{@link NameIndex#UNRANKED} when it does not answer at all, lower for a better answer.
     */
    public static int nameRank(String itemId, String query) {
        return index().rank(itemId, query);
    }
}
