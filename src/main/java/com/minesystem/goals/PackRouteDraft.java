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
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The pack route as three steps the model writes in turn (docs/HANDOFF_ROUTE_THREE_STEPS.md): the structure
 * (a role for every chapter, and the stages), the main line (the ordered key goals, its note, the opening),
 * and the notes (overview, bottlenecks, optional content, risks). It is a route, not a description of every
 * chapter: no chapter gets prose of its own.
 *
 * <p>Each step is small enough to fit one response with room to spare, so a response cut off at the output
 * limit costs one retry of one step rather than the whole route. Saved after every step
 * (pack-route-steps.json, keyed by the goal-graph fingerprint), so a failed or interrupted analysis resumes at
 * the first missing step. The field rules are those of the earlier sections (real content, length limits,
 * ids that exist); the text summary the rest of the mod reads is rendered from the three steps.
 */
public final class PackRouteDraft {
    public static final int FORMAT_VERSION = 1;
    public static final int STEPS = 3;
    /**
     * A storage bound, not a writing target. Each field has its own cap; the total also depends on how many goals
     * the prose names, each expanded from a short alias to its title and id after the model has written it - so a
     * big pack went over the old 12000 with every field inside its cap, and no rewrite of the last step could fix it.
     * (The retired per-chapter analysis, {@link PackRouteSections}, keeps its own 12000.)
     */
    public static final int MAX_RENDERED_SUMMARY = 60000;
    public static final int STAGE_NOTE_MAX = PackRouteSections.CHAPTER_FIELD_MAX;
    public static final int FIELD_MAX = PackRouteSections.OVERVIEW_FIELD_MAX;
    public static final int MAX_STAGES = PackRouteSections.MAX_STAGES;
    public static final int MAX_MAIN_PATH = PackRouteSections.MAX_MAIN_PATH;
    public static final List<String> ROLES = PackRouteSections.ROLES;

    public record Stage(String name, List<String> chapters, String endGoal, String note) { }

    /** Step 1: what each chapter is for, and the stages the pack's progress falls into. */
    public record Structure(Map<String, String> roles, List<Stage> stages) { }

    /** Step 2: the main line as ordered goals, with its note and how to open the pack. */
    public record MainLine(List<String> mainPath, String note, String opening) { }

    /** Step 3: what the route says around the line. */
    public record Notes(String overview, String bottlenecks, String optional, String risks) { }

    private final String fingerprint;
    private Structure structure;
    private MainLine mainLine;
    private Notes notes;

    public PackRouteDraft(String fingerprint) {
        this.fingerprint = fingerprint == null ? "" : fingerprint;
    }

    public String fingerprint() { return fingerprint; }
    public synchronized Structure structure() { return structure; }
    public synchronized MainLine mainLine() { return mainLine; }
    public synchronized Notes notes() { return notes; }

    /** The first step still to write (1-3), or 0 when the route is complete. */
    public synchronized int nextStep() {
        if (structure == null) return 1;
        if (mainLine == null) return 2;
        if (notes == null) return 3;
        return 0;
    }

    public synchronized int stepsDone() {
        return (structure == null ? 0 : 1) + (mainLine == null ? 0 : 1) + (notes == null ? 0 : 1);
    }

    // ---- validation ------------------------------------------------------------------------------------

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

    private static void addIfError(List<String> problems, String error) {
        if (error != null) problems.add(error);
    }

