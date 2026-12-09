package com.minesystem.shop;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The shop as a pack author writes it: a reward tier table and a catalogue of entries.
 *
 * <p>Read from {@code config/minesystem/shop/} by the server only (see {@code ShopConfig}) and
 * sent to clients as a snapshot. Parsing and validation are pure so they can be tested without a
 * game; whether an item id names a real item is checked later, by the server, against the registry.
 *
 * <p>A broken entry is skipped with a problem line rather than failing the whole file: one typo in
 * a pack's catalogue must not empty its shop.
 */
public final class ShopCatalog {

    private static final Gson GSON = new Gson();
    static final Pattern ID = Pattern.compile("[a-z0-9_.\\-:/]{1,64}");
    static final Pattern ITEM_ID = Pattern.compile("[a-z0-9_.\\-]+:[a-z0-9_.\\-/]+");
    public static final Set<String> PERIODS = Set.of("forever", "day", "realday");
    public static final String ITEM = "item";
    public static final String COMMAND = "command";
    public static final int MAX_QUANTITY = 64;

    public static final class Currency {
        public String name = "系统积分";
        public String nameKey = "";
        public String unit = "分";
    }

    public static final class Tier {
        public String id = "";
        public int points;
        public String label = "";
        public String labelKey = "";
        public String hint = "";
    }

    public static final class Ai {
        /** Whether the agent may put item, xp and command rewards on the quests it writes. */
        public boolean allowItemRewards = false;
    }

    public static final class Tiers {
        public int schemaVersion = 1;
        public Currency currency = new Currency();
        public List<Tier> tiers = new ArrayList<>();
        public Ai ai = new Ai();

        public Tier find(String id) {
            if (id == null || tiers == null) return null;
            String wanted = id.trim().toLowerCase(Locale.ROOT);
            for (Tier tier : tiers) if (tier != null && tier.id.equals(wanted)) return tier;
            return null;
        }
    }

    public static final class Category {
        public String id = "";
        public String label = "";
        public String labelKey = "";
        public String icon = "";
        public int order = 100;
    }

    public static final class Limit {
        public int count;
        public String per = "forever";
    }

    public static final class Requires {
        /** Goals that must be complete, as {@code goalSetId/goalId} or a bare goal id in any set. */
        public List<String> goals = new ArrayList<>();
    }

    public static final class Entry {
        public String id = "";
        public String category = "";
        public int price;
        public String type = ITEM;
        public String item = "";
        public int count = 1;
        public String nbt = "";
        public List<String> commands = new ArrayList<>();
        public int permissionLevel = 2;
        public String name = "";
        public String nameKey = "";
        public String description = "";
        public String descriptionKey = "";
        /** What she says about it on the shop page (text or language key); the description when blank. */
        public String line = "";
        public String lineKey = "";
        /** What a command entry hands out, shown on the shop page only; the commands decide what is given. */
        public List<Content> contents = new ArrayList<>();
        public String icon = "";
        public Limit limit;
        public Requires requires;
        public boolean hidden;
        /** Where it was read from, for problem lines; not part of the file format. */
        public transient String source = "";

        public String iconId() {
            if (icon != null && !icon.isBlank()) return icon.trim();
            return ITEM.equals(type) ? item : "";
        }

        public List<String> requiredGoals() {
            return requires == null || requires.goals == null ? List.of() : requires.goals;
        }
    }

    /** One line of an entry's display-only contents: an item id and how many. */
    public static final class Content {
        public String item = "";
        public int count = 1;
    }

    /** One catalogue file. */
    public static final class Page {
        public int schemaVersion = 1;
        public List<Category> categories = new ArrayList<>();
        public List<Entry> entries = new ArrayList<>();
    }

    public final Tiers tiers;
    public final Map<String, Category> categories;
    public final Map<String, Entry> entries;
    public final List<String> problems;

    public ShopCatalog(Tiers tiers, Map<String, Category> categories, Map<String, Entry> entries,
                       List<String> problems) {
        this.tiers = tiers == null ? defaultTiers() : tiers;
        this.categories = categories == null ? new LinkedHashMap<>() : categories;
        this.entries = entries == null ? new LinkedHashMap<>() : entries;
        this.problems = problems == null ? new ArrayList<>() : problems;
    }

