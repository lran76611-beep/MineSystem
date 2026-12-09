package com.minesystem.state;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A remote save used to be identified by the server address alone, so deleting the world on the
 * server and creating a new one kept the old persona - and, because the client then still reported
 * "this player is linked" on activation, the server stopped granting the terminal to anybody else.
 *
 * <p>These are the parts of the fix that are pure data: which key a connection binds to, and
 * whether the one-off move of an existing save happens exactly once.
 */
class WorldIdentityMigrationTest {

    private static final String ADDRESS = "play.example.org:25565";
    private static final String LONG_ADDRESS = "very-long-modded-minecraft-community-server.subdomain.example.org:32895";
    private static final String UUID_A = "5f0d1f8e-6d1a-4a37-9c6e-2a1d3f4b5c6d";
    private static final String UUID_B = "0b6c3c1a-2f5e-4d8a-8b7c-9d0e1f2a3b4c";
    private static final String PLAYER_1 = "11111111-2222-3333-4444-555555555555";
    private static final String PLAYER_2 = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";

    private static File saveDir(Path config, String key) {
        return config.resolve("minesystem").resolve("saves")
                .resolve(CompanionSlots.safeName(key)).toFile();
    }

    @Test
    void theRemoteKeyCarriesTheWorldIdentity() {
        assertEquals("mp_" + ADDRESS, WorldKeys.remote(ADDRESS, "", false),
                "a server without our half keeps the address-only save");
        assertEquals("mp_" + ADDRESS + "#" + UUID_A, WorldKeys.remote(ADDRESS, UUID_A, true),
                "the world's identity is part of the save key");
        assertNotEquals(WorldKeys.remote(ADDRESS, UUID_A, true), WorldKeys.remote(ADDRESS, UUID_B, true),
                "a recreated world must not resolve to the previous world's save");
        assertEquals(WorldKeys.FALLBACK, WorldKeys.remote("", UUID_A, true));
    }

    @Test
    void noSaveIsBoundBeforeTheIdentityArrives() {
        assertNull(WorldKeys.remote(ADDRESS, "", true),
                "a server with our half must never fall back to the address-only save while the"
                        + " identity is still on its way: doing so creates or adopts files for a world"
                        + " that cannot be named yet");
        assertNull(WorldKeys.remote(ADDRESS, "   ", true), "blank is not an identity");
    }

    @Test
    void theFirstIdentityAdoptsTheLegacySave(@TempDir Path config) throws Exception {
        File legacy = saveDir(config, WorldKeys.legacyRemote(ADDRESS));
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "old conversation",
                StandardCharsets.UTF_8);

