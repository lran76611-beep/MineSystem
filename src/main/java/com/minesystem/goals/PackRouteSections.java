package com.minesystem.goals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The pack route analysis as required sections, filled one tool call at a time: one section per chapter,
 * then the whole-pack overview. The analysis is finished only when every field of every section has real
 * content; the text summary the rest of the mod reads is rendered from these sections.
 *
 * <p>Saved after every successful write (pack-route-sections.json, keyed by the goal-graph fingerprint), so a
 * failed request resumes from the first missing section instead of starting over.
 */
public final class PackRouteSections {
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_RENDERED_SUMMARY = 12000;
    public static final int CHAPTER_FIELD_MAX = 300;
    public static final int OVERVIEW_FIELD_MAX = 800;
    /** Shortest real content: "无" alone is not an answer, "无：本章只是奖励兑换" is. */
    public static final int FIELD_MIN = 6;
    public static final int MAX_MILESTONES = 8;
    public static final int MAX_STAGES = 12;
    public static final int MAX_MAIN_PATH = 40;
    public static final List<String> ROLES = List.of("主线", "支线", "教程", "奖励", "可选");
    public static final List<String> CHAPTER_FIELDS = List.of("role", "role_reason", "prerequisite_ids", "prerequisites",
            "milestones", "unlocks", "difficulties");
    public static final List<String> OVERVIEW_FIELDS = List.of("overview", "stages", "main_path", "main_path_note",
            "opening", "bottlenecks", "optional", "risks");
    private static final Set<String> PLACEHOLDERS = Set.of("无", "没有", "暂无", "未知", "不明", "待定", "待补", "略", "同上",
            "na", "none", "null", "tbd", "todo", "unknown");

    /** One chapter's required fields, as validated. */
    public record Chapter(String role, String roleReason, List<String> prerequisiteIds, String prerequisites,
                          List<String> milestones, String unlocks, String difficulties) { }

    public record Stage(String name, List<String> chapters, String endGoal, String note) { }

    /** The whole-pack fields, as validated. */
    public record Overview(String overview, List<Stage> stages, List<String> mainPath, String mainPathNote,
                           String opening, String bottlenecks, String optional, String risks) { }

    /** What the analysis is reading: chapter ids in order, their titles, and which goals belong to which. */
    public record Graph(List<String> chapterIds, Map<String, String> chapterTitles,
                        Map<String, List<String>> goalsByChapter, Map<String, String> goalTitles,
                        Map<String, Integer> goalIndex) {
        public Set<String> allGoals() { return goalTitles.keySet(); }
        public String chapterOf(String goalId) {
            for (var entry : goalsByChapter.entrySet()) if (entry.getValue().contains(goalId)) return entry.getKey();
            return null;
        }
    }

    private final String fingerprint;
    private final Map<String, Chapter> chapters = new LinkedHashMap<>();
    private Overview overview;

    public PackRouteSections(String fingerprint) {
        this.fingerprint = fingerprint == null ? "" : fingerprint;
    }

    public String fingerprint() { return fingerprint; }
    public synchronized boolean hasChapter(String id) { return chapters.containsKey(id); }
    public synchronized Chapter chapter(String id) { return chapters.get(id); }
    public synchronized int chapterCount() { return chapters.size(); }
    public synchronized Overview overview() { return overview; }
    synchronized void restoreChapter(String id, Chapter previous) {
        if (previous == null) chapters.remove(id); else chapters.put(id, previous);
    }
    synchronized void restoreOverview(Overview previous) { overview = previous; }

    // ---- validation ------------------------------------------------------------------------------------

    /** Null when {@code value} is real content of at most {@code max} characters; otherwise why not. */
    static String fieldError(String field, String value, int max) {
        String text = value == null ? "" : value.strip();
        int length = text.codePointCount(0, text.length());
        if (text.isEmpty()) return field + " 不能为空";
        if (length > max) return field + " 最多 " + max + " 字（现在 " + length + " 字）";
        String bare = meaningfulText(text).toLowerCase(Locale.ROOT);
        int meaningful = bare.codePointCount(0, bare.length());
        if (bare.isEmpty() || placeholderOnly(bare) || meaningful < FIELD_MIN)
            return field + " 需要具体内容；确实没有时写“无”并说明原因（至少 " + FIELD_MIN + " 个有意义字符）";
        return null;
    }

