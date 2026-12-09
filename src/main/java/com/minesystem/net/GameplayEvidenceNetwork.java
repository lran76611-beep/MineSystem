package com.minesystem.net;

import com.minesystem.AisysMod;
import com.minesystem.state.CompanionState;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import java.util.Optional;

/** Optional semantic-only channel; no-mod/older servers simply have no evidence feed. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class GameplayEvidenceNetwork {
    private static final String VERSION = "1";
    private static final class ChannelHolder {
    @SuppressWarnings({"deprecation", "removal"})
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AisysMod.MODID, "gameplay_evidence"), () -> VERSION,
            NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
    }
    private static boolean registered;
    private GameplayEvidenceNetwork() {}

    @SubscribeEvent public static void setup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            if (registered) return;
            ChannelHolder.CHANNEL.registerMessage(0, GameplayEvidencePacket.class, GameplayEvidencePacket::encode,
                    GameplayEvidencePacket::decode, GameplayEvidencePacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            registered = true;
        });
    }
    public static boolean supported(Connection connection) {
        return registered && connection != null && ChannelHolder.CHANNEL.isRemotePresent(connection);
    }
    public static void send(net.minecraft.server.level.ServerPlayer player, GameplayEvidencePacket packet) {
        if (player == null || packet == null) return;
        Connection connection = player.connection.connection;
        if (supported(connection)) ChannelHolder.CHANNEL.sendTo(packet, connection, NetworkDirection.PLAY_TO_CLIENT);
    }
    static boolean sameCapturedSession(Object owner, Object activeOwner, Object world, Object activeWorld,
                                       Object connection, Object activeConnection, Object context, Object activeContext,
                                       Object state, Object activeState, Object slot, Object activeSlot) {
        return owner != null && owner.equals(activeOwner) && world != null && world == activeWorld
                && connection != null && connection == activeConnection && context != null && context == activeContext
                && state != null && state == activeState && java.util.Objects.equals(slot, activeSlot);
    }
    static void receive(Connection connection, GameplayEvidencePacket packet) {
        net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT,
                () -> () -> ClientReceiver.receive(connection, packet));
    }
    private static final class ClientReceiver {
        static void receive(Connection connection, GameplayEvidencePacket packet) {
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.getConnection() == null
                    || mc.getConnection().getConnection() != connection) return;
            var ctx = AisysMod.companion();
            if (ctx == null) return;
            CompanionState state = ctx.state();
            java.io.File slot = ctx.slotDir();
            var playerId = mc.player.getUUID();
            var level = mc.level;
            mc.execute(() -> {
                var currentConnection = mc.getConnection() == null ? null : mc.getConnection().getConnection();
                var currentContext = AisysMod.companion();
                if (mc.player == null || !sameCapturedSession(playerId,
                        mc.player == null ? null : mc.player.getUUID(), level, mc.level, connection,
                        currentConnection, ctx, currentContext, state,
                        currentContext == null ? null : currentContext.state(), slot,
                        currentContext == null ? null : currentContext.slotDir())) return;
                com.minesystem.recognize.RecognitionRegistry.applyRemote(packet.recognition(), state);
            });
        }
    }
}
