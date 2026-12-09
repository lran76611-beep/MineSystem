package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Required facets and optional topics share one exact-match tag vocabulary. */
public final class CardTags {
    public static final String MOD = "mod:";
    public static final String CATEGORY = "category:";
    public static final String UNKNOWN_MOD = "mod:unknown";
    public static final int MAX_TAGS = 32;
    public static final int MAX_LENGTH = 64;
    private static final Set<String> CATEGORIES = Set.of("item", "recipe", "mob", "structure",
            "event", "enchantment", "potion", "mechanic", "wiki", "mod", "note");

    private CardTags() {}

    public static String key(String tag) {
        return tag == null ? "" : tag.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Accept a mod ID or an already retrieved display name, without guessing a mod. */
    public static String modName(String value) {
        String name = clean(value);
        if (name.regionMatches(true, 0, MOD, 0, MOD.length())) name = clean(name.substring(MOD.length()));
        name = modValue(name);
        if (name.equalsIgnoreCase("minecraft")) return "Minecraft";
        if (name.equalsIgnoreCase("unknown") || name.equals("\u672a\u77e5\u6a21\u7ec4")) return "unknown";
        try {
            var mods = net.minecraftforge.fml.ModList.get();
            if (mods != null) {
                for (var info : mods.getMods()) {
                    if (info.getModId().equalsIgnoreCase(name) || info.getDisplayName().equalsIgnoreCase(name)) {
                        return modValue(clean(info.getDisplayName()));
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Old cards remain readable without loader metadata, including offline tests.
        }
        return name;
    }

    public static String modForItem(String id) {
        if (id == null || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return "unknown";
        return modName(id.substring(0, id.indexOf(':')));
    }

    public static List<String> authorTags(Collection<String> mods, Collection<String> topics) {
        List<String> result = new ArrayList<>();
        if (mods != null) for (String mod : mods) {
            String name = modName(mod);
            if (!name.isBlank()) result.add(MOD + name);
        }
        if (topics != null) for (String topic : topics) {
            String value = clean(topic);
            // Required facets come from mods and kind, not an untrusted extra tag.
            if (!key(value).startsWith(MOD) && !key(value).startsWith(CATEGORY)) result.add(value);
        }
        return result;
    }

    /** Enrich only the in-memory object on load; never migrate the player's file. */
    public static void normalize(KnowledgeCard card) {
        Map<String, String> mods = new LinkedHashMap<>();
        Map<String, String> topics = new LinkedHashMap<>();
        if (card.tags != null) for (String tag : card.tags) {
            String value = clean(tag);
            String key = key(value);
            if (key.startsWith(MOD)) {
                String name = modName(value);
                if (!name.isBlank()) put(mods, MOD + name);
            } else if (!key.startsWith(CATEGORY)) put(topics, value);
        }
        // Only registry cards establish that the icon is the subject. A decorative icon
        // on a model-written card must not assign the icon's mod to the card's contents.
        if (mods.isEmpty() && "\u6e38\u620f\u5185\u7269\u54c1\u6ce8\u518c\u8868".equals(card.source)) {
            put(mods, MOD + modForItem(card.icon));
        }
        if (mods.isEmpty()) put(mods, UNKNOWN_MOD);
        if (mods.size() > 1) mods.remove(key(UNKNOWN_MOD));
        List<String> result = new ArrayList<>();
        String kind = key(card.kind);
        result.add(CATEGORY + (CATEGORIES.contains(kind) ? kind : "other"));
        for (String tag : mods.values()) {
            if (result.size() >= MAX_TAGS) break;
            result.add(tag);
        }
        for (String tag : topics.values()) {
            if (result.size() >= MAX_TAGS) break;
            result.add(tag);
        }
        card.tags = result;
    }

    public static boolean matches(KnowledgeCard card, Collection<String> selected) {
        if (selected == null || selected.isEmpty()) return true;
        normalize(card);
        Set<String> actual = new java.util.HashSet<>();
        for (String tag : card.tags) actual.add(key(tag));
        for (String tag : selected) if (!key(tag).isEmpty() && !actual.contains(key(tag))) return false;
        return true;
    }

    public static List<String> available(Collection<KnowledgeCard> cards) {
        Map<String, String> result = new java.util.TreeMap<>();
        for (KnowledgeCard card : cards) {
            normalize(card);
            for (String tag : card.tags) result.putIfAbsent(key(tag), tag);
        }
        return new ArrayList<>(result.values());
    }

    private static void put(Map<String, String> values, String value) {
        if (!value.isBlank() && values.size() < MAX_TAGS) values.putIfAbsent(key(value), value);
    }

    private static String modValue(String name) {
        int end = Math.min(name.length(), MAX_LENGTH - MOD.length());
        if (end > 0 && Character.isHighSurrogate(name.charAt(end - 1))) end--;
        return name.substring(0, end).strip();
    }

    private static String clean(String value) {
        if (value == null) return "";
        String clean = value.strip().replaceAll("\\s+", " ");
        if (clean.length() > MAX_LENGTH) {
            int end = MAX_LENGTH;
            if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;
            clean = clean.substring(0, end).strip();
        }
        return clean;
    }
}
