package com.minesystem.server;

import com.minesystem.compat.ftb.FtbCompletionAccess;
import com.minesystem.compat.ftb.FtbStepBinding;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.conditions.Checks;
import com.minesystem.conditions.ConditionEngine;
import com.minesystem.conditions.Targets;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.QuestSyncPacket;
import com.minesystem.net.RewardResultPacket;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestLine;
import com.minesystem.tasks.QuestLines;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

/**
 * The server's side of the quest system: what a quest is, what counts, and what is paid.
 *
 * <p>It holds three things the client cannot be trusted with and has no business owning: the quest
 * definitions (shared by everyone on the server), the progress ledger (in the world save), and the
 * reward payouts (which move items). Everything else about this mod stays on the client - the
 * agent, the model key, the voice, the interface.
 *
 * <p>The server observes gameplay events for event-driven progress and accepts client reports only
 * for pollable world state. In both cases the server decides what the evidence is worth: the step
 * must exist, the amount must meet what the quest asks, and the quest must not already be finished.
 * That stops stale clients from paying out wrongly. Pollable observations are not proof against a
 * modified client; verifying those would require the server to independently observe the world.
 */
public final class QuestAuthority {

    private static final Gson GSON = new Gson();

    private QuestAuthority() {
    }

    /** The key both sides use for one step's progress. */
    public static String stepKey(String questId, String stepId) {
        return questId + "/" + stepId;
    }

    /** The key both sides use for one reward's payout. */
    public static String rewardKey(String questId, String rewardId) {
        return questId + "/" + rewardId;
    }

    // ---- decisions, as pure functions --------------------------------------

    /**
     * Why a reward may not be paid, or null when it may.
     *
     * <p>Split out from the paying so the rules can be read and tested on their own: a check that
     * can only be exercised in a running game is a check nobody exercises, and these are the rules
     * that decide whether an item is created out of nothing. The caller does the lookup; this says
     * whether what it found is enough.
     *
     * @param reward         looked up in the server's own copy of the definitions, so reaching this
     *                       point at all means the client asked for something its quest declares
     * @param questCompleted whether the quest is finished
     * @param alreadyPaid    whether this reward has already been handed over
     */
    public static String rewardRefusal(Reward reward, boolean questCompleted, boolean alreadyPaid) {
        if (reward == null) return "该任务没有这个奖励";
        if (!questCompleted) return "任务尚未完成";
        if (alreadyPaid) return "该奖励已经发放过了";
        return null;
    }

    /**
     * Why progress may not be credited against a step, or null when it may.
     *
     * <p>A step that is already finished is not refused - a repeated report is old news, not an
     * error - so this returns null for it and the caller accepts and ignores.
     */
    public static String progressRefusal(Step step, boolean unlocked, boolean alreadyDone) {
        if (step == null) return "步骤不存在";
        if (alreadyDone) return null;
        if (!unlocked) return "前置任务尚未完成";
        // A manual step is confirmed, not observed: a progress report is not a confirmation.
        if (!Checks.isDetected(step.type)) return "该步骤需要人工确认";
        return null;
    }

    /**
     * Why a quest mutation may not be applied, or null when it may.
     *
     * <p>A quest from a pack's own file is not the agent's to change: it belongs to the server, and
     * the file it came from would overwrite the edit on the next read anyway.
     */
    public static String mutationRefusal(Quest quest, boolean fromFile) {
        if (quest == null || quest.id == null || quest.id.isBlank()) return "任务数据无法解析";
        if (fromFile) return "该任务来自整合包，不能修改";
        return null;
    }

    // ---- the quest set -----------------------------------------------------

    /**
     * Every quest this player can see: the server's own definitions, plus the ones their agent
     * wrote.
     *
     * <p>A quest the agent invented is sent here to be recorded, because the server is what decides
     * whether a reward may be paid - so a quest it does not have is a reward it will refuse. That
     * is why the two sets are joined rather than the file being the only source.
     */
    public static List<Quest> questsFor(ServerPlayer player) {
        List<Quest> quests = new ArrayList<>();
        // The server's config folder is its own, so a pack ships its lines with the server.
        for (QuestLine line : QuestLines.all().values()) {
            quests.addAll(line.namespaced());
        }
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
        if (record != null) {
            for (String json : record.customQuests.values()) {
                Quest quest = readQuest(json);
                if (quest != null) quests.add(quest);
            }
        }
        applyLedger(quests, record);
        return quests;
    }

