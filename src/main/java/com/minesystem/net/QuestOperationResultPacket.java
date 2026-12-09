package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** Task operations must never masquerade as successful reward payouts. */
public record QuestOperationResultPacket(String questId, boolean success, String reason, String operation) {
    public QuestOperationResultPacket(String questId, boolean success, String reason) {
        this(questId, success, reason, "");
    }
    public static void encode(QuestOperationResultPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.questId());
        buf.writeBoolean(msg.success());
        Packets.writeString(buf, msg.reason());
        Packets.writeString(buf, msg.operation());
    }
    public static QuestOperationResultPacket decode(FriendlyByteBuf buf) {
        return new QuestOperationResultPacket(Packets.readString(buf), buf.readBoolean(),
                Packets.readString(buf), Packets.readString(buf));
    }
    public static void handle(QuestOperationResultPacket msg, Supplier<NetworkEvent.Context> context) {
        var ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientQuestMirror.onOperationResult(msg));
        ctx.setPacketHandled(true);
    }
}
