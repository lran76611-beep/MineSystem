package com.minesystem.server;

import com.minesystem.compat.ftb.FtbRewardAccess;
import com.minesystem.goals.*;
import com.minesystem.net.*;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;

/** Independent goal authority: guiding tasks never satisfy a goal by themselves. */
public final class GoalAuthority {
    private GoalAuthority() {}

    public static boolean advance(GoalProgress state, GoalSet set, BaseGoal goal,
                                  String conditionKey, long value, boolean manual) {
        if (goal == null || (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank())
                || state.isCompleted(goal.id) || !state.available(set).contains(goal)) return false;
        for (var condition : goal.conditions()) {
            if (!condition.key().equals(conditionKey) || condition.isManual() != manual) continue;
            long next = manual ? condition.conditionAmount()
                    : Math.min(condition.conditionAmount(), Math.max(state.progressOf(goal.id, condition), Math.max(0, value)));
            state.setProgress(goal.id, condition, next);
            if (state.conditionsMet(goal.id, goal)) {
                state.complete(goal.id);
                if (goal.branch != null && !goal.branch.isBlank()) state.chooseBranch(goal.branch, goal.id);
            }
            return true;
        }
        return false;
    }

    public static void handle(ServerPlayer player, GoalRequestPacket request) {
        GoalSet set = GoalRegistry.find(request.setId());
        if (set == null) {
            String reason = GoalRegistry.all().containsKey(request.setId())
                    ? "目标线依赖的模组未加载：" + request.setId()
                    : "服务端没有目标集：" + request.setId();
            if ("claim".equals(request.action()))
                rewardResult(player, request.setId(), request.nodeId(), request.key(), false, reason);
            else operationResult(player, request.setId(), false, reason,
                    "activate".equals(request.action()) ? "activate" : "");
            return;
        }
        if ("activate".equals(request.action()) && !GoalRegistry.modsPresent(set.requiresMod)) {
            operationResult(player, set.id, false, "目标线依赖的模组未加载。", "activate");
            return;
        }
        QuestLedger ledger = QuestLedger.of(player.getServer());
        boolean readOnly = "view".equals(request.action());
        boolean activation = "activate".equals(request.action());
        QuestLedger.PlayerRecord record = readOnly ? ledger.peek(player.getUUID()) : ledger.record(player.getUUID());
        String saved = record == null ? null : record.goalStates.get(set.id);
        GoalProgress progress = saved == null ? new GoalProgress(set.id)
                : GoalProgress.fromJson(JsonParser.parseString(saved).getAsJsonObject());
        if (activation && !set.id.equals(record.activeGoalSet)) {
            record.activeGoalSet = set.id;
            ledger.setDirty();
        }
        boolean ftb = FtbRewardAccess.installed();
        JsonObject external = new JsonObject();
        JsonObject ftbCompleted = new JsonObject();
        JsonObject ftbUnlocked = new JsonObject();
        JsonObject ftbUnclaimed = new JsonObject();
        if (ftb) {
            for (BaseGoal node : set.nodes) {
                if (node.ftbQuestId == null || node.ftbQuestId.isBlank()) continue;
                var snapshot = FtbRewardAccess.read(player, node);
                if (snapshot.unlocked() != null) ftbUnlocked.addProperty(node.id, snapshot.unlocked());
                if (snapshot.unclaimed() != null) ftbUnclaimed.addProperty(node.id, snapshot.unclaimed());
                if (snapshot.completed() != null) {
                    if (snapshot.completed()) {
                        progress.complete(node.id);
                        ftbCompleted.addProperty(node.id, true);
                    } else {
                        progress.completed.remove(node.id);
                        ftbCompleted.addProperty(node.id, false);
                    }
                }
                for (var reward : node.rewards) external.addProperty(node.id + "/" + reward.id,
                        snapshot.rewards().getOrDefault(reward.id, FtbRewardAccess.Status.UNKNOWN).name());
            }
        }
        if ("migrate".equals(request.action())) {
            migrate(record, set, request.key());
            String migrated = record.goalStates.get(set.id);
            progress = migrated == null ? new GoalProgress(set.id)
                    : GoalProgress.fromJson(JsonParser.parseString(migrated).getAsJsonObject());
        } else if (!activation && !readOnly && !"sync".equals(request.action())) {
            BaseGoal goal = set.node(request.nodeId());
            if (goal == null) {
                if ("claim".equals(request.action()))
                    rewardResult(player, set.id, request.nodeId(), request.key(), false,
                            "目标不存在：" + request.nodeId());
                else operationResult(player, set.id, false, "目标不存在：" + request.nodeId());
            } else if (!GoalRegistry.modsPresent(goal.requiresMod)) {
                if ("claim".equals(request.action()))
                    rewardResult(player, set.id, goal.id, request.key(), false, "目标依赖的模组未加载。");
                else operationResult(player, set.id, false, "目标依赖的模组未加载。");
            } else switch (request.action()) {
                case "branch" -> {
                    String chosen = progress.chosen(request.key());
                    boolean valid = request.key() != null && request.key().equals(goal.branch)
                            && (chosen == null || chosen.equals(goal.id))
                            && progress.branchOptions(set, request.key()).contains(goal);
                    if (valid) {
                        progress.chooseBranch(request.key(), goal.id);
                        operationResult(player, set.id, true, "分支选择已保存：" + goal.title);
                    } else operationResult(player, set.id, false, "分支选择无效、已锁定或此前已选了另一条路线。");
                }
                case "progress", "confirm" -> {
                    boolean confirmation = "confirm".equals(request.action());
                    BaseGoal.Completion condition = goal.conditions().stream()
                            .filter(candidate -> candidate.key().equals(request.key())).findFirst().orElse(null);
                    if (!confirmation && (condition == null
                            || com.minesystem.conditions.ConditionEngine.wantsEvent(condition.type))) {
                        operationResult(player, set.id, false, "该进度由服务端游戏事件记录。");
                        break;
                    }
                    boolean wasCompleted = progress.isCompleted(goal.id);
                    boolean advanced = advance(progress, set, goal, request.key(), request.value(), confirmation);
                    if (advanced && progress.isCompleted(goal.id)) {
                        if (!wasCompleted) progress.recordCompletionActor(goal.id, QuestAuthority.completionActor(player));
                        settleRewards(player, ledger, progress, goal);
                    } else if (!advanced) operationResult(player, set.id, false, "目标当前不可推进或条件无效。");
                }
                case "claim" -> claimGoalReward(player, goal, request.key(), progress);
                default -> operationResult(player, set.id, false, "未知目标操作：" + request.action());
            }
        }
        String updated = progress.toJson().toString();
        if (!readOnly && !activation && !updated.equals(saved)) {
            record.goalStates.put(set.id, updated);
            ledger.setDirty();
        }
        JsonObject reply = new JsonObject();
        reply.addProperty("ftb", ftb);
        reply.add("progress", progress.toJson());
        reply.add("external", external);
        reply.add("ftbCompleted", ftbCompleted);
        reply.add("ftbUnlocked", ftbUnlocked);
        reply.add("ftbUnclaimed", ftbUnclaimed);
        for (GoalSyncPacket fragment : GoalSyncPacket.split(set.id, reply.toString()))
            AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), fragment);
        if (activation) operationResult(player, set.id, true, "目标线已通过服务端校验。", "activate");
    }

    /** Credits one real gameplay event to this player's explicitly activated server goal set only. */
    public static boolean gameplayEvent(ServerPlayer player, Object event) {
        if (player == null || event == null || player.getServer() == null) return false;
        QuestLedger ledger = QuestLedger.of(player.getServer());
        QuestLedger.PlayerRecord record = ledger.peek(player.getUUID());
        if (record == null || record.activeGoalSet == null || record.activeGoalSet.isBlank()) return false;
        GoalSet set = GoalRegistry.find(record.activeGoalSet);
        if (set == null || !GoalRegistry.modsPresent(set.requiresMod)) return false;
        String saved = record.goalStates.get(set.id);
        GoalProgress progress;
        if (saved == null || saved.isBlank()) {
            progress = new GoalProgress(set.id);
        } else {
            try {
                progress = GoalProgress.fromJson(JsonParser.parseString(saved).getAsJsonObject());
            } catch (RuntimeException malformed) {
                return false;
            }
        }
        if (!set.id.equals(progress.goalSetId)) return false;
        boolean changed = false;
        for (BaseGoal goal : progress.available(set)) {
            if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) continue;
            if (!GoalRegistry.modsPresent(goal.requiresMod)) continue;
            for (BaseGoal.Completion condition : goal.conditions()) {
                if (!condition.isObjective()
                        || !com.minesystem.conditions.ConditionEngine.wantsEvent(condition.type)) continue;
                long credited = com.minesystem.conditions.ConditionEngine.credited(
                        condition.type, condition.target, event, player);
                if (credited <= 0) continue;
                long stored = progress.progressOf(goal.id, condition);
                long next = com.minesystem.conditions.ConditionEngine.merge(
                        condition.type, stored, 0, credited);
                if (next <= stored) continue;
                boolean wasCompleted = progress.isCompleted(goal.id);
                if (!advance(progress, set, goal, condition.key(), next, false)) continue;
                changed = true;
                if (!wasCompleted && progress.isCompleted(goal.id)) {
                    progress.recordCompletionActor(goal.id, QuestAuthority.completionActor(player));
                    settleRewards(player, ledger, progress, goal);
                }
            }
        }
        if (changed) {
            record.goalStates.put(set.id, progress.toJson().toString());
            ledger.setDirty();
        }
        return changed;
    }

    private static void claimGoalReward(ServerPlayer player, BaseGoal goal, String rewardId,
                                        GoalProgress progress) {
        if (goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) {
            rewardResult(player, progress.goalSetId, goal.id, rewardId, false,
                    "FTB 奖励由 FTB Quests 管理，请在任务书中领取。");
            return;
        }
        com.minesystem.tasks.Reward reward = goal.rewards == null ? null : goal.rewards.stream()
                .filter(candidate -> candidate.id.equals(rewardId)).findFirst().orElse(null);
        if (reward == null) {
            rewardResult(player, progress.goalSetId, goal.id, rewardId, false, "目标没有这个奖励。");
        } else if (!progress.isCompleted(goal.id)) {
            rewardResult(player, progress.goalSetId, goal.id, reward.id, false, "服务端尚未确认目标完成，奖励未发放。");
        } else if (progress.isRewardClaimed(goal.id, reward.id)) {
            rewardResult(player, progress.goalSetId, goal.id, reward.id, false, "该奖励已经发放过了。");
        } else {
            ServerRewards.Outcome result = ServerRewards.grant(player, reward);
            boolean paid = result == ServerRewards.Outcome.GRANTED || result == ServerRewards.Outcome.SETTLED;
            if (paid) progress.markRewardClaimed(goal.id, reward.id);
            rewardResult(player, progress.goalSetId, goal.id, reward.id, paid, ServerRewards.explain(result));
        }
    }

    private static void operationResult(ServerPlayer player, String id, boolean success, String reason) {
        operationResult(player, id, success, reason, "");
    }
    private static void operationResult(ServerPlayer player, String id, boolean success, String reason, String operation) {
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new QuestOperationResultPacket(id, success, reason, operation));
    }

    private static void settleRewards(ServerPlayer player, QuestLedger ledger,
                                      GoalProgress progress, BaseGoal goal) {
        settle(progress, goal, reward -> {
            var result = ServerRewards.grant(player, reward);
            boolean paid = result == ServerRewards.Outcome.GRANTED || result == ServerRewards.Outcome.SETTLED;
            if (!reward.isText() || !paid) rewardResult(player, progress.goalSetId, goal.id, reward.id, paid, ServerRewards.explain(result));
            return result;
        });
        ledger.setDirty();
    }

    static void settle(GoalProgress progress, BaseGoal goal,
                       java.util.function.Function<com.minesystem.tasks.Reward, ServerRewards.Outcome> payer) {
        if (!progress.isCompleted(goal.id) || goal.ftbQuestId != null && !goal.ftbQuestId.isBlank()) return;
        for (var reward : goal.rewards) {
            if (progress.isRewardClaimed(goal.id, reward.id)) continue;
            var result = payer.apply(reward);
            if (result == ServerRewards.Outcome.GRANTED || result == ServerRewards.Outcome.SETTLED)
                progress.markRewardClaimed(goal.id, reward.id);
        }
    }

    private static void rewardResult(ServerPlayer player, String setId, String goal, String reward, boolean paid, String reason) {
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new RewardResultPacket(goal, reward, paid, reason, setId));
    }
    private static void notice(ServerPlayer player, String message) {
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                new QuestOperationResultPacket("", true, message));
    }
    /** Imports legacy local progress, filtered against the current independent goal definition. */
    private static void migrate(QuestLedger.PlayerRecord record, GoalSet set, String raw) {
        if (record == null || set == null || raw == null || raw.isBlank()) return;
        try {
            GoalProgress incoming = GoalProgress.fromJson(JsonParser.parseString(raw).getAsJsonObject());
            if (!set.id.equals(incoming.goalSetId)) return;
            java.util.Set<String> nodes = new java.util.HashSet<>();
            for (BaseGoal goal : set.nodes)
                if (goal.ftbQuestId == null || goal.ftbQuestId.isBlank()) nodes.add(goal.id);
            String existing = record.goalStates.get(set.id);
            GoalProgress current = existing == null ? new GoalProgress(set.id)
                    : GoalProgress.fromJson(JsonParser.parseString(existing).getAsJsonObject());
            for (String id : incoming.completed) if (nodes.contains(id)) current.completed.add(id);
            for (var entry : incoming.progress.entrySet()) {
                int split = entry.getKey().indexOf('#');
                if (split <= 0 || !nodes.contains(entry.getKey().substring(0, split))) continue;
                BaseGoal goal = set.node(entry.getKey().substring(0, split));
                boolean valid = goal != null && goal.conditions().stream().anyMatch(condition ->
                        entry.getKey().equals(GoalProgress.conditionKey(goal.id, condition)));
                if (valid) current.progress.merge(entry.getKey(), Math.max(0L, entry.getValue()), Math::max);
            }
            for (var entry : incoming.chosenBranches.entrySet())
                if (nodes.contains(entry.getValue())) current.chosenBranches.putIfAbsent(entry.getKey(), entry.getValue());
            for (String key : incoming.claimedRewards) {
                int split = key.indexOf('/');
                if (split <= 0 || !nodes.contains(key.substring(0, split))) continue;
                BaseGoal goal = set.node(key.substring(0, split));
                if (goal != null && goal.rewards.stream().anyMatch(reward -> key.equals(goal.id + "/" + reward.id)))
                    current.claimedRewards.add(key);
            }
            record.goalStates.put(set.id, current.toJson().toString());
        } catch (RuntimeException ignored) {
            // An invalid legacy snapshot cannot alter the server ledger.
        }
    }
}
