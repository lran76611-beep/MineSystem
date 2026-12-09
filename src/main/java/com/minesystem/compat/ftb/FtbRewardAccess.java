package com.minesystem.compat.ftb;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.tasks.Quest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.ModList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Optional, read-only access: FTB alone performs its own reward claims. */
public final class FtbRewardAccess {
    private FtbRewardAccess() {}
    private static long nextWarning;
    public enum Status { UNKNOWN, LOCKED, READY, CLAIMED, BLOCKED, UNMAPPED }
    public record Snapshot(Boolean completed, Boolean unlocked, Map<String, Status> rewards, Boolean unclaimed) {
        public Snapshot(Boolean completed, Boolean unlocked, Map<String, Status> rewards) {
            this(completed, unlocked, rewards, null);
        }
    }
    public static boolean installed() {
        try {
            return ModList.get() != null && ModList.get().isLoaded("ftbquests");
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static Status status(String claimType, boolean blocked) {
        if ("CLAIMED".equals(claimType)) return Status.CLAIMED;
        if (blocked) return Status.BLOCKED;
        return "CAN_CLAIM".equals(claimType) ? Status.READY
                : "CANT_CLAIM".equals(claimType) ? Status.LOCKED : Status.UNKNOWN;
    }
    public static Snapshot read(ServerPlayer player, BaseGoal goal) {
        if (player == null || goal == null || goal.ftbQuestId == null || goal.ftbQuestId.isBlank() || !installed())
            return new Snapshot(null, null, Map.of());
        try {
            return FtbQuestApi.read(player, goal);
        } catch (RuntimeException | LinkageError unavailable) {
            long now = System.currentTimeMillis();
            if (now >= nextWarning) {
                nextWarning = now + 60_000;
                com.mojang.logging.LogUtils.getLogger().warn(
                        "[minesystem] FTB goal snapshot failed for {}", goal.ftbQuestId, unavailable);
            }
            return new Snapshot(null, null, Map.of());
        }
    }
    public static boolean completion(boolean done, boolean noRewards, boolean ready, boolean claimed) {
        return done;
    }
    public static String message(Status status, String title) {
        return switch (status) {
            case READY -> "可前往 FTB 任务书领取「" + title + "」的对应奖励。";
            case CLAIMED -> "「" + title + "」的对应奖励已在 FTB 领取。";
            case LOCKED -> "未完成「" + title + "」。";
            case BLOCKED -> "「" + title + "」的 FTB 奖励当前不可领取，请查看任务书。";
            case UNMAPPED -> "当前由 FTB 管理奖励；此项没有对应的 FTB 奖励，系统不会直接发放。";
            case UNKNOWN -> "暂时无法确认「" + title + "」的领取状态，请前往 FTB 任务书查看。";
        };
    }
    public static String questMessage(ServerPlayer player, Quest quest) {
        var set = GoalRegistry.all().get(quest.goalSetId);
        BaseGoal goal = set == null ? null : set.node(quest.goalId);
        if (goal == null || goal.ftbQuestId == null || goal.ftbQuestId.isBlank())
            return message(Status.UNMAPPED, quest.title);
        Snapshot snapshot = read(player, goal);
        Status status = snapshot.rewards().containsValue(Status.READY) ? Status.READY
                : !snapshot.rewards().isEmpty() && snapshot.rewards().values().stream().allMatch(s -> s == Status.CLAIMED)
                ? Status.CLAIMED : Boolean.FALSE.equals(snapshot.completed()) ? Status.LOCKED : Status.UNKNOWN;
        return message(status, goal.title);
    }
}
