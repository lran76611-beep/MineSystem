package com.minesystem.activity;

import java.util.Objects;
import java.util.UUID;

/** One immutable, identity-deduplicated factual row. Gaps carry no caller-provided text. */
public record ActivityHistoryEntry(UUID session, long sequence, long recordedAt,
                                   ActivityEvent event, ActivityEnvironmentSample environment, Gap gap) {
    public enum Gap { INTERRUPTED, NETWORK, OVERFLOW, CLOCK, IO }

    public ActivityHistoryEntry {
        Objects.requireNonNull(session, "session");
        if (sequence < 1 || recordedAt < 0) throw new IllegalArgumentException("Invalid history identity/time");
        int payloads = (event == null ? 0 : 1) + (environment == null ? 0 : 1) + (gap == null ? 0 : 1);
        if (payloads != 1) throw new IllegalArgumentException("Exactly one history payload is required");
        if (event != null && event.lastAt() > recordedAt)
            throw new IllegalArgumentException("Event is newer than its history row");
        if (environment != null && environment.observedAt() > recordedAt)
            throw new IllegalArgumentException("Sample is newer than its history row");
    }

    public static ActivityHistoryEntry event(UUID session, long sequence, ActivityEvent event) {
        Objects.requireNonNull(event, "event");
        return new ActivityHistoryEntry(session, sequence, event.lastAt(), event, null, null);
    }

    public static ActivityHistoryEntry environment(UUID session, long sequence, ActivityEnvironmentSample sample) {
        Objects.requireNonNull(sample, "sample");
        return new ActivityHistoryEntry(session, sequence, sample.observedAt(), null, sample, null);
    }

    public static ActivityHistoryEntry gap(UUID session, long sequence, long recordedAt, Gap reason) {
        return new ActivityHistoryEntry(session, sequence, recordedAt, null, null, Objects.requireNonNull(reason, "reason"));
    }

    public boolean sameIdentity(ActivityHistoryEntry other) {
        return other != null && session.equals(other.session) && sequence == other.sequence;
    }

    String stablePayloadKey() {
        return recordedAt + "\u0000" + String.valueOf(event) + "\u0000" + String.valueOf(environment) + "\u0000" + gap;
    }
}
