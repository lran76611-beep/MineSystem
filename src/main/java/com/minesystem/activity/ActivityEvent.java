package com.minesystem.activity;

import java.util.Objects;

/** A bounded observation, never a task completion or an inference of intent. */
public record ActivityEvent(Kind kind, String subject, long firstAt, long lastAt,
                            long amount, long occurrences, Source source) {
    public static final int MAX_SUBJECT = 192;
    public static final long MAX_COUNT = 1_000_000_000L;
    public enum Kind { BREAK, PICKUP, CRAFT, SMELT, KILL, HURT, DEATH, PLACE, OPEN, EXPLORE }
    public enum Source { SERVER, CLIENT }

    public ActivityEvent {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(source);
        Objects.requireNonNull(subject);
        if (subject.isBlank() || subject.length() > MAX_SUBJECT || subject.codePoints().anyMatch(Character::isISOControl)
                || subject.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF)
                || firstAt < 0 || lastAt < firstAt || amount < 0 || amount > MAX_COUNT
                || occurrences < 1 || occurrences > MAX_COUNT) throw new IllegalArgumentException("Invalid activity observation");
    }

    public ActivityEvent merge(ActivityEvent other) {
        if (kind != other.kind || source != other.source || !subject.equals(other.subject))
            throw new IllegalArgumentException("Different activity topics");
        return new ActivityEvent(kind, subject, Math.min(firstAt, other.firstAt), Math.max(lastAt, other.lastAt),
                Math.min(MAX_COUNT, amount + other.amount), Math.min(MAX_COUNT, occurrences + other.occurrences), source);
    }
}
