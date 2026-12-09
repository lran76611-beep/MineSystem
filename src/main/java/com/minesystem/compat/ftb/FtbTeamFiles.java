package com.minesystem.compat.ftb;

import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.slf4j.Logger;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Finds which of FTB's team files belongs to a player.
 *
 * <p>FTB stores quest progress per <em>team</em>, not per player, in {@code <world>/ftbquests/<team
 * uuid>.snbt} - so reading a player's progress means knowing their team first, and that question
 * belongs to FTB Teams.
 *
 * <p>So it is asked there first (see {@link FtbTeamsResolver}). The answer is live, which the files
 * are not: a player who formed or left a party a moment ago, or whose team has not been written to
 * disk yet, would be resolved to the wrong team by reading files - and the wrong team means reading
 * someone else's finished quests into their ledger.
 *
 * <p>The file scan below remains as a fallback for when the API cannot answer - the mod is not
 * present, or its manager is not up yet on a server that is still starting. Two ways, in order:
 *
 * <ol>
 *   <li>the file named after the player's own uuid, which FTB Teams documents as the id of a player
 *       not in a party;</li>
 *   <li>any file whose {@code player_data} names them - which catches a party member whose
 *       per-player settings have been written.</li>
 * </ol>
 *
 * <p>When nothing applies the answer is <em>unknown</em> and this says so rather than guessing: the
 * wrong team would mean attributing one player's finished quests to another, which is worse than not
 * reading them at all.
 */
public final class FtbTeamFiles {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** The folder FTB keeps team data in, inside a world root. */
    public static final String FOLDER = "ftbquests";

    private FtbTeamFiles() {
    }

    /** FTB's team-data folder inside a world, whether or not it exists. */
    public static File folder(Path worldRoot) {
        return worldRoot == null ? null : worldRoot.resolve(FOLDER).toFile();
    }

    /**
     * The team file belonging to a player, or null when it cannot be determined.
     *
     * <p>Null is a real answer here - see the class note - so callers must treat it as "unknown"
     * rather than "no progress".
     */
    public static File forPlayer(Path worldRoot, UUID player) {
        File dir = folder(worldRoot);
        if (dir == null || player == null || !dir.isDirectory()) return null;

        // 1. The player's own team, which is how anyone playing alone is stored, and the answer for
        //    a party member whose team file has been written.
        File own = new File(dir, player + ".snbt");
        if (own.isFile()) return own;

        // 2. A party team that names them in its per-player data.
        File byMembership = byPlayerData(dir, player);
        if (byMembership != null) return byMembership;

        LOGGER.info("[minesystem] no FTB team file for {} in {}; progress not read",
                player, dir);
        return null;
    }

    /**
     * The team file for a player, asking FTB Teams first and falling back to the files.
     *
     * <p>The order matters and is not interchangeable: the API is the live answer, the files are a
     * snapshot that can be stale by a party change.
     *
     * @return the file to read, or null when neither route can say
     */
    public static File resolve(net.minecraft.server.MinecraftServer server,
                               net.minecraft.server.level.ServerPlayer player) {
        if (server == null || player == null) return null;
        // Asked first, because it is the authoritative and current answer.
        File live = FtbTeamsResolver.teamFileFor(server, player);
        if (live != null) return live;
        // Otherwise the files, which is all that is available when the mod is absent or its manager
        // is not up yet.
        Path root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
        return forPlayer(root, player.getUUID());
    }

    /** Scans the folder for a team file whose per-player data names this player. */
    private static File byPlayerData(File dir, UUID player) {
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".snbt"));
        if (files == null) return null;
        // Sorted so which file is chosen does not depend on the filesystem's own order.
        List<File> ordered = new ArrayList<>(List.of(files));
        ordered.sort(java.util.Comparator.comparing(File::getName));

        String key = player.toString();
        for (File file : ordered) {
            CompoundTag nbt = FtbImport.readSnbt(file.toPath());
            if (nbt == null) continue;
            if (nbt.getCompound("player_data").contains(key, Tag.TAG_COMPOUND)) return file;
        }
        return null;
    }

    /** How many team files a world has, for diagnostics. */
    public static int count(Path worldRoot) {
        File dir = folder(worldRoot);
        File[] files = dir == null ? null : dir.listFiles((d, name) -> name.toLowerCase().endsWith(".snbt"));
        return files == null ? 0 : files.length;
    }
}