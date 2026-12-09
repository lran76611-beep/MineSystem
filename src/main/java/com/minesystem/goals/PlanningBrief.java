package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The planning follow-up's brief (docs/DESIGN_PLANNING_BRIEF.md, section B): everything the planner
 * would otherwise have read one tool round at a time, gathered in code before the request.
 *
 * <p>The reads go through the same planning tool gate the model's calls use, so they see exactly what a
 * model call would and are refused the same way when the binding moves. Each section is clipped; the
 * planner can still look further with its own tools when the brief is not enough.
 */
public final class PlanningBrief {
    private PlanningBrief() {}

    /** A read through the planning gate: tool name and arguments in, receipt out. */
    @FunctionalInterface
    public interface Reader {
        String read(String name, JsonObject args);
    }

    static final int SECTION_LIMIT = 3000;
    static final int ROUTE_EXCERPT_LIMIT = 1800;
    static final int CANDIDATE_CHAIN_LIMIT = 6500;
    static final int QUICK_CLAIM_LIMIT = 2200;
    static final int MAX_QUICK_CLAIM = 10;
    static final int MAX_QUICK_CLAIM_PER_OTHER_CHAPTER = 3;
    static final int MAX_CANDIDATE_ROOTS = 3;
    static final int MAX_CANDIDATE_HOPS = 5;
    static final int MAX_CANDIDATE_NODES = 10;
    static final int RECIPE_LIMIT = 1500;
    static final int MAX_RECIPES = 6;
    static final int INTENT_LIMIT = 600;
    static final int MAX_PINNED = 5;
    static final int MAX_PLAYER_LINES = 5;
    static final int MAX_RECEIPTS = 10;
    static final int RECEIPTS_LIMIT = 6000;
    /** Tighter receipt cap when planning-chat.jsonl already holds prior runs verbatim. */
    static final int MAX_WINDOW_RECEIPTS = 3;
    static final int WINDOW_RECEIPTS_LIMIT = 1800;
    /** When a chapter has more completed nodes than this, collapse older completed rows into one summary line. */
    static final int COLLAPSE_COMPLETED_AFTER = 8;
    static final int KEEP_RECENT_COMPLETED_NODES = 4;

    public static final String HEADER = "【规划简报｜系统数据，不是用户说的话】";

    /**
     * @param pinned  the conversation's pinned memories (their content is the player's stated facts)
     * @param history the conversation, oldest first; only the player's own recent lines are used
     */
    public static String build(CompanionState state, GoalSet set, List<JsonObject> pinned,
                               List<JsonObject> history, Reader reader) {
        return build(state, set, pinned, history, planningReceipts(history), false, reader);
    }

    /** The planning receipts in a conversation, oldest first, as their dated text. */
    public static List<String> planningReceipts(List<JsonObject> transcript) {
        List<String> out = new ArrayList<>();
        if (transcript == null) return out;
        for (JsonObject message : transcript) {
            if (!com.minesystem.chat.ChatStore.isPlanningReceipt(message)) continue;
            String text = content(message);
            if (text.isEmpty()) continue;
            String when = "";
            try {
                if (message.has("_at")) when = java.time.Instant.ofEpochMilli(message.get("_at").getAsLong())
                        .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
                        .truncatedTo(java.time.temporal.ChronoUnit.MINUTES).toString().replace('T', ' ');
            } catch (RuntimeException noTime) { }
            out.add((when.isEmpty() ? "" : "【" + when + "】") + text);
        }
        return out;
    }

    /**
     * The newest receipts that fit, oldest of them first. Taken from the newest backwards: clipping the joined text
     * at the end, as a section does, dropped exactly the newest one.
     */
    static String newestReceipts(List<String> receipts) {
        return newestReceipts(receipts, MAX_RECEIPTS, RECEIPTS_LIMIT);
    }

    static String newestReceipts(List<String> receipts, int maxCount, int charLimit) {
        java.util.LinkedList<String> kept = new java.util.LinkedList<>();
        int length = 0;
        for (int i = receipts.size() - 1; i >= 0 && kept.size() < maxCount; i--) {
            String receipt = receipts.get(i) == null ? "" : receipts.get(i).strip();
            if (receipt.isEmpty()) continue;
            int room = charLimit - length - (kept.isEmpty() ? 0 : 2);
            if (receipt.length() > room) {
                if (kept.isEmpty()) kept.addFirst(receipt.substring(0, Math.max(0, room - 1)) + "…");
                break;
            }
            kept.addFirst(receipt);
            length += receipt.length() + (kept.size() > 1 ? 2 : 0);
        }
        return String.join("\n\n", kept);
    }

    public static String build(CompanionState state, GoalSet set, List<JsonObject> pinned,
                               List<JsonObject> history, List<String> receipts, Reader reader) {
        return build(state, set, pinned, history, receipts, false, reader);
    }

    /**
     * @param receipts       what earlier planning runs did, oldest first (see {@link #planningReceipts})
     * @param hasPriorWindow true when {@code planning-chat.jsonl} already holds prior runs (trims duplicate receipts)
     */
    public static String build(CompanionState state, GoalSet set, List<JsonObject> pinned,
                               List<JsonObject> history, List<String> receipts, boolean hasPriorWindow, Reader reader) {
        return build(state, set, pinned, history, receipts, hasPriorWindow, null, reader);
    }

    /**
     * Window-aware full brief: omits static route excerpts, prior receipts, goal details, and recipes
     * already retained verbatim in {@code priorFacts}.
     */
    public static String build(CompanionState state, GoalSet set, List<JsonObject> pinned,
                               List<JsonObject> history, List<String> receipts,
                               PlanningWindowFacts priorFacts, Reader reader) {
        boolean hasPrior = priorFacts != null && priorFacts.hasPriorWindow();
        return build(state, set, pinned, history, receipts, hasPrior, priorFacts, reader);
    }

