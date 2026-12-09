package com.minesystem.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every packet, written and read back.
 *
 * <p>An encode/decode pair that disagrees fails only when two sides actually talk, which in
 * development is the hardest moment to arrange and in production is somebody else's crash. So each
 * pair is round-tripped here, with text that would catch a broken string writer (Chinese, quotes,
 * a slash) and with empty collections that would catch a count written under a different rule from
 * the one it is read by.
 */
class PacketCodecTest {

    private static FriendlyByteBuf buf() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }

    @Test
    void stepProgressSurvivesTheRoundTrip() {
        FriendlyByteBuf buf = buf();
        StepProgressPacket sent = new StepProgressPacket("line:q1", "s2", 42L);
        StepProgressPacket.encode(sent, buf);

        StepProgressPacket read = StepProgressPacket.decode(buf);
        assertEquals(sent.questId(), read.questId());
        assertEquals(sent.stepId(), read.stepId());
        assertEquals(42L, read.progress());
        assertEquals(0, buf.readableBytes(), "the decoder must consume exactly what was written");
    }

    @Test
    void stepProgressHandlesTextThatIsNotAscii() {
        FriendlyByteBuf buf = buf();
        StepProgressPacket sent = new StepProgressPacket("整合包:任务「一」", "步骤/二", 1L);
        StepProgressPacket.encode(sent, buf);
        StepProgressPacket read = StepProgressPacket.decode(buf);
        assertEquals(sent.questId(), read.questId());
        assertEquals(sent.stepId(), read.stepId());
    }

    @Test
    void aNegativeProgressIsClampedRatherThanWrittenRaw() {
        // The var-long form has no room for a negative, and a negative progress is meaningless.
        // Clamping at the writer means the reader never has to wonder what one would mean.
        FriendlyByteBuf buf = buf();
        StepProgressPacket.encode(new StepProgressPacket("q", "s", -5L), buf);
        assertEquals(0L, StepProgressPacket.decode(buf).progress());
    }

    @Test
    void claimRewardSurvivesTheRoundTrip() {
        FriendlyByteBuf buf = buf();
        ClaimRewardPacket sent = new ClaimRewardPacket("line:q1", "r3");
        ClaimRewardPacket.encode(sent, buf);

        ClaimRewardPacket read = ClaimRewardPacket.decode(buf);
        assertEquals(sent.questId(), read.questId());
        assertEquals(sent.rewardId(), read.rewardId());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void questMutationCarriesJsonWhole() {
        // The quest travels as JSON, so the test uses JSON that contains the characters most likely
        // to be mangled: quotes, backslashes, newlines and braces.
        String json = "{\"id\":\"q1\",\"title\":\"他说\\\"好\\\"\",\"desc\":\"第一行\\n第二行\"}";
        FriendlyByteBuf buf = buf();
        QuestMutatePacket.encode(new QuestMutatePacket(QuestMutatePacket.UPSERT, json), buf);

        QuestMutatePacket read = QuestMutatePacket.decode(buf);
        assertEquals(QuestMutatePacket.UPSERT, read.operation());
        assertEquals(json, read.questJson(), "the JSON must arrive character for character");
    }

    @Test
    void rewardResultSurvivesBothAnswers() {
        FriendlyByteBuf granted = buf();
        RewardResultPacket.encode(new RewardResultPacket("q1", "r1", true, "已发放"), granted);
        RewardResultPacket readGranted = RewardResultPacket.decode(granted);
        assertTrue(readGranted.granted());
        assertEquals("已发放", readGranted.reason());

        FriendlyByteBuf refused = buf();
        RewardResultPacket.encode(new RewardResultPacket("q1", "r1", false, "任务尚未完成"), refused);
        RewardResultPacket readRefused = RewardResultPacket.decode(refused);
        assertFalse(readRefused.granted());
        assertEquals("任务尚未完成", readRefused.reason());
    }

    @Test
    void serverPresenceSurvivesTheRoundTrip() {
        FriendlyByteBuf present = buf();
        ServerPresencePacket.encode(new ServerPresencePacket(true, ""), present);
        assertTrue(ServerPresencePacket.decode(present).present());

        FriendlyByteBuf absent = buf();
        ServerPresencePacket.encode(new ServerPresencePacket(false, ServerPresencePacket.ABSENT), absent);
        ServerPresencePacket read = ServerPresencePacket.decode(absent);
        assertFalse(read.present());
        assertTrue(read.detail().contains("服务端"), read.detail());
    }

    @Test
    void aQuestSnapshotSurvivesTheRoundTrip() {
        Map<String, Long> progress = new LinkedHashMap<>();
        progress.put("line:q1/s1", 3L);
        progress.put("line:q1/s2", 8L);
        Map<String, String> completed = new LinkedHashMap<>();
        completed.put("line:q1", "1700000000000");
        completed.put("line:q2", "1700000000001");
        Map<String, String> paid = new LinkedHashMap<>();
        paid.put("line:q1/r1", "1700000000002");

        List<String> json = List.of(
                "{\"id\":\"line:q1\",\"title\":\"取木\"}",
                "{\"id\":\"line:q2\",\"title\":\"点火\"}");

        FriendlyByteBuf buf = buf();
        QuestSyncPacket.encode(new QuestSyncPacket(json, progress, completed, paid), buf);

        QuestSyncPacket read = QuestSyncPacket.decode(buf);
        assertEquals(json, read.questsJson());
        assertEquals(progress, read.stepProgress());
        assertEquals(completed, read.completed());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void anEmptySnapshotIsLegalAndCheap() {
        // A player who has done nothing is the ordinary first-join case, so it must not be a
        // special one anywhere in the writer or the reader.
        FriendlyByteBuf buf = buf();
        QuestSyncPacket.encode(new QuestSyncPacket(List.of(), Map.of(), Map.of(), Map.of()), buf);
        QuestSyncPacket read = QuestSyncPacket.decode(buf);
        assertTrue(read.questsJson().isEmpty());
        assertTrue(read.stepProgress().isEmpty());
        assertTrue(read.completed().isEmpty());
        assertTrue(read.paidRewards().isEmpty());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void aNullSnapshotBecomesAnEmptyOne() {
        // The record's own constructor normalises, so no caller has to null-check a packet.
        QuestSyncPacket packet = new QuestSyncPacket(null, null, null, null);
        assertTrue(packet.questsJson().isEmpty());
        assertTrue(packet.stepProgress().isEmpty());
        assertTrue(packet.completed().isEmpty());
    }

    @Test
    void aClaimedCollectionSizeIsNotTrusted() {
        // The reason the count is checked: a client that claims a huge list and then sends nothing
        // must not be able to make the server allocate on its behalf.
        FriendlyByteBuf buf = buf();
        buf.writeVarInt(Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> QuestSyncPacket.decode(buf));

        FriendlyByteBuf negative = buf();
        negative.writeVarInt(-1);
        assertThrows(IllegalArgumentException.class, () -> QuestSyncPacket.decode(negative));
    }

    @Test
    void anOversizedCollectionCannotBeWrittenEither() {
        // The writer refuses what the reader would reject, so the two cannot disagree about a
        // limit that only one of them knows.
        FriendlyByteBuf buf = buf();
        java.util.List<String> huge = new java.util.ArrayList<>();
        for (int i = 0; i <= Packets.MAX_COLLECTION; i++) huge.add("x");
        assertThrows(IllegalArgumentException.class,
                () -> QuestSyncPacket.encode(new QuestSyncPacket(huge, Map.of(), Map.of(), Map.of()), buf));
    }

    @Test
    void aStringIsBoundedOnBothSides() {
        // A quest description from a client could otherwise be any length at all.
        FriendlyByteBuf buf = buf();
        String longText = "字".repeat(Packets.MAX_STRING + 10);
        Packets.writeString(buf, longText);
        // The writer truncates to the bound rather than throwing, so a long description costs a
        // truncated one and not a dropped packet.
        assertEquals(Packets.MAX_STRING, Packets.readString(buf).length());
    }

    @Test
    void taskRefreshCorrelationIdSurvivesTheFullSnapshotPacket() {
        FriendlyByteBuf buf = buf();
        QuestSyncPacket.encode(new QuestSyncPacket(List.of("{\"id\":\"q\"}"),
                Map.of(), Map.of(), Map.of(), "refresh-42"), buf);
        QuestSyncPacket decoded = QuestSyncPacket.decode(buf);
        assertEquals("refresh-42", decoded.refreshId());
        assertEquals(List.of("{\"id\":\"q\"}"), decoded.questsJson());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void goalRewardResultIncludesItsOwningSet() {
        FriendlyByteBuf buf = buf();
        RewardResultPacket.encode(new RewardResultPacket("node-1", "reward-1", false,
                "already claimed", "set-b"), buf);
        RewardResultPacket decoded = RewardResultPacket.decode(buf);
        assertEquals("set-b", decoded.goalSetId());
        assertEquals("node-1", decoded.questId());
        assertFalse(decoded.granted());
        assertEquals("already claimed", decoded.reason());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void goalViewRequestRetainsItsActionAndSetContext() {
        FriendlyByteBuf buf = buf();
        GoalRequestPacket sent = new GoalRequestPacket("inactive-set", "", "view", "", 0);
        GoalRequestPacket.encode(sent, buf);
        assertEquals(sent, GoalRequestPacket.decode(buf));
        assertEquals(0, buf.readableBytes());
    }
    @Test
    void abandonmentOperationIsDistinguishedFromOtherQuestResults() {
        FriendlyByteBuf buf = buf();
        QuestOperationResultPacket.encode(new QuestOperationResultPacket("q1", false,
                "already finished", "abandon"), buf);
        QuestOperationResultPacket decoded = QuestOperationResultPacket.decode(buf);
        assertEquals("q1", decoded.questId());
        assertFalse(decoded.success());
        assertEquals("abandon", decoded.operation());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void goalActivationResultIsTaggedForThePendingLine() {
        FriendlyByteBuf buf = buf();
        QuestOperationResultPacket.encode(new QuestOperationResultPacket("inactive-set", true,
                "validated", "activate"), buf);
        QuestOperationResultPacket decoded = QuestOperationResultPacket.decode(buf);
        assertEquals("inactive-set", decoded.questId());
        assertTrue(decoded.success());
        assertEquals("activate", decoded.operation());
        assertEquals(0, buf.readableBytes());
    }

    @Test
    void worldIdentityAndSharedRoutePacketsSurviveTheRoundTrip() {
        FriendlyByteBuf idBuf = buf();
        WorldIdentityPacket sentId = new WorldIdentityPacket("5f0d1f8e-6d1a-4a37-9c6e-2a1d3f4b5c6d");
        WorldIdentityPacket.encode(sentId, idBuf);
        WorldIdentityPacket readId = WorldIdentityPacket.decode(idBuf);
        assertEquals(sentId.worldIdentity(), readId.worldIdentity());
        assertEquals(0, idBuf.readableBytes());

        ClientRouteSharePacket c2s = ClientRouteSharePacket.split("ftb", "fp-123", "整合包发展路线摘要").get(0);
        FriendlyByteBuf c2sBuf = buf();
        ClientRouteSharePacket.encode(c2s, c2sBuf);
        ClientRouteSharePacket readC2S = ClientRouteSharePacket.decode(c2sBuf);
        assertEquals(c2s.goalSetId(), readC2S.goalSetId());
        assertEquals(c2s.fingerprint(), readC2S.fingerprint());
        assertEquals(0, c2sBuf.readableBytes());

        ServerSharedRoutePacket s2c = ServerSharedRoutePacket.split("ftb", "fp-123", "整合包发展路线摘要").get(0);
        FriendlyByteBuf s2cBuf = buf();
        ServerSharedRoutePacket.encode(s2c, s2cBuf);
        ServerSharedRoutePacket readS2C = ServerSharedRoutePacket.decode(s2cBuf);
        assertEquals(s2c.goalSetId(), readS2C.goalSetId());
        assertEquals(s2c.fingerprint(), readS2C.fingerprint());
        assertEquals(0, s2cBuf.readableBytes());
    }
}