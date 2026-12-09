package com.minesystem.state;

import java.util.List;
import java.util.Locale;

/**
 * Which save a connection binds to.
 *
 * <p>The key is the identity of a save, so it has to change when the world behind an address
 * changes or when a different player joins from the same client installation. A server address
 * alone does not: deleting the world on the server and creating a new one leaves the address
 * identical, and switching accounts/usernames on the same client leaves both address and world
 * identity identical.
 *
 * <p>So a remote save is keyed by the address, the random identity the server keeps in that world
 * (when the server half is present), <em>and</em> the local player's UUID.
 */
public final class WorldKeys {

    /** Used before any world has been identified at all. */
    public static final String FALLBACK = "default";

    private WorldKeys() {
    }

    /**
     * The world-scoped save key for a remote connection (without player UUID).
     * Kept for legacy migration lookup and existing contract callers.
     *
     * @param address       the server address the client is connected to, or blank
     * @param identity      the world identity the server sent, or blank when none arrived
     * @param serverPresent whether this server has the mod's server half at all
     * @return the key, or null when the connection is identified but its world is not yet known
     */
    public static String remote(String address, String identity, boolean serverPresent) {
        String ip = address == null ? "" : address.trim();
        if (ip.isEmpty()) return FALLBACK;
        String id = identity == null ? "" : identity.trim();
        if (!id.isEmpty()) return "mp_" + ip + "#" + id;
        return serverPresent ? null : "mp_" + ip;
    }

    /**
     * The player-scoped save key for a remote connection.
     *
     * @param address       the server address the client is connected to, or blank
     * @param identity      the world identity the server sent, or blank when none arrived
     * @param playerUuid    the local player's UUID from the server login profile, or blank before spawn
     * @param serverPresent whether this server has the mod's server half at all
     * @return the key, or null while either the world identity (on modded servers) or player UUID is not yet known
     */
    public static String remote(String address, String identity, String playerUuid, boolean serverPresent) {
        String ip = address == null ? "" : address.trim();
        if (ip.isEmpty()) return FALLBACK;
        String player = playerUuid == null ? "" : playerUuid.trim().toLowerCase(Locale.ROOT);
        if (player.isEmpty()) return null;
        String base = remote(ip, identity, serverPresent);
        if (base == null || FALLBACK.equals(base)) return base;
        return base + "@" + player;
    }

    /**
     * The address-only key that predates world identities; the migration source for one world.
     * Null when there is no address, so a caller cannot migrate the fallback save by accident.
     */
    public static String legacyRemote(String address) {
        String ip = address == null ? "" : address.trim();
        return ip.isEmpty() ? null : "mp_" + ip;
    }

    /**
     * Ordered pre-UUID legacy remote save keys for a player-scoped remote key.
     * World-scoped ({@code mp_<ip>#<worldId>}) is preferred over address-only ({@code mp_<ip>}).
     */
    public static List<String> legacyRemoteKeys(String remoteKey) {
        if (remoteKey == null) return List.of();
        String key = remoteKey.trim();
        if (!key.startsWith("mp_")) return List.of();
        int at = key.lastIndexOf('@');
        if (at <= 3) return List.of();
        String withoutPlayer = key.substring(0, at);
        int hash = withoutPlayer.lastIndexOf('#');
        if (hash > 3) {
            return List.of(withoutPlayer, withoutPlayer.substring(0, hash));
        }
        return List.of(withoutPlayer);
    }
}
