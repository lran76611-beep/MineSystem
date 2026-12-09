package com.minesystem.activity;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ActivityHistoryCodecTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void archiveRoundTripKeepsPayloadsGapIdentityAndMetadata() {
        ActivityHistoryArchive source = new ActivityHistoryArchive(List.of(
                ActivityHistoryEntry.event(SESSION, 1, new ActivityEvent(ActivityEvent.Kind.KILL, "minecraft:zombie", 10, 20, 0, 2, ActivityEvent.Source.SERVER)),
                ActivityHistoryEntry.environment(SESSION, 2, sample(30)),
                ActivityHistoryEntry.gap(SESSION, 3, 40, ActivityHistoryEntry.Gap.NETWORK)), true, 25);
        assertEquals(source, ActivityHistoryCodec.decodeArchive(ActivityHistoryCodec.encodeArchive(source)));
    }

    @Test
    void summaryGzipRoundTripAndVersionTrailingCorruptionAreStrict() {
        ActivityHistory history = new ActivityHistory(new ActivityHistoryArchive(List.of(
                ActivityHistoryEntry.event(SESSION, 1, new ActivityEvent(ActivityEvent.Kind.BREAK, "minecraft:stone", 10, 20, 2, 1, ActivityEvent.Source.SERVER))), false, 0));
        ActivityIntervalSummary summary = history.query(0, 100);
        byte[] compressed = ActivityHistoryCodec.gzipSummary(summary);
        assertEquals(summary.eventCounts(), ActivityHistoryCodec.gunzipSummary(compressed).eventCounts());
        byte[] version = ActivityHistoryCodec.encodeSummary(summary); version[7] = 3;
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.decodeSummary(version));
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.decodeSummary(
                java.util.Arrays.copyOf(ActivityHistoryCodec.encodeSummary(summary), ActivityHistoryCodec.encodeSummary(summary).length + 1)));
        compressed[compressed.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.gunzipSummary(compressed));
    }

    @Test
    void rejectsUnknownArchiveVersionMalformedUtf8AndExpansionBomb() throws Exception {
        byte[] archive = ActivityHistoryCodec.encodeArchive(ActivityHistoryArchive.empty()); archive[7] = 99;
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.decodeArchive(archive));
        byte[] expansion;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(); GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(new byte[ActivityHistoryCodec.MAX_SUMMARY_BYTES + 1]);
            gzip.finish(); expansion = out.toByteArray();
        }
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.gunzipSummary(expansion));
        assertThrows(IllegalArgumentException.class, () -> new ActivityEvent(ActivityEvent.Kind.PICKUP, "\uD800", 1, 1, 1, 1, ActivityEvent.Source.CLIENT));
    }

    @Test
    void boundsCompressedAndRawLengthsBeforeExpansion() {
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.gunzipSummary(new byte[ActivityHistoryCodec.MAX_COMPRESSED_SUMMARY_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> ActivityHistoryCodec.decodeArchive(new byte[ActivityHistoryCodec.MAX_ARCHIVE_BYTES + 1]));
    }

    private static ActivityEnvironmentSample sample(long at) {
        return new ActivityEnvironmentSample(at, "minecraft:overworld", "unknown", 1.5, 64, -2.5, "unknown",
                ActivityEnvironmentSample.Sky.UNKNOWN, ActivityEnvironmentSample.StructureStatus.UNKNOWN,
                List.of(), ActivityEvent.Source.CLIENT, true);
    }
}
