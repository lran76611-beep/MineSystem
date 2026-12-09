package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** Server to client: how a purchase went, as a language key the client words, and what it cost. */
public record ShopResultPacket(String entryId, boolean ok, String key, long spent) {

    public static void encode(ShopResultPacket msg, FriendlyByteBuf buf) {
        Packets.writeString(buf, msg.entryId());
        buf.writeBoolean(msg.ok());
        Packets.writeString(buf, msg.key());
        buf.writeVarLong(msg.spent());
    }

    public static ShopResultPacket decode(FriendlyByteBuf buf) {
        return new ShopResultPacket(Packets.readString(buf), buf.readBoolean(), Packets.readString(buf), buf.readVarLong());
    }

    public static void handle(ShopResultPacket msg, Supplier<NetworkEvent.Context> context) {
        NetworkEvent.Context ctx = context.get();
        ctx.enqueueWork(() -> com.minesystem.client.ClientShop.onResult(msg));
        ctx.setPacketHandled(true);
    }
}
