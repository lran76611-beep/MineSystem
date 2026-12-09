package com.minesystem.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Bounded immutable raw-only state. Cold summaries are deliberately never retained here. */
public record ActivityHistoryArchive(List<ActivityHistoryEntry> raw, boolean incomplete, long evictedThrough) {
    public static final int MAX_RAW_ROWS = 65_536;
    private static final Comparator<ActivityHistoryEntry> ORDER = Comparator
            .comparingLong(ActivityHistoryEntry::recordedAt)
            .thenComparing(e -> e.session().toString())
            .thenComparingLong(ActivityHistoryEntry::sequence);

    public ActivityHistoryArchive {
        Objects.requireNonNull(raw, "raw");
        if (evictedThrough < 0) throw new IllegalArgumentException("Negative eviction watermark");
        Map<Identity, ActivityHistoryEntry> unique = new HashMap<>();
        boolean conflict = false;
        for (ActivityHistoryEntry entry : raw) {
            Objects.requireNonNull(entry, "raw row");
            Identity id = new Identity(entry.session(), entry.sequence());
            ActivityHistoryEntry prior = unique.get(id);
            if (prior == null) {
                if (unique.size() >= MAX_RAW_ROWS) throw new IllegalArgumentException("Raw history exceeds row bound");
                unique.put(id, entry);
            }
            else if (!prior.equals(entry)) {
                conflict = true;
                if (entry.stablePayloadKey().compareTo(prior.stablePayloadKey()) < 0) unique.put(id, entry);
            }
        }
        if (unique.size() > MAX_RAW_ROWS) throw new IllegalArgumentException("Raw history exceeds row bound");
        ArrayList<ActivityHistoryEntry> ordered = new ArrayList<>(unique.values());
        ordered.sort(ORDER);
        raw = List.copyOf(ordered);
        incomplete |= conflict;
    }

    public static ActivityHistoryArchive empty() { return new ActivityHistoryArchive(List.of(), false, 0); }

    static Comparator<ActivityHistoryEntry> deterministicOrder() { return ORDER; }

    private record Identity(java.util.UUID session, long sequence) { }
}
