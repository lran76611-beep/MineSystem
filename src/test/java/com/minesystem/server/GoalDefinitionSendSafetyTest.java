package com.minesystem.server;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A dedicated server sends its goal definitions itself, because it is the only side that can read
 * the pack's quest files. That makes the sender server code, and server code that names a
 * client-only class is a class that is not there: a dedicated server crashes with
 * {@code NoClassDefFoundError} the first time it runs.
 *
 * <p>Read from source because the failure cannot be produced without two machines - the same
 * reason the direction of every packet is pinned from {@code AisysNetwork}.
 */
class GoalDefinitionSendSafetyTest {

    private static final Path SRC = Path.of("src/main/java/com/minesystem");

    @Test
    void theSenderIsServerCodeAndNamesNoClientType() throws IOException {
        Path sender = SRC.resolve("server/GoalDefinitionSender.java");
        assertTrue(Files.exists(sender), "the server half must send the definitions it loaded");

        List<String> offenders = new ArrayList<>();
        for (String line : Files.readString(sender, StandardCharsets.UTF_8).split("\n")) {
            String code = line.split("//")[0].trim();
            if (code.isEmpty() || code.startsWith("*") || code.startsWith("/*")) continue;
            if (code.contains("com.minesystem.client") || code.contains("ClientGoal")) {
                offenders.add(code);
            }
        }
        assertTrue(offenders.isEmpty(),
                "sending the goal definitions must not touch a client class on a dedicated server: " + offenders);
    }

    @Test
    void theLoginHandshakePushesTheDefinitions() throws IOException {
        String events = Files.readString(SRC.resolve("server/QuestServerEvents.java"), StandardCharsets.UTF_8);
        int login = events.indexOf("public static void onLogin");
        assertTrue(login >= 0, "precondition: the join handshake lives here");
        String body = events.substring(login, events.indexOf("shouldReconcileFtb"));
        assertTrue(body.contains("GoalDefinitionSender.sendTo(player)"),
                "a joining client has no goal set on a dedicated server until the server sends one");
        assertTrue(body.contains("WorldIdentityPacket"),
                "and it has to learn which world it is in before it binds a save");
        assertTrue(body.indexOf("WorldIdentityPacket") < body.indexOf("ServerPresencePacket"),
                "the identity must be sent before presence, so the client never binds the address-only save");
    }

    @Test
    void onlyADedicatedServerPushesDefinitions() throws IOException {
        String sender = Files.readString(SRC.resolve("server/GoalDefinitionSender.java"), StandardCharsets.UTF_8);
        assertTrue(sender.contains("isDedicatedServer()"),
                "an integrated server already writes the folder the client reads, so it must not push a copy");
    }

    @Test
    void theWorldIdentityIsKeptInTheWorldAndSurvivesRestarts() throws IOException {
        String identity = Files.readString(SRC.resolve("server/WorldIdentity.java"), StandardCharsets.UTF_8);
        assertTrue(identity.contains("extends SavedData"), "the identity belongs to the world, not to the server jar");
        assertTrue(identity.contains("computeIfAbsent"),
                "it is created on first use inside the world's data storage and read back afterwards");
        assertTrue(identity.contains("UUID.randomUUID()"), "a new world gets a new identity");
    }
}
