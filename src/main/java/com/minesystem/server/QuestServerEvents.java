package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ServerPresencePacket;
import com.minesystem.net.WorldIdentityPacket;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

/**
 * The server's half of the join handshake.
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class QuestServerEvents {

    private static final Logger LOGGER = LogUtils.getLogger();

    private QuestServerEvents() {
    }

    @SubscribeEvent
    public static void onServerStarting(net.minecraftforge.event.server.ServerStartingEvent event) {
        ServerFtbBackfill.importDefinitions();
        // The shop is the server's: its catalogue and tier table are read here, once, and on reload.
        try {
            com.minesystem.shop.ShopService.reload();
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] shop could not be loaded: {}", t.toString());
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        try {
            // World identity + server-side link status go first so the client binds the right save
            // and never lets a brand-new unlinked player adopt another account's legacy pre-UUID save.
            if (player.getServer() != null) {
                AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                        new WorldIdentityPacket(WorldIdentity.of(player.getServer()),
                                com.minesystem.item.TerminalLink.isLinked(player)));
            }
            // Said next, so a client that gets nothing else still knows rewards are possible here.
            AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player),
                    new ServerPresencePacket(true, ""));
            // Dedicated servers push their pack's goal definitions and any cached shared pack route.
            GoalDefinitionSender.sendTo(player);
            SharedPackRouteStore.sendCachedTo(player);
            // Adopt what the pack already counts as done BEFORE syncing, so the first thing the
            // player sees is the truth rather than an empty ledger that fills in a moment later -
            // and so a reward for work already done is never briefly offered.
            ServerFtbBackfill.apply(player.getServer(), player);
            QuestAuthority.reconcileFtb(player, false);
            QuestAuthority.sync(player);
            com.minesystem.shop.ShopService.sync(player);
            LOGGER.info("[minesystem] quest authority ready for {} ({} quests)",
                    player.getName().getString(), QuestAuthority.questsFor(player).size());
        } catch (Throwable t) {
            // A handshake failure must never stop a player joining; the next sync retries.
            LOGGER.warn("[minesystem] quest handshake failed for {}: {}",
                    player.getName().getString(), t.toString());
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SharedPackRouteStore.onPlayerLogout(player.getUUID());
        }
    }

    /** Pure server tick cadence gate used by the live event hook and its tests. */
    static boolean shouldReconcileFtb(TickEvent.Phase phase, boolean serverPlayer,
                                     boolean serverPresent, int tickCount) {
        return phase == TickEvent.Phase.END && serverPlayer && serverPresent && tickCount % 20 == 0;
    }

    /** Periodic server-side refresh discovers native progress without an open UI. */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (!(event.player instanceof ServerPlayer player)
                || !shouldReconcileFtb(event.phase, true, player.getServer() != null, player.tickCount)) return;
        QuestAuthority.reconcileFtb(player);
    }
}
