package com.minesystem.goals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The whole goal graph as one compact text for the route analysis (docs/HANDOFF_ROUTE_THREE_STEPS.md).
 *
 * <p>Chapters and goals are written under short aliases (c1, g1, ...) instead of their ids: FTB ids are long
 * hex strings, and two thousand goals each naming their prerequisites by id would spend most of the request
 * on ids. The model writes the aliases back; {@link #toReal} turns them into ids before validation, and
 * {@link #toAlias} turns ids in validation messages back into the names the model knows.
 *
 * <p>A goal is one line: its title, what completes it, and what it needs. Descriptions, rewards and layout
 * stay out - the route is about order, not about any one goal's text.
 */
public final class PackRouteMap {
    /** Above this the condition column is dropped; above twice this, long chapters are cut. */
    static final int SOFT_LIMIT = 400_000;
    static final int CHAPTER_GOAL_CAP = 120;
    static final int TITLE_MAX = 40;
    static final int DESC_MAX = 150;

    private final PackRouteSections.Graph graph;
    private final Map<String, String> aliasOf = new HashMap<>();
    private final Map<String, String> realOf = new HashMap<>();
    private final String text;

    private PackRouteMap(PackRouteSections.Graph graph, GoalSet set) {
        this.graph = graph;
        realOf.putAll(aliases(graph));
        for (var entry : realOf.entrySet()) aliasOf.put(entry.getValue(), entry.getKey());
        String full = render(set, true, Integer.MAX_VALUE);
        if (full.length() > SOFT_LIMIT) full = render(set, false, Integer.MAX_VALUE);
        if (full.length() > SOFT_LIMIT * 2) full = render(set, false, CHAPTER_GOAL_CAP);
        this.text = full;
    }

    /**
     * Alias to id: chapters c1... in the graph's order, then goals g1... chapter by chapter. Depends on the
     * graph alone, so a saved route can be read back with the same names it was written in.
     */
    static Map<String, String> aliases(PackRouteSections.Graph graph) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int chapter = 0, goal = 0;
        for (String id : graph.chapterIds()) if (seen.add(id)) out.put("c" + (++chapter), id);
        for (String id : graph.chapterIds()) for (String goalId : graph.goalsByChapter().getOrDefault(id, List.of()))
            if (seen.add(goalId)) out.put("g" + (++goal), goalId);
        return out;
    }

    /** An alias standing alone, and any bracket the model opened right after it to write the title itself. */
    private static final java.util.regex.Pattern ALIAS_IN_TEXT = java.util.regex.Pattern.compile(
            "(?<![A-Za-z0-9_])([cg][0-9]+)(?![A-Za-z0-9_])(\\s*[「『“\"（(《\\[])?");

    /**
     * Prose the model wrote in aliases ("先做 g184 精密构件"), as the rest of the mod must read it: a chapter
     * by its title, a goal by its title and id. The aliases mean nothing outside the analysis - later planning
     * read the saved route and copied "g271" into a goal's notes. When the model already followed an alias
     * with a bracketed title, the alias becomes just the id. Unknown tokens stay as written.
     */
    static String titled(PackRouteSections.Graph graph, Map<String, String> aliases, String text) {
        if (text == null || text.isEmpty() || aliases.isEmpty()) return text;
        java.util.regex.Matcher matcher = ALIAS_IN_TEXT.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String id = aliases.get(matcher.group(1));
            String replacement;
            if (id == null) replacement = matcher.group();
            else if (graph.chapterTitles().containsKey(id))
                replacement = matcher.group(2) != null ? matcher.group(2).stripLeading()
                        : "「" + clip(oneLine(graph.chapterTitles().get(id)), TITLE_MAX) + "」";
            else {
                String title = clip(oneLine(graph.goalTitles().getOrDefault(id, "")), TITLE_MAX);
                replacement = matcher.group(2) != null ? "[" + id + "]" + matcher.group(2).stripLeading()
                        : title.isBlank() ? "[" + id + "]" : "「" + title + "」[" + id + "]";
            }
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public static PackRouteMap build(GoalSet set, PackRouteSections.Graph graph) {
        return new PackRouteMap(graph, set);
    }

    public String text() { return text; }
    public PackRouteSections.Graph graph() { return graph; }
    public String alias(String id) { return aliasOf.getOrDefault(id, id); }

    private String render(GoalSet set, boolean conditions, int perChapter) {
        StringBuilder out = new StringBuilder();
        int goals = graph.goalTitles().size();
        out.append("整合包目标图：").append(graph.chapterIds().size()).append(" 章，").append(goals).append(" 个目标。")
                .append("章节记作 c1、c2……，目标记作 g1、g2……；写路线时只用这些编号。\n")
                .append("每行一个目标：编号 标题");
        if (conditions) out.append(" ｜ 完成条件");
        out.append(" ｜ ← 前置目标（“任意N”表示满足其中 N 个即可）。“任务书确认”表示在 FTB 任务书里点击完成。\n");
        for (String chapterId : graph.chapterIds()) {
            List<String> own = graph.goalsByChapter().getOrDefault(chapterId, List.of());
            out.append("\n## ").append(alias(chapterId)).append(' ')
                    .append(clip(graph.chapterTitles().getOrDefault(chapterId, chapterId), TITLE_MAX))
                    .append("（").append(own.size()).append(" 个目标）\n");
            String desc = chapterDesc(set, chapterId);
            if (!desc.isBlank()) out.append("描述：").append(clip(oneLine(desc), DESC_MAX)).append('\n');
            int shown = 0;
            for (String goalId : own) {
                if (shown++ >= perChapter) {
                    out.append("……另有 ").append(own.size() - perChapter).append(" 个目标未列出\n");
                    break;
                }
                BaseGoal goal = set == null ? null : set.node(goalId);
                out.append(alias(goalId)).append(' ').append(clip(oneLine(graph.goalTitles().getOrDefault(goalId, "")), TITLE_MAX));
                if (conditions && goal != null) {
                    String condition = conditionText(goal);
                    if (!condition.isEmpty()) out.append(" ｜ ").append(condition);
                }
                if (goal != null && goal.requires != null && !goal.requires.isEmpty()) {
                    List<String> needs = new ArrayList<>();
                    for (String requirement : goal.requires) needs.add(alias(requirement));
                    out.append(" ｜ ← ");
                    if (goal.requiredCount() < goal.requires.size()) out.append("任意").append(goal.requiredCount()).append(':');
                    out.append(String.join(",", needs));
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    private static String chapterDesc(GoalSet set, String chapterId) {
        if (set == null || set.chapters == null) return "";
        for (GoalSet.Chapter chapter : set.chapters)
            if (chapter != null && chapterId.equals(chapter.id)) return chapter.desc == null ? "" : chapter.desc;
        return "";
    }

    /** At most two conditions, item ids without the minecraft: prefix. */
    static String conditionText(BaseGoal goal) {
        List<String> parts = new ArrayList<>();
        List<BaseGoal.Completion> all = goal.conditions();
        for (BaseGoal.Completion condition : all) {
            if (parts.size() >= 2) break;
            if (condition == null) continue;
            if (com.minesystem.tasks.Step.FTB_TASK.equals(condition.type)
                    || com.minesystem.tasks.Step.FTB_QUEST.equals(condition.type)) parts.add("任务书确认");
            else if (condition.isManual()) parts.add("手动");
            else {
                String target = condition.target == null ? "" : condition.target.replace("minecraft:", "");
                parts.add(condition.type + " " + target + (condition.amount > 1 ? "×" + condition.amount : ""));
            }
        }
        if (all.size() > parts.size() && !parts.isEmpty()) parts.add("等" + all.size() + "项");
        return String.join("；", parts);
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        return text.codePointCount(0, text.length()) <= max ? text : text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    // ---- aliases in and out ------------------------------------------------------------------------------

    private String real(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return realOf.getOrDefault(trimmed, trimmed);
    }

    private JsonArray realArray(JsonElement element) {
        if (element == null || !element.isJsonArray()) return null;
        JsonArray out = new JsonArray();
        for (JsonElement item : element.getAsJsonArray()) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) out.add(real(item.getAsString()));
            else out.add(item);
        }
        return out;
    }

    /** A copy of a step's arguments with every alias replaced by its id; anything unknown is left for validation. */
    public JsonObject toReal(JsonObject args) {
        if (args == null) return null;
        JsonObject out = args.deepCopy();
        if (out.has("roles") && out.get("roles").isJsonObject()) {
            JsonObject roles = new JsonObject();
            for (var entry : out.getAsJsonObject("roles").entrySet()) roles.add(real(entry.getKey()), entry.getValue());
            out.add("roles", roles);
        }
        if (out.has("stages") && out.get("stages").isJsonArray()) {
            for (JsonElement element : out.getAsJsonArray("stages")) {
                if (!element.isJsonObject()) continue;
                JsonObject stage = element.getAsJsonObject();
                JsonArray chapters = realArray(stage.get("chapters"));
                if (chapters != null) stage.add("chapters", chapters);
                if (stage.has("end_goal") && stage.get("end_goal").isJsonPrimitive())
                    stage.addProperty("end_goal", real(stage.get("end_goal").getAsString()));
            }
        }
        JsonArray path = realArray(out.get("main_path"));
        if (path != null) out.add("main_path", path);
        return out;
    }

    /** Validation messages name ids; the model only knows the aliases. */
    public String toAlias(String message) {
        if (message == null) return "";
        String out = message;
        // Longest ids first, so an id that contains another is replaced whole.
        List<String> ids = new ArrayList<>(aliasOf.keySet());
        ids.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String id : ids) if (id.length() >= 3 && out.contains(id)) out = out.replace(id, aliasOf.get(id));
        return out;
    }
}
