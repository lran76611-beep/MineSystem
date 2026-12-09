package com.minesystem.state;

import com.minesystem.affinity.AffinityLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AffinityFloorMigrationTest {
    private static String migrationId() { return "legacy-affinity-floor-0-100"; }
    private static long receipts(CompanionState state) {
        return state.affinityLog().all().stream().filter(e -> migrationId().equals(e.eventId)).count();
    }

    @Test void writableLoadPatchesOnlyKnownNegativeDimensionsAndPreservesHistory(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-migration");
        Path meta = slots.active().dir().toPath().resolve("slot.json");
        String oldLog = "{\"dimension\":\"trust\",\"delta\":-2,\"reason\":\"historical\",\"unknownLogField\":\"preserve\"}";
        Files.writeString(meta, "{\"persona\":\"observer\",\"extension\":{\"keep\":true},"
                + "\"affinity\":{\"closeness\":-2147483648,\"regard\":8,\"trust\":12,\"familiarity\":0,\"curiosity\":-1,\"other\":-7,\"unknownAffinityField\":\"preserve\"},"
                + "\"affinityLog\":[" + oldLog + "],\"affinityEventIds\":[\"existing\\u0000trust\"],\"affinitySourceMovements\":[{\"at\":1,\"source\":\"ai\",\"dimension\":\"trust\",\"amount\":2}]}", StandardCharsets.UTF_8);
        CompanionState state = CompanionState.load(slots.active().dir());
        assertEquals(0, state.affinity().get("closeness"));
        assertEquals(0, state.affinity().get("curiosity"));
        assertEquals(8, state.affinity().get("regard"));
        assertEquals(1, receipts(state));
        AffinityLog.Entry receipt = state.affinityLog().all().stream().filter(e -> migrationId().equals(e.eventId)).findFirst().orElseThrow();
        assertEquals(0, receipt.delta);
        assertEquals(-2147483648, receipt.migrationBefore.get("closeness"));
        assertEquals(2L, state.affinityLog().sourceMovementSince("ai", "trust", 0));
        String saved = Files.readString(meta);
        assertTrue(saved.contains("\"extension\":{\"keep\":true}"));
        assertTrue(saved.contains("unknownAffinityField"));
        assertTrue(saved.contains("unknownLogField"));
        assertTrue(saved.contains("\"delta\":-2"));
        assertTrue(saved.contains("existing"));
        CompanionState reopened = CompanionState.load(slots.active().dir());
        assertEquals(1, receipts(reopened));
    }

    @Test void receiptSurvivesRecentLogEvictionAndDoesNotRepeat(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-eviction");
        Path meta = slots.active().dir().toPath().resolve("slot.json");
        Files.writeString(meta, "{\"persona\":\"observer\",\"affinity\":{\"trust\":-1}}", StandardCharsets.UTF_8);
        CompanionState state = CompanionState.load(slots.active().dir());
        for (int i = 0; i < AffinityLog.MAX_ENTRIES + 5; i++) state.affinityLog().record("trust", 1, "noise " + i);
        assertTrue(state.saveMeta());
        assertEquals(0, receipts(state));
        CompanionState reopened = CompanionState.load(slots.active().dir());
        assertEquals(0, reopened.affinity().get("trust"));
        assertTrue(reopened.affinityLog().containsEvent(migrationId(), "all"));
        assertEquals(0, receipts(reopened), "the migration audit is not re-created after bounded log eviction");
    }

    @Test void failedPatchKeepsOriginalBytesAndPendingAuditUntilSameStateSaveSucceeds(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-failed-patch");
        Path meta = slots.active().dir().toPath().resolve("slot.json");
        String original = "{\"persona\":\"observer\",\"extension\":{\"x\":1},\"affinity\":{\"closeness\":-9}}";
        Files.writeString(meta, original, StandardCharsets.UTF_8);
        Path tempDirectory = Path.of(meta.toString() + ".tmp");
        Files.createDirectory(tempDirectory);
        CompanionState state = CompanionState.load(slots.active().dir());
        assertEquals(original, Files.readString(meta), "failed temp write must leave source bytes unchanged");
        assertEquals(0, state.affinity().get("closeness"));
        assertEquals(0, receipts(state), "failed migration is not represented as durable in memory");
        Files.delete(tempDirectory);
        assertTrue(state.saveMeta(), "ordinary same-instance save retries the pending atomic patch");
        assertEquals(1, receipts(state));
        assertEquals(0, state.affinity().get("closeness"));
        assertTrue(Files.readString(meta).contains(migrationId()));
    }
    @Test void failedPatchCanRetryOnNextLoad(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-reload-retry");
        Path meta = slots.active().dir().toPath().resolve("slot.json");
        Files.writeString(meta, "{\"persona\":\"observer\",\"affinity\":{\"trust\":-7}}", StandardCharsets.UTF_8);
        Path tempDirectory = Path.of(meta.toString() + ".tmp");
        Files.createDirectory(tempDirectory);
        CompanionState.load(slots.active().dir());
        Files.delete(tempDirectory);
        CompanionState retry = CompanionState.load(slots.active().dir());
        assertEquals(1, receipts(retry));
        assertTrue(Files.readString(meta).contains(migrationId()));
    }

    @Test void slotsKeepMigrationReceiptsAndAffinitySeparate(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-isolation");
        CompanionSlot first = slots.active();
        CompanionSlot second = slots.create("second", "observer");
        Path firstMeta = first.dir().toPath().resolve("slot.json");
        Path secondMeta = second.dir().toPath().resolve("slot.json");
        Files.writeString(firstMeta, "{\"persona\":\"observer\",\"affinity\":{\"trust\":-2}}", StandardCharsets.UTF_8);
        Files.writeString(secondMeta, "{\"persona\":\"observer\",\"affinity\":{\"trust\":30}}", StandardCharsets.UTF_8);
        CompanionState migrated = CompanionState.load(first.dir());
        CompanionState untouched = CompanionState.load(second.dir());
        assertEquals(0, migrated.affinity().get("trust"));
        assertEquals(1, receipts(migrated));
        assertEquals(30, untouched.affinity().get("trust"));
        assertEquals(0, receipts(untouched));
        assertFalse(Files.readString(secondMeta).contains(migrationId()));
    }

    @Test void readOnlyLoadProjectsNegativeValuesWithoutWritingOrReceipt(@TempDir Path root) throws Exception {
        Path slot = root.resolve("slot"); Files.createDirectories(slot);
        Path meta = slot.resolve("slot.json");
        String original = "{\"persona\":\"observer\",\"affinity\":{\"closeness\":-4}}";
        Files.writeString(meta, original, StandardCharsets.UTF_8);
        CompanionState state = CompanionState.loadReadOnly(slot.toFile(), "slot", "observer");
        assertNotNull(state);
        assertEquals(0, state.affinity().get("closeness"));
        assertTrue(state.affinityLog().all().isEmpty());
        assertEquals(original, Files.readString(meta));
    }
    @Test void pendingRetryAtomicallySavesCurrentStatePolicyAndPreservesRawHistory(@TempDir Path root) throws Exception {
        CompanionSlots slots = CompanionSlots.open(root.toFile(), "sp_affinity-pending-save");
        Path meta = slots.active().dir().toPath().resolve("slot.json");
        String original = "{\"persona\":\"observer\",\"extension\":{\"preserve\":true},"
                + "\"affinity\":{\"trust\":-3,\"unknownAffinityField\":\"keep\"},"
                + "\"affinityLog\":[{\"dimension\":\"trust\",\"delta\":-1,\"reason\":\"old\",\"unknownLogField\":\"keep\"}]}";
        Files.writeString(meta, original, StandardCharsets.UTF_8);
        Path blockedTemp = Path.of(meta + ".tmp");
        Files.createDirectory(blockedTemp);
        CompanionState state = CompanionState.load(slots.active().dir());
        assertEquals(original, Files.readString(meta));
        Files.delete(blockedTemp);
        state.markFirstMeetingDone();
        String pendingCommit = Files.readString(meta);
        assertTrue(pendingCommit.contains("unknownAffinityField"));
        assertTrue(pendingCommit.contains("unknownLogField"));
        assertTrue(pendingCommit.contains("\"extension\":{\"preserve\":true}"));
        assertTrue(com.minesystem.affinity.AffinityPolicy.apply(state,
                new com.minesystem.affinity.AffinityEvent("pending-retry", "gameplay", "trust", 4, "test event")).changed());
        CompanionState reloaded = CompanionState.load(slots.active().dir());
        assertEquals(4, reloaded.affinity().get("trust"));
        assertTrue(reloaded.firstMeetingDone());
        assertEquals(1, receipts(reloaded));
        assertTrue(Files.readString(meta).contains("pending-retry"));
    }

    @Test void nestedSaveDefersToOuterAtomicCommitAndOuterFailureRollsBack(@TempDir Path root) throws Exception {
        Path slot = root.resolve("nested");
        Files.createDirectories(slot);
        CompanionState state = CompanionState.load(slot.toFile());
        Path blockedTemp = slot.resolve("slot.json.tmp");
        Files.createDirectory(blockedTemp);
        assertFalse(state.commitConversationAffinityTurn(state.affinityOwnerKey(), "session", true,
                false, "published reply", System.currentTimeMillis()));
        assertEquals(0, state.conversationAffinityEvidence().successfulRounds);
        assertEquals(0, state.affinity().get("familiarity"));
        assertTrue(state.affinityLog().all().isEmpty());
    }

    @Test void readOnlySaveMetaRejectsWithoutTouchingDisk(@TempDir Path root) throws Exception {
        Path slot = root.resolve("readonly");
        Files.createDirectories(slot);
        Path meta = slot.resolve("slot.json");
        String original = "{\"persona\":\"observer\",\"firstMeetingDone\":false}";
        Files.writeString(meta, original, StandardCharsets.UTF_8);
        CompanionState state = CompanionState.loadReadOnly(slot.toFile(), "readonly", "observer");
        state.markFirstMeetingDone();
        assertFalse(state.saveMeta());
        assertEquals(original, Files.readString(meta));
    }
    @Test void legacyNullAndBlankReasonsDoNotBreakPrompt(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("slot.json"), "{\"affinityLog\":["
                + "{\"dimension\":\"trust\",\"delta\":-1,\"reason\":null},"
                + "{\"dimension\":\"trust\",\"delta\":1,\"reason\":\" \"},"
                + "{\"dimension\":\"regard\",\"delta\":1,\"reason\":\"kept a promise\"}]}");
        CompanionState state = CompanionState.load(root.toFile());
        String prompt = assertDoesNotThrow(() -> com.minesystem.agent.PromptBuilder.situation(
                null, null, java.util.List.of(), state.affinityLog()));
        assertTrue(prompt.contains("kept a promise"));
        assertFalse(prompt.contains("null"));
    }
}