    /**
     * Step 1. {@code roles} is an object from chapter id to one of {@link #ROLES}, covering every chapter;
     * {@code stages} is 1-12 objects of name, chapters, end_goal and note, and every main-line chapter is in
     * one of them. Returns the problems; empty when the step was taken.
     */
    public synchronized List<String> writeStructure(PackRouteSections.Graph graph, JsonObject args) {
        List<String> problems = new ArrayList<>();
        Map<String, String> roles = new LinkedHashMap<>();
        JsonElement rawRoles = args == null ? null : args.get("roles");
        if (rawRoles == null || !rawRoles.isJsonObject()) {
            problems.add("roles 必须是对象：每个章节 ID 对应一个定位");
        } else {
            JsonObject given = rawRoles.getAsJsonObject();
            for (var entry : given.entrySet()) {
                if (!graph.chapterIds().contains(entry.getKey())) problems.add("roles 里的 " + entry.getKey() + " 不是章节 ID");
            }
            List<String> missing = new ArrayList<>();
            for (String id : graph.chapterIds()) {
                JsonElement value = given.get(id);
                String role = value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                        ? value.getAsString().strip() : "";
                if (value == null) missing.add(id);
                else if (!ROLES.contains(role)) problems.add("roles." + id + " 必须是 " + String.join("/", ROLES) + " 之一");
                else roles.put(id, role);
            }
            if (!missing.isEmpty()) problems.add("roles 缺少 " + missing.size() + " 个章节：" + String.join(", ", missing.subList(0, Math.min(10, missing.size()))));
        }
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
                List<String> chapters = ids(stage, "chapters");
                if (chapters == null || chapters.isEmpty()) problems.add("stages[" + index + "].chapters 需要至少一个章节 ID");
                else for (String id : chapters) {
                    if (!graph.chapterIds().contains(id)) problems.add("stages[" + index + "].chapters 里的 " + id + " 不是章节 ID");
                    covered.add(id);
                }
                String end = text(stage, "end_goal");
                if (!graph.allGoals().contains(end)) problems.add("stages[" + index + "].end_goal 必须是一个目标 ID");
                String note = text(stage, "note");
                addIfError(problems, PackRouteSections.fieldError("stages[" + index + "].note", note, STAGE_NOTE_MAX));
                stages.add(new Stage(name, chapters == null ? List.of() : chapters, end, note));
            }
            for (var entry : roles.entrySet())
                if ("主线".equals(entry.getValue()) && !covered.contains(entry.getKey()))
                    problems.add("主线章节 " + entry.getKey() + " 没有放进任何阶段");
        }
        if (problems.isEmpty()) structure = new Structure(roles, stages);
        return problems;
    }

    /** Step 2: main_path (1-40 goal ids, in order), main_path_note and opening. */
    public synchronized List<String> writeMainLine(PackRouteSections.Graph graph, JsonObject args) {
        List<String> problems = new ArrayList<>();
        List<String> mainPath = ids(args, "main_path");
        if (mainPath == null || mainPath.isEmpty() || mainPath.size() > MAX_MAIN_PATH)
            problems.add("main_path 需要 1～" + MAX_MAIN_PATH + " 个按顺序排列的目标 ID");
        else for (String id : mainPath) if (!graph.allGoals().contains(id)) problems.add("main_path 里的 " + id + " 不是目标 ID");
        addIfError(problems, PackRouteSections.fieldError("main_path_note", text(args, "main_path_note"), FIELD_MAX));
        addIfError(problems, PackRouteSections.fieldError("opening", text(args, "opening"), FIELD_MAX));
        if (problems.isEmpty()) mainLine = new MainLine(mainPath, text(args, "main_path_note"), text(args, "opening"));
        return problems;
    }

    /** Step 3: overview, bottlenecks, optional and risks; each field has its own cap, the whole route has none to meet. */
    public synchronized List<String> writeNotes(PackRouteSections.Graph graph, JsonObject args) {
        List<String> problems = new ArrayList<>();
        for (String field : List.of("overview", "bottlenecks", "optional", "risks"))
            addIfError(problems, PackRouteSections.fieldError(field, text(args, field), FIELD_MAX));
        if (!problems.isEmpty()) return problems;
        notes = new Notes(text(args, "overview"), text(args, "bottlenecks"), text(args, "optional"), text(args, "risks"));
        return problems;
    }

    /** One step's arguments, by number. */
    public synchronized List<String> write(int step, PackRouteSections.Graph graph, JsonObject args) {
        return switch (step) {
            case 1 -> writeStructure(graph, args);
            case 2 -> writeMainLine(graph, args);
            case 3 -> writeNotes(graph, args);
            default -> List.of("unknown step " + step);
        };
    }

    /** Undoes a step whose save failed, so memory never claims more than the file holds. */
    synchronized void forget(int step) {
        reasoning.remove(step);
        switch (step) {
            case 1 -> structure = null;
            case 2 -> mainLine = null;
            case 3 -> notes = null;
            default -> { }
        }
    }

    // ---- rendering -------------------------------------------------------------------------------------

    /** The summary every other part of the mod reads; chapter-role rows are the only truncatable part. */
    public synchronized String render(PackRouteSections.Graph graph, int limit) {
        if (nextStep() != 0) return "";
        StringBuilder out = renderGlobal(graph, structure, mainLine, notes);
        if (out.length() > limit)
            throw new IllegalArgumentException("summary limit is smaller than the complete route");
        for (String id : graph.chapterIds()) {
            String role = structure.roles().get(id);
            if (role == null) continue;
            String line = "- " + graph.chapterTitles().getOrDefault(id, id) + " [" + id + "] " + role + '\n';
            if (out.length() + line.length() > limit) break;
            out.append(line);
        }
        return out.toString().strip();
    }

    private static StringBuilder renderGlobal(PackRouteSections.Graph graph, Structure structure, MainLine mainLine, Notes notes) {
        // The prose is stored as the model wrote it, in the analysis's aliases, so a resumed analysis reads
        // its own words back; everyone else reads titles and ids.
        Map<String, String> aliases = PackRouteMap.aliases(graph);
        java.util.function.UnaryOperator<String> prose = text -> PackRouteMap.titled(graph, aliases, text);
        StringBuilder out = new StringBuilder();
        out.append("【概况】").append(prose.apply(notes.overview())).append('\n');
        out.append("【发展阶段】\n");
        int index = 0;
        for (Stage stage : structure.stages()) {
            out.append(++index).append(". ").append(prose.apply(stage.name())).append("（章节：");
            List<String> names = new ArrayList<>();
            for (String id : stage.chapters()) names.add(graph.chapterTitles().getOrDefault(id, id));
            out.append(String.join("、", names)).append("；结束于 ").append(goalLabel(graph, stage.endGoal()))
                    .append("）：").append(prose.apply(stage.note())).append('\n');
        }
        out.append("【主线顺序】");
        List<String> path = new ArrayList<>();
        for (String id : mainLine.mainPath()) path.add(goalLabel(graph, id));
        out.append(String.join(" → ", path)).append("\n").append(prose.apply(mainLine.note())).append('\n');
        out.append("【开局指引】").append(prose.apply(mainLine.opening())).append('\n');
        out.append("【关键瓶颈】").append(prose.apply(notes.bottlenecks())).append('\n');
        out.append("【支线与可选】").append(prose.apply(notes.optional())).append('\n');
        out.append("【风险与未知】").append(prose.apply(notes.risks())).append('\n');
        out.append("【各章定位】（某章的目标清单用 pack_route read 并给 chapter 参数查看）\n");
        return out;
    }

    /**
     * The route around one goal (or, with none, around the first main-line goal not yet done): the overview,
     * the stage its chapter is in and the stage after it, its chapter's role, the next {@code ahead} main-line
     * goals not yet done, and the opening while the user is still at the start. Null before all three steps.
     */
    public synchronized String excerpt(PackRouteSections.Graph graph, String goalId,
                                       java.util.function.Predicate<String> completed, int ahead) {
        if (nextStep() != 0) return null;
        Map<String, String> aliases = PackRouteMap.aliases(graph);
        java.util.function.UnaryOperator<String> prose = text -> PackRouteMap.titled(graph, aliases, text);
        List<String> path = mainLine.mainPath();
        int start = goalId == null ? -1 : path.indexOf(goalId);
        if (start < 0) {
            start = 0;
            while (start < path.size() && completed.test(path.get(start))) start++;
        }
        String chapter = goalId != null ? graph.chapterOf(goalId)
                : start < path.size() ? graph.chapterOf(path.get(start)) : null;
        StringBuilder out = new StringBuilder();
        out.append("【概况】").append(prose.apply(notes.overview())).append('\n');
        int stageAt = -1;
        for (int i = 0; i < structure.stages().size() && chapter != null; i++)
            if (structure.stages().get(i).chapters().contains(chapter)) { stageAt = i; break; }
        if (stageAt >= 0) {
            Stage stage = structure.stages().get(stageAt);
            out.append("【当前阶段】").append(prose.apply(stage.name())).append("（结束于 ")
                    .append(goalLabel(graph, stage.endGoal())).append("）：").append(prose.apply(stage.note())).append('\n');
            if (stageAt + 1 < structure.stages().size())
                out.append("【下一阶段】").append(prose.apply(structure.stages().get(stageAt + 1).name())).append('\n');
        }
        if (chapter != null)
            out.append("【所在章节】").append(graph.chapterTitles().getOrDefault(chapter, chapter)).append("：")
                    .append(structure.roles().getOrDefault(chapter, "未定")).append('\n');
        List<String> next = new ArrayList<>();
        for (int i = start; i < path.size() && next.size() < ahead; i++)
            if (!completed.test(path.get(i))) next.add(goalLabel(graph, path.get(i)));
        if (!next.isEmpty()) out.append("【主线接下来】").append(String.join(" → ", next)).append('\n');
        if (start <= 5 || stageAt == 0) out.append("【开局指引】").append(prose.apply(mainLine.opening())).append('\n');
        return out.toString().strip();
    }

    /** One chapter for pack_route read(chapter=...): its role, the stages it is in, and its goals. */
    public synchronized String chapterDetail(PackRouteSections.Graph graph, String id, int maxGoals) {
        if (structure == null || !graph.chapterIds().contains(id)) return null;
        List<String> stages = new ArrayList<>();
        for (Stage stage : structure.stages())
            if (stage.chapters().contains(id)) stages.add(PackRouteMap.titled(graph, PackRouteMap.aliases(graph), stage.name()));
        List<String> goals = graph.goalsByChapter().getOrDefault(id, List.of());
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < goals.size() && i < maxGoals; i++) labels.add(goalLabel(graph, goals.get(i)));
        return "章节 " + graph.chapterTitles().getOrDefault(id, id) + " [" + id + "]\n"
                + "定位：" + structure.roles().getOrDefault(id, "未定") + "\n"
                + "所在阶段：" + (stages.isEmpty() ? "（不在任何阶段）" : String.join("、", stages)) + "\n"
                + "目标（" + goals.size() + " 个" + (goals.size() > maxGoals ? "，列出前 " + maxGoals + " 个" : "") + "）："
                + String.join("、", labels);
    }

    private static String goalLabel(PackRouteSections.Graph graph, String id) {
        String title = graph.goalTitles().get(id);
        return title == null || title.isBlank() ? id : title + "[" + id + "]";
    }

    // ---- persistence -----------------------------------------------------------------------------------

    public static File file(File slotDir) {
        return new File(slotDir, "pack-route-steps.json");
    }

    /** The saved steps for {@code fingerprint}, re-validated against {@code graph}; anything else starts empty. */
    public static PackRouteDraft load(File slotDir, String fingerprint, PackRouteSections.Graph graph) {
        PackRouteDraft draft = new PackRouteDraft(fingerprint);
        if (slotDir == null) return draft;
        File source = file(slotDir);
        if (!Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) return draft;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(source.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.get("version").getAsInt() != FORMAT_VERSION || !draft.fingerprint.equals(root.get("fingerprint").getAsString()))
                return draft;
            if (graph == null) return draft;
            // Each step is replayed through its own validation, in order, and the replay stops at the first that
            // no longer holds: a later step was written on top of the earlier ones.
            for (int step = 1; step <= STEPS; step++) {
                JsonElement saved = root.get("step" + step);
                if (saved == null || !saved.isJsonObject()) break;
                if (!draft.write(step, graph, saved.getAsJsonObject()).isEmpty()) {
                    draft.forget(step);
                    break;
                }
                JsonElement thought = root.has("reasoning") && root.get("reasoning").isJsonObject()
                        ? root.getAsJsonObject("reasoning").get(String.valueOf(step)) : null;
                if (thought != null && thought.isJsonPrimitive()) draft.setReasoning(step, thought.getAsString());
            }
        } catch (Exception unreadable) {
            return new PackRouteDraft(fingerprint);
        }
        return draft;
    }

    /** The arguments a step was written with, so a reload re-validates exactly what the model wrote. */
    synchronized JsonObject stepJson(int step) {
        JsonObject out = new JsonObject();
        switch (step) {
            case 1 -> {
                if (structure == null) return null;
                JsonObject roles = new JsonObject();
                structure.roles().forEach(roles::addProperty);
                out.add("roles", roles);
                JsonArray stages = new JsonArray();
                for (Stage stage : structure.stages()) {
                    JsonObject item = new JsonObject();
                    item.addProperty("name", stage.name());
                    item.add("chapters", array(stage.chapters()));
                    item.addProperty("end_goal", stage.endGoal());
                    item.addProperty("note", stage.note());
                    stages.add(item);
                }
                out.add("stages", stages);
            }
            case 2 -> {
                if (mainLine == null) return null;
                out.add("main_path", array(mainLine.mainPath()));
                out.addProperty("main_path_note", mainLine.note());
                out.addProperty("opening", mainLine.opening());
            }
            case 3 -> {
                if (notes == null) return null;
                out.addProperty("overview", notes.overview());
                out.addProperty("bottlenecks", notes.bottlenecks());
                out.addProperty("optional", notes.optional());
                out.addProperty("risks", notes.risks());
            }
            default -> { return null; }
        }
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
        for (int step = 1; step <= STEPS; step++) {
            JsonObject saved = stepJson(step);
            if (saved != null) root.add("step" + step, saved);
        }
        JsonObject thoughts = new JsonObject();
        reasoning.forEach((step, text) -> { if (stepJson(step) != null) thoughts.addProperty(String.valueOf(step), text); });
        if (thoughts.size() > 0) root.add("reasoning", thoughts);
        return root;
    }

    /**
     * The reasoning behind each saved step, kept while the route is unfinished so an analysis that stopped
     * resumes with what it had worked out, and cleared once the route is saved ({@link #clearReasoning}).
     */
    private final Map<Integer, String> reasoning = new LinkedHashMap<>();

    public synchronized void setReasoning(int step, String text) {
        if (text == null || text.isBlank()) reasoning.remove(step); else reasoning.put(step, text);
    }

    public synchronized String reasoning(int step) { return reasoning.getOrDefault(step, ""); }

    public synchronized void clearReasoning() { reasoning.clear(); }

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
