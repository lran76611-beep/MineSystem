package com.minesystem.goals;

import com.minesystem.agent.PlanningWindow;
import com.minesystem.chat.ContextManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Indexes verbatim facts already present in the live unified planning window ({@code planning-chat.jsonl})
 * so subsequent planning briefs and tool rounds avoid re-sending or re-querying identical goal details,
 * recipes, item tooltips, and saved plans.
 *
 * <p>Only complete, non-truncated, non-error sections and tool receipts are indexed: if a previous brief
 * or lookup was shortened by a high-watermark compaction (marked with {@link PlanningWindow#BRIEF_STALE}
 * or {@link PlanningWindow#RESULT_CUT}) or clipped inside a brief, it is NOT treated as known.
 */
public final class PlanningWindowFacts {

    public static final String DEDUP_PREFIX = "同前文已查结果";
    private static final String BRIEF_CLIPPED_MARKER = "……（已截断";
    private static final Pattern CANDIDATE_HEADER_LINE = Pattern.compile(
            "^- \\[(?:可做|待前置完成后解锁)\\] .+ \\[([^\\]\\s]+)\\]$");
    private static final Pattern RECIPE_SECTION_HEADER = Pattern.compile("^## 配方：(\\S+)$");

    private final boolean hasPriorWindow;
    private final boolean hasCompactedStart;
    private final Set<String> knownGoalIds = new LinkedHashSet<>();
    private final Set<String> knownRecipeOutputs = new LinkedHashSet<>();
    private final Set<String> knownPlans = new LinkedHashSet<>();
    private final Map<String, String> knownStaticLookups = new LinkedHashMap<>();

    private PlanningWindowFacts(boolean hasPriorWindow, boolean hasCompactedStart) {
        this.hasPriorWindow = hasPriorWindow;
        this.hasCompactedStart = hasCompactedStart;
    }

    public static PlanningWindowFacts empty() {
        return new PlanningWindowFacts(false, false);
    }

    /** Scans the live messages currently retained in {@code planning-chat.jsonl}. */
    public static PlanningWindowFacts scan(List<JsonObject> priorWindow) {
        if (priorWindow == null || priorWindow.isEmpty()) return empty();
        boolean compactedStart = false;
        for (JsonObject msg : priorWindow) {
            if (PlanningWindow.isBrief(msg)) {
                String content = string(msg, "content");
                compactedStart = content.endsWith(PlanningWindow.BRIEF_STALE);
                break;
            }
        }
        PlanningWindowFacts facts = new PlanningWindowFacts(true, compactedStart);

        // Map tool_call_id -> (name, args) across assistant messages first.
        Map<String, CallRef> callsById = new HashMap<>();
        for (JsonObject msg : priorWindow) {
            if (msg == null) continue;
            String role = ContextManager.roleOf(msg);
            if ("user".equals(role) && PlanningWindow.isBrief(msg)) {
                String content = string(msg, "content");
                if (!content.endsWith(PlanningWindow.BRIEF_STALE)) {
                    facts.recordBrief(content);
                }
            } else if ("assistant".equals(role) && msg.has("tool_calls") && msg.get("tool_calls").isJsonArray()) {
                for (JsonElement el : msg.getAsJsonArray("tool_calls")) {
                    if (el == null || !el.isJsonObject()) continue;
                    JsonObject callObj = el.getAsJsonObject();
                    JsonObject fn = callObj.has("function") && callObj.get("function").isJsonObject()
                            ? callObj.getAsJsonObject("function") : callObj;
                    String id = string(callObj, "id");
                    String name = string(fn, "name");
                    JsonObject args = parseArgs(string(fn, "arguments"));
                    if (!id.isEmpty() && !name.isEmpty()) {
                        callsById.put(id, new CallRef(name, args));
                    }
                    if ("goal_guidance".equals(name) && args != null) {
                        String summary = string(args, "route_summary").strip();
                        if (!summary.isEmpty()) facts.knownPlans.add(summary);
                    }
                }
            } else if ("tool".equals(role)) {
                String callId = string(msg, "tool_call_id");
                CallRef ref = callsById.get(callId);
                if (ref != null) {
                    facts.recordCall(ref.name(), ref.args(), string(msg, "content"));
                }
            }
        }
        return facts;
    }

    private record CallRef(String name, JsonObject args) {
    }

    public boolean hasPriorWindow() {
        return hasPriorWindow;
    }

    /** True when the live window holds uncompacted prior runs (no need to repeat old planning receipts). */
    public boolean hasVerbatimPriorRuns() {
        return hasPriorWindow && !hasCompactedStart;
    }

    public synchronized Set<String> knownGoalIds() {
        return Set.copyOf(knownGoalIds);
    }

    public synchronized Set<String> knownRecipeOutputs() {
        return Set.copyOf(knownRecipeOutputs);
    }

    public synchronized boolean hasRecipeOutput(String itemId) {
        if (itemId == null || itemId.isBlank()) return false;
        return knownRecipeOutputs.contains(itemId.trim().toLowerCase(Locale.ROOT));
    }

    public synchronized boolean hasGoalDetails(String goalId) {
        return goalId != null && !goalId.isBlank() && knownGoalIds.contains(goalId.trim());
    }

    public synchronized boolean hasPlan(String routeSummary) {
        return routeSummary != null && !routeSummary.isBlank() && knownPlans.contains(routeSummary.strip());
    }

    /** Indexes complete candidate-goal details and complete recipe pre-reads from a newly built brief. */
    public synchronized void recordBrief(String brief) {
        if (brief == null || brief.isBlank() || brief.endsWith(PlanningWindow.BRIEF_STALE)) return;
        String[] lines = brief.split("\\r?\\n");
        boolean inCandidateSection = false;
        String activeRecipeItem = null;
        StringBuilder recipeBody = null;

        for (String rawLine : lines) {
            String line = rawLine.strip();
            if (line.startsWith("## ")) {
                if (activeRecipeItem != null) {
                    finishBriefRecipe(activeRecipeItem, recipeBody.toString());
                    activeRecipeItem = null;
                    recipeBody = null;
                }
                inCandidateSection = line.startsWith("## 候选链节点详情");
                Matcher rm = RECIPE_SECTION_HEADER.matcher(line);
                if (rm.matches()) {
                    activeRecipeItem = rm.group(1).trim();
                    recipeBody = new StringBuilder();
                }
                continue;
            }
            if (inCandidateSection) {
                Matcher gm = CANDIDATE_HEADER_LINE.matcher(line);
                if (gm.matches()) {
                    String goalId = gm.group(1).trim();
                    if (!goalId.isEmpty()) {
                        knownGoalIds.add(goalId);
                        knownStaticLookups.putIfAbsent("query_goals|goal_id=" + goalId,
                                "简报【候选链节点详情】(" + goalId + ")");
                    }
                }
            } else if (activeRecipeItem != null) {
                if (!recipeBody.isEmpty()) recipeBody.append('\n');
                recipeBody.append(rawLine);
            }
        }
        if (activeRecipeItem != null) {
            finishBriefRecipe(activeRecipeItem, recipeBody.toString());
        }
    }

    private void finishBriefRecipe(String item, String body) {
        String trimmed = body == null ? "" : body.strip();
        if (trimmed.isEmpty() || "（无）".equals(trimmed)
                || isErrorOrTruncated(trimmed)
                || trimmed.contains(BRIEF_CLIPPED_MARKER)) {
            return;
        }
        String norm = item.toLowerCase(Locale.ROOT);
        knownRecipeOutputs.add(norm);
        // Seed default find_recipes(output=<item>) lookup only when not a category-only directory listing.
        if (!isCategoryDirectoryOnly(trimmed)) {
            JsonObject defaultArgs = new JsonObject();
            defaultArgs.addProperty("output", item);
            String key = staticLookupKey("find_recipes", defaultArgs);
            if (key != null) {
                knownStaticLookups.putIfAbsent(key, "简报【配方：" + item + "】");
            }
        }
    }

    /**
     * Checks whether an outgoing static planning lookup duplicates a complete, verbatim result already
     * present in the live planning window or current brief. Returns a compact pointer string if duplicated,
     * or {@code null} when the tool should execute normally.
     */
    public synchronized String checkDuplicate(String toolName, JsonObject args, GoalProgress progress) {
        String key = staticLookupKey(toolName, args);
        if (key == null) return null;
        String where = knownStaticLookups.get(key);
        if (where == null) return null;
        // For query_goals(goal_id=...), only dedup if the goal is still incomplete (status hasn't flipped).
        if ("query_goals".equals(toolName) && progress != null) {
            String goalId = string(args, "goal_id").trim();
            if (!goalId.isEmpty() && progress.isCompleted(goalId)) return null;
        }
        return DEDUP_PREFIX + "（见" + where + "，当前背包存量与进度以最新简报为准），无需重复查询。";
    }

    /** Records a completed tool call so subsequent rounds/runs in the same window avoid repeating it. */
    public synchronized void recordCall(String toolName, JsonObject args, String output) {
        if (toolName == null || args == null || output == null || output.isBlank()) return;
        if (isErrorOrTruncated(output) || output.startsWith(DEDUP_PREFIX)) return;

        if ("goal_guidance".equals(toolName)) {
            String summary = string(args, "route_summary").strip();
            if (!summary.isEmpty()) knownPlans.add(summary);
            return;
        }

        String key = staticLookupKey(toolName, args);
        if (key == null) return;

        if ("find_recipes".equals(toolName)) {
            String outItem = string(args, "output").trim();
            if (!outItem.isEmpty()
                    && string(args, "input").isBlank()
                    && string(args, "category").isBlank()
                    && !hasPositiveInt(args, "recipe_index")
                    && (!hasPositiveInt(args, "page") || intOr(args, "page", 1) == 1)
                    && !"categories".equalsIgnoreCase(string(args, "mode").trim())
                    && !isCategoryDirectoryOnly(output)) {
                knownRecipeOutputs.add(outItem.toLowerCase(Locale.ROOT));
            }
            knownStaticLookups.putIfAbsent(key, "上文 find_recipes(" + describeRecipeArgs(args) + ")");
        } else if ("item_info".equals(toolName)) {
            String item = string(args, "item").trim();
            knownStaticLookups.putIfAbsent(key, "上文 item_info(" + item + ")");
        } else if ("query_goals".equals(toolName)) {
            String goalId = string(args, "goal_id").trim();
            if (!goalId.isEmpty()) {
                knownGoalIds.add(goalId);
                knownStaticLookups.putIfAbsent(key, "上文 query_goals(" + goalId + ")");
            }
        }
    }

    /** Canonical deduplication key for static modpack lookup calls; returns {@code null} for non-static tools. */
    static String staticLookupKey(String toolName, JsonObject args) {
        if (toolName == null || args == null) return null;
        return switch (toolName) {
            case "find_recipes" -> {
                String output = string(args, "output").trim().toLowerCase(Locale.ROOT);
                String input = string(args, "input").trim().toLowerCase(Locale.ROOT);
                if (output.isEmpty() && input.isEmpty()) yield null;
                String category = string(args, "category").trim().toLowerCase(Locale.ROOT);
                String mode = string(args, "mode").trim().toLowerCase(Locale.ROOT);
                if (mode.isEmpty()) mode = "auto";
                int recipeIndex = intOr(args, "recipe_index", 0);
                int page = Math.max(1, intOr(args, "page", 1));
                boolean detail = boolOr(args, "detail", false);
                yield "find_recipes|o=" + output + "|i=" + input + "|c=" + category
                        + "|m=" + mode + "|ri=" + recipeIndex + "|p=" + page + "|d=" + detail;
            }
            case "item_info" -> {
                String item = string(args, "item").trim().toLowerCase(Locale.ROOT);
                if (item.isEmpty()) yield null;
                List<String> keys = new ArrayList<>();
                if (args.has("keys") && args.get("keys").isJsonArray()) {
                    JsonArray arr = args.getAsJsonArray("keys");
                    for (JsonElement el : arr) {
                        if (el != null && el.isJsonPrimitive()) {
                            String k = el.getAsString().trim().toLowerCase(Locale.ROOT);
                            if (!k.isEmpty()) keys.add(k);
                        }
                    }
                    Collections.sort(keys);
                }
                yield "item_info|item=" + item + "|keys=" + String.join(",", keys);
            }
            case "query_goals" -> {
                String goalId = string(args, "goal_id").trim();
                // Only deduplicate single-goal detail lookups; chapter/progress list queries reflect live state.
                if (goalId.isEmpty()) yield null;
                yield "query_goals|goal_id=" + goalId;
            }
            default -> null;
        };
    }

    private static String describeRecipeArgs(JsonObject args) {
        String output = string(args, "output").trim();
        String input = string(args, "input").trim();
        String category = string(args, "category").trim();
        StringBuilder sb = new StringBuilder();
        if (!output.isEmpty()) sb.append("output=").append(output);
        if (!input.isEmpty()) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append("input=").append(input);
        }
        if (!category.isEmpty()) sb.append(", category=").append(category);
        int idx = intOr(args, "recipe_index", 0);
        if (idx > 0) sb.append(", recipe_index=").append(idx);
        int page = intOr(args, "page", 1);
        if (page > 1) sb.append(", page=").append(page);
        return sb.toString();
    }

    private static boolean isErrorOrTruncated(String output) {
        String s = output.strip();
        return s.endsWith(PlanningWindow.RESULT_CUT)
                || s.endsWith(PlanningWindow.BRIEF_STALE)
                || s.startsWith("错误")
                || s.startsWith("Error")
                || s.startsWith("拒绝")
                || s.startsWith("失败")
                || s.contains("尚未解锁，不能据此发布任务")
                || s.contains("is not unlocked yet; it cannot be used");
    }

    private static boolean isCategoryDirectoryOnly(String output) {
        // When find_recipes returns only a category directory ("共有 X 种合成方式...指定 category 再查"),
        // we still allow drilling into a specific category or re-reading if needed.
        return output.contains("指定 category") && !output.contains("→") && !output.contains("->");
    }

    private static JsonObject parseArgs(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String string(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static boolean hasPositiveInt(JsonObject obj, String key) {
        return intOr(obj, key, 0) > 0;
    }

    private static int intOr(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean boolOr(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsBoolean();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
