package com.minesystem.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.UUID;

/**
 * A random identity stored inside the world save so a client can tell two worlds behind the same
 * server address apart.
 *
 * <p>Lives in the overworld's {@code DataStorage}: survives server restarts, and disappears
 * naturally whenever {@code world/} is deleted and recreated.
 */
public final class WorldIdentity extends SavedData {

    public static final String DATA_NAME = "minesystem_world_identity";

    private final String id;

    public WorldIdentity() {
        this.id = UUID.randomUUID().toString();
        setDirty();
    }

    private WorldIdentity(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putString("id", id);
        return tag;
    }

    public static WorldIdentity load(CompoundTag tag) {
        String stored = tag == null ? "" : tag.getString("id").trim();
        if (stored.isEmpty()) {
            return new WorldIdentity();
        }
        return new WorldIdentity(stored);
    }

    public static String of(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(WorldIdentity::load, WorldIdentity::new, DATA_NAME)
                .id();
    }
}
