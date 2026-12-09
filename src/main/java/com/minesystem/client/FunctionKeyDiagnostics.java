package com.minesystem.client;

import com.minesystem.AisysMod;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/** Bounded, observation-only F1/F2/F3 diagnostics. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class FunctionKeyDiagnostics {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final FunctionKeyProbe PROBE = new FunctionKeyProbe();

    private FunctionKeyDiagnostics() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onKey(InputEvent.Key event) {
        try {
            if (!FunctionKeyProbe.watched(event.getKey())) return;
            PROBE.event(event.getKey(), event.getAction());
            if (!PROBE.allow()) return;
            Minecraft minecraft = Minecraft.getInstance();
            var hud = AisysMod.getHudAvatar();
            LOGGER.info("[fkey-diag] fkey-event key={} action={} screen={} renderDebug={} hideGui={} windowActive={} "
                            + "hudEnabled={} hudMouse={} mouseGrabbed={}",
                    event.getKey(), event.getAction(), screenName(minecraft), minecraft.options.renderDebug,
                    minecraft.options.hideGui, minecraft.isWindowActive(),
                    hud != null && hud.isEnabled(), hud != null && hud.isMouseMode(),
                    minecraft.mouseHandler.isMouseGrabbed());
        } catch (RuntimeException | LinkageError exception) {
            // Diagnostics are best-effort and must not interfere with the client tick/input path.
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !PROBE.pollingEnabled()) return;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.getWindow() == null) return;
            long window = minecraft.getWindow().getWindow();
            for (int key : FunctionKeyProbe.KEYS) {
                int missed = PROBE.poll(key, GLFW.glfwGetKey(window, key) == GLFW.GLFW_PRESS);
                if (missed != 0 && PROBE.allow()) {
                    LOGGER.info("[fkey-diag] fkey-polled-without-event key={} screen={} windowActive={}",
                            missed, screenName(minecraft), minecraft.isWindowActive());
                }
                if (!PROBE.pollingEnabled()) return;
            }
        } catch (RuntimeException | LinkageError exception) {
            // A diagnostic/native polling failure must never break a tick.
        }
    }

    private static String screenName(Minecraft minecraft) {
        return minecraft.screen == null ? "none" : minecraft.screen.getClass().getName();
    }

    /** Pure bookkeeping for deterministic tests; no Minecraft or GLFW calls. */
    static final class FunctionKeyProbe {
        static final int[] KEYS = {GLFW.GLFW_KEY_F1, GLFW.GLFW_KEY_F2, GLFW.GLFW_KEY_F3};
        static final int LIMIT = 40;
        private final boolean[] polledDown = new boolean[3];
        private final boolean[] eventSeen = new boolean[3];
        private int logged;

        static boolean watched(int key) {
            return index(key) >= 0;
        }

        private static int index(int key) {
            for (int i = 0; i < KEYS.length; i++) if (KEYS[i] == key) return i;
            return -1;
        }

        void event(int key, int action) {
            int i = index(key);
            if (i < 0) return;
            if (action == GLFW.GLFW_RELEASE) {
                // A release before any down poll closes an entirely unpolled tap; don't leak it forward.
                eventSeen[i] = polledDown[i];
            } else if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
                eventSeen[i] = true;
            }
        }

        /** Returns a press released without an observed key event, otherwise 0. */
        int poll(int key, boolean down) {
            int i = index(key);
            if (i < 0) return 0;
            boolean was = polledDown[i];
            polledDown[i] = down;
            if (!down) {
                boolean missed = was && !eventSeen[i];
                // Also discard quick event press/release cycles wholly between polls.
                eventSeen[i] = false;
                return missed ? key : 0;
            }
            return 0;
        }

        boolean allow() {
            if (logged >= LIMIT) return false;
            logged++;
            return true;
        }

        boolean pollingEnabled() {
            return logged < LIMIT;
        }
    }
}
