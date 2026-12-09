package com.minesystem.server;

import com.minesystem.net.QuestSyncPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import com.minesystem.tasks.Quest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompletionActorTest {
    @Test void taskSnapshotCarriesOnlyTheRecordedActor() {
        Quest task = new Quest("task", "Task", "", "ai", "");
        QuestSyncPacket packet = QuestSyncPacket.of(List.of(task), Map.of(), Map.of("task", "1"),
                Map.of(), "", Map.of("task", "Alice"));

        assertEquals("Alice", packet.quests().get(0).completedBy);
    }

    @Test void snapshotsWithoutActorMetadataStayUnrecorded() {
        Quest task = new Quest("old-task", "Old task", "", "ai", "");
        QuestSyncPacket packet = QuestSyncPacket.of(List.of(task), Map.of(), Map.of("old-task", "1"), Map.of());

        assertEquals("", packet.quests().get(0).completedBy);

    }
    @Test void taskActorMetadataSurvivesTheExistingPacketCodec() {
        Quest task = new Quest("task", "Task", "", "ai", "");
        QuestSyncPacket original = QuestSyncPacket.of(List.of(task), Map.of(), Map.of("task", "1"),
                Map.of(), "", Map.of("task", "Alice"));
        FriendlyByteBuf bytes = new FriendlyByteBuf(Unpooled.buffer());
        QuestSyncPacket decoded;
        try {
            QuestSyncPacket.encode(original, bytes);
            decoded = QuestSyncPacket.decode(bytes);
            assertEquals(0, bytes.readableBytes());
        } finally {
            bytes.release();
        }

        assertEquals("Alice", decoded.quests().get(0).completedBy);
    }
}
