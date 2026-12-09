package com.minesystem.goals;

import com.minesystem.AisysMod;
import com.minesystem.agent.Tool;
import com.minesystem.knowledge.Receipt;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.state.CompanionState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;

/**
 * Tools for the roadmap. The agent reads goals and confirms manual ones; it never
 * creates or edits them, because the roadmap belongs to the player or the modpack.
 */
@OnlyIn(Dist.CLIENT)
public final class GoalTools {

    private GoalTools() {
    }

    /** Planning turns may inspect locked downstream nodes read-only to pre-plan next_goals and check rewards. */
    private static final ThreadLocal<Boolean> PLANNING_READ_ONLY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static String withPlanningReadOnly(java.util.function.Supplier<String> action) {
        boolean previous = Boolean.TRUE.equals(PLANNING_READ_ONLY.get());
        PLANNING_READ_ONLY.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            if (previous) PLANNING_READ_ONLY.set(Boolean.TRUE);
            else PLANNING_READ_ONLY.remove();
        }
    }

    static boolean isPlanningReadOnly() {
        return Boolean.TRUE.equals(PLANNING_READ_ONLY.get());
    }

    private static CompanionState state() {
        return AisysMod.companion() == null ? null : AisysMod.companion().state();
    }

    // ---- query_goals -------------------------------------------------------

    public static final class Query implements Tool {
        private static final int DEFAULT_PAGE_SIZE = 8;
        private static final int MAX_PAGE_SIZE = 20;

        @Override public String name() { return "query_goals"; }

        @Override public String description() {
            return "Query goals by goal_id (full details, conditions, rewards, hints) or filter/page by chapter, search, completion_type, item, information, state (default unlocked). "
                    + "The latest situation message only shows a brief overview. Locked goals cannot publish tasks; branch choices belong to the user.";
        }

        private static JsonObject property(String type, String description) {
            JsonObject property = new JsonObject();
            property.addProperty("type", type);
            property.addProperty("description", description);
            return property;
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            props.add("goal_id", property("string", "Exact goal id for full details."));
            props.add("search", property("string", "Text filter across goal and source info."));
            props.add("chapter", property("string", "Chapter id or name (fuzzy match)."));
            props.add("completion_type", property("string", "Source or local completion type."));
            props.add("item", property("string", "Item id/tag substring in requirements or rewards (ids only, not display names)."));
            props.add("information", property("string", "Text filter across full goal/task/reward metadata."));
            props.add("state", property("string", "unlocked, locked, completed or all (default unlocked)."));
            JsonObject offset = property("integer", "Zero-based offset (default 0).");
            offset.addProperty("minimum", 0);
            props.add("offset", offset);
            JsonObject limit = property("integer", "Page size (default 8, max 20).");
            limit.addProperty("minimum", 1);
            limit.addProperty("maximum", MAX_PAGE_SIZE);
            props.add("limit", limit);
            schema.add("properties", props);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            return execute(state(), args);
        }

        static String execute(CompanionState state, JsonObject args) {
            String invalid = invalidStringFields(args, java.util.List.of("goal_id", "search", "chapter",
                    "completion_type", "item", "information", "state"));
            if (invalid != null) return invalid;
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");
            GoalSet set = GoalRegistry.find(state.goals().goalSetId);
            if (set == null) return ReceiptText.t("minesystem.receipt.goal.noLine");
            String id = text(args, "goal_id");
            if (!id.isBlank()) return detail(state, set, state.goals(), id);
            return page(set, state.goals(), args);
        }

        private static String invalidStringFields(JsonObject args, List<String> fields) {
            if (args == null) return null;
            for (String field : fields) {
                if (args.has(field) && (!args.get(field).isJsonPrimitive()
                        || !args.get(field).getAsJsonPrimitive().isString()))
                    return ReceiptText.error("minesystem.receipt.error.notString", field);
            }
            return null;
        }

        private static String text(JsonObject args, String key) {
            if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
            try { return args.get(key).getAsString().trim(); }
            catch (RuntimeException ignored) { return ""; }
        }

        private static int number(JsonObject args, String key, int fallback) {
            if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
            try { return args.get(key).getAsInt(); }
            catch (RuntimeException ignored) { return -1; }
        }

        private static void append(StringBuilder text, String value) {
            if (value != null && !value.isBlank()) text.append(value).append(' ');
        }

        private static String normalizeItemText(String value) {
            return value.toLowerCase(java.util.Locale.ROOT).replaceAll("[#:/._-]+", " ")
                    .trim().replaceAll("\\s+", " ");
        }

        private static boolean containsIgnoreCase(String value, String needle) {
            if (value == null) return false;
            String lower = value.toLowerCase(java.util.Locale.ROOT);
            String normalizedNeedle = normalizeItemText(needle);
            return lower.contains(needle) || (!normalizedNeedle.isEmpty()
                    && normalizeItemText(value).contains(normalizedNeedle));
        }

        private static boolean matches(GoalSet set, BaseGoal goal, String needle) {
            StringBuilder text = new StringBuilder();
            append(text, goal.id);
            append(text, goal.ftbQuestId);
            append(text, goal.title);
            append(text, goal.desc);
            append(text, goal.information);
            append(text, goal.taskHints);
            append(text, goal.chapter);
            GoalSet.Chapter chapter = set.chapter(goal.chapter);
            if (chapter != null) {
                append(text, chapter.id);
                append(text, chapter.title);
                append(text, chapter.desc);
            }
            if (goal.requires != null) goal.requires.forEach(value -> append(text, value));
            if (goal.originalConditionTypes != null)
                goal.originalConditionTypes.forEach(value -> append(text, value));
            if (goal.conditions() != null) {
                for (BaseGoal.Completion condition : goal.conditions()) {
                    if (condition == null) continue;
                    append(text, condition.type);
                    append(text, condition.target);
                    append(text, condition.originalType);
                }
            }
            if (goal.requirementItems != null) goal.requirementItems.forEach(value -> append(text, value));
            if (goal.rewardItems != null) goal.rewardItems.forEach(value -> append(text, value));
            if (goal.rewards != null) {
                for (com.minesystem.tasks.Reward reward : goal.rewards) {
                    if (reward == null) continue;
                    append(text, reward.type);
                    if (!com.minesystem.tasks.Reward.COMMAND.equals(reward.type))
                        append(text, reward.target);
                    append(text, reward.note);
                }
            }
            return text.toString().toLowerCase(java.util.Locale.ROOT).contains(needle);
        }

        private static boolean matchesItem(BaseGoal goal, String needle) {
            if (goal.requirementItems != null
                    && goal.requirementItems.stream().anyMatch(value -> containsIgnoreCase(value, needle))) return true;
            if (goal.rewardItems != null
                    && goal.rewardItems.stream().anyMatch(value -> containsIgnoreCase(value, needle))) return true;
            // Legacy sets predate explicit item lists; only item-like conditions and item rewards qualify.
            for (BaseGoal.Completion condition : goal.conditions()) {
                if (condition != null && ("collect".equalsIgnoreCase(condition.type)
                        || "item".equalsIgnoreCase(condition.originalType))
                        && containsIgnoreCase(condition.target, needle)) return true;
            }
            if (goal.rewards != null) {
                for (com.minesystem.tasks.Reward reward : goal.rewards) {
                    if (reward != null && com.minesystem.tasks.Reward.ITEM.equals(reward.type)
                            && containsIgnoreCase(reward.target, needle)) return true;
                }
            }
            return false;
        }

        private static boolean hasType(BaseGoal goal, String type) {
            if (type.isBlank()) return true;
            return goal.originalConditionTypes.stream().anyMatch(t -> type.equalsIgnoreCase(t)
                    || type.equalsIgnoreCase(t.substring(t.indexOf(':') + 1)))
                    || goal.conditions().stream().anyMatch(c -> type.equalsIgnoreCase(c.type));
        }

        static String page(GoalSet set, GoalProgress progress, JsonObject args) {
            String invalid = invalidStringFields(args, java.util.List.of("search", "chapter",
                    "completion_type", "item", "information", "state"));
            if (invalid != null) return invalid;
            int offset = number(args, "offset", 0);
            int limit = number(args, "limit", DEFAULT_PAGE_SIZE);
            if (offset < 0 || limit < 1) return ReceiptText.error("minesystem.receipt.goal.error.paging");
            limit = Math.min(limit, MAX_PAGE_SIZE);
            String search = text(args, "search");
            if (search.length() > 120) return ReceiptText.error("minesystem.receipt.goal.error.tooLong", "search");
            String chapter = text(args, "chapter");
            if (chapter.length() > 120) return ReceiptText.error("minesystem.receipt.goal.error.tooLong", "chapter");
            String item = text(args, "item");
            if (item.length() > 120) return ReceiptText.error("minesystem.receipt.goal.error.tooLong", "item");
            String information = text(args, "information");
            if (information.length() > 120) return ReceiptText.error("minesystem.receipt.goal.error.tooLong", "information");
            List<BaseGoal> available = progress.available(set);
            String type = text(args, "completion_type");
            String filter = text(args, "state");
            if (filter.isBlank()) filter = "unlocked";
            if (!java.util.Set.of("unlocked", "locked", "completed", "all").contains(filter))
                return ReceiptText.error("minesystem.receipt.goal.error.state");
            List<BaseGoal> matches = new java.util.ArrayList<>();
            String needle = search.toLowerCase(java.util.Locale.ROOT);
            String chapterNeedle = chapter.toLowerCase(java.util.Locale.ROOT);
            String itemNeedle = item.toLowerCase(java.util.Locale.ROOT);
            String informationNeedle = information.toLowerCase(java.util.Locale.ROOT);
            for (BaseGoal goal : set.nodes) {
                boolean done = progress.isCompleted(goal.id);
                boolean open = available.contains(goal);
                boolean selected = "all".equals(filter) || "completed".equals(filter) && done
                        || "unlocked".equals(filter) && open
                        || "locked".equals(filter) && !open && !done
                        && (!(goal.ftbQuestId != null && !goal.ftbQuestId.isBlank())
                            || Boolean.FALSE.equals(progress.ftbUnlocked.get(goal.id)));
                if (selected && chapterMatches(set, goal, chapterNeedle)
                        && (needle.isEmpty() || matches(set, goal, needle))
                        && (informationNeedle.isEmpty() || matches(set, goal, informationNeedle))
                        && (itemNeedle.isEmpty() || matchesItem(goal, itemNeedle))
                        && hasType(goal, type)) matches.add(goal);
            }
            // Head, filters, rows, notes, the page line, then open branch choices. That goal_id gives
            // the full detail is in the description.
            Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.goal.head", set.title, progress.completionPercent(set),
                    available.size(), progress.completedCount(), matches.size()));
            List<String> filters = new java.util.ArrayList<>();
            if (!search.isEmpty()) filters.add(ReceiptText.t("minesystem.receipt.goal.filter.search", search));
            if (!chapter.isEmpty()) filters.add(ReceiptText.t("minesystem.receipt.goal.filter.chapter", chapter));
            if (!item.isEmpty()) filters.add(ReceiptText.t("minesystem.receipt.goal.filter.item", item));
            if (!information.isEmpty()) filters.add(ReceiptText.t("minesystem.receipt.goal.filter.information", information));
            if (!filters.isEmpty()) receipt.row(ReceiptText.t("minesystem.receipt.goal.filters", String.join(" · ", filters)));
            long unknown = set.nodes.stream().filter(g -> g.ftbQuestId != null && !g.ftbQuestId.isBlank()
                    && !progress.ftbUnlocked.containsKey(g.id)).count();
            if (unknown > 0) receipt.note(ReceiptText.t("minesystem.receipt.note", ReceiptText.t("minesystem.receipt.goal.note.unsynced", unknown)));
            int end = offset >= matches.size() ? matches.size()
                    : offset + Math.min(limit, matches.size() - offset);
            for (int i = offset; i < end; i++) {
                BaseGoal goal = matches.get(i);
                String title = goal.title;
                if (title.length() > 80) title = title.substring(0, 80) + "…";
                String row = ReceiptText.t("minesystem.receipt.goal.row", goal.id, title, chapterTitle(set, goal));
                if (!goal.originalConditionTypes.isEmpty()) row += " [" + String.join(", ", goal.originalConditionTypes) + "]";
                receipt.row(row);
            }
            if (offset >= matches.size() && !matches.isEmpty()) {
                receipt.next(ReceiptText.t("minesystem.receipt.page.past", offset, matches.size()));
            } else if (end < matches.size()) {
                receipt.next(ReceiptText.t("minesystem.receipt.page.next", offset + 1, end, matches.size(), end));
            }
            int open = 0;
            for (var entry : set.branchGroups().entrySet()) {
                if (!progress.isOpenChoice(set, entry.getKey())) continue;
                open++;
                if (open > 3) continue;
                List<BaseGoal> options = progress.branchOptions(set, entry.getKey());
                List<String> ids = new java.util.ArrayList<>();
                for (int i = 0; i < Math.min(4, options.size()); i++) ids.add(options.get(i).id);
                if (options.size() > 4) ids.add("…");
                receipt.after(ReceiptText.t("minesystem.receipt.goal.branch", entry.getKey(), String.join(" / ", ids)));
            }
            if (open > 3) receipt.after(ReceiptText.t("minesystem.receipt.goal.branch.more", open - 3));
            return receipt.build();
        }
        private static boolean chapterMatches(GoalSet set, BaseGoal goal, String needle) {
            if (needle == null || needle.isBlank()) return true;
            GoalSet.Chapter chapter = set.chapter(goal.chapter);
            String id = goal.chapter == null ? "" : goal.chapter.toLowerCase(java.util.Locale.ROOT);
            String title = chapter == null || chapter.title == null ? "" : chapter.title.toLowerCase(java.util.Locale.ROOT);
            return id.contains(needle) || title.contains(needle);
        }

        private static String chapterTitle(GoalSet set, BaseGoal goal) {
            GoalSet.Chapter chapter = set.chapter(goal.chapter);
            if (chapter != null && chapter.title != null && !chapter.title.isBlank()) return chapter.title;
            return goal.chapter == null || goal.chapter.isBlank() ? ReceiptText.t("minesystem.receipt.goal.noChapter") : goal.chapter;
        }


        static String detail(CompanionState state, GoalSet set, GoalProgress progress, String id) {
            return detail(state, set, progress, id, isPlanningReadOnly());
        }

        static String detail(CompanionState state, GoalSet set, GoalProgress progress, String id,
                             boolean allowLockedPlanningRead) {
            BaseGoal goal = set.node(id);
            if (goal == null) return ReceiptText.error("minesystem.receipt.goal.error.unknown", id);
            boolean unsyncedFtb = goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()
                    && !progress.ftbUnlocked.containsKey(id) && !progress.isCompleted(id);
            if (unsyncedFtb && !allowLockedPlanningRead)
                return ReceiptText.t("minesystem.receipt.goal.unsynced");
            boolean available = !unsyncedFtb && progress.available(set).stream().anyMatch(g -> g.id.equals(id));
            boolean lockedReadOnly = !available && !progress.isCompleted(id);
            if (lockedReadOnly && !allowLockedPlanningRead) {
                return ReceiptText.t("minesystem.receipt.goal.locked", id);
            }
            String stateLabel = progress.isCompleted(id)
                    ? ReceiptText.t("minesystem.receipt.goal.state.completed")
                    : lockedReadOnly
                            ? ReceiptText.t("minesystem.receipt.goal.state.lockedPlan")
                            : ReceiptText.t("minesystem.receipt.goal.state.unlocked");
            StringBuilder sb = new StringBuilder();
            sb.append(ReceiptText.t("minesystem.receipt.goal.detail.head", id, goal.title, stateLabel)).append('\n');
            if (lockedReadOnly && goal.requires != null && !goal.requires.isEmpty()) {
                List<String> reqs = new java.util.ArrayList<>();
                for (String reqId : goal.requires) {
                    BaseGoal req = set.node(reqId);
                    String name = req == null ? reqId : req.title + "[" + reqId + "]";
                    String mark = progress.isCompleted(reqId) ? "已完成" : "未完成";
                    reqs.add(name + "(" + mark + ")");
                }
                sb.append(ReceiptText.t("minesystem.receipt.goal.detail.requires"))
                        .append(String.join(ReceiptText.t("minesystem.receipt.sep"), reqs)).append('\n');
            }
            if (goal.desc != null && !goal.desc.isBlank()) sb.append(goal.desc).append('\n');
            sb.append(ReceiptText.t("minesystem.receipt.goal.detail.conditions"));
            List<String> conditions = new java.util.ArrayList<>();
            for (BaseGoal.Completion condition : goal.conditions()) conditions.add(condition.describe());
            sb.append(String.join(ReceiptText.t("minesystem.receipt.sep"), conditions)).append('\n');
            long required = goal.conditions().stream().filter(c -> c != null && !c.isManual()).count();
            if (required >= 2) sb.append(ReceiptText.t("minesystem.receipt.goal.detail.allRequired", required)).append('\n');
            String line = GoalTracker.progressLine(state, goal);
            if (!line.isBlank()) sb.append(ReceiptText.t("minesystem.receipt.goal.detail.progress")).append(line).append('\n');
            List<String> ftbTasks = goal.conditions().stream()
                    .filter(condition -> condition != null && com.minesystem.tasks.Step.FTB_TASK.equals(condition.type))
                    .map(condition -> condition.target)
                    .filter(target -> com.minesystem.compat.ftb.FtbStepBinding.normalizeId(target) != null)
                    .distinct().toList();
            if (!ftbTasks.isEmpty()) {
                sb.append(ReceiptText.t("minesystem.receipt.goal.ftbTaskBindings",
                        String.join(", ", ftbTasks))).append('\n');
                for (String taskId : ftbTasks)
                    sb.append("{\"type\":\"ftb_task\",\"target\":\"").append(taskId)
                            .append("\",\"amount\":1,\"consume\":false}\n");
            }
            String nativeQuestId = com.minesystem.compat.ftb.FtbStepBinding.normalizeId(goal.ftbQuestId) == null
                    ? null : goal.ftbQuestId;
            if (nativeQuestId != null) {
                String binding = "{\"type\":\"ftb_quest\",\"target\":\"" + nativeQuestId
                        + "\",\"amount\":1,\"consume\":false}";
                sb.append(ReceiptText.t("minesystem.receipt.goal.ftbQuestBinding", binding)).append('\n');
            }
            if (goal.rewards != null && !goal.rewards.isEmpty()) {
                sb.append(ReceiptText.t("minesystem.receipt.goal.detail.rewards"));
                List<String> prizes = new java.util.ArrayList<>();
                for (com.minesystem.tasks.Reward reward : goal.rewards) {
                    prizes.add(ReceiptText.t("minesystem.receipt.goal.reward", reward.id + " " + reward.describe(),
                            com.minesystem.client.ClientGoalMirror.rewardLabel(goal, reward,
                                    progress.isCompleted(goal.id), progress.isRewardClaimed(goal.id, reward.id))));
                }
                sb.append(String.join(ReceiptText.t("minesystem.receipt.sep"), prizes)).append('\n');
            }
            if (!goal.taskHints.isBlank()) sb.append(ReceiptText.t("minesystem.receipt.goal.detail.hints")).append(goal.taskHints).append('\n');
            return sb.toString().trim();
        }
    }

    // ---- confirm_goal ------------------------------------------------------

    public static final class Confirm implements Tool {
        @Override public String name() { return "confirm_goal"; }

        @Override public String description() {
            return "Confirm that a goal node the system cannot detect by itself has been "
                    + "achieved (only nodes whose completion type is 'manual'). Requires "
                    + "'goal_id'. Do not use this to skip work - only confirm what actually happened. "
                    + "A submitted confirmation still waits for the server and the goal's other conditions; "
                    + "FTB-backed goals are confirmed by FTB itself.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject id = new JsonObject();
            id.addProperty("type", "string");
            id.addProperty("description", "Goal node id, as listed by query_goals.");
            props.add("goal_id", id);
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("goal_id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            CompanionState state = state();
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");

            String id = args.has("goal_id") && !args.get("goal_id").isJsonNull()
                    ? args.get("goal_id").getAsString().trim() : "";
            if (id.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "goal_id");

            GoalSet set = GoalRegistry.get(state.goals().goalSetId);
            if (set == null) return ReceiptText.error("minesystem.receipt.goal.error.noLine");
            BaseGoal goal = set.node(id);
            if (goal == null) return ReceiptText.error("minesystem.receipt.goal.error.unknown", id);
            if (goal.conditions().stream().noneMatch(BaseGoal.Completion::isManual)) {
                return ReceiptText.error("minesystem.receipt.goal.error.automatic", id, goal.completion.describe());
            }
            if (state.goals().isCompleted(id)) return ReceiptText.t("minesystem.receipt.goal.alreadyDone");
            if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank())
                return ReceiptText.t("minesystem.receipt.goal.ftbConfirms");

            if (!GoalTracker.confirmManual(state, id)) {
                return ReceiptText.error("minesystem.receipt.goal.error.unavailable", id);
            }
            return state.goals().isCompleted(id) ? ReceiptText.t("minesystem.receipt.goal.confirmed", goal.title)
                    : ReceiptText.t("minesystem.receipt.goal.confirmSubmitted");
        }
    }

    // ---- claim_goal_reward -------------------------------------------------

    /**
     * Hands over the rewards of a finished goal node that are still waiting.
     *
     * <p>A reward needs permission to run the give/xp commands, which the player may not have
     * had at the moment the node completed. The debt survives that, and this is how it is
     * settled - either when permission arrives or when the player asks why nothing came.
     */
    public static final class ClaimReward implements Tool {
        @Override public String name() { return "claim_goal_reward"; }

        @Override public String description() {
            return "Request outstanding rewards for a completed goal. Without FTB the server pays them; "
                    + "with FTB only report where and whether the player can claim. Never claim FTB rewards automatically. Requires goal_id.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = new JsonObject();
            schema.addProperty("type", "object");
            JsonObject props = new JsonObject();
            JsonObject id = new JsonObject();
            id.addProperty("type", "string");
            id.addProperty("description", "Goal node id, as listed by query_goals.");
            props.add("goal_id", id);
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("goal_id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            CompanionState state = state();
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");

            String id = args.has("goal_id") && !args.get("goal_id").isJsonNull()
                    ? args.get("goal_id").getAsString().trim() : "";
            if (id.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "goal_id");

            GoalSet set = GoalRegistry.get(state.goals().goalSetId);
            BaseGoal goal = set == null ? null : set.node(id);
            if (goal == null) return ReceiptText.error("minesystem.receipt.goal.error.unknown", id);
            if (com.minesystem.client.ClientGoalMirror.externalRewards(goal)) {
                com.minesystem.client.ClientGoalMirror.send(set.id, goal.id, "sync", "", 0);
                return goal.rewards.stream().map(r -> ReceiptText.t("minesystem.receipt.recipe.way", r.describe(),
                        com.minesystem.client.ClientGoalMirror.rewardLabel(goal, r, false, false)))
                        .collect(java.util.stream.Collectors.joining("\n"));
            }
            if (!state.goals().isCompleted(id)) return ReceiptText.error("minesystem.receipt.goal.error.notDone", id);

            var outcomes = GoalTracker.claimPendingRewards(state, id);
            if (outcomes.isEmpty()) return ReceiptText.t("minesystem.receipt.goal.noRewards", goal.title);
            StringBuilder sb = new StringBuilder();
            for (var entry : outcomes.entrySet()) {
                com.minesystem.tasks.Reward reward = null;
                for (com.minesystem.tasks.Reward candidate : goal.rewards) {
                    if (candidate.id.equals(entry.getKey())) reward = candidate;
                }
                sb.append("- ").append(reward == null ? entry.getKey() : reward.describe())
                        .append(" -> ")
                        .append(com.minesystem.tasks.RewardGrant.explain(entry.getValue()))
                        .append('\n');
            }
            return sb.toString().trim();
        }
    }
}
