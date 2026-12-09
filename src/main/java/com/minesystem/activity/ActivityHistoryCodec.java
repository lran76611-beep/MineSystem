package com.minesystem.activity;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Strict, versioned binary serialization for v2 only; no JSON/Gson compatibility or migration. */
public final class ActivityHistoryCodec {
    public static final int MAX_ARCHIVE_BYTES = 64 * 1024 * 1024;
    public static final int MAX_SUMMARY_BYTES = 512 * 1024;
    public static final int MAX_COMPRESSED_SUMMARY_BYTES = 256 * 1024;
    private static final int ARCHIVE_MAGIC = 0x41485232; // AHR2
    private static final int SUMMARY_MAGIC = 0x41485332; // AHS2
    private static final int VERSION = 2;

    private ActivityHistoryCodec() { }

    public static byte[] encodeArchive(ActivityHistoryArchive archive) {
        Objects.requireNonNull(archive, "archive");
        return encode(MAX_ARCHIVE_BYTES, out -> {
            out.writeInt(ARCHIVE_MAGIC); out.writeInt(VERSION);
            out.writeBoolean(archive.incomplete()); out.writeLong(archive.evictedThrough());
            out.writeInt(archive.raw().size());
            for (ActivityHistoryEntry entry : archive.raw()) writeEntry(out, entry);
        });
    }

