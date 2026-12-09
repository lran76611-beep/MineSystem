package com.minesystem.activity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryStoreTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000020");
    @TempDir Path temp;

    @Test
    void openMissingDoesNotCreateOwnerDirectory() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        assertTrue(store.writable());
        assertFalse(Files.exists(owner));
        assertTrue(store.archive().raw().isEmpty());
    }

    @Test
    void expiredRowsBecomeGzipSummaryBeforeTheyLeaveCommittedRawArchive() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        ActivityHistoryEntry old = event(1, 1_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 3, 2);
        ActivityHistoryEntry recent = event(2, 11_000_000, ActivityEvent.Kind.KILL, "minecraft:zombie", 0, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(old, recent), false, 0), 12_000_000));
        assertEquals(List.of(recent), store.archive().raw());
        ActivityIntervalSummary cold = store.query(0, 300_000);
        assertEquals(3, cold.eventCounts().values().iterator().next().amount());
        assertFalse(Files.exists(owner.resolve("activity-memory")));
        ActivityHistoryStore reopened = ActivityHistoryStore.open(owner);
        assertTrue(reopened.writable());
        assertEquals(List.of(recent), reopened.archive().raw());
        assertEquals(2, reopened.query(0, 300_000).eventCounts().values().iterator().next().occurrences());
    }

    @Test
    void partialColdBucketQueriesAreExplicitlyBoundaryUncertain() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        ActivityHistoryStore store = ActivityHistoryStore.open(ActivityHistoryStore.fileFor(slot, PLAYER, "luna"));
        ActivityHistoryEntry old = event(1, 10_000, ActivityEvent.Kind.PICKUP, "minecraft:apple", 1, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(old), false, 0), 11_000_000));
        ActivityIntervalSummary partial = store.query(1, 200_000);
        assertTrue(partial.boundaryUncertain());
        assertEquals(1, partial.eventCounts().values().iterator().next().occurrences());
    }

    @Test
    void reducedCapacityEvictsOldestIndexedBucketAndKeepsWatermark() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner, 1_000_000, 1);
        ActivityHistoryEntry old = event(1, 10_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(old), false, 0), 12_000_000));
        ActivityHistoryEntry newer = event(2, 310_000, ActivityEvent.Kind.PLACE, "minecraft:dirt", 2, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(newer), false, 0), 12_000_000));
        assertTrue(store.archive().evictedThrough() >= 300_000);
        assertTrue(store.archive().incomplete());
        assertTrue(store.query(300_000, 600_000).eventCounts().containsKey(new ActivityIntervalSummary.EventKey(
                ActivityEvent.Kind.PLACE, "minecraft:dirt", ActivityEvent.Source.SERVER)));
        assertTrue(store.query(0, 300_000).eventCounts().isEmpty());
    }

    @Test
    void rawRetentionUsesExactThreeHourWallClockCutoffIncludingOfflineAge() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        ActivityHistoryStore store = ActivityHistoryStore.open(ActivityHistoryStore.fileFor(slot, PLAYER, "luna"));
        long now = 20_000_000L;
        long cutoff = now - ActivityHistoryStore.RAW_RETENTION_MILLIS;
        ActivityHistoryEntry expired = event(1, cutoff - 1, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1);
        ActivityHistoryEntry exactCutoff = event(2, cutoff, ActivityEvent.Kind.PLACE, "minecraft:dirt", 1, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(expired, exactCutoff), false, 0), now));
        assertEquals(List.of(exactCutoff), store.archive().raw(), "the cutoff is exclusive: exactly three hours old remains raw");
        ActivityIntervalSummary cold = store.query(9_000_000, 9_300_000);
        assertTrue(cold.eventCounts().containsKey(new ActivityIntervalSummary.EventKey(
                ActivityEvent.Kind.BREAK, "minecraft:stone", ActivityEvent.Source.SERVER)));
    }

    @Test
    void sameBucketCompactionScalesIncrementallyAndDeduplicatesRepeatedStaleSnapshots() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        ActivityHistoryStore store = ActivityHistoryStore.open(ActivityHistoryStore.fileFor(slot, PLAYER, "luna"));
        ArrayList<ActivityHistoryEntry> firstBatch = new ArrayList<>();
        ArrayList<ActivityHistoryEntry> fullSnapshot = new ArrayList<>();
        for (int i = 1; i <= 2_000; i++) {
            ActivityHistoryEntry row = event(i, i, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1);
            firstBatch.add(row); fullSnapshot.add(row);
        }
        long now = 12_000_000L;
        ActivityHistoryArchive staleFirstSnapshot = new ActivityHistoryArchive(firstBatch, false, 0);
        assertTrue(store.save(staleFirstSnapshot, now));
        assertTrue(store.archive().raw().isEmpty());
        for (int i = 2_001; i <= 3_000; i++)
            fullSnapshot.add(event(i, i, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1));
        ActivityHistoryArchive incrementalFullSnapshot = new ActivityHistoryArchive(fullSnapshot, false, 0);
        assertTrue(store.save(incrementalFullSnapshot, now));
        assertTrue(store.archive().raw().isEmpty());
        assertTrue(store.save(incrementalFullSnapshot, now), "replaying a stale full snapshot is idempotent");
        ActivityIntervalSummary.Counts counts = store.query(0, ActivityHistoryStore.COLD_BUCKET_MILLIS)
                .eventCounts().get(new ActivityIntervalSummary.EventKey(
                        ActivityEvent.Kind.BREAK, "minecraft:stone", ActivityEvent.Source.SERVER));
        assertEquals(3_000, counts.amount());
        assertEquals(3_000, counts.occurrences());
    }

    @Test
    void incrementalSameBucketMovementDoesNotInventBoundaryCrossingPair() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        ActivityHistoryStore store = ActivityHistoryStore.open(ActivityHistoryStore.fileFor(slot, PLAYER, "luna"));
        ActivityHistoryEntry first = environment(1, 1_000, 0, 64, 0);
        ActivityHistoryEntry second = environment(2, 6_000, 3, 68, 4);
        long now = 12_000_000L;
        assertTrue(store.save(new ActivityHistoryArchive(List.of(first), false, 0), now));
        assertTrue(store.save(new ActivityHistoryArchive(List.of(first, second), false, 0), now));
        ActivityIntervalSummary cold = store.query(0, ActivityHistoryStore.COLD_BUCKET_MILLIS);
        assertEquals(2, cold.samples());
        assertEquals(0, cold.movementPairs());
        assertEquals(0.0, cold.distance3d(), 1e-9);
        assertTrue(cold.boundaryUncertain(), "movement spanning an incremental cold contribution boundary is undisclosed");
    }

    @Test
    void oneSaveCommitsMultipleExpiredBucketsAndEvictsOldestFirstAtSegmentQuota() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner, 1_000_000, 2);
        List<ActivityHistoryEntry> rows = threeBuckets();
        assertTrue(store.save(new ActivityHistoryArchive(rows, false, 0), 12_000_000));
        assertTrue(store.archive().raw().isEmpty(), "all rows are committed as cold summaries or explicit FIFO eviction");
        assertEquals(300_000, store.archive().evictedThrough());
        assertTrue(store.archive().incomplete());
        assertEquals(2, store.query(300_000, 600_000).eventCounts().get(eventKey("minecraft:stone")).amount());
        assertEquals(3, store.query(600_000, 900_000).eventCounts().get(eventKey("minecraft:stone")).amount());
    }

    @Test
    void oneSaveUsesCompressedByteQuotaFifoAndRetainsNewestBucket() throws IOException {
        List<ActivityHistoryEntry> rows = threeBuckets();
        Path probeSlot = Files.createDirectory(temp.resolve("probe"));
        Path probeOwner = ActivityHistoryStore.fileFor(probeSlot, PLAYER, "luna");
        ActivityHistoryStore probe = ActivityHistoryStore.open(probeOwner);
        assertTrue(probe.save(new ActivityHistoryArchive(rows, false, 0), 12_000_000));
        long byteLimit = 0;
        try (var files = Files.newDirectoryStream(probeOwner, "c-*.gz")) {
            for (Path file : files) byteLimit = Math.max(byteLimit, Files.size(file));
        }
        assertTrue(byteLimit > 0);

        Path slot = Files.createDirectory(temp.resolve("limited"));
        ActivityHistoryStore limited = ActivityHistoryStore.open(
                ActivityHistoryStore.fileFor(slot, PLAYER, "luna"), byteLimit, ActivityHistoryStore.MAX_SEGMENTS);
        assertTrue(limited.save(new ActivityHistoryArchive(rows, false, 0), 12_000_000));
        assertTrue(limited.archive().raw().isEmpty());
        assertEquals(600_000, limited.archive().evictedThrough());
        assertTrue(limited.archive().incomplete());
        assertEquals(3, limited.query(600_000, 900_000).eventCounts().get(eventKey("minecraft:stone")).amount());
    }

    @Test
    void preIndexIoFailurePreservesCommittedRawIndexAndExternalFiles() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryEntry retained = event(1, 11_500_000, ActivityEvent.Kind.KILL, "minecraft:zombie", 0, 1);
        ActivityHistoryStore original = ActivityHistoryStore.open(owner);
        assertTrue(original.save(new ActivityHistoryArchive(List.of(retained), false, 0), 12_000_000));
        byte[] originalIndex = Files.readAllBytes(owner.resolve("index.v2"));
        Path external = Files.writeString(slot.resolve("external.keep"), "keep me");

        ActivityHistoryStore faulty = ActivityHistoryStore.open(owner,
                ActivityHistoryStore.MAX_COLD_BYTES, ActivityHistoryStore.MAX_SEGMENTS, true);
        ActivityHistoryEntry expired = event(2, 10_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 2, 1);
        assertFalse(faulty.save(new ActivityHistoryArchive(List.of(retained, expired), false, 0), 12_000_000));
        assertEquals(List.of(retained), faulty.archive().raw());
        assertArrayEquals(originalIndex, Files.readAllBytes(owner.resolve("index.v2")));
        assertEquals("keep me", Files.readString(external));
        try (var files = Files.newDirectoryStream(owner, "c-*.gz")) {
            assertTrue(files.iterator().hasNext(), "failed pre-index cold installation is preserved as an unindexed orphan");
        }
    }

    @Test
    void changedOrDeletedColdContentsAreNeverTrusted() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(
                event(1, 10_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1)), false, 0), 12_000_000));
        Path cold = coldFile(owner);
        byte[] changed = Files.readAllBytes(cold);
        changed[0] ^= 1;
        Files.write(cold, changed);
        assertFalse(ActivityHistoryStore.open(owner).writable());
        ActivityIntervalSummary query = store.query(0, ActivityHistoryStore.COLD_BUCKET_MILLIS);
        assertTrue(query.incomplete());
        assertTrue(query.boundaryUncertain());
        Files.delete(cold);
        assertFalse(ActivityHistoryStore.open(owner).writable(), "a deleted indexed segment invalidates the owner store");
    }

    @Test
    void unsafeOwnerPathIsNonWritable() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        Files.createDirectories(owner.getParent());
        Files.writeString(owner, "not a directory");
        assertFalse(ActivityHistoryStore.open(owner).writable());
    }

    @Test
    void unknownOrChangedFilesAndIndexArePreservedAndDisableWrites() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(event(1, 1, ActivityEvent.Kind.OPEN, "minecraft:chest", 0, 1)), false, 0), 2));
        Path unknown = Files.writeString(owner.resolve("external.dat"), "keep");
        assertFalse(store.writable());
        assertFalse(ActivityHistoryStore.open(owner).writable());
        assertEquals("keep", Files.readString(unknown));

        Path otherSlot = Files.createDirectory(temp.resolve("other"));
        Path otherOwner = ActivityHistoryStore.fileFor(otherSlot, PLAYER, "luna");
        ActivityHistoryStore second = ActivityHistoryStore.open(otherOwner);
        assertTrue(second.save(new ActivityHistoryArchive(List.of(event(2, 2, ActivityEvent.Kind.OPEN, "minecraft:chest", 0, 1)), false, 0), 3));
        Files.write(otherOwner.resolve("index.v2"), new byte[]{1, 2, 3});
        assertFalse(ActivityHistoryStore.open(otherOwner).writable());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(otherOwner.resolve("index.v2")));
    }

    @Test
    void externalEditAfterOpenIsNotOverwritten() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(event(1, 1, ActivityEvent.Kind.OPEN, "minecraft:chest", 0, 1)), false, 0), 2));
        byte[] changed = Files.readAllBytes(owner.resolve("index.v2")); changed[changed.length - 1] ^= 1;
        Files.write(owner.resolve("index.v2"), changed);
        byte[] preimage = Files.readAllBytes(owner.resolve("index.v2"));
        assertFalse(store.save(new ActivityHistoryArchive(List.of(event(2, 2, ActivityEvent.Kind.OPEN, "minecraft:barrel", 0, 1)), false, 0), 3));
        assertArrayEquals(preimage, Files.readAllBytes(owner.resolve("index.v2")));
    }

    @Test
    void missingOrReplacedSlotIsNonWritable() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("slot"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore opened = ActivityHistoryStore.open(owner);
        Path moved = temp.resolve("moved-slot");
        Files.move(slot, moved);
        assertFalse(opened.writable(), "a deleted slot is non-writable");
        Files.createDirectory(slot);
        assertFalse(opened.writable(), "a replacement directory at the same path has a different captured identity");
    }

    @Test
    void rawUnionOverflowRejectsSaveWithoutAcknowledgingDroppedRows() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("union"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner);
        ActivityHistoryEntry original = event(1, 1, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1);
        assertTrue(store.save(new ActivityHistoryArchive(List.of(original), false, 0), 3));
        byte[] index = Files.readAllBytes(owner.resolve("index.v2"));
        ArrayList<ActivityHistoryEntry> rows = new ArrayList<>();
        for (int i = 0; i < ActivityHistoryArchive.MAX_RAW_ROWS; i++)
            rows.add(event(i + 2, 2, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1));
        assertFalse(store.save(new ActivityHistoryArchive(rows, false, 0), 3));
        assertEquals(List.of(original), store.archive().raw());
        assertArrayEquals(index, Files.readAllBytes(owner.resolve("index.v2")));
    }

    @Test
    void boundedCatchupCommitsDurableRawAndNextSnapshotMakesProgress() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("catchup"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner, 1_000_000, 2);
        ArrayList<ActivityHistoryEntry> rows = new ArrayList<>();
        for (int i = 0; i < 34; i++)
            rows.add(event(i + 1, i * ActivityHistoryStore.COLD_BUCKET_MILLIS + 1,
                    ActivityEvent.Kind.BREAK, "minecraft:stone", i + 1, 1));
        ActivityHistoryArchive submitted = new ActivityHistoryArchive(rows, false, 0);
        long now = 30_000_000L;
        assertTrue(store.save(submitted, now), "remaining expired raw is durable, not a failed save");
        assertEquals(2, store.archive().raw().size(), "maintenance work is bounded to 32 bucket commits");
        ActivityHistory history = new ActivityHistory(submitted);
        history.acknowledge(submitted, store.archive());
        assertEquals(store.archive().raw(), history.snapshot().raw());
        store = ActivityHistoryStore.open(owner, 1_000_000, 2);
        assertTrue(store.save(history.snapshot(), now));
        assertTrue(store.archive().raw().isEmpty());
        assertEquals(34, store.query(33 * ActivityHistoryStore.COLD_BUCKET_MILLIS,
                34 * ActivityHistoryStore.COLD_BUCKET_MILLIS).eventCounts().get(eventKey("minecraft:stone")).amount());
    }

    @Test
    void evictedStaleSnapshotIsRejectedWithoutResurrectingRaw() throws IOException {
        Path slot = Files.createDirectory(temp.resolve("stale"));
        Path owner = ActivityHistoryStore.fileFor(slot, PLAYER, "luna");
        ActivityHistoryStore store = ActivityHistoryStore.open(owner, 1_000_000, 2);
        ActivityHistoryArchive submitted = new ActivityHistoryArchive(threeBuckets(), false, 0);
        assertTrue(store.save(submitted, 12_000_000));
        ActivityHistoryArchive committed = store.archive();
        byte[] index = Files.readAllBytes(owner.resolve("index.v2"));
        assertFalse(store.save(submitted, 12_000_000), "evicted identities cannot be safely reconstructed");
        assertEquals(committed, store.archive());
        assertArrayEquals(index, Files.readAllBytes(owner.resolve("index.v2")));
        assertTrue(store.writable());
        assertEquals(3, store.query(600_000, 900_000).eventCounts().get(eventKey("minecraft:stone")).amount());
    }

    private static ActivityHistoryEntry event(long sequence, long at, ActivityEvent.Kind kind, String id, long amount, long occurrences) {
        return ActivityHistoryEntry.event(SESSION, sequence,
                new ActivityEvent(kind, id, at, at, amount, occurrences, ActivityEvent.Source.SERVER));
    }
    private static List<ActivityHistoryEntry> threeBuckets() {
        return List.of(
                event(1, 10_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 1, 1),
                event(2, 310_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 2, 1),
                event(3, 610_000, ActivityEvent.Kind.BREAK, "minecraft:stone", 3, 1));
    }

    private static ActivityIntervalSummary.EventKey eventKey(String subject) {
        ActivityEvent.Kind kind = switch (subject) {
            case "minecraft:stone" -> ActivityEvent.Kind.BREAK;
            case "minecraft:dirt" -> ActivityEvent.Kind.PLACE;
            default -> ActivityEvent.Kind.PICKUP;
        };
        return new ActivityIntervalSummary.EventKey(kind, subject, ActivityEvent.Source.SERVER);
    }

    private static Path coldFile(Path owner) throws IOException {
        try (var files = Files.newDirectoryStream(owner, "c-*.gz")) {
            return files.iterator().next();
        }
    }

    private static ActivityHistoryEntry environment(long sequence, long at, double x, double y, double z) {
        ActivityEnvironmentSample sample = new ActivityEnvironmentSample(at, "minecraft:overworld", "minecraft:plains",
                x, y, z, "minecraft:stone", ActivityEnvironmentSample.Sky.VISIBLE,
                ActivityEnvironmentSample.StructureStatus.KNOWN, List.of("minecraft:village"),
                ActivityEvent.Source.CLIENT, false);
        return ActivityHistoryEntry.environment(SESSION, sequence, sample);
    }
}
