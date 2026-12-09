package com.minesystem.llm;

import com.google.gson.JsonObject;

import java.util.List;

/**
 * Rough token accounting for the context-usage indicator.
 *
 * <p>This is deliberately an estimate, not a tokenizer: shipping a real BPE table
 * for every model isn't practical here, and the indicator only needs to be
 * directionally right. CJK text is counted per character (most CJK code points
 * map to one token or slightly less), everything else at roughly four characters
 * per token, which is the usual English heuristic.
 */
public final class TokenEstimator {

    private static final double CHARS_PER_TOKEN_LATIN = 4.0;
    /** Fixed per-message overhead for role/formatting, in tokens. */
    private static final int MESSAGE_OVERHEAD = 4;

    private TokenEstimator() {
    }

    public static int estimate(String text) {
        if (text == null || text.isEmpty()) return 0;
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            tokens += isCjk(c) ? 1.0 : 1.0 / CHARS_PER_TOKEN_LATIN;
        }
        return (int) Math.ceil(tokens);
    }

    /** Estimates the whole conversation, including per-message overhead. */
    public static int estimate(List<JsonObject> messages) {
        if (messages == null || messages.isEmpty()) return 0;
        int total = 0;
        for (JsonObject message : messages) {
            total += MESSAGE_OVERHEAD;
            total += estimate(contentOf(message));
            // Tool call payloads count too: names plus serialized arguments.
            if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
                total += estimate(message.get("tool_calls").toString());
            }
        }
        return total;
    }

    /** Estimates serialized tool declarations sent alongside messages. */
    public static int estimateTools(List<JsonObject> tools) {
        if (tools == null || tools.isEmpty()) return 0;
        int total = 0;
        for (JsonObject tool : tools) {
            if (tool != null) total += estimate(tool.toString());
        }
        return total;
    }

    private static String contentOf(JsonObject message) {
        if (message == null || !message.has("content") || message.get("content").isJsonNull()) return "";
        try {
            return message.get("content").getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    /** True for CJK ideographs, kana and Hangul — scripts counted per character. */
    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }

    /** Compact form: 1234 -> "1.2k". */
    public static String format(int tokens) {
        return format((long) tokens);
    }

    /** Compact form for accumulated counters that may exceed an int. */
    public static String format(long tokens) {
        if (tokens < 1000) return Long.toString(tokens);
        double thousands = tokens / 1000.0;
        if (thousands < 100) {
            return String.format(java.util.Locale.ROOT, "%.1fk", thousands);
        }
        return String.format(java.util.Locale.ROOT, "%.0fk", thousands);
    }
}
