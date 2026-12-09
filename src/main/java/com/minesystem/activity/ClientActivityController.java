package com.minesystem.activity;

import com.minesystem.net.ActivityBatchPacket;
import com.minesystem.net.ActivityNetwork;
import com.minesystem.tasks.QuestStore;
import net.minecraft.network.Connection;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Client-owned observations; nothing in this controller credits gameplay progress. */
public final class ClientActivityController {
    public record Binding(Path slot, UUID player, String persona, Object connection) {
        public Binding {
            slot = Objects.requireNonNull(slot).toAbsolutePath().normalize();
            Objects.requireNonNull(player);
            if (persona == null || persona.isBlank() || persona.length() > 256
                    || persona.codePoints().anyMatch(Character::isISOControl)
                    || persona.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF))
                throw new IllegalArgumentException("Invalid persona binding");
            Objects.requireNonNull(connection);
        }
    }
    @FunctionalInterface
    interface SubscriptionSink { void send(Binding binding, UUID token, boolean enabled); }
    private static final Executor IO = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), runnable -> {
                Thread thread = new Thread(runnable, "Aisys-ActivityMemory");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private static final ClientActivityController INSTANCE = new ClientActivityController(IO,
            System::currentTimeMillis, (binding, token, enabled) -> {
                var minecraft = net.minecraft.client.Minecraft.getInstance();
                var connection = minecraft.getConnection();
                if (connection != null && connection.getConnection() == binding.connection()
                        && ActivityNetwork.supported(connection.getConnection())) ActivityNetwork.sendSubscription(token, enabled);
            });

    private static final int MAX_ADMITTED_SESSIONS = 8;
    private static final int MAX_LOAD_FAILURES = 6;
    private static final int MAX_SAVE_FAILURES = 6;
    private static final long BASE_RETRY_MILLIS = 250;
    private static final long MAX_RETRY_MILLIS = 30_000;

    private final Executor io;
    private final LongSupplier clock;
    private final SubscriptionSink subscriptions;
    private final Set<Session> admitted = new HashSet<>();
    private Session current;

    private static final class Session {
        final Binding binding;
        final UUID token = UUID.randomUUID();
        final ActivityAccumulator accumulator;
        volatile ActivityMemoryStore store;
        volatile ActivitySnapshot previous;
        volatile boolean persisted;
        boolean supported;
        volatile boolean dirty;
        boolean retired;
        boolean loadPending = true;
        boolean loadBlocked;
        boolean saveBlocked;
        boolean ioQueued;
        ActivitySnapshot pendingSave;
        long saveVersion;
        long lastSave, lastRenewal, sequence, retryAt;
        int submissionFailures, loadFailures, saveFailures;

        Session(Binding binding, long now, boolean supported) {
            this.binding = binding;
            accumulator = new ActivityAccumulator(now);
            this.supported = supported;
            lastSave = now;
            lastRenewal = now;
        }
    }

    ClientActivityController(Executor io, LongSupplier clock, SubscriptionSink subscriptions) {
        this.io = io;
        this.clock = clock;
        this.subscriptions = subscriptions;
    }

    public static void end() { INSTANCE.detach(); }
    static void update(Binding binding, boolean supported) { INSTANCE.tick(binding, supported); }
    static void observe(ActivityEvent event) { INSTANCE.local(event); }
    static boolean serverSource() { synchronized (INSTANCE) { return INSTANCE.current != null && INSTANCE.current.supported; } }
    static void gap() { synchronized (INSTANCE) { if (INSTANCE.current != null) { INSTANCE.current.accumulator.markIncomplete(); INSTANCE.current.dirty = true; } } }
    public static void receive(Connection connection, ActivityBatchPacket batch) { INSTANCE.accept(connection, batch); }
    public static String capture() {
        return QuestStore.onClientThread(() -> INSTANCE.context(ClientActivityHooks.binding()), "");
    }

    private static boolean same(Binding left, Binding right) {
        return left != null && right != null && left.connection() == right.connection()
                && left.slot().equals(right.slot()) && left.player().equals(right.player())
                && left.persona().equals(right.persona());
    }

    synchronized void tick(Binding binding, boolean supported) {
        long now = Math.max(0, clock.getAsLong());
        retryPendingWork(now);
        if (current != null && (!same(current.binding, binding) || current.supported != supported)) detach();
        if (binding == null) return;
        if (current == null) {
            if (admitted.size() >= MAX_ADMITTED_SESSIONS) return;
            Session session = new Session(binding, now, supported);
            admitted.add(session);
            current = session;
            retryPendingWork(now);
            if (supported) sendSubscription(session, true);
        }
        Session session = current;
        if (supported && (now < session.lastRenewal || now - session.lastRenewal >= 20_000)) {
            sendSubscription(session, true);
            session.lastRenewal = now;
        }
        if (now < session.lastSave) session.accumulator.markIncomplete();
        if (session.dirty && (now < session.lastSave || now - session.lastSave >= 10_000)) {
            session.dirty = false;
            ActivitySnapshot snapshot = session.accumulator.snapshot(now);
            if (snapshot.hasEvents()) queueSave(session, snapshot, now);
            session.lastSave = now;
        }
    }

    synchronized void local(ActivityEvent event) {
        if (current == null || event.source() != ActivityEvent.Source.CLIENT) return;
        // Exploration has no server analogue. Other fallback facts must never double-count server events.
        if (current.supported && event.kind() != ActivityEvent.Kind.EXPLORE) return;
        current.accumulator.add(event, Math.max(0, clock.getAsLong()));
        current.dirty = true;
    }

    synchronized void accept(Object connection, ActivityBatchPacket batch) {
        Session session = current;
        if (session == null || !session.supported || session.binding.connection() != connection
                || !session.token.equals(batch.token()) || batch.sequence() <= session.sequence) return;
        if (batch.incomplete() || batch.sequence() != session.sequence + 1) session.accumulator.markIncomplete();
        session.sequence = batch.sequence();
        long now = Math.max(0, clock.getAsLong());
        // Servers may have a different wall clock. Preserve within-batch timing relative to receipt.
        long latest = batch.events().stream().mapToLong(ActivityEvent::lastAt).max().orElse(now);
        for (ActivityEvent event : batch.events()) {
            if (event.source() != ActivityEvent.Source.SERVER || event.lastAt() - event.firstAt() > 60_000
                    || latest - event.firstAt() > 60_000) { session.accumulator.markIncomplete(); continue; }
            long first = Math.max(0, now - (latest - event.firstAt()));
            long last = Math.max(first, now - (latest - event.lastAt()));
            session.accumulator.add(new ActivityEvent(event.kind(), event.subject(), first, last,
                    event.amount(), event.occurrences(), event.source()), now);
        }
        session.dirty = true;
    }

    synchronized String context(Binding binding) {
        Session session = current;
        if (session == null || !same(session.binding, binding)) return "";
        return ActivitySummary.render(session.accumulator.snapshot(Math.max(0, clock.getAsLong())),
                session.previous, Math.max(0, clock.getAsLong()), session.supported, session.persisted);
    }

    synchronized void detach() {
        Session departing = current;
        current = null;
        if (departing == null) return;
        departing.retired = true;
        if (departing.supported) sendSubscription(departing, false);
        ActivitySnapshot finalSnapshot = departing.accumulator.finish(Math.max(0, clock.getAsLong()));
        if (finalSnapshot.hasEvents()) queueSave(departing, finalSnapshot, Math.max(0, clock.getAsLong()));
        retryPendingWork(Math.max(0, clock.getAsLong()));
        releaseIfDrained(departing);
    }

    private void sendSubscription(Session session, boolean enabled) {
        try { subscriptions.send(session.binding, session.token, enabled); }
        catch (RuntimeException unavailable) {
            session.accumulator.markIncomplete();
            session.dirty = true;
        }
    }

    private void queueSave(Session session, ActivitySnapshot snapshot, long now) {
        boolean alreadyPending = session.pendingSave != null;
        session.pendingSave = snapshot;
        session.saveVersion++;
        if (!alreadyPending) session.saveFailures = 0;
        session.persisted = false;
        if (!session.saveBlocked) session.retryAt = Math.min(session.retryAt, now);
        retryPendingWork(now);
    }

    private void retryPendingWork(long now) {
        for (Session session : new ArrayList<>(admitted)) {
            if (!session.ioQueued && now >= session.retryAt
                    && ((session.loadPending && !session.loadBlocked)
                    || (!session.loadPending && session.pendingSave != null && !session.saveBlocked))) {
                submit(session, now);
            }
            releaseIfDrained(session);
        }
    }

    private void submit(Session session, long now) {
        session.ioQueued = true;
        try {
            io.execute(() -> processIO(session));
        } catch (RuntimeException rejected) {
            session.ioQueued = false;
            session.submissionFailures = increment(session.submissionFailures);
            markFailure(session);
            session.retryAt = retryAt(now, session.submissionFailures);
            releaseIfDrained(session);
        }
    }

    private void processIO(Session session) {
        boolean load;
        synchronized (this) { load = session.loadPending && !session.loadBlocked; }
        if (load) {
            try {
                ActivityMemoryStore loaded = ActivityMemoryStore.open(ActivityMemoryStore.fileFor(
                        session.binding.slot(), session.binding.player(), session.binding.persona()));
                ActivityMemoryStore.Archive archive = loaded.archive();
                ActivitySnapshot prior = archive.current() != null && archive.current().hasEvents()
                        ? archive.current() : archive.previous();
                if (prior != null && prior.endedAt() == 0) {
                    long last = Math.max(prior.startedAt(), prior.totals().stream().mapToLong(ActivityEvent::lastAt).max().orElse(prior.startedAt()));
                    prior = new ActivitySnapshot(prior.startedAt(), last, List.of(), prior.totals(), true);
                }
                synchronized (this) {
                    session.store = loaded;
                    session.previous = prior;
                    session.loadPending = false;
                    session.loadFailures = 0;
                    session.submissionFailures = 0;
                    session.retryAt = 0;
                }
            } catch (RuntimeException unavailable) {
                completeLoadFailure(session);
                return;
            }
        }

        ActivitySnapshot pending;
        ActivityMemoryStore store;
        ActivitySnapshot previous;
        long version;
        synchronized (this) {
            if (session.loadPending || session.saveBlocked || session.pendingSave == null) {
                completeIdle(session);
                return;
            }
            pending = session.pendingSave;
            version = session.saveVersion;
            store = session.store;
            previous = session.previous;
        }

        boolean saved = false;
        boolean writable = false;
        try {
            // Keep operations bound to the captured slot and never recreate a removed slot.
            saved = store != null && Files.isDirectory(session.binding.slot(), LinkOption.NOFOLLOW_LINKS)
                    && store.save(new ActivityMemoryStore.Archive(pending, previous));
        } catch (RuntimeException unavailable) {
            saved = false;
        }
        if (!saved && store != null) {
            try { writable = store.writable(); }
            catch (RuntimeException unavailable) { writable = false; }
        }
        completeSave(session, pending, version, saved, writable);
    }

    private void completeLoadFailure(Session session) {
        synchronized (this) {
            session.ioQueued = false;
            session.loadFailures = increment(session.loadFailures);
            markFailure(session);
            if (session.loadFailures >= MAX_LOAD_FAILURES) {
                session.loadBlocked = true;
                session.retryAt = Long.MAX_VALUE;
            } else {
                session.retryAt = retryAt(Math.max(0, clock.getAsLong()), session.loadFailures);
            }
            releaseIfDrained(session);
            retryPendingWork(Math.max(0, clock.getAsLong()));
        }
    }

    private void completeSave(Session session, ActivitySnapshot savedSnapshot, long version, boolean saved, boolean writable) {
        synchronized (this) {
            session.ioQueued = false;
            if (saved) {
                if (session.saveVersion == version && session.pendingSave == savedSnapshot) session.pendingSave = null;
                session.persisted = session.pendingSave == null;
                session.saveFailures = 0;
                session.submissionFailures = 0;
                session.retryAt = 0;
            } else {
                session.persisted = false;
                markFailure(session);
                if (!writable) {
                    session.saveBlocked = true;
                    session.retryAt = Long.MAX_VALUE;
                } else {
                    session.saveFailures = increment(session.saveFailures);
                    if (session.saveFailures >= MAX_SAVE_FAILURES) {
                        session.saveBlocked = true;
                        session.retryAt = Long.MAX_VALUE;
                    } else {
                        session.retryAt = retryAt(Math.max(0, clock.getAsLong()), session.saveFailures);
                    }
                }
            }
            releaseIfDrained(session);
            retryPendingWork(Math.max(0, clock.getAsLong()));
        }
    }

    private void completeIdle(Session session) {
        session.ioQueued = false;
        releaseIfDrained(session);
        retryPendingWork(Math.max(0, clock.getAsLong()));
    }

    private void markFailure(Session session) {
        session.accumulator.markIncomplete();
        if (session.pendingSave != null) {
            session.pendingSave = incomplete(session.pendingSave);
            session.saveVersion++;
        }
        if (!session.retired) session.dirty = true;
        if (session.pendingSave != null || session.loadPending) session.persisted = false;
    }

    private static ActivitySnapshot incomplete(ActivitySnapshot snapshot) {
        if (snapshot.incomplete()) return snapshot;
        return new ActivitySnapshot(snapshot.startedAt(), snapshot.endedAt(), snapshot.recent(), snapshot.totals(), true);
    }

    private void releaseIfDrained(Session session) {
        if (session.retired && !session.ioQueued && !session.loadPending && session.pendingSave == null)
            admitted.remove(session);
    }

    private static int increment(int value) { return value < 16 ? value + 1 : 16; }

    private static long retryAt(long now, int failures) {
        int shift = Math.min(8, Math.max(0, failures - 1));
        long delay = Math.min(MAX_RETRY_MILLIS, BASE_RETRY_MILLIS << shift);
        return now > Long.MAX_VALUE - delay ? Long.MAX_VALUE : now + delay;
    }
}
