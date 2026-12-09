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

/** Optional owner-only environment sampling channel, independent of the activity-v1 channel. */
public final class ActivityEnvironmentNetwork {
    private static final String VERSION = "1";
    private static final String CHANNEL_NAME = "activity_environment";
    private static boolean registered;

    @SuppressWarnings({"deprecation", "removal"})
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AisysMod.MODID, CHANNEL_NAME),
            () -> VERSION,
            NetworkRegistry.acceptMissingOr(VERSION),
            NetworkRegistry.acceptMissingOr(VERSION));

    private ActivityEnvironmentNetwork() { }

    public static synchronized void register() {
        if (registered) return;
        CHANNEL.registerMessage(0, ActivityEnvironmentSubscriptionPacket.class,
                ActivityEnvironmentSubscriptionPacket::encode, ActivityEnvironmentSubscriptionPacket::decode,
                ActivityEnvironmentSubscriptionPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(1, ActivityEnvironmentPacket.class,
                ActivityEnvironmentPacket::encode, ActivityEnvironmentPacket::decode,
                ActivityEnvironmentPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        registered = true;
    }

    public static boolean supported(Connection connection) {
        return connection != null && CHANNEL.isRemotePresent(connection);
    }

    /** Client-only sender is isolated so common networking remains dedicated-server safe. */
    public static void sendSubscription(UUID token, boolean enabled) {
        if (token == null) return;
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientSender.send(token, enabled));
    }

    /** The caller must supply the authenticated subscribing owner's exact connection. */
    public static boolean sendSample(Connection connection, ActivityEnvironmentPacket packet) {
        if (!supported(connection) || packet == null) return false;
        CHANNEL.sendTo(packet, connection, NetworkDirection.PLAY_TO_CLIENT);
        return true;
    }

    static void receive(Connection connection, ActivityEnvironmentPacket packet) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientReceiver.receive(connection, packet));
    }

    private static final class ClientSender {
        private static void send(UUID token, boolean enabled) {
            var listener = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (listener == null) return;
            Connection connection = listener.getConnection();
            if (supported(connection)) CHANNEL.sendTo(new ActivityEnvironmentSubscriptionPacket(token, enabled),
                    connection, NetworkDirection.PLAY_TO_SERVER);
        }
    }

    private static final class ClientReceiver {
        private static void receive(Connection connection, ActivityEnvironmentPacket packet) {
            com.minesystem.activity.ActivityHistoryController.receiveEnvironment(connection, packet);
        }
    }
}
