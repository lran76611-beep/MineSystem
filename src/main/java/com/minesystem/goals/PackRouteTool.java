package com.minesystem.goals;

import com.minesystem.AisysMod;
import com.minesystem.agent.Tool;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import com.google.gson.JsonArray;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.Set;

/** Player-visible analysis and selection workflow for the independent modpack route. */
public final class PackRouteTool implements Tool {
    public static final String ANALYSIS_INSTRUCTION = "这是独立的整合包发展路线分析回合，不是普通主动聊天，也不是系统人格的故事章节。分析结果是一组必填栏目，用工具分段填写：每一章一份章节栏目，全部章节写完后再写一份全包栏目，全部栏目都有内容才能 finish。"
            + "流程：先 pack_route(action=read) 一次。若已有当前有效路线，直接结束；若路线已暂停或没有当前目标图，安全结束。若 analysis_running=true，那是外部后台分析，不要重复 begin、等待或轮询。若 own_analysis_active=true，则这是本私有会话自己的活动分析：continue the same private analysis，沿用同一 analysis_token 按 next_call 继续，不得等待、结束或另起会话。仅在会话尚未启动且没有有效路线时 begin 一次（之前写好的栏目会自动接上）。"
            + "然后逐章进行：用 inspect(chapter=章节ID, offset, limit≤10) 读完这一章的全部目标，立刻用 write_chapter 写这一章；写完后这一章的原文会移出上下文，只保留你写的栏目，所以每章的结论必须写进栏目里。不要一次读很多章再写。"
            + "章节栏目字段：role（主线/支线/教程/奖励/可选）、role_reason、prerequisite_ids（前置目标或章节 ID 数组，没有给空数组）、prerequisites（前置说明）、milestones（本章 2～8 个关键目标 ID）、unlocks（产出与解锁）、difficulties（难点与待核实）。"
            + "全部章节写完后用 write_overview 写全包栏目：overview（主题、核心模组、整体风格）、stages（按顺序的阶段数组，每项 name、chapters、end_goal、note）、main_path（关键路径目标 ID，按顺序）、main_path_note、opening（从零开始的前几步，落到具体物品和操作）、bottlenecks（卡进度的机器或材料及做法，标明是 find_recipes 查过的还是待核实）、optional（支线与可选内容）、risks（危险与没查清的地方）。最后 finish。"
            + "每个文字字段都要具体内容；确实没有时写“无”并说明原因，单独的“无/未知/待定”不算。章节字段每项最多 300 字，全包字段每项最多 800 字。工具返回的错误列出缺什么，照着补。"
            + "基于章节、任务、跨章前置、实际需求和奖励辨认路线，不能仅按章节顺序猜主线；制作方式以游戏内 find_recipes 为准，百科只作背景，查询未覆盖不等于不存在。只允许游戏信息查询及 pack_route 的 read/begin/inspect/write_chapter/write_overview/finish；禁止创建、放弃、删除、完成任务或改变奖励、好感等状态，不得 select；失败、未知和未覆盖之处必须如实写进栏目。";

    private static final Object CACHE_LOCK = new Object();
    private static final Map<CompanionState, PackRouteStore> STORES = new WeakHashMap<>();
    private static final ThreadLocal<Map<CompanionState, Map<String, Analysis>>> ANALYSES = new ThreadLocal<>();
    private static final ThreadLocal<Map<CompanionState, DiagnosticProgress>> DIAGNOSTIC_PROGRESS = new ThreadLocal<>();
    private static final ThreadLocal<Set<CompanionState>> SAVED_SESSIONS = new ThreadLocal<>();
    private static final int MAX_SUMMARY_LENGTH = PackRouteDraft.MAX_RENDERED_SUMMARY;

    /** Side-agnostic hook invoked whenever a newly analyzed route is persisted locally. */
    @FunctionalInterface
    public interface RouteShareListener {
        void onRouteSaved(CompanionState state, String goalSetId, String fingerprint, String summary);
    }

    private static volatile RouteShareListener routeShareListener;

    public static void setRouteShareListener(RouteShareListener listener) {
        routeShareListener = listener;
    }

