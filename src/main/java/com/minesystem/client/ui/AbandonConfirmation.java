package com.minesystem.client.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/** Per-screen, deterministic two-click confirmation window for non-destructive task abandonment. */
public final class AbandonConfirmation {
    public static final long WINDOW_MILLIS = 3_000L;
    private final Map<String, Long> deadlines = new HashMap<>();

    /** Returns true only for a second click within the confirmation window. */
    public boolean confirmOrArm(String id, long nowMillis) {
        if (id == null || id.isBlank()) return false;
        Long deadline = deadlines.get(id);
        if (deadline != null && nowMillis <= deadline) {
            deadlines.remove(id);
            return true;
        }
        deadlines.put(id, nowMillis + WINDOW_MILLIS);
        return false;
    }

    public void clear(String id) {
        if (id != null) deadlines.remove(id);
    }

    public void retain(Predicate<String> keep) {
        if (keep != null) deadlines.keySet().removeIf(id -> !keep.test(id));
    }
}
