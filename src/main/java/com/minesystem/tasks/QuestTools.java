package com.minesystem.tasks;

import com.minesystem.agent.Tool;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.chat.Notices;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Set;

/**
 * Agent tools for quest management. Registered client-side only (they read the
 * player inventory and a client-scoped store).
 *
 * <p>Schema note: no minLength/maxLength/minItems/maxItems — ARK rejects those.
 */
@OnlyIn(Dist.CLIENT)
public final class QuestTools {
    private static final Map<QuestStore, Long> STORE_SCOPES = new WeakHashMap<>();
    private static final AtomicLong NEXT_STORE_SCOPE = new AtomicLong(1L);

    /**
     * Step kinds a model-written quest may name. {@code craft} and {@code smelt} are deliberately
     * absent: they count gameplay events, so they stay at zero for items the player already owns,
     * and a model that writes one is stored as {@link Step#COLLECT} instead (see
     * {@link Step#storedType}).
     */
    private static final Set<String> STEP_TYPES = Set.of(
            Step.COLLECT, Step.VISIT, Step.KILL, Step.PLACE,
            Step.ADVANCEMENT, Step.CUSTOM, Step.FTB_TASK, Step.FTB_QUEST);

    private QuestTools() {
    }

    /** Registers the complete quest tool group on the client and in fixture tests. */
    public static void registerTools(com.minesystem.agent.ToolRegistry registry) {
        registry.register(new CreateQuest());
        registry.register(new QueryQuests());
        registry.register(new UpdateQuest());
        registry.register(new CompleteStep());
        registry.register(new ClaimRewards());
        registry.register(new AbandonQuest());
        registry.register(new DeleteQuest());
        registry.register(new TrackQuest());
    }
    /** Opaque reference ties a query result to both its store instance and task version. */
    static String taskReference(QuestStore store, Quest quest) {
        if (store == null || quest == null) return "";
        long token = store.taskToken(quest);
        return token <= 0L ? "" : storeScope(store) + ":" + token;
    }