    private static String build(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                List<JsonObject> history, List<String> receipts, boolean hasPriorWindow,
                                PlanningWindowFacts priorFacts, Reader reader) {
        StringBuilder brief = new StringBuilder(HEADER).append('\n');
        GoalProgress progress = state == null ? null : state.goals();
        BaseGoal current = null;
        if (set != null && progress != null && PackRouteTool.hasCurrentGoal(set, progress))
            current = set.node(progress.routeGoalId);

        section(brief, "进度", status(state, set, progress, current), SECTION_LIMIT);
        String focusId = current != null ? current.id : null;
        // Full route already sits in planningSystemPrompt and the first brief; skip repeating the excerpt on later runs.
        if (priorFacts == null || !priorFacts.hasPriorWindow()) {
            String excerpt = routeExcerpt(state, set, progress, focusId);
            if (!excerpt.isEmpty()) {
                section(brief, "首轮路线导航（当前阶段、主线关键点与开局指引，规划以它为骨架）", excerpt, ROUTE_EXCERPT_LIMIT);
            }
        }
        if (current != null) {
            section(brief, "当前目标", reader.read("query_goals", args("goal_id", current.id)), SECTION_LIMIT);
            String plan = progress.routeSummary == null ? "" : progress.routeSummary.strip();
            if (!plan.isEmpty()) {
                if (priorFacts != null && priorFacts.hasPlan(plan)) {
                    section(brief, "该目标已保存的执行计划", "见前文 goal_guidance 保存的执行计划。", SECTION_LIMIT);
                } else {
                    section(brief, "该目标已保存的执行计划", plan, SECTION_LIMIT);
                }
            }
        }
        PackRouteDraft.Structure structure = current == null && set != null && progress != null
                ? routeStructure(state, set) : null;
        Bearings rawBearings = current == null && set != null && progress != null
                ? bearings(set, progress, structure) : null;
        List<BaseGoal> candidates = current == null && rawBearings != null
                ? candidateChain(set, progress, rawBearings.chapterId(), structure) : List.of();
        Set<String> candidateIds = new java.util.HashSet<>();
        for (BaseGoal g : candidates) if (g != null && g.id != null) candidateIds.add(g.id);
        Bearings bearings = rawBearings == null || candidateIds.isEmpty() ? rawBearings
                : bearings(set, progress, structure, candidateIds);
        if (bearings != null) {
            section(brief, "最近完成（新的在后）", bearings.recent(), SECTION_LIMIT);
            section(brief, "各章进度（按路线阶段排列）", bearings.chapters(), CHAPTERS_LIMIT);
            section(brief, "「" + bearings.chapterTitle() + "」全部节点（状态｜完成条件｜奖励｜前置｜说明）", bearings.nodes(), NODES_LIMIT);
            unlockSection(brief, set, bearings.chapterTitle(), bearings.unlockPaths());
        }
        String candidateBody = renderCandidateChain(set, progress, candidates,
                priorFacts == null ? Set.of() : priorFacts.knownGoalIds());
        if (!candidateBody.isEmpty()) {
            section(brief, "候选链节点详情（已含完成条件与 ftb_task ID，已列出的无需再调 query_goals）",
                    candidateBody, CANDIDATE_CHAIN_LIMIT);
        }
        String activeChapterId = current != null ? chapterOf(current)
                : (bearings != null ? bearings.chapterId() : "");
        String quickClaims = renderQuickClaimCheckmarks(set, progress, activeChapterId, candidateIds);
        if (!quickClaims.isEmpty()) {
            section(brief, "可顺手勾选领奖的节点（高价值开荒增益可附带为阶段任务的 ftb_task 步骤；普通/经验/支线写入 quick_claim_note 播报顺口提）",
                    quickClaims, QUICK_CLAIM_LIMIT);
        }
        if (current != null) {
            // The selected goal's own chapter: its blockers and what it opens, so the planner need not query for them.
            String chapterId = current.chapter == null ? "" : current.chapter;
            GoalSet.Chapter chapter = set.chapter(chapterId);
            unlockSection(brief, set, chapter == null || chapter.title == null || chapter.title.isBlank()
                    ? (chapterId.isEmpty() ? "未分章" : chapterId) : chapter.title,
                    ChapterUnlockPaths.render(set, progress, chapterId));
        }
        section(brief, "现有任务与追踪状态", reader.read("query_quests", new JsonObject()), SECTION_LIMIT);
        section(brief, "背包", reader.read("list_inventory", new JsonObject()), SECTION_LIMIT);
        if (current != null) {
            appendRecipeSections(brief, recipeTargets(current), priorFacts, reader);
            section(brief, "已有的相关知识卡", reader.read("find_cards", args("query", current.title)), RECIPE_LIMIT);
        } else if (bearings != null && !bearings.chapterTitle().isBlank()) {
            appendRecipeSections(brief, recipeTargets(candidates), priorFacts, reader);
            section(brief, "已有的相关知识卡",
                    reader.read("find_cards", args("query", cardSearchQuery(bearings.chapterTitle(), candidates))),
                    RECIPE_LIMIT);
        }
        if (receipts != null && !receipts.isEmpty() && (priorFacts == null || !priorFacts.hasVerbatimPriorRuns())) {
            int maxCount = hasPriorWindow ? MAX_WINDOW_RECEIPTS : MAX_RECEIPTS;
            int charLimit = hasPriorWindow ? WINDOW_RECEIPTS_LIMIT : RECEIPTS_LIMIT;
            section(brief, "以往的规划回执（新的在后；对照现有任务，看哪些做完了、哪些还没做）",
                    newestReceipts(receipts, maxCount, charLimit), charLimit);
        }
        String intent = playerIntent(pinned, history);
        if (!intent.isEmpty()) section(brief, "用户说过的意愿（原话，规划时要尊重）", intent, INTENT_LIMIT);
        return brief.toString().strip();
    }

    public static String buildContinuation(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                           List<JsonObject> history, List<String> receipts, Reader reader) {
        return buildContinuation(state, set, pinned, history, receipts, false, null, reader);
    }

    public static String buildContinuation(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                           List<JsonObject> history, List<String> receipts,
                                           boolean hasPriorWindow, Reader reader) {
        return buildContinuation(state, set, pinned, history, receipts, hasPriorWindow, null, reader);
    }

    /**
     * Window-aware light continuation brief: deduplicates route excerpt, saved plan, goal details,
     * pre-read recipes, and prior receipts already preserved verbatim in {@code priorFacts}.
     */
    public static String buildContinuation(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                           List<JsonObject> history, List<String> receipts,
                                           PlanningWindowFacts priorFacts, Reader reader) {
        boolean hasPrior = priorFacts != null && priorFacts.hasPriorWindow();
        return buildContinuation(state, set, pinned, history, receipts, hasPrior, priorFacts, reader);
    }

