package com.minesystem.goals;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Goal-set catalogue. A pack's files under {@code config/minesystem/presets/goals/} supply its
 * quest lines; on a dedicated server, the server pushes those documents and {@link #inject} makes
 * them authoritative for the duration of that connection.
 */
public final class GoalRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final Pattern BRACED_KEY = Pattern.compile("\\{([A-Za-z0-9_.:\\-/]+)}");
    private static final Pattern FORMAT_CODES = Pattern.compile("(?<!\\\\)(?:&[0-9a-fk-orA-FK-OR]|§[0-9a-fk-orA-FK-ORxX])");
    private static final Pattern RAW_ITEM_TITLE = Pattern.compile("^([a-z0-9_.-]+:[a-z0-9_/.-]+)(\\s*[×x]\\s*\\d+)?$");

    private static Map<String, GoalSet> cache;
    private static Map<String, GoalSet> injected;

    private GoalRegistry() {
    }

    public static synchronized Map<String, GoalSet> all() {
        if (injected != null) return new LinkedHashMap<>(injected);
        if (cache == null) cache = load();
        return new LinkedHashMap<>(cache);
    }

    /** Only sets whose mod requirements are satisfied. */
    public static synchronized Map<String, GoalSet> available() {
        Map<String, GoalSet> result = new LinkedHashMap<>();
        for (Map.Entry<String, GoalSet> entry : all().entrySet()) {
            if (modsPresent(entry.getValue().requiresMod)) result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    public static synchronized GoalSet get(String id) {
        GoalSet set = id == null ? null : all().get(id);
        if (set != null && modsPresent(set.requiresMod)) return set;
        // Fall back to any usable set rather than leaving the agent without a roadmap.
        return available().values().stream().findFirst().orElse(null);
    }

    /** Exact lookup for user-selected ids; unlike get this never falls back to another set. */
    public static synchronized GoalSet find(String id) {
        GoalSet set = id == null ? null : all().get(id);
        return set != null && modsPresent(set.requiresMod) ? set : null;
    }

    public static synchronized void invalidate() {
        cache = null;
    }

    /**
     * Replaces the sets used for this connection with the ones a server sent.
     *
     * <p>On a dedicated server the client's own config folder is not the pack: the quest files
     * live in the server's world and are only readable there. So the server pushes the documents
     * it loaded and, for as long as that connection lasts, they are the definitions - including
     * the case where the server has none, which must not fall back to a stale local file.
     *
     * @param documents file name to JSON document, in the server's own order
     */
    public static synchronized void inject(Map<String, String> documents) {
        inject(documents, GoalRegistry::defaultLanguage, GoalRegistry::defaultItemName);
    }

    /** Injectable locale seam so client display-title enrichment is deterministically testable headlessly. */
    public static synchronized void inject(Map<String, String> documents,
                                           Function<String, String> language,
                                           Function<String, String> itemNames) {
        Map<String, GoalSet> next = new LinkedHashMap<>();
        if (documents != null) {
            for (Map.Entry<String, String> entry : documents.entrySet()) {
                try {
                    GoalSet set = parse(entry.getValue());
                    if (set == null || set.id == null || set.id.isBlank()) continue;
                    enrichTitles(set, language, itemNames);
                    next.put(set.id, set);
                } catch (Exception e) {
                    LOGGER.warn("[minesystem] skipping injected goal set {}: {}", entry.getKey(), e.toString());
                }
            }
        }
        for (GoalSet set : next.values()) {
            for (String warning : set.validate()) {
                LOGGER.warn("[minesystem] injected goal set '{}': {}", set.id, warning);
            }
        }
        injected = next;
    }

    /** Drops the server's definitions, so the next world reads its own folder again. */
    public static synchronized void clearInjected() {
        injected = null;
    }

    /** True while this connection's definitions came from the server rather than from disk. */
    public static synchronized boolean hasInjected() {
        return injected != null;
    }

    /**
     * Enriches unlocalized translation keys and raw item ids in display titles using the client's
     * active locale, without touching any structural field hashed by {@link PackRouteTool#fingerprint}.
     */
    static void enrichTitles(GoalSet set, Function<String, String> language, Function<String, String> itemNames) {
        if (set == null) return;
        if (set.chapters != null) {
            for (GoalSet.Chapter chapter : set.chapters) {
                if (chapter == null) continue;
                String enriched = enrichTitle(chapter.title, language, itemNames);
                if (enriched.equals(chapter.title) && chapter.id != null && !chapter.id.isBlank()
                        && chapter.id.equals(chapter.title)) {
                    String byFtbKey = safeLookup(language, "ftbquests.chapter." + chapter.id + ".title");
                    if (byFtbKey == null || byFtbKey.isBlank()) {
                        byFtbKey = safeLookup(language, "chapter." + chapter.id + ".title");
                    }
                    if (byFtbKey != null && !byFtbKey.isBlank()) enriched = cleanText(byFtbKey);
                }
                if (!enriched.isBlank()) chapter.title = enriched;
            }
        }
        if (set.nodes != null) {
            for (BaseGoal node : set.nodes) {
                if (node == null) continue;
                String enriched = enrichTitle(node.title, language, itemNames);
                if (!enriched.isBlank()) node.title = enriched;
            }
        }
    }

    private static String enrichTitle(String raw, Function<String, String> language, Function<String, String> itemNames) {
        if (raw == null || raw.isBlank()) return raw == null ? "" : raw;
        String trimmed = raw.trim();

        // 1. FTB-style {translation.key} placeholders.
        if (trimmed.indexOf('{') >= 0 && trimmed.indexOf('}') > trimmed.indexOf('{')) {
            Matcher matcher = BRACED_KEY.matcher(trimmed);
            StringBuilder out = new StringBuilder();
            boolean anyResolved = false;
            while (matcher.find()) {
                String key = matcher.group(1);
                String translated = safeLookup(language, key);
                if (translated != null && !translated.isBlank() && !translated.equals(key)) {
                    matcher.appendReplacement(out, Matcher.quoteReplacement(translated));
                    anyResolved = true;
                } else {
                    matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(0)));
                }
            }
            matcher.appendTail(out);
            if (anyResolved) {
                String cleaned = cleanText(out.toString());
                if (!cleaned.isBlank()) return cleaned;
            }
        }

        // 2. Direct unlocalized key (e.g. chapter.*, quest.*, item.*, block.*) present in Language.
        if (trimmed.indexOf(' ') < 0 && trimmed.indexOf('.') > 0) {
            String translated = safeLookup(language, trimmed);
            if (translated != null && !translated.isBlank() && !translated.equals(trimmed)) {
                String cleaned = cleanText(translated);
                if (!cleaned.isBlank()) return cleaned;
            }
        }

        // 3. Raw item id (namespace:path, with optional " ×N" / " xN" count suffix).
        Matcher itemMatcher = RAW_ITEM_TITLE.matcher(trimmed);
        if (itemMatcher.matches()) {
            String itemId = itemMatcher.group(1);
            String suffix = itemMatcher.group(2) == null ? "" : itemMatcher.group(2);
            String resolved = safeLookup(itemNames, itemId);
            if (resolved == null || resolved.isBlank() || resolved.equals(itemId)) {
                int colon = itemId.indexOf(':');
                if (colon > 0 && colon + 1 < itemId.length()) {
                    String ns = itemId.substring(0, colon);
                    String path = itemId.substring(colon + 1).replace('/', '.');
                    resolved = safeLookup(language, "item." + ns + "." + path);
                    if (resolved == null || resolved.isBlank()) {
                        resolved = safeLookup(language, "block." + ns + "." + path);
                    }
                }
            }
            if (resolved != null && !resolved.isBlank() && !resolved.equals(itemId)) {
                return cleanText(resolved) + suffix;
            }
        }

        return raw;
    }

    private static String cleanText(String text) {
        return FORMAT_CODES.matcher(text).replaceAll("").replace("\\&", "&").replaceAll("\\s{2,}", " ").trim();
    }

    private static String safeLookup(Function<String, String> lookup, String key) {
        if (lookup == null || key == null || key.isBlank()) return null;
        try {
            return lookup.apply(key);
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static String defaultLanguage(String key) {
        try {
            net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
            return language != null && language.has(key) ? language.getOrDefault(key) : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static String defaultItemName(String id) {
        try {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            if (key == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(key)) return null;
            net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key);
            if (item == null) return null;
            String hover = new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
            return hover == null || hover.isBlank() || hover.equals(id) ? null : hover;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    /** Parses one goal-set document; the one parser both the files and the wire go through. */
    static GoalSet parse(String json) {
        if (json == null || json.isBlank()) return null;
        return GSON.fromJson(com.google.gson.JsonParser.parseString(json).getAsJsonObject(), GoalSet.class);
    }

    /** Reads the goal-set documents of one folder, sorted by file name. */
    static List<GoalSet> readFolder(File dir) {
        List<GoalSet> result = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return result;
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return result;
        // Sorted, so the order a pack's sets are listed in does not depend on the filesystem.
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
        for (File file : files) {
            try {
                GoalSet set = parse(Files.readString(file.toPath(), StandardCharsets.UTF_8));
                if (set != null) result.add(set);
            } catch (Exception e) {
                LOGGER.warn("[minesystem] skipping goal set {}: {}", file.getName(), e.toString());
            }
        }
        return result;
    }

    private static Map<String, GoalSet> load() {
        Map<String, GoalSet> result = new LinkedHashMap<>();
        for (GoalSet external : readExternal()) {
            if (external == null || external.id == null || external.id.isBlank()) continue;
            result.put(external.id, external);
        }
        for (GoalSet set : result.values()) {
            for (String warning : set.validate()) {
                LOGGER.warn("[minesystem] goal set '{}': {}", set.id, warning);
            }
        }
        LOGGER.info("[minesystem] goal sets loaded: {}", result.keySet());
        return result;
    }

    private static List<GoalSet> readExternal() {
        List<GoalSet> result = new ArrayList<>();
        java.nio.file.Path configRoot;
        try {
            configRoot = FMLPaths.CONFIGDIR.get();
        } catch (Throwable unavailable) {
            return result;
        }
        if (configRoot == null) return result;
        File dir = configRoot.resolve("minesystem/presets/goals").toFile();
        if (!dir.isDirectory()) return result;

        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return result;
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
        for (File file : files) {
            try {
                String json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                JsonObject root = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
                GoalSet set = GSON.fromJson(root, GoalSet.class);
                if (set != null) result.add(set);
            } catch (Exception e) {
                LOGGER.warn("[minesystem] skipping goal set {}: {}", file.getName(), e.toString());
            }
        }
        return result;
    }

    /** True when every listed mod is loaded (empty list means always). */
    public static boolean modsPresent(List<String> modIds) {
        if (modIds == null || modIds.isEmpty()) return true;
        try {
            for (String modId : modIds) {
                if (modId == null || modId.isBlank()) continue;
                if (!ModList.get().isLoaded(modId)) return false;
            }
            return true;
        } catch (Throwable t) {
            // Headless or pre-init: do not hide content just because we cannot check.
            return true;
        }
    }
}
