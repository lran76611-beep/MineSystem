package com.minesystem.goals;

import com.minesystem.AisysMod;
import com.minesystem.agent.Tool;
import com.google.gson.JsonObject;

/** A reusable execution workflow whose selected-goal route is not completion evidence. */
public final class GoalGuidanceSkill implements Tool {
    public static final String WORKFLOW = "目标引导技能：\n"
            + "1. 先用 pack_route read 查看独立的整合包路线及 analysis_running。没有当前路线时先查询是否正在进行发展路线分析：正在整理则告诉玩家可以先做别的并结束本轮；未运行且未暂停则 begin 一次启动独立临时会话，然后结束本轮，不轮询、不在主对话 inspect/save。独立会话检查所有章节和目标的 inspect 页面并保存完整摘要后，系统另开一次主对话读取结果、选目标并发起首个任务。实时 find_recipes 是配方的最终依据；百科只作背景，查询覆盖不足不等于没有配方。玩家拒绝或暂缓时用 pack_route pause，不再催促；仅在玩家请求时 resume、edit 或 delete。\n"
            + "2. 已保存路线后，只有没有当前目标时才可从路线中选择一个已解锁且未完成的初始目标；保留已有或玩家明确选择的目标，不自动锁定分支。若玩家明确要求规划某个目标，可用 goal_guidance save 保存该目标执行计划；自动路线分析不得用它代替 pack_route save。\n"
            + "3. 用 query_goals 读取选定目标的完整条件、前置与解锁状态；FTB checkmark 动作必须使用详情给出的精确 ftb_task 原始 ID，整项 FTB 任务可绑定 ftb_quest；不要把 FTB 原生动作写成 custom/manual。结合背包和配方分析资源、依赖、顺序、风险和待核实问题；未知内容先查证。\n"
            + "4. 查询已有任务避免重复，再用 create_quest 将路线拆成少量可验证步骤；关联目标，发布后以服务端确认成功为准。发现无效任务时先 query_quests 确认并取得 task_token；仅对本人创建且未完成的自定义任务调用 abandon_quest，等待权威快照确认已放弃，再调用 delete_quest。若仍有任何任务（包括已放弃任务）以前置引用它，先逐个放弃并删除依赖叶子；等待权威快照确认原任务消失后，用新 ID 创建替代任务。\n"
            + "5. 随进展更新摘要。任务与目标独立，删除或完成任务都不是目标完成证据；不改写目标进度。FTB 实际完成状态由服务器读取，且独立于奖励是否可领取；FTB 奖励仍由 FTB 领取。\n"
            + "6. 用户要求安排新任务、反馈后台规划未出新任务，或要放弃、跳过、换掉当前追踪任务时：若当前无进行中引导任务，直接调用 pack_route(action=plan) 重新拉起后台规划并告知稍候；若需换掉当前追踪任务，先 query_quests → abandon_quest 放弃该任务（放弃当前引导任务会同时释放其目标并记为用户已跳过）→ 再调 pack_route(action=plan) 重新拉起后台规划（仅当用户明确指定具体目标与做法时才在主对话手建）。";

