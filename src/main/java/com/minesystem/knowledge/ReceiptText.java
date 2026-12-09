package com.minesystem.knowledge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;

/**
 * The fixed wording of tool receipts, in the player's game language.
 *
 * <p>Tool receipts are read by the model, but they are about the player's world - item names already
 * arrive in the game's language - so every fixed phrase around them is localized too, through the
 * mod's language files under {@code minesystem.receipt.*}. Tools run on the agent thread, so this
 * reads the loaded {@link net.minecraft.locale.Language} table directly instead of building
 * {@code Component}s, and it never throws: a key the current language lacks falls back to the bundled
 * English file, then to the key itself. Quest and step wording ({@code minesystem.task.*}) uses it too.
 */
public final class ReceiptText {
    private static final String ENGLISH = "/assets/minesystem/lang/en_us.json";
    private static final String CHINESE = "/assets/minesystem/lang/zh_cn.json";
    private static volatile Map<String, String> english;
    private static volatile Map<String, String> chinese;
    /** Removes only complete, known hint templates, including both shipped languages regardless of current locale. */
    public static String withoutPhrase(String text, String key, String argument) {
        if (text == null || text.isBlank() || key == null || argument == null) return "";
        java.util.Set<String> patterns = new java.util.LinkedHashSet<>();
        String current = lookup(key);
        if (current != null && !current.equals(key)) patterns.add(current);
        String englishPattern = englishTable().get(key);
        String chinesePattern = chineseTable().get(key);
        if (englishPattern != null) patterns.add(englishPattern);
        if (chinesePattern != null) patterns.add(chinesePattern);

        String result = text;
        for (String pattern : patterns) {
            var placeholders = java.util.regex.Pattern.compile("%(?:\\d+\\$)?[sd]").matcher(pattern);
            StringBuilder regex = new StringBuilder();
            int from = 0;
            while (placeholders.find()) {
                regex.append(java.util.regex.Pattern.quote(pattern.substring(from, placeholders.start())))
                        .append("(?:").append(argument).append(")");
                from = placeholders.end();
            }
            regex.append(java.util.regex.Pattern.quote(pattern.substring(from)));
            result = java.util.regex.Pattern.compile(regex.toString()).matcher(result).replaceAll("");
        }
        return result.replaceAll("\\s{2,}", " ").trim();
    }


    private ReceiptText() { }

    /**
     * Marks a failed call. It is a protocol marker rather than wording, so it is never translated:
     * the agent loop and the chat page's tool rows recognise a failure by this prefix.
     */
    public static final String ERROR_PREFIX = "Error: ";

    /** A failed call: {@link #ERROR_PREFIX} and then the localized reason. */
    public static String error(String key, Object... args) {
        return ERROR_PREFIX + t(key, args);
    }

    /** The phrase for {@code key}, formatted with {@code args} as a language-file pattern. */
    public static String t(String key, Object... args) {
        String pattern = lookup(key);
        if (args == null || args.length == 0) return pattern;
        try {
            return String.format(Locale.ROOT, pattern, args);
        } catch (IllegalFormatException badPattern) {
            return pattern;
        }
    }

    /**
     * Whether the first line matches the complete localized receipt template (or English fallback).
     * A shared prefix such as "Wiki page" alone is not evidence that a lookup was empty.
     */
    public static boolean startsWithPhrase(String text, String key) {
        if (text == null) return false;
        String value = text.stripLeading().lines().findFirst().orElse("").stripTrailing();
        for (String pattern : new String[]{lookup(key), englishTable().get(key)}) {
            if (pattern == null || pattern.equals(key)) continue;
            var placeholders = java.util.regex.Pattern.compile("%(?:\\d+\\$)?[sd]").matcher(pattern);
            StringBuilder regex = new StringBuilder();
            int from = 0;
            while (placeholders.find()) {
                regex.append(java.util.regex.Pattern.quote(pattern.substring(from, placeholders.start())))
                        .append("[^\\r\\n]*");
                from = placeholders.end();
            }
            regex.append(java.util.regex.Pattern.quote(pattern.substring(from)));
            if (java.util.regex.Pattern.compile(regex.toString(), java.util.regex.Pattern.CASE_INSENSITIVE
                    | java.util.regex.Pattern.UNICODE_CASE).matcher(value).matches()) return true;
        }
        return false;
    }

    static String lookup(String key) {
        try {
            net.minecraft.locale.Language language = net.minecraft.locale.Language.getInstance();
            if (language != null && language.has(key)) return language.getOrDefault(key);
        } catch (Throwable unavailable) {
            // No game language table (tests, early start): the bundled English below.
        }
        String fallback = englishTable().get(key);
        return fallback != null ? fallback : key;
    }

    private static Map<String, String> englishTable() {
        Map<String, String> table = english;
        if (table != null) return table;
        Map<String, String> loaded = new HashMap<>();
        try (InputStream in = ReceiptText.class.getResourceAsStream(ENGLISH)) {
            if (in != null) {
                JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                    if (entry.getKey().startsWith("minesystem.") && entry.getValue().isJsonPrimitive())
                        loaded.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        } catch (Exception unreadable) {
            // Keys themselves are the last resort.
        }
        english = Map.copyOf(loaded);
        return english;
    }
    private static Map<String, String> chineseTable() {
        Map<String, String> table = chinese;
        if (table != null) return table;
        Map<String, String> loaded = new HashMap<>();
        try (InputStream in = ReceiptText.class.getResourceAsStream(CHINESE)) {
            if (in != null) {
                JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                    if (entry.getKey().startsWith("minesystem.") && entry.getValue().isJsonPrimitive())
                        loaded.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        } catch (Exception unreadable) {
            // English and current-language templates remain available.
        }
        chinese = Map.copyOf(loaded);
        return chinese;
    }

}
