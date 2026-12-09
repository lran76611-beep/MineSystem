package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** Manual confirmation is distinct from an observed progress count. */
public record ConfirmStepPacket(String questId, String stepId) {
    public static void encode(ConfirmStepPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.questId());
        Packets.writeString(buf, msg.stepId());
    }
    public static ConfirmStepPacket decode(FriendlyByteBuf buf) {
        return new ConfirmStepPacket(Packets.readString(buf), Packets.readString(buf));
    }
    public static void handle(ConfirmStepPacket msg, Supplier<NetworkEvent.Context> context) {
        var ctx = context.get();
        var player = ctx.getSender();
        if (player != null) ctx.enqueueWork(() -> com.minesystem.server.QuestAuthority.confirmStep(player, msg.questId(), msg.stepId()));
        ctx.setPacketHandled(true);
    }
}
