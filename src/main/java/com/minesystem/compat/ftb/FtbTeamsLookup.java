package com.minesystem.compat.ftb;

import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * The one place that names FTB Teams' API types.
 *
 * <p>Kept deliberately tiny and separate. A class that mentions {@code FTBTeamsAPI} cannot be loaded
 * without it, so the "is the mod installed" check must live in another class - which is what
 * {@link FtbTeamsResolver} is. If this class were merged into that one, a client or server without
 * ftbteams would fail to load the resolver itself, and the whole reader would go with it.
 */
final class FtbTeamsLookup {

    private FtbTeamsLookup() {
    }

    /** The player's team id, asked of the mod that owns the question. */
    static UUID teamId(ServerPlayer player) {
        var api = dev.ftb.mods.ftbteams.api.FTBTeamsAPI.api();
        if (api == null || !api.isManagerLoaded()) return null;
        // getTeamForPlayer, not getPlayerTeamForPlayer: a party member's progress is the party's, and
        // that is the team whose file holds the quest data.
        return api.getManager().getTeamForPlayer(player)
                .map(team -> team.getTeamId())
                .orElse(null);
    }

    /**
     * True when the player's FTB Quests team is shared with other players (or is a server team);
     * false when the player is on a solo personal team or single-member party; null when unavailable.
     */
    static Boolean isSharedTeam(ServerPlayer player) {
        var api = dev.ftb.mods.ftbteams.api.FTBTeamsAPI.api();
        if (api == null || !api.isManagerLoaded()) return null;
        return api.getManager().getTeamForPlayer(player)
                .map(team -> FtbTeamsResolver.isSharedTeamMembership(
                        team.isServerTeam(), team.isPlayerTeam(), team.getMembers(), player.getUUID()))
                .orElse(null);
    }
}