package com.minesystem.goals;

import com.minesystem.tasks.Step;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts and verifies compact, authoritative recipe notes from automatic planning so the main
 * conversation thread (both the speak-only planning announcement and later user turns) receives the
 * actual modpack recipes rather than falling back to vanilla assumptions.
 */
public final class PlanningRecipeNotes {
    static final int MAX_ITEMS = 6;
    static final int MAX_RECIPES_PER_ITEM = 3;
    static final int MAX_CHARS = 700;

    private static final Set<String> ITEM_STEP_TYPES = Set.of("collect", "craft", "smelt", "place");

    private static final Pattern NUMBERED_ROW = Pattern.compile("^\\d+\\.\\s+(.+)$");
    private static final Pattern GROUP_HEAD_ZH = Pattern.compile("^【([^\\[】]+?)\\s*\\[([^\\]\\s]+)\\]】");
    private static final Pattern GROUP_HEAD_EN = Pattern.compile("^\\[([^\\(\\]]+?)\\s*\\(([^)\\s]+)\\)\\]");
    private static final Pattern CAT_ROW = Pattern.compile("^\\d+\\.\\s+(.+?)\\s+\\[([^\\]\\s]+)\\]");
    private static final Pattern STOCK_SUFFIX_ZH = Pattern.compile("｜(?:背包差[^\\r\\n*]*|材料齐)");
    private static final Pattern STOCK_SUFFIX_EN = Pattern.compile("\\s*\\|\\s*(?:missing [^\\r\\n*]*|ready)");

    private PlanningRecipeNotes() { }

    /** A parsed recipe summary for one output item. */
    record Entry(String targetId, String displayName, List<String> concreteLines,
                 List<String> categoryNames, boolean hasCrafting, boolean hasSmelting) {
        boolean hasConcrete() {
            return !concreteLines.isEmpty();
        }
    }