    static void notifyRouteSaved(CompanionState state, String goalSetId, String fingerprint, String summary) {
        RouteShareListener listener = routeShareListener;
        if (listener != null) {
            try {
                listener.onRouteSaved(state, goalSetId, fingerprint, summary);
            } catch (RuntimeException | LinkageError ignored) {
            }
            return;
        }
        try {
            net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                    () -> () -> com.minesystem.client.ClientSharedPackRoutes.onLocalRouteAnalyzed(
                            state, goalSetId, fingerprint, summary));
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private record TurnState(CompanionState state, java.util.function.BooleanSupplier current) {}
    private static final ThreadLocal<TurnState> TURN_STATE = new ThreadLocal<>();

    /** Captures the caller's owner instead of resolving a possibly different slot at execution time. */
    public static <T> T withTurnState(CompanionState state, java.util.function.BooleanSupplier current,
                                     java.util.function.Supplier<T> work) {
        TurnState previous = TURN_STATE.get();
        TURN_STATE.set(new TurnState(state, current));
        try { return work.get(); }
        finally {
            if (previous == null) TURN_STATE.remove(); else TURN_STATE.set(previous);
        }
    }

    /** Owns only working coverage/tokens; closing never deletes a saved route or player progress. */
    public static final class AnalysisScope implements AutoCloseable {
        private final Map<CompanionState, Map<String, Analysis>> previous = ANALYSES.get();
        private final Map<CompanionState, Map<String, Analysis>> working = new java.util.IdentityHashMap<>();
        private final Map<CompanionState, DiagnosticProgress> previousDiagnostics = DIAGNOSTIC_PROGRESS.get();
        private final Map<CompanionState, DiagnosticProgress> workingDiagnostics = new java.util.IdentityHashMap<>();
        private final Set<CompanionState> previousSaved = SAVED_SESSIONS.get();
        private final Set<CompanionState> workingSaved = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        private boolean closed;
        private AnalysisScope() {
            ANALYSES.set(working);
            DIAGNOSTIC_PROGRESS.set(workingDiagnostics);
            SAVED_SESSIONS.set(workingSaved);
        }
        @Override public void close() {
            if (closed) return;
            if (ANALYSES.get() != working || SAVED_SESSIONS.get() != workingSaved)
                throw new IllegalStateException("analysis scopes must close in order");
            closed = true;
            working.clear();
            workingDiagnostics.clear();
            workingSaved.clear();
            if (previousDiagnostics == null) DIAGNOSTIC_PROGRESS.remove(); else DIAGNOSTIC_PROGRESS.set(previousDiagnostics);
            if (previous == null) ANALYSES.remove(); else ANALYSES.set(previous);
            if (previousSaved == null) SAVED_SESSIONS.remove(); else SAVED_SESSIONS.set(previousSaved);
        }
    }

    public static AnalysisScope openAnalysisSession() { return new AnalysisScope(); }
    public static boolean inAnalysisSession() { return ANALYSES.get() != null; }

    /** True only after this thread's current private session successfully persisted a new analysis. */
    public static boolean analysisSavedThisSession(CompanionState state) {
        Set<CompanionState> saved = SAVED_SESSIONS.get();
        return state != null && saved != null && saved.contains(state);
    }

    public static <T> T withAnalysisSession(java.util.function.Supplier<T> work) {
        try (AnalysisScope ignored = openAnalysisSession()) { return work.get(); }
    }

    private static void rememberSuccessfulAnalysisSave(CompanionState state) {
        Set<CompanionState> saved = SAVED_SESSIONS.get();
        if (saved != null) saved.add(state);
    }

    private static Map<String, Analysis> analyses(CompanionState state, boolean create) {
        var session = ANALYSES.get();
        if (session == null) return null;
        return create ? session.computeIfAbsent(state, ignored -> new java.util.LinkedHashMap<>()) : session.get(state);
    }

    public enum DiagnosticStage { UNAVAILABLE, NOT_STARTED, INSPECTING, READY_TO_SAVE, SAVED, SAVED_ROUTE_AVAILABLE, TARGET_SELECTED }

    /** Counts and fixed states only: no owner identifiers, tokens, definitions or summary text. */
    public record DiagnosticProgress(DiagnosticStage stage, int inspectedChapters, int totalChapters,
                                     int inspectedGoals, int totalGoals, boolean savedThisSession) { }

    public static DiagnosticProgress diagnosticProgress(CompanionState state) {
        if (!inAnalysisSession()) return new DiagnosticProgress(DiagnosticStage.UNAVAILABLE, -1, -1, -1, -1, false);
        var recorded = DIAGNOSTIC_PROGRESS.get();
        DiagnosticProgress result = recorded == null ? null : recorded.get(state);
        Map<String, Analysis> pending = analyses(state, false);
        if (pending != null && !pending.isEmpty()) {
            Analysis latest = null;
            for (Analysis value : pending.values()) latest = value;
            synchronized (latest) {
                return diagnosticCounts(latest, latest.sections().missing(latest.graph()).isEmpty()
                        ? DiagnosticStage.READY_TO_SAVE : DiagnosticStage.INSPECTING, result != null && result.savedThisSession());
            }
        }
        return result == null ? new DiagnosticProgress(DiagnosticStage.NOT_STARTED, -1, -1, -1, -1, false) : result;
    }

    /** Chapters counts chapters written; goals counts goals read in this session. */
    private static DiagnosticProgress diagnosticCounts(Analysis analysis, DiagnosticStage stage, boolean saved) {
        synchronized (analysis) {
            int chapters = analysis.chapterCount(), total = chapters + analysis.goalCount();
            int written = 0;
            for (String id : analysis.graph().chapterIds()) if (analysis.sections().hasChapter(id)) written++;
            return new DiagnosticProgress(stage, written, chapters,
                    analysis.inspected().get(chapters, total).cardinality(), analysis.goalCount(), saved);
        }
    }

    private static void rememberDiagnosticProgress(CompanionState state, DiagnosticProgress progress) {
        var recorded = DIAGNOSTIC_PROGRESS.get();
        if (recorded != null) recorded.put(state, progress);
    }

    private static void observeDiagnostic(Runnable observation) {
        try { observation.run(); }
        catch (RuntimeException | LinkageError ignored) {
            // Observation cannot turn an authoritative save or a normal read into a tool error.
        }
    }

    private static boolean turnCurrent(CompanionState state) {
        TurnState turn = TURN_STATE.get();
        return turn == null || (state != null && turn.state() == state && turn.current().getAsBoolean());
    }

    private record Analysis(String setId, String fingerprint, String revision,
                            String selectedGoalId, String selectedSummary, int chapterCount,
                            int goalCount, BitSet inspected, PackRouteSections.Graph graph,
                            PackRouteSections sections) { }
    private record ActiveAnalysis(String token, Analysis analysis) { }

    /**
     * Authoritative private control state; derived only from this scope's validated analysis. Progress counts
     * goals read, chapters written and the overview; {@code nextCall} is the one call that moves it on.
     */
    public record PrivateContinuation(String token, int inspectedRecords, int totalRecords, String nextCall) {
        public boolean readyToSave() { return nextCall.contains("\"finish\""); }
    }

    public static PrivateContinuation privateContinuation(CompanionState state) {
        if (!inAnalysisSession() || state == null || !turnCurrent(state)) return null;
        GoalProgress progress = state.goals();
        GoalSet set = progress == null ? null : GoalRegistry.find(progress.goalSetId);
        if (!graphAvailable(state, set)) return null;
        try {
            PackRouteStore.Snapshot route = store(state).snapshot();
            if (route.paused() || (!route.summary().isBlank() && matchesSaved(set, route.fingerprint()))) return null;
            ActiveAnalysis active = latestAnalysis(state, set);
            if (active == null) return null;
            Analysis analysis = active.analysis();
            synchronized (analysis) {
                int[] units = progressUnits(analysis);
                return new PrivateContinuation(active.token(), units[0], units[1], nextCall(active.token(), analysis));
            }
        } catch (IOException unavailable) {
            return null;
        }
    }

    /** {done, total}: goals read, chapters written and the overview, against all of them. */
    private static int[] progressUnits(Analysis analysis) {
        int chapters = analysis.chapterCount(), total = chapters + analysis.goalCount();
        int goalsRead = analysis.inspected().get(chapters, total).cardinality();
        int written = 0;
        for (String id : analysis.graph().chapterIds()) if (analysis.sections().hasChapter(id)) written++;
        int overview = analysis.sections().overview() == null ? 0 : 1;
        return new int[]{goalsRead + written + overview, analysis.goalCount() + chapters + 1};
    }

    private static boolean hasScopedAnalysis(CompanionState state) {
        Map<String, Analysis> scoped = analyses(state, false);
        return scoped != null && !scoped.isEmpty();
    }

    @Override public String name() { return "pack_route"; }

    @Override public String description() {
        return com.minesystem.agent.PackAnalysisPolicy.ROUTE_RULES;
    }

    @Override public JsonObject parametersSchema() {
        // Exposes only chat-relevant actions (3-step analysis runs via PackRouteAnalyzer with its own schemas).
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        List<String> actionNames = List.of("read", "begin", "plan", "select", "edit", "delete", "pause", "resume");
        stringProperty(properties, "action", "read/begin/plan/select/edit/delete/pause/resume (plan relaunches background task planning)");
        JsonArray actions = new JsonArray();
        for (String value : actionNames) actions.add(value);
        properties.getAsJsonObject("action").add("enum", actions);
        JsonArray required = new JsonArray(); required.add("action"); schema.add("required", required);
        stringProperty(properties, "chapter", "For read: optional chapter id or 1-based index.");
        stringProperty(properties, "goal_id", "For select: unlocked, incomplete goal id.");
        stringProperty(properties, "summary", "For edit: revised pack route text (1-" + MAX_SUMMARY_LENGTH + " chars).");
        stringProperty(properties, "revision", "For edit/delete/pause/resume: latest revision from read.");
        schema.add("properties", properties);
        return schema;
    }

    private static void idArray(JsonObject properties, String name, String description) {
        JsonObject property = new JsonObject(); property.addProperty("type", "array");
        JsonObject item = new JsonObject(); item.addProperty("type", "string"); property.add("items", item);
        property.addProperty("description", description); properties.add(name, property);
    }

    private static void stringProperty(JsonObject properties, String name, String description) {
        JsonObject property = new JsonObject(); property.addProperty("type", "string");
        property.addProperty("description", description); properties.add(name, property);
    }

    /** Weakly scoped to the live state object so route data never crosses world/slot owners. */
    public static PackRouteStore store(CompanionState state) {
        if (state == null) throw new IllegalArgumentException("state is required");
        synchronized (CACHE_LOCK) {
            return STORES.computeIfAbsent(state, key -> new PackRouteStore(key.worldDir()));
        }
    }

    /**
     * Graph-structure identity of a goal set, independent of every readable string.
     *
     * <p>Covered (structure and completion semantics only): goal set id and its {@code requiresMod}; chapters
     * ({@code id}, {@code order}, in list order); per node {@code id}, {@code ftbQuestId}, {@code chapter},
     * {@code requires}, {@code minRequired}, {@code branch}, {@code requiresMod}, {@code requirementItems},
     * {@code originalConditionTypes} and the normalised completion conditions ({@code type}, {@code target},
     * {@code amount}, {@code originalType}).
     *
     * <p>Deliberately excluded: titles, descriptions, {@code information}, {@code taskHints} and any other
     * lang-derived text, {@code importedHash}, the {@code optional} flag, rewards and graph coordinates. A language
     * file or wording change therefore never makes a saved route look stale and never relaunches the whole-pack
     * analysis. Saves made before this formula carry {@link #legacyFingerprint}; see {@link #matchesSaved}.
     */
    public static String fingerprint(GoalSet set) {
        if (set == null) return "";
        try {
            JsonObject root = new JsonObject();
            root.addProperty("formula", "structure-v1");
            root.addProperty("id", set.id == null ? "" : set.id);
            root.add("requiresMod", strings(set.requiresMod));
            JsonArray chapters = new JsonArray();
            if (set.chapters != null)
                for (GoalSet.Chapter chapter : set.chapters) {
                    if (chapter == null) continue;
                    JsonObject c = new JsonObject();
                    c.addProperty("id", chapter.id == null ? "" : chapter.id);
                    c.addProperty("order", chapter.order);
                    chapters.add(c);
                }
            root.add("chapters", chapters);
            JsonArray nodes = new JsonArray();
            if (set.nodes != null)
                for (BaseGoal goal : set.nodes) {
                    if (goal == null) continue;
                    JsonObject n = new JsonObject();
                    n.addProperty("id", goal.id == null ? "" : goal.id);
                    n.addProperty("ftbQuestId", goal.ftbQuestId == null ? "" : goal.ftbQuestId);
                    n.addProperty("chapter", goal.chapter == null ? "" : goal.chapter);
                    n.add("requires", strings(goal.requires));
                    n.addProperty("minRequired", goal.minRequired);
                    n.addProperty("branch", goal.branch == null ? "" : goal.branch);
                    n.add("requiresMod", strings(goal.requiresMod));
                    n.add("requirementItems", strings(goal.requirementItems));
                    n.add("originalConditionTypes", strings(goal.originalConditionTypes));
                    JsonArray conditions = new JsonArray();
                    for (BaseGoal.Completion condition : goal.conditions()) {
                        JsonObject k = new JsonObject();
                        k.addProperty("type", condition == null || condition.type == null ? "" : condition.type);
                        k.addProperty("target", condition == null || condition.target == null ? "" : condition.target);
                        k.addProperty("amount", condition == null ? 1 : condition.amount);
                        k.addProperty("originalType", condition == null || condition.originalType == null ? "" : condition.originalType);
                        conditions.add(k);
                    }
                    n.add("conditions", conditions);
                    nodes.add(n);
                }
            root.add("nodes", nodes);
            return sha256(canonical(root));
        } catch (Exception impossible) {
            throw new IllegalStateException("cannot fingerprint goal set", impossible);
        }
    }

    private static JsonArray strings(java.util.List<String> values) {
        JsonArray out = new JsonArray();
        if (values != null) for (String value : values) out.add(value == null ? "" : value);
        return out;
    }

    private static String sha256(String text) throws java.security.NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The pre-0.15.161 formula: hash of the whole canonical goal-set JSON minus {@code importedHash} and the
     * per-node {@code optional} flag. Kept only so a route saved by an older version still counts as current.
     */
    static String legacyFingerprint(GoalSet set) {
        if (set == null) return "";
        try {
            JsonObject json = set.toJson();
            json.remove("importedHash");
            if (json.has("nodes") && json.get("nodes").isJsonArray())
                for (JsonElement node : json.getAsJsonArray("nodes"))
                    if (node.isJsonObject()) node.getAsJsonObject().remove("optional");
            return sha256(canonical(json));
        } catch (Exception impossible) {
            throw new IllegalStateException("cannot fingerprint goal set", impossible);
        }
    }

    /** True when a saved route fingerprint belongs to this goal set: the current formula or the legacy one. */
    public static boolean matchesSaved(GoalSet set, String savedFingerprint) {
        if (set == null || savedFingerprint == null || savedFingerprint.isBlank()) return false;
        return savedFingerprint.equals(fingerprint(set)) || savedFingerprint.equals(legacyFingerprint(set));
    }

    private static String canonical(JsonElement element) {
        if (element == null || element.isJsonNull()) return "null";
        if (element.isJsonObject()) {
            TreeMap<String, JsonElement> sorted = new TreeMap<>();
            element.getAsJsonObject().entrySet().forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (var entry : sorted.entrySet()) {
                if (!first) out.append(',');
                first = false;
                out.append(new com.google.gson.JsonPrimitive(entry.getKey())).append(':').append(canonical(entry.getValue()));
            }
            return out.append('}').toString();
        }
        if (element.isJsonArray()) {
            StringBuilder out = new StringBuilder("[");
            for (JsonElement value : element.getAsJsonArray()) {
                if (out.length() > 1) out.append(',');
                out.append(canonical(value));
            }
            return out.append(']').toString();
        }
        return element.toString();
    }

    /** A selected goal remains current while temporarily locked, unless it is completed or gone. */
    public static boolean hasCurrentGoal(GoalSet set, GoalProgress progress) {
        if (set == null || progress == null) return false;
        synchronized (progress) {
            String id = progress.routeGoalId;
            return id != null && !id.isBlank() && set.node(id) != null && !progress.isCompleted(id);
        }
    }

    /** Public route state only; deliberately excludes persona lore and private relationship data. */
    public static String context(CompanionState state, GoalSet set) {
        if (state == null) return "";
        boolean externalRunning = !inAnalysisSession() && PackPlanningController.isAnalysisRunning(state);
        return context(state, set, externalRunning);
    }

    /** Test seam for fixed route-state formatting; running means external/background work only. */
    static String context(CompanionState state, GoalSet set, boolean externalRunning) {
        if (state == null) return "";
        try {
            PackRouteStore.Snapshot route = store(state).snapshot();
            boolean graphAvailable = graphAvailable(state, set);
            String graph = fingerprint(set);
            boolean saved = !route.summary().isBlank();
            boolean current = saved && graphAvailable && matchesSaved(set, route.fingerprint());
            boolean ownActive = inAnalysisSession() && graphAvailable && !route.paused() && !current
                    && turnCurrent(state) && latestAnalysis(state, set) != null;
            StringBuilder out = new StringBuilder("\nPack route (independent planning data): ").append(routeStatus(route, graphAvailable, matchesSaved(set, route.fingerprint())))
                    .append("; revision=").append(route.revision()).append("; fingerprint=").append(route.fingerprint())
                    .append("\nRoute state: saved=").append(saved).append("; current=").append(current)
                    .append("; paused=").append(route.paused()).append("; analysis_running=").append(externalRunning)
                    .append("; external_analysis_running=").append(externalRunning)
                    .append("; own_analysis_active=").append(ownActive);
            if (route.paused()) out.append("\nAnalysis is paused; resume only after the player's request.");
            else if (!graphAvailable) out.append("\nNo current goal graph is available; do not begin analysis.");
            else if (current) out.append("\n").append(route.summary())
                    .append("\nCurrent saved route is valid; do not rescan it.");
            else if (ownActive) {
                if (saved) out.append("\nStale saved route (not current): ").append(route.summary());
                out.append("\nThis private context owns the active analysis; continue the same private analysis using its private tool read coverage and next_call. Do not wait or end.");
            } else if (inAnalysisSession() && hasScopedAnalysis(state)) {
                if (saved) out.append("\nStale saved route (not current): ").append(route.summary());
                out.append("\nThe private analysis was invalidated; stop this session and do not begin a replacement analysis.");
            } else if (externalRunning) {
                if (saved) out.append("\n").append(route.summary());
                out.append("\nAn external/background route analysis is already running; wait and do not start another request.");
            } else if (saved) out.append("\nStale saved route (not current): ").append(route.summary());
            else out.append("\nRoute summary is empty; pack_route read should direct the next step.");
            GoalProgress progress = state.goals();
            if (hasCurrentGoal(set, progress)) out.append("\nCurrent selected goal (preserved): ").append(progress.routeGoalId);
            return out.toString();
        } catch (IOException unreadable) {
            return "\nPack route unavailable: saved route data is unreadable; it was not replaced.";
        }
    }

    private static boolean graphAvailable(CompanionState state, GoalSet set) {
        return state.goals() != null && set != null && set.id.equals(state.goals().goalSetId);
    }

    private static String routeStatus(PackRouteStore.Snapshot route, boolean graphAvailable, boolean matches) {
        if (route.paused()) return "paused by player";
        if (!graphAvailable) return "no current goal graph";
        if (route.summary().isBlank()) return "empty; no saved summary";
        return matches ? "current" : "stale; graph changed";
    }

    @Override public String execute(JsonObject args) {
        TurnState turn = TURN_STATE.get();
        CompanionState state;
        if (turn != null) {
            state = turn.state();
            if (!turnCurrent(state)) return "Error: route turn binding changed; no route or goal was changed.";
        } else {
            var context = AisysMod.companion();
            if (context == null || !context.isActivated() || context.state() == null)
                return "Error: companion state unavailable or inactive.";
            state = context.state();
        }
        GoalProgress progress = state.goals();
        GoalSet set = progress == null ? null : GoalRegistry.find(progress.goalSetId);
        if (!inAnalysisSession() && args != null && args.has("action")
                && args.get("action").isJsonPrimitive() && args.getAsJsonPrimitive("action").isString()) {
            String topAction = args.get("action").getAsString().trim();
            if ("begin".equals(topAction)) return PackPlanningController.requestAnalysis(state);
            if ("plan".equals(topAction)) return PackPlanningController.requestPlanning(state);
        }
        return execute(state, set, args);
    }

    /** Explicit-state seam for headless tests; it never consults or changes the active game context. */
    static String execute(CompanionState state, GoalSet set, JsonObject args) {
        if (state == null) return "Error: companion state unavailable.";
        if (!turnCurrent(state)) return "Error: route turn binding changed; no route or goal was changed.";
        String action = "read";
        if (args != null && args.has("action")) {
            JsonElement requested = args.get("action");
            if (requested == null || !requested.isJsonPrimitive() || !requested.getAsJsonPrimitive().isString())
                return "Error: action must be a string; use {} only for legacy read.";
            action = requested.getAsString().trim();
            if (action.isBlank()) return "Error: action must be a non-empty string; use {} only for legacy read.";
        }
        if (!inAnalysisSession() && List.of("begin", "inspect", "save", "write_chapter", "write_overview", "finish").contains(action))
            return "Error: analysis pages are private to the temporary background session. Use pack_route(action=begin) once to request it, then view the final result in the goals page; do not inspect/save in main chat.";
        try {
            return switch (action) {
                case "read" -> read(state, set, args);
                case "begin" -> begin(state, set);
                case "inspect" -> inspect(state, set, args);
                case "write_chapter" -> writeChapter(state, set, args);
                case "write_overview" -> writeOverview(state, set, args);
                case "finish" -> finish(state, set, args);
                case "save" -> "Error: save was replaced by sections: write every chapter with write_chapter, then write_overview, then finish.";
                case "edit" -> edit(state, set, args);
                case "delete" -> delete(state, args);
                case "pause" -> pause(state, args, true);
                case "resume" -> pause(state, args, false);
                case "select" -> select(state, set, args);
                case "plan" -> inAnalysisSession()
                        ? "Error: action=plan is only for main chat to relaunch background task planning, not inside route analysis."
                        : "Error: use pack_route(action=plan) through the active client session to relaunch background task planning.";
                default -> "Error: unknown pack_route action.";
            };
        } catch (IOException failure) {
            return "Error: pack route could not be read or saved; no success was recorded (" + safeMessage(failure) + ").";
        } catch (RuntimeException failure) {
            return "Error: pack route request failed; no success was recorded (" + safeMessage(failure) + ").";
        }
    }

    private static String read(CompanionState state, GoalSet set) throws IOException {
        boolean externalRunning = !inAnalysisSession() && PackPlanningController.isAnalysisRunning(state);
        return read(state, set, externalRunning);
    }

    /** read, or with chapter=<id> one chapter's section of the current saved route. */
    private static String read(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        String chapter = text(args, "chapter");
        if (chapter.isBlank()) return read(state, set);
        if (!graphAvailable(state, set)) return "Error: no current goal graph is available.";
        PackRouteStore.Snapshot route = store(state).snapshot();
        String graphPrint = fingerprint(set);
        PackRouteSections.Graph graph = graphFor(set);
        String id = chapterId(graph, chapter);
        if (id == null) return "Error: unknown chapter; use a chapter id or its 1-based number.";
        if (route.summary().isBlank() || !matchesSaved(set, route.fingerprint()))
            return "Error: no current saved route; chapter sections exist only for a finished analysis.";
        // Routes from the three-step analysis first; a route saved by the older chapter-by-chapter analysis
        // stays readable until the pack changes and it is redone.
        String detail = PackRouteDraft.load(state.worldDir(), route.fingerprint(), graph).chapterDetail(graph, id, 60);
        if (detail == null) detail = PackRouteSections.load(state.worldDir(), route.fingerprint(), graph).chapterDetail(graph, id);
        return detail == null ? "Error: the saved route has no section for this chapter." : detail;
    }

    /** Allows deterministic coverage of the external running-status response without worker state. */
    static String read(CompanionState state, GoalSet set, boolean externalRunning) throws IOException {
        PackRouteStore.Snapshot route = store(state).snapshot();
        boolean graphAvailable = graphAvailable(state, set);
        String graph = fingerprint(set);
        boolean saved = !route.summary().isBlank();
        boolean current = saved && graphAvailable && matchesSaved(set, route.fingerprint());
        ActiveAnalysis active = inAnalysisSession() && graphAvailable && !route.paused() && !current
                && turnCurrent(state) ? latestAnalysis(state, set) : null;
        StringBuilder out = new StringBuilder("Pack route status: ").append(routeStatus(route, graphAvailable, matchesSaved(set, route.fingerprint())))
                .append("\nrevision: ").append(route.revision())
                .append("\nfingerprint: ").append(route.fingerprint())
                .append("\nsaved: ").append(saved).append("; current: ").append(current)
                .append("; paused: ").append(route.paused()).append("; analysis_running: ").append(externalRunning)
                .append("; external_analysis_running: ").append(externalRunning)
                .append("; own_analysis_active: ").append(active != null)
                .append("\nsummary:\n").append(saved ? route.summary() : "(none)");
        if (route.paused()) {
            out.append("\nAnalysis is paused; resume only after the player's request. No analysis call is suggested.");
        } else if (!graphAvailable) {
            out.append("\nNo current goal graph is available; no analysis or selection can proceed.");
        } else if (current) {
            observeDiagnostic(() -> {
                DiagnosticProgress observed = diagnosticProgress(state);
                if (!observed.savedThisSession()) rememberDiagnosticProgress(state,
                        new DiagnosticProgress(DiagnosticStage.SAVED_ROUTE_AVAILABLE, -1, -1, -1, -1, false));
            });
            out.append("\nCurrent saved route is valid. Do not rescan it; use explicit route management only when needed.")
                    .append("\nnext_call: none (edit/pause/delete require the current revision; select only if no current goal and after choosing an eligible goal).");
        } else if (active != null) {
            out.append("\nThis private context owns the active analysis. Continue the same private analysis; do not wait or end.")
                    .append("\nAnalysis progress: ").append(analysisProgress(active.token(), active.analysis()));
        } else if (inAnalysisSession() && hasScopedAnalysis(state)) {
            out.append("\nThe private analysis was invalidated by a changed owner, graph, route revision, or selection. Stop this session; do not begin a replacement analysis.");
        } else if (externalRunning) {
            out.append("\nAn external/background route analysis is already running; tell the player it is in progress and they can do other things. Wait for completion; do not begin again or poll.");
        } else if (inAnalysisSession()) {
            out.append("\nNo private analysis exists yet.\nnext_call={\"action\":\"begin\"}");
        } else {
            out.append("\nUse pack_route(action=begin) once to request independent background analysis. Working context is discarded at the end; view the final result in the goals page. Do not inspect/save or poll repeatedly in main chat.");
        }
        return out.toString();
    }

    private static String begin(CompanionState state, GoalSet set) throws IOException {
        if (!graphAvailable(state, set))
            return "Error: no current goal graph is available for analysis.";
        PackRouteStore.Snapshot route = store(state).snapshot();
        if (route.paused()) return "Pack route analysis is paused; resume only after the player's request.";
        String graph = fingerprint(set);
        if (!route.summary().isBlank() && matchesSaved(set, route.fingerprint()))
            return "Current saved route is valid; reuse it and do not start another analysis.";
        ActiveAnalysis existing = latestAnalysis(state, set);
        if (existing != null)
            return "Analysis already in progress; fingerprint=" + existing.analysis().fingerprint()
                    + "; store revision=" + existing.analysis().revision() + "; "
                    + analysisProgress(existing.token(), existing.analysis());
        if (inAnalysisSession() && hasScopedAnalysis(state))
            return "Error: private analysis was invalidated; do not begin a replacement analysis in this session.";
        GoalProgress progress = state.goals();
        String selectedId, selectedSummary;
        synchronized (progress) {
            selectedId = progress.routeGoalId == null ? "" : progress.routeGoalId;
            selectedSummary = progress.routeSummary == null ? "" : progress.routeSummary;
        }
        PackRouteSections.Graph sectionGraph = graphFor(set);
        int chapterCount = sectionGraph.chapterIds().size();
        int goalCount = set.nodes == null ? 0 : set.nodes.size();
        String token = java.util.UUID.randomUUID().toString();
        // Sections written by an earlier, interrupted session for this same graph are taken up, not redone.
        PackRouteSections sections = PackRouteSections.load(state.worldDir(), graph, sectionGraph);
        Analysis analysis = new Analysis(set.id, graph, route.revision(), selectedId, selectedSummary,
                chapterCount, goalCount, new BitSet(chapterCount + goalCount), sectionGraph, sections);
        synchronized (CACHE_LOCK) {
            Map<String, Analysis> byToken = analyses(state, true);
            byToken.clear();
            byToken.put(token, analysis);
        }
        return "Analysis started; fingerprint=" + graph + "; store revision=" + route.revision() + "; "
                + analysisProgress(token, analysis);
    }

    private static String inspect(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        String token = text(args, "analysis_token");
        if (token.isBlank()) return "Error: analysis_token is required.";
        Analysis analysis = analysis(state, token);
        if (analysis == null) return "Error: unknown or expired analysis_token; begin again.";
        String stale = staleReason(state, set, analysis);
        if (stale != null) return "Error: analysis is stale (" + stale + "); begin again.";
        PackRouteSections.Graph graph = analysis.graph();
        String chapterId = chapterId(graph, text(args, "chapter"));
        if (chapterId == null) return "Error: chapter is required (a chapter id or its 1-based number); inspect reads one chapter at a time.\n"
                + analysisProgress(token, analysis);
        int offset = integer(args, "offset", 0);
        int limit = integer(args, "limit", 10);
        if (offset < 0 || limit < 1 || limit > 10) return "Error: offset must be nonnegative and limit must be 1-10.";
        List<String> own = graph.goalsByChapter().getOrDefault(chapterId, List.of());
        if (offset > own.size()) return "Error: offset exceeds this chapter's " + own.size() + " goals.";
        int end = Math.min(own.size(), offset + limit);
        int chapterIndex = graph.chapterIds().indexOf(chapterId);
        StringBuilder out = new StringBuilder(CHAPTER_REF).append(chapterId).append('\n')
                .append("Read-only full definitions (no permission to publish tasks or complete goals).\n");
        synchronized (analysis) {
            if (offset == 0) appendChapter(out, chapterIndex + 1, graph, chapterId, set);
            for (int index = offset; index < end; index++) {
                BaseGoal goal = set.node(own.get(index));
                appendGoal(out, index + 1, goal, set, state.goals());
                analysis.inspected().set(goalBit(analysis, own.get(index)));
            }
            analysis.inspected().set(chapterIndex);
            out.append("\nReturned goals [").append(offset).append(',').append(end).append(") of this chapter's ")
                    .append(own.size()).append(". ");
            if (end == own.size()) out.append("This chapter is fully read: write it now with write_chapter. ");
            out.append(analysisProgress(token, analysis));
        }
        return out.toString();
    }

    /** First line of every inspect result: lets the loop drop that page once the chapter is written. */
    public static final String CHAPTER_REF = "chapter_ref: ";
    /** First line of a successful write_chapter. */
    public static final String CHAPTER_WRITTEN = "chapter_written: ";

    /** The chapter an inspect result read, or null. */
    public static String inspectedChapter(String output) {
        return output != null && output.startsWith(CHAPTER_REF) ? output.substring(CHAPTER_REF.length(), lineEnd(output)).strip() : null;
    }

    /** The chapter a write_chapter result saved, or null. */
    public static String writtenChapter(String output) {
        return output != null && output.startsWith(CHAPTER_WRITTEN) ? output.substring(CHAPTER_WRITTEN.length(), lineEnd(output)).strip() : null;
    }

    private static int lineEnd(String text) {
        int end = text.indexOf('\n');
        return end < 0 ? text.length() : end;
    }

    /** What replaces a written chapter's pages in the private transcript. */
    public static String writtenChapterPlaceholder(String chapterId) {
        return "（章节 " + chapterId + " 的原始定义已归纳进 write_chapter，并移出上下文；需要细节时可以重新 inspect。）";
    }

    private static String writeChapter(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        String token = text(args, "analysis_token");
        if (token.isBlank()) return "Error: analysis_token is required.";
        Analysis analysis = analysis(state, token);
        if (analysis == null) return "Error: unknown or expired analysis_token; begin again.";
        String stale = staleReason(state, set, analysis);
        if (stale != null) return "Error: analysis is stale (" + stale + "); begin again.";
        if (state.isReadOnly()) return "Error: this state is read-only; nothing was written.";
        PackRouteSections.Graph graph = analysis.graph();
        String chapterId = chapterId(graph, text(args, "chapter"));
        if (chapterId == null) return "Error: chapter is required (a chapter id or its 1-based number).";
        synchronized (analysis) {
            List<String> unread = new ArrayList<>();
            for (String goalId : graph.goalsByChapter().getOrDefault(chapterId, List.of()))
                if (!analysis.inspected().get(goalBit(analysis, goalId))) unread.add(goalId);
            if (!unread.isEmpty())
                return "Error: read the whole chapter first; " + unread.size() + " of its goals are unread (first: " + unread.get(0)
                        + ").\n" + analysisProgress(token, analysis);
            PackRouteSections.Chapter previous = analysis.sections().chapter(chapterId);
            List<String> problems = analysis.sections().writeChapter(graph, chapterId, args);
            if (!problems.isEmpty()) return "Error: chapter " + chapterId + " was not written:\n- " + String.join("\n- ", problems);
            if (!turnCurrent(state)) {
                analysis.sections().restoreChapter(chapterId, previous);
                return "Error: route turn binding changed; nothing was written.";
            }
            try {
                analysis.sections().save(state.worldDir());
            } catch (IOException | RuntimeException failure) {
                analysis.sections().restoreChapter(chapterId, previous);
                throw failure;
            }
            return CHAPTER_WRITTEN + chapterId + "\nChapter section saved. " + analysisProgress(token, analysis);
        }
    }

    private static String writeOverview(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        String token = text(args, "analysis_token");
        if (token.isBlank()) return "Error: analysis_token is required.";
        Analysis analysis = analysis(state, token);
        if (analysis == null) return "Error: unknown or expired analysis_token; begin again.";
        String stale = staleReason(state, set, analysis);
        if (stale != null) return "Error: analysis is stale (" + stale + "); begin again.";
        if (state.isReadOnly()) return "Error: this state is read-only; nothing was written.";
        synchronized (analysis) {
            PackRouteSections.Overview previous = analysis.sections().overview();
            List<String> problems = analysis.sections().writeOverview(analysis.graph(), args);
            if (!problems.isEmpty()) return "Error: the overview was not written:\n- " + String.join("\n- ", problems)
                    + "\n" + analysisProgress(token, analysis);
            if (!turnCurrent(state)) {
                analysis.sections().restoreOverview(previous);
                return "Error: route turn binding changed; nothing was written.";
            }
            try {
                analysis.sections().save(state.worldDir());
            } catch (IOException | RuntimeException failure) {
                analysis.sections().restoreOverview(previous);
                throw failure;
            }
            return "Overview saved. " + analysisProgress(token, analysis);
        }
    }

    private static String finish(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        String token = text(args, "analysis_token");
        if (token.isBlank()) return "Error: analysis_token is required.";
        Analysis analysis = analysis(state, token);
        if (analysis == null) return "Error: unknown or expired analysis_token; begin again.";
        String stale = staleReason(state, set, analysis);
        if (stale != null) return "Error: analysis is stale (" + stale + "); no route was saved.";
        String summary;
        synchronized (analysis) {
            List<String> missing = analysis.sections().missing(analysis.graph());
            if (!missing.isEmpty())
                return "Error: the analysis is not finished; " + missing.size() + " section(s) still empty: "
                        + String.join(", ", missing.subList(0, Math.min(10, missing.size()))) + ".\n" + analysisProgress(token, analysis);
            summary = analysis.sections().render(analysis.graph(), PackRouteSections.MAX_RENDERED_SUMMARY);
        }
        if (summary.isBlank()) return "Error: the sections rendered an empty summary; no route was saved.";
        if (state.isReadOnly()) return "Error: this state is read-only; route was not saved.";
        if (!turnCurrent(state)) return "Error: route turn binding changed; no route was saved.";
        boolean updated = store(state).update(analysis.revision(), summary, analysis.fingerprint(), false);
        if (!updated) return "Error: saved route revision changed; read and analyze again.";
        rememberSuccessfulAnalysisSave(state);
        observeDiagnostic(() -> rememberDiagnosticProgress(state, diagnosticCounts(analysis, DiagnosticStage.SAVED, true)));
        removeAnalysis(state, token);
        notifyRouteSaved(state, analysis.setId(), analysis.fingerprint(), summary);
        return "Pack route finished and saved at revision " + store(state).snapshot().revision()
                + ". Goal progress and current selection were not changed.";
    }

    /** The inspected-bit of a goal: after the chapter bits, in goal-set order. */
    private static int goalBit(Analysis analysis, String goalId) {
        Integer position = analysis.graph().goalIndex().get(goalId);
        return analysis.chapterCount() + (position == null ? 0 : position);
    }

    /** A chapter given by id, or by its 1-based number; null when neither. */
    private static String chapterId(PackRouteSections.Graph graph, String requested) {
        if (requested == null || requested.isBlank()) return null;
        if (graph.chapterIds().contains(requested)) return requested;
        try {
            int number = Integer.parseInt(requested.strip());
            return number >= 1 && number <= graph.chapterIds().size() ? graph.chapterIds().get(number - 1) : null;
        } catch (NumberFormatException notNumber) {
            return null;
        }
    }

    /** Goals with no chapter of their own are gathered into this one, so every goal belongs somewhere. */
    static final String UNASSIGNED_CHAPTER = "__unassigned__";

    static PackRouteSections.Graph graphFor(GoalSet set) {
        List<String> ids = new ArrayList<>();
        Map<String, String> titles = new java.util.LinkedHashMap<>();
        for (GoalSet.Chapter chapter : chaptersFor(set)) {
            ids.add(chapter.id);
            titles.put(chapter.id, chapter.title == null || chapter.title.isBlank() ? chapter.id : chapter.title);
        }
        Map<String, List<String>> goals = new java.util.LinkedHashMap<>();
        Map<String, String> goalTitles = new java.util.LinkedHashMap<>();
        Map<String, Integer> goalIndex = new java.util.HashMap<>();
        for (String id : ids) goals.put(id, new ArrayList<>());
        if (set.nodes != null) for (int position = 0; position < set.nodes.size(); position++) {
            BaseGoal goal = set.nodes.get(position);
            if (goal == null || goal.id == null || goalIndex.containsKey(goal.id)) continue;
            goalIndex.put(goal.id, position);
            String chapter = goal.chapter == null || goal.chapter.isBlank() ? UNASSIGNED_CHAPTER : goal.chapter;
            if (!goals.containsKey(chapter)) {
                ids.add(chapter);
                titles.put(chapter, UNASSIGNED_CHAPTER.equals(chapter) ? "未分章节" : chapter);
                goals.put(chapter, new ArrayList<>());
            }
            goals.get(chapter).add(goal.id);
            goalTitles.put(goal.id, goal.title == null ? "" : goal.title);
        }
        return new PackRouteSections.Graph(List.copyOf(ids), titles, goals, goalTitles, goalIndex);
    }

    private static void appendChapter(StringBuilder out, int ordinal, PackRouteSections.Graph graph, String chapterId, GoalSet set) {
        GoalSet.Chapter chapter = null;
        if (set.chapters != null) for (GoalSet.Chapter candidate : set.chapters)
            if (candidate != null && chapterId.equals(candidate.id)) chapter = candidate;
        out.append("\nCHAPTER ").append(ordinal).append(" (READ ONLY)\n")
                .append("id: ").append(chapterId).append("\ntitle: ").append(graph.chapterTitles().getOrDefault(chapterId, chapterId))
                .append("\ngoals: ").append(graph.goalsByChapter().getOrDefault(chapterId, List.of()).size())
                .append("\ndescription: ").append(chapter == null ? "" : safe(chapter.desc)).append('\n');
    }

    private static void appendGoal(StringBuilder out, int ordinal, BaseGoal goal, GoalSet set, GoalProgress progress) {
        boolean completed = progress != null && progress.isCompleted(goal.id);
        boolean missingMod = !GoalRegistry.modsPresent(goal.requiresMod);
        boolean unlocked = !missingMod && progress != null
                && progress.available(set).stream().anyMatch(candidate -> candidate == goal);
        boolean unknownFtb = goal.ftbQuestId != null && !goal.ftbQuestId.isBlank() && progress != null
                && !progress.ftbUnlocked.containsKey(goal.id) && !completed;
        List<String> unknownDependencies = new ArrayList<>();
        if (goal.requires != null) for (String requirement : goal.requires) if (set.node(requirement) == null) unknownDependencies.add(requirement);
        String dependencyMode = goal.requires == null || goal.requires.isEmpty() ? "no goal prerequisites"
                : goal.requiredCount() >= goal.requires.size() ? "all " + goal.requires.size() + " prerequisites required"
                : "any " + goal.requiredCount() + " of " + goal.requires.size() + " prerequisites required";
        out.append("\nGOAL ").append(ordinal).append(" (READ ONLY; no permission to publish or complete)\n")
                .append("state: ").append(completed ? "completed" : unknownFtb ? "FTB state unknown/read-only"
                        : unlocked ? "currently unlocked" : "locked/read-only").append('\n')
                .append("dependency mode: ").append(dependencyMode).append('\n');
        if (!unknownDependencies.isEmpty()) out.append("unknown dependency definitions (read-only): ").append(unknownDependencies).append('\n');
        out.append("complete modeled goal definition (JSON; includes requirements, conditions, rewards, hints, and metadata):\n")
                .append(analysisJson(goal)).append('\n');
    }

    /** The goal's definition without what the route has no use for: layout, FTB ids and binding data. */
    static JsonObject analysisJson(BaseGoal goal) {
        JsonObject json = goal.toJson();
        for (String key : List.of("x", "y", "ftbQuestId", "chapter", "originalConditionTypes")) json.remove(key);
        // Hints stay, without the importer's native-binding sentences (raw quest ids and binding JSON).
        String hints = GoalPresentation.playerHint(goal.taskHints);
        if (hints == null || hints.isBlank()) json.remove("taskHints"); else json.addProperty("taskHints", hints);
        return json;
    }


    private static String edit(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        if (state.isReadOnly()) return "Error: this state is read-only; route was not changed.";
        String revision = text(args, "revision"), summary = text(args, "summary");
        if (revision.isBlank()) return "Error: latest revision is required.";
        if (summary.isBlank() || summary.length() > MAX_SUMMARY_LENGTH)
            return "Error: summary must contain 1-" + MAX_SUMMARY_LENGTH + " characters.";
        PackRouteStore.Snapshot current = store(state).snapshot();
        String graph = fingerprint(set);
        if (current.summary().isBlank() || !matchesSaved(set, current.fingerprint()))
            return "Error: no current route to edit; analyze the changed graph first.";
        if (!turnCurrent(state)) return "Error: route turn binding changed; no route was changed.";
        if (!store(state).update(revision, summary, current.fingerprint(), current.paused()))
            return "Error: route revision is stale; read again before editing.";
        return "Pack route edited at revision " + store(state).snapshot().revision() + ".";
    }

    private static String delete(CompanionState state, JsonObject args) throws IOException {
        if (state.isReadOnly()) return "Error: this state is read-only; route was not changed.";
        String revision = text(args, "revision");
        if (revision.isBlank()) return "Error: latest revision is required.";
        PackRouteStore.Snapshot current = store(state).snapshot();
        if (!turnCurrent(state)) return "Error: route turn binding changed; no route was changed.";
        if (!store(state).update(revision, "", "", current.paused()))
            return "Error: route revision is stale; read again before deleting.";
        if (state.goals() != null) {
            state.goals().clearPlannedQueue();
            state.saveWorld();
        }
        return "Pack route summary deleted at revision " + store(state).snapshot().revision()
                + "; pause state and goal history/progress were preserved.";
    }

    private static String pause(CompanionState state, JsonObject args, boolean paused) throws IOException {
        if (state.isReadOnly()) return "Error: this state is read-only; route was not changed.";
        String revision = text(args, "revision");
        if (revision.isBlank()) return "Error: latest revision is required.";
        PackRouteStore.Snapshot current = store(state).snapshot();
        if (!turnCurrent(state)) return "Error: route turn binding changed; no route was changed.";
        if (!store(state).update(revision, current.summary(), current.fingerprint(), paused))
            return "Error: route revision is stale; read again before changing pause state.";
        return paused ? "Pack route paused at revision " + store(state).snapshot().revision() + "."
                : "Pack route resumed at revision " + store(state).snapshot().revision() + "; analysis may restart if the summary is empty.";
    }

    private static String select(CompanionState state, GoalSet set, JsonObject args) throws IOException {
        if (state.isReadOnly()) return "Error: this state is read-only; no goal was selected.";
        if (set == null || state.goals() == null || !set.id.equals(state.goals().goalSetId))
            return "Error: no current goal graph is available.";
        String id = text(args, "goal_id");
        BaseGoal candidate = set.node(id);
        if (candidate == null) return "Error: unknown goal id.";
        PackRouteStore.Snapshot route = store(state).snapshot();
        String graph = fingerprint(set);
        if (route.paused()) return "Error: pack route is paused; no goal was selected.";
        if (route.summary().isBlank() || !matchesSaved(set, route.fingerprint()))
            return "Error: a valid current-graph pack route must be saved before selection.";
        GoalProgress progress = state.goals();
        synchronized (progress) {
            if (hasCurrentGoal(set, progress))
                return "A current goal is already selected (" + progress.routeGoalId + "); it was preserved."
                        // The planner tried to change it four times in one run; say what to do instead.
                        + "\n当前目标已经选定，这次规划里不能更换，不要再调用 select；直接为它保存执行计划并发布任务。"
                        + "\nplanning_selection=preserved; goal_id=" + progress.routeGoalId;
            if (progress.isCompleted(id)) return "Error: completed goals cannot be selected.";
            if (!GoalRegistry.modsPresent(candidate.requiresMod))
                return "Error: required mod is unavailable; this goal is not eligible for selection.";
            if (progress.available(set).stream().noneMatch(goal -> goal == candidate))
                return candidate.ftbQuestId != null && !candidate.ftbQuestId.isBlank()
                        && !progress.ftbUnlocked.containsKey(id)
                        ? "Error: FTB unlock state is unknown; this goal is not eligible for selection."
                        : "Error: goal is locked and not eligible for selection.";
            PackRouteStore.Snapshot latest = store(state).snapshot();
            if (latest.paused() || latest.summary().isBlank() || !matchesSaved(set, latest.fingerprint())
                    || !latest.revision().equals(route.revision()))
                return "Error: saved route changed or became stale; no goal was selected.";
            if (!turnCurrent(state)) return "Error: route turn binding changed; no goal was selected.";
            String oldId = progress.routeGoalId, oldSummary = progress.routeSummary;
            List<GoalProgress.PlannedSegment> oldQueue = progress.plannedQueueSnapshot();
            progress.routeGoalId = id;
            progress.clearPlannedQueue();
            if (!state.saveWorld()) {
                progress.routeGoalId = oldId;
                progress.routeSummary = oldSummary;
                progress.replacePlannedQueue(oldQueue);
                return "Error: goal selection could not be saved; previous selection was restored.";
            }
            observeDiagnostic(() -> {
                DiagnosticProgress observed = diagnosticProgress(state);
                rememberDiagnosticProgress(state, new DiagnosticProgress(DiagnosticStage.TARGET_SELECTED,
                        observed.inspectedChapters(), observed.totalChapters(), observed.inspectedGoals(),
                        observed.totalGoals(), observed.savedThisSession()));
            });
            return "Selected unlocked goal " + id + " using the saved pack route; no branch, completion, quest, or reward state was changed."
                    + "\nplanning_selection=selected; goal_id=" + id;
        }
    }

    private static String staleReason(CompanionState state, GoalSet set, Analysis analysis) throws IOException {
        if (set == null || state.goals() == null) return "current graph unavailable";
        if (!analysis.setId().equals(set.id) || !analysis.setId().equals(state.goals().goalSetId)) return "world/goal set changed";
        if (!matchesSaved(set, analysis.fingerprint())) return "goal graph changed";
        PackRouteStore.Snapshot route = store(state).snapshot();
        if (!analysis.revision().equals(route.revision())) return "saved route revision changed";
        GoalProgress progress = state.goals();
        synchronized (progress) {
            if (!analysis.selectedGoalId().equals(nullToEmpty(progress.routeGoalId))
                    || !analysis.selectedSummary().equals(nullToEmpty(progress.routeSummary))) return "current goal selection changed";
        }
        return null;
    }

    private static ActiveAnalysis latestAnalysis(CompanionState state, GoalSet set) throws IOException {
        synchronized (CACHE_LOCK) {
            Map<String, Analysis> byToken = analyses(state, false);
            if (byToken == null || byToken.isEmpty()) return null;
            List<Map.Entry<String, Analysis>> entries = new ArrayList<>(byToken.entrySet());
            for (int index = entries.size() - 1; index >= 0; index--) {
                Map.Entry<String, Analysis> entry = entries.get(index);
                if (staleReason(state, set, entry.getValue()) == null)
                    return new ActiveAnalysis(entry.getKey(), entry.getValue());
            }
            return null;
        }
    }

    private static String analysisProgress(String token, Analysis analysis) {
        synchronized (analysis) {
            PackRouteSections.Graph graph = analysis.graph();
            int written = 0;
            for (String id : graph.chapterIds()) if (analysis.sections().hasChapter(id)) written++;
            int total = analysis.chapterCount() + analysis.goalCount();
            return "analysis_token=" + token + "; Sections: chapters written " + written + '/' + graph.chapterIds().size()
                    + "; overview " + (analysis.sections().overview() == null ? "missing" : "written")
                    + "; goals read this session " + analysis.inspected().get(analysis.chapterCount(), total).cardinality()
                    + '/' + analysis.goalCount() + "; next_call=" + nextCall(token, analysis);
        }
    }

    /** The one call that moves the analysis on: read the next unwritten chapter, write it, the overview, finish. */
    private static String nextCall(String token, Analysis analysis) {
        PackRouteSections.Graph graph = analysis.graph();
        for (String id : graph.chapterIds()) {
            if (analysis.sections().hasChapter(id)) continue;
            List<String> own = graph.goalsByChapter().getOrDefault(id, List.of());
            int firstUnread = -1;
            for (int index = 0; index < own.size(); index++) {
                if (!analysis.inspected().get(goalBit(analysis, own.get(index)))) {
                    firstUnread = index;
                    break;
                }
            }
            // An empty chapter is still opened once, so its title and description are seen before it is written.
            if (firstUnread >= 0 || !analysis.inspected().get(graph.chapterIds().indexOf(id)))
                return "{\"action\":\"inspect\",\"analysis_token\":\"" + token + "\",\"chapter\":\"" + id
                        + "\",\"offset\":" + Math.max(0, firstUnread) + ",\"limit\":10}";
            return "{\"action\":\"write_chapter\",\"analysis_token\":\"" + token + "\",\"chapter\":\"" + id
                    + "\", ...the chapter fields}";
        }
        if (analysis.sections().overview() == null)
            return "{\"action\":\"write_overview\",\"analysis_token\":\"" + token + "\", ...the overview fields}";
        return "{\"action\":\"finish\",\"analysis_token\":\"" + token + "\"}";
    }

    private static Analysis analysis(CompanionState state, String token) {
        synchronized (CACHE_LOCK) {
            Map<String, Analysis> byToken = analyses(state, false);
            return byToken == null ? null : byToken.get(token);
        }
    }

    private static void removeAnalysis(CompanionState state, String token) {
        synchronized (CACHE_LOCK) {
            Map<String, Analysis> byToken = analyses(state, false);
            if (byToken != null) byToken.remove(token);
        }
    }


    private static List<GoalSet.Chapter> chaptersFor(GoalSet set) {
        List<GoalSet.Chapter> chapters = new ArrayList<>();
        LinkedHashSet<String> declared = new LinkedHashSet<>();
        if (set.chapters != null) {
            set.chapters.stream().filter(chapter -> chapter != null && chapter.id != null && !chapter.id.isBlank())
                    .sorted(Comparator.comparingInt(chapter -> chapter.order)).forEach(chapter -> {
                        chapters.add(chapter); declared.add(chapter.id);
                    });
        }
        if (set.nodes != null) for (BaseGoal goal : set.nodes) {
            if (goal != null && goal.chapter != null && !goal.chapter.isBlank() && !declared.contains(goal.chapter)) {
                chapters.add(new GoalSet.Chapter(goal.chapter, goal.chapter, chapters.size()));
                declared.add(goal.chapter);
            }
        }
        return chapters;
    }

    private static String text(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
        try { return args.get(key).getAsString().trim(); }
        catch (RuntimeException invalid) { return ""; }
    }

    private static int integer(JsonObject args, String key, int fallback) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
        try { return args.get(key).getAsInt(); }
        catch (RuntimeException invalid) { return -1; }
    }

    private static String safeMessage(Exception failure) {
        return failure == null ? "I/O error" : failure.getClass().getSimpleName();
    }
    private static String safe(String text) { return text == null ? "" : text; }
    private static String nullToEmpty(String text) { return text == null ? "" : text; }
}
