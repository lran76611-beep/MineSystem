package com.minesystem.knowledge;

import java.util.UUID;
import java.util.function.Consumer;

/** One bounded publish request; transport acceptance is never confused with server success. */
public final class CardShareRequests {
    public static final long TIMEOUT_MILLIS = 10_000;
    private Pending pending;
    private record Pending(Object connection, UUID id, long startedAt, Consumer<Boolean> completion) { }

    public UUID begin(Object connection, Consumer<Boolean> completion, long now) {
        if (connection == null || completion == null) return null;
        expire(now);
        if (pending != null && pending.connection != connection) cancel();
        if (pending != null) return null;
        UUID id = UUID.randomUUID();
        pending = new Pending(connection, id, now, completion);
        return id;
    }

    public boolean finish(Object connection, UUID id, boolean success, long now) {
        if (pending == null || pending.connection != connection || !pending.id.equals(id)) return false;
        if (expired(now)) {
            cancel();
            return false;
        }
        complete(success);
        return true;
    }

    public void expire(long now) {
        if (pending != null && expired(now)) cancel();
    }

    public void cancel() {
        if (pending != null) complete(false);
    }

    private boolean expired(long now) {
        return now < pending.startedAt || now - pending.startedAt >= TIMEOUT_MILLIS;
    }

    private void complete(boolean success) {
        Consumer<Boolean> completion = pending.completion;
        pending = null;
        try { completion.accept(success); }
        catch (RuntimeException ignored) { /* A removed view must not disrupt the network lifecycle. */ }
    }
}