    /** Definitions never carry authority; prerequisites use the player's settled ledger. */
    static void applyLedger(List<Quest> quests, QuestLedger.PlayerRecord record) {

        for (Quest quest : quests) {
            quest.doneAt = record == null ? 0L : record.completed.getOrDefault(quest.id, 0L);
            quest.abandonedAt = record == null ? 0L : record.abandoned.getOrDefault(quest.id, 0L);
            quest.ftbMirroredCompletion = record != null && record.ftbMirroredCompletions.containsKey(quest.id);
            quest.completedBy = quest.ftbMirroredCompletion || record == null
                    ? "" : record.completionActors.getOrDefault(quest.id, "");
            for (Step step : quest.steps) {
                String key = stepKey(quest.id, step.id);
                boolean done = record != null && (record.completed.containsKey(quest.id)
                        || record.completed.containsKey(key));
                step.status = done ? Step.DONE : Step.PENDING;
                step.completedAt = done ? record.completed.getOrDefault(key, quest.doneAt) : 0L;
                step.progress = record == null ? 0L : record.stepProgress.getOrDefault(key, 0L);
            }
        }
    }

    public static Quest find(ServerPlayer player, String questId) {
        if (questId == null) return null;
        for (Quest quest : questsFor(player)) {
            if (questId.equals(quest.id)) return quest;
        }
        return null;
    }

    /** Lifecycle guard shared by observation, confirmation, completion and reward paths. */
    static boolean canAdvance(Quest quest, QuestLedger.PlayerRecord record) {
        return quest != null && !quest.isAbandoned()
                && (record == null || quest.id == null || !record.abandoned.containsKey(quest.id));
    }
    /** Pure lifecycle/prerequisite gate shared by the live reconciliation pass and fixtures. */
    static boolean canReconcileFtb(Quest quest, QuestLedger.PlayerRecord record, List<Quest> all) {
        return quest != null && quest.id != null && !quest.id.isBlank() && canAdvance(quest, record)
                && (record == null || !record.completed.containsKey(quest.id))
                && quest.steps != null && !quest.steps.isEmpty() && quest.unlockedBy(all);
    }
    /** Shared client-mutation refusal used by both progress reports and manual confirmations. */
    static String ftbAuthorityRefusal(Quest quest, Step step) {
        return FtbStepBinding.isExternallyOwned(quest, step)
                ? com.minesystem.knowledge.ReceiptText.t("minesystem.receipt.quest.ftbAuthority")
                : null;
    }
    /** Records team-mirrored provenance before a step can finish its quest. */
    static boolean markFtbMirroredCompletion(QuestLedger.PlayerRecord record, String questId, long when) {
        if (record == null || questId == null || questId.isBlank()) return false;
        boolean changed = record.ftbMirroredCompletions.putIfAbsent(questId, Math.max(1L, when)) == null;
        return record.completionActors.remove(questId) != null || changed;
    }

    /** Only shared multi-member FTB team completions lack personal player attribution. */
    static boolean shouldMarkFtbMirroredCompletion(boolean sharedFtbTeam) {
        return sharedFtbTeam;
    }

    /** The last normal objective must not attribute a mixed-order FTB task to this account. */
    static boolean shouldRecordCompletionActor(QuestLedger.PlayerRecord record, String questId) {
        return record == null || !record.ftbMirroredCompletions.containsKey(questId);
    }

    // ---- progress ----------------------------------------------------------

