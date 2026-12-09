package com.minesystem.net;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkDirection;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GameplayEvidenceTransportTest {
    @Test void packetRoundTripsBoundedServerSemanticEvidence() {
        GameplayEvidencePacket packet = new GameplayEvidencePacket(UUID.randomUUID(), "first_workstation",
                "example:machine", "", "第一次放置", "regard", 1, true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            GameplayEvidencePacket.encode(packet, buffer);
            assertEquals(packet, GameplayEvidencePacket.decode(buffer));
        } finally { buffer.release(); }
        assertThrows(IllegalArgumentException.class, () -> new GameplayEvidencePacket(UUID.randomUUID(),
                "arbitrary", "x", "", "", "", 0, false));
        assertThrows(IllegalArgumentException.class, () -> new GameplayEvidencePacket(UUID.randomUUID(),
                "first_craft", "x".repeat(193), "", "", "", 0, false));
    }
    @Test void receiveSessionGuardRejectsSlotWorldOwnerAndConnectionSwitches() {
        UUID owner = UUID.randomUUID(); Object world = new Object(), connection = new Object();
        Object context = new Object(), state = new Object(), slot = new Object();
        assertTrue(GameplayEvidenceNetwork.sameCapturedSession(owner, owner, world, world, connection,
                connection, context, context, state, state, slot, slot));
        assertFalse(GameplayEvidenceNetwork.sameCapturedSession(owner, UUID.randomUUID(), world, world, connection,
                connection, context, context, state, state, slot, slot));
        assertFalse(GameplayEvidenceNetwork.sameCapturedSession(owner, owner, world, new Object(), connection,
                connection, context, context, state, state, slot, slot));
        assertFalse(GameplayEvidenceNetwork.sameCapturedSession(owner, owner, world, world, connection,
                new Object(), context, context, state, state, slot, slot));
        assertFalse(GameplayEvidenceNetwork.sameCapturedSession(owner, owner, world, world, connection,
                connection, context, context, state, new Object(), slot, slot));
        assertFalse(GameplayEvidenceNetwork.sameCapturedSession(owner, owner, world, world, connection,
                connection, context, context, state, state, slot, new Object()));
    }
    @Test void separateChannelIsOptionalAndServerToClientOnly() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/net/GameplayEvidenceNetwork.java"), StandardCharsets.UTF_8);
        assertTrue(source.contains("NetworkRegistry.acceptMissingOr(VERSION)"));
        assertTrue(source.contains("Optional.of(NetworkDirection.PLAY_TO_CLIENT)"));
        assertTrue(source.contains("sameCapturedSession"));
    }
    @Test void remoteBossAndModFactsUseTheSameDurableKeysAsLocalEvents() {
        var boss = new GameplayEvidencePacket(UUID.randomUUID(), "milestone", "minecraft:ender_dragon",
                "", "boss", "regard", 8, true).recognition();
        assertEquals("recognition:milestone:minecraft:ender_dragon", boss.affinityEventIds().get("regard"));
        var craft = new GameplayEvidencePacket(UUID.randomUUID(), "first_craft", "example:food",
                "", "craft", "curiosity", 1, false).recognition();
        var use = new GameplayEvidencePacket(UUID.randomUUID(), "first_mod_use", "example",
                "", "use", "curiosity", 1, true).recognition();
        assertEquals("recognition:first_mod_play:example", craft.affinityEventIds().get("curiosity"));
        assertEquals(craft.affinityEventIds(), use.affinityEventIds());
    }
}
