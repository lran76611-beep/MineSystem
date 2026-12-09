package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * One tool receipt in the shared shape (docs/PROPOSAL_TOOL_RECEIPTS.md):
 * a head line, the rows, at most {@link #MAX_NOTES} notes, and an optional next-step line.
 *
 * <p>Usage instructions belong in the tool's description, not here; notes are only for results that
 * are incomplete or degraded, and say what that affects. Duplicate notes collapse to one.
 */
public final class Receipt {
    public static final int MAX_NOTES = 2;
    public static final int MAX_LINE_CODE_POINTS = 240;

    private final String head;
    private final List<String> rows = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private final List<String> tail = new ArrayList<>();
    private String next = "";

    private Receipt(String head) {
        this.head = head == null ? "" : head.trim();
    }

    public static Receipt of(String head) {
        return new Receipt(head);
    }

    /** One result row, bounded to one line. */
    public Receipt row(String line) {
        if (line != null && !line.isBlank()) rows.add(bound(line));
        return this;
    }

    /** Lines kept as they are (detail evidence the caller asked for). */
    public Receipt raw(String line) {
        if (line != null && !line.isBlank()) rows.add(line);
        return this;
    }

    /** A note about incomplete or degraded data. Duplicates and anything past the cap are dropped. */
    public Receipt note(String line) {
        if (line == null || line.isBlank()) return this;
        String bounded = bound(line);
        if (!notes.contains(bounded) && notes.size() < MAX_NOTES) notes.add(bounded);
        return this;
    }

    /** A closing line after the notes, e.g. other ways to get an item. */
    public Receipt after(String line) {
        if (line != null && !line.isBlank()) tail.add(bound(line));
        return this;
    }

    /** The one line that tells how to continue (next page, required follow-up), or nothing. */
    public Receipt next(String line) {
        next = line == null ? "" : line.trim();
        return this;
    }

    public String build() {
        StringBuilder out = new StringBuilder(head);
        for (String row : rows) out.append('\n').append(row);
        for (String line : tail) out.append('\n').append(line);
        for (String note : notes) out.append('\n').append(note);
        if (!next.isEmpty()) out.append('\n').append(next);
        return out.toString().trim();
    }

    static String bound(String text) {
        String single = text.replace('\r', ' ').replace('\n', ' ').trim();
        int points = single.codePointCount(0, single.length());
        if (points <= MAX_LINE_CODE_POINTS) return single;
        return single.substring(0, single.offsetByCodePoints(0, MAX_LINE_CODE_POINTS - 1)) + "…";
    }
}
