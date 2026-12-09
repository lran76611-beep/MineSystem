package com.minesystem.net;

import com.minesystem.knowledge.CardShareContent;
import com.minesystem.knowledge.KnowledgeCard;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardSharingPacketTest {
    @Test void publicPayloadRoundTripsBothWaysWithoutTruncation() {
        KnowledgeCard card = new KnowledgeCard(); card.title = "知识卡 🌙";
        card.summary = "汉".repeat(1800);
        String json = CardShareContent.encode(card);
        UUID token = UUID.randomUUID();
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ShareCardPacket.encode(new ShareCardPacket(token, json), buffer);
            assertEquals(new ShareCardPacket(token, json), ShareCardPacket.decode(buffer));
            assertEquals(0, buffer.readableBytes());
            buffer.clear();
            ReceiveCardPacket.encode(new ReceiveCardPacket(token, json), buffer);
            assertEquals(new ReceiveCardPacket(token, json), ReceiveCardPacket.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally { buffer.release(); }
    }

    @Test void byteBoundsApplyToEncodeAndDecodeOnBothDirections() {
        String tooLarge = "汉".repeat(9000);
        UUID token = UUID.randomUUID();
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            assertThrows(IllegalArgumentException.class, () -> ShareCardPacket.encode(new ShareCardPacket(token, tooLarge), buffer));
            assertThrows(IllegalArgumentException.class, () -> ReceiveCardPacket.encode(new ReceiveCardPacket(token, tooLarge), buffer));
            buffer.writeUUID(token).writeUtf(tooLarge, CardShareContent.MAX_CHARS);
            assertThrows(IllegalArgumentException.class, () -> ShareCardPacket.decode(buffer));
            buffer.readerIndex(0);
            assertThrows(IllegalArgumentException.class, () -> ReceiveCardPacket.decode(buffer));
        } finally { buffer.release(); }
    }

    @Test void publishResultsRoundTripTheRequestIdentityAndBothOutcomes() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (boolean success : new boolean[] { false, true }) {
                ShareCardResultPacket packet = new ShareCardResultPacket(UUID.randomUUID(), success);
                ShareCardResultPacket.encode(packet, buffer);
                assertEquals(packet, ShareCardResultPacket.decode(buffer));
                assertEquals(0, buffer.readableBytes());
                buffer.clear();
            }
        } finally { buffer.release(); }
    }

    @Test void onlyActualPublicationAcknowledgesSuccessToItsSender() throws Exception {
        String server = Files.readString(Path.of("src/main/java/com/minesystem/server/CardSharing.java"));
        String publish = server.substring(server.indexOf("public static boolean publish"), server.indexOf("@SubscribeEvent"));
        int broadcast = publish.indexOf("broadcastSystemMessage(CardShareLink.message(");
        int success = publish.indexOf("return true;");
        assertTrue(broadcast >= 0 && success > broadcast);
        assertEquals(1, publish.split("return true;", -1).length - 1);
        assertTrue(publish.substring(0, broadcast).contains("return false;"));
        assertTrue(publish.substring(success).contains("return false;"));
        String request = Files.readString(Path.of("src/main/java/com/minesystem/net/ShareCardPacket.java"));
        int actualPublish = request.indexOf("boolean success = com.minesystem.server.CardSharing.publish(");
        int ack = request.indexOf("new ShareCardResultPacket(message.requestId, success)");
        assertTrue(actualPublish >= 0 && ack > actualPublish);
        assertTrue(request.contains("PacketDistributor.PLAYER.with(() -> player)"));
        String client = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientCardSharing.java"));
        assertTrue(client.contains("PUBLISH_REQUESTS.begin(connection, completion, publishNow())"));
        assertTrue(client.contains("PUBLISH_REQUESTS.finish(connection, requestId, success, publishNow())"));
        assertTrue(client.contains("PUBLISH_REQUESTS.expire(publishNow())"));
        assertFalse(client.contains("completion.accept(true)"), "transport acceptance cannot fabricate publication");
    }
}