    /**
     * The brief for a light continuation (0.15.166): the previous segment is finished and its saved plan already
     * says what comes next, so this carries that plan and its chapter's unlock path - not every chapter's progress
     * and not one chapter's whole node list.
     */
    private static String buildContinuation(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                            List<JsonObject> history, List<String> receipts, boolean hasPriorWindow,
                                            PlanningWindowFacts priorFacts, Reader reader) {
        StringBuilder brief = new StringBuilder(HEADER).append('\n');
        GoalProgress progress = state == null ? null : state.goals();
        String previousId = "";
        String plan = "";
        if (progress != null) {
            synchronized (progress) {
                previousId = progress.routeGoalId == null ? "" : progress.routeGoalId;
                plan = progress.routeSummary == null ? "" : progress.routeSummary.strip();
            }
        }
        BaseGoal previous = set == null ? null : set.node(previousId);
        String previousTitle = previous == null || previous.title == null || previous.title.isBlank()
                ? previousId : "「" + previous.title + "」";
        String chapterId = PlanningContinuation.chapterId(set, progress);
        String chapterTitle = chapterTitle(set, chapterId);

        // The facts stand, but not the next step status() gives without a goal ("start from step one: read the
        // chapters"): this run continues a plan that already names the next node.
        String standing = status(state, set, progress, null);
        int nextStep = standing.lastIndexOf("下一步：");
        if (nextStep > 0) standing = standing.substring(0, nextStep);
        section(brief, "进度", standing + "上一段已完成：" + previousTitle + "；" +
                "这次接着做它执行计划里写的那一小段，「" + chapterTitle + "」的解锁路径见下方。", SECTION_LIMIT);
        if (priorFacts == null || !priorFacts.hasPriorWindow()) {
            String excerpt = routeExcerpt(state, set, progress, previousId.isEmpty() ? null : previousId);
            if (!excerpt.isEmpty()) {
                section(brief, "首轮路线导航（当前阶段、主线关键点与开局指引，规划以它为骨架）", excerpt, ROUTE_EXCERPT_LIMIT);
            }
        }
        if (priorFacts != null && priorFacts.hasPlan(plan)) {
            section(brief, "上一段（已完成）：" + previousTitle + "的执行计划",
                    "见前文 goal_guidance 保存的执行计划，按其末句衔接点推进。", SECTION_LIMIT);
        } else {
            section(brief, "上一段（已完成）：" + previousTitle + "的执行计划", plan, SECTION_LIMIT);
        }
        unlockSection(brief, set, chapterTitle, ChapterUnlockPaths.render(set, progress, chapterId));
        List<BaseGoal> candidates = candidateChain(set, progress, chapterId, routeStructure(state, set));
        Set<String> candidateIds = new java.util.HashSet<>();
        for (BaseGoal g : candidates) if (g != null && g.id != null) candidateIds.add(g.id);
        String candidateBody = renderCandidateChain(set, progress, candidates,
                priorFacts == null ? Set.of() : priorFacts.knownGoalIds());
        if (!candidateBody.isEmpty()) {
            section(brief, "候选链节点详情（已含完成条件与 ftb_task ID，已列出的无需再调 query_goals）",
                    candidateBody, CANDIDATE_CHAIN_LIMIT);
        }
        String quickClaims = renderQuickClaimCheckmarks(set, progress, chapterId, candidateIds);
        if (!quickClaims.isEmpty()) {
            section(brief, "可顺手勾选领奖的节点（高价值开荒增益可附带为阶段任务的 ftb_task 步骤；普通/经验/支线写入 quick_claim_note 播报顺口提）",
                    quickClaims, QUICK_CLAIM_LIMIT);
        }
        section(brief, "现有任务与追踪状态", reader.read("query_quests", new JsonObject()), SECTION_LIMIT);
        section(brief, "背包", reader.read("list_inventory", new JsonObject()), SECTION_LIMIT);
        appendRecipeSections(brief, recipeTargets(candidates), priorFacts, reader);
        section(brief, "已有的相关知识卡",
                reader.read("find_cards", args("query", cardSearchQuery(chapterTitle, candidates))),
                RECIPE_LIMIT);
        if (receipts != null && !receipts.isEmpty() && (priorFacts == null || !priorFacts.hasVerbatimPriorRuns())) {
            int maxCount = hasPriorWindow ? MAX_WINDOW_RECEIPTS : MAX_RECEIPTS;
            int charLimit = hasPriorWindow ? WINDOW_RECEIPTS_LIMIT : RECEIPTS_LIMIT;
            section(brief, "以往的规划回执（新的在后；对照现有任务，看哪些做完了、哪些还没做）",
                    newestReceipts(receipts, maxCount, charLimit), charLimit);
        }
        String intent = playerIntent(pinned, history);
        if (!intent.isEmpty()) section(brief, "用户说过的意愿（原话，规划时要尊重）", intent, INTENT_LIMIT);
        return brief.toString().strip();
    }

