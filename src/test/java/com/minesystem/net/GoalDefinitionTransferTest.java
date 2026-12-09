package com.minesystem.net;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server's goal definition for the real pack is 2,926,244 bytes. The progress snapshot path
 * caps at 2 MB, so the definition has to travel compressed - and, because a partially received
 * roadmap is worse than none, only a whole document may ever be published.
 */
class GoalDefinitionTransferTest {

    /** Roughly the real file: a set of ~33k nodes, well over the old 2 MB ceiling. */
    private static String packDefinition() {
        StringBuilder json = new StringBuilder(3_100_000);
        json.append("{\"id\":\"ftb\",\"title\":\"FTB 任务\",\"importedHash\":\"readable-text-v6:abc:def:zh_cn\",")
                .append("\"chapters\":[{\"id\":\"c1\",\"title\":\"第一章\",\"order\":0}],\"nodes\":[");
        int nodes = 0;
        while (json.length() < 2_930_000) {
            if (nodes > 0) json.append(',');
            json.append("{\"id\":\"c1:goal_").append(nodes)
                    .append("\",\"title\":\"收集物品 ").append(nodes)
                    .append("\",\"desc\":\"任务说明 ").append(nodes)
                    .append("\",\"ftbQuestId\":\"3A0F").append(nodes)
                    .append("\",\"completions\":[{\"type\":\"item\",\"target\":\"minecraft:stone\",\"amount\":")
                    .append(nodes % 64 + 1).append("}]}");
            nodes++;
        }
        json.append("]}");
        return json.toString();
    }

    private static GoalDefinitionPacket wire(GoalDefinitionPacket part) {
        FriendlyByteBuf bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            GoalDefinitionPacket.encode(part, bytes);
            GoalDefinitionPacket decoded = GoalDefinitionPacket.decode(bytes);
            assertEquals(0, bytes.readableBytes());
            assertEquals(part.transfer(), decoded.transfer());
            assertEquals(part.fileName(), decoded.fileName());
            assertEquals(part.index(), decoded.index());
            assertEquals(part.total(), decoded.total());
            assertEquals(part.documentLength(), decoded.documentLength());
            return decoded;
        } finally {
            bytes.release();
        }
    }

    @Test
    void aThreeMegabyteDefinitionArrivesWholeOutOfOrderAndDuplicated() {
        String json = packDefinition();
        assertTrue(json.length() > 2_926_244, "precondition: the real pack's file exceeds the old 2 MB cap");

        List<GoalDefinitionPacket> parts = assertDoesNotThrowWithMessage(json);
        assertTrue(parts.size() > 1, "the definition cannot fit one packet");
        assertTrue((long) parts.size() * GoalDefinitionPacket.PART_BYTES < json.length(),
                "the payload must be prepared so that the transfer stays under the byte cap");
        assertTrue(parts.stream().allMatch(part -> part.part().length <= GoalDefinitionPacket.PART_BYTES));
        assertTrue(parts.stream().allMatch(part -> part.total() == parts.size()));

        GoalDefinitionAssembler receiver = new GoalDefinitionAssembler();
        List<GoalDefinitionPacket> arrival = new ArrayList<>(parts);
        Collections.reverse(arrival);
        GoalDefinitionAssembler.Result complete = null;
        for (GoalDefinitionPacket part : arrival) {
            GoalDefinitionAssembler.Result first = receiver.accept(wire(part));
            GoalDefinitionAssembler.Result duplicate = receiver.accept(wire(part));
            assertFalse(duplicate.complete(), "a duplicate fragment must never publish twice");
            assertFalse(first.end());
            if (first.complete()) complete = first;
        }
        assertNotNull(complete, "the whole document must arrive");
        assertEquals("ftb.json", complete.fileName());
        assertEquals(json, complete.json(), "every node must survive the transfer");
    }

    @Test
    void aNewTransferSupersedesAPartialOldOne() {
        StringBuilder oldDoc = new StringBuilder(200_000);
        oldDoc.append("{\"id\":\"old\",\"nodes\":[");
        for (int i = 0; i < 6_000; i++) {
            if (i > 0) oldDoc.append(',');
            oldDoc.append("{\"id\":\"old_").append(i).append("\",\"ftbQuestId\":\"")
                    .append(Integer.toHexString(100_000 + i * 31)).append("\"}");
        }
        oldDoc.append("]}");
        List<GoalDefinitionPacket> old = GoalDefinitionPacket.split("old.json", oldDoc.toString());
        String wanted = packDefinition();
        List<GoalDefinitionPacket> current = GoalDefinitionPacket.split("ftb.json", wanted);
        assertTrue(old.size() > 2, "precondition: the old transfer is partial");

        GoalDefinitionAssembler receiver = new GoalDefinitionAssembler();
        assertFalse(receiver.accept(wire(old.get(0))).complete());
        assertFalse(receiver.accept(wire(current.get(0))).complete());
        for (int i = 1; i < old.size(); i++) {
            assertFalse(receiver.accept(wire(old.get(i))).complete(),
                    "a superseded transfer must never publish a document");
        }
        String json = null;
        for (int i = 1; i < current.size(); i++) {
            GoalDefinitionAssembler.Result result = receiver.accept(wire(current.get(i)));
            if (result.complete()) json = result.json();
        }
        assertEquals(wanted, json, "the newer transfer is the one that completes");
        assertFalse(receiver.accept(wire(old.get(0))).complete(), "and the older one cannot be revived");
    }

    @Test
    void theEndMarkerSaysTheSetIsCompleteEvenWhenItIsEmpty() {
        GoalDefinitionAssembler receiver = new GoalDefinitionAssembler();
        GoalDefinitionAssembler.Result end = receiver.accept(wire(GoalDefinitionPacket.end()));
        assertTrue(end.end(), "the server says when it has nothing more to send");
        assertEquals("", end.json());
        assertFalse(end.complete());
    }

    @Test
    void forgedOrOversizedFragmentsAreRefusedRatherThanGuessedAt() {
        assertThrows(IllegalArgumentException.class,
                () -> new GoalDefinitionPacket(1, "ftb.json", 1, 1, new byte[]{1}, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new GoalDefinitionPacket(1, "ftb.json", 0, 1,
                        new byte[GoalDefinitionPacket.PART_BYTES + 1], 1));
        assertThrows(IllegalArgumentException.class,
                () -> new GoalDefinitionPacket(1, "ftb.json", 0, GoalDefinitionPacket.MAX_PARTS + 1,
                        new byte[]{1}, 1));
        assertThrows(GoalDefinitionPacket.TooLargeException.class,
                () -> GoalDefinitionPacket.split("huge.json", "x".repeat(GoalDefinitionPacket.MAX_DOCUMENT_BYTES + 1)),
                "a document over the cap is refused with a warning rather than truncated");
    }

    /** Kept separate so the failure names the cap the real pack exceeds. */
    private static List<GoalDefinitionPacket> assertDoesNotThrowWithMessage(String json) {
        try {
            return GoalDefinitionPacket.split("ftb.json", json);
        } catch (GoalDefinitionPacket.TooLargeException | IllegalArgumentException tooLarge) {
            throw new AssertionError("a " + json.length() + " byte pack definition must fit the transfer cap: "
                    + tooLarge.getMessage(), tooLarge);
        }
    }
}
