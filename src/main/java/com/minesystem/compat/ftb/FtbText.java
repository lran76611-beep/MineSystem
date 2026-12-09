package com.minesystem.compat.ftb;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Resolves FTB's translated quest text and the names used for untitled quests. */
final class FtbText {
    private static final Pattern KEY = Pattern.compile("\\{([A-Za-z0-9_.:\\-/]+)}");
    private static final Pattern FORMAT = Pattern.compile("(?<!\\\\)(?:&[0-9a-fk-orA-FK-OR]|§[0-9a-fk-orA-FK-ORxX])");
    private static final Pattern DIRECTIVE = Pattern.compile("\\{(?:image:|@)[^{}]*}");
    private static final int MAX_NESTED_KEYS = 16;

    /** Literal-only adapter retained for the original three-argument FtbImport.toGoal caller. */
    static final FtbText LITERAL = new FtbText(key -> null, id -> id, id -> id);

    private final Function<String, String> keys;
    private final Function<String, String> items;
    private final Function<String, String> entities;

    FtbText(Function<String, String> keys, Function<String, String> items, Function<String, String> entities) {
        this.keys = keys;
        this.items = items;
        this.entities = entities;
    }

    /** The currently loaded game language wins; disk language files supply a server-side fallback. */
    static FtbText forPack(Path chapters) {
        return forPack(chapters, FtbText::gameLanguage);
    }

    /** Injectable loaded-language lookup keeps the source priority testable without client APIs. */
    static FtbText forPack(Path chapters, Function<String, String> loadedLanguage) {
        Map<String, String> files = packLanguage(chapters);
        return new FtbText(key -> {
            String loaded = safeLookup(loadedLanguage, key);
            return loaded != null ? loaded : files.get(key);
        }, FtbText::itemName, FtbText::entityName);
    }

    /** Stable cache discriminator for the active game language, with a server locale fallback. */
    static String languageMark() {
        return languageMark(FtbText::gameLanguage, Locale.getDefault());
    }

    static String languageMark(Function<String, String> loadedLanguage) {
        return languageMark(loadedLanguage, Locale.getDefault());
    }

    static String languageMark(Function<String, String> loadedLanguage, Locale fallback) {
        String code = safeLookup(loadedLanguage, "language.code");
        if (code == null || code.isBlank() || "language.code".equals(code)) {
            code = localeCode(fallback);
        }
        return code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
    }

    /** Resolves keys, removes FTB layout directives and Minecraft/FTB style marks. */
    String resolve(String raw) {
        if (raw == null || raw.isBlank()) return "";
        // Unescape only after all keys have expanded, so parents cannot strip a child's literal ampersand.
        String text = resolve(raw, new HashSet<>(), 0);
        return FORMAT.matcher(text).replaceAll("").replace("\\&", "&").replaceAll("\\s{2,}", " ").trim();
    }

