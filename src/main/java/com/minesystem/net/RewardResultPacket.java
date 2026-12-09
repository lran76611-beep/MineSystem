package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server result for either a quest payout or a set-qualified goal reward. */
public record RewardResultPacket(String questId, String rewardId, boolean granted, String reason, String goalSetId) {
    public RewardResultPacket(String questId, String rewardId, boolean granted, String reason) {
        this(questId, rewardId, granted, reason, "");
    }

    public static void encode(RewardResultPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.questId());
        Packets.writeString(buf, msg.rewardId());
        buf.writeBoolean(msg.granted());
        Packets.writeString(buf, msg.reason());
        Packets.writeString(buf, msg.goalSetId());
    }

    public static RewardResultPacket decode(FriendlyByteBuf buf) {
        return new RewardResultPacket(Packets.readString(buf), Packets.readString(buf),
                buf.readBoolean(), Packets.readString(buf), Packets.readString(buf));
    }

    public static void handle(RewardResultPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientQuestMirror.onRewardResult(msg));
        ctx.setPacketHandled(true);
    }
}
