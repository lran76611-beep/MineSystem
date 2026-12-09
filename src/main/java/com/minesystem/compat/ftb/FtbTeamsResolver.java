package com.minesystem.compat.ftb;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Asks FTB Teams which team a player is on.
 *
 * <p>This replaced a scan of the save files, and the reason is not convenience - it is correctness.
 * Files are a snapshot: a player who formed or left a party a moment ago, or whose team data has not
 * been written yet, would be resolved to the wrong team by reading disk, and the wrong team means
 * reading <em>somebody else's</em> finished quests into their ledger. The API is the live answer, and
 * it is the side that owns the question.
 *
 * <p>Depending on it is safe because FTB Quests declares ftbteams a mandatory dependency: wherever
 * there is anything to import, this mod is installed. Nothing is required at runtime beyond that -
 * the class is loaded only when the mod list says the mod is there.
 *
 * <p>That last part is the whole reason this is a separate class rather than a branch inside the
 * reader: naming {@code FTBTeamsAPI} in a method's body is enough to make the verifier resolve it
 * when the class is loaded, so a single class must never mix "the mod is absent" with a reference to
 * it. Here the absent case returns before the reference is reached, and the loading class is only
 * touched from {@link #resolve}, behind that check.
 */
public final class FtbTeamsResolver {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** FTB Teams' mod id, as its own metadata declares it. */
    public static final String MOD_ID = "ftbteams";

    private FtbTeamsResolver() {
    }

    /** True when the team API can be asked at all. */
    public static boolean available() {
        try {
            return ModList.get() != null && ModList.get().isLoaded(MOD_ID);
        } catch (Throwable t) {
            // A mod list that cannot be read at this point in startup is not a reason to fail.
            return false;
        }
    }

    /**
     * The team file to read for a player, worked out through the API.
     *
     * <p>The team's id names its file, so this is all that is needed to find the progress.
     *
     * @return the file to read, or null when the mod is absent or the answer is not available yet
     */
    public static File teamFileFor(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return null;
        if (!available()) return null;
        try {
            Path root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
            UUID teamId = teamIdOf(player);
            if (teamId == null) return null;

            File dir = new File(root.resolve("ftbquests").toFile(), "");
            File file = new File(dir, teamId + ".snbt");
            if (file.isFile()) return file;

            // The id did not name a file. Rather than guess, say so: the caller falls back, and a
            // wrong team would mean reading another player's history.
            LOGGER.info("[minesystem] ftbteams says {} is on team {}, but no such file exists",
                    player.getName().getString(), teamId);
            return null;
        } catch (Throwable t) {
            // Anything at all from the API is non-fatal: the file scan is still there as a fallback.
            LOGGER.warn("[minesystem] ftbteams lookup failed for {}: {}",
                    player.getName().getString(), t.toString());
            return null;
        }
    }

    /** The team's id, or null when the API cannot say. */
    static UUID teamIdOf(ServerPlayer player) {
        // Loaded in its own class so that a client or server without ftbteams never resolves it.
        return FtbTeamsLookup.teamId(player);
    }

    /**
     * True when the player's FTB Quests progress comes from a shared multi-member team (or when
     * team membership cannot be verified, failing closed). False only when FTB Teams confirms a
     * solo personal team or single-member party belonging solely to this player.
     */
    public static boolean isSharedTeam(ServerPlayer player) {
        if (player == null || !available()) return true;
        try {
            Boolean shared = isSharedTeamOf(player);
            return shared == null || shared;
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] ftbteams shared-team lookup failed for {}: {}",
                    player.getName().getString(), t.toString());
            return true;
        }
    }

    static Boolean isSharedTeamOf(ServerPlayer player) {
        return FtbTeamsLookup.isSharedTeam(player);
    }

    /** Pure attribution rule shared by live FTB Teams checks and offline tests. */
    static boolean isSharedTeamMembership(boolean serverTeam, boolean playerTeam,
                                          java.util.Collection<UUID> members, UUID playerId) {
        if (playerId == null || serverTeam) return true;
        if (playerTeam) return false;
        return members == null || members.size() != 1 || !members.contains(playerId);
    }
}