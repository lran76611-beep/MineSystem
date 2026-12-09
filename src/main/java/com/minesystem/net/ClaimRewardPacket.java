package com.minesystem.net;

import com.minesystem.server.QuestAuthority;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * A client asking for one reward to be paid.
 *
 * <p>The server does not take the client's word for what the reward is: it looks up the quest and
 * the reward by id in its own copy of the definitions. So the worst a modified client can ask for
 * is a reward its own quest genuinely declares - which is the most a check can offer without the
 * server replaying the world, and is the honest limit of a client-side agent.
 */
public record ClaimRewardPacket(String questId, String rewardId) {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static void encode(ClaimRewardPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.questId());
        Packets.writeString(buf, msg.rewardId());
    }

    public static ClaimRewardPacket decode(FriendlyByteBuf buf) {
        return new ClaimRewardPacket(Packets.readString(buf), Packets.readString(buf));
    }

    public static void handle(ClaimRewardPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ServerPlayer player = ctx.getSender();
        if (player == null) {
            ctx.setPacketHandled(true);
            return;
        }
        ctx.enqueueWork(() -> {
            try {
                QuestAuthority.claimReward(player, msg.questId(), msg.rewardId());
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] reward claim failed ({}:{}): {}",
                        msg.questId(), msg.rewardId(), t.toString());
            }
        });
        ctx.setPacketHandled(true);
    }
}