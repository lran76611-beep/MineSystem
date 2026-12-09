package com.minesystem.client;

import com.minesystem.AisysMod;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.dev.DevTools;
import com.sighs.apricityui.registry.Keybindings;
import com.sighs.apricityui.spi.AuiServices;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/** Temporary, bounded observation only: never consumes keys or changes AUI services. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID, value = Dist.CLIENT)
public final class AuiKeyDiagnostics {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Probe PROBE = new Probe();
    private static ScreenEvent.KeyPressed.Pre observed;
    private static final Probe INPUT_PROBE = new Probe();
    private static InputEvent.Key observedInput;
    private static boolean ready;

    private AuiKeyDiagnostics() {}

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void before(ScreenEvent.KeyPressed.Pre event) {
        int id = PROBE.begin(event.getKeyCode());
        if (id == 0) return;
        observed = event;
        sample(id, "before", event.getScreen().getClass().getName(), event.isCanceled(),
                event.getKeyCode(), event.getScanCode(), event.getModifiers());
    }

    // Post is not dispatched when Pre is canceled, so observe the same Pre event.
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void after(ScreenEvent.KeyPressed.Pre event) {
        if (event != observed) return;
        sample(PROBE.current(), "after-pre", event.getScreen().getClass().getName(), event.isCanceled(),
                event.getKeyCode(), event.getScanCode(), event.getModifiers());
        observed = null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void beforeInput(InputEvent.Key event) {
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        int id = INPUT_PROBE.begin(event.getKey());
        if (id == 0) return;
        observedInput = event;
        sample(id, "input-before", screenName(), null,
                event.getKey(), event.getScanCode(), event.getModifiers());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterInput(InputEvent.Key event) {
        if (event != observedInput) return;
        sample(INPUT_PROBE.current(), "input-after", screenName(), null,
                event.getKey(), event.getScanCode(), event.getModifiers());
        observedInput = null;
    }

    private static String screenName() {
        var screen = Minecraft.getInstance().screen;
        return screen == null ? "none" : screen.getClass().getName();
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (!ready) {
            ready = true;
            installCreationTrace();
            sample(0, "ready-v4-unknown-key-guard", screenName(), null, -1, -1, -1);
        }
        var trace = CREATION_TRACE.pending.getAndSet(null);
        if (trace != null) {
            LOGGER.info("[aui-key-diag] DevTools creation caller (observation, not an error)", trace);
            sample(0, "creation-next-tick", screenName(), null, -1, -1, -1);
        }
        int inputId = INPUT_PROBE.finish();
        if (inputId != 0) {
            observedInput = null;
            sample(inputId, "input-next-tick", screenName(), null,
                    INPUT_PROBE.key(), -1, -1);
        }
        int id = PROBE.finish();
        if (id == 0) return;
        observed = null;
        var screen = Minecraft.getInstance().screen;
        sample(id, "next-tick", screen == null ? "none" : screen.getClass().getName(), null,
                PROBE.key(), -1, -1);
    }

    private static void sample(int id, String phase, String screen, Boolean canceled,
                               int key, int scan, int modifiers) {
        try {
            var service = AuiServices.keys();
            var binding = Keybindings.DEV_TOOLS.getKey();
            LOGGER.info("[aui-key-diag] id={} phase={} screen={} key={} scan={} modifiers={} canceled={} "
                            + "service={} devKey={} binding={} bindingCode={} open={} auiSource={}",
                    id, phase, screen, key, scan, modifiers, canceled,
                    service.getClass().getName(), service.devToolsKey(), binding.getName(),
                    binding.getValue(), DevTools.isOpen(),
                    DevTools.class.getProtectionDomain().getCodeSource());
        } catch (RuntimeException | LinkageError exception) {
            // Diagnostic failures must not break input or mask the original symptom.
            LOGGER.warn("[aui-key-diag] id={} phase={} sampling failed: {}", id, phase,
                    exception.toString());
        }
    }

    private static final CreationTrace CREATION_TRACE = new CreationTrace();

    private static void installCreationTrace() {
        try {
            var logger = org.apache.logging.log4j.LogManager.getLogger("com.sighs.apricityui.ApricityUI");
            if (logger instanceof org.apache.logging.log4j.core.Logger core) {
                CREATION_TRACE.start();
                core.addAppender(CREATION_TRACE);
                LOGGER.info("[aui-key-diag] creation trace installed logger={}", core.getClass().getName());
            } else {
                LOGGER.warn("[aui-key-diag] unsupported logger for creation trace: {}", logger.getClass().getName());
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("[aui-key-diag] creation trace installation failed: {}", exception.toString());
        }
    }

    /** Captures on the logging caller; emits later to avoid recursive logging. */
    static final class CreationTrace extends org.apache.logging.log4j.core.appender.AbstractAppender {
        final java.util.concurrent.atomic.AtomicReference<Throwable> pending =
                new java.util.concurrent.atomic.AtomicReference<>();
        private int count;

        CreationTrace() {
            super("aisys-aui-creation-trace", null, null, true,
                    org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY);
        }

        static boolean matches(String logger, String message) {
            return "com.sighs.apricityui.ApricityUI".equals(logger)
                    && message != null
                    && message.startsWith("[AUI Document] create timing path=devtools/devtools.html ");
        }

        @Override
        public synchronized void append(org.apache.logging.log4j.core.LogEvent event) {
            if (count >= 4 || event.getMessage() == null
                    || !matches(event.getLoggerName(), event.getMessage().getFormattedMessage())) return;
            if (pending.compareAndSet(null, new Throwable("DevTools document creation caller"))) count++;
        }
    }

    /** Small state machine kept independent of Minecraft for deterministic tests. */
    static final class Probe {
        private int count;
        private int pending;
        private int sampledKey;

        int begin(int key) {
            if ((key != GLFW.GLFW_KEY_RIGHT_SHIFT && key != GLFW.GLFW_KEY_UNKNOWN)
                    || count >= 12) return 0;
            // Preserve the previous tick observation if repeated events arrive in one tick.
            if (pending != 0) return 0;
            pending = ++count;
            sampledKey = key;
            return pending;
        }

        int current() {
            return pending;
        }

        int key() {
            return sampledKey;
        }

        int finish() {
            int result = pending;
            pending = 0;
            return result;
        }
    }
}
