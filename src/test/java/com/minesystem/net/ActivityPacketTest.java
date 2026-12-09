package com.minesystem.net;

import com.minesystem.activity.ActivityEvent;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityPacketTest {
    @Test void subscriptionContainsOnlyAnOpaqueTokenAndFlag() {
        UUID token = UUID.randomUUID();
        ActivitySubscriptionPacket packet = new ActivitySubscriptionPacket(token, true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ActivitySubscriptionPacket.encode(packet, buffer);
            assertEquals(packet, ActivitySubscriptionPacket.decode(buffer));
            assertEquals(List.of("token", "enabled"),
                    java.util.Arrays.stream(ActivitySubscriptionPacket.class.getRecordComponents())
                            .map(java.lang.reflect.RecordComponent::getName).toList());
        } finally {
            buffer.release();
        }
    }

    @Test void subscriptionRejectsNonBooleanWireFlags() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeByte(2);
            assertThrows(IllegalArgumentException.class, () -> ActivitySubscriptionPacket.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    @Test void batchRoundTripIsImmutableAndServerOnly() {
        ActivityEvent fact = fact(ActivityEvent.Kind.BREAK, "minecraft:stone", 7);
        List<ActivityEvent> mutable = new java.util.ArrayList<>(List.of(fact));
        ActivityBatchPacket packet = new ActivityBatchPacket(UUID.randomUUID(), 1, false, mutable);
        mutable.clear();
        assertEquals(1, packet.events().size());
        assertThrows(UnsupportedOperationException.class, () -> packet.events().clear());

        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ActivityBatchPacket.encode(packet, buffer);
            assertEquals(packet, ActivityBatchPacket.decode(buffer));
        } finally {
            buffer.release();
        }
        assertThrows(IllegalArgumentException.class, () -> new ActivityBatchPacket(UUID.randomUUID(), 0, false, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ActivityBatchPacket(UUID.randomUUID(), 1, false,
                List.of(new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 7, 7, 1, 1,
                        ActivityEvent.Source.CLIENT))));
        assertThrows(IllegalArgumentException.class, () -> new ActivityBatchPacket(UUID.randomUUID(), 1, false,
                java.util.Collections.nCopies(65, fact)));
    }

    @Test void malformedBatchCountAndEnumAreRejectedBeforeAllocatingUnboundedLists() {
        FriendlyByteBuf tooMany = new FriendlyByteBuf(Unpooled.buffer());
        try {
            tooMany.writeUUID(UUID.randomUUID());
            tooMany.writeLong(1);
            tooMany.writeByte(0);
            tooMany.writeByte(65);
            assertThrows(IllegalArgumentException.class, () -> ActivityBatchPacket.decode(tooMany));
        } finally {
            tooMany.release();
        }

        FriendlyByteBuf badEnum = new FriendlyByteBuf(Unpooled.buffer());
        try {
            badEnum.writeUUID(UUID.randomUUID());
            badEnum.writeLong(1);
            badEnum.writeByte(0);
            badEnum.writeByte(1);
            badEnum.writeByte(255);
            assertThrows(IllegalArgumentException.class, () -> ActivityBatchPacket.decode(badEnum));
        } finally {
            badEnum.release();
        }
    }

    @Test void channelIsOptionalAndPacketDirectionsAreExact() throws Exception {
        String network = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityNetwork.java"));
        String subscription = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivitySubscriptionPacket.java"));
        String batch = Files.readString(Path.of("src/main/java/com/minesystem/net/ActivityBatchPacket.java"));
        assertTrue(network.contains("new ResourceLocation(AisysMod.MODID, CHANNEL_NAME)"));
        assertTrue(network.contains("NetworkRegistry.acceptMissingOr(VERSION)"));
        assertTrue(network.contains("Optional.of(NetworkDirection.PLAY_TO_SERVER)"));
        assertTrue(network.contains("Optional.of(NetworkDirection.PLAY_TO_CLIENT)"));
        assertTrue(network.contains("public static boolean supported(Connection connection)"));
        assertTrue(network.contains("private static final class ClientSender"));
        assertTrue(network.contains("private static final class ClientReceiver"));
        assertTrue(subscription.contains("context.getSender()"));
        assertTrue(subscription.contains("context.getNetworkManager()"));
        assertTrue(subscription.contains("context.enqueueWork"));
        assertFalse(subscription.contains("playerId"));
        assertFalse(subscription.contains("persona"));
        assertTrue(batch.contains("Connection connection = context.getNetworkManager()"));
        assertTrue(batch.contains("context.enqueueWork(() -> ActivityNetwork.receive(connection, message))"));
    }

    @Test void oversizedSubjectAndInvalidNumericsAreRejected() {
        FriendlyByteBuf oversized = new FriendlyByteBuf(Unpooled.buffer());
        try {
            oversized.writeUUID(UUID.randomUUID());
            oversized.writeLong(1);
            oversized.writeByte(0);
            oversized.writeByte(1);
            oversized.writeByte(ActivityEvent.Kind.BREAK.ordinal());
            oversized.writeVarInt(193);
            oversized.writeBytes(new byte[193]);
            assertThrows(RuntimeException.class, () -> ActivityBatchPacket.decode(oversized));
        } finally {
            oversized.release();
        }

        FriendlyByteBuf invalidTime = new FriendlyByteBuf(Unpooled.buffer());
        try {
            invalidTime.writeUUID(UUID.randomUUID());
            invalidTime.writeLong(1);
            invalidTime.writeByte(0);
            invalidTime.writeByte(1);
            invalidTime.writeByte(ActivityEvent.Kind.BREAK.ordinal());
            invalidTime.writeUtf("minecraft:stone", ActivityEvent.MAX_SUBJECT);
            invalidTime.writeLong(-1);
            invalidTime.writeLong(-1);
            invalidTime.writeLong(1);
            invalidTime.writeLong(1);
            assertThrows(IllegalArgumentException.class, () -> ActivityBatchPacket.decode(invalidTime));
        } finally {
            invalidTime.release();
        }
    }

    private static ActivityEvent fact(ActivityEvent.Kind kind, String subject, long time) {
        return new ActivityEvent(kind, subject, time, time, 1, 1, ActivityEvent.Source.SERVER);
    }
}
