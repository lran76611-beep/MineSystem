package com.minesystem.goals;

import com.minesystem.compat.ftb.FtbRewardAccess;
import com.minesystem.tasks.Reward;
import java.util.function.Function;

/** Presentation keeps finishing an objective separate from collecting its rewards. */
public final class GoalPresentation {
    private GoalPresentation() {}

    /** The three player-facing views of a goal line. */
    public enum Tab {
        UNCLAIMED("unclaimed"),
        INCOMPLETE("incomplete"),
        COMPLETED("completed");

        private final String id;

        Tab(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static Tab fromId(String id) {
            if (id == null) return null;
            for (Tab tab : values()) {
                if (tab.id.equalsIgnoreCase(id.trim())) return tab;
            }
            return null;
        }
    }

    public static boolean unclaimed(BaseGoal goal, GoalProgress progress,
                                    Function<Reward, FtbRewardAccess.Status> external) {
        return unclaimed(goal, progress, external, null);
    }

    /**
     * Authoritative unclaimed-reward check. When {@code nativeFtbUnclaimed} is provided by the live
     * FTB Quests server snapshot, it covers every native reward attached to the FTB quest (even any
     * reward not represented in {@code goal.rewards}).
     */
    public static boolean unclaimed(BaseGoal goal, GoalProgress progress,
                                    Function<Reward, FtbRewardAccess.Status> external,
                                    Boolean nativeFtbUnclaimed) {
        if (goal == null || progress == null || !progress.isCompleted(goal.id)) return false;
        boolean imported = goal.ftbQuestId != null && !goal.ftbQuestId.isBlank();
        if (imported && Boolean.TRUE.equals(nativeFtbUnclaimed)) return true;
        for (Reward reward : goal.rewards) {
            if (imported) {
                FtbRewardAccess.Status status = externalStatus(external, reward);
                // BLOCKED proves that the reward remains outstanding even though FTB currently
                // prevents the player from collecting it. UNKNOWN is deliberately not enough.
                if (status == FtbRewardAccess.Status.READY || status == FtbRewardAccess.Status.BLOCKED)
                    return true;
            } else if (!reward.isText() && !progress.isRewardClaimed(goal.id, reward.id)) {
                return true;
            }
        }
        return false;
    }

    /** Whether an imported completed goal has a state that still needs synchronization. */
    public static boolean syncing(BaseGoal goal, GoalProgress progress,
                                  Function<Reward, FtbRewardAccess.Status> external) {
        if (goal == null || progress == null || !progress.isCompleted(goal.id)
                || goal.ftbQuestId == null || goal.ftbQuestId.isBlank()) return false;
        for (Reward reward : goal.rewards) {
            if (externalStatus(external, reward) == FtbRewardAccess.Status.UNKNOWN) return true;
        }
        return false;
    }

    /** Assigns a completed goal to a tab without turning UNKNOWN into an unclaimed state. */
    public static Tab tabFor(BaseGoal goal, GoalProgress progress,
                             Function<Reward, FtbRewardAccess.Status> external) {
        return tabFor(goal, progress, external, null);
    }

    public static Tab tabFor(BaseGoal goal, GoalProgress progress,
                             Function<Reward, FtbRewardAccess.Status> external,
                             Boolean nativeFtbUnclaimed) {
        if (goal == null || progress == null || !progress.isCompleted(goal.id)) return Tab.INCOMPLETE;
        return unclaimed(goal, progress, external, nativeFtbUnclaimed) ? Tab.UNCLAIMED : Tab.COMPLETED;
    }

    /** Whether the goal belongs to the requested player-facing tab. */
    public static boolean inTab(BaseGoal goal, GoalProgress progress, Tab tab,
                                Function<Reward, FtbRewardAccess.Status> external) {
        return inTab(goal, progress, tab, external, null);
    }

    public static boolean inTab(BaseGoal goal, GoalProgress progress, Tab tab,
                                Function<Reward, FtbRewardAccess.Status> external,
                                Boolean nativeFtbUnclaimed) {
        return tab != null && tab == tabFor(goal, progress, external, nativeFtbUnclaimed);
    }

    /** A stable player-facing label for the three goal views. */
    public static String tabLabel(Tab tab) {
        if (tab == null) return "";
        return switch (tab) {
            case UNCLAIMED -> t("minesystem.goals.tab.unclaimed");
            case INCOMPLETE -> t("minesystem.goals.tab.incomplete");
            case COMPLETED -> t("minesystem.goals.tab.completed");
        };
    }


    private static FtbRewardAccess.Status externalStatus(
            Function<Reward, FtbRewardAccess.Status> external, Reward reward) {
        if (external == null || reward == null) return FtbRewardAccess.Status.UNKNOWN;
        FtbRewardAccess.Status status = external.apply(reward);
        return status == null ? FtbRewardAccess.Status.UNKNOWN : status;
    }

    public static String nodeClass(boolean done, boolean unclaimed, boolean open) {
        return done ? (unclaimed ? "node unclaimed" : "node done")
                : open ? "node available" : "node locked";
    }

    public static String label(boolean done, boolean unclaimed) {
        return label(done, unclaimed, false);
    }

    public static String label(boolean done, boolean unclaimed, boolean syncing) {
        if (!done) return t("minesystem.goals.state.incomplete");
        if (syncing) return t("minesystem.goals.state.syncing");
        return unclaimed ? t("minesystem.goals.state.unclaimed") : t("minesystem.goals.state.done");
    }

    public static String rewardLabel(boolean imported, FtbRewardAccess.Status status,
                                     boolean done, boolean paid, boolean textOnly) {
        if (!done) return t("minesystem.goals.state.incomplete");
        if (!imported) return t(paid ? "minesystem.goals.reward.paid"
                : textOnly ? "minesystem.goals.state.done" : "minesystem.goals.reward.unclaimed");
        if (status == null) status = FtbRewardAccess.Status.UNKNOWN;
        return switch (status) {
            case READY -> t("minesystem.goals.reward.ftbReady");
            case CLAIMED -> t("minesystem.goals.reward.claimed");
            case BLOCKED -> t("minesystem.goals.reward.ftbBlocked");
            case LOCKED -> t("minesystem.goals.reward.ftbLocked");
            case UNMAPPED -> t("minesystem.goals.reward.ftbUnmapped");
            case UNKNOWN -> t("minesystem.goals.state.syncing");
        };
    }

    /** Player-facing hint text without the importer-only native-binding data shown to the model. */
    public static String playerHint(String taskHints) {
        if (taskHints == null || taskHints.isBlank()) return "";
        String text = com.minesystem.knowledge.ReceiptText.withoutPhrase(taskHints,
                "minesystem.ftb.import.wholeQuestBinding", "\\{[^{}]*\\}");
        return com.minesystem.knowledge.ReceiptText.withoutPhrase(text,
                "minesystem.ftb.import.checkmarkTasks", "[0-9A-Fa-f]+(?:,[0-9A-Fa-f]+)*");
    }

    /** Goal-page wording in the game's language, bundled English as the fallback (see ReceiptText). */
    static String t(String key, Object... args) {
        return com.minesystem.knowledge.ReceiptText.t(key, args);
    }
}