        String current = WorldKeys.remote(ADDRESS, UUID_A, true);
        assertTrue(WorldMigration.migrateLegacySave(config.toFile(), WorldKeys.legacyRemote(ADDRESS), current),
                "the world that exists now must keep its persona and chat");
        assertFalse(legacy.exists(), "the legacy save is moved rather than left behind for the next world");
        assertEquals("old conversation", Files.readString(
                        saveDir(config, current).toPath().resolve("slots/s1/chat.jsonl"), StandardCharsets.UTF_8),
                "the adopted save is the one the client now reads");
    }

    @Test
    void aRecreatedWorldStartsFresh(@TempDir Path config) throws Exception {
        File legacy = saveDir(config, WorldKeys.legacyRemote(ADDRESS));
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "old conversation",
                StandardCharsets.UTF_8);
        String first = WorldKeys.remote(ADDRESS, UUID_A, true);
        assertTrue(WorldMigration.migrateLegacySave(config.toFile(), WorldKeys.legacyRemote(ADDRESS), first));

        String recreated = WorldKeys.remote(ADDRESS, UUID_B, true);
        assertFalse(WorldMigration.migrateLegacySave(config.toFile(), WorldKeys.legacyRemote(ADDRESS), recreated),
                "a world created after the migration has no legacy save to adopt");
        assertFalse(Files.exists(saveDir(config, recreated).toPath()),
                "and starts with no save of its own, rather than inheriting the previous world's");
        assertTrue(Files.exists(saveDir(config, first).toPath()), "the existing world's save is untouched");
    }

    @Test
    void anIdentityThatAlreadyHasASaveIsNeverOverwritten(@TempDir Path config) throws Exception {
        File legacy = saveDir(config, WorldKeys.legacyRemote(ADDRESS));
        Files.createDirectories(legacy.toPath());
        Files.writeString(legacy.toPath().resolve("keep.json"), "legacy", StandardCharsets.UTF_8);
        String current = WorldKeys.remote(ADDRESS, UUID_A, true);
        File target = saveDir(config, current);
        Files.createDirectories(target.toPath());
        Files.writeString(target.toPath().resolve("keep.json"), "current", StandardCharsets.UTF_8);

        assertFalse(WorldMigration.migrateLegacySave(config.toFile(), WorldKeys.legacyRemote(ADDRESS), current),
                "an existing identity save is authoritative");
        assertEquals("current", Files.readString(target.toPath().resolve("keep.json"), StandardCharsets.UTF_8));
        assertEquals("legacy", Files.readString(legacy.toPath().resolve("keep.json"), StandardCharsets.UTF_8));
    }

    @Test
    void aWaitingContextBindsNoFilesAtAll(@TempDir Path dir) throws Exception {
        CompanionContext context = new CompanionContext(dir.toFile());
        context.refresh((String) null);

        assertNull(context.boundWorldKey(), "an unidentified connection has no world key");
        assertNull(context.state(), "and no companion state is loaded");
        assertFalse(Files.exists(dir.resolve("minesystem/saves")),
                "no save directory may be created before the world the player is in is known");
    }

    @Test
    void serverWorldIdentityGeneratesRandomUuidAndSurvivesNbtReload() {
        com.minesystem.server.WorldIdentity created = new com.minesystem.server.WorldIdentity();
        com.minesystem.server.WorldIdentity otherWorld = new com.minesystem.server.WorldIdentity();
        assertFalse(created.id().isBlank());
        assertNotEquals(created.id(), otherWorld.id(), "each new world gets its own UUID");
        assertTrue(created.isDirty(), "newly created identity must be marked dirty so DataStorage writes it");

        net.minecraft.nbt.CompoundTag tag = created.save(new net.minecraft.nbt.CompoundTag());
        com.minesystem.server.WorldIdentity reloaded = com.minesystem.server.WorldIdentity.load(tag);
        assertEquals(created.id(), reloaded.id(), "reloading from world NBT preserves the exact identity");
    }

    @Test
    void playerUuidIsolatesRemoteSavesEvenOnLongHostnames() {
        assertEquals("mp_" + ADDRESS + "#" + UUID_A + "@" + PLAYER_1,
                WorldKeys.remote(ADDRESS, UUID_A, PLAYER_1.toUpperCase(java.util.Locale.ROOT), true));
        assertEquals("mp_" + ADDRESS + "@" + PLAYER_1,
                WorldKeys.remote(ADDRESS, "", PLAYER_1, false));
        assertNull(WorldKeys.remote(ADDRESS, UUID_A, "", true),
                "must wait until the local player's UUID is known before binding a remote save");
        assertNull(WorldKeys.remote(ADDRESS, "", "   ", false),
                "unmodded servers also wait for the player UUID");
        assertNull(WorldKeys.remote(ADDRESS, "", PLAYER_1, true),
                "modded servers still wait for the world identity even after the player spawns");
        assertEquals(WorldKeys.FALLBACK, WorldKeys.remote("", UUID_A, PLAYER_1, true));

        String longKeyP1 = WorldKeys.remote(LONG_ADDRESS, UUID_A, PLAYER_1, true);
        String longKeyP2 = WorldKeys.remote(LONG_ADDRESS, UUID_A, PLAYER_2, true);
        String longKeyWorldB = WorldKeys.remote(LONG_ADDRESS, UUID_B, PLAYER_1, true);
        assertNotEquals(longKeyP1, longKeyP2);
        String safeP1 = CompanionSlots.safeName(longKeyP1);
        String safeP2 = CompanionSlots.safeName(longKeyP2);
        String safeWorldB = CompanionSlots.safeName(longKeyWorldB);
        assertTrue(safeP1.length() <= 96 && safeP2.length() <= 96 && safeWorldB.length() <= 96);
        assertNotEquals(safeP1, safeP2, "truncating to 96 chars must never collide two players on the same server");
        assertNotEquals(safeP1, safeWorldB, "truncating to 96 chars must never collide two worlds on the same server");
    }

    @Test
    void firstPlayerAdoptsLegacyWorldScopedSaveAndSecondPlayerStartsFresh(@TempDir Path config) throws Exception {
        String worldScopedLegacy = WorldKeys.remote(ADDRESS, UUID_A, true);
        File legacy = saveDir(config, worldScopedLegacy);
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("active.json"), "{\"active\":\"s1\",\"activated\":true}",
                StandardCharsets.UTF_8);
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "player one conversation",
                StandardCharsets.UTF_8);

        String playerOneKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_1, true);
        String playerTwoKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_2, true);

        CompanionContext ctx = new CompanionContext(config.toFile());
        assertTrue(ctx.refresh(playerOneKey));
        assertFalse(legacy.exists(), "legacy world-scoped directory is moved once to the first joining player");
        assertEquals("player one conversation", Files.readString(
                saveDir(config, playerOneKey).toPath().resolve("slots/s1/chat.jsonl"), StandardCharsets.UTF_8));

        // Switching to a second username/UUID on the same client and server starts completely fresh.
        assertTrue(ctx.refresh(playerTwoKey));
        assertFalse(ctx.isActivated(), "second player must not inherit the first player's activation");
        assertTrue(ctx.chatStore().history().isEmpty(), "second player must not inherit the first player's chat");
        assertFalse(Files.exists(saveDir(config, playerTwoKey).toPath().resolve("slots/s1/chat.jsonl")));
        assertTrue(Files.exists(saveDir(config, playerOneKey).toPath().resolve("slots/s1/chat.jsonl")),
                "first player's save remains intact");
    }

    @Test
    void firstPlayerAdoptsAddressOnlyLegacySaveWhenNoWorldScopedSaveExists(@TempDir Path config) throws Exception {
        File legacy = saveDir(config, WorldKeys.legacyRemote(ADDRESS));
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "ancient conversation",
                StandardCharsets.UTF_8);

        String playerOneKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_1, true);
        String playerTwoKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_2, true);

        assertTrue(WorldMigration.migrateRemoteSave(config.toFile(), ADDRESS, UUID_A, PLAYER_1, true));
        assertFalse(legacy.exists());
        assertEquals("ancient conversation", Files.readString(
                saveDir(config, playerOneKey).toPath().resolve("slots/s1/chat.jsonl"), StandardCharsets.UTF_8));
        assertFalse(WorldMigration.migrateRemoteSave(config.toFile(), ADDRESS, UUID_A, PLAYER_2, true));
        assertFalse(Files.exists(saveDir(config, playerTwoKey).toPath()));
    }

    @Test
    void unmoddedServerMigratesAddressOnlySaveOnceAndIsolatesPlayers(@TempDir Path config) throws Exception {
        File legacy = saveDir(config, WorldKeys.legacyRemote(ADDRESS));
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "vanilla conversation",
                StandardCharsets.UTF_8);

        String playerOneKey = WorldKeys.remote(ADDRESS, "", PLAYER_1, false);
        String playerTwoKey = WorldKeys.remote(ADDRESS, "", PLAYER_2, false);

        assertTrue(WorldMigration.migrateRemoteSave(config.toFile(), ADDRESS, "", PLAYER_1, false));
        assertFalse(legacy.exists());
        assertEquals("vanilla conversation", Files.readString(
                saveDir(config, playerOneKey).toPath().resolve("slots/s1/chat.jsonl"), StandardCharsets.UTF_8));
        assertFalse(WorldMigration.migrateRemoteSave(config.toFile(), ADDRESS, "", PLAYER_2, false));
        assertFalse(Files.exists(saveDir(config, playerTwoKey).toPath()));
    }

    @Test
    void unlinkedNewPlayerDoesNotStealLegacySaveWhileOriginalLinkedPlayerAdoptsIt(@TempDir Path config) throws Exception {
        String worldScopedLegacy = WorldKeys.remote(ADDRESS, UUID_A, true);
        File legacy = saveDir(config, worldScopedLegacy);
        Files.createDirectories(legacy.toPath().resolve("slots/s1"));
        Files.writeString(legacy.toPath().resolve("active.json"), "{\"active\":\"s1\",\"activated\":true}",
                StandardCharsets.UTF_8);
        Files.writeString(legacy.toPath().resolve("slots/s1/chat.jsonl"), "original player conversation",
                StandardCharsets.UTF_8);

        String playerOneKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_1, true);
        String playerTwoKey = WorldKeys.remote(ADDRESS, UUID_A, PLAYER_2, true);

        // Brand-new username joins first (server reports playerLinked=false -> allowLegacyMigration=false):
        // must start fresh and leave the legacy save untouched for the original linked account.
        CompanionContext ctx = new CompanionContext(config.toFile());
        assertTrue(ctx.refresh(playerTwoKey, false));
        assertFalse(ctx.isActivated(), "unlinked new player must not inherit old activation");
        assertFalse(ctx.migratedLegacyFor(playerTwoKey));
        assertTrue(legacy.exists(), "legacy pre-UUID save stays on disk for the original linked player");

        // Original linked account joins later (server reports playerLinked=true -> allowLegacyMigration=true):
        assertTrue(ctx.refresh(playerOneKey, true));
        assertTrue(ctx.migratedLegacyFor(playerOneKey));
        assertFalse(legacy.exists(), "legacy save moves once the linked owner logs in");
        assertEquals("original player conversation", Files.readString(
                saveDir(config, playerOneKey).toPath().resolve("slots/s1/chat.jsonl"), StandardCharsets.UTF_8));
    }

    @Test
    void worldIdentityPacketRoundTripsOptionalPlayerLinkedForVersionTwelveCompat() {
        var legacyBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        com.minesystem.net.WorldIdentityPacket.encode(new com.minesystem.net.WorldIdentityPacket(UUID_A), legacyBuf);
        var decodedLegacy = com.minesystem.net.WorldIdentityPacket.decode(legacyBuf);
        assertEquals(UUID_A, decodedLegacy.worldIdentity());
        assertFalse(decodedLegacy.playerLinkedKnown());
        assertFalse(decodedLegacy.playerLinked());

        var unlinkedBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        com.minesystem.net.WorldIdentityPacket.encode(new com.minesystem.net.WorldIdentityPacket(UUID_A, false), unlinkedBuf);
        var decodedUnlinked = com.minesystem.net.WorldIdentityPacket.decode(unlinkedBuf);
        assertEquals(UUID_A, decodedUnlinked.worldIdentity());
        assertTrue(decodedUnlinked.playerLinkedKnown());
        assertFalse(decodedUnlinked.playerLinked());

        var linkedBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        com.minesystem.net.WorldIdentityPacket.encode(new com.minesystem.net.WorldIdentityPacket(UUID_A, true), linkedBuf);
        var decodedLinked = com.minesystem.net.WorldIdentityPacket.decode(linkedBuf);
        assertEquals(UUID_A, decodedLinked.worldIdentity());
        assertTrue(decodedLinked.playerLinkedKnown());
        assertTrue(decodedLinked.playerLinked());

        // Older 0.15.232/233 client only reads the string prefix and ignores the trailing byte.
        var oldClientBuf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        com.minesystem.net.WorldIdentityPacket.encode(new com.minesystem.net.WorldIdentityPacket(UUID_A, true), oldClientBuf);
        assertEquals(UUID_A, oldClientBuf.readUtf(4096));
    }
}