    public static ShopCatalog empty() {
        return new ShopCatalog(defaultTiers(), new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>());
    }

    /** The tiers used when no file has ever been read: the same numbers the shipped file has. */
    public static Tiers defaultTiers() {
        Tiers tiers = new Tiers();
        tiers.tiers.add(tier("small", 20, "小任务", "几分钟能完成的收集或制作"));
        tiers.tiers.add(tier("medium", 60, "中任务", "需要一次外出或一条小生产线"));
        tiers.tiers.add(tier("large", 150, "大任务", "跨维度、打首领或搭建一条完整产线"));
        tiers.tiers.add(tier("milestone", 400, "里程碑", "目标线上的关键节点"));
        return tiers;
    }

    private static Tier tier(String id, int points, String label, String hint) {
        Tier tier = new Tier();
        tier.id = id;
        tier.points = points;
        tier.label = label;
        tier.hint = hint;
        return tier;
    }

    // ---- parsing -----------------------------------------------------------

    /** Reads a tier table; null when nothing usable is in it (the caller keeps what it had). */
    public static Tiers parseTiers(String json, String source, List<String> problems) {
        Tiers tiers;
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            tiers = GSON.fromJson(root, Tiers.class);
        } catch (Exception e) {
            problems.add(source + "：无法解析（" + e.getMessage() + "）");
            return null;
        }
        if (tiers == null) return null;
        if (tiers.currency == null) tiers.currency = new Currency();
        if (tiers.ai == null) tiers.ai = new Ai();
        List<Tier> kept = new ArrayList<>();
        for (Tier tier : tiers.tiers == null ? List.<Tier>of() : tiers.tiers) {
            if (tier == null) continue;
            String id = tier.id == null ? "" : tier.id.trim().toLowerCase(Locale.ROOT);
            if (!ID.matcher(id).matches()) { problems.add(source + "：档位 id 无效：" + tier.id); continue; }
            if (tier.points <= 0) { problems.add(source + "：档位 " + id + " 的积分必须为正整数"); continue; }
            if (kept.stream().anyMatch(t -> t.id.equals(id))) { problems.add(source + "：档位 id 重复：" + id); continue; }
            tier.id = id;
            if (tier.label == null) tier.label = "";
            if (tier.labelKey == null) tier.labelKey = "";
            if (tier.hint == null) tier.hint = "";
            kept.add(tier);
        }
        if (kept.isEmpty()) {
            problems.add(source + "：没有可用的档位");
            return null;
        }
        tiers.tiers = kept;
        return tiers;
    }

    /**
     * Merges one catalogue file into the maps. A later file replaces an earlier entry or category
     * with the same id, so an add-on can reprice a pack's entry; the replacement is noted.
     */
    public static void mergePage(String json, String source, Map<String, Category> categories,
                                 Map<String, Entry> entries, List<String> problems) {
        JsonObject root;
        try {
            root = JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            problems.add(source + "：无法解析（" + e.getMessage() + "）");
            return;
        }
        if (root.has("categories") && root.get("categories").isJsonArray()) {
            var array = root.getAsJsonArray("categories");
            for (int i = 0; i < array.size(); i++) {
                Category category;
                try { category = GSON.fromJson(array.get(i), Category.class); }
                catch (Exception malformed) { problems.add(source + "：分类 #" + (i + 1) + " 无法解析"); continue; }
                if (category == null) continue;
                String id = category.id == null ? "" : category.id.trim().toLowerCase(Locale.ROOT);
                if (!ID.matcher(id).matches()) { problems.add(source + "：分类 id 无效：" + category.id); continue; }
                category.id = id;
                if (category.label == null) category.label = "";
                if (category.labelKey == null) category.labelKey = "";
                if (category.icon == null) category.icon = "";
                categories.put(id, category);
            }
        }
        if (!root.has("entries") || !root.get("entries").isJsonArray()) return;
        var array = root.getAsJsonArray("entries");
        for (int i = 0; i < array.size(); i++) {
            Entry entry;
            try { entry = GSON.fromJson(array.get(i), Entry.class); }
            catch (Exception malformed) { problems.add(source + "：商品 #" + (i + 1) + " 无法解析"); continue; }
            if (entry == null) continue;
            String problem = normalize(entry);
            if (problem != null) { problems.add(source + "：商品 " + entry.id + "：" + problem); continue; }
            entry.source = source;
            Entry replaced = entries.put(entry.id, entry);
            if (replaced != null) problems.add(source + "：商品 " + entry.id + " 覆盖了 " + replaced.source + " 中的同名商品");
        }
    }

    /** Fills defaults and says what is wrong with an entry, or null when it is usable. */
    static String normalize(Entry entry) {
        entry.id = entry.id == null ? "" : entry.id.trim().toLowerCase(Locale.ROOT);
        if (!ID.matcher(entry.id).matches()) return "id 无效";
        entry.type = entry.type == null ? ITEM : entry.type.trim().toLowerCase(Locale.ROOT);
        entry.category = entry.category == null ? "" : entry.category.trim().toLowerCase(Locale.ROOT);
        if (entry.price <= 0) return "价格必须为正整数";
        if (entry.item == null) entry.item = "";
        if (entry.nbt == null) entry.nbt = "";
        if (entry.name == null) entry.name = "";
        if (entry.nameKey == null) entry.nameKey = "";
        if (entry.description == null) entry.description = "";
        if (entry.descriptionKey == null) entry.descriptionKey = "";
        if (entry.line == null) entry.line = "";
        if (entry.lineKey == null) entry.lineKey = "";
        String contentProblem = normalizeContents(entry);
        if (contentProblem != null) return contentProblem;
        if (entry.icon == null) entry.icon = "";
        if (entry.commands == null) entry.commands = new ArrayList<>();
        if (ITEM.equals(entry.type)) {
            entry.item = entry.item.trim().toLowerCase(Locale.ROOT);
            if (!ITEM_ID.matcher(entry.item).matches()) return "物品 id 无效：" + entry.item;
            if (entry.count < 1 || entry.count > 6400) return "数量必须在 1～6400 之间";
        } else if (COMMAND.equals(entry.type)) {
            List<String> commands = new ArrayList<>();
            for (String command : entry.commands) {
                if (command == null) continue;
                String line = command.trim();
                if (line.startsWith("/")) line = line.substring(1);
                if (!line.isBlank()) commands.add(line);
            }
            if (commands.isEmpty()) return "指令类商品至少要有一条指令";
            entry.commands = commands;
            if (entry.permissionLevel < 0 || entry.permissionLevel > 4) return "permissionLevel 必须在 0～4 之间";
        } else {
            return "未知类型：" + entry.type + "（只支持 item 或 command）";
        }
        if (entry.icon != null && !entry.icon.isBlank() && !ITEM_ID.matcher(entry.icon.trim()).matches())
            return "图标必须是物品 id：" + entry.icon;
        if (entry.limit != null) {
            entry.limit.per = entry.limit.per == null ? "forever" : entry.limit.per.trim().toLowerCase(Locale.ROOT);
            if (entry.limit.count < 1) return "限购数量必须为正整数";
            if (!PERIODS.contains(entry.limit.per)) return "限购周期只能是 forever、day 或 realday";
        }
        if (entry.requires != null && entry.requires.goals == null) entry.requires.goals = new ArrayList<>();
        return null;
    }

    /** Checks the display-only contents: item ids and counts in range. */
    static String normalizeContents(Entry entry) {
        if (entry.contents == null) {
            entry.contents = new ArrayList<>();
            return null;
        }
        List<Content> kept = new ArrayList<>();
        for (Content content : entry.contents) {
            if (content == null) continue;
            content.item = content.item == null ? "" : content.item.trim().toLowerCase(Locale.ROOT);
            if (!ITEM_ID.matcher(content.item).matches()) return "contents 里的物品 id 无效：" + content.item;
            if (content.count < 1 || content.count > 6400) return "contents 里的数量必须在 1～6400 之间";
            kept.add(content);
        }
        entry.contents = kept;
        return null;
    }

    /** Categories in display order: by {@code order}, then id. */
    public List<Category> orderedCategories() {
        List<Category> list = new ArrayList<>(categories.values());
        list.sort((a, b) -> a.order != b.order ? Integer.compare(a.order, b.order) : a.id.compareTo(b.id));
        return list;
    }
}
