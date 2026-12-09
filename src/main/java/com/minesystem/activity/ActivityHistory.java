package com.minesystem.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Synchronized raw history plus bounded interval statistics; performs no IO or game calls. */
public final class ActivityHistory {
    public static final long MAX_PAIR_MILLIS = 15_000L;
    public static final double MAX_HORIZONTAL_PAIR = 128.0;
    public static final double MAX_3D_PAIR = 256.0;
    private static final Comparator<ActivityHistoryEntry> ORDER = ActivityHistoryArchive.deterministicOrder();

    private final Map<Identity, ActivityHistoryEntry> rows = new HashMap<>();
    private boolean incomplete;
    private long evictedThrough;

    public ActivityHistory(ActivityHistoryArchive initial) {
        Objects.requireNonNull(initial, "initial");
        for (ActivityHistoryEntry entry : initial.raw()) rows.put(new Identity(entry.session(), entry.sequence()), entry);
        incomplete = initial.incomplete();
        evictedThrough = initial.evictedThrough();
    }

    /** Duplicate (session, sequence) is idempotent; capacity rejects without dropping prior rows. */
    public synchronized boolean append(ActivityHistoryEntry entry) {
        Objects.requireNonNull(entry, "entry");
        Identity id = new Identity(entry.session(), entry.sequence());
        ActivityHistoryEntry old = rows.get(id);
        if (old != null) {
            if (!old.equals(entry)) incomplete = true;
            return old.equals(entry);
        }
        if (rows.size() >= ActivityHistoryArchive.MAX_RAW_ROWS) {
            incomplete = true;
            return false;
        }
        rows.put(id, entry);
        return true;
    }

    public synchronized void markIncomplete() { incomplete = true; }

    public synchronized ActivityHistoryArchive snapshot() {
        return new ActivityHistoryArchive(orderedRows(), incomplete, evictedThrough);
    }

    /** Loaded rows fill older holes; already-present live rows always win identity conflicts. */
    public synchronized void merge(ActivityHistoryArchive loaded) {
        Objects.requireNonNull(loaded, "loaded");
        ArrayList<ActivityHistoryEntry> additions = new ArrayList<>();
        for (ActivityHistoryEntry row : loaded.raw()) {
            Identity id = new Identity(row.session(), row.sequence());
            ActivityHistoryEntry existing = rows.get(id);
            if (existing != null) {
                if (!existing.equals(row)) incomplete = true;
            } else additions.add(row);
        }
        additions.sort(ORDER);
        for (ActivityHistoryEntry row : additions) {
            if (rows.size() >= ActivityHistoryArchive.MAX_RAW_ROWS) {
                incomplete = true;
                evictedThrough = Math.max(evictedThrough, row.recordedAt());
                continue;
            }
            rows.put(new Identity(row.session(), row.sequence()), row);
        }
        incomplete |= loaded.incomplete();
        evictedThrough = Math.max(evictedThrough, loaded.evictedThrough());
    }

    /**
     * Acknowledges an immutable IO submission. Only submitted identities absent from the
     * committed raw archive are removed; rows appended while IO ran remain untouched.
     */
    public synchronized void acknowledge(ActivityHistoryArchive submitted, ActivityHistoryArchive committed) {
        Objects.requireNonNull(submitted, "submitted");
        Objects.requireNonNull(committed, "committed");
        Set<Identity> submittedIds = new HashSet<>();
        for (ActivityHistoryEntry row : submitted.raw()) submittedIds.add(new Identity(row.session(), row.sequence()));
        Set<Identity> committedIds = new HashSet<>();
        for (ActivityHistoryEntry row : committed.raw()) committedIds.add(new Identity(row.session(), row.sequence()));
        rows.keySet().removeIf(id -> submittedIds.contains(id) && !committedIds.contains(id));
        incomplete |= submitted.incomplete() || committed.incomplete();
        evictedThrough = Math.max(evictedThrough, Math.max(submitted.evictedThrough(), committed.evictedThrough()));
    }