    /**
     * Records client-observed progress for pollable conditions and advances what that completes.
     * Event-driven counters are instead credited in {@link #gameplayEvent} from server events.
     *
     * <p>The merge rule is the engine's own - the same {@code ConditionEngine.merge} the client
     * uses - so a state cannot roll back here and the two sides agree on what a number means.
     */
    public static void progress(ServerPlayer player, String questId, String stepId, long reported) {
        Quest quest = find(player, questId);
        if (quest == null) {
            deny(player, questId, stepId, "任务不存在：" + questId);
            return;
        }
        Step step = quest.step(stepId);
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
        if (!canAdvance(quest, record)) {
            deny(player, questId, stepId, "任务已放弃，不能继续推进");
            return;
        }
        String ftbRefusal = ftbAuthorityRefusal(quest, step);
        if (ftbRefusal != null) {
            deny(player, questId, stepId, ftbRefusal);
            return;
        }
        String refusal = progressRefusal(step, quest.unlockedBy(questsFor(player)), false);
        if (refusal != null) {
            deny(player, questId, stepId, refusal);
            return;
        }
        if (ConditionEngine.wantsEvent(step.type)) {
            deny(player, questId, stepId, "该进度由服务端游戏事件记录");
            return;
        }

        long stored = ledger.progressOf(player.getUUID(), questId, stepId);
        long merged = ConditionEngine.worthPolling(step.type)
                ? ConditionEngine.merge(step.type, stored, reported, 0)
                : ConditionEngine.merge(step.type, stored, 0, reported);
        if (merged != stored) {
            record.stepProgress.put(stepKey(questId, stepId), merged);
            ledger.setDirty();
        }
        if (!ConditionEngine.satisfied(step.type, step.conditionAmount(), merged)) {
            sync(player);
            return;
        }
        completeStep(player, quest, step, ledger, record);
    }

    /** Credits event-driven task conditions on the authoritative server thread. */
    public static void gameplayEvent(ServerPlayer player, Object event) {
        if (player == null || event == null || player.getServer() == null) return;
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.record(player.getUUID());
        List<Quest> quests = questsFor(player);
        boolean changed = false;
        for (Quest quest : quests) {
            if (!canAdvance(quest, record) || !quest.unlockedBy(quests)) continue;
            // FTB-imported quests remain owned by FTB; the companion only mirrors their state.
            if (QuestLine.isFromLine(quest) && quest.id.startsWith("ftb:")) continue;
            for (Step step : quest.pendingSteps()) {
                if (!step.isTracked() || !ConditionEngine.wantsEvent(step.type)) continue;
                long credited = ConditionEngine.credited(step.type, step.target, event, player);
                if (credited <= 0) continue;
                String key = stepKey(quest.id, step.id);
                long stored = record.stepProgress.getOrDefault(key, 0L);
                long next = ConditionEngine.merge(step.type, stored, 0, credited);
                if (next <= stored) continue;
                record.stepProgress.put(key, next);
                changed = true;
                if (ConditionEngine.satisfied(step.type, step.conditionAmount(), next))
                    completeStep(player, quest, step, ledger, record);
            }
        }
        if (changed) {
            ledger.setDirty();
            sync(player);
        }
    }

    /** Authenticated account name used for new completion records; blank means no identity was recorded. */
    public static String completionActor(ServerPlayer player) {
        if (player == null || player.getGameProfile() == null) return "";
        String name = player.getGameProfile().getName();
        if (name == null || name.isBlank()) return "";
        StringBuilder bounded = new StringBuilder();
        name.codePoints().filter(codePoint -> !Character.isISOControl(codePoint))
                .limit(32).forEach(bounded::appendCodePoint);
        return bounded.toString();
    }

    public static void confirmStep(ServerPlayer player, String questId, String stepId) {
        Quest quest = find(player, questId);
        if (quest != null && !canAdvance(quest, QuestLedger.of(player.getServer()).peek(player.getUUID()))) {
            operationResult(player, questId, false, "任务已放弃，不能继续推进");
            return;
        }
        Step step = quest == null ? null : quest.step(stepId);
        String ftbRefusal = ftbAuthorityRefusal(quest, step);
        if (ftbRefusal != null) {
            operationResult(player, questId, false, ftbRefusal);
            return;
        }
        if (step == null || !step.isManual() || !quest.unlockedBy(questsFor(player))) {
            operationResult(player, questId, false, "步骤不存在、尚未解锁或需要自动检测");
            return;
        }
        QuestLedger ledger = QuestLedger.of(player.getServer());
        completeStep(player, quest, step, ledger, ledger.record(player.getUUID()));
    }

    private static final class FtbReconcileBatch {
        final GoalSet set;
        final BaseGoal goal;
        final String nativeQuestId;
        final List<Quest> quests = new ArrayList<>();
        final Set<String> taskIds = new LinkedHashSet<>();

        FtbReconcileBatch(GoalSet set, BaseGoal goal, String nativeQuestId) {
            this.set = set;
            this.goal = goal;
            this.nativeQuestId = nativeQuestId;
        }
    }

