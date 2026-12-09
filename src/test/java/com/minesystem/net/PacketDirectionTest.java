package com.minesystem.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which way each packet is allowed to travel, and which side its handler may touch.
 *
 * <p>Both of these are invisible until a real connection exists, and both fail badly there. A
 * packet registered without a direction is accepted from either side, so a client can send a
 * server-to-client message - and those handlers name client-only classes, which on a dedicated
 * server is a class that is not present. So the rule is pinned here by reading the registration
 * source: it is the only place that can be checked without two machines.
 */
class PacketDirectionTest {

    private static final Path NETWORK = Path.of(
            "src/main/java/com/minesystem/net/AisysNetwork.java");

    /** The registration calls, each with the direction it declares. */
    private static List<String> registrations() throws IOException {
        String source = Files.readString(NETWORK, StandardCharsets.UTF_8);
        List<String> found = new ArrayList<>();
        // Each registerMessage( ... ) up to the matching semicolon.
        Matcher matcher = Pattern.compile("registerMessage\\([^;]*?;", Pattern.DOTALL).matcher(source);
        while (matcher.find()) found.add(matcher.group());
        return found;
    }

    @Test
    void everyPacketDeclaresADirection() throws IOException {
        // The defect this exists for: registering without one leaves the message acceptable from
        // either side, which is both a spoofing hole and a crash on a dedicated server.
        List<String> registrations = registrations();
        assertFalse(registrations.isEmpty(), "precondition: packets are registered here");
        for (String registration : registrations) {
            assertTrue(registration.contains("Optional.of(NetworkDirection."),
                    "a packet was registered without a direction:" + System.lineSeparator() + registration);
        }
    }

    @Test
    void allTwentyTwoPacketsAreRegistered() throws IOException {
        assertEquals(22, registrations().size());
    }

    @Test
    void shopPacketsHaveServerOwnedDirections() throws IOException {
        String source = Files.readString(NETWORK, StandardCharsets.UTF_8);
        assertDirection(source, "ShopSyncPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ShopBuyPacket", "PLAY_TO_SERVER");
        assertDirection(source, "ShopResultPacket", "PLAY_TO_CLIENT");
    }


    @Test
    void clientRequestsGoToTheServerAndAnswersComeBack() throws IOException {
        String source = Files.readString(NETWORK, StandardCharsets.UTF_8);

        // The three a client sends, because it is the side that observes.
        assertDirection(source, "StepProgressPacket", "PLAY_TO_SERVER");
        assertDirection(source, "ClaimRewardPacket", "PLAY_TO_SERVER");
        assertDirection(source, "QuestMutatePacket", "PLAY_TO_SERVER");

        // The four the server sends: three because it owns the answer, and one because a clicked
        // chat line is run by the server while the panel it names lives on the client.
        assertDirection(source, "QuestSyncPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "RewardResultPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ServerPresencePacket", "PLAY_TO_CLIENT");
        assertDirection(source, "OpenPanelPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ConfirmStepPacket", "PLAY_TO_SERVER");
        assertDirection(source, "GoalRequestPacket", "PLAY_TO_SERVER");
        assertDirection(source, "GoalSyncPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "QuestOperationResultPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ShareCardPacket", "PLAY_TO_SERVER");
        assertDirection(source, "ReceiveCardPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ShareCardResultPacket", "PLAY_TO_CLIENT");
    }

    private static void assertDirection(String source, String packet, String direction) {
        Matcher matcher = Pattern.compile("registerMessage\\([^;]*?" + packet + "[^;]*?;",
                Pattern.DOTALL).matcher(source);
        assertTrue(matcher.find(), packet + " is not registered");
        String registration = matcher.group();
        assertTrue(registration.contains(direction),
                packet + " must be " + direction + ":" + System.lineSeparator() + registration);
    }

    @Test
    void theServerSideNeverNamesAClientClass() throws IOException {
        // The other half of the same concern: the server half must not reference anything that only
        // exists on a client, or a dedicated server would fail the moment a quest was reported.
        Path dir = Path.of("src/main/java/com/minesystem/server");
        List<String> offenders = new ArrayList<>();
        try (var files = Files.list(dir)) {
            for (Path file : files.toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                // Past the imports and past the prose: a doc comment may name a class it is
                // explaining away, but the code may not use one.
                for (String line : source.split("\n")) {
                    String code = line.split("//")[0].trim();
                    if (code.isEmpty() || code.startsWith("*") || code.startsWith("/*")) continue;
                    if (code.contains("com.minesystem.client")) {
                        offenders.add(file.getFileName() + ": " + code);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "the server half must not touch client classes: " + offenders);
    }

    @Test
    void theConditionEngineIsBuiltForBothSides() throws IOException {
        // It was annotated client-only by mistake, which made the server half impossible; the server
        // half needs it to decide what a reported number means. So it must stay side-agnostic.
        for (String name : new String[]{"ConditionEngine", "Checks", "Targets"}) {
            String source = Files.readString(
                    Path.of("src/main/java/com/minesystem/conditions/" + name + ".java"),
                    StandardCharsets.UTF_8);
            assertFalse(source.contains("@OnlyIn"),
                    name + " must be usable on both sides: the server decides with it too");
        }
    }

    @Test
    void terminalLinkAndDedicatedServerSyncUseTheVersionTwelveBoundary() throws IOException {
        String source = Files.readString(NETWORK, StandardCharsets.UTF_8);
        assertTrue(source.contains("VERSION = \"12\""));
        // The client reports its link; the server owns the inventory the terminal leaves.
        assertDirection(source, "TerminalLinkedPacket", "PLAY_TO_SERVER");
        assertDirection(source, "WorldIdentityPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "GoalDefinitionPacket", "PLAY_TO_CLIENT");
        assertDirection(source, "ClientRouteSharePacket", "PLAY_TO_SERVER");
        assertDirection(source, "ServerSharedRoutePacket", "PLAY_TO_CLIENT");
    }
}