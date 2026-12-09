package com.minesystem.net;

import com.minesystem.knowledge.CardShareContent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import java.util.UUID;
import java.util.function.Supplier;

/** An explicit publish request; its sender is taken from the authenticated connection. */
public record ShareCardPacket(UUID requestId, String json) {
    public static void encode(ShareCardPacket message, FriendlyByteBuf buffer) {
        CardShareContent.checkSize(message.json);
        buffer.writeUUID(message.requestId);
        buffer.writeUtf(message.json, CardShareContent.MAX_CHARS);
    }
    public static ShareCardPacket decode(FriendlyByteBuf buffer) {
        UUID requestId = buffer.readUUID();
        String json = buffer.readUtf(CardShareContent.MAX_CHARS);
        CardShareContent.checkSize(json);
        return new ShareCardPacket(requestId, json);
    }
    public static void handle(ShareCardPacket message, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        var player = context.getSender();
        if (player != null) context.enqueueWork(() -> {
            boolean success = com.minesystem.server.CardSharing.publish(player, message.json);
            if (player.getServer() != null && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
                AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                        new ShareCardResultPacket(message.requestId, success));
            }
        });
        context.setPacketHandled(true);
    }
}
