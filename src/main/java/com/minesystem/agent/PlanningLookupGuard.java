package com.minesystem.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Per-automatic-planning-turn guard for encyclopedia lookups; it does not limit productive pages. */
public final class PlanningLookupGuard {
    public static final int MAX_CONSECUTIVE_NO_PROGRESS = 3;
    public static final String NO_PROGRESS = "自动规划连续重复或未能取得百科信息，已停止本轮以避免空转；目前没有确认这些百科事实。请依据已有结果回答，明确说明未知或资料不足，不要把失败当作成功。";
    private static final String DUPLICATE = "这一条规范化百科查询本轮已经尝试过；不要重复原样查询。请依据已返回内容，或改查尚未覆盖的具体主题、条目页或分页；无法核实的内容请说明未知。";
    private static final String STOPPED = "本轮百科查询已因连续无进展停止；请不要继续调用工具，也不要声称已确认资料。";

    public record Decision(boolean allowed, String message) {}

    private final Set<String> attempted = new HashSet<>();
    private int consecutiveNoProgress;
    private boolean stopped;

    public static boolean isLookup(String name) {
        return "wiki_query".equals(name) || "mcmod_query".equals(name);
    }

    /** Returns null for a new effective query; a repeated query is rejected and counted. */
    public Decision before(String name, JsonObject args) {
        if (!isLookup(name)) return new Decision(true, "");
        if (stopped) return new Decision(false, STOPPED);
        if (attempted.add(effectiveKey(name, args))) return new Decision(true, "");
        markNoProgress();
        return new Decision(false, stopped ? NO_PROGRESS : DUPLICATE);
    }

    /** Records a malformed lookup call without echoing arguments or response bodies. */
    public boolean invalid(String name) {
        if (!isLookup(name) || stopped) return stopped;
        markNoProgress();
        return stopped;
    }

    /** Returns true once a consecutive run of failed/empty/no-result lookups reaches its bound. */
    public boolean after(String name, String output) {
        if (!isLookup(name) || stopped) return stopped;
        if (noProgress(output)) markNoProgress();
        else consecutiveNoProgress = 0;
        return stopped;
    }

    public boolean stopped() { return stopped; }

    public String stoppedResult() { return STOPPED; }

    public static String terminationMessage() { return NO_PROGRESS; }

    private void markNoProgress() {
        consecutiveNoProgress++;
        if (consecutiveNoProgress >= MAX_CONSECUTIVE_NO_PROGRESS) stopped = true;
    }

    private static boolean noProgress(String output) {
        if (output == null || output.isBlank()) return true;
        String value = output.stripLeading().toLowerCase(Locale.ROOT);
        return value.startsWith("error:")
                || value.startsWith("no wiki page found")
                || (value.startsWith("wiki page ") && value.contains(" has no summary."))
                || value.startsWith("no mc百科 results")
                || value.startsWith("no mod found on mc百科")
                || value.startsWith("no entries of type")
                // The same empty results in the game's language: receipts are localized.
                || EMPTY_RESULTS.stream().anyMatch(key -> com.minesystem.knowledge.ReceiptText.startsWithPhrase(output, key));
    }

    private static final java.util.List<String> EMPTY_RESULTS = java.util.List.of(
            "minesystem.receipt.wiki.none", "minesystem.receipt.wiki.empty",
            "minesystem.receipt.mcmod.noResults", "minesystem.receipt.mcmod.noMod",
            "minesystem.receipt.mcmod.noEntries");

    private static String effectiveKey(String name, JsonObject args) {
        JsonObject values = args == null ? new JsonObject() : args;
        StringBuilder key = new StringBuilder(name).append('|');
        int offset = Math.max(0, intArg(values, "offset", 0));
        int limit = clamp(intArg(values, "limit", 12), 1, 40);
        if ("wiki_query".equals(name)) {
            append(key, "query", normalized(stringArg(values, "query")));
            append(key, "offset", Integer.toString(offset));
            // Wiki pagination windows text in characters, not list entries.
            append(key, "chars", Integer.toString(Math.max(200, Math.min(4000, limit * 100))));
            return key.toString();
        }

        int page = intArg(values, "page", 0);
        if (page > 0) {
            append(key, "page", Integer.toString(page));
            append(key, "offset", Integer.toString(offset));
            append(key, "limit", Integer.toString(limit));
            return key.toString();
        }
        String mod = stringArg(values, "mod");
        if (!mod.isBlank()) {
            append(key, "mod", normalized(mod));
            append(key, "type", Integer.toString(Math.max(0, intArg(values, "type", 0))));
            append(key, "offset", Integer.toString(offset));
            append(key, "limit", Integer.toString(limit));
            return key.toString();
        }
        String item = stringArg(values, "item");
        String search = stringArg(values, "search");
        if (!item.isBlank()) append(key, "item", normalized(item));
        if (!search.isBlank()) append(key, "search", normalized(search));
        else if (!item.isBlank()) append(key, "search", normalized(item));
        if (!item.isBlank() || !search.isBlank()) {
            append(key, "offset", Integer.toString(offset));
            append(key, "limit", Integer.toString(limit));
            append(key, "as_card", Boolean.toString(booleanArg(values, "as_card")));
        }
        return key.toString();
    }

    private static void append(StringBuilder key, String name, String value) {
        key.append(name).append('=').append(value).append(';');
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String stringArg(JsonObject args, String name) {
        JsonElement element = args.get(name);
        if (element == null || element.isJsonNull()) return "";
        try { return element.getAsString().trim(); }
        catch (RuntimeException invalid) { return ""; }
    }

    private static boolean booleanArg(JsonObject args, String name) {
        JsonElement element = args.get(name);
        if (element == null || element.isJsonNull()) return false;
        try { return element.getAsBoolean(); }
        catch (RuntimeException invalid) { return false; }
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        JsonElement element = args.get(name);
        if (element == null || element.isJsonNull()) return fallback;
        try { return element.getAsInt(); }
        catch (RuntimeException invalid) { return fallback; }
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
