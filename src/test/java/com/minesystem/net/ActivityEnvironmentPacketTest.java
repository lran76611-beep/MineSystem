package com.minesystem.net;

import com.minesystem.activity.ActivityEnvironmentSample;
import com.minesystem.activity.ActivityEvent;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityEnvironmentPacketTest {
    @Test void subscriptionWireContainsOnlyTokenAndStrictBooleanFlag() {
        UUID token = UUID.randomUUID();
        ActivityEnvironmentSubscriptionPacket packet = new ActivityEnvironmentSubscriptionPacket(token, true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ActivityEnvironmentSubscriptionPacket.encode(packet, buffer);
            assertEquals(17, buffer.readableBytes());
            assertEquals(packet, ActivityEnvironmentSubscriptionPacket.decode(buffer));
            assertFalse(buffer.isReadable());
            assertEquals(List.of("token", "enabled"),
                    java.util.Arrays.stream(ActivityEnvironmentSubscriptionPacket.class.getRecordComponents())
                            .map(java.lang.reflect.RecordComponent::getName).toList());
        } finally {
            buffer.release();
        }
    }

    @Test void subscriptionRejectsInvalidFlagAndAnyTrailingBytes() {
        FriendlyByteBuf badFlag = new FriendlyByteBuf(Unpooled.buffer());
        try {
            badFlag.writeUUID(UUID.randomUUID());
            badFlag.writeByte(2);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentSubscriptionPacket.decode(badFlag));
        } finally {
            badFlag.release();
        }
        FriendlyByteBuf trailing = new FriendlyByteBuf(Unpooled.buffer());
        try {
            trailing.writeUUID(UUID.randomUUID());
            trailing.writeByte(0);
            trailing.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentSubscriptionPacket.decode(trailing));
        } finally {
            trailing.release();
        }
    }

    @Test void sampleRoundTripsSortedImmutableAndServerOnly() {
        ActivityEnvironmentSample sample = sample();
        assertEquals(List.of("minecraft:desert_pyramid", "minecraft:village_plains"), sample.structures());
        ActivityEnvironmentPacket packet = new ActivityEnvironmentPacket(UUID.randomUUID(), 1, sample);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ActivityEnvironmentPacket.encode(packet, buffer);
            assertEquals(packet, ActivityEnvironmentPacket.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
        assertThrows(UnsupportedOperationException.class, () -> sample.structures().clear());
        ActivityEnvironmentSample client = new ActivityEnvironmentSample(99, "minecraft:overworld", "unknown",
                1, 2, 3, "unknown", ActivityEnvironmentSample.Sky.UNKNOWN,
                ActivityEnvironmentSample.StructureStatus.UNKNOWN, List.of(), ActivityEvent.Source.CLIENT, false);
        assertThrows(IllegalArgumentException.class, () -> new ActivityEnvironmentPacket(UUID.randomUUID(), 1, client));
        assertThrows(IllegalArgumentException.class, () -> new ActivityEnvironmentPacket(UUID.randomUUID(), 0, sample));
    }

    @Test void sampleDecodeRejectsOversizedFramesTrailingDataEnumsCountsAndInvalidCoordinates() {
        FriendlyByteBuf oversized = new FriendlyByteBuf(Unpooled.buffer());
        try {
            oversized.writeZero(ActivityEnvironmentPacket.MAX_WIRE_BYTES + 1);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentPacket.decode(oversized));
        } finally {
            oversized.release();
        }

        FriendlyByteBuf trailing = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ActivityEnvironmentPacket.encode(new ActivityEnvironmentPacket(UUID.randomUUID(), 1, sample()), trailing);
            trailing.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentPacket.decode(trailing));
        } finally {
            trailing.release();
        }

        FriendlyByteBuf badCount = samplePrefix();
        try {
            badCount.writeByte(255);
            badCount.writeByte(0);
            badCount.writeByte(17);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentPacket.decode(badCount));
        } finally {
            badCount.release();
        }

        FriendlyByteBuf badEnum = samplePrefix(255, ActivityEnvironmentSample.StructureStatus.KNOWN.ordinal(), 0);
        try {
            badEnum.writeByte(0);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentPacket.decode(badEnum));
        } finally {
            badEnum.release();
        }

        FriendlyByteBuf unknownWithStructures = samplePrefix(ActivityEnvironmentSample.Sky.UNKNOWN.ordinal(),
                ActivityEnvironmentSample.StructureStatus.UNKNOWN.ordinal(), 0);
        try {
            unknownWithStructures.writeByte(1);
            unknownWithStructures.writeUtf("minecraft:village_plains", ActivityEnvironmentSample.MAX_ID);
            assertThrows(IllegalArgumentException.class, () -> ActivityEnvironmentPacket.decode(unknownWithStructures));
        } finally {
            unknownWithStructures.release();
        }

        assertThrows(IllegalArgumentException.class, () -> new ActivityEnvironmentSample(1,
                "minecraft:overworld", "unknown", Double.NaN, 2, 3, "unknown",
                ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.SERVER, false));
    }

    @Test void networkAndHandlerKeepOptionalSeparateDirectionsAndAuthenticatedOwnerOnly() throws Exception {
        String network = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityEnvironmentNetwork.java"));
        String subscription = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityEnvironmentSubscriptionPacket.java"));
        String packet = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityEnvironmentPacket.java"));
        assertTrue(network.contains("new ResourceLocation(AisysMod.MODID, CHANNEL_NAME)"));
        assertTrue(network.contains("CHANNEL_NAME = \"activity_environment\""));
        assertEquals(2, network.split("NetworkRegistry.acceptMissingOr\\(VERSION\\)", -1).length - 1);
        assertTrue(network.contains("Optional.of(NetworkDirection.PLAY_TO_SERVER)"));
        assertTrue(network.contains("Optional.of(NetworkDirection.PLAY_TO_CLIENT)"));
        assertTrue(network.contains("public static boolean supported(Connection connection)"));
        assertTrue(network.contains("private static final class ClientSender"));
        assertTrue(network.contains("private static final class ClientReceiver"));
        assertTrue(network.contains("ActivityHistoryController.receiveEnvironment(connection, packet)"));
        assertTrue(subscription.contains("context.getSender()"));
        assertTrue(subscription.contains("context.getNetworkManager()"));
        assertTrue(subscription.contains("sender.connection.connection == connection"));
        assertTrue(subscription.contains("sender instanceof FakePlayer"));
        assertTrue(subscription.contains("context.enqueueWork"));
        assertFalse(subscription.contains("persona"));
        assertFalse(subscription.contains("playerId"));
        assertTrue(packet.contains("Connection connection = context.getNetworkManager()"));
        assertTrue(packet.contains("context.enqueueWork(() -> ActivityEnvironmentNetwork.receive(connection, message))"));
    }

    private static FriendlyByteBuf samplePrefix() {
        return samplePrefix(ActivityEnvironmentSample.Sky.UNKNOWN.ordinal(),
                ActivityEnvironmentSample.StructureStatus.KNOWN.ordinal(), 0);
    }

    private static FriendlyByteBuf samplePrefix(int sky, int status, int discontinuity) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeUUID(UUID.randomUUID());
        buffer.writeLong(1);
        buffer.writeLong(1);
        buffer.writeUtf("minecraft:overworld", ActivityEnvironmentSample.MAX_ID);
        buffer.writeUtf("unknown", ActivityEnvironmentSample.MAX_ID);
        buffer.writeDouble(1);
        buffer.writeDouble(2);
        buffer.writeDouble(3);
        buffer.writeUtf("unknown", ActivityEnvironmentSample.MAX_ID);
        buffer.writeByte(sky);
        buffer.writeByte(status);
        buffer.writeByte(discontinuity);
        return buffer;
    }

    private static ActivityEnvironmentSample sample() {
        List<String> ids = new ArrayList<>(List.of("minecraft:village_plains", "minecraft:desert_pyramid"));
        return new ActivityEnvironmentSample(123_456, "minecraft:overworld", "minecraft:plains",
                1.5, 64.0, -2.5, "minecraft:grass_block", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.PARTIAL, ids, ActivityEvent.Source.SERVER, true);
    }
}
