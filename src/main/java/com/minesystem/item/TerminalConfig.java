package com.minesystem.item;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Pack-author switches for the system terminal (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>A COMMON config ({@code config/minesystem-common.toml}) rather than a SERVER one: the recipe's
 * condition is evaluated while datapacks load, which happens before a world's server config exists, and
 * a pack ships this file in {@code config/} (or {@code defaultconfigs/} for new instances) either way.
 */
public final class TerminalConfig {

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue GRANT_ON_JOIN;
    public static final ForgeConfigSpec.BooleanValue RECIPE_ENABLED;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.push("terminal");
        GRANT_ON_JOIN = builder
                .comment("Give a player who has not linked the system yet a System Terminal when they join.",
                        "Turn off to let a pack hand it out later (quest reward, loot, /give).")
                .define("grantOnJoin", true);
        RECIPE_ENABLED = builder
                .comment("Enable the built-in shapeless recipe (book + glass pane + copper ingot).",
                        "Turn off to replace it with your own recipe through KubeJS or a datapack.",
                        "Read when datapacks load: run /reload or restart after changing it.")
                .define("recipeEnabled", true);
        builder.pop();
        SPEC = builder.build();
    }

    private TerminalConfig() {
    }

    /** The config value, or {@code fallback} while the file has not been loaded yet. */
    static boolean read(ForgeConfigSpec.BooleanValue value, boolean fallback) {
        try {
            return value.get();
        } catch (RuntimeException notLoaded) {
            return fallback;
        }
    }

    public static boolean grantOnJoin() {
        return read(GRANT_ON_JOIN, true);
    }

    public static boolean recipeEnabled() {
        return read(RECIPE_ENABLED, true);
    }
}