    /** Pure guard used immediately before sending lifecycle mutations. */
    static boolean matchesTaskReference(QuestStore currentStore, String id, String reference) {
        if (currentStore == null || id == null || id.isBlank() || reference == null) return false;
        String[] parts = reference.split(":", -1);
        if (parts.length != 2) return false;
        try {
            long scope = Long.parseLong(parts[0]);
            long token = Long.parseLong(parts[1]);
            return scope > 0L && token > 0L && scope == storeScope(currentStore)
                    && currentStore.matchesTask(id, token);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static synchronized long storeScope(QuestStore store) {
        return STORE_SCOPES.computeIfAbsent(store, ignored -> NEXT_STORE_SCOPE.getAndIncrement());
    }

    static String customTaskRefusal(Quest quest) {
        if (quest == null || quest.id == null || quest.id.isBlank()) return ReceiptText.t("minesystem.receipt.quest.refuse.missing");
        if (com.minesystem.tasks.QuestLine.isFromLine(quest)
                || !"ai".equals(quest.source) || hasSourceProvenance(quest))
            return ReceiptText.t("minesystem.receipt.quest.refuse.notOwn");
        if (quest.doneAt > 0L || Quest.DONE.equals(quest.status())) return ReceiptText.t("minesystem.receipt.quest.refuse.done");
        return null;
    }

    static String deleteTaskRefusal(Quest quest, boolean authoritativeSnapshot) {
        String refusal = customTaskRefusal(quest);
        if (refusal != null) return refusal;
        if (!authoritativeSnapshot) return ReceiptText.t("minesystem.receipt.quest.refuse.noSnapshot");
        if (!quest.isAbandoned()) return ReceiptText.t("minesystem.receipt.quest.refuse.notAbandoned");
        return null;
    }

    private static boolean hasSourceProvenance(Quest quest) {
        if (quest.steps != null) {
            for (Step step : quest.steps)
                if (step != null && step.sourceId != null && !step.sourceId.isBlank()) return true;
        }
        if (quest.rewards != null) {
            for (Reward reward : quest.rewards)
                if (reward != null && reward.sourceId != null && !reward.sourceId.isBlank()) return true;
        }
        return false;
    }


    /**
     * Renders a quest for the model; the wording lives on the model so it can be
     * tested without a Minecraft classpath.
     */
    private static String format(Quest quest, QuestStore store) {
        return quest.toText(store == null ? null : store::progressOf);
    }

    // ---- create_quest -----------------------------------------------------

    /**
     * Turns the model's ordered step specs into stored steps, or says why they cannot be kept.
     *
     * <p>A kind is normalised before it is stored: a model that writes {@code craft} or
     * {@code smelt} gets a {@link Step#COLLECT} step with the same target, amount and description
     * (see {@link Step#storedType}) instead of a counter that never moves for items the player
     * already owns. That is a conversion, not a refusal - the step the model asked for is kept, and
     * only its check becomes the one the quest book itself uses.
     *
     * @return null when every step was added, or the refusal to hand back to the model
     */
    static String addModelSteps(Quest quest, JsonArray steps) {
        if (quest == null || steps == null) return null;
        int index = 0;
        for (JsonElement element : steps) {
            if (!element.isJsonObject()) continue;
            JsonObject spec = element.getAsJsonObject();
            index++;
            String type = Step.storedType(str(spec, "type"));
            if (type.isEmpty()) type = Step.CUSTOM;
            if (!STEP_TYPES.contains(type)) {
                return ReceiptText.error("minesystem.receipt.quest.error.stepType", type, STEP_TYPES);
            }
            boolean ftbBinding = Step.FTB_TASK.equals(type) || Step.FTB_QUEST.equals(type);
            int amount = intArg(spec, "amount", 1);
            if (ftbBinding && (amount != 1 || !validExplicitFtbFields(spec)))
                return ReceiptText.error("minesystem.receipt.quest.error.ftbBinding");
            String target = ftbBinding ? rawString(spec, "target") : str(spec, "target");
            if (!ftbBinding && com.minesystem.conditions.Targets.containsFilterPlaceholder(target)) {
                return ReceiptText.error("minesystem.receipt.quest.error.filterTarget", target);
            }
            Step step = new Step("s" + index, type, target, amount, str(spec, "desc"));
            step.consume = boolArg(spec, "consume", false);
            quest.steps.add(step);
        }
        return null;
    }

    public static final class CreateQuest implements Tool {
        @Override public String name() { return "create_quest"; }

        @Override public String description() {
            return "只把当前已解锁的目标写成简短、可执行的任务。任务说明和每个步骤描述都保持一行；长篇解释请使用 make_card。"
                    + "需要 goal_id（从 query_goals 查看）、标题和步骤。FTB 原生 checkmark 动作必须用 query_goals 提供的精确 ftb_task 绑定，"
                    + "整项 FTB 任务可用 ftb_quest 绑定；不要把两者写成 custom 文本。绑定由服务端核验，奖励领取与完成状态独立。"
                    + "普通检测步骤须填写具体带命名空间的目标；consume 会在步骤完成时取走物品。";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("goal_id", string("Id of the unlocked goal node this quest serves."));
            props.add("title", string("简短、可执行的任务标题。"));
            props.add("desc", string("可选的一行任务说明；长篇解释请使用 make_card。"));
            props.add("reward", string("Optional free-text reward line."));
            boolean itemRewards = com.minesystem.client.ClientShop.allowItemRewards();
            props.add("rewards", string(itemRewards
                    ? "Optional rewards handed over on completion, as comma-separated entries: "
                    + "'item minecraft:iron_ingot 16', 'xp 30', 'text 一段话'. A text reward is just something to read."
                    : "Optional text rewards only, as comma-separated entries like 'text 一段话'. Items and xp "
                    + "are priced by this pack's shop: give points with reward_tier instead."));
            String tiers = tierGuide();
            if (!tiers.isEmpty()) {
                JsonObject tier = string("按任务规模给系统积分，玩家用积分在商店兑换。只能选下面的档位，按整合包作者的说明判断：\n"
                        + tiers);
                JsonArray ids = new JsonArray();
                for (var element : com.minesystem.client.ClientShop.tiers())
                    ids.add(com.minesystem.client.ClientShop.str(element.getAsJsonObject(), "id"));
                tier.add("enum", ids);
                props.add("reward_tier", tier);
            }
            props.add("requires", string("Optional comma-separated quest ids that must be "
                    + "finished before this one starts."));
            JsonObject cardIds = new JsonObject();
            cardIds.addProperty("type", "array");
            cardIds.addProperty("description", "Optional linked knowledge card ids (from find_cards / make_card / show_card) to attach as 1-click chips on this task card.");
            cardIds.add("items", string("Knowledge card id, e.g. card-xxxx."));
            props.add("card_ids", cardIds);
            props.add("track", bool("Optional: set true to immediately track this newly created quest (unless task tracking is paused), avoiding a separate track_quest round."));
            JsonObject step = object();
            JsonObject stepProps = new JsonObject();
            stepProps.add("type", string("One of: collect, kill, place, visit, advancement, custom, ftb_task, ftb_quest. 需要合成或熔炼得到的物品也写成 collect（系统只看背包里有没有）。"));
            stepProps.add("target", string("填写精确目标：支持带命名空间的物品/实体/方块 ID、物品标签（如 #minecraft:logs）、以及竖线分隔的多选一（如 gtceu:lv_mixer|ctnhcore:mechanical_mixer）；禁止填写 itemfilters:* 或 ftbfiltersystem:* 等虚拟过滤物品。ftb_task 必须使用 query_goals 中原始 checkmark task id；ftb_quest 必须使用目标详情里的原始 FTB quest id。两种 FTB 类型 amount 必须为 1 且 consume 必须为 false。custom 仅表示手动文本，不会因关联目标而自动完成。"));
            stepProps.add("amount", integer("Required count (default 1); FTB bindings require exactly 1."));
            stepProps.add("consume", bool("Take the items when this step finishes (default false); FTB bindings require false."));
            stepProps.add("desc", string("可选的一行简洁动作描述；解释性段落请放在 make_card 中。"));
            step.add("properties", stepProps);
            JsonArray stepRequired = new JsonArray();
            stepRequired.add("type");
            step.add("required", stepRequired);
            JsonObject steps = new JsonObject();
            steps.addProperty("type", "array");
            steps.addProperty("description", "Ordered quest steps.");
            steps.add("items", step);
            props.add("steps", steps);
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("goal_id");
            required.add("title");
            required.add("steps");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String title = str(args, "title");
            if (title.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "title");

            // The roadmap is authoritative: a quest must serve an unlocked node.
            String goalId = str(args, "goal_id");
            if (goalId.isEmpty()) {
                return ReceiptText.error("minesystem.receipt.error.required", "goal_id");
            }
            com.minesystem.state.CompanionState state = com.minesystem.AisysMod.companion() == null
                    ? null : com.minesystem.AisysMod.companion().state();
            if (state == null) return ReceiptText.error("minesystem.receipt.affinity.error.state");
            if (!com.minesystem.goals.GoalTracker.isAvailable(state, goalId)) {
                return ReceiptText.error("minesystem.receipt.quest.error.goalLocked", goalId,
                        com.minesystem.goals.GoalTracker.availableIds(state));
            }

            Quest quest = new Quest(nextId(), title, str(args, "desc"), "ai", str(args, "reward"));
            quest.goalId = goalId;
            quest.cardIds = parseCardIds(args);
            var goalSet = com.minesystem.goals.GoalRegistry.find(state.goals().goalSetId);
            if (goalSet == null) return ReceiptText.error("minesystem.receipt.goal.error.noLine");
            quest.goalSetId = goalSet.id;
            // Rewards are written as one comma-separated string rather than a nested array:
            // a model gets the shape right far more often, and a malformed entry costs only
            // that entry.
            String rewards = str(args, "rewards");
            if (!rewards.isEmpty()) {
                int index = 0;
                boolean itemRewards = com.minesystem.client.ClientShop.allowItemRewards();
                for (String part : rewards.split(",")) {
                    Reward reward = parseReward("r" + (++index), part.trim());
                    if (reward == null) continue;
                    if (!itemRewards && !reward.isText())
                        return ReceiptText.error("minesystem.receipt.shop.error.itemRewards");
                    quest.rewards.add(reward);
                }
            }
            // Points: the tool names a tier, the server decides what it is worth.
            String tierId = str(args, "reward_tier");
            if (!tierId.isEmpty()) {
                Reward points = pointsReward(tierId);
                if (points == null) return ReceiptText.error("minesystem.receipt.shop.error.tier", tierId, tierIds());
                quest.rewards.add(points);
            }
            String requires = str(args, "requires");
            if (!requires.isEmpty()) {
                for (String part : requires.split(",")) {
                    String id = part.trim();
                    if (!id.isEmpty()) quest.requires.add(id);
                }
                // A chain that points at nothing would lock the quest forever, so a
                // misspelled prerequisite is rejected rather than stored.
                QuestStore store = QuestStore.forCurrentWorld();
                for (String id : quest.requires) {
                    if (store.get(id) == null) {
                        return ReceiptText.error("minesystem.receipt.quest.error.requires", id,
                                store.list().stream().map(q -> q.id).toList());
                    }
                }
            }
            JsonArray steps = args.has("steps") && args.get("steps").isJsonArray()
                    ? args.getAsJsonArray("steps") : new JsonArray();
            String stepProblem = addModelSteps(quest, steps);
            if (stepProblem != null) return stepProblem;

            String bindingProblem = com.minesystem.compat.ftb.FtbStepBinding.validationRefusal(quest);
            if (bindingProblem != null)
                return ReceiptText.error("minesystem.receipt.quest.error.ftbBinding");

            QuestStore store = QuestStore.forCurrentWorld();
            String duplicateError = duplicateActiveAiQuestError(store.list(), goalSet.id, goalId);
            if (duplicateError != null) return duplicateError;
            store.put(quest);
            store.save();
            // Submit the local definition to the authority that pays rewards, without treating submission as confirmation.
            // The local copy still powers the task page and prompt when the server is absent or the packet is not accepted.
            com.minesystem.client.ClientQuestAuthority.saveQuest(quest);
            // The player asked for a quest in passing and gets told it exists, with its title as
            // the way into the board. A quest is the agent's own work, so it arrives here.
            Notices.send(Notices.questCreated(quest.id, quest.title));
            if (com.minesystem.affinity.AdvicePublication.questCreated(state, quest)) {
                quest.affinityOrigin = Quest.AffinityOrigin.COMPANION_CONFIRMED;
            } else {
                quest.affinityOrigin = Quest.AffinityOrigin.PLAYER_DIRECTED;
                com.minesystem.affinity.AdvicePublication.questCollaborated(state, quest);
            }
            boolean trackedCreated = false;
            if (boolArg(args, "track", false) && !store.trackingPaused()) {
                long token = store.taskToken(quest);
                if (token > 0L && store.selectTrackedTask(quest.id, token)) {
                    trackedCreated = true;
                }
            }
            return ReceiptText.t("minesystem.receipt.quest.created") + "\n" + format(quest, store)
                    + "\n" + trackingHint(store, quest)
                    + (trackedCreated ? "\ntracked_created=" + quest.id : "");
        }
    }

    static java.util.List<String> parseCardIds(JsonObject args) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (args != null && args.has("card_ids") && !args.get("card_ids").isJsonNull()) {
            var raw = args.get("card_ids");
            if (raw.isJsonArray()) {
                for (var el : raw.getAsJsonArray()) {
                    if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                        String id = el.getAsString().strip();
                        if (!id.isEmpty() && id.length() <= 64) ids.add(id);
                    }
                    if (ids.size() >= 6) break;
                }
            } else if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()) {
                for (String part : raw.getAsString().split(",")) {
                    String id = part.strip();
                    if (!id.isEmpty() && id.length() <= 64) ids.add(id);
                    if (ids.size() >= 6) break;
                }
            }
        }
        return new java.util.ArrayList<>(ids);
    }

    /**
     * Prevents racing main-chat and background planning threads from creating two active incomplete AI quests for
     * the exact same goal node (e.g. when both finish within one second of each other).
     */
    public static String duplicateActiveAiQuestError(java.util.List<Quest> existing, String goalSetId, String goalId) {
        if (existing == null || goalSetId == null || goalSetId.isBlank() || goalId == null || goalId.isBlank()) {
            return null;
        }
        for (Quest q : existing) {
            if (q != null && "ai".equals(q.source) && Quest.ACTIVE.equals(q.status())
                    && goalSetId.equals(q.goalSetId) && goalId.equals(q.goalId)) {
                return ReceiptText.error("minesystem.receipt.quest.error.duplicateActiveAi", goalId, q.title, q.id);
            }
        }
        return null;
    }

    /** Prefix of a {@code task_token} handed out by create_quest; see {@link #createdReference}. */
    static final String CREATED_REFERENCE = "created:";

    /**
     * A reference to a task this agent has just created, for track_quest. The ordinary task_token
     * carries the store's version of the task, and the server's confirming snapshot rebuilds every
     * version a moment after creation - so a token taken from the create_quest receipt went stale
     * before the model could use it, and tracking needed another query_quests round. The creation
     * time is kept across that rebuild (it is part of the task), so id plus creation time names the
     * same task without the round trip.
     */
    static String createdReference(Quest quest) {
        return quest == null ? "" : CREATED_REFERENCE + quest.createdAt;
    }

    /**
     * What the model needs to decide on tracking right after creating a task: the new task's
     * reference, what is tracked now, and the rule for choosing. The decision stays the model's - it
     * can tell whether the player's own unfinished choice should be kept - but it no longer has to
     * look anything up, and it is reminded at the moment the task exists rather than at the end of
     * a long turn, which is where "created but never tracked" came from.
     */
    static String trackingHint(QuestStore store, Quest created) {
        StringBuilder hint = new StringBuilder(ReceiptText.t("minesystem.receipt.quest.trackHint.reference",
                created.id, createdReference(created)));
        Quest tracked = store == null ? null : store.trackedTask();
        if (store != null && store.trackingPaused()) {
            hint.append('\n').append(ReceiptText.t("minesystem.receipt.quest.trackHint.paused"));
        } else if (tracked == null || created.id.equals(tracked.id)) {
            hint.append('\n').append(ReceiptText.t("minesystem.receipt.quest.trackHint.none"));
        } else {
            String state = ReceiptText.t(Quest.DONE.equals(tracked.status())
                    ? "minesystem.receipt.quest.trackHint.done" : "minesystem.receipt.quest.trackHint.open");
            String origin = ReceiptText.t("ai".equals(tracked.source)
                    ? "minesystem.receipt.quest.trackHint.yours" : "minesystem.receipt.quest.trackHint.theirs");
            hint.append('\n').append(ReceiptText.t("minesystem.receipt.quest.trackHint.current",
                    tracked.title, tracked.id, state, origin));
        }
        hint.append('\n').append(ReceiptText.t("minesystem.receipt.quest.trackHint.rule"));
        return hint.toString();
    }

    // ---- query_quests -----------------------------------------------------

    public static final class QueryQuests implements Tool {
        @Override public String name() { return "query_quests"; }

        @Override public String description() {
            return "列出玩家任务、每步状态及已记录进度（击杀等进度不能从背包推算）。每个任务都附有 "
                    + "task_token、tracking_state 和本地 tracking_paused 状态；调用 track_quest、abandon_quest "
                    + "或 delete_quest 时必须原样传回该令牌。可选状态筛选：active、done、abandoned。";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("status", string("Optional filter: 'active', 'done', or 'abandoned'."));
            schema.add("properties", props);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String filter = str(args, "status").toLowerCase();
            QuestStore store = QuestStore.forCurrentWorld();
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (Quest quest : store.list()) {
                if (!filter.isEmpty() && !filter.equals(quest.status())) continue;
                if (shown++ > 0) sb.append("\n\n");
                sb.append(format(quest, store));
                sb.append("\ntask_token=").append(taskReference(store, quest));
                sb.append("\n").append(trackingStateLine(store, quest));
            }
            if (shown == 0) {
                String none = switch (filter) {
                    case "" -> ReceiptText.t("minesystem.receipt.quest.none");
                    case "done" -> ReceiptText.t("minesystem.receipt.quest.none.done");
                    case "abandoned" -> ReceiptText.t("minesystem.receipt.quest.none.abandoned");
                    default -> ReceiptText.t("minesystem.receipt.quest.none.active");
                };
                return none
                        + "\n" + trackingStateLine(store, null);
            }
            return sb.toString();
        }
        static String trackingStateLine(QuestStore store, Quest quest) {
            boolean selected = store != null && quest != null && quest.id != null
                    && quest.id.equals(store.trackedTaskId());
            return "tracking_state=" + (selected ? "tracked" : "not_tracked")
                    + "; tracking_paused=" + (store != null && store.trackingPaused());
        }

    }

    // ---- update_quest -----------------------------------------------------

    public static final class UpdateQuest implements Tool {
        @Override public String name() { return "update_quest"; }

        @Override public String description() {
            return "Edit an existing quest's title, description, or reward. Requires 'id'.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("id", string("Quest id to update."));
            props.add("title", string("New title."));
            props.add("desc", string("New description."));
            props.add("reward", string("New reward."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String id = str(args, "id");
            QuestStore store = QuestStore.forCurrentWorld();
            Quest quest = store.get(id);
            if (quest == null) return ReceiptText.error("minesystem.receipt.quest.error.notFound", id);
            if (quest.isAbandoned()) return ReceiptText.error("minesystem.receipt.quest.error.abandoned", id);
            if (args.has("title")) quest.title = str(args, "title");
            if (args.has("desc")) quest.desc = str(args, "desc");
            if (args.has("reward")) quest.reward = str(args, "reward");
            store.save();
            // The server holds the definition it will pay against, so an edit has to reach it too -
            // otherwise the quest would read one way on screen and pay another.
            com.minesystem.client.ClientQuestAuthority.saveQuest(quest);
            return ReceiptText.t("minesystem.receipt.quest.updated") + "\n" + format(quest, store);
        }
    }

    // ---- claim_rewards ----------------------------------------------------

    /**
     * Hands over the rewards of a finished quest that could not be given at the time.
     *
     * <p>Separate from completing the quest because the two can fail apart: a quest finishes
     * while the player has no permission to run the command that would deliver its reward, and
     * the debt has to survive until they do - or until they say they never will.
     */
    public static final class ClaimRewards implements Tool {
        @Override public String name() { return "claim_rewards"; }

        @Override public String description() {
            return "Hand over the rewards of a finished quest that are still waiting. Item and xp "
                    + "rewards are delivered with the give/xp commands and need cheats or op; if "
                    + "that is missing this says so and nothing is lost. Requires 'quest_id'.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("quest_id", string("Quest id, or 'all' for every quest with rewards waiting."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("quest_id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String questId = str(args, "quest_id");
            QuestStore store = QuestStore.forCurrentWorld();
            java.util.List<Quest> targets = new java.util.ArrayList<>();
            if (questId.isEmpty() || "all".equalsIgnoreCase(questId)) {
                for (Quest quest : store.list()) {
                    if (!quest.pendingRewards().isEmpty()) targets.add(quest);
                }
            } else {
                Quest quest = store.get(questId);
                if (quest == null) return ReceiptText.error("minesystem.receipt.quest.error.notFound", questId);
                if (quest.isAbandoned()) return ReceiptText.error("minesystem.receipt.quest.error.abandoned", questId);
                targets.add(quest);
            }
            if (targets.isEmpty()) return ReceiptText.t("minesystem.receipt.quest.noRewards");

            StringBuilder sb = new StringBuilder();
            for (Quest quest : targets) {
                java.util.Map<String, RewardGrant.Outcome> outcomes = store.claimPendingRewards(quest);
                if (outcomes.isEmpty()) continue;
                sb.append(ReceiptText.t("minesystem.receipt.quest.rewardsOf", quest.title)).append('\n');
                for (java.util.Map.Entry<String, RewardGrant.Outcome> entry : outcomes.entrySet()) {
                    Reward reward = quest.rewardById(entry.getKey());
                    sb.append("- ").append(reward == null ? entry.getKey() : reward.describe())
                            .append(" -> ").append(RewardGrant.explain(entry.getValue()))
                            .append('\n');
                }
            }
            return sb.length() == 0 ? ReceiptText.t("minesystem.receipt.quest.noRewards") : sb.toString().trim();
        }
    }

    // ---- complete_step ----------------------------------------------------

    public static final class CompleteStep implements Tool {
        @Override public String name() { return "complete_step"; }

        @Override public String description() {
            return "Mark a quest step as done. Steps the engine tracks (collect/craft/smelt/kill/"
                    + "place/visit/advancement) are marked automatically as they happen - this is "
                    + "for the manual ones, and for a player who says they have done something "
                    + "the engine cannot see. For a tracked step the recorded progress must "
                    + "already meet the amount. Requires 'quest_id' and 'step_id'. A submitted step is done only "
                    + "once the server confirms it; local progress is not settlement.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("quest_id", string("Quest id."));
            props.add("step_id", string("Step id, e.g. s1."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("quest_id");
            required.add("step_id");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            String questId = str(args, "quest_id");
            String stepId = str(args, "step_id");
            QuestStore store = QuestStore.forCurrentWorld();
            Quest quest = store.get(questId);
            if (quest == null) return ReceiptText.error("minesystem.receipt.quest.error.notFound", questId);
            if (quest.isAbandoned()) return ReceiptText.error("minesystem.receipt.quest.error.abandoned", questId);
            Step step = quest.step(stepId);
            if (step == null) return ReceiptText.error("minesystem.receipt.quest.error.stepNotFound", stepId, questId);
            if (step.isDone()) return ReceiptText.t("minesystem.receipt.quest.stepDone");
            if (com.minesystem.compat.ftb.FtbStepBinding.isExternallyOwned(quest, step))
                return ReceiptText.t("minesystem.receipt.quest.ftbAuthority");
            if (step.isManual()) {
                if (!com.minesystem.client.ClientQuestAuthority.canReachServer())
                    return ReceiptText.error("minesystem.receipt.quest.error.offline");
                com.minesystem.client.ClientQuestAuthority.confirmStep(questId, stepId);
                return ReceiptText.t("minesystem.receipt.quest.stepSubmitted");
            }

            if (step.isTracked()) {
                int have = store.progressOf(step);
                if (have < step.amount) {
                    return ReceiptText.t("minesystem.receipt.quest.notSatisfied", step.amount, step.target, have);
                }
            }
            if (!store.requestStepCompletion(quest, step))
                return ReceiptText.error("minesystem.receipt.quest.error.offlineOrChanged");
            return ReceiptText.t("minesystem.receipt.quest.refreshSubmitted");
        }
    }

    // ---- bounded task lifecycle -------------------------------------------

    static boolean hasAuthoritativeSnapshot(boolean serverPresent, long generation) {
        return serverPresent && generation > 0L;
    }

    static String abandonPendingResponse() {
        return ReceiptText.t("minesystem.receipt.quest.abandonSubmitted");
    }

    static String deletePendingResponse() {
        return ReceiptText.t("minesystem.receipt.quest.deleteSubmitted");
    }

    private static Quest lifecycleTarget(JsonObject args, QuestStore store) {
        String id = str(args, "id");
        String reference = str(args, "task_token");
        if (!matchesTaskReference(store, id, reference)) return null;
        return store.get(id);
    }

    private static String lifecycleRefusal(JsonObject args, QuestStore store) {
        String id = str(args, "id");
        if (id.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "id");
        if (str(args, "task_token").isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "task_token");
        if (!matchesTaskReference(store, id, str(args, "task_token")))
            return ReceiptText.error("minesystem.receipt.quest.error.staleToken");
        return null;
    }

    /** Abandon only an incomplete task the agent created itself. */
    public static final class AbandonQuest implements Tool {
        @Override public String name() { return "abandon_quest"; }

        @Override public String description() {
            return "Abandon only an incomplete custom quest created by this agent (never pack/FTB "
                    + "quests). First query_quests, then call abandon_quest with its id and exact task_token; "
                    + "abandoning a guidance quest also marks its goal skipped so you can pick a replacement via "
                    + "query_goals + goal_guidance/create_quest. Wait for authoritative abandoned status "
                    + "before delete_quest.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("id", string("Quest id from query_quests."));
            props.add("task_token", string("Exact task_token from the same query_quests result."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("id");
            required.add("task_token");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            QuestStore store = QuestStore.forCurrentWorld();
            String invalidReference = lifecycleRefusal(args, store);
            if (invalidReference != null) return invalidReference;
            Quest quest = lifecycleTarget(args, store);
            String refusal = customTaskRefusal(quest);
            if (refusal != null) return ReceiptText.ERROR_PREFIX + refusal;
            if (!hasAuthoritativeSnapshot(com.minesystem.client.ClientQuestMirror.serverPresent(),
                    com.minesystem.client.ClientQuestMirror.snapshotGeneration()))
                return ReceiptText.error("minesystem.receipt.quest.error.waitSnapshot");
            String id = str(args, "id");
            if (!com.minesystem.client.ClientQuestAuthority.abandonQuest(id))
                return ReceiptText.error("minesystem.receipt.quest.error.offline");
            com.minesystem.goals.GoalGuidanceSkill.releaseForAbandoned(quest);
            return abandonPendingResponse();
        }
    }

    /** Delete only a server-confirmed abandoned task; the server performs the final safety checks. */
    public static final class DeleteQuest implements Tool {
        @Override public String name() { return "delete_quest"; }

        @Override public String description() {
            return "Delete an incomplete, server-confirmed abandoned custom quest created by this "
                    + "agent; pack/FTB and externally sourced tasks are never eligible. Query first "
                    + "and pass id plus its exact task_token. The server also refuses tasks still "
                    + "required by any other quest (abandon and delete dependent leaves first). After sending, "
                    + "wait for an authoritative snapshot where the task disappears before creating "
                    + "a fresh replacement with a new id; this tool does not delete optimistically.";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("id", string("Quest id from the latest query_quests result."));
            props.add("task_token", string("Exact task_token from that query_quests result."));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("id");
            required.add("task_token");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            QuestStore store = QuestStore.forCurrentWorld();
            String invalidReference = lifecycleRefusal(args, store);
            if (invalidReference != null) return invalidReference;
            Quest quest = lifecycleTarget(args, store);
            boolean snapshot = hasAuthoritativeSnapshot(
                    com.minesystem.client.ClientQuestMirror.serverPresent(),
                    com.minesystem.client.ClientQuestMirror.snapshotGeneration());
            String refusal = deleteTaskRefusal(quest, snapshot);
            if (refusal != null) return ReceiptText.ERROR_PREFIX + refusal;
            String id = str(args, "id");
            if (!com.minesystem.client.ClientQuestAuthority.removeQuest(id))
                return ReceiptText.error("minesystem.receipt.quest.error.offline");
            return deletePendingResponse();
        }
    }

    public static final class TrackQuest implements Tool {
        @Override public String name() { return "track_quest"; }

        @Override public String description() {
            return "将一个当前已解锁且未完成的任务设为本地 HUD 跟踪目标。原样传入 query_quests 结果中的 id 和 task_token；"
                    + "刚用 create_quest 建的任务，直接用它回执里给出的 id 和 task_token，不必再查。重复调用不会取消选择，也不会放弃任务、完成任务、修改进度或路线，"
                    + "且不会发送服务端变更；明确请求跟踪时会解除本地 HUD 暂停。";
        }

        @Override public JsonObject parametersSchema() {
            JsonObject schema = object();
            JsonObject props = new JsonObject();
            props.add("id", string("query_quests 最新结果中的任务 ID。"));
            props.add("task_token", string("同一 query_quests 结果中的完整不透明 task_token，或 create_quest 回执里给出的 task_token。"));
            schema.add("properties", props);
            JsonArray required = new JsonArray();
            required.add("id");
            required.add("task_token");
            schema.add("required", required);
            return schema;
        }

        @Override public String execute(JsonObject args) {
            return QuestStore.onClientThread(() -> trackWithStore(args, QuestStore.forCurrentWorld()),
                    ReceiptText.error("minesystem.receipt.quest.error.trackThread"));
        }

        /** Package fixture seam exercises the real token and store semantics without Minecraft. */
        static String trackWithStore(JsonObject args, QuestStore store) {
            String id = str(args, "id");
            String reference = str(args, "task_token");
            if (id.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "id");
            if (reference.isEmpty()) return ReceiptText.error("minesystem.receipt.error.required", "task_token");
            if (reference.startsWith(CREATED_REFERENCE)) {
                // A task created by this agent, named by id and creation time (see createdReference).
                Quest quest = store == null ? null : store.get(id);
                if (quest == null || !reference.equals(createdReference(quest)))
                    return ReceiptText.error("minesystem.receipt.quest.error.staleToken");
                long current = store.taskToken(quest);
                if (current <= 0L || !store.selectTrackedTask(id, current))
                    return ReceiptText.error("minesystem.receipt.quest.error.trackFailed");
                return ReceiptText.t("minesystem.receipt.quest.tracked", id);
            }
            if (store == null || !matchesTaskReference(store, id, reference))
                return ReceiptText.error("minesystem.receipt.quest.error.staleToken");
            long version;
            try {
                String[] parts = reference.split(":", -1);
                version = Long.parseLong(parts[1]);
            } catch (RuntimeException invalid) {
                return ReceiptText.error("minesystem.receipt.quest.error.badToken");
            }
            if (!store.selectTrackedTask(id, version))
                return ReceiptText.error("minesystem.receipt.quest.error.trackFailed");
            return ReceiptText.t("minesystem.receipt.quest.tracked", id);
        }
    }

    // ---- shop points --------------------------------------------------------

    /** One line per tier from the server's table: "- medium（60 分，中任务）：作者的说明". Empty without a shop. */
    static String tierGuide() {
        StringBuilder out = new StringBuilder();
        for (var element : com.minesystem.client.ClientShop.tiers()) {
            JsonObject tier = element.getAsJsonObject();
            String hint = com.minesystem.client.ClientShop.str(tier, "hint");
            out.append("- ").append(com.minesystem.client.ClientShop.str(tier, "id")).append("（")
                    .append(com.minesystem.client.ClientShop.num(tier, "points", 0)).append(" 分，")
                    .append(com.minesystem.client.ClientShop.tierLabel(tier)).append("）")
                    .append(hint.isBlank() ? "" : "：" + hint).append('\n');
        }
        return out.toString().strip();
    }

    static String tierIds() {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (var element : com.minesystem.client.ClientShop.tiers())
            ids.add(com.minesystem.client.ClientShop.str(element.getAsJsonObject(), "id"));
        return String.join(", ", ids);
    }

    /** A points reward naming a tier the server announced; the server sets the real amount. */
    static Reward pointsReward(String tierId) {
        for (var element : com.minesystem.client.ClientShop.tiers()) {
            JsonObject tier = element.getAsJsonObject();
            if (!com.minesystem.client.ClientShop.str(tier, "id").equalsIgnoreCase(tierId.trim())) continue;
            return new Reward("p1", Reward.POINTS, com.minesystem.client.ClientShop.str(tier, "id"),
                    (int) com.minesystem.client.ClientShop.num(tier, "points", 1),
                    com.minesystem.client.ClientShop.tierLabel(tier));
        }
        return null;
    }

    // ---- schema helpers ---------------------------------------------------
    /**
     * Reads one reward from a spec like {@code item minecraft:iron_ingot 16} or {@code xp 30}.
     *
     * <p>Deliberately forgiving: the leading word is the kind, a trailing number is the
     * amount, everything else is the target or the note. A model that writes
     * {@code give 16 iron_ingot} still gets a sensible item reward rather than an error it
     * cannot see.
     */
    static Reward parseReward(String id, String spec) {
        if (spec == null || spec.isBlank()) return null;
        String[] parts = spec.trim().split("\\s+");
        String kind = parts[0].toLowerCase();
        StringBuilder rest = new StringBuilder();
        int amount = 0;
        for (int i = 1; i < parts.length; i++) {
            try {
                amount = Integer.parseInt(parts[i]);
                continue;
            } catch (NumberFormatException notANumber) {
                // Not an amount: part of the target or the note.
            }
            if (rest.length() > 0) rest.append(' ');
            rest.append(parts[i]);
        }
        String body = rest.toString().trim();

        switch (kind) {
            case Reward.ITEM, "物品", "give" -> {
                if (body.isEmpty()) return null;
                return new Reward(id, Reward.ITEM, body, amount > 0 ? amount : 1, "");
            }
            case Reward.XP, "经验" -> {
                return new Reward(id, Reward.XP, "", amount > 0 ? amount : 1, "");
            }
            case Reward.TEXT, "文字", "note" -> {
                String note = body.isEmpty() ? spec.trim() : body;
                return new Reward(id, Reward.TEXT, "", 1, note);
            }
            default -> {
                // An unrecognised kind is read as a plain note: better a line the player reads
                // than a reward that silently does nothing.
                return new Reward(id, Reward.TEXT, "", 1, spec.trim());
            }
        }
    }

    private static JsonObject object() {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "object");
        return obj;
    }

    private static JsonObject string(String description) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "string");
        obj.addProperty("description", description);
        return obj;
    }

    private static JsonObject integer(String description) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "integer");
        obj.addProperty("description", description);
        return obj;
    }

    private static String rawString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        var value = obj.get(key);
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : "";
    }

    static boolean validExplicitFtbFields(JsonObject spec) {
        if (com.minesystem.compat.ftb.FtbStepBinding.normalizeId(rawString(spec, "target")) == null)
            return false;
        if (spec.has("amount")) {
            var amount = spec.get("amount");
            if (!amount.isJsonPrimitive() || !amount.getAsJsonPrimitive().isNumber()) return false;
            try {
                if (amount.getAsInt() != 1 || amount.getAsDouble() != 1.0d) return false;
            } catch (RuntimeException invalid) { return false; }
        }
        if (spec.has("consume")) {
            var consume = spec.get("consume");
            if (!consume.isJsonPrimitive() || !consume.getAsJsonPrimitive().isBoolean()
                    || consume.getAsBoolean()) return false;
        }
        return true;
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static int intArg(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean boolArg(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return fallback;
        }
    }

    /** A boolean property for the step schema. */
    private static JsonObject bool(String description) {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "boolean");
        obj.addProperty("description", description);
        return obj;
    }

    private static String nextId() {
        return "q_" + java.util.UUID.randomUUID();
    }
}
