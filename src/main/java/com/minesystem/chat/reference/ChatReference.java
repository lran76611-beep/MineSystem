package com.minesystem.chat.reference;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Objects;

/** An immutable, bounded snapshot reference supplied as data alongside a chat turn. */
public record ChatReference(Kind kind, String id, String scope, String label,
                            String detail, boolean truncated, String icon) {
    public static final int MAX_ID_CODE_POINTS = 256;
    public static final int MAX_SCOPE_CODE_POINTS = 256;
    public static final int MAX_LABEL_CODE_POINTS = 160;
    public static final int MAX_DETAIL_CODE_POINTS = 4000;
    public static final int MAX_ICON_CODE_POINTS = 256;
    private static final int MAX_ICON_NAMESPACE_LENGTH = 64;

    public enum Kind {
        ITEM("物品", "item"),
        BLOCK("方块", "block"),
        FLUID("流体", "fluid"),
        CARD("知识卡", "card"),
        QUEST("任务", "quest"),
        GOAL("目标", "goal");

        private final String label;
        private final String key;

        Kind(String label, String key) {
            this.label = label;
            this.key = key;
        }

        public String label() { return label; }
        public String key() { return key; }

        public static Kind fromKey(String key) {
            if (key != null) {
                for (Kind value : values()) if (value.key.equals(key)) return value;
            }
            throw new IllegalArgumentException("Unknown reference kind");
        }
    }

    /** Keeps source compatibility with references serialized before icon snapshots existed. */
    public ChatReference(Kind kind, String id, String scope, String label,
                         String detail, boolean truncated) {
        this(kind, id, scope, label, detail, truncated, "");
    }

    public ChatReference {
        Objects.requireNonNull(kind, "kind");
        requireBoundedKey(id, MAX_ID_CODE_POINTS, "id");
        requireBoundedKey(scope, MAX_SCOPE_CODE_POINTS, "scope");
        requireLiteral(label, "label", false);
        requireLiteral(detail, "detail", true);
        if (codePointCount(label) > MAX_LABEL_CODE_POINTS
                || codePointCount(detail) > MAX_DETAIL_CODE_POINTS) {
            throw new IllegalArgumentException("Reference text exceeds its bound");
        }
        requireIcon(icon);
    }

    /** Creates a reference and truncates display text only at complete Unicode code points. */
    public static ChatReference of(Kind kind, String id, String scope,
                                   String label, String detail) {
        return of(kind, id, scope, label, detail, "");
    }

    /** Creates a bounded snapshot with an optional namespaced item registry id for display. */
    public static ChatReference of(Kind kind, String id, String scope,
                                   String label, String detail, String icon) {
        Objects.requireNonNull(kind, "kind");
        requireBoundedKey(id, MAX_ID_CODE_POINTS, "id");
        requireBoundedKey(scope, MAX_SCOPE_CODE_POINTS, "scope");
        String safeLabel = Objects.requireNonNull(label, "label");
        String safeDetail = Objects.requireNonNull(detail, "detail");
        requireLiteral(safeLabel, "label", false);
        requireLiteral(safeDetail, "detail", true);
        boolean cut = codePointCount(safeLabel) > MAX_LABEL_CODE_POINTS
                || codePointCount(safeDetail) > MAX_DETAIL_CODE_POINTS;
        return new ChatReference(kind, id, scope,
                prefix(safeLabel, MAX_LABEL_CODE_POINTS),
                prefix(safeDetail, MAX_DETAIL_CODE_POINTS), cut, icon);
    }

    /** Returns whether a string is a bounded, canonical, namespaced resource identifier. */
    public static boolean isValidIconId(String value) {
        if (value == null || value.isEmpty() || hasMalformedSurrogate(value)
                || codePointCount(value) > MAX_ICON_CODE_POINTS) return false;
        int colon = value.indexOf(':');
        if (colon <= 0 || colon != value.lastIndexOf(':') || colon > MAX_ICON_NAMESPACE_LENGTH
                || colon == value.length() - 1) return false;
        String namespace = value.substring(0, colon);
        String path = value.substring(colon + 1);
        if (path.startsWith("/") || path.endsWith("/")) return false;
        if (!namespace.matches("[a-z0-9_.-]+") || !path.matches("[a-z0-9/._-]+")) return false;
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return false;
        }
        return true;
    }

    /** Invalid, missing or stale card art becomes an empty snapshot, never an arbitrary resource path. */
    public static String safeIconId(String value) {
        return isValidIconId(value) ? value : "";
    }

    /** Stable identity excludes all display text and is unambiguous across separators. */
    public String identity() {
        return kind.key() + ":" + scope.length() + ":" + scope + ":" + id.length() + ":" + id;
    }

    public JsonObject toJson() {
        JsonObject object = new JsonObject();
        object.addProperty("kind", kind.key());
        object.addProperty("id", id);
        object.addProperty("scope", scope);
        object.addProperty("label", label);
        object.addProperty("detail", detail);
        object.addProperty("truncated", truncated);
        if (!icon.isEmpty()) object.addProperty("icon", icon);
        return object;
    }

    /** Parses a complete structured reference; malformed values are rejected, never coerced. */
    public static ChatReference fromJson(JsonObject object) {
        if (object == null || (object.size() != 6 && object.size() != 7) || !object.has("kind") || !object.has("id") || !object.has("scope")
                || !object.has("label") || !object.has("detail") || !object.has("truncated")
                || (object.size() == 7 && !object.has("icon"))) {
            throw new IllegalArgumentException("Reference fields are incomplete or unexpected");
        }
        String icon = object.has("icon") ? requiredString(object, "icon") : "";
        return new ChatReference(
                Kind.fromKey(requiredString(object, "kind")),
                requiredString(object, "id"),
                requiredString(object, "scope"),
                requiredString(object, "label"),
                requiredString(object, "detail"),
                requiredBoolean(object, "truncated"), icon);
    }

    static int codePointCount(String value) {
        return value.codePointCount(0, value.length());
    }

    private static String prefix(String value, int maxCodePoints) {
        int count = codePointCount(value);
        if (count <= maxCodePoints) return value;
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static void requireIcon(String icon) {
        Objects.requireNonNull(icon, "icon");
        if (!icon.isEmpty() && !isValidIconId(icon)) {
            throw new IllegalArgumentException("Invalid reference icon");
        }
    }

    private static void requireBoundedKey(String value, int maxCodePoints, String name) {
        Objects.requireNonNull(value, name);
        int count = codePointCount(value);
        if (value.isBlank() || count > maxCodePoints || hasMalformedSurrogate(value)) {
            throw new IllegalArgumentException("Invalid reference " + name);
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException("Invalid reference " + name);
            }
        }
    }

    private static void requireLiteral(String value, String name, boolean multiline) {
        Objects.requireNonNull(value, name);
        if (hasMalformedSurrogate(value)) throw new IllegalArgumentException("Invalid reference " + name);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) && !(multiline && (c == '\n' || c == '\r' || c == '\t'))) {
                throw new IllegalArgumentException("Invalid reference " + name);
            }
        }
    }

    private static boolean hasMalformedSurrogate(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++i))) return true;
            } else if (Character.isLowSurrogate(c)) return true;
        }
        return false;
    }

    private static String requiredString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Invalid reference field: " + key);
        }
        return value.getAsString();
    }

    private static boolean requiredBoolean(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Invalid reference field: " + key);
        }
        return value.getAsBoolean();
    }
}