    /** Reconciles only explicitly bound active steps against native team snapshots. */
    public static void reconcileFtb(ServerPlayer player) {
        reconcileFtb(player, true);
    }

    /** Login and accepted upserts fold any changes into their existing authoritative sync. */
    static boolean reconcileFtb(ServerPlayer player, boolean syncChanged) {
        if (player == null || player.getServer() == null || player.getUUID() == null) return false;
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
        List<Quest> quests = questsFor(player);
        Map<String, FtbReconcileBatch> batches = new LinkedHashMap<>();

        for (Quest quest : quests) {
            if (!canReconcileFtb(quest, record, quests)) continue;
            GoalSet set = quest.goalSetId == null ? null : GoalRegistry.find(quest.goalSetId);
            if (FtbStepBinding.resolveGoal(quest, set) == null) continue;
            for (Step step : quest.steps) {
                if (step == null || step.isDone()) continue;
                FtbStepBinding.Binding binding = FtbStepBinding.binding(quest, step, set);
                if (binding == null) continue;
                BaseGoal stepGoal = FtbStepBinding.resolveGoalForBinding(set, binding);
                if (stepGoal == null) continue;
                String batchKey = set.id + "/" + binding.questId();
                FtbReconcileBatch batch = batches.computeIfAbsent(batchKey,
                        ignored -> new FtbReconcileBatch(set, stepGoal, binding.questId()));
                if (binding.kind() == FtbStepBinding.Kind.TASK) batch.taskIds.add(binding.taskId());
                if (!batch.quests.contains(quest)) batch.quests.add(quest);
            }
        }

        boolean changed = false;
        boolean sharedFtbTeam = !batches.isEmpty()
                && com.minesystem.compat.ftb.FtbTeamsResolver.isSharedTeam(player);
        for (FtbReconcileBatch batch : batches.values()) {
            if (batch.quests.isEmpty()) continue;
            com.minesystem.compat.ftb.FtbCompletionAccess.Snapshot snapshot =
                    com.minesystem.compat.ftb.FtbCompletionAccess.read(player, batch.goal, batch.taskIds);
            for (Quest quest : batch.quests) {
                if (!canReconcileFtb(quest, record, quests)) continue;
                for (Step step : com.minesystem.compat.ftb.FtbCompletionAccess
                        .completedSteps(quest, batch.set, batch.nativeQuestId, snapshot)) {
                    String key = stepKey(quest.id, step.id);
                    if (record != null && (record.completed.containsKey(quest.id)
                            || record.completed.containsKey(key))) continue;
                    if (record == null) record = ledger.record(player.getUUID());
                    if (shouldMarkFtbMirroredCompletion(sharedFtbTeam)
                            && markFtbMirroredCompletion(record, quest.id, System.currentTimeMillis())) {
                        ledger.setDirty();
                    }
                    completeStep(player, quest, step, ledger, record, false);
                    changed = true;
                }
            }
        }
        if (changed && syncChanged) sync(player);
        return changed;
    }

    private static void operationResult(ServerPlayer player, String id, boolean ok, String reason) {
        operationResult(player, id, ok, reason, "");
    }

