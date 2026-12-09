package com.minesystem.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.UUID;
import java.util.function.Supplier;

/** Private acknowledgement of the matching publish request, not a card receipt. */
public record ShareCardResultPacket(UUID requestId, boolean success) {
    public static void encode(ShareCardResultPacket message, FriendlyByteBuf buffer) {
        buffer.writeUUID(message.requestId);
        buffer.writeBoolean(message.success);
    }
    public static ShareCardResultPacket decode(FriendlyByteBuf buffer) {
        return new ShareCardResultPacket(buffer.readUUID(), buffer.readBoolean());
    }
    public static void handle(ShareCardResultPacket message, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> com.minesystem.client.ClientCardSharing.published(
                message.requestId, message.success, context.getNetworkManager()));
        context.setPacketHandled(true);
    }
}
