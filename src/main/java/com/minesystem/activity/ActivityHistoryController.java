package com.minesystem.activity;

import com.minesystem.net.ActivityBatchPacket;
import com.minesystem.net.ActivityEnvironmentNetwork;
import com.minesystem.net.ActivityEnvironmentPacket;
import com.minesystem.net.ActivityNetwork;
import com.minesystem.tasks.QuestStore;
import net.minecraft.network.Connection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Owns factual rows without granting gameplay, task, reward or relationship authority. */
public final class ActivityHistoryController {
    static final int MAX_ADMITTED_OWNERS = 8;
    static final int MAX_IO_FAILURES = 6;
    static final long SAVE_MS = 10_000;
    static final long ENVIRONMENT_STALE_MS = 15_000;
    private static final Executor IO = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32), runnable -> {
                Thread thread = new Thread(runnable, "Aisys-ActivityHistory");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    @FunctionalInterface
    interface SubscriptionSink {
        void send(ClientActivityController.Binding binding, UUID token, boolean enabled);
    }
    interface Storage {
        ActivityHistoryArchive archive();
        boolean writable();
        boolean save(ActivityHistoryArchive archive, long now);
    }
    @FunctionalInterface
    interface StoreFactory { Storage open(ClientActivityController.Binding binding); }

    private static final ActivityHistoryController INSTANCE = new ActivityHistoryController(IO,
            System::currentTimeMillis, (binding, token, enabled) -> subscribe(binding, token, enabled, false),
            (binding, token, enabled) -> subscribe(binding, token, enabled, true));

    private final Executor io;
    private final LongSupplier clock;
    private final SubscriptionSink events, environments;
    private final StoreFactory stores;
    private final Set<Session> admitted = new HashSet<>();
    private Session current;
    private boolean admissionGap;

    private static final class Session {
        final ClientActivityController.Binding binding;
        final UUID token = UUID.randomUUID();
        final ActivityHistory history = new ActivityHistory(ActivityHistoryArchive.empty());
        Storage store;
        boolean eventsSupported, environmentSupported, paused, retired;
        boolean loadPending = true, loadBlocked, saveBlocked, ioQueued, dirty, persisted;
        boolean interrupted = true;
        Boolean serverEnvironment;
        ActivityHistoryArchive pending;
        long pendingVersion, revision, rowSequence, eventSequence, environmentSequence;
        long lastSave, lastRenewal, lastEnvironment = -1, lastClock, retryAt, observationFrom;
        int submissionFailures, loadFailures, saveFailures;
        Session(ClientActivityController.Binding binding, long now, boolean eventSupport, boolean environmentSupport) {
            this.binding = binding;
            eventsSupported = eventSupport;
            environmentSupported = environmentSupport;
            lastSave = lastRenewal = lastClock = observationFrom = now;
        }
    }

    ActivityHistoryController(Executor io, LongSupplier clock, SubscriptionSink events, SubscriptionSink environments) {
        this(io, clock, events, environments, binding -> {
            ActivityHistoryStore store = ActivityHistoryStore.open(ActivityHistoryStore.fileFor(
                    binding.slot(), binding.player(), binding.persona()));
            return new Storage() {
                @Override public ActivityHistoryArchive archive() { return store.archive(); }
                @Override public boolean writable() { return store.writable(); }
                @Override public boolean save(ActivityHistoryArchive archive, long now) { return store.save(archive, now); }
            };
        });
    }

    ActivityHistoryController(Executor io, LongSupplier clock, SubscriptionSink events,
                              SubscriptionSink environments, StoreFactory stores) {
        this.io = Objects.requireNonNull(io);
        this.clock = Objects.requireNonNull(clock);
        this.events = Objects.requireNonNull(events);
        this.environments = Objects.requireNonNull(environments);
        this.stores = Objects.requireNonNull(stores);
    }

    private static void subscribe(ClientActivityController.Binding binding, UUID token, boolean enabled, boolean environment) {
        var listener = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (listener == null || listener.getConnection() != binding.connection()) return;
        if (environment) {
            if (ActivityEnvironmentNetwork.supported(listener.getConnection()))
                ActivityEnvironmentNetwork.sendSubscription(token, enabled);
        } else if (ActivityNetwork.supported(listener.getConnection())) ActivityNetwork.sendSubscription(token, enabled);
    }

    public static void end() { INSTANCE.detach(); }
    static void update(ClientActivityController.Binding binding, boolean eventSupport, boolean environmentSupport, boolean paused) {
        INSTANCE.tick(binding, eventSupport, environmentSupport, paused);
    }
    static void observe(ActivityEvent event) { INSTANCE.local(event); }
    static void observeEnvironment(ActivityEnvironmentSample sample) { INSTANCE.localEnvironment(sample); }
    static void gap() { synchronized (INSTANCE) { INSTANCE.interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); } }
    static boolean serverSource() { synchronized (INSTANCE) { return INSTANCE.current != null && INSTANCE.current.eventsSupported; } }
    public static void receive(Connection connection, ActivityBatchPacket batch) { INSTANCE.accept(connection, batch); }
    public static void receiveEnvironment(Connection connection, ActivityEnvironmentPacket packet) { INSTANCE.acceptEnvironment(connection, packet); }

    private record Capture(ActivityHistoryArchive archive, long now, boolean events, boolean environment,
                           boolean persisted, UUID session, long observationFrom, boolean paused,
                           ActivityTimeline.Names names) {
        Capture withNames(ActivityTimeline.Names resolved) {
            return new Capture(archive, now, events, environment, persisted, session, observationFrom, paused, resolved);
        }
        String render() {
            return ActivityTimeline.render(archive, now, new ActivityTimeline.Status(events, environment, paused), names);
        }
    }
    public static String capture() {
        // Freeze all needed registry/language names on the client thread against the copied archive.
        Capture captured = QuestStore.onClientThread(() -> {
            Capture snapshot = INSTANCE.snapshot(ClientActivityHooks.binding());
            return snapshot == null ? null : snapshot.withNames(ActivityNames.snapshot(snapshot.archive()));
        }, null);
        return captured == null ? "" : captured.render();
    }

    private static boolean sameOwner(ClientActivityController.Binding a, ClientActivityController.Binding b) {
        return a != null && b != null && a.slot().equals(b.slot()) && a.player().equals(b.player()) && a.persona().equals(b.persona());
    }
    private static boolean same(ClientActivityController.Binding a, ClientActivityController.Binding b) {
        return sameOwner(a, b) && a.connection() == b.connection();
    }
    private long now() { return Math.max(0, clock.getAsLong()); }

    synchronized void tick(ClientActivityController.Binding binding, boolean eventSupport, boolean environmentSupport, boolean paused) {
        long now = now();
        retryPending(now);
        if (current != null && (!same(current.binding, binding) || current.eventsSupported != eventSupport
                || current.environmentSupported != environmentSupport)) detach();
        if (binding == null) return;
        if (current == null) {
            // An older captured owner must finish before another connection can open the same store.
            if (admitted.size() >= MAX_ADMITTED_OWNERS || admitted.stream().anyMatch(s -> sameOwner(s.binding, binding))) {
                admissionGap = true;
                return;
            }
            current = new Session(binding, now, eventSupport, environmentSupport);
            admitted.add(current);
            if (admissionGap) { interrupt(ActivityHistoryEntry.Gap.OVERFLOW); admissionGap = false; }
            if (eventSupport) send(current, true, false);
            if (environmentSupport) send(current, true, true);
            retryPending(now);
        }
        Session session = current;
        if (now < session.lastClock) { interrupt(ActivityHistoryEntry.Gap.CLOCK); session.observationFrom = now; }
        session.lastClock = now;
        if (paused && !session.paused) interrupt(ActivityHistoryEntry.Gap.INTERRUPTED);
        if (!paused && session.paused) session.observationFrom = now;
        session.paused = paused;
        if (now < session.lastRenewal || now - session.lastRenewal >= 20_000) {
            if (eventSupport) send(session, true, false);
            if (environmentSupport) send(session, true, true);
            session.lastRenewal = now;
        }
        if (now < session.lastSave || now - session.lastSave >= SAVE_MS) {
            // Even an idle loaded owner needs age-based maintenance; no offstage facts are added.
            if (session.dirty || !session.history.snapshot().raw().isEmpty()) queueSave(session, now);
            session.lastSave = now;
        }
    }

    synchronized void local(ActivityEvent event) {
        Session session = current;
        if (session == null || session.paused || event == null || event.source() != ActivityEvent.Source.CLIENT
                || (session.eventsSupported && event.kind() != ActivityEvent.Kind.EXPLORE)) return;
        long now = now();
        if (event.lastAt() > now) { interrupt(ActivityHistoryEntry.Gap.CLOCK); return; }
        if (event.firstAt() < session.observationFrom) { interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); return; }
        append(session, ActivityHistoryEntry.event(session.token, next(session), event));
    }

    synchronized void localEnvironment(ActivityEnvironmentSample sample) {
        Session session = current;
        if (session == null || session.paused || sample == null || sample.source() != ActivityEvent.Source.CLIENT) return;
        long now = now();
        if (sample.observedAt() > now) { interrupt(ActivityHistoryEntry.Gap.CLOCK); return; }
        if (sample.observedAt() < session.observationFrom) { interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); return; }
        if (environmentFresh(session, now)) return;
        if (Boolean.TRUE.equals(session.serverEnvironment)) interrupt(ActivityHistoryEntry.Gap.NETWORK);
        addEnvironment(session, sample, false);
    }

    synchronized void accept(Object connection, ActivityBatchPacket batch) {
        Session session = current;
        if (session == null || !session.eventsSupported || batch == null || session.binding.connection() != connection
                || !session.token.equals(batch.token()) || batch.sequence() <= session.eventSequence) return;
        if (batch.incomplete() || session.eventSequence == Long.MAX_VALUE || batch.sequence() != session.eventSequence + 1)
            interrupt(ActivityHistoryEntry.Gap.NETWORK);
        session.eventSequence = batch.sequence();
        if (session.paused) { interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); return; }
        long now = now();
        long latest = batch.events().stream().mapToLong(ActivityEvent::lastAt).max().orElse(now);
        for (ActivityEvent event : batch.events()) {
            if (event.source() != ActivityEvent.Source.SERVER || event.lastAt() - event.firstAt() > 60_000
                    || latest - event.firstAt() > 60_000) { interrupt(ActivityHistoryEntry.Gap.NETWORK); continue; }
            long first = Math.max(0, now - (latest - event.firstAt()));
            long last = Math.max(first, now - (latest - event.lastAt()));
            // A spanning batch cannot be split honestly across activation or pause/resume.
            if (first < session.observationFrom) { interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); continue; }
            append(session, ActivityHistoryEntry.event(session.token, next(session), new ActivityEvent(event.kind(),
                    event.subject(), first, last, event.amount(), event.occurrences(), event.source())));
        }
    }

    synchronized void acceptEnvironment(Object connection, ActivityEnvironmentPacket packet) {
        Session session = current;
        if (session == null || !session.environmentSupported || packet == null || session.binding.connection() != connection
                || !session.token.equals(packet.token()) || packet.sequence() <= session.environmentSequence) return;
        if (session.environmentSequence == Long.MAX_VALUE || packet.sequence() != session.environmentSequence + 1)
            interrupt(ActivityHistoryEntry.Gap.NETWORK);
        session.environmentSequence = packet.sequence();
        if (session.paused) { interrupt(ActivityHistoryEntry.Gap.INTERRUPTED); return; }
        long now = now();
        if (session.lastEnvironment >= 0 && (now < session.lastEnvironment || now - session.lastEnvironment > ENVIRONMENT_STALE_MS))
            interrupt(ActivityHistoryEntry.Gap.NETWORK);
        session.lastEnvironment = now;
        // The server clock and one-way network latency are unknown; only receipt alignment is claimed.
        addEnvironment(session, packet.sample().at(now), true);
    }

    private boolean environmentFresh(Session session, long now) {
        return session.environmentSupported && session.lastEnvironment >= 0 && now >= session.lastEnvironment
                && now - session.lastEnvironment <= ENVIRONMENT_STALE_MS;
    }
    private void addEnvironment(Session session, ActivityEnvironmentSample sample, boolean server) {
        boolean sourceChanged = session.serverEnvironment != null && session.serverEnvironment != server;
        sample = sample.withDiscontinuity(sample.discontinuity() || session.interrupted || sourceChanged);
        if (append(session, ActivityHistoryEntry.environment(session.token, next(session), sample))) {
            session.interrupted = false;
            session.serverEnvironment = server;
        }
    }
    private long next(Session session) {
        if (session.rowSequence == Long.MAX_VALUE) {
            session.history.markIncomplete();
            session.saveBlocked = true;
            throw new IllegalStateException("Activity row sequence exhausted");
        }
        return ++session.rowSequence;
    }
    private boolean append(Session session, ActivityHistoryEntry row) {
        boolean accepted = session.history.append(row);
        session.dirty = true;
        session.persisted = false;
        session.revision++;
        if (!accepted) { session.history.markIncomplete(); session.interrupted = true; }
        return accepted;
    }
    synchronized void interrupt(ActivityHistoryEntry.Gap reason) {
        if (current == null) return;
        Session session = current;
        session.history.markIncomplete();
        // Coalesce repeated interruptions so a permanently failing channel cannot fill the raw table.
        if (!session.interrupted) append(session, ActivityHistoryEntry.gap(session.token, next(session), now(), reason));
        session.interrupted = true;
        session.dirty = true;
        session.persisted = false;
    }

    private synchronized Capture snapshot(ClientActivityController.Binding binding) {
        Session session = current;
        if (session == null || !same(session.binding, binding)) return null;
        long now = now();
        return new Capture(session.history.snapshot(), now, session.eventsSupported, environmentFresh(session, now),
                session.persisted && !session.loadPending && !session.dirty, session.token,
                session.observationFrom, session.paused, ActivityTimeline.IDS);
    }
    synchronized String context(ClientActivityController.Binding binding) {
        Capture snapshot = snapshot(binding);
        return snapshot == null ? "" : snapshot.render();
    }

    synchronized void detach() {
        Session session = current;
        if (session == null) return;
        interrupt(ActivityHistoryEntry.Gap.INTERRUPTED);
        current = null;
        session.retired = true;
        if (session.eventsSupported) send(session, false, false);
        if (session.environmentSupported) send(session, false, true);
        if (!session.history.snapshot().raw().isEmpty()) queueSave(session, now());
        retryPending(now());
        release(session);
    }
    private void send(Session session, boolean enabled, boolean environment) {
        try { (environment ? environments : events).send(session.binding, session.token, enabled); }
        catch (RuntimeException unavailable) {
            session.history.markIncomplete(); session.dirty = true; session.persisted = false; session.interrupted = true;
        }
    }
    private void queueSave(Session session, long now) {
        boolean alreadyPending = session.pending != null;
        session.pending = session.history.snapshot();
        session.pendingVersion++;
        session.dirty = false;
        session.persisted = false;
        if (!alreadyPending && !session.saveBlocked) session.retryAt = Math.min(session.retryAt, now);
        retryPending(now);
    }
    private void retryPending(long now) {
        for (Session session : new ArrayList<>(admitted)) {
            if (!session.ioQueued && now >= session.retryAt && ((session.loadPending && !session.loadBlocked)
                    || (!session.loadPending && session.pending != null && !session.saveBlocked))) submit(session, now);
            release(session);
        }
    }
    private void submit(Session session, long now) {
        session.ioQueued = true;
        try { io.execute(() -> processIO(session)); }
        catch (RuntimeException rejected) {
            session.ioQueued = false;
            session.submissionFailures = increment(session.submissionFailures);
            failed(session);
            session.retryAt = retryAt(now, session.submissionFailures);
        }
    }
    private void processIO(Session session) {
        boolean load;
        synchronized (this) { load = session.loadPending && !session.loadBlocked; }
        if (load) {
            try {
                Storage store = stores.open(session.binding);
                ActivityHistoryArchive loaded = store.archive();
                synchronized (this) {
                    session.store = store;
                    session.history.merge(loaded);
                    session.loadPending = false;
                    session.loadFailures = session.submissionFailures = 0;
                    session.retryAt = 0;
                    if (!session.history.snapshot().raw().isEmpty()) {
                        // Include both the loaded rows and observations received while IO was pending.
                        session.pending = session.history.snapshot(); session.pendingVersion++;
                        session.persisted = false;
                        session.dirty = false;
                    }
                }
            } catch (RuntimeException unavailable) { finishFailure(session, true, true); return; }
        }
        ActivityHistoryArchive pending;
        long version, revision;
        Storage store;
        synchronized (this) {
            pending = session.pending; version = session.pendingVersion; revision = session.revision; store = session.store;
            if (pending == null || session.saveBlocked) { idle(session); return; }
        }
        boolean saved = false, writable = false;
        ActivityHistoryArchive committed = null;
        try {
            saved = store != null && store.save(pending, now());
            if (saved) committed = store.archive();
            else writable = store != null && store.writable();
        } catch (RuntimeException unavailable) {
            try { writable = store != null && store.writable(); } catch (RuntimeException ignored) { writable = false; }
        }
        if (!saved || committed == null) { finishFailure(session, false, writable); return; }
        synchronized (this) {
            session.history.acknowledge(pending, committed);
            if (session.pendingVersion == version) session.pending = null;
            else session.pending = session.history.snapshot();
            session.ioQueued = false;
            session.persisted = session.pending == null && session.revision == revision && !session.dirty;
            session.saveFailures = session.submissionFailures = 0;
            session.retryAt = 0;
            release(session);
            retryPending(now());
        }
    }
    private void finishFailure(Session session, boolean load, boolean writable) {
        synchronized (this) {
            session.ioQueued = false;
            failed(session);
            int failures;
            if (load) failures = session.loadFailures = increment(session.loadFailures);
            else failures = session.saveFailures = increment(session.saveFailures);
            boolean blocked = failures >= MAX_IO_FAILURES || (!load && !writable);
            if (blocked) {
                if (load) session.loadBlocked = true; else session.saveBlocked = true;
                session.retryAt = Long.MAX_VALUE;
            } else session.retryAt = retryAt(now(), failures);
            release(session);
            retryPending(now());
        }
    }
    private void failed(Session session) {
        session.history.markIncomplete(); session.persisted = false; session.dirty = true; session.interrupted = true;
    }
    private void idle(Session session) {
        session.ioQueued = false;
        release(session);
        retryPending(now());
    }
    private void release(Session session) {
        if (session.retired && !session.loadPending && session.pending == null && !session.ioQueued) admitted.remove(session);
    }
    private static int increment(int value) { return Math.min(16, value + 1); }
    private static long retryAt(long now, int failures) {
        long delay = Math.min(30_000, 250L << Math.min(7, Math.max(0, failures - 1)));
        return now > Long.MAX_VALUE - delay ? Long.MAX_VALUE : now + delay;
    }
}
