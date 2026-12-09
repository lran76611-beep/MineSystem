package com.minesystem.server;

import com.minesystem.AisysMod;
import com.minesystem.activity.ActivityEvent;
import com.minesystem.net.ActivityBatchPacket;
import com.minesystem.net.ActivityNetwork;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Short-lived, server-thread-only subscriptions and batches; no player facts are persisted. */
@Mod.EventBusSubscriber(modid = AisysMod.MODID)
public final class ActivityStreams {
    static final long SUBSCRIPTION_TTL_MILLIS = 60_000L;
    static final long FLUSH_INTERVAL_MILLIS = 1_000L;
    static final int MAX_PENDING_TOPICS = 64;

    private static final Registry REGISTRY = new Registry();

    private ActivityStreams() { }

    public static void subscribe(ServerPlayer player, UUID token, boolean enabled, Connection connection) {
        if (player == null || token == null || connection == null || player.getServer() == null
                || player.connection == null || player.connection.connection != connection
                || player.level().isClientSide) return;
        REGISTRY.subscribe(player.getUUID(), token, enabled, connection, monotonicMillis());
    }

    public static void record(ServerPlayer player, ActivityEvent event) {
        if (player == null || event == null || player.getServer() == null || player.level().isClientSide
                || player.connection == null || event.source() != ActivityEvent.Source.SERVER) return;
        REGISTRY.record(player.getUUID(), player.connection.connection, event, monotonicMillis());
    }

    public static void markIncomplete(ServerPlayer player) {
        if (player == null || player.getServer() == null || player.level().isClientSide || player.connection == null) return;
        REGISTRY.markIncomplete(player.getUUID(), player.connection.connection);
    }

    private static long monotonicMillis() {
        return Math.max(0L, System.nanoTime() / 1_000_000L);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        long now = monotonicMillis();
        for (Emission emission : REGISTRY.flushDue(now)) {
            MinecraftServer server = event.getServer();
            ServerPlayer owner = server.getPlayerList().getPlayer(emission.playerId());
            if (owner == null || owner.connection == null || owner.connection.connection != emission.connection()) continue;
            Connection connection = owner.connection.connection;
            ActivityBatchPacket packet = new ActivityBatchPacket(emission.token(), emission.sequence(),
                    emission.incomplete(), emission.events());
            if (!ActivityNetwork.supported(connection) || !ActivityNetwork.sendBatch(connection, packet)) {
                REGISTRY.markIncomplete(emission.playerId(), emission.token(), connection);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) REGISTRY.remove(player.getUUID());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        REGISTRY.clear();
    }

    record Emission(UUID playerId, UUID token, Object connection, long sequence,
                    boolean incomplete, List<ActivityEvent> events) {
        Emission {
            events = List.copyOf(events);
        }
    }

    /** Pure bounded state used by both server hooks and deterministic unit tests. */
    static final class Registry {
        private final Map<UUID, Session> sessions = new HashMap<>();

        private static final class Topic {
            final ActivityEvent.Kind kind;
            final String subject;
            Topic(ActivityEvent event) { kind = event.kind(); subject = event.subject(); }
            @Override public boolean equals(Object value) {
                return value instanceof Topic other && kind == other.kind && subject.equals(other.subject);
            }
            @Override public int hashCode() { return 31 * kind.hashCode() + subject.hashCode(); }
        }

        private static final class Session {
            final UUID token;
            final Object connection;
            final LinkedHashMap<Topic, ActivityEvent> pending = new LinkedHashMap<>();
            long expiresAt;
            long lastFlushAt;
            long sequence;
            boolean incomplete;
            Session(UUID token, Object connection, long expiresAt, long now) {
                this.token = token;
                this.connection = connection;
                this.expiresAt = expiresAt;
                this.lastFlushAt = now;
            }
        }

        boolean subscribe(UUID playerId, UUID token, boolean enabled, Object connection, long now) {
            if (playerId == null || token == null || connection == null || now < 0) return false;
            Session current = sessions.get(playerId);
            if (current != null && now >= current.expiresAt) {
                sessions.remove(playerId);
                current = null;
            }
            if (!enabled) {
                if (current != null && current.token.equals(token) && current.connection == connection) {
                    sessions.remove(playerId);
                    return true;
                }
                return false;
            }
            long expiry = safeAdd(now, SUBSCRIPTION_TTL_MILLIS);
            if (current != null && current.token.equals(token) && current.connection == connection) {
                current.expiresAt = expiry;
                return true;
            }
            sessions.put(playerId, new Session(token, connection, expiry, now));
            return true;
        }

        boolean record(UUID playerId, Object connection, ActivityEvent event, long now) {
            if (playerId == null || connection == null || event == null || now < 0
                    || event.source() != ActivityEvent.Source.SERVER) return false;
            Session session = sessions.get(playerId);
            if (session == null || session.connection != connection) return false;
            if (now >= session.expiresAt) {
                sessions.remove(playerId);
                return false;
            }
            Topic topic = new Topic(event);
            ActivityEvent previous = session.pending.get(topic);
            if (previous == null) {
                if (session.pending.size() >= MAX_PENDING_TOPICS) {
                    session.incomplete = true;
                    return false;
                }
                session.pending.put(topic, event);
                return true;
            }
            if (previous.amount() > ActivityEvent.MAX_COUNT - event.amount()
                    || previous.occurrences() > ActivityEvent.MAX_COUNT - event.occurrences()) session.incomplete = true;
            session.pending.put(topic, previous.merge(event));
            return true;
        }

        boolean markIncomplete(UUID playerId, UUID token, Object connection) {
            Session session = sessions.get(playerId);
            if (session == null || !session.token.equals(token) || session.connection != connection) return false;
            session.incomplete = true;
            return true;
        }

        boolean markIncomplete(UUID playerId, Object connection) {
            Session session = sessions.get(playerId);
            if (session == null || session.connection != connection) return false;
            session.incomplete = true;
            return true;
        }

        List<Emission> flushDue(long now) {
            if (now < 0) return List.of();
            List<Emission> output = new ArrayList<>();
            Iterator<Map.Entry<UUID, Session>> iterator = sessions.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<UUID, Session> entry = iterator.next();
                Session session = entry.getValue();
                if (now >= session.expiresAt) {
                    iterator.remove();
                    continue;
                }
                if (now < session.lastFlushAt) {
                    session.incomplete = true;
                    session.lastFlushAt = now;
                    continue;
                }
                if (session.pending.isEmpty() || now - session.lastFlushAt < FLUSH_INTERVAL_MILLIS) continue;
                if (session.sequence == Long.MAX_VALUE) {
                    // Never wrap to a value a client could mistake for a current batch.
                    iterator.remove();
                    continue;
                }
                long sequence = ++session.sequence;
                output.add(new Emission(entry.getKey(), session.token, session.connection, sequence,
                        session.incomplete, List.copyOf(session.pending.values())));
                session.pending.clear();
                session.incomplete = false;
                session.lastFlushAt = now;
            }
            return List.copyOf(output);
        }

        void remove(UUID playerId) { sessions.remove(playerId); }
        void clear() { sessions.clear(); }
        int size() { return sessions.size(); }

        private static long safeAdd(long value, long increment) {
            return value > Long.MAX_VALUE - increment ? Long.MAX_VALUE : value + increment;
        }
    }
}
