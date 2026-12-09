package com.minesystem.client;

import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;

/**
 * Registers this mod's text-entry screens with IMBlocker's screen whitelist,
 * and cleans up after them when they close.
 *
 * <p>IMBlocker blocks the IME on every screen that is not in its whitelist,
 * and its whitelist knows only vanilla-style screens - it cannot see AUI's
 * HTML text inputs, so on the chat and API pages typing Chinese did nothing.
 * Only the two pages players actually type in are registered: whitelisting the
 * whole AUI base class proved to leave the IME on after a page closed, and a
 * stuck-on IME during gameplay eats the movement keys (each press starts a
 * composition whose candidate window steals the window focus, which releases
 * the mouse).
 *
 * <p>Both the baked whitelist (consulted now) and the default list (survives
 * IMBlocker re-baking its config) are updated reflectively; when a registered
 * page closes, {@link #forceImeOff()} actively turns the IME back off instead
 * of trusting IMBlocker's focus bookkeeping. IMBlocker is an optional neighbor,
 * not a dependency: everything here is a silent no-op without it.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysImeCompat {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String IMBLOCKER_CONFIG = "io.github.reserveword.imblocker.common.IMBlockerConfig";
    private static final String IMBLOCKER_IM_MANAGER = "io.github.reserveword.imblocker.common.IMManager";

    /** Pages with text fields; the only ones the IME should ever be on for. */
    private static final String[] TEXT_SCREEN_CLASSES = {
            "com.minesystem.client.AisysChatScreen",
            "com.minesystem.client.AisysSettingsScreen",
            "com.minesystem.client.AisysSavesScreen",
            "com.minesystem.client.HudComposeScreen",
            "com.minesystem.client.AisysShopScreen",
    };

    private AisysImeCompat() {
    }

    public static void registerScreensWithImblocker() {
        try {
            Class<?> config = Class.forName(IMBLOCKER_CONFIG);

            // The default list is a public static final List<String>; entries here
            // are re-baked into the whitelist whenever IMBlocker reloads its config.
            List<String> defaults = (List<String>) config.getField("defaultScreenWhitelist").get(null);
            for (String name : TEXT_SCREEN_CLASSES) {
                if (!defaults.contains(name)) {
                    defaults.add(name);
                }
            }

            // The baked set is what isScreenInWhitelist actually consults.
            Field baked = config.getDeclaredField("bakedScreenWhitelist");
            baked.setAccessible(true);
            Set<Object> whitelist = (Set<Object>) baked.get(null);
            if (whitelist != null) {
                for (String name : TEXT_SCREEN_CLASSES) {
                    whitelist.add(Class.forName(name));
                }
            }
            LOGGER.info("[minesystem] text-entry screens registered in IMBlocker's whitelist");
        } catch (ClassNotFoundException notInstalled) {
            // IMBlocker is not on this instance: nothing to register.
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] could not register with IMBlocker: {}", t.toString());
        }
    }

    /**
     * Turns the IME off after one of the registered pages closes. IMBlocker's
     * own screen-close path relies on focus bookkeeping that a screen without
     * vanilla widgets does not tickle, so the state change is asserted here -
     * it matches what IMBlocker wants anyway (no screen: no IME), and repeated
     * calls are harmless.
     */
    public static void forceImeOff() {
        try {
            Class<?> manager = Class.forName(IMBLOCKER_IM_MANAGER);
            manager.getMethod("setState", boolean.class).invoke(null, false);
        } catch (ClassNotFoundException notInstalled) {
            // IMBlocker is not on this instance.
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] could not turn the IME off: {}", t.toString());
        }
    }
}
