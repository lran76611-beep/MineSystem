package com.minesystem.state;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** Removes only path-scoped companion data after Minecraft has deleted that local world. */
public final class WorldCompanionCleanup {
    private static final Logger LOGGER = LogUtils.getLogger();

    private WorldCompanionCleanup() {}

    /** Shared with binding: display names never identify a world. */
    public static String singleplayerKey(Path world) {
        return "sp_" + world.toAbsolutePath().normalize();
    }

    /**
     * The caller must be the successful delete callback. Missing directories alone are not
     * evidence of deletion (a save drive may be offline), so there is deliberately no startup scan.
     * The existence check is a second guard against failed deletes or a recreated world.
     */
    public static boolean deleteAfterWorldRemoval(Path configDir, Path world) {
        if (configDir == null || world == null) return false;
        Path deleted = world.toAbsolutePath().normalize();
        if (deleted.getParent() == null || !Files.notExists(deleted, LinkOption.NOFOLLOW_LINKS)) return false;
        Path base;
        try {
            if (Files.notExists(configDir, LinkOption.NOFOLLOW_LINKS)) return true;
            base = configDir.toRealPath().resolve("minesystem");
        } catch (IOException | SecurityException e) {
            LOGGER.warn("[minesystem] cannot resolve companion cleanup directory: {}", e.toString());
            return false;
        }
        String key = CompanionSlots.safeName(singleplayerKey(deleted));
        boolean success = true;
        for (Path target : new Path[]{base.resolve("saves").resolve(key),
                base.resolve("worlds").resolve(key), base.resolve("quests").resolve(key + ".json")}) {
            try {
                deleteOwnedPath(base, target);
            } catch (IOException | SecurityException e) {
                success = false;
                LOGGER.warn("[minesystem] world deleted but companion cleanup failed for {}: {}",
                        target, e.toString());
            }
        }
        return success;
    }

    private static void deleteOwnedPath(Path base, Path target) throws IOException {
        // Never traverse a redirected parent, including Windows junctions resolving elsewhere.
        if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)) return;
        if (!base.toRealPath().equals(base)) throw new IOException("Redirected companion directory");
        Path parent = target.getParent();
        if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) return;
        if (!parent.toRealPath().equals(parent)) throw new IOException("Redirected companion parent");
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        // A linked root belongs to the path, but its contents do not. Delete only the link.
        if (Files.isSymbolicLink(target) || !target.toRealPath().equals(target)) {
            Files.delete(target);
            return;
        }
        Files.walkFileTree(target, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (!dir.toRealPath().equals(dir)) {
                    Files.delete(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
