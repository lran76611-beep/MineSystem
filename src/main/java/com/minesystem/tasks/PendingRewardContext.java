package com.minesystem.tasks;

import java.util.List;

/** Bounded facts for ordinary turns; settlements do not start model requests. */
public final class PendingRewardContext {
    private PendingRewardContext() {}

    public static String describe(List<Quest> quests, boolean synchronizedWithServer) {
        if (!synchronizedWithServer || quests == null) return "";
        StringBuilder rows = new StringBuilder();
        int count = 0;
        for (Quest quest : quests) {
            if (quest == null || quest.doneAt <= 0 || !Quest.DONE.equals(quest.status())
                    || quest.pendingRewards().isEmpty()) continue;
            count++;
            if (count <= 5) {
                String title = quest.title == null || quest.title.isBlank() ? "未命名任务" : quest.title;
                title = title.replace('\n', ' ').replace('\r', ' ');
                if (title.length() > 100) title = title.substring(0, 100) + "…";
                rows.append("- ").append(title).append("：已完成，仍有待领取奖励\n");
            }
        }
        if (count == 0) return "";
        if (count > 5) rows.append("另有 ").append(count - 5).append(" 项，请查看任务面板。\n");
        // Facts only: which quests still hold rewards. When to mention them is the model's call.
        return "待领奖励（服务端确认，本模组任务，不含 FTB 任务书）：\n" + rows;
    }
}