    private static void operationResult(ServerPlayer player, String id, boolean ok, String reason, String operation) {
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new com.minesystem.net.QuestOperationResultPacket(id, ok, reason, operation));
    }



    /**
     * Finishes one step, and the quest when it was the last.
     *
     * <p>The whole of "收尾" happens here rather than on the client, because this is where it can
     * have an effect: taking the items a delivery asks for moves an inventory, and paying a reward
     * moves one too.
     */
    private static void completeStep(ServerPlayer player, Quest quest, Step step,
                                     QuestLedger ledger, QuestLedger.PlayerRecord record) {
        completeStep(player, quest, step, ledger, record, true);
    }

    private static void completeStep(ServerPlayer player, Quest quest, Step step,
                                     QuestLedger ledger, QuestLedger.PlayerRecord record,
                                     boolean sendSync) {
        if (!canAdvance(quest, record)
                || record.completed.containsKey(stepKey(quest.id, step.id))
                || record.completed.containsKey(quest.id)) {
            if (sendSync) sync(player);
            return;
        }
        if (step.consume && step.isTracked() && !step.target.isBlank()) {
            int needed = Math.max(1, step.amount);
            if (!hasItems(player, step.target, needed)) {
                deny(player, quest.id, step.id,
                        "未完成：需要交付 " + needed + " 个 " + Targets.describe(step.target));
                return;
            }
            Targets.takeItems(player, step.target, needed);
        }

        long now = System.currentTimeMillis();
        record.stepProgress.put(stepKey(quest.id, step.id), Math.max(step.amount, step.progress));
        record.completed.put(stepKey(quest.id, step.id), now);
        if (!isQuestDone(quest, record)) {
            ledger.setDirty();
            if (sendSync) sync(player);
            return;
        }

        record.completed.put(quest.id, now);
        String actor = completionActor(player);
        if (shouldRecordCompletionActor(record, quest.id)) {
            if (!actor.isBlank()) record.completionActors.put(quest.id, actor);
        } else {
            record.completionActors.remove(quest.id);
        }
        ledger.setDirty();
        // System rewards retain their existing once-only payment path; FTB-source rewards are not claimed here.
        for (Reward reward : quest.rewards) pay(player, quest, reward, ledger, record, false);
        if (sendSync) sync(player);
    }

    /** True when every step of the quest is recorded as done. */
    static boolean isQuestDone(Quest quest, QuestLedger.PlayerRecord record) {
        if (quest.steps.isEmpty()) return false;
        for (Step step : quest.steps) {
            // Progress alone cannot settle a delivery: inventory validation must succeed first.
            if (!record.completed.containsKey(stepKey(quest.id, step.id))) return false;
        }
        return true;
    }

    // ---- rewards -----------------------------------------------------------

    /** A client asking for one reward to be paid. */
    public static void claimReward(ServerPlayer player, String questId, String rewardId) {
        Quest quest = find(player, questId);
        if (quest == null) {
            result(player, questId, rewardId, false, "任务不存在：" + questId);
            return;
        }
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.record(player.getUUID());
        // The reward is looked up in the server's own copy, so a client cannot ask for something
        // its quest does not declare - and the decision itself is one pure rule, shared with the
        // payout path so the two cannot disagree about when a reward is owed.
        Reward reward = quest.rewardById(rewardId);
        if (!canAdvance(quest, record)) {
            result(player, questId, rewardId, false, "任务已放弃，不能领取奖励");
            return;
        }
        String refusal = rewardRefusal(reward, ledger.isCompleted(player.getUUID(), questId),
                ledger.isPaid(player.getUUID(), questId, rewardId));
        if (refusal != null) {
            result(player, questId, rewardId, false, refusal);
            return;
        }
        pay(player, quest, reward, ledger, record, true);
        sync(player);
    }

    /**
     * Pays one reward and records it.
     *
     * @param report when true the outcome is sent to the player; a quest that closes pays silently
     *               because the completion itself is the news
     */
    private static void pay(ServerPlayer player, Quest quest, Reward reward, QuestLedger ledger,
                            QuestLedger.PlayerRecord record, boolean report) {
        if (reward.sourceId != null && !reward.sourceId.isBlank()) {
            if (report) operationResult(player, quest.id, true,
                    com.minesystem.compat.ftb.FtbRewardAccess.questMessage(player, quest));
            return;
        }
        String key = rewardKey(quest.id, reward.id);
        if (record.paidRewards.containsKey(key)) {
            if (report) result(player, quest.id, reward.id, false, "该奖励已经发放过了");
            return;
        }
        ServerRewards.Outcome outcome = com.minesystem.tasks.Reward.POINTS.equals(reward.type)
                ? com.minesystem.shop.ShopService.grantPoints(player, reward.amount, "quest", quest.title)
                : ServerRewards.grant(player, reward);
        // Only a payout or a nothing-to-pay reward is recorded as settled. A failure stays owed, so
        // it can be claimed again once whatever was missing is fixed.
        boolean settled = outcome == ServerRewards.Outcome.GRANTED
                || outcome == ServerRewards.Outcome.SETTLED;
        if (settled) {
            record.paidRewards.put(key, System.currentTimeMillis());
            ledger.setDirty();
        }
        if (report || !settled || !reward.isText()) {
            result(player, quest.id, reward.id, settled, ServerRewards.explain(outcome));
        }
    }

    // ---- quests the agent wrote --------------------------------------------

    /** Adds or replaces a quest this player's agent wrote, or applies a bounded lifecycle action. */
    public static void mutate(ServerPlayer player, String operation, String questJson) {
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.record(player.getUUID());
        if ("refresh".equalsIgnoreCase(operation)) {
            reconcileFtb(player, false);
            sync(player, questJson);
            return;
        }
        if ("abandon".equalsIgnoreCase(operation)) {
            abandon(player, questJson);
            return;
        }
        if ("remove".equalsIgnoreCase(operation)) {
            deleteAbandonedQuest(player, ledger, record, questJson);
            return;
        }
        if (!"upsert".equalsIgnoreCase(operation)) {
            operationResult(player, "", false, "未知任务操作", operation == null ? "" : operation);
            return;
        }

        Quest quest = readQuest(questJson);
        if (quest != null) quest.ftbMirroredCompletion = false;
        boolean fromFile = quest != null && isPackQuestId(quest.id);
        String mutationProblem = mutationRefusal(quest, fromFile);
        if (mutationProblem == null) mutationProblem = FtbStepBinding.validationRefusal(quest);
        if (mutationProblem == null) mutationProblem = archivedIdRefusal(record, quest.id);
        if (mutationProblem != null) {
            operationResult(player, quest == null ? "" : quest.id, false, mutationProblem);
            return;
        }
        if (record.abandoned.containsKey(quest.id)) {
            operationResult(player, quest.id, false, "已放弃的任务不能重新发布");
            return;
        }
        quest.source = "ai";
        sanitizeCardIds(quest);
        // Points are the server's to price: the agent names a tier, the server's tier table says what
        // it is worth, and a quest already stored keeps the amount it was given.
        Quest stored = record.customQuests.containsKey(quest.id) ? readQuest(record.customQuests.get(quest.id)) : null;
        if (record.completed.containsKey(quest.id) || (stored != null
                && (stored.doneAt > 0L || Quest.DONE.equals(stored.status())))) {
            preserveCompletedRewardSnapshot(quest, stored);
        }
        List<String> rewardProblems = com.minesystem.shop.ShopRules.settleAgentRewards(quest.rewards,
                stored == null ? List.of() : stored.rewards, com.minesystem.shop.ShopConfig.current().tiers);
        for (String problem : rewardProblems)
            com.mojang.logging.LogUtils.getLogger().info("[minesystem] quest {} reward dropped: {}", quest.id, problem);
        record.customQuests.put(quest.id, GSON.toJson(quest.toJson()));
        ledger.setDirty();
        reconcileFtb(player, false);
        operationResult(player, quest.id, true, "任务已保存");
        sync(player);
    }

    /** Completed quests retain the exact rewards that were accepted before completion. */
    static void preserveCompletedRewardSnapshot(Quest incoming, Quest stored) {
        if (incoming == null || stored == null) return;
        incoming.rewards.clear();
        for (Reward reward : stored.rewards) {
            if (reward != null) incoming.rewards.add(GSON.fromJson(GSON.toJson(reward), Reward.class));
        }
    }

    private static void sanitizeCardIds(Quest quest) {
        if (quest == null) return;
        java.util.LinkedHashSet<String> clean = new java.util.LinkedHashSet<>();
        if (quest.cardIds != null) {
            for (String raw : quest.cardIds) {
                if (raw == null) continue;
                String id = raw.strip();
                if (!id.isEmpty() && id.length() <= 64) clean.add(id);
                if (clean.size() >= 6) break;
            }
        }
        quest.cardIds = new ArrayList<>(clean);
    }

    /** Any archive trace reserves the id, even if one half of a hand-edited record was lost. */
    public static String archivedIdRefusal(QuestLedger.PlayerRecord record, String id) {
        if (id == null || id.isBlank()) return "任务标识无效";
        if (record != null && (record.archivedQuestDefinitions.containsKey(id)
                || record.archivedQuestDeletedAt.containsKey(id))) return "任务标识已永久归档，不能复用";
        return null;
    }

    /** Pure removal rule shared with the actual archive mutation and fixture tests. */
    public static String deletionRefusal(Quest quest, QuestLedger.PlayerRecord record,
                                         List<Quest> currentQuests, boolean fromPack) {
        if (quest == null || quest.id == null || quest.id.isBlank() || record == null)
            return "任务数据无法解析";
        String id = quest.id;
        String archived = archivedIdRefusal(record, id);
        if (archived != null) return archived;
        if (fromPack || QuestLine.isFromLine(quest) || !record.customQuests.containsKey(id))
            return "只能删除本人创建的自定义任务";
        if (!"ai".equals(quest.source) || hasSourceProvenance(quest))
            return "该任务包含整合包或外部来源，不能删除";
        if (record.completed.containsKey(id) || quest.doneAt > 0L || Quest.DONE.equals(quest.status()))
            return "已完成的任务不能删除";
        if (record.abandoned.getOrDefault(id, 0L) <= 0L)
            return "必须先由服务端确认放弃任务";
        if (currentQuests != null) {
            for (Quest dependent : currentQuests) {
                if (dependent == null || id.equals(dependent.id) || dependent.requires == null) continue;
                if (dependent.requires.contains(id)) return "其他任务仍以前置任务引用该任务";
            }
        }
        return null;
    }

    /** Applies exactly the checked deletion while leaving every lifecycle ledger map untouched. */
    public static boolean archiveAbandonedCustomQuest(QuestLedger.PlayerRecord record, Quest quest,
                                                       List<Quest> currentQuests, boolean fromPack,
                                                       long deletedAt) {
        if (deletionRefusal(quest, record, currentQuests, fromPack) != null) return false;
        String id = quest.id;
        record.customQuests.remove(id);
        record.archivedQuestDefinitions.put(id, GSON.toJson(quest.toJson()));
        record.archivedQuestDeletedAt.put(id, Math.max(1L, deletedAt));
        return true;
    }

    private static boolean hasSourceProvenance(Quest quest) {
        if (quest.steps != null) {
            for (Step step : quest.steps) {
                if (step != null && step.sourceId != null && !step.sourceId.isBlank()) return true;
            }
        }
        if (quest.rewards != null) {
            for (Reward reward : quest.rewards) {
                if (reward != null && reward.sourceId != null && !reward.sourceId.isBlank()) return true;
            }
        }
        return false;
    }

    private static boolean isPackQuestId(String id) {
        if (id == null) return false;
        for (QuestLine line : QuestLines.all().values()) {
            for (Quest known : line.namespaced()) if (id.equals(known.id)) return true;
        }
        return false;
    }

    private static void deleteAbandonedQuest(ServerPlayer player, QuestLedger ledger,
                                             QuestLedger.PlayerRecord record, String questId) {
        String id = questId == null ? "" : questId.trim();
        List<Quest> current = questsFor(player);
        Quest quest = null;
        for (Quest candidate : current) {
            if (candidate != null && id.equals(candidate.id)) { quest = candidate; break; }
        }
        boolean fromPack = isPackQuestId(id);
        String refusal = deletionRefusal(quest, record, current, fromPack);
        if (refusal != null) {
            operationResult(player, id, false, refusal, "remove");
            sync(player);
            return;
        }
        if (!archiveAbandonedCustomQuest(record, quest, current, fromPack, System.currentTimeMillis())) {
            operationResult(player, id, false, "任务状态已经变化，删除未执行", "remove");
            sync(player);
            return;
        }
        ledger.setDirty();
        operationResult(player, id, true, "任务定义已归档并删除", "remove");
        sync(player);
    }

    /** Why a quest may not be abandoned, or null when it is eligible. */
    public static String abandonmentRefusal(Quest quest, QuestLedger.PlayerRecord record,
                                           boolean fromPack) {
        if (quest == null || quest.id == null || quest.id.isBlank() || record == null)
            return "任务数据无法解析";
        if (fromPack || QuestLine.isFromLine(quest) || !record.customQuests.containsKey(quest.id))
            return "只能放弃本人创建的自定义任务";
        if (!"ai".equals(quest.source) || hasSourceProvenance(quest))
            return "该任务包含整合包或外部来源，不能放弃";
        if (record.completed.containsKey(quest.id) || quest.doneAt > 0L || Quest.DONE.equals(quest.status()))
            return "已完成的任务不能放弃";
        if (record.abandoned.containsKey(quest.id) || quest.isAbandoned())
            return "该任务已经放弃";
        return null;
    }

    /** Records an authorized abandonment while preserving its definition and progress history. */
    public static boolean abandonCustomQuest(QuestLedger.PlayerRecord record, Quest quest,
                                             boolean fromPack, long abandonedAt) {
        if (abandonmentRefusal(quest, record, fromPack) != null) return false;
        record.abandoned.put(quest.id, Math.max(1L, abandonedAt));
        return true;
    }

    /** Records abandonment without removing the quest definition or its progress history. */
    private static void abandon(ServerPlayer player, String questId) {
        if (questId == null || questId.isBlank()) {
            operationResult(player, "", false, "任务标识无效", "abandon");
            return;
        }
        Quest quest = find(player, questId);
        if (quest == null) {
            operationResult(player, questId, false, "任务不存在：" + questId, "abandon");
            return;
        }
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.record(player.getUUID());
        String refusal = abandonmentRefusal(quest, record, isPackQuestId(quest.id));
        if (refusal != null) {
            operationResult(player, quest.id, false, refusal, "abandon");
            sync(player);
            return;
        }
        if (!abandonCustomQuest(record, quest, isPackQuestId(quest.id), System.currentTimeMillis())) {
            operationResult(player, quest.id, false, "任务状态已经变化，放弃未执行", "abandon");
            sync(player);
            return;
        }
        ledger.setDirty();
        operationResult(player, quest.id, true, "任务已放弃", "abandon");
        sync(player);
    }
    static Quest readQuest(String json) {
        try {
            Quest quest = GSON.fromJson(json, Quest.class);
            if (quest == null) return null;
            if (quest.steps == null) quest.steps = new ArrayList<>();
            if (quest.requires == null) quest.requires = new ArrayList<>();
            if (quest.rewards == null) quest.rewards = new ArrayList<>();
            // Custom quests stored before 0.15.163 may still carry smelt/craft steps; the client
            // migrates its copy, and the definition checked here must agree with it.
            Step.migrateStoredTypes(quest.steps);
            return quest;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    // ---- talking back ------------------------------------------------------

    /** Sends the whole truth to one player. */
    public static void sync(ServerPlayer player) { sync(player, ""); }
    public static void sync(ServerPlayer player, String refreshId) {
        if (player == null || player.connection == null) return;
        try {
            QuestLedger ledger = QuestLedger.of(player.getServer());
            QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
            Map<String, Long> progress = record == null ? Map.of() : record.stepProgress;
            Map<String, String> completed = new LinkedHashMap<>();
            Map<String, String> paid = new LinkedHashMap<>();
            if (record != null) {
                for (Map.Entry<String, Long> entry : record.completed.entrySet()) {
                    completed.put(entry.getKey(), Long.toString(entry.getValue()));
                }
                for (Map.Entry<String, Long> entry : record.paidRewards.entrySet()) {
                    paid.put(entry.getKey(), Long.toString(entry.getValue()));
                }
            }
            AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                    QuestSyncPacket.of(questsFor(player), progress, completed, paid, refreshId,
                            record == null ? Map.of() : record.completionActors));
        } catch (Throwable t) {
            // A sync that fails is recovered on the next one; it must not break the turn.
        }
    }

    private static void deny(ServerPlayer player, String questId, String stepId, String reason) {
        operationResult(player, questId, false, reason);
        sync(player);
    }

    private static void result(ServerPlayer player, String questId, String rewardId,
                               boolean ok, String reason) {
        if (player == null || player.connection == null) return;
        try {
            AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                    new RewardResultPacket(questId, rewardId, ok, reason));
        } catch (Throwable ignored) {
            // Nothing to do about a message that could not be delivered.
        }
    }

    // ---- helpers -----------------------------------------------------------

    private static boolean hasItems(ServerPlayer player, String target, int amount) {
        return Targets.countItems(player, target) >= amount;
    }

    /** The ledger's view of one player, for the join path and for tools. */
    public static QuestLedger.PlayerRecord recordOf(UUID player, net.minecraft.server.MinecraftServer server) {
        return server == null ? null : QuestLedger.of(server).peek(player);
    }

    /** A JSON summary of a player's progress, for the server-side command. */
    public static JsonObject summary(ServerPlayer player) {
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
        JsonObject obj = new JsonObject();
        obj.addProperty("quests", questsFor(player).size());
        obj.addProperty("completed", record == null ? 0 : record.completed.size());
        obj.addProperty("paid", record == null ? 0 : record.paidRewards.size());
        obj.addProperty("custom", record == null ? 0 : record.customQuests.size());
        return obj;
    }
}