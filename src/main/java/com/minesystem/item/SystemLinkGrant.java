package com.minesystem.item;

import com.minesystem.AisysMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hands a joining player the system terminal once while they have not linked the system yet.
 *
 * <p>Runs at {@link EventPriority#LOWEST} on login so mods such as StarterKit (with
 * {@code addExistingItemsAfterKitSet: false}) that replace the inventory at normal priority do not
 * wipe the terminal, and verifies once at {@code tickCount >= 40} on a player's first join in case
 * another mod replaced the inventory later during login or initial ticks. Once settled in persisted
 * NBT, dropping or storing the terminal in a chest never triggers a re-grant during gameplay or on
 * subsequent logins (a player who truly wants another terminal can craft one with the recipe).
 */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class SystemLinkGrant {

    static final int INITIAL_SETTLE_TICK = 40;
    /** Tracks players who received an automatic login/settle terminal in this session before the client reported in. */
    private static final Set<UUID> SESSION_GRANTS = ConcurrentHashMap.newKeySet();

    interface GrantTarget {
        boolean grantOnJoin();
        boolean isLinked();
        boolean isInitialGrantSettled();
        void markInitialGrantSettled();
        boolean carriesTerminal();
        void grantTerminal();
    }

    private SystemLinkGrant() {
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        SESSION_GRANTS.remove(player.getUUID());
        handleLogin(target(player));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SESSION_GRANTS.remove(player.getUUID());
        }
    }

    static void markSessionGranted(UUID playerId) {
        if (playerId != null) SESSION_GRANTS.add(playerId);
    }

    static boolean consumeSessionGrant(UUID playerId) {
        return playerId != null && SESSION_GRANTS.remove(playerId);
    }

    static boolean hasSessionGrant(UUID playerId) {
        return playerId != null && SESSION_GRANTS.contains(playerId);
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END
                || !(event.player instanceof ServerPlayer player)
                || player.tickCount < INITIAL_SETTLE_TICK) {
            return;
        }
        handlePlayerTick(event.phase, player.tickCount, target(player));
    }

    static void handleLogin(GrantTarget target) {
        if (!target.grantOnJoin() || target.isLinked() || target.isInitialGrantSettled()) return;
        if (!target.carriesTerminal()) target.grantTerminal();
    }

    static void handlePlayerTick(TickEvent.Phase phase, int tickCount, GrantTarget target) {
        if (phase != TickEvent.Phase.END || tickCount < INITIAL_SETTLE_TICK) return;
        if (target.isInitialGrantSettled()) return;
        if (!target.grantOnJoin() || target.isLinked()) {
            target.markInitialGrantSettled();
            return;
        }
        if (!target.carriesTerminal()) {
            target.grantTerminal();
        }
        target.markInitialGrantSettled();
    }

    private static GrantTarget target(ServerPlayer player) {
        return new GrantTarget() {
            @Override public boolean grantOnJoin() { return TerminalConfig.grantOnJoin(); }
            @Override public boolean isLinked() { return TerminalLink.isLinked(player); }
            @Override public boolean isInitialGrantSettled() { return TerminalLink.isInitialGrantSettled(player); }
            @Override public void markInitialGrantSettled() { TerminalLink.markInitialGrantSettled(player); }
            @Override public boolean carriesTerminal() { return SystemLinkItem.carries(player); }
            @Override public void grantTerminal() {
                if (!SystemLinkItem.carries(player)) {
                    SystemLinkItem.grant(player);
                    markSessionGranted(player.getUUID());
                }
            }
        };
    }
}
