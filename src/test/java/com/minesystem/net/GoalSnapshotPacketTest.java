package com.minesystem.net;

import com.minesystem.goals.GoalProgress;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoalSnapshotPacketTest {
    private static GoalSyncPacket wire(GoalSyncPacket part) {
        FriendlyByteBuf bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            GoalSyncPacket.encode(part, bytes);
            GoalSyncPacket decoded = GoalSyncPacket.decode(bytes);
            assertEquals(0, bytes.readableBytes());
            return decoded;
        } finally {
            bytes.release();
        }
    }

    @Test void importedPackSnapshotArrivesWholeThroughThePacketCodec() {
        GoalProgress progress = new GoalProgress("ftb");
        JsonObject external = new JsonObject();
        JsonObject completed = new JsonObject();
        JsonObject unlocked = new JsonObject();
        for (int i = 0; i < 403; i++) {
            String id = "chapter_" + (i / 30) + ":goal_" + i;
            external.addProperty(id + "/first_奖励", i % 2 == 0 ? "READY" : "CLAIMED");
            external.addProperty(id + "/second", "BLOCKED");
            completed.addProperty(id, i % 2 == 0);
            unlocked.addProperty(id, i % 3 == 0);
            progress.progress.put(id + "#collect", (long) i);
        }
        JsonObject answer = new JsonObject();
        answer.addProperty("ftb", true);
        answer.add("progress", progress.toJson());
        answer.add("external", external);
        answer.add("ftbCompleted", completed);
        answer.add("ftbUnlocked", unlocked);
        String json = answer.toString();
        assertTrue(json.length() > Packets.MAX_STRING, "must reproduce the old truncation");
        List<GoalSyncPacket> fragments = GoalSyncPacket.split("ftb", json);
        assertTrue(fragments.size() > 1);
        assertTrue(fragments.stream().allMatch(p -> p.chunk().length() <= GoalSyncPacket.CHUNK_CHARS));
        assertTrue(fragments.stream().allMatch(p -> p.total() == fragments.size()));

        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        for (int i = 0; i < fragments.size() - 1; i++)
            assertNull(receiver.accept(wire(fragments.get(i)), "ftb"), "no partial progress may become visible");
        String restored = receiver.accept(wire(fragments.get(fragments.size() - 1)), "ftb");
        assertEquals(json, restored, "the whole JSON must survive the actual wire codec");
        JsonObject parsed = JsonParser.parseString(restored).getAsJsonObject();
        assertEquals(403, parsed.getAsJsonObject("ftbCompleted").size());
        assertEquals(806, parsed.getAsJsonObject("external").size());
        assertEquals("ftb", GoalProgress.fromJson(parsed.getAsJsonObject("progress")).goalSetId);
        assertEquals("READY", parsed.getAsJsonObject("external")
                .get("chapter_0:goal_0/first_奖励").getAsString());
        assertNull(receiver.accept(wire(fragments.get(0)), "ftb"), "a complete revision cannot be replayed");
    }

    @Test void aSurrogatePairAtTheBoundaryIsNotCorrupted() {
        String source = "a".repeat(GoalSyncPacket.CHUNK_CHARS - 1) + "🧭" + "中文\\\"";
        List<GoalSyncPacket> fragments = GoalSyncPacket.split("ftb", source);
        assertEquals(2, fragments.size());
        assertEquals(GoalSyncPacket.CHUNK_CHARS - 1, fragments.get(0).chunk().length());
        assertTrue(fragments.get(1).chunk().startsWith("🧭"));
        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        assertNull(receiver.accept(wire(fragments.get(0)), "ftb"));
        assertEquals(source, receiver.accept(wire(fragments.get(1)), "ftb"));
    }

    @Test void missingOutOfOrderAndRepeatedPartsNeverPublishAnIncompleteSnapshot() {
        String source = "未完成".repeat(3000);
        List<GoalSyncPacket> parts = GoalSyncPacket.split("ftb", source);
        assertTrue(parts.size() >= 3);
        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        String visible = "previous progress";
        List<GoalSyncPacket> arrival = new ArrayList<>(parts);
        Collections.reverse(arrival);
        for (GoalSyncPacket part : arrival) {
            if (part.index() == 1) continue;
            String complete = receiver.accept(wire(part), "ftb");
            if (complete != null) visible = complete;
            assertEquals("previous progress", visible, "missing part must preserve the previous view");
            assertNull(receiver.accept(wire(part), "ftb"), "an identical duplicate is harmless");
        }
        assertEquals(source, receiver.accept(wire(parts.get(1)), "ftb"));
    }

    @Test void newerRevisionSupersedesAnIncompleteOldOne() {
        List<GoalSyncPacket> old = GoalSyncPacket.split("ftb", "old".repeat(3000));
        List<GoalSyncPacket> current = GoalSyncPacket.split("ftb", "new".repeat(3000));
        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        assertNull(receiver.accept(wire(old.get(0)), "ftb"));
        assertNull(receiver.accept(wire(current.get(0)), "ftb"));
        for (int i = 1; i < old.size(); i++) assertNull(receiver.accept(wire(old.get(i)), "ftb"));
        String complete = null;
        for (int i = 1; i < current.size(); i++) complete = receiver.accept(wire(current.get(i)), "ftb");
        assertEquals("new".repeat(3000), complete);
        assertNull(receiver.accept(wire(old.get(0)), "ftb"));
        receiver.reset();
        String rebuilt = null;
        for (GoalSyncPacket part : old) rebuilt = receiver.accept(wire(part), "ftb");
        assertEquals("old".repeat(3000), rebuilt, "disconnect permits a new server revision space");
    }

    @Test void conflictingDuplicatesAreDiscardedUntilAnotherSnapshotArrives() {
        List<GoalSyncPacket> parts = GoalSyncPacket.split("ftb", "safe".repeat(3000));
        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        assertNull(receiver.accept(wire(parts.get(0)), "ftb"));
        GoalSyncPacket conflict = new GoalSyncPacket("ftb", parts.get(0).revision(), 0, parts.size(), "tampered");
        assertNull(receiver.accept(wire(conflict), "ftb"));
        for (int i = 1; i < parts.size(); i++) assertNull(receiver.accept(wire(parts.get(i)), "ftb"));
        String recovered = null;
        for (GoalSyncPacket part : GoalSyncPacket.split("ftb", "recovered".repeat(2000)))
            recovered = receiver.accept(wire(part), "ftb");
        assertEquals("recovered".repeat(2000), recovered);
    }

    @Test void aForeignSetCannotPoisonTheCurrentRevision() {
        String current = "selected".repeat(1000);
        List<GoalSyncPacket> wanted = GoalSyncPacket.split("ftb", current);
        List<GoalSyncPacket> foreign = GoalSyncPacket.split("previous", "foreign".repeat(1000));
        assertTrue(foreign.get(0).revision() > wanted.get(0).revision());
        GoalSnapshotAssembler receiver = new GoalSnapshotAssembler();
        assertNull(receiver.accept(wire(foreign.get(0)), "ftb"));
        String assembled = null;
        for (GoalSyncPacket part : wanted) assembled = receiver.accept(wire(part), "ftb");
        assertEquals(current, assembled, "a newer old-line packet must not block a current-line reply");
        for (GoalSyncPacket part : foreign) assertNull(receiver.accept(wire(part), "ftb"));
        assembled = null;
        for (GoalSyncPacket part : foreign) assembled = receiver.accept(wire(part), "previous");
        assertEquals("foreign".repeat(1000), assembled, "switching sets clears the previous assembly");
    }

    @Test void invalidPartMetadataAndChunksAreRefusedRatherThanTruncated() {
        assertThrows(IllegalArgumentException.class, () -> new GoalSyncPacket("ftb", 1, 0, 1, "x".repeat(4097)));
        assertThrows(IllegalArgumentException.class, () -> new GoalSyncPacket("ftb", 1, 1, 1, "x"));
        FriendlyByteBuf forged = new FriendlyByteBuf(Unpooled.buffer());
        try {
            forged.writeUtf("ftb");
            forged.writeLong(1);
            forged.writeVarInt(0);
            forged.writeVarInt(GoalSyncPacket.MAX_PARTS + 1);
            forged.writeUtf("x");
            assertThrows(IllegalArgumentException.class, () -> GoalSyncPacket.decode(forged));
        } finally {
            forged.release();
        }
    }
}
