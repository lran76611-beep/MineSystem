package com.minesystem.net;

import com.minesystem.AisysMod;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.UUID;

/** Optional factual activity channel, separate from the existing task and goal protocol. */
public final class ActivityNetwork {
    private static final String VERSION = "1";
    private static final String CHANNEL_NAME = "activity";
    private static boolean registered;

    @SuppressWarnings({"deprecation", "removal"})
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AisysMod.MODID, CHANNEL_NAME),
            () -> VERSION,
            NetworkRegistry.acceptMissingOr(VERSION),
            NetworkRegistry.acceptMissingOr(VERSION));

    private ActivityNetwork() { }

    public static synchronized void register() {
        if (registered) return;
        CHANNEL.registerMessage(0, ActivitySubscriptionPacket.class,
                ActivitySubscriptionPacket::encode, ActivitySubscriptionPacket::decode,
                ActivitySubscriptionPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(1, ActivityBatchPacket.class,
                ActivityBatchPacket::encode, ActivityBatchPacket::decode,
                ActivityBatchPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        registered = true;
    }

    public static boolean supported(Connection connection) {
        return connection != null && CHANNEL.isRemotePresent(connection);
    }

    /** Uses a client-only nested sender so loading common networking is safe on a dedicated server. */
    public static void sendSubscription(UUID token, boolean enabled) {
        if (token == null) return;
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientSender.send(token, enabled));
    }

    /** Send factual batches only to the connection whose authenticated player owns the stream. */
    public static boolean sendBatch(Connection connection, ActivityBatchPacket packet) {
        if (!supported(connection) || packet == null) return false;
        CHANNEL.sendTo(packet, connection, NetworkDirection.PLAY_TO_CLIENT);
        return true;
    }

    static void receive(Connection connection, ActivityBatchPacket packet) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientReceiver.receive(connection, packet));
    }

    private static final class ClientSender {
        private static void send(UUID token, boolean enabled) {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            var listener = minecraft.getConnection();
            if (listener == null) return;
            Connection connection = listener.getConnection();
            if (supported(connection)) CHANNEL.sendTo(new ActivitySubscriptionPacket(token, enabled),
                    connection, NetworkDirection.PLAY_TO_SERVER);
        }
    }

    private static final class ClientReceiver {
        private static void receive(Connection connection, ActivityBatchPacket packet) {
            com.minesystem.activity.ActivityHistoryController.receive(connection, packet);
        }
    }
}
