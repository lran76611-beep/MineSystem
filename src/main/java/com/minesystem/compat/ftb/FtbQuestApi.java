package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Native FTB references and reflective task access stay inside this optional boundary. */
final class FtbQuestApi {
    private FtbQuestApi() {}

    static FtbRewardAccess.Snapshot read(ServerPlayer player, BaseGoal goal) {
        var file = dev.ftb.mods.ftbquests.quest.ServerQuestFile.INSTANCE;
        if (file == null) return new FtbRewardAccess.Snapshot(null, null, Map.of());
        var quest = file.getQuest(Long.parseUnsignedLong(FtbStepBinding.normalizeId(goal.ftbQuestId), 16));
        var team = dev.ftb.mods.ftbquests.quest.TeamData.get(player);
        if (quest == null || team == null) return new FtbRewardAccess.Snapshot(null, null, Map.of());

        // Completion is authoritative and is read before rewards. A reward traversal failure must
        // not erase completion or unlock knowledge.
        boolean completed = team.isCompleted(quest);
        boolean unlocked = team.canStartTasks(quest);
        Map<String, FtbRewardAccess.Status> rewards = new LinkedHashMap<>();
        try {
            if (goal.rewards != null) for (var reward : goal.rewards) {
                if (reward == null || reward.id == null) continue;
                var status = FtbRewardAccess.Status.UNMAPPED;
                String rewardId = FtbStepBinding.normalizeId(reward.sourceId);
                if (rewardId != null) {
                    var original = file.getReward(Long.parseUnsignedLong(rewardId, 16));
                    if (original != null && original.getQuest() == quest) {
                        var claim = team.getClaimType(player.getUUID(), original);
                        status = FtbRewardAccess.status(claim == null ? null : claim.name(),
                                team.isRewardBlocked(original));
                    }
                }
                rewards.put(reward.id, status);
            }
        } catch (RuntimeException | LinkageError malformedRewardData) {
            rewards.clear();
            if (goal.rewards != null) for (var reward : goal.rewards)
                if (reward != null && reward.id != null)
                    rewards.put(reward.id, FtbRewardAccess.Status.UNKNOWN);
        }

        Boolean unclaimed = null;
        try {
            boolean anyNativeUnclaimed = false;
            var nativeRewards = quest.getRewards();
            if (nativeRewards != null) {
                for (var original : nativeRewards) {
                    if (original == null || team.isRewardBlocked(original)) continue;
                    var claim = team.getClaimType(player.getUUID(), original);
                    if (claim != null && "CAN_CLAIM".equals(claim.name())) {
                        anyNativeUnclaimed = true;
                        break;
                    }
                }
            }
            unclaimed = completed && anyNativeUnclaimed;
        } catch (RuntimeException | LinkageError unavailableNativeRewards) {
            unclaimed = null;
        }

        return new FtbRewardAccess.Snapshot(completed, unlocked, rewards, unclaimed);
    }

    static FtbCompletionAccess.Snapshot readCompletion(ServerPlayer player, BaseGoal goal,
                                                        Collection<String> taskIds) {
        var file = dev.ftb.mods.ftbquests.quest.ServerQuestFile.INSTANCE;
        if (file == null) return FtbCompletionAccess.Snapshot.unknown();
        var quest = file.getQuest(Long.parseUnsignedLong(FtbStepBinding.normalizeId(goal.ftbQuestId), 16));
        var team = dev.ftb.mods.ftbquests.quest.TeamData.get(player);
        if (quest == null || team == null) return FtbCompletionAccess.Snapshot.unknown();
        boolean completed = team.isCompleted(quest);
        boolean unlocked = team.canStartTasks(quest);
        Map<String, Boolean> tasks = new LinkedHashMap<>();
        if (taskIds != null) for (String rawId : taskIds) {
            String id = FtbStepBinding.normalizeId(rawId);
            if (id == null) continue;
            long nativeId = Long.parseUnsignedLong(id, 16);
            Object task = invoke(file, "getTask", new Class<?>[]{long.class}, nativeId);
            if (task == null) {
                tasks.put(id, null);
                continue;
            }
            Object owner = invoke(task, "getQuest", new Class<?>[0]);
            if (owner != quest || !FtbCompletionAccess.checkmarkTypeIfAvailable(task)) {
                tasks.put(id, null);
                continue;
            }
            Object done = invokeAssignable(team, "isCompleted", task);
            tasks.put(id, done instanceof Boolean value ? value : null);
        }
        return new FtbCompletionAccess.Snapshot(completed, unlocked, tasks);
    }

    private static Object invokeAssignable(Object receiver, String name, Object argument) {
        for (Method method : receiver.getClass().getMethods()) {
            if (!name.equals(method.getName()) || method.getParameterCount() != 1
                    || !method.getParameterTypes()[0].isAssignableFrom(argument.getClass())) continue;
            try {
                return method.invoke(receiver, argument);
            } catch (IllegalAccessException | InvocationTargetException failure) {
                throw propagate(failure);
            }
        }
        throw new IllegalStateException("Optional FTB method unavailable: " + name);
    }

    private static Object invoke(Object receiver, String name, Class<?>[] parameterTypes, Object... args) {
        try {
            return receiver.getClass().getMethod(name, parameterTypes).invoke(receiver, args);
        } catch (ReflectiveOperationException failure) {
            throw propagate(failure);
        }
    }

    private static RuntimeException propagate(ReflectiveOperationException failure) {
        Throwable cause = failure instanceof InvocationTargetException invocation
                ? invocation.getCause() : failure;
        if (cause instanceof LinkageError linkage) throw linkage;
        if (cause instanceof RuntimeException runtime) throw runtime;
        return new IllegalStateException("Optional FTB API access failed", cause);
    }

}
