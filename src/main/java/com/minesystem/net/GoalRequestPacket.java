package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** Goal requests have an explicit owner, independent of guiding quests. */
public record GoalRequestPacket(String setId, String nodeId, String action, String key, long value) {
    public static void encode(GoalRequestPacket m, FriendlyByteBuf b) {
        Packets.writeString(b, m.setId); Packets.writeString(b, m.nodeId);
        Packets.writeString(b, m.action); Packets.writeString(b, m.key); b.writeLong(m.value);
    }
    public static GoalRequestPacket decode(FriendlyByteBuf b) {
        return new GoalRequestPacket(Packets.readString(b), Packets.readString(b),
                Packets.readString(b), Packets.readString(b), b.readLong());
    }
    public static void handle(GoalRequestPacket m, Supplier<NetworkEvent.Context> c) {
        var ctx = c.get(); var player = ctx.getSender();
        if (player != null) ctx.enqueueWork(() -> com.minesystem.server.GoalAuthority.handle(player, m));
        ctx.setPacketHandled(true);
    }
}
