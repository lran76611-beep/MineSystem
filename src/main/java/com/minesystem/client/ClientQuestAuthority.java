package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CompanionTag;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ClaimRewardPacket;
import com.minesystem.net.QuestMutatePacket;
import com.minesystem.net.StepProgressPacket;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.RewardGrant;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

/**
 * The client's half of the authority handshake: sending what it observed and asking for what is
 * owed.
 *
 * <p>Everything that changes the world goes from here to the server, because the server is the side
 * that owns inventories and the world save. What stays here is the observing: this side sees the
 * player's screen and their events, so this side reports them.
 *
 * <p>When the server has no such half - an ordinary server, or one that does not have the mod - the
 * client must not pretend: the reward is left owed and the player is told why, rather than a silent
 * failure that looks the same as a reward that was never theirs.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientQuestAuthority {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ClientQuestAuthority() {
    }

    /** True when the other side answered, so a request is worth sending. */
    public static boolean canReachServer() {
        return ClientQuestMirror.serverPresent();
    }

    public static void confirmStep(String questId, String stepId) {
        if (canReachServer()) AisysNetwork.CHANNEL_INSTANCE.sendToServer(
                new com.minesystem.net.ConfirmStepPacket(questId, stepId));
    }

    /** Reports progress the client observed for one step. */
    public static void reportProgress(String questId, String stepId, long progress) {
        if (questId == null || stepId == null) return;
        if (!canReachServer()) return;
        try {
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(
                    new StepProgressPacket(questId, stepId, Math.max(0L, progress)));
        } catch (Throwable t) {
            // A dropped report is retried by the next poll; it is not worth interrupting a turn.
            LOGGER.debug("[minesystem] progress report failed: {}", t.toString());
        }
    }

    /**
     * Asks for one reward.
     *
     * <p>The client no longer pays anything itself. It used to run {@code /give} through its own
     * connection, which needed the player to have cheats enabled and left the server with no idea
     * what had been promised - so this is the whole point of the server half: ask the side that
     * owns the inventory.
     */
    public static void claimReward(String questId, String rewardId) {
        if (questId == null || rewardId == null) return;
        if (!canReachServer()) {
            // Named rather than silent: a reward that is neither granted nor refused is the one
            // state a player cannot act on.
            tell(CompanionTag.prefix() + ClientQuestMirror.absentReason());
            return;
        }
        try {
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(new ClaimRewardPacket(questId, rewardId));
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] reward claim could not be sent: {}", t.toString());
        }
    }

    /** Asks for every reward of a quest that is still owed. */
    public static void claimPendingRewards(com.minesystem.tasks.Quest quest) {
        if (quest == null) return;
        for (Reward reward : quest.pendingRewards()) claimReward(quest.id, reward.id);
    }

    /** Submits the agent quest mutation when possible; packet submission is not server confirmation. */
    public static void saveQuest(com.minesystem.tasks.Quest quest) {
        sendMutation(QuestMutatePacket.UPSERT, quest);
    }

    /** Requests server deletion; the return value only means the packet was submitted. */
    public static boolean removeQuest(String questId) {
        if (questId == null || questId.isBlank()) return false;
        return sendMutation(QuestMutatePacket.REMOVE, questId);
    }

    /** Requests a fresh server-owned quest snapshot and correlates the full response. */
    public static boolean requestRefresh() {
        return requestRefresh(java.util.UUID.randomUUID().toString());
    }

    public static boolean requestRefresh(String refreshId) {
        if (refreshId == null || refreshId.isBlank() || !canReachServer()) return false;
        return sendMutation("refresh", refreshId);
    }

    /** Marks the player-specific lifecycle state without deleting the quest record. */
    public static boolean abandonQuest(String questId) {
        if (questId == null || questId.isBlank() || !canReachServer()) return false;
        return sendMutation("abandon", questId);
    }

    private static boolean sendMutation(String operation, Object payload) {
        if (!canReachServer()) return false;
        try {
            String json = payload instanceof String id ? id
                    : new com.google.gson.Gson().toJson(
                            ((com.minesystem.tasks.Quest) payload).toJson());
            AisysNetwork.CHANNEL_INSTANCE.sendToServer(new QuestMutatePacket(operation, json));
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] quest mutation could not be sent: {}", t.toString());
            return false;
        }
    }

    /**
     * What to tell the player about a reward that cannot be paid here.
     *
     * <p>Reads the same rules the executor used to apply, but only to explain - the decision is the
     * server's now. Kept because the reason is what the player acts on, and "this server has no
     * quest authority" is a different problem from "you have not finished it".
     */
    public static String whyNotPayable(Reward reward, boolean questDone) {
        if (reward == null) return "";
        if (!canReachServer()) return ClientQuestMirror.absentReason();
        if (!questDone) return "任务尚未完成";
        if (reward.isClaimed()) return "";
        return "";
    }

    private static void tell(String message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) return;
        minecraft.player.sendSystemMessage(Component.literal(message));
    }
}