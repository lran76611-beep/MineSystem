package com.minesystem.activity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Bounded, time-local aggregation for one role-bound companion segment. */
public final class ActivityAccumulator {
    private static final long WINDOW_MILLIS = 30L * 60_000L;
    private static final long BUCKET_MILLIS = 60_000L;
    private static final int MAX_RECENT = 256;
    private static final int MAX_TOPICS = 64;

    private record Topic(ActivityEvent.Kind kind, String subject, ActivityEvent.Source source) { }
    private record Bucket(Topic topic, long minute) { }

    private final long startedAt;
    private final Map<Topic, ActivityEvent> totals = new HashMap<>();
    private final Map<Bucket, ActivityEvent> recent = new HashMap<>();
    private long lastNow;
    private long endedAt;
    private boolean finished;
    private boolean incomplete;
    public ActivityAccumulator(long startedAt) {
        if (startedAt < 0) throw new IllegalArgumentException("startedAt must be non-negative");
        this.startedAt = startedAt;
        this.lastNow = startedAt;
    }

    public synchronized void add(ActivityEvent event, long now) {
        long effectiveNow = advance(now);
        if (finished || event == null) {
            incomplete = true;
            return;
        }
        if (now < 0 || event.firstAt() < startedAt || event.lastAt() > now || event.lastAt() > effectiveNow) {
            incomplete = true;
            return;
        }
        Topic topic = new Topic(event.kind(), event.subject(), event.source());
        ActivityEvent total = totals.get(topic);
        if (total == null && totals.size() >= MAX_TOPICS) {
            incomplete = true;
            return;
        }
        totals.put(topic, total == null ? event : merge(total, event));

        Bucket bucket = new Bucket(topic, Math.floorDiv(event.lastAt(), BUCKET_MILLIS));
        ActivityEvent bucketValue = recent.get(bucket);
        recent.put(bucket, bucketValue == null ? event : merge(bucketValue, event));
        expire(effectiveNow);
        enforceRecentLimit();
    }

    public synchronized void markIncomplete() {
        incomplete = true;
    }

    public synchronized ActivitySnapshot snapshot(long now) {
        long effectiveNow = advance(now);
        expire(effectiveNow);
        return new ActivitySnapshot(startedAt, 0, chronological(recent.values()),
                chronological(totals.values()), incomplete);
    }

    public synchronized ActivitySnapshot finish(long now) {
        long effectiveNow = advance(now);
        expire(effectiveNow);
        if (!finished) {
            endedAt = Math.max(startedAt, effectiveNow);
            finished = true;
        }
        return new ActivitySnapshot(startedAt, endedAt, chronological(recent.values()),
                chronological(totals.values()), incomplete);
    }

    private long advance(long now) {
        if (now < 0) {
            incomplete = true;
            return lastNow;
        }
        if (now < lastNow) incomplete = true;
        else lastNow = now;
        return lastNow;
    }

    private void expire(long now) {
        long cutoff = now > WINDOW_MILLIS ? now - WINDOW_MILLIS : 0;
        Iterator<Map.Entry<Bucket, ActivityEvent>> iterator = recent.entrySet().iterator();
        while (iterator.hasNext()) {
            ActivityEvent event = iterator.next().getValue();
            if (event.lastAt() < cutoff) {
                iterator.remove();
            } else if (event.firstAt() < cutoff) {
                // A merged minute bucket straddles the window edge; its in-window amount is unknowable.
                iterator.remove();
                incomplete = true;
            }
        }
    }

    private void enforceRecentLimit() {
        if (recent.size() <= MAX_RECENT) return;
        List<Map.Entry<Bucket, ActivityEvent>> entries = new ArrayList<>(recent.entrySet());
        entries.sort(Comparator.comparingLong((Map.Entry<Bucket, ActivityEvent> entry) -> entry.getValue().lastAt())
                .thenComparingLong(entry -> entry.getValue().firstAt()));
        int remove = recent.size() - MAX_RECENT;
        for (int i = 0; i < remove; i++) recent.remove(entries.get(i).getKey());
        incomplete = true;
    }

    private ActivityEvent merge(ActivityEvent left, ActivityEvent right) {
        if (left.amount() > ActivityEvent.MAX_COUNT - right.amount()
                || left.occurrences() > ActivityEvent.MAX_COUNT - right.occurrences()) incomplete = true;
        return left.merge(right);
    }

    private static List<ActivityEvent> chronological(Iterable<ActivityEvent> events) {
        List<ActivityEvent> result = new ArrayList<>();
        events.forEach(result::add);
        result.sort(Comparator.comparingLong(ActivityEvent::firstAt)
                .thenComparingLong(ActivityEvent::lastAt)
                .thenComparing(event -> event.kind().name())
                .thenComparing(ActivityEvent::subject)
                .thenComparing(event -> event.source().name()));
        return List.copyOf(result);
    }
}
