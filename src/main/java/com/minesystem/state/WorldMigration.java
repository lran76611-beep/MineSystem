package com.minesystem.state;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;

/**
 * Moves the save of a server's current world from its address-only key onto the key that also
 * carries the world's identity.
 *
 * <p>Safe to run on every join: it only ever happens when the identity key has no directory yet
 * and the legacy one does, and that pair exists exactly once - the first time a player returns to
 * a world that was already being played before identities existed. A world created afterwards has
 * a new identity, finds no legacy directory (the previous one was moved, not copied) and starts
 * with an empty save, which is the whole point of the change.
 */
public final class WorldMigration {

    private static final Logger LOGGER = LogUtils.getLogger();

    private WorldMigration() {
    }

    /**
     * Migrates a legacy remote save (world-scoped {@code mp_<ip>#<worldId>} or address-only
     * {@code mp_<ip>}) once into the player-scoped save directory for {@code newKey}.
     *
     * @return true when a legacy save was adopted
     */
    public static boolean migrateRemoteSaveForKey(File configDir, String newKey) {
        if (configDir == null || newKey == null || newKey.isBlank()) return false;
        java.util.List<String> candidates = WorldKeys.legacyRemoteKeys(newKey);
        if (candidates.isEmpty()) return false;
        File savesDir = new File(new File(configDir, "minesystem"), "saves");
        File newDir = new File(savesDir, CompanionSlots.safeName(newKey));
        if (Files.exists(newDir.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        for (String legacyKey : candidates) {
            if (migrateLegacySave(configDir, legacyKey, newKey)) {
                return true;
            }
        }
        return false;
    }

    /** Convenience overload computing the target player-scoped remote key before migrating. */
    public static boolean migrateRemoteSave(File configDir, String address, String worldIdentity,
                                            String playerUuid, boolean serverPresent) {
        String target = WorldKeys.remote(address, worldIdentity, playerUuid, serverPresent);
        return target != null && migrateRemoteSaveForKey(configDir, target);
    }

    /**
     * @return true when a legacy save was adopted; false when there was nothing to adopt, the
     *         identity key already had its own save, or the move failed
     */
    public static boolean migrateLegacySave(File configDir, String legacyKey, String newKey) {
        if (configDir == null || legacyKey == null || legacyKey.isBlank()
                || newKey == null || newKey.isBlank() || legacyKey.equals(newKey)) {
            return false;
        }
        File savesDir = new File(new File(configDir, "minesystem"), "saves");
        File legacyDir = new File(savesDir, CompanionSlots.safeName(legacyKey));
        File newDir = new File(savesDir, CompanionSlots.safeName(newKey));
        if (legacyDir.getName().equals(newDir.getName())) return false;
        if (Files.exists(newDir.toPath(), LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(legacyDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            Files.createDirectories(savesDir.toPath());
            try {
                Files.move(legacyDir.toPath(), newDir.toPath(), StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(legacyDir.toPath(), newDir.toPath());
            }
            LOGGER.info("[minesystem] migrated remote save '{}' -> '{}'", legacyKey, newKey);
            return true;
        } catch (IOException | SecurityException e) {
            LOGGER.warn("[minesystem] remote save migration '{}' -> '{}' failed: {}",
                    legacyKey, newKey, e.toString());
            return false;
        }
    }
}