    private static String cardSearchQuery(String primary, List<BaseGoal> candidates) {
        String base = primary == null ? "" : primary.strip();
        if (candidates == null || candidates.isEmpty()) return base;
        StringBuilder sb = new StringBuilder(base);
        int added = 0;
        for (BaseGoal g : candidates) {
            if (g == null || g.title == null || g.title.isBlank()) continue;
            String t = g.title.strip();
            if (t.equalsIgnoreCase(base) || sb.toString().toLowerCase(Locale.ROOT).contains(t.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (sb.length() + t.length() + 1 > 64) break;
            if (sb.length() > 0) sb.append(' ');
            sb.append(t);
            if (++added >= 3) break;
        }
        return sb.toString();
    }

    private static void appendRecipeSections(StringBuilder brief, List<String> targets,
                                             PlanningWindowFacts priorFacts, Reader reader) {
        if (targets == null || targets.isEmpty()) return;
        List<String> reused = new ArrayList<>();
        for (String item : targets) {
            if (priorFacts != null && priorFacts.hasRecipeOutput(item)) {
                reused.add(item);
                continue;
            }
            section(brief, "配方：" + item, reader.read("find_recipes", args("output", item)), RECIPE_LIMIT);
        }
        if (!reused.isEmpty()) {
            section(brief, "已核实配方（前文已有，无需再调 find_recipes）", String.join("、", reused), SECTION_LIMIT);
        }
    }

    /** {@link #buildContinuation} without an explicit receipt list: the conversation's own planning receipts. */
    public static String buildContinuation(CompanionState state, GoalSet set, List<JsonObject> pinned,
                                           List<JsonObject> history, Reader reader) {
        return buildContinuation(state, set, pinned, history, planningReceipts(history), reader);
    }

    /** A chapter's display title, or its id when the pack never named it. */
    private static String chapterTitle(GoalSet set, String chapterId) {
        GoalSet.Chapter chapter = set == null ? null : set.chapter(chapterId);
        if (chapter != null && chapter.title != null && !chapter.title.isBlank()) return chapter.title;
        return chapterId == null || chapterId.isEmpty() ? "未分章" : chapterId;
    }

    /**
     * Where planning stands, said outright: the goal (and that it cannot change), whether the plan is saved,
     * whether its task exists, how the goal is completed, and what to do next. Without it the planner
     * re-derived all of this from raw tool output every request - re-reading the goal, re-checking its
     * prerequisites and trying to select another goal.
     */
    static String status(CompanionState state, GoalSet set, GoalProgress progress, BaseGoal current) {
        StringBuilder out = new StringBuilder();
        if (current == null) {
            out.append("当前目标：还没有选定。\n");
            java.util.List<String> skipped = new java.util.ArrayList<>();
            if (set != null && progress != null) {
                synchronized (progress) {
                    for (String id : progress.skippedGoals) {
                        BaseGoal node = set.node(id);
                        if (node != null) skipped.add("「" + node.title + "」[" + id + "]");
                    }
                }
            }
            if (!skipped.isEmpty())
                out.append("用户已跳过的目标（不要再选，除非用户明确要求）：").append(String.join("、", skipped)).append("。\n");
            out.append("下一步：按规则从第一步做起：认章节，从可做的节点里确定目标并用 pack_route(action=select, goal_id) 选定，"
                    + "查清怎么完成，再保存执行计划、发布任务。");
            return out.toString();
        }
        boolean planSaved = progress.routeSummary != null && !progress.routeSummary.isBlank();
        Boolean taskExists = guidanceTaskExists(set, progress);
        out.append("当前目标：「").append(current.title).append("」[").append(current.id)
                .append("]，已选定，这次规划里不能更换；它已解锁，前置都已完成，不用再核实。\n");
        out.append("执行计划：").append(planSaved ? "已保存（见下方，可以改写后重新保存）" : "还没有保存").append("。\n");
        if (taskExists != null)
            out.append("这个目标的引导任务：").append(taskExists ? "已经有了，不要重复发布" : "还没有").append("。\n");
        java.util.List<String> checkmarks = new java.util.ArrayList<>();
        for (BaseGoal.Completion condition : current.conditions())
            if (condition != null && com.minesystem.tasks.Step.FTB_TASK.equals(condition.type)
                    && condition.target != null && !condition.target.isBlank()) checkmarks.add(condition.target);
        if (!checkmarks.isEmpty())
            out.append("完成方式：在 FTB 任务书里点击确认，由服务端核验。任务最后一步用 {\"type\":\"ftb_task\",\"target\":\"")
                    .append(checkmarks.get(0)).append("\",\"amount\":1,\"consume\":false}，前面放确认之前需要做的准备。\n");
        out.append("下一步：").append(Boolean.TRUE.equals(taskExists) ? "不用再发布任务，写交接说明。"
                : planSaved ? "发布首个任务（create_quest）。" : "保存执行计划，紧接着发布首个任务。");
        return out.toString();
    }

    /** Whether the current goal already has its guiding task; null when the task list cannot be read here. */
    private static Boolean guidanceTaskExists(GoalSet set, GoalProgress progress) {
        try {
            return PackPlanningController.hasGuidanceTask(set, progress,
                    com.minesystem.tasks.QuestStore.forCurrentWorld().list());
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static final int MAX_RECENT = 8;
    static final int CHAPTERS_LIMIT = 6000;
    static final int NODES_LIMIT = 14000;
    static final int AVAILABLE_DESC = 300;
    static final int LOCKED_DESC = 40;
    static final String MAIN_ROLE = "主线";
    static final String OPTIONAL_MARK = "可选";
    static final String SKIPPED_MARK = "用户已跳过";

    /** Where the user stands, as facts: what was ticked lately, every chapter's progress, and one chapter in full. */
    record Bearings(String recent, String chapters, String chapterTitle, String nodes, String chapterId, String unlockPaths) { }

    /** Key the saved route draft was written under: the saved fingerprint while it matches this graph, else the current one. */
    private static String savedKey(CompanionState state, GoalSet set) {
        try {
            String saved = PackRouteTool.store(state).snapshot().fingerprint();
            if (PackRouteTool.matchesSaved(set, saved)) return saved;
        } catch (java.io.IOException | RuntimeException unreadable) { }
        return PackRouteTool.fingerprint(set);
    }

    /**
     * Structured excerpt from the saved 3-step pack route (current stage, end goal, next main-line milestones,
     * and opening guidance). Returns "" when no complete 3-step route exists for this graph.
     */
    static String routeExcerpt(CompanionState state, GoalSet set, GoalProgress progress, String focusGoalId) {
        if (state == null || set == null || progress == null) return "";
        try {
            PackRouteSections.Graph graph = PackRouteTool.graphFor(set);
            PackRouteDraft draft = PackRouteDraft.load(state.worldDir(), savedKey(state, set), graph);
            String excerpt = draft.excerpt(graph, focusGoalId, progress::isCompleted, 8);
            return excerpt == null || excerpt.isBlank() ? "" : excerpt.strip();
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** The saved route's chapter roles and stages, or null when there is no three-step route for this graph. */
    static PackRouteDraft.Structure routeStructure(CompanionState state, GoalSet set) {
        if (state == null || set == null) return null;
        try {
            PackRouteSections.Graph graph = PackRouteTool.graphFor(set);
            return PackRouteDraft.load(state.worldDir(), savedKey(state, set), graph).structure();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * The facts a player reads the quest book by: no judgement about which goal is next - that is the planner's,
     * and a program narrowing it chose wrong. The chapter shown in full is the main-line chapter ticked most
     * recently (tutorial pages are ticked in passing and say nothing about progress), else the first main-line one.
     */
    static Bearings bearings(GoalSet set, GoalProgress progress, PackRouteDraft.Structure structure) {
        return bearings(set, progress, structure, Set.of());
    }

    /**
     * Renders chapter progress and the active chapter's nodes; omits verbose descriptions for nodes
     * already expanded in {@code detailedIds} (the candidate chain below) and collapses older completed
     * rows when a chapter has more than {@link #COLLAPSE_COMPLETED_AFTER} completed nodes.
     */
    static Bearings bearings(GoalSet set, GoalProgress progress, PackRouteDraft.Structure structure,
                             Set<String> detailedIds) {
        Set<String> expanded = detailedIds == null ? Set.of() : detailedIds;
        java.util.Map<String, String> roles = structure == null || structure.roles() == null ? java.util.Map.of() : structure.roles();
        java.util.Map<String, String> chapterTitles = new java.util.LinkedHashMap<>();
        for (GoalSet.Chapter chapter : set.chaptersInOrder()) chapterTitles.put(chapter.id, chapter.title);
        java.util.Map<String, List<BaseGoal>> byChapter = new java.util.LinkedHashMap<>();
        for (BaseGoal goal : set.nodes) byChapter.computeIfAbsent(chapterOf(goal), key -> new ArrayList<>()).add(goal);
        Set<String> available = new java.util.HashSet<>();
        List<String> completed;
        synchronized (progress) {
            for (BaseGoal goal : progress.available(set)) available.add(goal.id);
            completed = new ArrayList<>(progress.completed);
        }

        java.util.Map<String, Integer> lastTicked = new java.util.HashMap<>();
        for (int i = 0; i < completed.size(); i++) {
            BaseGoal goal = set.node(completed.get(i));
            if (goal != null) lastTicked.put(chapterOf(goal), i);
        }
        List<String> recent = new ArrayList<>();
        for (int i = Math.max(0, completed.size() - MAX_RECENT); i < completed.size(); i++) {
            BaseGoal goal = set.node(completed.get(i));
            if (goal != null) recent.add("- " + goal.title + "（" + titleOf(chapterTitles, chapterOf(goal)) + "）");
        }

        List<String> order = new ArrayList<>();
        java.util.Map<String, String> stageOf = new java.util.HashMap<>();
        if (structure != null && structure.stages() != null)
            for (PackRouteDraft.Stage stage : structure.stages())
                for (String chapter : stage.chapters())
                    if (byChapter.containsKey(chapter) && !order.contains(chapter)) {
                        order.add(chapter);
                        stageOf.put(chapter, stage.name());
                    }
        for (String chapter : chapterTitles.keySet()) if (byChapter.containsKey(chapter) && !order.contains(chapter)) order.add(chapter);
        for (String chapter : byChapter.keySet()) if (!order.contains(chapter)) order.add(chapter);

        String latest = null, here = null;
        for (String chapter : order) {
            Integer at = lastTicked.get(chapter);
            if (at == null) continue;
            if (latest == null || at > lastTicked.get(latest)) latest = chapter;
            if (MAIN_ROLE.equals(roleOf(roles, chapter)) && (here == null || at > lastTicked.get(here))) here = chapter;
        }
        if (here == null) for (String chapter : order) if (MAIN_ROLE.equals(roleOf(roles, chapter))) { here = chapter; break; }
        if (here == null) here = latest != null ? latest : order.isEmpty() ? "" : order.get(0);

        StringBuilder chapters = new StringBuilder();
        for (String chapter : order) {
            List<BaseGoal> nodes = byChapter.get(chapter);
            int done = 0, open = 0;
            for (BaseGoal goal : nodes) {
                if (progress.isCompleted(goal.id)) done++;
                else if (available.contains(goal.id)) open++;
            }
            String role = roleOf(roles, chapter);
            chapters.append("- ").append(titleOf(chapterTitles, chapter))
                    .append("｜").append(role.isEmpty() ? "未定位" : role)
                    .append("｜").append(stageOf.getOrDefault(chapter, "未归入阶段"))
                    .append("｜完成 ").append(done).append('/').append(nodes.size())
                    .append("｜可做 ").append(open)
                    .append(chapter.equals(here) ? " ← 最近打勾的主线章节" : chapter.equals(latest) ? " ← 最近打勾" : "")
                    .append('\n');
        }

        List<BaseGoal> chapterNodes = byChapter.getOrDefault(here, List.of());
        List<String> doneIds = new ArrayList<>();
        for (BaseGoal goal : chapterNodes) if (progress.isCompleted(goal.id)) doneIds.add(goal.id);
        Set<String> keepDone = new java.util.HashSet<>();
        boolean collapseDone = doneIds.size() > COLLAPSE_COMPLETED_AFTER;
        if (collapseDone) {
            for (int i = Math.max(0, doneIds.size() - KEEP_RECENT_COMPLETED_NODES); i < doneIds.size(); i++) {
                keepDone.add(doneIds.get(i));
            }
        }
        StringBuilder nodes = new StringBuilder();
        if (collapseDone) {
            nodes.append("- [完成] （已省略较早完成的 ").append(doneIds.size() - keepDone.size())
                    .append(" 个前置节点，仅保留最近 ").append(keepDone.size()).append(" 个）\n");
        }
        for (BaseGoal goal : chapterNodes) {
            boolean done = progress.isCompleted(goal.id), open = !done && available.contains(goal.id);
            if (done && collapseDone && !keepDone.contains(goal.id)) continue;
            nodes.append("- [").append(done ? "完成" : open ? "可做" : "未解锁").append("] ")
                    .append(goal.title).append(" [").append(goal.id).append("]｜").append(conditionBrief(goal));
            if (!done) {
                String rewards = rewardBrief(goal);
                if (!rewards.isEmpty()) nodes.append("｜奖励：").append(rewards);
            }
            if (goal.isOptional()) nodes.append("｜").append(OPTIONAL_MARK);
            if (progress.isSkipped(goal.id)) nodes.append("｜").append(SKIPPED_MARK);
            List<String> needs = new ArrayList<>();
            if (goal.requires != null) for (String id : goal.requires) {
                BaseGoal need = set.node(id);
                if (need != null && needs.size() < 3) needs.add(need.title);
            }
            if (!needs.isEmpty()) nodes.append("｜前置：").append(String.join("、", needs));
            if (expanded.contains(goal.id)) {
                nodes.append("｜详情见下方候选链");
            } else {
                String desc = goal.desc == null ? "" : goal.desc.replace('\n', ' ').strip();
                if (!done && !desc.isEmpty()) nodes.append("｜").append(clipInline(desc, open ? AVAILABLE_DESC : LOCKED_DESC));
            }
            nodes.append('\n');
        }
        return new Bearings(String.join("\n", recent), chapters.toString().strip(),
                titleOf(chapterTitles, here), nodes.toString().strip(), here,
                ChapterUnlockPaths.render(set, progress, here));
    }

    /** A node's conditions in a few words: a quest-book tick is said as such, an FTB id means nothing here. */
    static String conditionBrief(BaseGoal goal) {
        List<String> out = new ArrayList<>();
        for (BaseGoal.Completion condition : goal.conditions()) {
            if (condition == null || out.size() >= 3) continue;
            String type = condition.type == null ? "" : condition.type.trim().toLowerCase(Locale.ROOT);
            if ("checkmark".equals(condition.originalType) || com.minesystem.tasks.Step.FTB_TASK.equals(type)) out.add("任务书勾选");
            else if (com.minesystem.tasks.Step.FTB_QUEST.equals(type)) out.add("完成任务书任务");
            else if (condition.isManual()) out.add("手动确认");
            else out.add(type + " " + condition.target + (condition.amount > 1 ? "×" + condition.amount : ""));
        }
        return out.isEmpty() ? "无条件" : String.join("；", out);
    }

    private static String chapterOf(BaseGoal goal) {
        return goal.chapter == null ? "" : goal.chapter;
    }

    private static String titleOf(java.util.Map<String, String> titles, String chapter) {
        String title = titles.get(chapter);
        return title == null || title.isBlank() ? (chapter.isEmpty() ? "未分章" : chapter) : title;
    }

    private static String roleOf(java.util.Map<String, String> roles, String chapter) {
        String role = roles.get(chapter);
        if (role == null) for (var entry : roles.entrySet()) if (entry.getKey().equalsIgnoreCase(chapter)) { role = entry.getValue(); break; }
        return role == null ? "" : role;
    }

    private static String clipInline(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }

    /** The items worth looking up before planning: what the goal's conditions make, gather or ask for. */
    static List<String> recipeTargets(BaseGoal goal) {
        Set<String> targets = new LinkedHashSet<>();
        for (BaseGoal.Completion condition : goal.conditions()) {
            String type = condition.type == null ? "" : condition.type.trim().toLowerCase(Locale.ROOT);
            if (!Set.of("collect", "craft", "smelt", "place").contains(type)) continue;
            addItem(targets, condition.target);
        }
        if (goal.requirementItems != null) for (String item : goal.requirementItems) addItem(targets, item);
        List<String> list = new ArrayList<>(targets);
        return list.size() > MAX_RECIPES ? list.subList(0, MAX_RECIPES) : list;
    }

    static List<String> recipeTargets(List<BaseGoal> goals) {
        if (goals == null || goals.isEmpty()) return List.of();
        Set<String> targets = new LinkedHashSet<>();
        for (BaseGoal goal : goals) {
            if (goal == null) continue;
            for (String item : recipeTargets(goal)) {
                targets.add(item);
                if (targets.size() >= MAX_RECIPES) return new ArrayList<>(targets);
            }
        }
        return new ArrayList<>(targets);
    }

    static List<BaseGoal> candidateChain(GoalSet set, GoalProgress progress, String chapterId) {
        return candidateChain(set, progress, chapterId, null);
    }

    /**
     * Collects candidate goals in {@code chapterId} up to {@link #MAX_CANDIDATE_HOPS} hops and
     * {@link #MAX_CANDIDATE_NODES} nodes. When {@code structure} is present and fewer than
     * {@link #MAX_CANDIDATE_NODES} nodes were collected, bridges into the next {@code 主线} chapter
     * so multi-point planning can span chapter boundaries.
     */
    static List<BaseGoal> candidateChain(GoalSet set, GoalProgress progress, String chapterId,
                                         PackRouteDraft.Structure structure) {
        if (set == null || progress == null || chapterId == null || chapterId.isBlank()) return List.of();
        Set<String> availableIds = new java.util.HashSet<>();
        synchronized (progress) {
            for (BaseGoal g : progress.available(set)) availableIds.add(g.id);
        }
        Set<String> unlocksInChapter = chapterUnlockers(set, progress, chapterId);
        java.util.Map<String, BaseGoal> selected = new java.util.LinkedHashMap<>();
        List<BaseGoal> openRoots = new ArrayList<>();
        for (BaseGoal goal : set.nodes) {
            if (goal == null || !chapterId.equals(chapterOf(goal))) continue;
            if (progress.isCompleted(goal.id) || goal.isOptional() || progress.isSkipped(goal.id)) continue;
            if (!availableIds.contains(goal.id)) continue;
            openRoots.add(goal);
        }
        openRoots.sort(java.util.Comparator.comparingInt(g -> candidatePriority(g, unlocksInChapter)));
        List<String> frontier = new ArrayList<>();
        for (BaseGoal goal : openRoots) {
            selected.put(goal.id, goal);
            frontier.add(goal.id);
            if (selected.size() >= MAX_CANDIDATE_ROOTS) break;
        }
        walkHops(set, progress, chapterId, frontier, selected, MAX_CANDIDATE_HOPS, unlocksInChapter);

        if (selected.size() < MAX_CANDIDATE_NODES && structure != null) {
            String nextChapter = nextMainChapter(structure, chapterId);
            if (nextChapter != null) {
                Set<String> unlocksInNext = chapterUnlockers(set, progress, nextChapter);
                List<BaseGoal> nextOpen = new ArrayList<>();
                for (BaseGoal goal : set.nodes) {
                    if (goal == null || !nextChapter.equals(chapterOf(goal)) || selected.containsKey(goal.id)) continue;
                    if (progress.isCompleted(goal.id) || goal.isOptional() || progress.isSkipped(goal.id)) continue;
                    if (!availableIds.contains(goal.id) && hasInChapterPrereq(set, progress, goal, nextChapter)) continue;
                    nextOpen.add(goal);
                }
                nextOpen.sort(java.util.Comparator.comparingInt(g -> candidatePriority(g, unlocksInNext)));
                List<String> nextFrontier = new ArrayList<>();
                int nextRoots = 0;
                for (BaseGoal goal : nextOpen) {
                    if (selected.size() >= MAX_CANDIDATE_NODES || nextRoots >= MAX_CANDIDATE_ROOTS) break;
                    selected.put(goal.id, goal);
                    nextFrontier.add(goal.id);
                    nextRoots++;
                }
                walkHops(set, progress, nextChapter, nextFrontier, selected, 2, unlocksInNext);
            }
        }
        return new ArrayList<>(selected.values());
    }

    private static void walkHops(GoalSet set, GoalProgress progress, String chapterId, List<String> frontier,
                                 java.util.Map<String, BaseGoal> selected, int maxHops,
                                 Set<String> unlocksInChapter) {
        for (int hop = 0; hop < maxHops && !frontier.isEmpty() && selected.size() < MAX_CANDIDATE_NODES; hop++) {
            Set<String> frontierSet = new java.util.HashSet<>(frontier);
            List<BaseGoal> hopCandidates = new ArrayList<>();
            for (BaseGoal goal : set.nodes) {
                if (goal == null || !chapterId.equals(chapterOf(goal)) || selected.containsKey(goal.id)) continue;
                if (progress.isCompleted(goal.id) || goal.isOptional() || progress.isSkipped(goal.id)) continue;
                if (goal.requires == null) continue;
                boolean dependsOnFrontier = false;
                for (String req : goal.requires) {
                    if (frontierSet.contains(req)) {
                        dependsOnFrontier = true;
                        break;
                    }
                }
                if (dependsOnFrontier) hopCandidates.add(goal);
            }
            hopCandidates.sort(java.util.Comparator.comparingInt(g -> candidatePriority(g, unlocksInChapter)));
            List<String> nextFrontier = new ArrayList<>();
            for (BaseGoal goal : hopCandidates) {
                if (selected.size() >= MAX_CANDIDATE_NODES) break;
                selected.put(goal.id, goal);
                nextFrontier.add(goal.id);
            }
            frontier = nextFrontier;
        }
    }

    /** Nodes in {@code chapterId} that unlock at least one incomplete non-optional downstream node in the same chapter. */
    private static Set<String> chapterUnlockers(GoalSet set, GoalProgress progress, String chapterId) {
        Set<String> unlockers = new java.util.HashSet<>();
        if (set == null || set.nodes == null) return unlockers;
        for (BaseGoal goal : set.nodes) {
            if (goal == null || !chapterId.equals(chapterOf(goal))) continue;
            if (progress.isCompleted(goal.id) || goal.isOptional() || progress.isSkipped(goal.id)) continue;
            if (goal.requires != null) {
                for (String req : goal.requires) {
                    if (req != null && !req.isBlank()) unlockers.add(req);
                }
            }
        }
        return unlockers;
    }

    /**
     * Candidate priority (lower is higher): 0 = real progression task or unlocks downstream nodes,
     * 1 = pure checkmark leaf with substantive reward, 2 = 0-reward dead-end reading/welcome leaf.
     */
    private static int candidatePriority(BaseGoal goal, Set<String> unlocksInChapter) {
        if (goal == null) return 2;
        if (!isPureCheckmark(goal) || unlocksInChapter.contains(goal.id)) return 0;
        return hasSubstantiveReward(goal) ? 1 : 2;
    }

    /** Compact one-line summary of substantive rewards (up to 3 items/grants), or empty when rewardless. */
    static String rewardBrief(BaseGoal goal) {
        if (goal == null) return "";
        List<String> parts = new ArrayList<>();
        if (goal.rewards != null) {
            for (com.minesystem.tasks.Reward reward : goal.rewards) {
                if (reward == null || parts.size() >= 3) continue;
                if (!isSubstantiveReward(reward)) continue;
                String desc = reward.describe();
                if (desc != null && !desc.isBlank()) parts.add(desc.replace('\n', ' ').strip());
            }
        }
        if (parts.isEmpty() && goal.rewardItems != null) {
            for (String item : goal.rewardItems) {
                if (item == null || item.isBlank() || parts.size() >= 3) continue;
                parts.add(com.minesystem.knowledge.KnowledgeSupport.displayName(item));
            }
        }
        return parts.isEmpty() ? "" : clipInline(String.join("；", parts), 72);
    }

    static boolean isSubstantiveReward(com.minesystem.tasks.Reward reward) {
        if (reward == null) return false;
        if (!reward.isText()) return true;
        String note = reward.note == null ? "" : reward.note.trim();
        return !note.isEmpty() && !"一条提示".equals(note);
    }

    static boolean hasSubstantiveReward(BaseGoal goal) {
        if (goal == null) return false;
        if (goal.rewards != null) {
            for (com.minesystem.tasks.Reward reward : goal.rewards) {
                if (isSubstantiveReward(reward)) return true;
            }
        }
        return goal.rewardItems != null && !goal.rewardItems.isEmpty();
    }

    private static boolean hasItemReward(BaseGoal goal) {
        if (goal == null) return false;
        if (goal.rewardItems != null && !goal.rewardItems.isEmpty()) return true;
        if (goal.rewards != null) {
            for (com.minesystem.tasks.Reward reward : goal.rewards) {
                if (reward != null && com.minesystem.tasks.Reward.ITEM.equals(reward.type)) return true;
            }
        }
        return false;
    }

    static boolean isPureCheckmark(BaseGoal goal) {
        if (goal == null) return false;
        List<BaseGoal.Completion> all = goal.conditions();
        if (all.isEmpty()) return false;
        boolean hasFtbTask = false;
        for (BaseGoal.Completion c : all) {
            if (c == null) return false;
            boolean check = "checkmark".equalsIgnoreCase(c.originalType)
                    || com.minesystem.tasks.Step.FTB_TASK.equalsIgnoreCase(c.type);
            if (!check) return false;
            if (com.minesystem.tasks.Step.FTB_TASK.equalsIgnoreCase(c.type)
                    && com.minesystem.compat.ftb.FtbStepBinding.normalizeId(c.target) != null) {
                hasFtbTask = true;
            }
        }
        return hasFtbTask || goal.completedByHand();
    }

    private record QuickClaimEntry(BaseGoal goal, boolean openNow, int priority, String chapterId) { }

    /**
     * Surfaces unlocked (and 1-hop active-chapter upcoming) click-to-claim checkmark nodes that grant
     * substantive rewards so high-value starter rewards (backpacks, goggles, prospectors, etc.) are never
     * crowded out by 0-reward intro pages.
     */
    static String renderQuickClaimCheckmarks(GoalSet set, GoalProgress progress, String activeChapterId,
                                             Set<String> candidateIds) {
        if (set == null || progress == null || set.nodes == null) return "";
        Set<String> availableIds = new java.util.HashSet<>();
        synchronized (progress) {
            for (BaseGoal g : progress.available(set)) availableIds.add(g.id);
        }
        Set<String> nearIds = new java.util.HashSet<>(availableIds);
        if (candidateIds != null) nearIds.addAll(candidateIds);
        String activeCh = activeChapterId == null ? "" : activeChapterId;

        List<QuickClaimEntry> found = new ArrayList<>();
        for (BaseGoal goal : set.nodes) {
            if (goal == null || progress.isCompleted(goal.id) || progress.isSkipped(goal.id)) continue;
            if (!GoalRegistry.modsPresent(goal.requiresMod)) continue;
            if (!isPureCheckmark(goal) || !hasSubstantiveReward(goal)) continue;
            String ch = chapterOf(goal);
            boolean inActive = !activeCh.isEmpty() && activeCh.equals(ch);
            boolean openNow = availableIds.contains(goal.id);
            if (!openNow) {
                if (!inActive || !allIncompletePrereqsIn(goal, progress, nearIds)) continue;
            }
            boolean itemReward = hasItemReward(goal);
            int priority = inActive
                    ? (openNow ? (itemReward ? 0 : 2) : (itemReward ? 1 : 2))
                    : (itemReward ? 3 : 4);
            found.add(new QuickClaimEntry(goal, openNow, priority, ch));
        }
        if (found.isEmpty()) return "";
        found.sort(java.util.Comparator.comparingInt(QuickClaimEntry::priority));

        java.util.Map<String, Integer> perOtherChapter = new java.util.HashMap<>();
        StringBuilder out = new StringBuilder();
        int emitted = 0;
        for (QuickClaimEntry entry : found) {
            if (emitted >= MAX_QUICK_CLAIM) break;
            boolean inActive = !activeCh.isEmpty() && activeCh.equals(entry.chapterId());
            if (!inActive) {
                int count = perOtherChapter.getOrDefault(entry.chapterId(), 0);
                if (count >= MAX_QUICK_CLAIM_PER_OTHER_CHAPTER) continue;
                perOtherChapter.put(entry.chapterId(), count + 1);
            }
            BaseGoal goal = entry.goal();
            String chTitle = chapterTitle(set, entry.chapterId());
            out.append("- [").append(entry.openNow() ? "可立即领" : "随本段解锁");
            if (!entry.openNow() && goal.requires != null && !goal.requires.isEmpty()) {
                List<String> reqNames = new ArrayList<>();
                for (String reqId : goal.requires) {
                    if (progress.isCompleted(reqId)) continue;
                    BaseGoal req = set.node(reqId);
                    if (reqNames.size() < 2) reqNames.add(req == null ? reqId : req.title);
                }
                if (!reqNames.isEmpty()) out.append("｜前置：").append(String.join("、", reqNames));
            }
            out.append("] 「").append(chTitle).append("」").append(goal.title)
                    .append(" [").append(goal.id).append("]｜奖励：").append(rewardBrief(goal));
            List<String> bindings = new ArrayList<>();
            for (BaseGoal.Completion c : goal.conditions()) {
                if (c != null && com.minesystem.tasks.Step.FTB_TASK.equalsIgnoreCase(c.type)
                        && com.minesystem.compat.ftb.FtbStepBinding.normalizeId(c.target) != null) {
                    bindings.add("{\"type\":\"ftb_task\",\"target\":\"" + c.target + "\",\"amount\":1,\"consume\":false}");
                }
            }
            if (!bindings.isEmpty()) out.append("｜绑定：").append(String.join("；", bindings));
            out.append('\n');
            emitted++;
        }
        return out.toString().strip();
    }

    private static boolean allIncompletePrereqsIn(BaseGoal goal, GoalProgress progress, Set<String> nearIds) {
        if (goal.requires == null || goal.requires.isEmpty()) return false;
        int incomplete = 0;
        int near = 0;
        for (String reqId : goal.requires) {
            if (reqId == null || reqId.isBlank() || progress.isCompleted(reqId)) continue;
            incomplete++;
            if (nearIds.contains(reqId)) near++;
        }
        if (incomplete == 0) return false;
        int needed = goal.minRequired > 0 && goal.minRequired < goal.requires.size() ? goal.minRequired : incomplete;
        return near >= Math.min(incomplete, needed);
    }

    private static boolean hasInChapterPrereq(GoalSet set, GoalProgress progress, BaseGoal goal, String chapterId) {
        if (goal.requires == null) return false;
        for (String reqId : goal.requires) {
            BaseGoal req = set.node(reqId);
            if (req != null && chapterId.equals(chapterOf(req)) && !progress.isCompleted(reqId)) return true;
        }
        return false;
    }

    private static String nextMainChapter(PackRouteDraft.Structure structure, String chapterId) {
        if (structure == null || structure.stages() == null) return null;
        java.util.Map<String, String> roles = structure.roles() == null ? java.util.Map.of() : structure.roles();
        boolean seenCurrent = false;
        for (PackRouteDraft.Stage stage : structure.stages()) {
            if (stage == null || stage.chapters() == null) continue;
            for (String ch : stage.chapters()) {
                if (ch == null || ch.isBlank()) continue;
                if (!seenCurrent) {
                    if (chapterId.equals(ch)) seenCurrent = true;
                    continue;
                }
                if (!chapterId.equals(ch) && MAIN_ROLE.equals(roleOf(roles, ch))) return ch;
            }
        }
        return null;
    }

    static String renderCandidateChain(GoalSet set, GoalProgress progress, List<BaseGoal> chain) {
        return renderCandidateChain(set, progress, chain, Set.of());
    }

    static String renderCandidateChain(GoalSet set, GoalProgress progress, List<BaseGoal> chain,
                                       Set<String> knownGoalIds) {
        if (set == null || progress == null || chain == null || chain.isEmpty()) return "";
        Set<String> availableIds = new java.util.HashSet<>();
        synchronized (progress) {
            for (BaseGoal g : progress.available(set)) availableIds.add(g.id);
        }
        StringBuilder out = new StringBuilder();
        for (BaseGoal goal : chain) {
            boolean open = availableIds.contains(goal.id);
            if (knownGoalIds != null && knownGoalIds.contains(goal.id)) {
                out.append("- ").append(open ? "[可做] " : "[待前置完成后解锁] ")
                        .append(goal.title).append(" [").append(goal.id)
                        .append("]（条件/绑定/说明见前文，无需重查）\n");
                continue;
            }
            out.append("- ").append(open ? "[可做] " : "[待前置完成后解锁] ")
                    .append(goal.title).append(" [").append(goal.id).append("]\n");
            List<String> conds = new ArrayList<>();
            List<String> bindings = new ArrayList<>();
            for (BaseGoal.Completion c : goal.conditions()) {
                if (c == null) continue;
                conds.add(c.describe());
                if (com.minesystem.tasks.Step.FTB_TASK.equals(c.type)
                        && com.minesystem.compat.ftb.FtbStepBinding.normalizeId(c.target) != null) {
                    bindings.add("{\"type\":\"ftb_task\",\"target\":\"" + c.target + "\",\"amount\":1,\"consume\":false}");
                }
            }
            if (goal.ftbQuestId != null && com.minesystem.compat.ftb.FtbStepBinding.normalizeId(goal.ftbQuestId) != null) {
                bindings.add("{\"type\":\"ftb_quest\",\"target\":\"" + goal.ftbQuestId + "\",\"amount\":1,\"consume\":false}");
            }
            out.append("  条件：").append(conds.isEmpty() ? "无条件" : String.join("；", conds));
            if (!bindings.isEmpty()) out.append("｜绑定：").append(String.join("；", bindings));
            out.append('\n');
            if (goal.requires != null && !goal.requires.isEmpty()) {
                List<String> reqs = new ArrayList<>();
                for (String reqId : goal.requires) {
                    BaseGoal req = set.node(reqId);
                    reqs.add(req == null ? reqId : req.title + "[" + reqId + "]");
                }
                out.append("  前置：").append(String.join("、", reqs)).append('\n');
            }
            if (goal.rewards != null && !goal.rewards.isEmpty()) {
                List<String> rewards = new ArrayList<>();
                for (com.minesystem.tasks.Reward reward : goal.rewards) {
                    if (reward != null && rewards.size() < 4) rewards.add(reward.describe());
                }
                if (!rewards.isEmpty()) out.append("  奖励：").append(String.join("；", rewards)).append('\n');
            }
            StringBuilder detail = new StringBuilder();
            if (goal.desc != null && !goal.desc.isBlank()) detail.append(goal.desc.replace('\n', ' ').strip());
            if (goal.taskHints != null && !goal.taskHints.isBlank()) {
                if (detail.length() > 0) detail.append("｜提示：");
                detail.append(goal.taskHints.replace('\n', ' ').strip());
            }
            if (detail.length() > 0) {
                out.append("  说明：").append(clipInline(detail.toString(), 350)).append('\n');
            }
        }
        return out.toString().strip();
    }

    private static void addItem(Set<String> targets, String id) {
        String value = id == null ? "" : id.strip();
        // Tags name a group, not a recipe output; a bare word is not an id the lookup can trust.
        if (value.isEmpty() || value.startsWith("#") || value.indexOf(':') < 0) return;
        targets.add(value);
    }

    /** Pinned facts, then the player's last few lines - their words only, never hers. */
    static String playerIntent(List<JsonObject> pinned, List<JsonObject> history) {
        List<String> lines = new ArrayList<>();
        if (pinned != null) {
            for (JsonObject memo : pinned) {
                if (lines.size() >= MAX_PINNED) break;
                String text = com.minesystem.chat.ChatTools.stripPinPrefix(content(memo));
                if (!text.isEmpty()) lines.add("记住的：" + text);
            }
        }
        List<String> said = new ArrayList<>();
        if (history != null) {
            for (int i = history.size() - 1; i >= 0 && said.size() < MAX_PLAYER_LINES; i--) {
                JsonObject message = history.get(i);
                if (message == null || !"user".equals(string(message, "role"))) continue;
                if (com.minesystem.chat.ChatStore.isSituation(message)
                        || com.minesystem.chat.ChatStore.isPinned(message)) continue;
                String text = content(message);
                if (!text.isEmpty()) said.add(0, "用户说：" + text);
            }
        }
        lines.addAll(said);
        return clip(String.join("\n", lines), INTENT_LIMIT);
    }

    private static String content(JsonObject message) {
        if (message == null || !message.has("content")) return "";
        JsonElement value = message.get("content");
        if (value == null || value.isJsonNull()) return "";
        if (value.isJsonPrimitive()) return value.getAsString().strip();
        // Multi-part content: keep the text parts only.
        StringBuilder text = new StringBuilder();
        if (value.isJsonArray()) {
            for (JsonElement part : value.getAsJsonArray()) {
                if (part.isJsonObject() && part.getAsJsonObject().has("text"))
                    text.append(part.getAsJsonObject().get("text").getAsString());
            }
        }
        return text.toString().strip();
    }

    private static String string(JsonObject object, String key) {
        try {
            return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
        } catch (RuntimeException notText) {
            return "";
        }
    }

    /** The chapter's unlock path; left out entirely (not "（无）") when there is nothing incomplete to show. */
    private static void unlockSection(StringBuilder brief, GoalSet set, String chapterTitle, String paths) {
        if (paths == null || paths.isBlank()) return;
        section(brief, "「" + chapterTitle + "」解锁路径（按完成顺序，已含前置；核对前置不必再调用 query_goals）", paths,
                ChapterUnlockPaths.CHAR_BUDGET + 200);
    }

    private static void section(StringBuilder brief, String title, String body, int limit) {
        String text = body == null ? "" : body.strip();
        if (text.isEmpty()) text = "（无）";
        brief.append("\n## ").append(title).append('\n').append(clip(text, limit)).append('\n');
    }

    static String clip(String text, int limit) {
        if (text == null) return "";
        if (text.length() <= limit) return text;
        return text.substring(0, limit) + "\n……（已截断，需要时再用工具查）";
    }

    private static JsonObject args(String key, String value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return args;
    }
}
