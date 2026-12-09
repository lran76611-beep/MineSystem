package com.minesystem.activity;

import java.util.Collections;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Immutable interval statistics. Event keys preserve kind/subject/source; all counts saturate at
 * ActivityEvent.MAX_COUNT and are then lower bounds. Movement is a sum of accepted observed pairs,
 * never a route: no coordinates or per-sample endpoints survive aggregation.
 */
public final class ActivityIntervalSummary {
    public static final int MAX_EVENT_TYPES = 512;
    public static final int MAX_TRANSITIONS = 256;

    public record EventKey(ActivityEvent.Kind kind, String subject, ActivityEvent.Source source)
            implements Comparable<EventKey> {
        public EventKey {
            Objects.requireNonNull(kind); Objects.requireNonNull(subject); Objects.requireNonNull(source);
            if (subject.isBlank() || subject.length() > ActivityEvent.MAX_SUBJECT
                    || subject.codePoints().anyMatch(Character::isISOControl)
                    || subject.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF))
                throw new IllegalArgumentException("Invalid summary event subject");
        }
        @Override public int compareTo(EventKey other) {
            int c = kind.name().compareTo(other.kind.name());
            if (c == 0) c = subject.compareTo(other.subject);
            if (c == 0) c = source.name().compareTo(other.source.name());
            return c;
        }
    }

    public record Counts(long amount, long occurrences) {
        public Counts {
            if (amount < 0 || amount > ActivityEvent.MAX_COUNT || occurrences < 0 || occurrences > ActivityEvent.MAX_COUNT)
                throw new IllegalArgumentException("Invalid interval count");
        }
    }

    public record TransitionKey(String field, String from, String to) implements Comparable<TransitionKey> {
        public TransitionKey {
            Objects.requireNonNull(field); Objects.requireNonNull(from); Objects.requireNonNull(to);
            if (field.isEmpty() || field.length() > 64 || from.length() > 768 || to.length() > 768
                    || field.codePoints().anyMatch(Character::isISOControl)
                    || from.codePoints().anyMatch(c -> c < 0x20 || c >= 0xD800 && c <= 0xDFFF)
                    || to.codePoints().anyMatch(c -> c < 0x20 || c >= 0xD800 && c <= 0xDFFF))
                throw new IllegalArgumentException("Invalid environment transition");
        }
        @Override public int compareTo(TransitionKey other) {
            int c = field.compareTo(other.field);
            if (c == 0) c = from.compareTo(other.from);
            if (c == 0) c = to.compareTo(other.to);
            return c;
        }
    }

    private final long fromInclusive;
    private final long toExclusive;
    private final NavigableMap<EventKey, Counts> eventCounts;
    private final NavigableMap<TransitionKey, Long> transitions;
    private final long samples;
    private final long structureKnown;
    private final long structurePartial;
    private final long structureUnknown;
    private final long skyUnknown;
    private final long movementPairs;
    private final double horizontalDistance;
    private final double distance3d;
    private final long observedMillis;
    private final double netX;
    private final double netY;
    private final double netZ;
    private final double ascent;
    private final double descent;
    private final boolean incomplete;
    private final boolean boundaryUncertain;
    private final boolean truncated;

    ActivityIntervalSummary(long fromInclusive, long toExclusive, Map<EventKey, Counts> eventCounts,
                            Map<TransitionKey, Long> transitions, long samples, long structureKnown,
                            long structurePartial, long structureUnknown, long skyUnknown, long movementPairs,
                            double horizontalDistance, double distance3d, long observedMillis,
                            double netX, double netY, double netZ, double ascent, double descent,
                            boolean incomplete, boolean boundaryUncertain, boolean truncated) {
        if (fromInclusive < 0 || toExclusive < fromInclusive) throw new IllegalArgumentException("Invalid interval");
        if (eventCounts.size() > MAX_EVENT_TYPES || transitions.size() > MAX_TRANSITIONS)
            throw new IllegalArgumentException("Summary cardinality exceeds bound");
        if (samples < 0 || structureKnown < 0 || structurePartial < 0 || structureUnknown < 0 || skyUnknown < 0
                || movementPairs < 0 || observedMillis < 0 || samples > ActivityEvent.MAX_COUNT
                || structureKnown > ActivityEvent.MAX_COUNT || structurePartial > ActivityEvent.MAX_COUNT
                || structureUnknown > ActivityEvent.MAX_COUNT || skyUnknown > ActivityEvent.MAX_COUNT
                || movementPairs > ActivityEvent.MAX_COUNT || observedMillis > ActivityEvent.MAX_COUNT)
            throw new IllegalArgumentException("Invalid summary counter");
        if (!Double.isFinite(horizontalDistance) || !Double.isFinite(distance3d) || !Double.isFinite(netX)
                || !Double.isFinite(netY) || !Double.isFinite(netZ) || !Double.isFinite(ascent) || !Double.isFinite(descent)
                || horizontalDistance < 0 || distance3d < 0 || ascent < 0 || descent < 0)
            throw new IllegalArgumentException("Invalid movement statistic");
        TreeMap<EventKey, Counts> eventCopy = new TreeMap<>();
        eventCounts.forEach((key, value) -> eventCopy.put(Objects.requireNonNull(key), Objects.requireNonNull(value)));
        TreeMap<TransitionKey, Long> transitionCopy = new TreeMap<>();
        transitions.forEach((key, value) -> {
            if (value == null || value < 0 || value > ActivityEvent.MAX_COUNT) throw new IllegalArgumentException("Invalid transition count");
            transitionCopy.put(Objects.requireNonNull(key), value);
        });
        this.fromInclusive = fromInclusive;
        this.toExclusive = toExclusive;
        this.eventCounts = Collections.unmodifiableNavigableMap(eventCopy);
        this.transitions = Collections.unmodifiableNavigableMap(transitionCopy);
        this.samples = samples;
        this.structureKnown = structureKnown;
        this.structurePartial = structurePartial;
        this.structureUnknown = structureUnknown;
        this.skyUnknown = skyUnknown;
        this.movementPairs = movementPairs;
        this.horizontalDistance = horizontalDistance;
        this.distance3d = distance3d;
        this.observedMillis = observedMillis;
        this.netX = netX; this.netY = netY; this.netZ = netZ;
        this.ascent = ascent; this.descent = descent;
        this.incomplete = incomplete;
        this.boundaryUncertain = boundaryUncertain;
        this.truncated = truncated;
    }

    public long fromInclusive() { return fromInclusive; }
    public long toExclusive() { return toExclusive; }
    public NavigableMap<EventKey, Counts> eventCounts() { return eventCounts; }
    public NavigableMap<TransitionKey, Long> transitions() { return transitions; }
    public long samples() { return samples; }
    public long structureKnown() { return structureKnown; }
    public long structurePartial() { return structurePartial; }
    public long structureUnknown() { return structureUnknown; }
    public long skyUnknown() { return skyUnknown; }
    public long movementPairs() { return movementPairs; }
    public double horizontalDistance() { return horizontalDistance; }
    public double distance3d() { return distance3d; }
    public long observedMillis() { return observedMillis; }
    public double netX() { return netX; }
    public double netY() { return netY; }
    public double netZ() { return netZ; }
    public double ascent() { return ascent; }
    public double descent() { return descent; }
    public boolean incomplete() { return incomplete; }
    public boolean boundaryUncertain() { return boundaryUncertain; }
    public boolean truncated() { return truncated; }

    /** Disjoint intervals combine without subtracting saturated counts. A temporal hole is incomplete. */
    public ActivityIntervalSummary merge(ActivityIntervalSummary other) {
        Objects.requireNonNull(other, "other");
        if (fromInclusive == other.fromInclusive && toExclusive == other.toExclusive)
            throw new IllegalArgumentException("Intervals overlap");
        if (toExclusive > other.fromInclusive && other.toExclusive > fromInclusive)
            throw new IllegalArgumentException("Intervals overlap");
        ActivityIntervalSummary first = toExclusive <= other.fromInclusive ? this : other;
        ActivityIntervalSummary second = first == this ? other : this;
        Builder b = new Builder(first.fromInclusive, second.toExclusive);
        b.mergeStatistics(this); b.mergeStatistics(other);
        if (first.toExclusive < second.fromInclusive) { b.incomplete = true; b.boundaryUncertain = true; }
        return b.build();
    }

    /** Combines separately committed contributions to the same logical cold bucket. */
    ActivityIntervalSummary combineSameBucket(ActivityIntervalSummary other) {
        Objects.requireNonNull(other, "other");
        if (fromInclusive != other.fromInclusive || toExclusive != other.toExclusive)
            throw new IllegalArgumentException("Cold bucket mismatch");
        Builder b = new Builder(fromInclusive, toExclusive);
        b.mergeStatistics(this); b.mergeStatistics(other);
        if (samples > 0 && other.samples > 0) { b.incomplete = true; b.boundaryUncertain = true; }
        return b.build();
    }

    static final class Builder {
        final long from, to;
        final TreeMap<EventKey, Counts> events = new TreeMap<>();
        final TreeMap<TransitionKey, Long> transitions = new TreeMap<>();
        long samples, structureKnown, structurePartial, structureUnknown, skyUnknown, movementPairs, observedMillis;
        double horizontalDistance, distance3d, netX, netY, netZ, ascent, descent;
        boolean incomplete, boundaryUncertain, truncated;

        Builder(long from, long to) {
            if (from < 0 || to < from) throw new IllegalArgumentException("Invalid interval");
            this.from = from; this.to = to;
        }

        void addEvent(ActivityEvent event) {
            EventKey key = new EventKey(event.kind(), event.subject(), event.source());
            Counts old = events.get(key);
            if (old == null && events.size() >= MAX_EVENT_TYPES) { incomplete = true; truncated = true; return; }
            long amount = sat(old == null ? 0 : old.amount(), event.amount());
            long occurrences = sat(old == null ? 0 : old.occurrences(), event.occurrences());
            if (amount == ActivityEvent.MAX_COUNT && (old == null || old.amount() != amount) && event.amount() > 0
                    || occurrences == ActivityEvent.MAX_COUNT && (old == null || old.occurrences() != occurrences) && event.occurrences() > 0)
                incomplete = true;
            events.put(key, new Counts(amount, occurrences));
            if (event.firstAt() != event.lastAt() && (event.firstAt() < from || event.lastAt() >= to)) boundaryUncertain = true;
        }

        void addSample(ActivityEnvironmentSample sample) {
            samples = sat(samples, 1);
            switch (sample.structureStatus()) {
                case KNOWN -> structureKnown = sat(structureKnown, 1);
                case PARTIAL -> structurePartial = sat(structurePartial, 1);
                case UNKNOWN -> structureUnknown = sat(structureUnknown, 1);
            }
            if (sample.sky() == ActivityEnvironmentSample.Sky.UNKNOWN) skyUnknown = sat(skyUnknown, 1);
            if (samples == ActivityEvent.MAX_COUNT || structureKnown == ActivityEvent.MAX_COUNT
                    || structurePartial == ActivityEvent.MAX_COUNT || structureUnknown == ActivityEvent.MAX_COUNT
                    || skyUnknown == ActivityEvent.MAX_COUNT) incomplete = true;
        }

        void addTransition(String field, String fromValue, String toValue) {
            if (fromValue.equals(toValue)) return;
            TransitionKey key = new TransitionKey(field, fromValue, toValue);
            Long old = transitions.get(key);
            if (old == null && transitions.size() >= MAX_TRANSITIONS) { incomplete = true; truncated = true; return; }
            transitions.put(key, sat(old == null ? 0 : old, 1));
        }

        void addMovement(double dx, double dy, double dz, long millis) {
            horizontalDistance += Math.hypot(dx, dz);
            distance3d += Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!Double.isFinite(horizontalDistance) || !Double.isFinite(distance3d)) {
                horizontalDistance = Math.min(horizontalDistance, Double.MAX_VALUE);
                distance3d = Math.min(distance3d, Double.MAX_VALUE);
                incomplete = true;
            }
            netX += dx; netY += dy; netZ += dz;
            if (dy > 0) ascent += dy; else descent += -dy;
            movementPairs = sat(movementPairs, 1);
            observedMillis = sat(observedMillis, millis);
            if (observedMillis == ActivityEvent.MAX_COUNT) incomplete = true;
        }

        void mergeStatistics(ActivityIntervalSummary summary) {
            summary.eventCounts.forEach((key, value) -> {
                Counts old = events.get(key);
                if (old == null && events.size() >= MAX_EVENT_TYPES) { incomplete = true; truncated = true; return; }
                long amount = sat(old == null ? 0 : old.amount(), value.amount());
                long occurrences = sat(old == null ? 0 : old.occurrences(), value.occurrences());
                if (amount == ActivityEvent.MAX_COUNT || occurrences == ActivityEvent.MAX_COUNT) incomplete = true;
                events.put(key, new Counts(amount, occurrences));
            });
            summary.transitions.forEach((key, value) -> {
                Long old = transitions.get(key);
                if (old == null && transitions.size() >= MAX_TRANSITIONS) { incomplete = true; truncated = true; return; }
                transitions.put(key, sat(old == null ? 0 : old, value));
            });
            samples = sat(samples, summary.samples);
            structureKnown = sat(structureKnown, summary.structureKnown);
            structurePartial = sat(structurePartial, summary.structurePartial);
            structureUnknown = sat(structureUnknown, summary.structureUnknown);
            skyUnknown = sat(skyUnknown, summary.skyUnknown);
            movementPairs = sat(movementPairs, summary.movementPairs);
            observedMillis = sat(observedMillis, summary.observedMillis);
            if (samples == ActivityEvent.MAX_COUNT || structureKnown == ActivityEvent.MAX_COUNT
                    || structurePartial == ActivityEvent.MAX_COUNT || structureUnknown == ActivityEvent.MAX_COUNT
                    || skyUnknown == ActivityEvent.MAX_COUNT || movementPairs == ActivityEvent.MAX_COUNT)
                incomplete = true;
            horizontalDistance += summary.horizontalDistance;
            distance3d += summary.distance3d;
            netX += summary.netX; netY += summary.netY; netZ += summary.netZ;
            ascent += summary.ascent; descent += summary.descent;
            incomplete |= summary.incomplete; boundaryUncertain |= summary.boundaryUncertain; truncated |= summary.truncated;
            if (observedMillis == ActivityEvent.MAX_COUNT || !Double.isFinite(horizontalDistance) || !Double.isFinite(distance3d)) incomplete = true;
        }

        ActivityIntervalSummary build() {
            return new ActivityIntervalSummary(from, to, events, transitions, samples, structureKnown,
                    structurePartial, structureUnknown, skyUnknown, movementPairs, horizontalDistance,
                    distance3d, observedMillis, netX, netY, netZ, ascent, descent,
                    incomplete, boundaryUncertain, truncated);
        }
    }

    static long sat(long a, long b) {
        return a >= ActivityEvent.MAX_COUNT - Math.min(ActivityEvent.MAX_COUNT, b)
                ? ActivityEvent.MAX_COUNT : a + b;
    }
}
