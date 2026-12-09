package com.minesystem.knowledge;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** One local click authorizes at most one receipt, on its original connection and briefly. */
public final class CardReceiveIntent {
    public static final long TTL_MILLIS = 30_000;
    public static final int MAX_PENDING = 16;
    private final Map<UUID, Long> pending = new HashMap<>();
    private Object connection;

    public boolean begin(Object connection, UUID token, long now) {
        if (connection == null || token == null) return false;
        if (this.connection != connection) {
            clear();
            this.connection = connection;
        }
        prune(now);
        if (!pending.containsKey(token) && pending.size() >= MAX_PENDING) return false;
        pending.put(token, now);
        return true;
    }

    public boolean consume(Object connection, UUID token, long now) {
        if (connection == null || this.connection != connection || token == null) return false;
        prune(now);
        return pending.remove(token) != null;
    }

    public void clear() {
        pending.clear();
        connection = null;
    }

    private void prune(long now) {
        pending.entrySet().removeIf(entry -> now < entry.getValue() || now - entry.getValue() >= TTL_MILLIS);
    }
}
