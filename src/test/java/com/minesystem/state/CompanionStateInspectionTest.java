package com.minesystem.state;

import com.minesystem.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompanionStateInspectionTest {

    @Test
    void malformedAffinityNeverBecomesATruncatedSnapshot(@TempDir Path root) throws Exception {
        Path slot = root.resolve("s1");
        Files.createDirectories(slot);
        Path meta = slot.resolve("slot.json");
        for (String invalid : java.util.List.of("1.5", "2147483648", "\"20\"", "null")) {
            String json = "{\"id\":\"s1\",\"persona\":\"observer\",\"affinity\":{\"closeness\":0,\"regard\":0,"
                    + "\"trust\":" + invalid + ",\"familiarity\":0,\"curiosity\":0}}";
            Files.writeString(meta, json, StandardCharsets.UTF_8);
            var modified = Files.getLastModifiedTime(meta);
            CompanionState state = CompanionState.loadReadOnly(slot.toFile(), "s1", "observer");
            assertNotNull(state);
            assertFalse(state.hasAffinitySnapshot(), "invalid dimension remains unknown: " + invalid);
            assertEquals(json, Files.readString(meta));
            assertEquals(modified, Files.getLastModifiedTime(meta));
        }
    }
    @Test
    void runtimeMetaSaveRetainsSlotIdentityAndUnrelatedFields(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_identity-save");
        CompanionSlot slot = slots.active();
        Path meta = slot.dir().toPath().resolve("slot.json");
        Files.writeString(meta, "{\"name\":\"Played\",\"id\":\"" + slot.id()
                + "\",\"persona\":\"observer\",\"lastPlayedAt\":123,\"extension\":{\"keep\":true}}",
                StandardCharsets.UTF_8);

        CompanionState state = CompanionState.load(slot.dir());
        state.affinity().set("trust", 19);
        assertTrue(state.saveMeta());
        String saved = Files.readString(meta);
        assertTrue(saved.contains("\"name\":\"Played\""));
        assertTrue(saved.contains("\"id\":\"" + slot.id() + "\""));
        assertTrue(saved.contains("\"persona\":\"observer\""));
        assertTrue(saved.contains("\"lastPlayedAt\":123"));
        assertTrue(saved.contains("\"extension\":{\"keep\":true}"));
    }

    @Test
    void inactiveInspectionIsOwnerBoundReadOnlyAndDoesNotSwitchRuntime(@TempDir Path root) throws Exception {
        CompanionContext context = new CompanionContext(root.toFile());
        context.refresh("sp_inspection");
        CompanionSlots slots = context.slots();
        CompanionSlot liveSlot = slots.active();
        assertTrue(context.activate(liveSlot.id()));
        CompanionState liveState = context.state();
        var liveChat = context.chatStore();
        liveChat.add(LlmClient.userMsg("live conversation"));

        CompanionSlot inspected = slots.create("inspection", "observer");
        CompanionState stored = CompanionState.load(inspected.dir());
        stored.affinity().set("trust", 26);
        stored.storyProgress().markPresented("observer", "readable");
        assertTrue(stored.saveMeta());
        Files.writeString(inspected.dir().toPath().resolve("chat.jsonl"),
                "{\"role\":\"user\",\"ts\":100,\"content\":\"one\"}\n"
                        + "{\"role\":\"assistant\",\"ts\":200,\"content\":\"two\"}\n"
                        + "{\"role\":\"system\",\"ts\":300,\"content\":\"ignored\"}\n",
                StandardCharsets.UTF_8);
        Files.writeString(inspected.dir().toPath().resolve("quests.json"),
                "[{\"id\":\"settled\",\"doneAt\":8},{\"id\":\"legacy-status\",\"status\":\"done\"},"
                        + "{\"id\":\"active\",\"status\":\"active\"},{\"id\":\"steps-done\",\"steps\":[{\"status\":\"done\"},{\"status\":\"done\"}]},"
                        + "{\"id\":\"abandoned\",\"doneAt\":9,\"abandonedAt\":10}]", StandardCharsets.UTF_8);
        Files.writeString(inspected.dir().toPath().resolve("goals.json"),
                "{\"completed\":[\"g1\"]}", StandardCharsets.UTF_8);
        Map<String, String> before = snapshot(inspected.dir().toPath());
        var questsModifiedAt = Files.getLastModifiedTime(inspected.dir().toPath().resolve("quests.json"));
        var liveHistory = liveChat.history();

        CompanionState projection = CompanionState.loadReadOnly(inspected.dir(), inspected.id(), "observer");
        assertNotNull(projection);
        assertEquals(26, projection.affinity().get("trust"));
        assertFalse(projection.recordReadChapter("observer", "readable"),
                "an inactive read-only projection cannot persist a manual receipt");
        var stats = CompanionState.inspectionStatsReadOnly(inspected.dir());
        assertEquals(2, stats.messageCount());
        assertEquals(100L, stats.firstMessageAt());
        assertEquals(200L, stats.lastMessageAt());
        assertEquals(1, stats.completedTasks(), "step progress and legacy status without a server receipt are not settlement");
        assertEquals(1, CompanionState.ongoingTasksReadOnly(inspected.dir()),
                "settled, legacy-done, abandoned, and all-steps-done quests do not count as ongoing");
        assertEquals(1, stats.completedGoals());

        assertSame(liveState, context.state());
        assertSame(liveChat, context.chatStore());
        assertEquals(liveHistory, context.chatStore().history());
        assertEquals(liveSlot.id(), slots.active().id());
        assertTrue(context.isActivated());
        assertEquals(before, snapshot(inspected.dir().toPath()), "inspection must not rewrite any inspected bytes");
        assertEquals(questsModifiedAt, Files.getLastModifiedTime(inspected.dir().toPath().resolve("quests.json")),
                "read-only projection preserves source mtime as well as bytes");
        assertNull(CompanionState.loadReadOnly(inspected.dir(), inspected.id(), "wrong-owner"));
        assertNull(CompanionState.loadReadOnly(inspected.dir(), "stale-slot", "observer"));
    }

    @Test
    void historicalStateSaveWithoutSlotIdReopensAndInspectsExistingDataReadOnly(@TempDir Path root) throws Exception {
        CompanionSlots created = CompanionSlots.open(root.toFile(), "sp_legacy-writer");
        CompanionSlot slot = created.active();
        Path slotDir = slot.dir().toPath();
        Path meta = slotDir.resolve("slot.json");

        // This is the historical on-disk shape, before any current runtime load/save can normalize it.
        Files.writeString(meta,
                "{\"name\":\"Played\",\"persona\":\"observer\",\"legacyExtension\":{\"keep\":true},"
                        + "\"affinity\":{\"closeness\":0,\"regard\":0,\"trust\":26,\"familiarity\":0,\"curiosity\":0}}",
                StandardCharsets.UTF_8);
        assertFalse(Files.readString(meta).contains("\"id\""));
        Files.writeString(slotDir.resolve("chat.jsonl"),
                "{\"role\":\"user\",\"ts\":100,\"content\":\"old question\"}\n"
                        + "{\"role\":\"assistant\",\"ts\":200,\"content\":\"old answer\"}\n",
                StandardCharsets.UTF_8);
        Files.writeString(slotDir.resolve("goals.json"), "{\"completed\":[\"legacy-goal\"]}",
                StandardCharsets.UTF_8);

        CompanionSlots reopened = CompanionSlots.open(root.toFile(), "sp_legacy-writer");
        assertEquals(1, reopened.all().size(), "reopen must reuse the existing id-less slot");
        assertTrue(reopened.slotsFor("observer").contains(reopened.find(slot.id())));
        assertEquals(slot.id(), reopened.initialSelectionFor("observer").id());
        assertFalse(reopened.isActivated(), "listing an existing legacy run is not activation");

        Map<String, String> bytesBefore = snapshot(root);
        Map<String, java.nio.file.attribute.FileTime> mtimesBefore = snapshotMtimes(root);
        var directoriesBefore = directorySnapshot(root);
        CompanionState projection = CompanionState.loadReadOnly(slot.dir(), slot.id(), "observer");
        assertNotNull(projection, "historical state without explicit id is safely inspectable");
        assertEquals(26, projection.affinity().get("trust"));
        var stats = CompanionState.inspectionStatsReadOnly(slot.dir());
        assertEquals(2, stats.messageCount());
        assertEquals(100L, stats.firstMessageAt());
        assertEquals(200L, stats.lastMessageAt());
        assertEquals(1, stats.completedGoals());

        assertEquals(slot.id(), reopened.active().id());
        assertFalse(reopened.isActivated());
        assertEquals(bytesBefore, snapshot(root), "inspection leaves all save bytes unchanged");
        assertEquals(mtimesBefore, snapshotMtimes(root), "inspection leaves all save mtimes unchanged");
        assertEquals(directoriesBefore, directorySnapshot(root), "inspection creates no slot or directory");

        CompanionState runtime = CompanionState.load(slot.dir());
        assertTrue(runtime.saveMeta());
        assertFalse(Files.readString(meta).contains("\"id\""), "runtime saves do not invent legacy identity");
        assertTrue(Files.readString(meta).contains("legacyExtension"), "unrelated saved metadata survives writes");
        CompanionSlots savedAgain = CompanionSlots.open(root.toFile(), "sp_legacy-writer");
        assertEquals(slot.id(), savedAgain.initialSelectionFor("observer").id(),
                "the same historical slot remains visible after a runtime save and reopen");
    }

    @Test
    void missingPersistedStoresRemainUnknownAndLegacyTimestampIsNotInferred(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_old");
        CompanionSlot slot = slots.active();
        assertEquals(0L, slot.lastPlayedAt());
        var stats = CompanionState.inspectionStatsReadOnly(slot.dir());
        assertNull(stats.messageCount());
        assertNull(stats.completedTasks());
        assertNull(CompanionState.ongoingTasksReadOnly(slot.dir()));
        assertNull(stats.completedGoals());
        Files.writeString(slot.dir().toPath().resolve("quests.json"), "not-json", StandardCharsets.UTF_8);
        assertNull(CompanionState.ongoingTasksReadOnly(slot.dir()), "corrupt quest data stays unknown");
        Files.writeString(slot.dir().toPath().resolve("quests.json"),
                "[{\"id\":\"malformed\",\"status\":{},\"steps\":[]}]", StandardCharsets.UTF_8);
        assertNull(CompanionState.ongoingTasksReadOnly(slot.dir()), "malformed quest records remain unknown");
        assertNull(CompanionState.completedTasksReadOnly(slot.dir()), "malformed quest records are not reported as zero");
        Files.writeString(slot.dir().toPath().resolve("quests.json"),
                "[{\"id\":\"bad-time\",\"doneAt\":-1,\"steps\":[]}]", StandardCharsets.UTF_8);
        assertNull(CompanionState.completedTasksReadOnly(slot.dir()), "negative settlement timestamps stay unknown");
        Files.writeString(slot.dir().toPath().resolve("chat.jsonl"),
                "{\"role\":\"user\",\"ts\":1.5,\"content\":\"bad timestamp\"}\n", StandardCharsets.UTF_8);
        assertNull(CompanionState.inspectionStatsReadOnly(slot.dir()).messageCount(),
                "fractional timestamps invalidate chat counts instead of being truncated");
    }

    private static Map<String, String> snapshot(Path root) throws Exception {
        Map<String, String> result = new LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                result.put(root.relativize(path).toString(), Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
            }
        }
        return result;
    }
    private static Map<String, java.nio.file.attribute.FileTime> snapshotMtimes(Path root) throws Exception {
        Map<String, java.nio.file.attribute.FileTime> result = new LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList())
                result.put(root.relativize(path).toString(), Files.getLastModifiedTime(path));
        }
        return result;
    }

    private static java.util.List<String> directorySnapshot(Path root) throws Exception {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isDirectory).map(path -> root.relativize(path).toString())
                    .sorted().toList();
        }
    }

}
