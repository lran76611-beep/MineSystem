package com.minesystem.net;

import com.minesystem.knowledge.CardShareContent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;
import java.util.UUID;

/** Sent only to the player who explicitly follows a live share link, never broadcast. */
public record ReceiveCardPacket(UUID token, String json) {
    public static void encode(ReceiveCardPacket message, FriendlyByteBuf buffer) {
        CardShareContent.checkSize(message.json);
        buffer.writeUUID(message.token);
        buffer.writeUtf(message.json, CardShareContent.MAX_CHARS);
    }
    public static ReceiveCardPacket decode(FriendlyByteBuf buffer) {
        UUID token = buffer.readUUID();
        String json = buffer.readUtf(CardShareContent.MAX_CHARS);
        CardShareContent.checkSize(json);
        return new ReceiveCardPacket(token, json);
    }
    public static void handle(ReceiveCardPacket message, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> com.minesystem.client.ClientCardSharing.receive(message.token, message.json, context.getNetworkManager()));
        context.setPacketHandled(true);
    }
}