    @Override public String name() { return "goal_guidance"; }
    @Override public String description() {
        return "Load the standard goal-execution workflow after pack_route analysis. action=read returns the workflow; "
                + "action=save requires an explicitly selected goal_id and route_summary, before creating guiding tasks.";
    }
    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject(); schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        for (String key : new String[]{"action", "goal_id", "route_summary"}) {
            JsonObject field = new JsonObject(); field.addProperty("type", "string"); props.add(key, field);
        }
        schema.add("properties", props); return schema;
    }
    @Override public String execute(JsonObject args) {
        String action = text(args, "action");
        if (action.isBlank() || "read".equals(action)) return WORKFLOW;
        if (!"save".equals(action)) return "Error: action must be read or save.";
        var context = AisysMod.companion();
        if (context == null || context.state() == null) return "Error: companion state unavailable.";
        return save(context.state(), args);
    }

    static String save(com.minesystem.state.CompanionState state, JsonObject args) {
        var progress = state.goals();
        if (progress == null) return "Error: goal progress unavailable.";
        var set = GoalRegistry.find(progress.goalSetId);
        String id = text(args, "goal_id"), summary = text(args, "route_summary");
        String quickClaimNote = text(args, "quick_claim_note");
        if (set == null || set.node(id) == null) return "Error: unknown goal.";
        if (!progress.available(set).contains(set.node(id)) && !progress.isCompleted(id))
            return "目标尚未解锁，先分析并完成前置目标。";
        if (summary.isBlank() || summary.length() > 3000) return "Error: route_summary must contain 1-3000 characters.";
        if (quickClaimNote.length() > 240) return "Error: quick_claim_note must be at most 240 characters.";
        if (state.isReadOnly()) return "Error: this state is read-only; route was not saved.";

        java.util.List<GoalProgress.PlannedSegment> nextQueue = new java.util.ArrayList<>();
        java.util.List<String> queuedIds = new java.util.ArrayList<>();
        if (args != null && args.has("next_goals") && !args.get("next_goals").isJsonNull()) {
            if (!args.get("next_goals").isJsonArray()) {
                return "Error: next_goals must be an array.";
            }
            com.google.gson.JsonArray arr = args.getAsJsonArray("next_goals");
            if (arr.size() > GoalProgress.MAX_PLANNED_QUEUE) {
                return "Error: next_goals supports at most " + GoalProgress.MAX_PLANNED_QUEUE + " entries.";
            }
            java.util.Set<String> seenIds = new java.util.LinkedHashSet<>();
            for (int i = 0; i < arr.size(); i++) {
                var el = arr.get(i);
                if (el == null || !el.isJsonObject()) {
                    return "Error: next_goals[" + i + "] must be an object.";
                }
                JsonObject item = el.getAsJsonObject();
                String nextId = text(item, "goal_id");
                BaseGoal nextGoal = nextId.isEmpty() ? null : set.node(nextId);
                if (nextGoal == null) {
                    return "Error: next_goals[" + i + "] has unknown goal_id '" + nextId + "'.";
                }
                if (nextId.equals(id) || !seenIds.add(nextId)) {
                    return "Error: next_goals[" + i + "] duplicates goal_id '" + nextId + "'.";
                }
                if (progress.isCompleted(nextId)) {
                    return "Error: next_goals[" + i + "] goal '" + nextId + "' is already completed.";
                }
                if (progress.isSkipped(nextId)) {
                    return "Error: next_goals[" + i + "] goal '" + nextId + "' was skipped by user.";
                }
                if (!GoalRegistry.modsPresent(nextGoal.requiresMod)) {
                    return "Error: next_goals[" + i + "] goal '" + nextId + "' requires unavailable mod.";
                }
                String nextSummary = text(item, "route_summary");
                if (nextSummary.isBlank() || nextSummary.length() > 3000) {
                    return "Error: next_goals[" + i + "] route_summary must contain 1-3000 characters.";
                }
                String questTitle = text(item, "title");
                if (questTitle.isBlank()) {
                    return "Error: next_goals[" + i + "] title is required.";
                }
                JsonObject synthetic = new JsonObject();
                if (item.has("reward")) synthetic.add("reward", item.get("reward"));
                if (item.has("rewards")) synthetic.add("rewards", item.get("rewards"));
                if (item.has("steps")) synthetic.add("steps", item.get("steps"));
                String policyErr = PackPlanningController.initialTaskPolicyError(synthetic);
                if (policyErr != null) {
                    return "Error: next_goals[" + i + "] " + policyErr;
                }
                java.util.List<GoalProgress.PlannedStep> steps = new java.util.ArrayList<>();
                for (var stepEl : item.getAsJsonArray("steps")) {
                    JsonObject stepObj = stepEl.getAsJsonObject();
                    String rawType = text(stepObj, "type");
                    String storedType = com.minesystem.tasks.Step.storedType(rawType);
                    String target = text(stepObj, "target");
                    int amount = 1;
                    if (stepObj.has("amount") && stepObj.get("amount").isJsonPrimitive()) {
                        try { amount = Math.max(1, stepObj.get("amount").getAsInt()); }
                        catch (RuntimeException ignored) { amount = 1; }
                    }
                    boolean consume = stepObj.has("consume") && stepObj.get("consume").isJsonPrimitive()
                            && stepObj.get("consume").getAsBoolean();
                    String desc = text(stepObj, "desc");
                    steps.add(new GoalProgress.PlannedStep(storedType, target, amount, consume, desc));
                }
                boolean track = !item.has("track") || !item.get("track").isJsonPrimitive()
                        || item.get("track").getAsBoolean();
                java.util.List<String> segCardIds = new java.util.ArrayList<>();
                if (item.has("card_ids") && item.get("card_ids").isJsonArray()) {
                    java.util.LinkedHashSet<String> clean = new java.util.LinkedHashSet<>();
                    for (var cardEl : item.getAsJsonArray("card_ids")) {
                        if (cardEl != null && cardEl.isJsonPrimitive() && cardEl.getAsJsonPrimitive().isString()) {
                            String cid = cardEl.getAsString().strip();
                            if (!cid.isEmpty() && cid.length() <= 64) clean.add(cid);
                        }
                        if (clean.size() >= 6) break;
                    }
                    segCardIds.addAll(clean);
                }
                nextQueue.add(new GoalProgress.PlannedSegment(
                        nextId, nextSummary, questTitle, text(item, "desc"), text(item, "reward_tier"),
                        track, steps, segCardIds));
                queuedIds.add(nextId);
            }
            String orderErr = invertedOrderError(set, nextQueue);
            if (orderErr != null) return orderErr;
        }

        synchronized (progress) {
            String previousId = progress.routeGoalId, previousSummary = progress.routeSummary,
                    previousRecipes = progress.routeRecipes;
            java.util.List<String> previousCards = progress.routeCardIdsSnapshot();
            boolean wasSkipped = progress.skippedGoals.remove(id);
            java.util.List<GoalProgress.PlannedSegment> previousQueue = progress.plannedQueueSnapshot();
            progress.routeGoalId = id;
            progress.routeSummary = summary;
            if (!id.equals(previousId)) {
                progress.routeRecipes = "";
                progress.setRouteCardIds(java.util.List.of());
            }
            progress.replacePlannedQueue(nextQueue);
            if (!state.saveWorld()) {
                progress.routeGoalId = previousId;
                progress.routeSummary = previousSummary;
                progress.routeRecipes = previousRecipes;
                progress.setRouteCardIds(previousCards);
                if (wasSkipped) progress.skippedGoals.add(id);
                progress.replacePlannedQueue(previousQueue);
                return "Error: selected-goal route could not be saved; previous route was restored.";
            }
        }
        return "路线摘要已保存。请检查已有任务，再按路线发布可验证的小步骤；不要重复发布。"
                + (queuedIds.isEmpty() ? "" : "\nqueued_goals=" + String.join(",", queuedIds));
    }

    /** Context-free entry for abandon_quest: resolves the live companion state. */
    public static boolean releaseForAbandoned(com.minesystem.tasks.Quest quest) {
        var context = AisysMod.companion();
        return context != null && releaseForAbandoned(context.state(), quest);
    }

    /**
     * The user dropped the planning guidance task (source "ai", goal = the current selection): release that goal
     * and remember it as skipped, so automatic planning can choose another one. Any other task releases nothing.
     */
    static boolean releaseForAbandoned(com.minesystem.state.CompanionState state, com.minesystem.tasks.Quest quest) {
        if (state == null || quest == null || state.isReadOnly()) return false;
        var progress = state.goals();
        if (progress == null || !"ai".equals(quest.source) || quest.goalId == null || quest.goalId.isBlank()) return false;
        synchronized (progress) {
            if (quest.goalSetId != null && !quest.goalSetId.isBlank() && !quest.goalSetId.equals(progress.goalSetId)) return false;
            String previousId = progress.routeGoalId, previousSummary = progress.routeSummary,
                    previousRecipes = progress.routeRecipes;
            java.util.List<String> previousCards = progress.routeCardIdsSnapshot();
            java.util.List<GoalProgress.PlannedSegment> previousQueue = progress.plannedQueueSnapshot();
            if (!progress.releaseCurrentGoal(quest.goalId)) return false;
            if (!state.saveWorld()) {
                progress.routeGoalId = previousId;
                progress.routeSummary = previousSummary;
                progress.routeRecipes = previousRecipes;
                progress.setRouteCardIds(previousCards);
                progress.skippedGoals.remove(quest.goalId);
                progress.replacePlannedQueue(previousQueue);
                return false;
            }
            return true;
        }
    }

    /** Cap on per-turn routeSummary excerpt in ordinary chat so long legacy plans do not bloat casual turns. */
    static final int CHAT_ROUTE_SUMMARY_CAP = 700;
    /** Cap on carried verified recipe notes for the active goal segment. */
    static final int CHAT_ROUTE_RECIPES_CAP = 700;

    /** Goal execution context for ordinary chat/planning; keeps blank and long plans compact. */
    public static String context(GoalProgress progress) {
        if (progress == null) return "";
        synchronized (progress) {
            if (progress.routeSummary == null || progress.routeSummary.isBlank()) {
                return "\n当前目标执行计划：尚未保存（推进目标时可用 goal_guidance 规划）。";
            }
            String summary = progress.routeSummary.strip();
            if (summary.length() > CHAT_ROUTE_SUMMARY_CAP) {
                summary = summary.substring(0, CHAT_ROUTE_SUMMARY_CAP).strip() + "…";
            }
            return "\n当前目标执行计划：\n" + progress.routeGoalId
                    + (progress.isCompleted(progress.routeGoalId) ? "（已完成）" : "（进行中）")
                    + "\n" + summary;
        }
    }

    /** Verified modpack recipe notes carried from automatic planning into the main chat thread. */
    public static String verifiedRecipesContext(GoalProgress progress) {
        if (progress == null) return "";
        synchronized (progress) {
            if (progress.routeGoalId == null || progress.routeGoalId.isBlank()
                    || progress.routeRecipes == null || progress.routeRecipes.isBlank()) {
                return "";
            }
            String recipes = progress.routeRecipes.strip();
            if (recipes.length() > CHAT_ROUTE_RECIPES_CAP) {
                recipes = recipes.substring(0, CHAT_ROUTE_RECIPES_CAP).strip() + "…";
            }
            return "\n当前目标已核实配方（本包实机数据；未列出的物品勿按原版默认猜，需先调 find_recipes）：\n" + recipes;
        }
    }

    /** Current public pack-route status plus the separate selected-goal execution plan. */
    public static String context(com.minesystem.state.CompanionState state, GoalSet set) {
        if (state == null) return "";
        return PackRouteTool.context(state, set) + context(state.goals());
    }

    private static String text(JsonObject args, String key) {
        return args != null && args.has(key) && args.get(key).isJsonPrimitive()
                ? args.get(key).getAsString().trim() : "";
    }

    /** Rejects next_goals lists where an earlier queued node transitively depends on a later queued node. */
    static String invertedOrderError(GoalSet set, java.util.List<GoalProgress.PlannedSegment> queue) {
        if (set == null || queue == null || queue.size() < 2) return null;
        for (int i = 0; i < queue.size(); i++) {
            String earlierId = queue.get(i).goalId;
            for (int j = i + 1; j < queue.size(); j++) {
                String laterId = queue.get(j).goalId;
                if (dependsOn(set, earlierId, laterId)) {
                    BaseGoal earlier = set.node(earlierId);
                    BaseGoal later = set.node(laterId);
                    String earlierTitle = earlier != null && earlier.title != null && !earlier.title.isBlank()
                            ? earlier.title : earlierId;
                    String laterTitle = later != null && later.title != null && !later.title.isBlank()
                            ? later.title : laterId;
                    return "Error: next_goals 顺序倒挂：next_goals[" + i + "]「" + earlierTitle
                            + "」依赖后面的 next_goals[" + j + "]「" + laterTitle + "」，请把前置目标排在前面。";
                }
            }
        }
        return null;
    }

    private static boolean dependsOn(GoalSet set, String goalId, String targetAncestorId) {
        if (set == null || goalId == null || targetAncestorId == null || goalId.equals(targetAncestorId)) return false;
        java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();
        java.util.Set<String> visited = new java.util.HashSet<>();
        stack.push(goalId);
        visited.add(goalId);
        while (!stack.isEmpty()) {
            BaseGoal node = set.node(stack.pop());
            if (node == null || node.requires == null) continue;
            for (String req : node.requires) {
                if (req == null || req.isBlank()) continue;
                if (req.equals(targetAncestorId)) return true;
                if (visited.add(req)) stack.push(req);
            }
        }
        return false;
    }
}
