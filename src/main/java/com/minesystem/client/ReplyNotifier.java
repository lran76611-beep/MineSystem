package com.minesystem.client;

import com.minesystem.chat.ChatStore;
import com.minesystem.config.AisysConfig;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * Plays a short sound when a new reply arrives.
 *
 * <p>Deliberately not part of the HUD. A normal Overlay is hidden while a screen is open, so
 * anything the HUD carries is silent — in the literal sense — exactly when the player is
 * reading the chat page or in a menu. A notification has to survive that, so this watches
 * the conversation log directly and is independent of whether anything is drawn.
 *
 * <p>It listens for the same reason the HUD does: the log sees every reply regardless of
 * which surface started the turn (chat page, voice, or being addressed by name). It only
 * reacts to a reply that carries text, so a tool round does not produce a sound per lookup —
 * that rule is shared with the unread set rather than restated, so the two cannot drift.
 *
 * <p>Restored history is silent by construction: the listener fires on storage, and loading
 * a log does not go through it.
 */
@OnlyIn(Dist.CLIENT)
public final class ReplyNotifier {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The store currently watched, so a world change does not stack listeners. */
    private ChatStore boundStore;
    private ChatStore.Listener listener;
    private com.minesystem.agent.AgentLoop.TurnOutcome observedOutcome;

    /** Warn once per session about a bad id instead of once per reply. */
    private boolean warnedAboutSound;

    /** Points the notifier at a conversation log, moving the listener rather than adding one. */
    public void attachTo(ChatStore chatStore) {
        if (chatStore == boundStore) return;
        if (boundStore != null && listener != null) boundStore.removeListener(listener);
        boundStore = chatStore;
        com.minesystem.agent.AgentLoop loop = com.minesystem.AisysMod.getAgentLoop();
        observedOutcome = loop == null ? null : loop.turnOutcome();
        if (chatStore == null) return;
        listener = this::onMessage;
        chatStore.addListener(listener);
    }

    public void shutdown() {
        attachTo(null);
    }

    /**
     * Sounds for a stored message, when it is one the player would want announced.
     *
     * <p>Runs on whatever thread stored the message — the agent thread, normally — so the
     * play itself is handed to the client thread.
     *
     * <p>Silent while a chat page is showing the conversation: the reply is on screen and
     * already marked read, so a sound would announce something the player is watching. The
     * trigger is therefore "a reply that will be unread", not "a reply arrived". Any other
     * screen — inventory, settings, a menu — is not reading the conversation and still gets
     * the sound, which is the point of the notifier existing separately from the HUD.
     */
    private void onMessage(JsonObject message) {
        if (!AisysConfig.NOTIFY_SOUND.get()) return;
        if (!ChatStore.isSpokenReply(message)) return;
        ChatStore store = boundStore;
        if (store != null && store.isBeingRead()) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        minecraft.execute(this::play);
    }

    /** Client-thread fallback for turns with no durable spoken reply, even with the HUD off. */
    public void tick() {
        com.minesystem.agent.AgentLoop loop = com.minesystem.AisysMod.getAgentLoop();
        if (loop == null) return;
        var outcome = loop.turnOutcome();
        if (outcome == observedOutcome) return;
        observedOutcome = outcome;
        String notice = failureNotice(outcome);
        if (notice == null || boundStore == null || boundStore.isBeingRead()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.player != null) {
            minecraft.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    com.minesystem.chat.ModTag.prefix() + notice), false);
        }
    }

    static String failureNotice(com.minesystem.agent.AgentLoop.TurnOutcome outcome) {
        if (outcome == null) return null;
        return switch (outcome.status()) {
            case ERROR -> com.minesystem.client.ui.AisysChatUi.formatError(outcome.reason());
            case CANCELLED, TRUNCATED -> outcome.reason();
            default -> null;
        };
    }

    private void play() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getSoundManager() == null) return;

        double volume = AisysConfig.NOTIFY_VOLUME.get();
        if (volume <= 0.0) return;

        SoundEvent sound = resolveSound();
        if (sound == null) return;

        try {
            // forUI plays at the listener rather than in the world, which is what a
            // notification wants: it should not fade with distance or come from a direction.
            minecraft.getSoundManager().play(
                    SimpleSoundInstance.forUI(sound, 1.0f, (float) volume));
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] could not play the notification sound: {}", t.toString());
        }
    }

    /** The configured sound, or null when the id names nothing. */
    private SoundEvent resolveSound() {
        String configured = AisysConfig.NOTIFY_SOUND_ID.get();
        if (configured == null || configured.isBlank()) return null;
        ResourceLocation id = ResourceLocation.tryParse(configured.trim());
        if (id == null) {
            warnOnce("'" + configured + "' is not a valid sound id (expected namespace:path)");
            return null;
        }
        try {
            SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(id);
            if (sound == null) {
                warnOnce("no sound event is registered as '" + id + "'");
                return null;
            }
            return sound;
        } catch (Throwable t) {
            warnOnce("could not look up sound '" + id + "': " + t);
            return null;
        }
    }

    private void warnOnce(String detail) {
        if (warnedAboutSound) return;
        warnedAboutSound = true;
        LOGGER.warn("[minesystem] notification sound disabled: {}. "
                + "Set notify.sound_id to a valid sound event id.", detail);
    }
}
