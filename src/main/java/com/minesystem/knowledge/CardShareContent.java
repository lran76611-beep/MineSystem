package com.minesystem.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Set;

/** A bounded public projection, never a serialization of the owner's private card record. */
public final class CardShareContent {
    public static final int MAX_BYTES = 24_000;
    public static final int MAX_CHARS = 24_000;
    private static final Set<String> FIELDS = Set.of("kind", "title", "summary", "icon", "tags", "sections");
    private static final Set<String> SECTION_FIELDS = Set.of("heading", "kind", "text", "items");

    private CardShareContent() { }

    public static String encode(KnowledgeCard card) {
        if (card == null) throw new IllegalArgumentException("Missing card");
        JsonObject root = new JsonObject();
        root.addProperty("kind", checked(card.kind, 32));
        root.addProperty("title", checked(card.title, 256));
        root.addProperty("summary", checked(card.summary, 2048));
        root.addProperty("icon", checked(card.icon, 256));
        root.add("tags", strings(card.tags, 32, 64));
        JsonArray sections = new JsonArray();
        if (card.sections != null) {
            if (card.sections.size() > 64) throw new IllegalArgumentException("Too many sections");
            for (KnowledgeCard.Section section : card.sections) {
                if (section == null) continue;
                JsonObject value = new JsonObject();
                value.addProperty("heading", checked(section.heading, 256));
                value.addProperty("kind", KnowledgeCard.Section.KIND_STEPS.equals(section.kind)
                        ? KnowledgeCard.Section.KIND_STEPS : KnowledgeCard.Section.KIND_LIST);
                value.addProperty("text", checked(section.text, 8192));
                value.add("items", strings(section.items, 256, 2048));
                sections.add(value);
            }
        }
        root.add("sections", sections);
        String json = root.toString();
        checkSize(json);
        return json;
    }

    /** Parses only our shallow schema; unknown/private fields are not accepted from the network. */
    public static KnowledgeCard decode(String json) {
        checkSize(json);
        checkDepth(json);
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) throw new IllegalArgumentException("Not a card");
        JsonObject root = parsed.getAsJsonObject();
        fields(root, FIELDS);
        KnowledgeCard card = new KnowledgeCard();
        card.kind = text(root, "kind", 32);
        card.title = text(root, "title", 256);
        card.summary = text(root, "summary", 2048);
        card.icon = text(root, "icon", 256);
        card.tags = readStrings(array(root, "tags", 32), 64);
        for (JsonElement entry : array(root, "sections", 64)) {
            if (!entry.isJsonObject()) throw new IllegalArgumentException("Bad section");
            JsonObject value = entry.getAsJsonObject();
            fields(value, SECTION_FIELDS);
            KnowledgeCard.Section section = new KnowledgeCard.Section();
            section.heading = text(value, "heading", 256);
            section.kind = text(value, "kind", 16);
            if (!List.of(KnowledgeCard.Section.KIND_LIST, KnowledgeCard.Section.KIND_STEPS).contains(section.kind)) {
                throw new IllegalArgumentException("Bad section kind");
            }
            section.text = text(value, "text", 8192);
            section.items = readStrings(array(value, "items", 256), 2048);
            card.sections.add(section);
        }
        return card;
    }

    public static String canonical(String json) { return encode(decode(json)); }

    /** Content identity prevents repeated clicks, new tokens, or re-shares from overwriting a card. */
    public static String localId(String json) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical(json).getBytes(StandardCharsets.UTF_8));
            return "shared-" + java.util.HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static void checkSize(String json) {
        if (json == null || json.length() > MAX_CHARS || json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Card exceeds sharing limit");
        }
    }

    private static String checked(String value, int max) {
        String text = value == null ? "" : value;
        if (text.length() > max) throw new IllegalArgumentException("Card field exceeds sharing limit");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') || c == '\u00a7') {
                throw new IllegalArgumentException("Unsafe card text");
            }
        }
        return text;
    }

    private static JsonArray strings(List<String> values, int count, int max) {
        JsonArray result = new JsonArray();
        if (values == null) return result;
        if (values.size() > count) throw new IllegalArgumentException("Too many card values");
        for (String value : values) result.add(checked(value, max));
        return result;
    }

    private static String text(JsonObject object, String name, int max) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Bad card field: " + name);
        }
        return checked(value.getAsString(), max);
    }

    private static JsonArray array(JsonObject object, String name, int max) {
        JsonElement value = object.get(name);
        if (value == null || !value.isJsonArray() || value.getAsJsonArray().size() > max) {
            throw new IllegalArgumentException("Bad card list: " + name);
        }
        return value.getAsJsonArray();
    }

    private static List<String> readStrings(JsonArray array, int max) {
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        for (JsonElement value : array) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Bad card text");
            result.add(checked(value.getAsString(), max));
        }
        return result;
    }

    private static void fields(JsonObject object, Set<String> allowed) {
        if (!object.keySet().equals(allowed)) throw new IllegalArgumentException("Unknown or missing card fields");
    }

    private static void checkDepth(String json) {
        int depth = 0;
        boolean quoted = false, escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '{' || c == '[') {
                if (++depth > 6) throw new IllegalArgumentException("Card nesting exceeds limit");
            } else if (c == '}' || c == ']') depth--;
        }
    }
}