    /** Concrete non-tag item targets from {@code create_quest} arguments, in step order. */
    public static List<String> extractConcreteTargets(JsonObject createQuestArgs) {
        if (createQuestArgs == null || !createQuestArgs.has("steps") || !createQuestArgs.get("steps").isJsonArray()) {
            return List.of();
        }
        Set<String> targets = new LinkedHashSet<>();
        JsonArray steps = createQuestArgs.getAsJsonArray("steps");
        for (JsonElement element : steps) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject step = element.getAsJsonObject();
            String type = Step.storedType(str(step, "type"));
            if (!ITEM_STEP_TYPES.contains(type)) continue;
            addConcreteTarget(targets, str(step, "target"));
            if (targets.size() >= MAX_ITEMS) break;
        }
        return List.copyOf(targets);
    }

    /** Concrete non-tag item targets from pre-planned segment steps, in step order. */
    public static List<String> extractConcreteTargetsFromSteps(List<GoalProgress.PlannedStep> steps) {
        if (steps == null || steps.isEmpty()) return List.of();
        Set<String> targets = new LinkedHashSet<>();
        for (GoalProgress.PlannedStep step : steps) {
            if (step == null) continue;
            String type = Step.storedType(step.type);
            if (!ITEM_STEP_TYPES.contains(type)) continue;
            addConcreteTarget(targets, step.target);
            if (targets.size() >= MAX_ITEMS) break;
        }
        return List.copyOf(targets);
    }

    /**
     * Builds a compact multi-line digest of verified modpack recipes from prior planning
     * {@code find_recipes} calls plus optional live lookups for any concrete quest step targets
     * that have not yet been verified down to actual recipes.
     */
    public static String collect(List<PlanningOutcome.Call> planningCalls,
                                 List<String> questTargetIds,
                                 PlanningBrief.Reader reader) {
        Map<String, Entry> byTarget = new LinkedHashMap<>();
        if (planningCalls != null) {
            for (PlanningOutcome.Call call : planningCalls) {
                if (call == null || !"find_recipes".equals(call.name()) || call.args() == null) continue;
                String output = str(call.args(), "output");
                String ingredient = str(call.args(), "ingredient");
                if (output.isBlank() || !ingredient.isBlank()) continue;
                String key = normalizeKey(output);
                Entry parsed = parse(output, call.output());
                if (parsed == null) continue;
                byTarget.merge(key, parsed, PlanningRecipeNotes::merge);
            }
        }

        List<String> prioritized = new ArrayList<>();
        Set<String> seenPriority = new LinkedHashSet<>();
        if (questTargetIds != null) {
            for (String raw : questTargetIds) {
                if (!isConcreteItemId(raw)) continue;
                String id = raw.strip();
                if (seenPriority.add(normalizeKey(id))) prioritized.add(id);
                if (prioritized.size() >= MAX_ITEMS) break;
            }
        }

        if (reader != null) {
            for (String targetId : prioritized) {
                String key = normalizeKey(targetId);
                Entry existing = byTarget.get(key);
                if (existing == null) {
                    String firstOut = safeRead(reader, recipeArgs(targetId, null, null));
                    Entry parsed = parse(targetId, firstOut);
                    if (parsed != null) {
                        byTarget.put(key, parsed);
                        existing = parsed;
                    }
                }
                if (existing != null && !existing.hasConcrete() && (existing.hasCrafting() || existing.hasSmelting())) {
                    String preferred = existing.hasCrafting() ? "minecraft:crafting" : "minecraft:smelting";
                    String detailOut = safeRead(reader, recipeArgs(targetId, preferred, "recipes"));
                    Entry detailed = parse(targetId, detailOut);
                    if (detailed != null && detailed.hasConcrete()) {
                        byTarget.put(key, merge(existing, detailed));
                    }
                }
            }
        }

        if (byTarget.isEmpty()) return "";

        List<Entry> ordered = new ArrayList<>();
        Set<String> emittedKeys = new LinkedHashSet<>();
        Set<String> emittedNames = new LinkedHashSet<>();
        for (String targetId : prioritized) {
            String key = normalizeKey(targetId);
            Entry entry = byTarget.get(key);
            if (entry != null && emittedKeys.add(key)) {
                ordered.add(entry);
                if (!entry.displayName().isBlank()) emittedNames.add(normalizeKey(entry.displayName()));
            }
        }
        for (Map.Entry<String, Entry> entry : byTarget.entrySet()) {
            if (ordered.size() >= MAX_ITEMS) break;
            Entry value = entry.getValue();
            String nameKey = value.displayName().isBlank() ? "" : normalizeKey(value.displayName());
            if (!nameKey.isEmpty() && emittedNames.contains(nameKey)) continue;
            if (emittedKeys.add(entry.getKey())) {
                ordered.add(value);
                if (!nameKey.isEmpty()) emittedNames.add(nameKey);
            }
        }

        return format(ordered);
    }

    static Entry parse(String targetId, String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) return null;
        String trimmed = rawOutput.strip();
        if (trimmed.startsWith("Error") || trimmed.startsWith("错误")
                || trimmed.startsWith("未找到") || trimmed.startsWith("No recipes found")) {
            return null;
        }

        String[] lines = trimmed.split("\\r?\\n");
        String displayName = lines.length > 0 ? extractDisplayName(lines[0].strip()) : "";
        boolean isCategoryIndex = lines.length > 0 && isCategoryIndexHeader(lines[0]);

        List<String> concrete = new ArrayList<>();
        List<String> categories = new ArrayList<>();
        boolean hasCrafting = false;
        boolean hasSmelting = false;
        String currentCategory = "";

        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("注：") || line.startsWith("Note:")
                    || line.startsWith("也可以") || line.startsWith("Also")
                    || line.startsWith("下一页") || line.startsWith("Next page")
                    || line.startsWith("还有") || line.startsWith("More:")) {
                continue;
            }
            if (isCategoryIndex) {
                Matcher cm = CAT_ROW.matcher(line);
                if (cm.find()) {
                    String title = cleanCategoryTitle(cm.group(1));
                    String catId = cm.group(2).strip().toLowerCase(Locale.ROOT);
                    if (!title.isEmpty() && !categories.contains(title)) categories.add(title);
                    if ("minecraft:crafting".equals(catId)) hasCrafting = true;
                    if ("minecraft:smelting".equals(catId)) hasSmelting = true;
                }
                continue;
            }

            String groupTitle = extractGroupTitle(line);
            if (groupTitle != null) {
                currentCategory = groupTitle;
                continue;
            }

            Matcher rm = NUMBERED_ROW.matcher(line);
            if (rm.matches()) {
                String body = rm.group(1).strip();
                if (!body.contains("→")) continue;
                body = stripStockSuffix(body);
                if (body.isEmpty()) continue;
                String prefixed = currentCategory.isEmpty() ? body : "[" + currentCategory + "] " + body;
                if (!concrete.contains(prefixed)) concrete.add(prefixed);
            }
        }

        if (concrete.isEmpty() && categories.isEmpty()) return null;
        return new Entry(targetId == null ? "" : targetId.strip(), displayName,
                List.copyOf(concrete), List.copyOf(categories), hasCrafting, hasSmelting);
    }

    private static Entry merge(Entry existing, Entry incoming) {
        if (existing == null) return incoming;
        if (incoming == null) return existing;
        String name = !incoming.displayName().isBlank() ? incoming.displayName() : existing.displayName();
        String target = !existing.targetId().isBlank() ? existing.targetId() : incoming.targetId();
        List<String> concrete = new ArrayList<>(existing.concreteLines());
        for (String line : incoming.concreteLines()) {
            if (!concrete.contains(line)) concrete.add(line);
        }
        List<String> categories = new ArrayList<>(existing.categoryNames());
        for (String cat : incoming.categoryNames()) {
            if (!categories.contains(cat)) categories.add(cat);
        }
        return new Entry(target, name, List.copyOf(concrete), List.copyOf(categories),
                existing.hasCrafting() || incoming.hasCrafting(),
                existing.hasSmelting() || incoming.hasSmelting());
    }

    private static String format(List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        for (Entry entry : entries) {
            String line = formatEntry(entry);
            if (line.isBlank()) continue;
            if (sb.length() > 0 && sb.length() + 1 + line.length() > MAX_CHARS) {
                break;
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString().strip();
    }

    private static String formatEntry(Entry entry) {
        String head = formatHeader(entry.displayName(), entry.targetId());
        if (entry.hasConcrete()) {
            List<String> ordered = prioritizeConcreteLines(entry.concreteLines());
            int count = Math.min(MAX_RECIPES_PER_ITEM, ordered.size());
            String joined = String.join("；", ordered.subList(0, count));
            if (ordered.size() > count) joined += "（等共 " + ordered.size() + " 条）";
            return "- " + head + "：" + joined;
        }
        if (!entry.categoryNames().isEmpty()) {
            int shown = Math.min(4, entry.categoryNames().size());
            String cats = String.join("、", entry.categoryNames().subList(0, shown));
            String tail = entry.categoryNames().size() > shown ? " 等 " + entry.categoryNames().size() + " 种方式" : " 方式";
            return "- " + head + "：有 " + cats + tail + "（具体原料需调 find_recipes）";
        }
        return "";
    }

    /** Moves trivial storage-block unpacking recipes behind primary synthesis recipes so crafting steps stay visible. */
    private static List<String> prioritizeConcreteLines(List<String> lines) {
        if (lines.size() <= 1) return lines;
        List<String> primary = new ArrayList<>();
        List<String> unpacking = new ArrayList<>();
        for (String line : lines) {
            if (isUnpackingRecipe(line)) unpacking.add(line);
            else primary.add(line);
        }
        primary.addAll(unpacking);
        return primary;
    }

    private static boolean isUnpackingRecipe(String line) {
        int arrow = line.indexOf('→');
        if (arrow < 0) return false;
        String lhs = line.substring(0, arrow);
        String rhs = line.substring(arrow + 1);
        if (lhs.contains("+")) return false;
        return lhs.contains("storage_blocks") || rhs.contains("x9");
    }

    private static String formatHeader(String displayName, String targetId) {
        String name = displayName == null ? "" : displayName.strip();
        String id = targetId == null ? "" : targetId.strip();
        if (name.isEmpty()) return id;
        if (id.isEmpty() || name.equalsIgnoreCase(id)) return name;
        return name + " [" + id + "]";
    }

    private static String extractDisplayName(String firstLine) {
        int zhIdx = firstLine.indexOf(" 的做法");
        if (zhIdx > 0) return firstLine.substring(0, zhIdx).strip();
        if (firstLine.startsWith("How to make ")) {
            int dot = firstLine.indexOf(" · ");
            if (dot > "How to make ".length()) return firstLine.substring("How to make ".length(), dot).strip();
        }
        return "";
    }

    private static boolean isCategoryIndexHeader(String firstLine) {
        return firstLine.contains("传 category 查看") || firstLine.contains("pass category for recipes");
    }

    private static String extractGroupTitle(String line) {
        Matcher zh = GROUP_HEAD_ZH.matcher(line);
        if (zh.find()) return cleanCategoryTitle(zh.group(1));
        Matcher en = GROUP_HEAD_EN.matcher(line);
        if (en.find()) return cleanCategoryTitle(en.group(1));
        return null;
    }

    private static String cleanCategoryTitle(String raw) {
        if (raw == null) return "";
        String t = raw.strip();
        // Shorten verbose "工作台（含 2x2 手工）" -> "工作台"
        int paren = t.indexOf('（');
        if (paren > 0) t = t.substring(0, paren).strip();
        int enParen = t.indexOf('(');
        if (enParen > 0) t = t.substring(0, enParen).strip();
        return t;
    }

    private static String stripStockSuffix(String body) {
        String out = STOCK_SUFFIX_ZH.matcher(body).replaceAll("");
        out = STOCK_SUFFIX_EN.matcher(out).replaceAll("");
        return out.strip();
    }

    private static JsonObject recipeArgs(String output, String category, String mode) {
        JsonObject args = new JsonObject();
        args.addProperty("output", output);
        if (category != null && !category.isBlank()) args.addProperty("category", category);
        if (mode != null && !mode.isBlank()) args.addProperty("mode", mode);
        return args;
    }

    private static String safeRead(PlanningBrief.Reader reader, JsonObject args) {
        try {
            return reader.read("find_recipes", args);
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static void addConcreteTarget(Set<String> targets, String raw) {
        if (isConcreteItemId(raw)) targets.add(raw.strip());
    }

    private static boolean isConcreteItemId(String raw) {
        if (raw == null) return false;
        String value = raw.strip();
        return !value.isEmpty() && !value.startsWith("#") && value.indexOf(':') > 0 && value.indexOf('|') < 0;
    }

    private static String normalizeKey(String target) {
        return target == null ? "" : target.strip().toLowerCase(Locale.ROOT);
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString().strip() : "";
        } catch (RuntimeException malformed) {
            return "";
        }
    }
}
