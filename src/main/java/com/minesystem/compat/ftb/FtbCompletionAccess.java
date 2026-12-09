package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Optional read-only FTB completion snapshots and the pure decision seam used by reconciliation. */
public final class FtbCompletionAccess {
    public record Snapshot(Boolean completed, Boolean unlocked, Map<String, Boolean> tasks) {
        public Snapshot {
            tasks = tasks == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(tasks));
        }
        public static Snapshot unknown() { return new Snapshot(null, null, Map.of()); }
    }

    private static long nextWarning;

    private FtbCompletionAccess() {}

    /** One native quest read batches all requested task ids for this linked goal. */
    public static Snapshot read(ServerPlayer player, BaseGoal goal, Collection<String> taskIds) {
        if (player == null || goal == null || FtbStepBinding.normalizeId(goal.ftbQuestId) == null)
            return Snapshot.unknown();
        try {
            if (!FtbRewardAccess.installed()) return Snapshot.unknown();
            return FtbQuestApi.readCompletion(player, goal, taskIds);
        } catch (RuntimeException | LinkageError unavailable) {
            long now = System.currentTimeMillis();
            if (now >= nextWarning) {
                nextWarning = now + 60_000;
                com.mojang.logging.LogUtils.getLogger().warn(
                        "[minesystem] FTB completion read failed for {}", goal.ftbQuestId, unavailable);
            }
            return Snapshot.unknown();
        }
    }

    /** Kept free of native class references so optional type checks can be exercised offline. */
    static boolean checkmarkTypeIfAvailable(Object task) {
        if (task == null) return false;
        try {
            Object type = task.getClass().getMethod("getType").invoke(task);
            if (type == null) return false;
            Object id = type.getClass().getMethod("getTypeId").invoke(type);
            return id != null && "ftbquests:checkmark".equals(id.toString());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** True only for affirmative native evidence and an affirmative native unlocked state. */
    public static boolean satisfied(FtbStepBinding.Binding binding, Snapshot snapshot) {
        if (binding == null || snapshot == null || !Boolean.TRUE.equals(snapshot.unlocked())) return false;
        Boolean done = binding.kind() == FtbStepBinding.Kind.QUEST
                ? snapshot.completed() : snapshot.tasks().get(binding.taskId());
        return Boolean.TRUE.equals(done);
    }

    /**
     * Pure step-selection seam used by the live server reconciliation pass. A completed whole
     * quest satisfies only an explicit ftb_quest binding; it never fabricates missing task evidence.
     */
    public static List<Step> completedSteps(Quest quest, GoalSet set, Snapshot snapshot) {
        return completedSteps(quest, set, null, snapshot);
    }

    /**
     * Multi-node variant: restricts matching to steps bound to {@code nativeQuestId} (when non-null),
     * preventing a completed snapshot of one FTB quest from satisfying a sibling step bound to another.
     */
    public static List<Step> completedSteps(Quest quest, GoalSet set, String nativeQuestId, Snapshot snapshot) {
        if (quest == null || quest.steps == null || set == null || snapshot == null
                || !Boolean.TRUE.equals(snapshot.unlocked())) return List.of();
        String expectedQuestId = nativeQuestId == null ? null : FtbStepBinding.normalizeId(nativeQuestId);
        List<Step> result = new ArrayList<>();
        for (Step step : quest.steps) {
            if (step == null || step.isDone()) continue;
            FtbStepBinding.Binding binding = FtbStepBinding.binding(quest, step, set);
            if (binding == null) continue;
            if (expectedQuestId != null && !expectedQuestId.equals(binding.questId())) continue;
            if (satisfied(binding, snapshot)) result.add(step);
        }
        return List.copyOf(result);
    }

}