    private static boolean placeholderOnly(String bare) {
        // Repetition or concatenation must not turn placeholders into an explanation.
        boolean[] ends = new boolean[bare.length() + 1];
        ends[0] = true;
        for (int offset = 0; offset < bare.length(); offset++) {
            if (!ends[offset]) continue;
            for (String placeholder : PLACEHOLDERS)
                if (bare.startsWith(placeholder, offset)) ends[offset + placeholder.length()] = true;
        }
        return ends[bare.length()];
    }

    private static String meaningfulText(String text) {
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(codePoint -> {
            int type = Character.getType(codePoint);
            boolean punctuation = type == Character.CONNECTOR_PUNCTUATION || type == Character.DASH_PUNCTUATION
                    || type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION
                    || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
                    || type == Character.OTHER_PUNCTUATION;
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint) && !punctuation)
                out.appendCodePoint(codePoint);
        });
        return out.toString();
    }


    private static String text(JsonObject args, String key) {
        if (args == null || !args.has(key) || !args.get(key).isJsonPrimitive()
                || !args.getAsJsonPrimitive(key).isString()) return "";
        return args.get(key).getAsString().strip();
    }

    private static List<String> ids(JsonObject args, String key) {
        List<String> out = new ArrayList<>();
        if (args == null || !args.has(key)) return null;
        JsonElement value = args.get(key);
        if (!value.isJsonArray()) return null;
        for (JsonElement item : value.getAsJsonArray()) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) return null;
            String id = item.getAsString().strip();
            if (!id.isEmpty() && !out.contains(id)) out.add(id);
        }
        return out;
    }

    /** Validates and stores one chapter's section; returns the problems, empty when written. */
    public synchronized List<String> writeChapter(Graph graph, String chapterId, JsonObject args) {
        List<String> problems = new ArrayList<>();
        List<String> own = graph.goalsByChapter().getOrDefault(chapterId, List.of());
        String role = text(args, "role");
        if (!ROLES.contains(role)) problems.add("role 必须是 " + String.join("/", ROLES) + " 之一");
        addIfError(problems, fieldError("role_reason", text(args, "role_reason"), CHAPTER_FIELD_MAX));
        List<String> prerequisiteIds = ids(args, "prerequisite_ids");
        if (prerequisiteIds == null) problems.add("prerequisite_ids 必须是数组（没有前置时给空数组，并在 prerequisites 里说明）");
        else for (String id : prerequisiteIds)
            if (!graph.allGoals().contains(id) && !graph.chapterIds().contains(id)) problems.add("prerequisite_ids 里的 " + id + " 不是本整合包的目标或章节 ID");
        addIfError(problems, fieldError("prerequisites", text(args, "prerequisites"), CHAPTER_FIELD_MAX));
        List<String> milestones = ids(args, "milestones");
        int least = Math.min(2, own.size());
        if (milestones == null) problems.add("milestones 必须是目标 ID 数组");
        else {
            if (milestones.size() < least || milestones.size() > MAX_MILESTONES)
                problems.add("milestones 需要 " + least + "～" + MAX_MILESTONES + " 个本章目标（本章共 " + own.size() + " 个）");
            for (String id : milestones) if (!own.contains(id)) problems.add("milestones 里的 " + id + " 不是本章的目标");
        }
        addIfError(problems, fieldError("unlocks", text(args, "unlocks"), CHAPTER_FIELD_MAX));
        addIfError(problems, fieldError("difficulties", text(args, "difficulties"), CHAPTER_FIELD_MAX));
        if (problems.isEmpty()) chapters.put(chapterId, new Chapter(role, text(args, "role_reason"), prerequisiteIds,
                text(args, "prerequisites"), milestones, text(args, "unlocks"), text(args, "difficulties")));
        return problems;
    }

    /** Validates and stores the whole-pack section; every chapter must be written first. */
    public synchronized List<String> writeOverview(Graph graph, JsonObject args) {
        List<String> problems = new ArrayList<>();
        List<String> missing = missingChapters(graph);
        if (!missing.isEmpty()) {
            problems.add("还有 " + missing.size() + " 章没写，先用 write_chapter 写完：" + String.join(", ", missing.subList(0, Math.min(8, missing.size()))));
            return problems;
        }
        addIfError(problems, fieldError("overview", text(args, "overview"), OVERVIEW_FIELD_MAX));
        List<Stage> stages = new ArrayList<>();
        JsonElement rawStages = args == null ? null : args.get("stages");
        if (rawStages == null || !rawStages.isJsonArray() || rawStages.getAsJsonArray().isEmpty()
                || rawStages.getAsJsonArray().size() > MAX_STAGES) {
            problems.add("stages 需要 1～" + MAX_STAGES + " 个阶段对象");
        } else {
            int index = 0;
            Set<String> covered = new LinkedHashSet<>();
            for (JsonElement element : rawStages.getAsJsonArray()) {
                index++;
                if (!element.isJsonObject()) { problems.add("stages[" + index + "] 必须是对象"); continue; }
                JsonObject stage = element.getAsJsonObject();
                String name = text(stage, "name");
                if (name.isEmpty() || name.codePointCount(0, name.length()) > 40) problems.add("stages[" + index + "].name 需要 1～40 字");
                List<String> ids = ids(stage, "chapters");
                if (ids == null || ids.isEmpty()) problems.add("stages[" + index + "].chapters 需要至少一个章节 ID");
                else for (String id : ids) {
                    if (!graph.chapterIds().contains(id)) problems.add("stages[" + index + "].chapters 里的 " + id + " 不是章节 ID");
                    covered.add(id);
                }
                String end = text(stage, "end_goal");
                if (!graph.allGoals().contains(end)) problems.add("stages[" + index + "].end_goal 必须是一个目标 ID");
                String note = text(stage, "note");
                addIfError(problems, fieldError("stages[" + index + "].note", note, CHAPTER_FIELD_MAX));
                stages.add(new Stage(name, ids == null ? List.of() : ids, end, note));
            }
            for (String id : graph.chapterIds()) {
                Chapter chapter = chapters.get(id);
                if (chapter != null && "主线".equals(chapter.role()) && !covered.contains(id))
                    problems.add("主线章节 " + id + " 没有放进任何阶段");
            }
        }
        List<String> mainPath = ids(args, "main_path");
        if (mainPath == null || mainPath.isEmpty() || mainPath.size() > MAX_MAIN_PATH)
            problems.add("main_path 需要 1～" + MAX_MAIN_PATH + " 个按顺序排列的目标 ID");
        else for (String id : mainPath) if (!graph.allGoals().contains(id)) problems.add("main_path 里的 " + id + " 不是目标 ID");
        addIfError(problems, fieldError("main_path_note", text(args, "main_path_note"), OVERVIEW_FIELD_MAX));
        for (String field : List.of("opening", "bottlenecks", "optional", "risks"))
            addIfError(problems, fieldError(field, text(args, field), OVERVIEW_FIELD_MAX));
        Overview candidate = new Overview(text(args, "overview"), stages, mainPath, text(args, "main_path_note"),
                text(args, "opening"), text(args, "bottlenecks"), text(args, "optional"), text(args, "risks"));
        if (problems.isEmpty()) {
            int globalLength = renderGlobal(graph, candidate).length();
            if (globalLength > MAX_RENDERED_SUMMARY)
                problems.add("全包栏目展开后为 " + globalLength + " 字，超过摘要上限 " + MAX_RENDERED_SUMMARY
                        + "；请缩短阶段/目标/章节标签或减少 main_path 项，再重试 write_overview");
            else overview = candidate;
        }
        return problems;
    }

    private static void addIfError(List<String> problems, String error) {
        if (error != null) problems.add(error);
    }

    public synchronized List<String> missingChapters(Graph graph) {
        List<String> missing = new ArrayList<>();
        for (String id : graph.chapterIds()) if (!chapters.containsKey(id)) missing.add(id);
        return missing;
    }

    /** Everything still required before the analysis may finish; empty when complete. */
    public synchronized List<String> missing(Graph graph) {
        List<String> out = new ArrayList<>();
        for (String id : missingChapters(graph)) out.add("chapter:" + id);
        if (overview == null) out.add("overview");
        return out;
    }

    // ---- rendering -------------------------------------------------------------------------------------

    /** The summary every other part of the mod reads; chapter rows are the only truncatable part. */
    public synchronized String render(Graph graph, int limit) {
        if (overview == null) return "";
        StringBuilder out = renderGlobal(graph, overview);
        if (out.length() > limit)
            throw new IllegalArgumentException("summary limit is smaller than the complete global route sections");
        for (String id : graph.chapterIds()) {
            Chapter chapter = chapters.get(id);
            if (chapter == null) continue;
            String line = "- " + graph.chapterTitles().getOrDefault(id, id) + " [" + id + "] "
                    + chapter.role() + "：" + clip(chapter.unlocks(), 60) + '\n';
            if (out.length() + line.length() > limit) break;
            out.append(line);
        }
        return out.toString().strip();
    }

    private static StringBuilder renderGlobal(Graph graph, Overview overview) {
        StringBuilder out = new StringBuilder();
        out.append("【概况】").append(overview.overview()).append('\n');
        out.append("【发展阶段】\n");
        int index = 0;
        for (Stage stage : overview.stages()) {
            out.append(++index).append(". ").append(stage.name()).append("（章节：");
            List<String> names = new ArrayList<>();
            for (String id : stage.chapters()) names.add(graph.chapterTitles().getOrDefault(id, id));
            out.append(String.join("、", names)).append("；结束于 ").append(goalLabel(graph, stage.endGoal()))
                    .append("）：").append(stage.note()).append('\n');
        }
        out.append("【主线顺序】");
        List<String> path = new ArrayList<>();
        for (String id : overview.mainPath()) path.add(goalLabel(graph, id));
        out.append(String.join(" → ", path)).append("\n").append(overview.mainPathNote()).append('\n');
        out.append("【开局指引】").append(overview.opening()).append('\n');
        out.append("【关键瓶颈】").append(overview.bottlenecks()).append('\n');
        out.append("【支线与可选】").append(overview.optional()).append('\n');
        out.append("【风险与未知】").append(overview.risks()).append('\n');
        out.append("【各章定位】（详情用 pack_route read 并给 chapter 参数查看）\n");
        return out;
    }


    /** One chapter's full section, for pack_route read(chapter=...). */
    public synchronized String chapterDetail(Graph graph, String id) {
        Chapter chapter = chapters.get(id);
        if (chapter == null) return null;
        List<String> milestones = new ArrayList<>();
        for (String goal : chapter.milestones()) milestones.add(goalLabel(graph, goal));
        List<String> prerequisites = new ArrayList<>();
        for (String other : chapter.prerequisiteIds())
            prerequisites.add(graph.chapterTitles().containsKey(other) ? "章节 " + graph.chapterTitles().get(other) : goalLabel(graph, other));
        return "章节 " + graph.chapterTitles().getOrDefault(id, id) + " [" + id + "]\n"
                + "定位：" + chapter.role() + "（" + chapter.roleReason() + "）\n"
                + "前置：" + (prerequisites.isEmpty() ? "" : String.join("、", prerequisites) + "；") + chapter.prerequisites() + "\n"
                + "关键节点：" + String.join("、", milestones) + "\n"
                + "产出与解锁：" + chapter.unlocks() + "\n"
                + "难点与待核实：" + chapter.difficulties();
    }

    private static String goalLabel(Graph graph, String id) {
        String title = graph.goalTitles().get(id);
        return title == null || title.isBlank() ? id : title + "[" + id + "]";
    }

    private static String clip(String text, int max) {
        return text.codePointCount(0, text.length()) <= max
                ? text : text.substring(0, text.offsetByCodePoints(0, max)) + "…";
    }

    // ---- persistence -----------------------------------------------------------------------------------

    public static File file(File slotDir) {
        return new File(slotDir, "pack-route-sections.json");
    }

    /** The saved sections for {@code fingerprint}; a missing, foreign or unreadable file starts empty. */
    public static PackRouteSections load(File slotDir, String fingerprint) {
        PackRouteSections sections = new PackRouteSections(fingerprint);
        if (slotDir == null) return sections;
        File source = file(slotDir);
        if (!Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) return sections;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(source.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.get("version").getAsInt() != FORMAT_VERSION || !fingerprint.equals(root.get("fingerprint").getAsString()))
                return sections;
            for (var entry : root.getAsJsonObject("chapters").entrySet()) {
                JsonObject value = entry.getValue().getAsJsonObject();
                sections.chapters.put(entry.getKey(), new Chapter(value.get("role").getAsString(),
                        value.get("role_reason").getAsString(), strings(value.getAsJsonArray("prerequisite_ids")),
                        value.get("prerequisites").getAsString(), strings(value.getAsJsonArray("milestones")),
                        value.get("unlocks").getAsString(), value.get("difficulties").getAsString()));
            }
            if (root.has("overview") && root.get("overview").isJsonObject()) {
                JsonObject value = root.getAsJsonObject("overview");
                List<Stage> stages = new ArrayList<>();
                for (JsonElement element : value.getAsJsonArray("stages")) {
                    JsonObject stage = element.getAsJsonObject();
                    stages.add(new Stage(stage.get("name").getAsString(), strings(stage.getAsJsonArray("chapters")),
                            stage.get("end_goal").getAsString(), stage.get("note").getAsString()));
                }
                sections.overview = new Overview(value.get("overview").getAsString(), stages,
                        strings(value.getAsJsonArray("main_path")), value.get("main_path_note").getAsString(),
                        value.get("opening").getAsString(), value.get("bottlenecks").getAsString(),
                        value.get("optional").getAsString(), value.get("risks").getAsString());
            }
        } catch (Exception unreadable) {
            return new PackRouteSections(fingerprint);
        }
        return sections;
    }
    /** Loads only saved values that still validate against the current graph. */
    public static PackRouteSections load(File slotDir, String fingerprint, Graph graph) {
        PackRouteSections loaded = load(slotDir, fingerprint);
        if (graph == null) return loaded;
        Map<String, Chapter> savedChapters = new LinkedHashMap<>(loaded.chapters);
        loaded.chapters.clear();
        for (var entry : savedChapters.entrySet()) {
            JsonObject args = new JsonObject();
            Chapter chapter = entry.getValue();
            args.addProperty("role", chapter.role());
            args.addProperty("role_reason", chapter.roleReason());
            args.add("prerequisite_ids", array(chapter.prerequisiteIds()));
            args.addProperty("prerequisites", chapter.prerequisites());
            args.add("milestones", array(chapter.milestones()));
            args.addProperty("unlocks", chapter.unlocks());
            args.addProperty("difficulties", chapter.difficulties());
            if (graph.chapterIds().contains(entry.getKey())) loaded.writeChapter(graph, entry.getKey(), args);
        }
        Overview savedOverview = loaded.overview;
        loaded.overview = null;
        if (savedOverview != null && loaded.missingChapters(graph).isEmpty()) {
            JsonObject args = new JsonObject();
            args.addProperty("overview", savedOverview.overview());
            JsonArray stages = new JsonArray();
            for (Stage stage : savedOverview.stages()) {
                JsonObject item = new JsonObject();
                item.addProperty("name", stage.name());
                item.add("chapters", array(stage.chapters()));
                item.addProperty("end_goal", stage.endGoal());
                item.addProperty("note", stage.note());
                stages.add(item);
            }
            args.add("stages", stages);
            args.add("main_path", array(savedOverview.mainPath()));
            args.addProperty("main_path_note", savedOverview.mainPathNote());
            args.addProperty("opening", savedOverview.opening());
            args.addProperty("bottlenecks", savedOverview.bottlenecks());
            args.addProperty("optional", savedOverview.optional());
            args.addProperty("risks", savedOverview.risks());
            loaded.writeOverview(graph, args);
        }
        return loaded;
    }

    private static List<String> strings(JsonArray array) {
        List<String> out = new ArrayList<>();
        if (array != null) for (JsonElement element : array) out.add(element.getAsString());
        return out;
    }

    private static JsonArray array(List<String> values) {
        JsonArray out = new JsonArray();
        for (String value : values) out.add(value);
        return out;
    }

    public synchronized JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", FORMAT_VERSION);
        root.addProperty("fingerprint", fingerprint);
        JsonObject chapterJson = new JsonObject();
        for (var entry : chapters.entrySet()) {
            Chapter chapter = entry.getValue();
            JsonObject value = new JsonObject();
            value.addProperty("role", chapter.role());
            value.addProperty("role_reason", chapter.roleReason());
            value.add("prerequisite_ids", array(chapter.prerequisiteIds()));
            value.addProperty("prerequisites", chapter.prerequisites());
            value.add("milestones", array(chapter.milestones()));
            value.addProperty("unlocks", chapter.unlocks());
            value.addProperty("difficulties", chapter.difficulties());
            chapterJson.add(entry.getKey(), value);
        }
        root.add("chapters", chapterJson);
        if (overview != null) {
            JsonObject value = new JsonObject();
            value.addProperty("overview", overview.overview());
            JsonArray stages = new JsonArray();
            for (Stage stage : overview.stages()) {
                JsonObject item = new JsonObject();
                item.addProperty("name", stage.name());
                item.add("chapters", array(stage.chapters()));
                item.addProperty("end_goal", stage.endGoal());
                item.addProperty("note", stage.note());
                stages.add(item);
            }
            value.add("stages", stages);
            value.add("main_path", array(overview.mainPath()));
            value.addProperty("main_path_note", overview.mainPathNote());
            value.addProperty("opening", overview.opening());
            value.addProperty("bottlenecks", overview.bottlenecks());
            value.addProperty("optional", overview.optional());
            value.addProperty("risks", overview.risks());
            root.add("overview", value);
        }
        return root;
    }

    /** Atomic replace; a failed write leaves the previous file. */
    public void save(File slotDir) throws IOException {
        if (slotDir == null) throw new IOException("no slot directory");
        if (!slotDir.isDirectory() && !slotDir.mkdirs() && !slotDir.isDirectory()) throw new IOException("cannot create slot directory");
        File target = file(slotDir);
        File temp = new File(target.getPath() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.writeString(temp.toPath(), toJson().toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
