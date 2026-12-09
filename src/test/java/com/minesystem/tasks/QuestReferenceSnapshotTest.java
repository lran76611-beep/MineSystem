package com.minesystem.tasks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class QuestReferenceSnapshotTest {
    @TempDir Path root;
    @Test void missingSlotAndNullNeverCreateAFallbackOrAnyDirectory() {
        Path missing = root.resolve("not-created");
        assertTrue(QuestStore.referenceSnapshot(missing.toFile()).isEmpty());
        assertFalse(Files.exists(missing));
        assertThrows(NullPointerException.class, () -> QuestStore.referenceSnapshot(null));
    }
    @Test void pureDiskSnapshotLeavesTrackingReadMarkerAndTaskBytesUntouched() throws Exception {
        Path slot = Files.createDirectory(root.resolve("synthetic-slot"));
        Path quests = slot.resolve("quests.json"), tracking = slot.resolve("tracked-task.json"), marker = root.resolve("synthetic-slot.read-watermark");
        Files.writeString(quests, "[{\"id\":\"synthetic-task\",\"title\":\"Literal task\",\"steps\":[]}]");
        Files.writeString(tracking, "{broken synthetic preference");
        Files.writeString(marker, "{broken synthetic marker");
        byte[] before = Files.readAllBytes(quests), trackBefore = Files.readAllBytes(tracking), markerBefore = Files.readAllBytes(marker);
        List<Quest> snapshot = QuestStore.referenceSnapshot(slot.toFile());
        assertEquals(1, snapshot.size()); assertEquals("synthetic-task", snapshot.get(0).id);
        snapshot.get(0).title = "Only this copy changed";
        assertEquals("Literal task", QuestStore.referenceSnapshot(slot.toFile()).get(0).title);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertArrayEquals(before, Files.readAllBytes(quests)); assertArrayEquals(trackBefore, Files.readAllBytes(tracking)); assertArrayEquals(markerBefore, Files.readAllBytes(marker));
        try (var files = Files.list(slot)) { assertEquals(2, files.count()); }
    }
    @Test void malformedDataIsUnavailableNotAnEmptyRepairedStore() throws Exception {
        Path slot = Files.createDirectory(root.resolve("malformed-slot")); Path file = slot.resolve("quests.json");
        Files.writeString(file, "{synthetic malformed array"); byte[] before = Files.readAllBytes(file);
        assertThrows(IllegalStateException.class, () -> QuestStore.referenceSnapshot(slot.toFile()));
        assertArrayEquals(before, Files.readAllBytes(file));
        try (var files = Files.list(slot)) { assertEquals(1, files.count()); }
    }
    @Test void cachedSnapshotDoesNotExposeMutableQuestOrTriggerAnotherWrite() throws Exception {
        Path slot = Files.createDirectory(root.resolve("cached-slot"));
        Files.writeString(slot.resolve("quests.json"), "[{\"id\":\"cached-task\",\"title\":\"Cached task\",\"steps\":[]}]");
        var cache = QuestStore.class.getDeclaredField("cached");
        cache.setAccessible(true); Object previous = cache.get(null);
        try {
            QuestStore store = QuestStore.load(slot.toFile());
            cache.set(null, store);
            byte[] before = Files.readAllBytes(slot.resolve("quests.json"));
            var snapshot = QuestStore.referenceSnapshot(slot.toFile()); snapshot.get(0).title = "Snapshot only";
            assertEquals("Cached task", store.get("cached-task").title);
            assertArrayEquals(before, Files.readAllBytes(slot.resolve("quests.json")));
            assertFalse(Files.exists(root.resolve("unused")));
        } finally { cache.set(null, previous); }
    }
}