    public static ActivityHistoryArchive decodeArchive(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > MAX_ARCHIVE_BYTES) throw new IllegalArgumentException("Archive exceeds byte bound");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != ARCHIVE_MAGIC || in.readInt() != VERSION) throw new IllegalArgumentException("Unknown activity archive version");
            boolean incomplete = in.readBoolean(); long evictedThrough = nonnegative(in.readLong());
            int size = bounded(in.readInt(), ActivityHistoryArchive.MAX_RAW_ROWS);
            List<ActivityHistoryEntry> rows = new ArrayList<>(size);
            Set<String> ids = new HashSet<>(Math.min(size * 2, 1_000_000));
            for (int i = 0; i < size; i++) {
                ActivityHistoryEntry entry = readEntry(in);
                if (!ids.add(entry.session() + ":" + entry.sequence())) throw new IllegalArgumentException("Duplicate row identity");
                rows.add(entry);
            }
            requireEnd(in);
            ActivityHistoryArchive result = new ActivityHistoryArchive(rows, incomplete, evictedThrough);
            if (result.raw().size() != size) throw new IllegalArgumentException("Duplicate rows");
            return result;
        } catch (IOException malformed) { throw invalid("Malformed archive", malformed); }
    }

    public static byte[] encodeSummary(ActivityIntervalSummary summary) {
        Objects.requireNonNull(summary, "summary");
        return encode(MAX_SUMMARY_BYTES, out -> {
            out.writeInt(SUMMARY_MAGIC); out.writeInt(VERSION);
            out.writeLong(summary.fromInclusive()); out.writeLong(summary.toExclusive());
            out.writeInt(summary.eventCounts().size());
            for (Map.Entry<ActivityIntervalSummary.EventKey, ActivityIntervalSummary.Counts> item : summary.eventCounts().entrySet()) {
                out.writeByte(item.getKey().kind().ordinal()); writeString(out, item.getKey().subject(), ActivityEvent.MAX_SUBJECT);
                out.writeByte(item.getKey().source().ordinal());
                out.writeLong(item.getValue().amount()); out.writeLong(item.getValue().occurrences());
            }
            out.writeInt(summary.transitions().size());
            for (Map.Entry<ActivityIntervalSummary.TransitionKey, Long> item : summary.transitions().entrySet()) {
                writeString(out, item.getKey().field(), 64); writeString(out, item.getKey().from(), 768);
                writeString(out, item.getKey().to(), 768); out.writeLong(item.getValue());
            }
            out.writeLong(summary.samples()); out.writeLong(summary.structureKnown()); out.writeLong(summary.structurePartial());
            out.writeLong(summary.structureUnknown()); out.writeLong(summary.skyUnknown());
            out.writeLong(summary.movementPairs()); out.writeDouble(summary.horizontalDistance()); out.writeDouble(summary.distance3d());
            out.writeLong(summary.observedMillis()); out.writeDouble(summary.netX()); out.writeDouble(summary.netY()); out.writeDouble(summary.netZ());
            out.writeDouble(summary.ascent()); out.writeDouble(summary.descent());
            out.writeBoolean(summary.incomplete()); out.writeBoolean(summary.boundaryUncertain()); out.writeBoolean(summary.truncated());
        });
    }

    public static ActivityIntervalSummary decodeSummary(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length > MAX_SUMMARY_BYTES) throw new IllegalArgumentException("Summary exceeds byte bound");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != SUMMARY_MAGIC || in.readInt() != VERSION) throw new IllegalArgumentException("Unknown cold summary version");
            long from = nonnegative(in.readLong()), to = nonnegative(in.readLong());
            if (to < from) throw new IllegalArgumentException("Invalid summary interval");
            int eventSize = bounded(in.readInt(), ActivityIntervalSummary.MAX_EVENT_TYPES);
            java.util.TreeMap<ActivityIntervalSummary.EventKey, ActivityIntervalSummary.Counts> events = new java.util.TreeMap<>();
            for (int i = 0; i < eventSize; i++) {
                ActivityEvent.Kind kind = enumAt(ActivityEvent.Kind.values(), in.readUnsignedByte());
                String subject = readString(in, ActivityEvent.MAX_SUBJECT);
                ActivityEvent.Source source = enumAt(ActivityEvent.Source.values(), in.readUnsignedByte());
                ActivityIntervalSummary.EventKey key = new ActivityIntervalSummary.EventKey(kind, subject, source);
                if (events.put(key, new ActivityIntervalSummary.Counts(nonnegative(in.readLong()), nonnegative(in.readLong()))) != null)
                    throw new IllegalArgumentException("Duplicate event key");
            }
            int transitionSize = bounded(in.readInt(), ActivityIntervalSummary.MAX_TRANSITIONS);
            java.util.TreeMap<ActivityIntervalSummary.TransitionKey, Long> transitions = new java.util.TreeMap<>();
            for (int i = 0; i < transitionSize; i++) {
                ActivityIntervalSummary.TransitionKey key = new ActivityIntervalSummary.TransitionKey(
                        readString(in, 64), readString(in, 768), readString(in, 768));
                if (transitions.put(key, nonnegative(in.readLong())) != null) throw new IllegalArgumentException("Duplicate transition");
            }
            long samples = nonnegative(in.readLong()), known = nonnegative(in.readLong()), partial = nonnegative(in.readLong());
            long unknown = nonnegative(in.readLong()), skyUnknown = nonnegative(in.readLong());
            long pairs = nonnegative(in.readLong()); double horizontal = finite(in.readDouble()), distance3d = finite(in.readDouble());
            long observed = nonnegative(in.readLong()); double netX = finite(in.readDouble()), netY = finite(in.readDouble()), netZ = finite(in.readDouble());
            double ascent = finite(in.readDouble()), descent = finite(in.readDouble());
            boolean incomplete = in.readBoolean(), boundary = in.readBoolean(), truncated = in.readBoolean();
            requireEnd(in);
            return new ActivityIntervalSummary(from, to, events, transitions, samples, known, partial, unknown,
                    skyUnknown, pairs, horizontal, distance3d, observed, netX, netY, netZ, ascent, descent,
                    incomplete, boundary, truncated);
        } catch (IOException malformed) { throw invalid("Malformed cold summary", malformed); }
    }

    public static byte[] gzipSummary(ActivityIntervalSummary summary) {
        byte[] plain = encodeSummary(summary);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) { gzip.write(plain); }
            byte[] result = bytes.toByteArray();
            if (result.length > MAX_COMPRESSED_SUMMARY_BYTES) throw new IllegalArgumentException("Compressed summary exceeds bound");
            return result;
        } catch (IOException impossible) { throw new IllegalStateException("In-memory gzip failed", impossible); }
    }

    public static ActivityIntervalSummary gunzipSummary(byte[] compressed) {
        Objects.requireNonNull(compressed, "compressed");
        if (compressed.length > MAX_COMPRESSED_SUMMARY_BYTES) throw new IllegalArgumentException("Compressed summary exceeds bound");
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream plain = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = gzip.read(buffer)) != -1) {
                if (plain.size() + count > MAX_SUMMARY_BYTES) throw new IllegalArgumentException("Gzip expansion exceeds bound");
                plain.write(buffer, 0, count);
            }
            return decodeSummary(plain.toByteArray());
        } catch (IOException malformed) { throw invalid("Malformed gzip summary", malformed); }
    }

    private static void writeEntry(DataOutputStream out, ActivityHistoryEntry entry) throws IOException {
        out.writeLong(entry.session().getMostSignificantBits()); out.writeLong(entry.session().getLeastSignificantBits());
        out.writeLong(entry.sequence()); out.writeLong(entry.recordedAt());
        if (entry.event() != null) {
            out.writeByte(1); ActivityEvent e = entry.event(); out.writeByte(e.kind().ordinal());
            writeString(out, e.subject(), ActivityEvent.MAX_SUBJECT); out.writeLong(e.firstAt()); out.writeLong(e.lastAt());
            out.writeLong(e.amount()); out.writeLong(e.occurrences()); out.writeByte(e.source().ordinal());
        } else if (entry.environment() != null) {
            out.writeByte(2); ActivityEnvironmentSample s = entry.environment(); out.writeLong(s.observedAt());
            writeString(out, s.dimension(), ActivityEnvironmentSample.MAX_ID); writeString(out, s.biome(), ActivityEnvironmentSample.MAX_ID);
            out.writeDouble(s.x()); out.writeDouble(s.y()); out.writeDouble(s.z()); writeString(out, s.footBlock(), ActivityEnvironmentSample.MAX_ID);
            out.writeByte(s.sky().ordinal()); out.writeByte(s.structureStatus().ordinal()); out.writeByte(s.structures().size());
            for (String structure : s.structures()) writeString(out, structure, ActivityEnvironmentSample.MAX_ID);
            out.writeByte(s.source().ordinal()); out.writeBoolean(s.discontinuity());
        } else {
            out.writeByte(3); out.writeByte(entry.gap().ordinal());
        }
    }

    private static ActivityHistoryEntry readEntry(DataInputStream in) throws IOException {
        UUID session = new UUID(in.readLong(), in.readLong()); long sequence = in.readLong(), recordedAt = in.readLong();
        int type = in.readUnsignedByte();
        return switch (type) {
            case 1 -> {
                ActivityEvent.Kind kind = enumAt(ActivityEvent.Kind.values(), in.readUnsignedByte()); String subject = readString(in, ActivityEvent.MAX_SUBJECT);
                long first = nonnegative(in.readLong()), last = nonnegative(in.readLong()), amount = nonnegative(in.readLong()), occurrences = nonnegative(in.readLong());
                ActivityEvent.Source source = enumAt(ActivityEvent.Source.values(), in.readUnsignedByte());
                yield new ActivityHistoryEntry(session, sequence, recordedAt, new ActivityEvent(kind, subject, first, last, amount, occurrences, source), null, null);
            }
            case 2 -> {
                long observed = nonnegative(in.readLong()); String dimension = readString(in, ActivityEnvironmentSample.MAX_ID);
                String biome = readString(in, ActivityEnvironmentSample.MAX_ID); double x = finite(in.readDouble()), y = finite(in.readDouble()), z = finite(in.readDouble());
                String foot = readString(in, ActivityEnvironmentSample.MAX_ID);
                ActivityEnvironmentSample.Sky sky = enumAt(ActivityEnvironmentSample.Sky.values(), in.readUnsignedByte());
                ActivityEnvironmentSample.StructureStatus status = enumAt(ActivityEnvironmentSample.StructureStatus.values(), in.readUnsignedByte());
                int count = bounded(in.readUnsignedByte(), ActivityEnvironmentSample.MAX_STRUCTURES); List<String> structures = new ArrayList<>(count);
                for (int i = 0; i < count; i++) structures.add(readString(in, ActivityEnvironmentSample.MAX_ID));
                ActivityEvent.Source source = enumAt(ActivityEvent.Source.values(), in.readUnsignedByte()); boolean discontinuity = in.readBoolean();
                yield new ActivityHistoryEntry(session, sequence, recordedAt, null,
                        new ActivityEnvironmentSample(observed, dimension, biome, x, y, z, foot, sky, status, structures, source, discontinuity), null);
            }
            case 3 -> new ActivityHistoryEntry(session, sequence, recordedAt, null, null,
                    enumAt(ActivityHistoryEntry.Gap.values(), in.readUnsignedByte()));
            default -> throw new IllegalArgumentException("Unknown history payload tag");
        };
    }

    private static byte[] encode(int maximum, IoWriter writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) { writer.write(out); }
            if (bytes.size() > maximum) throw new IllegalArgumentException("Encoded activity data exceeds bound");
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new IllegalStateException("In-memory encoding failed", impossible); }
    }

    private static void writeString(DataOutputStream out, String value, int maxChars) throws IOException {
        Objects.requireNonNull(value, "string");
        if (value.length() > maxChars) throw new IllegalArgumentException("String exceeds bound");
        validateUnicode(value);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxChars * 4) throw new IllegalArgumentException("UTF-8 string exceeds bound");
        out.writeInt(bytes.length); out.write(bytes);
    }

    private static String readString(DataInputStream in, int maxChars) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxChars * 4) throw new IllegalArgumentException("String byte length exceeds bound");
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw new IOException("Truncated string");
        try {
            String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if (value.length() > maxChars) throw new IllegalArgumentException("String character length exceeds bound");
            validateUnicode(value); return value;
        } catch (CharacterCodingException invalid) { throw new IllegalArgumentException("Invalid UTF-8", invalid); }
    }

    private static void validateUnicode(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++i))) throw new IllegalArgumentException("Unpaired Unicode surrogate");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Unpaired Unicode surrogate");
        }
    }

    private static long nonnegative(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative value");
        return value;
    }
    private static int bounded(int value, int max) { if (value < 0 || value > max) throw new IllegalArgumentException("Count exceeds bound"); return value; }
    private static double finite(double value) { if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite number"); return value; }
    private static <T> T enumAt(T[] values, int ordinal) { if (ordinal < 0 || ordinal >= values.length) throw new IllegalArgumentException("Unknown enum ordinal"); return values[ordinal]; }
    private static void requireEnd(DataInputStream in) throws IOException { if (in.read() != -1) throw new IllegalArgumentException("Trailing serialized data"); }
    private static IllegalArgumentException invalid(String message, Exception cause) { return new IllegalArgumentException(message, cause); }
    @FunctionalInterface private interface IoWriter { void write(DataOutputStream out) throws IOException; }
}