    /** Returns statistics for [fromInclusive,toExclusive), never interpolating a sample boundary. */
    public synchronized ActivityIntervalSummary query(long fromInclusive, long toExclusive) {
        if (fromInclusive < 0 || toExclusive < fromInclusive) throw new IllegalArgumentException("Invalid query interval");
        ActivityIntervalSummary.Builder out = new ActivityIntervalSummary.Builder(fromInclusive, toExclusive);
        out.incomplete = incomplete || evictedThrough > 0;
        ActivityHistoryEntry priorEnvironment = null;
        for (ActivityHistoryEntry row : orderedRows()) {
            if (row.gap() != null) {
                if (row.recordedAt() >= fromInclusive && row.recordedAt() < toExclusive) out.incomplete = true;
                priorEnvironment = null;
                continue;
            }
            if (row.event() != null) {
                ActivityEvent event = row.event();
                boolean overlaps = event.firstAt() == event.lastAt()
                        ? event.firstAt() >= fromInclusive && event.firstAt() < toExclusive
                        : event.lastAt() >= fromInclusive && event.firstAt() < toExclusive;
                if (overlaps) out.addEvent(event);
                continue;
            }
            ActivityEnvironmentSample sample = row.environment();
            if (sample.observedAt() >= fromInclusive && sample.observedAt() < toExclusive) out.addSample(sample);
            if (priorEnvironment != null) measurePair(out, priorEnvironment, row, fromInclusive, toExclusive);
            priorEnvironment = sample.discontinuity() ? null : row;
        }
        return out.build();
    }

    private ArrayList<ActivityHistoryEntry> orderedRows() {
        ArrayList<ActivityHistoryEntry> ordered = new ArrayList<>(rows.values());
        ordered.sort(ORDER);
        return ordered;
    }

    private static void measurePair(ActivityIntervalSummary.Builder out, ActivityHistoryEntry firstRow,
                                    ActivityHistoryEntry secondRow, long from, long to) {
        ActivityEnvironmentSample a = firstRow.environment();
        ActivityEnvironmentSample b = secondRow.environment();
        if (a.discontinuity() || b.discontinuity() || !firstRow.session().equals(secondRow.session())
                || a.source() != b.source() || !a.dimension().equals(b.dimension())) {
            if (inside(a.observedAt(), from, to) || inside(b.observedAt(), from, to)) {
                out.incomplete = true;
                out.boundaryUncertain = true;
            }
            return;
        }
        long elapsed = b.observedAt() - a.observedAt();
        double dx = b.x() - a.x(), dy = b.y() - a.y(), dz = b.z() - a.z();
        double horizontal = Math.hypot(dx, dz);
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        boolean accepted = elapsed > 0 && elapsed <= MAX_PAIR_MILLIS
                && horizontal <= MAX_HORIZONTAL_PAIR && distance <= MAX_3D_PAIR;
        if (!accepted) {
            if (inside(a.observedAt(), from, to) || inside(b.observedAt(), from, to)) {
                out.incomplete = true;
                out.boundaryUncertain = true;
            }
            return;
        }
        boolean firstInside = inside(a.observedAt(), from, to);
        boolean secondInside = inside(b.observedAt(), from, to);
        if (!firstInside || !secondInside) {
            if (firstInside || secondInside) out.boundaryUncertain = true;
            return;
        }
        out.addMovement(dx, dy, dz, elapsed);
        out.addTransition("dimension", a.dimension(), b.dimension());
        out.addTransition("biome", a.biome(), b.biome());
        out.addTransition("footBlock", a.footBlock(), b.footBlock());
        out.addTransition("sky", a.sky().name(), b.sky().name());
        out.addTransition("structureCoverage", a.structureStatus().name(), b.structureStatus().name());
        if (a.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN
                && b.structureStatus() != ActivityEnvironmentSample.StructureStatus.UNKNOWN) {
            out.addTransition("registeredStructures", structureValue(out, a), structureValue(out, b));
    }

    }
    private static boolean inside(long time, long from, long to) { return time >= from && time < to; }
    private static String structureValue(ActivityIntervalSummary.Builder out, ActivityEnvironmentSample sample) {
        String value = sample.structureStatus().name() + ":" + String.join(",", sample.structures());
        if (value.length() <= 768) return value;
        out.incomplete = true;
        out.truncated = true;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("set-sha256:");
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private record Identity(UUID session, long sequence) { }
}
