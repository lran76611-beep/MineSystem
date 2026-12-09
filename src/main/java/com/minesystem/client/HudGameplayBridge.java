package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.avatar.HudAvatar;
import com.minesystem.avatar.HudGameplaySignals;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Uses only actual local-player damage/attack records, with no proximity-based combat guess. */
final class HudGameplayBridge {
    private static final HudGameplaySignals SIGNALS = new HudGameplaySignals();
    private static HudAvatar appliedHud;
    private static Object appliedStore;
    private static long appliedEpoch;
    private static boolean appliedHold;

    private HudGameplayBridge() { }

    static void tick(Minecraft minecraft) {
        var context = AisysMod.companion();
        var store = AisysMod.getChatStore();
        var player = minecraft.player;
        boolean active = context != null && context.isActivated() && minecraft.level != null && player != null;
        HudAvatar hud = AisysMod.getHudAvatar();
        long epoch = store == null ? 0 : store.historyEpoch();
        HudGameplaySignals.Frame frame = active
                ? SIGNALS.observe(store, epoch, player, player.tickCount,
                    player.getLastHurtByMobTimestamp(), player.getLastHurtMobTimestamp(),
                    player.getHealth(), player.getMaxHealth(), player.isAlive())
                : SIGNALS.observe(null, 0, null, 0, 0, 0, 0, 0, false);
        boolean rebound = hud != appliedHud || store != appliedStore || epoch != appliedEpoch;
        if (rebound && appliedHud != null && appliedHold) appliedHud.holdOrdinarySubtitles(false);
        if (hud != null && (rebound || frame.hold() != appliedHold)) hud.holdOrdinarySubtitles(frame.hold());
        appliedHud = hud;
        appliedStore = store;
        appliedEpoch = epoch;
        appliedHold = frame.hold();
        if (active && hud != null && frame.lowHealthAlert()) {
            hud.showSubtitleAlert(Component.translatable("minesystem.hud.lowHealth").getString());
        }
    }
}
