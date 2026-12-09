package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CompanionTag;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/** Opens the chat UI with K while in game. */
@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class AisysKeyBindings {

    public static final String CATEGORY = "key.categories.minesystem";

    /**
     * The wheel. Held rather than pressed: the menu is shown while it is down and resolved on release,
     * so the press itself is not a one-shot action to consume.
     */
    public static final KeyMapping OPEN_WHEEL = new KeyMapping(
            "key.minesystem.wheel",
            KeyConflictContext.IN_GAME,
            KeyModifier.NONE,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            CATEGORY
    );

    /**
     * The panels' own bindings, registered UNBOUND.
     *
     * <p>Every panel used to occupy a letter, which filled the controls list with six of them and made
     * the player learn the set. They are on the wheel now - so they are still all reachable, without the
     * keys. Each is still registered so it can be given a key by anyone who wants a direct one, and an
     * unbound mapping never fires, so nothing happens until it is set.
     */
    public static final KeyMapping OPEN_CHAT = unbound("key.minesystem.chat");
    public static final KeyMapping OPEN_QUESTS = unbound("key.minesystem.quests");

    public static final KeyMapping PUSH_TO_TALK = new KeyMapping(
            "key.minesystem.voice",
            KeyConflictContext.IN_GAME,
            KeyModifier.NONE,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            CATEGORY
    );

    public static final KeyMapping OPEN_GOALS = unbound("key.minesystem.goals");

    public static final KeyMapping OPEN_CARDS = unbound("key.minesystem.cards");

    public static final KeyMapping TOGGLE_HUD = new KeyMapping(
            "key.minesystem.hud",
            KeyConflictContext.IN_GAME,
            KeyModifier.NONE,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_H,
            CATEGORY
    );


    /** The one HUD key the overlay advertises: pin or unpin the recent-chat window. */
    public static final KeyMapping HUD_PIN = hudKey("key.minesystem.hud_pin", GLFW.GLFW_KEY_P);
    /**
     * Quick Chat keybinding, left UNBOUND by default: Quick Chat now opens from vanilla chat when
     * completing the companion's {@code @} name (codename or unlocked real name) in
     * {@link AisysChatAddress}, freeing up a dedicated hotkey while still allowing players to bind a
     * direct key in Controls if desired.
     */
    public static final KeyMapping QUICK_CHAT = unbound("key.minesystem.quick_chat");
    /** Legacy field retained unbound/unregistered so Left Alt is freed for gameplay. */
    public static final KeyMapping HUD_MOUSE = unbound("key.minesystem.hud_mouse");

    private static KeyMapping hudKey(String translationKey, int key) {
        return new KeyMapping(translationKey, KeyConflictContext.IN_GAME, KeyModifier.NONE,
                InputConstants.Type.KEYSYM, key, CATEGORY);
    }
    public static final KeyMapping OPEN_SETTINGS = unbound("key.minesystem.settings");

    /** A mapping with no key of its own, so the mod does not occupy six letters out of the box. */
    private static KeyMapping unbound(String translationKey) {
        return new KeyMapping(translationKey, KeyConflictContext.IN_GAME, KeyModifier.NONE,
                InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), CATEGORY);
    }

    /** Client ticks seen, used to pace the periodic roadmap check. */
    private static int ticks;
    /** Owns the day watermark and retry state for the client lifecycle. */
    private static final AffinityReviewController AFFINITY_REVIEW = new AffinityReviewController();

    /** Clears every queued keypress without acting on it. */
    private static void drainAll() {
        while (OPEN_WHEEL.consumeClick()) { }
        while (OPEN_CHAT.consumeClick()) { }
        while (OPEN_QUESTS.consumeClick()) { }
        while (OPEN_SETTINGS.consumeClick()) { }
        while (TOGGLE_HUD.consumeClick()) { }
        while (PUSH_TO_TALK.consumeClick()) { }
        while (OPEN_CARDS.consumeClick()) { }
        while (OPEN_GOALS.consumeClick()) { }
        while (HUD_PIN.consumeClick()) { }
        while (QUICK_CHAT.consumeClick()) { }
    }

    private AisysKeyBindings() {
    }


    private static net.minecraft.client.Minecraft minecraft() {
        return net.minecraft.client.Minecraft.getInstance();
    }


    public static void registerKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(OPEN_WHEEL);
        event.register(OPEN_CHAT);
        event.register(HUD_PIN);
        event.register(QUICK_CHAT);
        event.register(OPEN_QUESTS);
        event.register(OPEN_SETTINGS);
        event.register(TOGGLE_HUD);
        event.register(PUSH_TO_TALK);
        event.register(OPEN_GOALS);
        event.register(OPEN_CARDS);
    }

    /**
     * Whether the companion is online for this save. Until the player has chosen a
     * persona and one of its slots (through the system book) there is no
     * relationship, so no key does anything - not even the HUD toggle, which would
     * otherwise show a portrait nobody selected.
     */
    private static boolean activated() {
        com.minesystem.state.CompanionContext context = com.minesystem.AisysMod.companion();
        return context != null && context.isActivated();
    }

    private static boolean composerSettingEnabled() {
        try {
            return Boolean.TRUE.equals(com.minesystem.config.AisysConfig.HUD_COMPOSER.get());
        } catch (RuntimeException notLoaded) {
            return true;
        }
    }

    /**
     * Opens a panel when its own binding fires.
     *
     * <p>Through a factory rather than six inline news, so a screen is built only when its key is used:
     * constructing one registers a document, and creating six per tick would be six documents a tick.
     * Unbound mappings never match, so this is inert until the player assigns a key.
     */
    private static void directKey(Minecraft minecraft, KeyMapping mapping,
                                  java.util.function.Supplier<net.minecraft.client.gui.screens.Screen> factory) {
        while (mapping.consumeClick()) {
            if (minecraft.screen == null) {
                com.minesystem.client.ui.AuiPageTransition.navigate(factory, "");
            }
        }
    }

    /**
     * Once per rendered frame: advances the HUD's knowledge-card notice between client ticks, so its
     * 350 ms entrance is not drawn in twenty-a-second steps. The notice is timed by the wall clock, so
     * frames that do not fire (a page open) only pause it.
     */
    @SubscribeEvent
    public static void onRenderGui(net.minecraftforge.client.event.RenderGuiEvent.Post event) {
        com.minesystem.proactive.ProactiveReadyGate.shared().frame(System.nanoTime());
        com.minesystem.avatar.HudAvatar avatar = com.minesystem.AisysMod.getHudAvatar();
        if (avatar != null) avatar.frame();
        if (com.minesystem.client.ui.AuiPageTransition.shared().isActive()) {
            Minecraft mc = minecraft();
            if (mc != null && mc.getWindow() != null
                    && !(mc.screen instanceof com.sighs.apricityui.screen.ApricityScreen)) {
                com.minesystem.client.ui.AuiPageTransition.renderSharedOverlay(
                        event.getGuiGraphics(),
                        mc.getWindow().getGuiScaledWidth(),
                        mc.getWindow().getGuiScaledHeight(),
                        com.minesystem.client.ui.AuiPageTransition.currentNight(),
                        false);
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        // Menu and inactive-companion ticks are still healthy client heartbeats.
        com.minesystem.diag.StallWatchdog.tick();
        Minecraft minecraft = Minecraft.getInstance();
        ticks++;
        if (minecraft.player != null && minecraft.level != null) {
            com.minesystem.AisysMod.refreshCompanionBinding();
        }
        HudGameplayBridge.tick(minecraft);
        if (minecraft.player == null || minecraft.level == null) {
            // The world-bound branch is skipped while unloading, but a private review
            // must still be cancelled so it cannot mutate the departing save.
            AFFINITY_REVIEW.tick();
            com.minesystem.goals.PackPlanningController.tick();
            return;
        }
        // Progress and deterministic notices do not depend on companion activation.
        if (ticks % 20 == 0) {
            var context = com.minesystem.AisysMod.companion();
            if (context != null && context.state() != null)
                com.minesystem.goals.GoalTracker.poll(context.state());
            com.minesystem.tasks.StepTracker.tickSecond();
            CompletionBatch.tick();
        }
        if (!activated()) {
            // Drain queued presses so a key held during the un-activated state does
            // not fire the moment the companion comes online.
            drainAll();
            if (minecraft.player != null && minecraft.level != null) {
                com.minesystem.avatar.HudAvatar hidden = com.minesystem.AisysMod.getHudAvatar();
                if (hidden != null) hidden.tick();
            }
            AFFINITY_REVIEW.tick();
            com.minesystem.goals.PackPlanningController.tick();
            return;
        }
        // The wheel opens on the key's press; AisysRadialScreen watches the key itself and resolves on
        // release, so the press is not a one-shot action to consume and nothing needs draining here.
        while (OPEN_WHEEL.consumeClick()) {
            if (minecraft.screen == null) {
                minecraft.setScreen(new com.minesystem.client.AisysRadialScreen(OPEN_WHEEL.getKey()));
            }
        }

        // The panels' own keys, for anyone who assigned one. An unbound mapping never fires, so these
        // are inert until the player sets a key - which is the point of leaving them unbound.
        directKey(minecraft, OPEN_CHAT, () -> new AisysChatScreen());
        directKey(minecraft, OPEN_QUESTS, () -> new AisysQuestScreen());
        directKey(minecraft, OPEN_GOALS, () -> new AisysGoalsScreen());
        directKey(minecraft, OPEN_CARDS, () -> new AisysCardsScreen());
        directKey(minecraft, OPEN_SETTINGS, () -> new AisysSettingsScreen());

        while (TOGGLE_HUD.consumeClick()) {
            com.minesystem.avatar.HudAvatar hud = com.minesystem.AisysMod.getHudAvatar();
            if (hud != null) {
                boolean on = hud.toggle();
                if (minecraft.player != null) {
                    minecraft.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            CompanionTag.prefix() + "HUD " + (on ? "on" : "off")), true);
                }
            }
        }

        com.minesystem.avatar.HudAvatar hudActions = com.minesystem.AisysMod.getHudAvatar();
        while (HUD_PIN.consumeClick()) if (hudActions != null) hudActions.togglePin();
        while (QUICK_CHAT.consumeClick()) {
            if (minecraft.screen == null && hudActions != null && hudActions.isEnabled() && composerSettingEnabled()) {
                minecraft.setScreen(new HudComposeScreen(false));
            }
        }

        while (PUSH_TO_TALK.consumeClick()) {
            if (minecraft.screen == null) {
                com.minesystem.voice.VoiceController voice = com.minesystem.AisysMod.getVoice();
                if (voice != null) voice.togglePushToTalk();
            }
        }

        // Advance the roadmap; world rebinding happens before activation is checked above.
        if (minecraft.player != null && minecraft.level != null) {
            if (ticks % 20 == 0) {
                AFFINITY_REVIEW.tick();
                com.minesystem.goals.PackPlanningController.tick();
                // Unprompted speech is decided once a second: cheap enough to run
                // always, and often enough that a candidate is spoken soon after the
                // player closes a screen.
                com.minesystem.proactive.ProactiveController proactive =
                        com.minesystem.AisysMod.getProactive();
                if (proactive != null) proactive.tick();
            }
        }

        // Rebuild the world snapshot on the render thread. The agent thread reads
        // only the cached text, because providers touch Minecraft.player/level which
        // this thread owns. Cheap: WorldSnapshot throttles itself internally.
        if (minecraft.player != null && minecraft.level != null) {
            com.minesystem.world.WorldSnapshot.refresh();
        }

        // Retire an expired speech bubble.
        com.minesystem.avatar.HudAvatar avatar = com.minesystem.AisysMod.getHudAvatar();
        if (avatar != null) avatar.tick();
        com.minesystem.client.ReplyNotifier notifier = com.minesystem.AisysMod.getReplyNotifier();
        if (notifier != null) notifier.tick();

    }
}
