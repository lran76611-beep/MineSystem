package com.minesystem.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Read-only access to what the world looks like right now.
 *
 * <p>Handed to {@link WorldFactProvider}s so they share one snapshot of the client
 * state instead of each reaching into Minecraft. Passing it in also makes providers
 * testable and keeps the null-checks in one place: a provider can assume the player
 * and level exist when {@link #ready()} is true.
 */
public final class WorldFactContext {

    private final Minecraft minecraft;
    private final LocalPlayer player;
    private final Level level;

    WorldFactContext(Minecraft minecraft) {
        this.minecraft = minecraft;
        this.player = minecraft == null ? null : minecraft.player;
        this.level = minecraft == null ? null : minecraft.level;
    }

    /** True when there is a world and a player to describe. */
    public boolean ready() {
        return player != null && level != null;
    }

    public LocalPlayer player() {
        return player;
    }

    public Level level() {
        return level;
    }

    public Minecraft minecraft() {
        return minecraft;
    }

    public BlockPos position() {
        return player == null ? BlockPos.ZERO : player.blockPosition();
    }

    public ResourceKey<Level> dimension() {
        return level == null ? null : level.dimension();
    }

    /** Dimension id such as {@code minecraft:overworld}, or an empty string. */
    public String dimensionId() {
        ResourceKey<Level> key = dimension();
        return key == null ? "" : key.location().toString();
    }

    /**
     * Biome id under the player such as {@code minecraft:plains}, or an empty
     * string. Uses the biome key rather than a display name so a provider can map
     * it however it likes.
     */
    public String biomeId() {
        if (level == null || player == null) return "";
        try {
            return level.getBiome(player.blockPosition()).unwrapKey()
                    .map(key -> key.location().toString())
                    .orElse("");
        } catch (Throwable t) {
            return "";
        }
    }
}
