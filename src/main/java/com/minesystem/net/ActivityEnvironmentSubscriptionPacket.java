package com.minesystem.net;

import com.minesystem.server.ActivityEnvironmentStreams;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Opt-in contains no identity or factual content; server identity comes from its authenticated sender. */
public record ActivityEnvironmentSubscriptionPacket(UUID token, boolean enabled) {
    private static final int WIRE_BYTES = 17;

    public ActivityEnvironmentSubscriptionPacket {
        Objects.requireNonNull(token, "token");
    }

    public static void encode(ActivityEnvironmentSubscriptionPacket message, FriendlyByteBuf buffer) {
        Objects.requireNonNull(message, "message");
        buffer.writeUUID(message.token());
        buffer.writeByte(message.enabled() ? 1 : 0);
    }

    public static ActivityEnvironmentSubscriptionPacket decode(FriendlyByteBuf buffer) {
        if (buffer.readableBytes() != WIRE_BYTES)
            throw new IllegalArgumentException("Invalid environment subscription length");
        UUID token = buffer.readUUID();
        int enabled = buffer.readUnsignedByte();
        if (enabled > 1) throw new IllegalArgumentException("Invalid environment subscription flag");
        return new ActivityEnvironmentSubscriptionPacket(token, enabled == 1);
    }

    public static void handle(ActivityEnvironmentSubscriptionPacket message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        ServerPlayer sender = context.getSender();
        Connection connection = context.getNetworkManager();
        if (sender != null && !(sender instanceof FakePlayer) && connection != null
                && sender.getServer() != null && !sender.level().isClientSide
                && sender.connection != null && sender.connection.connection == connection) {
            context.enqueueWork(() -> {
                if (sender.getServer() != null && !sender.level().isClientSide
                        && sender.connection != null && sender.connection.connection == connection)
                    ActivityEnvironmentStreams.subscribe(sender, message.token(), message.enabled());
            });
        }
        context.setPacketHandled(true);
    }
}
