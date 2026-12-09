package com.minesystem.activity;

import java.util.List;

/** Immutable data crossing the game/IO/request boundary. Times are epoch milliseconds. */
public record ActivitySnapshot(long startedAt, long endedAt, List<ActivityEvent> recent,
                               List<ActivityEvent> totals, boolean incomplete) {
    public ActivitySnapshot {
        recent = List.copyOf(recent);
        totals = List.copyOf(totals);
        if (startedAt < 0 || endedAt < 0 || (endedAt != 0 && endedAt < startedAt)
                || recent.size() > 256 || totals.size() > 64) throw new IllegalArgumentException("Invalid activity snapshot");
    }
    public static ActivitySnapshot empty(long now) { return new ActivitySnapshot(Math.max(0, now), 0, List.of(), List.of(), false); }
    public boolean hasEvents() { return !recent.isEmpty() || !totals.isEmpty(); }
}
