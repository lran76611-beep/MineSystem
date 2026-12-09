package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.chat.CardShareLink;
import com.minesystem.chat.ModTag;
import com.minesystem.knowledge.CardShareRegistry;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ReceiveCardPacket;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Server-thread relay. Publishing is public; receiving is private and explicitly requested. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class CardSharing {
    private static final Map<MinecraftServer, CardShareRegistry> REGISTRIES = new WeakHashMap<>();
    private CardSharing() { }

    public static boolean publish(ServerPlayer player, String json) {
        MinecraftServer server = player.getServer();
        if (server == null || server.getPlayerList().getPlayer(player.getUUID()) != player) return false;
        try {
            CardShareRegistry.Offer offer = registry(server).publish(player.getUUID(), json, System.currentTimeMillis());
            if (offer == null) {
                tell(player, "minesystem.cards.share.busy");
                return false;
            }
            server.getPlayerList().broadcastSystemMessage(CardShareLink.message(
                    player.getGameProfile().getName(), offer.title(), offer.token()), false);
            return true;
        } catch (RuntimeException invalid) {
            tell(player, "minesystem.cards.share.invalid");
            return false;
        }
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal(CardShareLink.COMMAND_ROOT)
                .then(Commands.literal("receive")
                        .then(Commands.argument("token", StringArgumentType.word()).executes(context -> {
                            ServerPlayer player = context.getSource().getPlayer();
                            if (player == null) {
                                context.getSource().sendFailure(Component.literal(ModTag.prefix()).append(
                                        Component.translatable("minesystem.cards.share.playerOnly")));
                                return 0;
                            }
                            return receive(player, StringArgumentType.getString(context, "token"));
                        }))));
    }

    public static int receive(ServerPlayer player, String value) {
        if (player.getServer() == null) return 0;
        UUID token;
        try {
            token = UUID.fromString(value);
            if (!token.toString().equals(value)) throw new IllegalArgumentException("Noncanonical token");
        } catch (RuntimeException invalid) {
            tell(player, "minesystem.cards.share.expired");
            return 0;
        }
        CardShareRegistry.Offer offer = registry(player.getServer()).find(token, System.currentTimeMillis());
        if (offer == null) {
            tell(player, "minesystem.cards.share.expired");
            return 0;
        }
        if (!AisysNetwork.CHANNEL_INSTANCE.isRemotePresent(player.connection.connection)) {
            tell(player, "minesystem.cards.share.unsupported");
            return 0;
        }
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), new ReceiveCardPacket(token, offer.json()));
        return 1;
    }

    private static CardShareRegistry registry(MinecraftServer server) {
        return REGISTRIES.computeIfAbsent(server, ignored -> new CardShareRegistry());
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) { REGISTRIES.remove(event.getServer()); }

    private static void tell(ServerPlayer player, String key) {
        player.sendSystemMessage(Component.literal(ModTag.prefix()).append(Component.translatable(key)));
    }
}
