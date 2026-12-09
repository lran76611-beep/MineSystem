package com.minesystem.net;

import com.minesystem.server.ActivityStreams;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** An opt-in request; identity is always derived from the authenticated server connection. */
public record ActivitySubscriptionPacket(UUID token, boolean enabled) {
    public ActivitySubscriptionPacket {
        Objects.requireNonNull(token, "token");
    }

    public static void encode(ActivitySubscriptionPacket message, FriendlyByteBuf buffer) {
        Objects.requireNonNull(message, "message");
        buffer.writeUUID(message.token());
        buffer.writeByte(message.enabled() ? 1 : 0);
    }

    public static ActivitySubscriptionPacket decode(FriendlyByteBuf buffer) {
        UUID token = buffer.readUUID();
        int enabled = buffer.readUnsignedByte();
        if (enabled > 1) throw new IllegalArgumentException("Invalid activity subscription flag");
        return new ActivitySubscriptionPacket(token, enabled == 1);
    }

    public static void handle(ActivitySubscriptionPacket message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        ServerPlayer sender = context.getSender();
        Connection connection = context.getNetworkManager();
        if (sender != null) {
            context.enqueueWork(() -> ActivityStreams.subscribe(sender, message.token(), message.enabled(), connection));
        }
        context.setPacketHandled(true);
    }
}