    private String resolve(String raw, Set<String> resolving, int depth) {
        String text = DIRECTIVE.matcher(raw).replaceAll("");
        if (depth < MAX_NESTED_KEYS && text.indexOf('{') >= 0) {
            Matcher matcher = KEY.matcher(text);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String key = matcher.group(1);
                String value = "";
                if (resolving.add(key)) {
                    try {
                        String translated = safeLookup(keys, key);
                        if (translated != null) value = resolve(translated, resolving, depth + 1);
                    } finally {
                        resolving.remove(key);
                    }
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(value));
            }
            matcher.appendTail(out);
            text = out.toString();
        } else if (depth >= MAX_NESTED_KEYS) {
            text = KEY.matcher(text).replaceAll("");
        }
        return text;
    }

    /** Quest title, then the first explicit task title, then the first nameable item or kill task. */
    String questTitle(String ownTitle, List<TaskName> tasks) {
        String own = resolve(ownTitle);
        if (!own.isBlank()) return own;
        for (TaskName task : tasks) {
            String title = resolve(task.title());
            if (!title.isBlank()) return title;
        }
        for (TaskName task : tasks) {
            String target = task.target() == null ? "" : task.target().trim();
            if (target.isBlank()) continue;
            String name = switch (task.type()) {
                case "item" -> safeLookup(items, target);
                case "kill" -> safeLookup(entities, target);
                default -> null;
            };
            if (name == null || name.isBlank()) continue;
            return task.amount() > 1 ? name + " ×" + task.amount() : name;
        }
        return "";
    }

    /** Minimal data needed to name a task without changing its completion/binding semantics. */
    record TaskName(String type, String title, String target, long amount) { }

    private static String gameLanguage(String key) {
        try {
            net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
            return language != null && language.has(key) ? language.getOrDefault(key) : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static String safeLookup(Function<String, String> lookup, String key) {
        if (lookup == null || key == null) return null;
        try {
            return lookup.apply(key);
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static String itemName(String id) {
        if (id == null || id.isBlank()) return "";
        if (id.startsWith("#") || id.indexOf('|') >= 0 || com.minesystem.conditions.Targets.isFilterPlaceholder(id)) {
            return com.minesystem.tasks.StepText.formatItemTarget(id, FtbText::singleItemName);
        }
        return singleItemName(id);
    }

    private static String singleItemName(String id) {
        try {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            if (key == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(key)) return id;
            net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key);
            // The stack's own name, not the bare description key: generated items (GregTech's material dusts)
            // fill a "%s粉" template with their material there, and the key alone left the "%s" in.
            return item == null ? id : new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
        } catch (Throwable unavailable) {
            return id;
        }
    }

    private static String entityName(String id) {
        try {
            net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(id);
            if (key == null || !net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.containsKey(key)) return id;
            net.minecraft.world.entity.EntityType<?> type = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getValue(key);
            return type == null ? id : type.getDescription().getString();
        } catch (Throwable unavailable) {
            return id;
        }
    }

    /** Reads the pack's KubeJS asset language files; each malformed file is skipped. */

    static Map<String, String> packLanguage(Path chapters) {
        return packLanguage(chapters, Locale.getDefault());
    }

    static Map<String, String> packLanguage(Path chapters, Locale machineLocale) {
        Map<String, String> table = new HashMap<>();
        try {
            // <game>/config/ftbquests/quests/chapters
            Path game = chapters.toAbsolutePath().normalize();
            for (int i = 0; i < 4 && game != null; i++) game = game.getParent();
            if (game == null) return table;
            Path assets = game.resolve("kubejs").resolve("assets");
            if (!Files.isDirectory(assets)) return table;

            List<String> locales = new ArrayList<>();
            String machineCode = localeCode(machineLocale);
            if (machineCode != null && !machineCode.isBlank()) locales.add(machineCode);
            if (!locales.contains("en_us")) locales.add("en_us");

            List<Path> namespaces = new ArrayList<>();
            try (Stream<Path> listing = Files.list(assets)) {
                listing.filter(Files::isDirectory).sorted().forEach(namespaces::add);
            }
            for (String locale : locales) {
                for (Path namespace : namespaces) readInto(table, namespace.resolve("lang").resolve(locale + ".json"));
            }
        } catch (Exception unreadable) {
            // Language files are optional fallback data; unresolved keys are removed instead.
        }
        return table;
    }

    private static String localeCode(Locale locale) {
        if (locale == null || locale.getLanguage().isBlank()) return null;
        String country = locale.getCountry().isBlank() ? locale.getLanguage() : locale.getCountry();
        return (locale.getLanguage() + "_" + country).toLowerCase(Locale.ROOT);
    }

    private static void readInto(Map<String, String> table, Path file) {
        if (!Files.isRegularFile(file)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                JsonElement value = entry.getValue();
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString())
                    table.putIfAbsent(entry.getKey(), value.getAsString());
            }
        } catch (Exception unreadable) {
            // One malformed language file must not cost the remaining namespaces/locales.
        }
    }
}
