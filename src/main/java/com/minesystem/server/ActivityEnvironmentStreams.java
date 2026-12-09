package com.minesystem.server;

import com.minesystem.activity.ActivityEnvironmentSample;
import com.minesystem.net.ActivityEnvironmentNetwork;
import com.minesystem.net.ActivityEnvironmentPacket;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.util.FakePlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Bounded, volatile opt-in environment streams. Lifecycle callers run on the server thread. */
public final class ActivityEnvironmentStreams {
    static final long SUBSCRIPTION_TTL_MILLIS = 60_000L;
    static final long SAMPLE_INTERVAL_MILLIS = 5_000L;
    static final int MAX_STREAMS = 256;
    private static final Registry REGISTRY = new Registry();

    private static final long CLOCK_ORIGIN_NANOS = System.nanoTime();

    private ActivityEnvironmentStreams() { }

    public static void subscribe(ServerPlayer player, UUID token, boolean enabled) {
        if (!eligible(player) || token == null) return;
        MinecraftServer server = player.getServer();
        if (!server.isSameThread()) return;
        Connection connection = player.connection.connection;
        REGISTRY.subscribe(player.getUUID(), token, enabled, connection, monotonicMillis());
    }

    /** One bounded pass over active subscriptions; no player/chunk/world scan occurs without opt-in. */
    public static void tick(MinecraftServer server) {
        if (server == null || !server.isSameThread()) return;
        long now = monotonicMillis();
        for (StreamOwner active : REGISTRY.active()) {
            ServerPlayer owner = server.getPlayerList().getPlayer(active.playerId());
            if (!eligible(owner) || owner.getServer() != server
                    || owner.connection.connection != active.connection())
                REGISTRY.remove(active.playerId());
        }
        for (Emission emission : REGISTRY.poll(now)) {
            ServerPlayer owner = server.getPlayerList().getPlayer(emission.playerId());
            if (!eligible(owner) || owner.getServer() != server || owner.connection.connection != emission.connection()) {
                REGISTRY.remove(emission.playerId());
                continue;
            }
            Connection connection = owner.connection.connection;
            if (!ActivityEnvironmentNetwork.supported(connection)) {
                REGISTRY.remove(emission.playerId());
                continue;
            }
            try {
                ActivityEnvironmentSample sample = ActivityEnvironmentCollector.sample(owner,
                        Math.max(0L, System.currentTimeMillis()));
                ActivityEnvironmentPacket packet = new ActivityEnvironmentPacket(emission.token(),
                        emission.sequence(), sample);
                if (!ActivityEnvironmentNetwork.sendSample(connection, packet))
                    REGISTRY.remove(emission.playerId());
            } catch (RuntimeException unavailable) {
                REGISTRY.remove(emission.playerId());
            }
        }
    }

    public static void logout(ServerPlayer player) {
        if (player != null) REGISTRY.remove(player.getUUID());
    }

    public static void clear() {
        REGISTRY.clear();
    }

    private static boolean eligible(ServerPlayer player) {
        return player != null && !(player instanceof FakePlayer) && player.getServer() != null
                && !player.level().isClientSide && player.connection != null
                && player.connection.connection != null;
    }

    private static long monotonicMillis() {
        return Math.max(0L, (System.nanoTime() - CLOCK_ORIGIN_NANOS) / 1_000_000L);
    }

    record Emission(UUID playerId, UUID token, Object connection, long sequence) { }
    record StreamOwner(UUID playerId, Object connection) { }

    /** Pure bounded registry used by server hooks and deterministic offline tests. */
    static final class Registry {
        private static final class Session {
            final UUID token;
            final Object connection;
            long expiresAt;
            long lastSampleAt;
            long sequence;

            Session(UUID token, Object connection, long expiresAt, long now) {
                this.token = token;
                this.connection = connection;
                this.expiresAt = expiresAt;
                this.lastSampleAt = now;
            }
        }

        private final Map<UUID, Session> sessions = new HashMap<>();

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
            if (current == null && sessions.size() >= MAX_STREAMS) return false;
            sessions.put(playerId, new Session(token, connection, expiry, now));
            return true;
        }

        List<Emission> poll(long now) {
            if (now < 0) return List.of();
            ArrayList<Emission> due = new ArrayList<>();
            Iterator<Map.Entry<UUID, Session>> iterator = sessions.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<UUID, Session> entry = iterator.next();
                Session session = entry.getValue();
                if (now >= session.expiresAt) {
                    iterator.remove();
                    continue;
                }
                if (now < session.lastSampleAt) {
                    session.lastSampleAt = now;
                    continue;
                }
                if (now - session.lastSampleAt < SAMPLE_INTERVAL_MILLIS) continue;
                if (session.sequence == Long.MAX_VALUE) {
                    iterator.remove();
                    continue;
                }
                long sequence = ++session.sequence;
                session.lastSampleAt = now;
                due.add(new Emission(entry.getKey(), session.token, session.connection, sequence));
            }
            return List.copyOf(due);
        }

        List<StreamOwner> active() {
            ArrayList<StreamOwner> result = new ArrayList<>(sessions.size());
            for (Map.Entry<UUID, Session> entry : sessions.entrySet())
                result.add(new StreamOwner(entry.getKey(), entry.getValue().connection));
            return List.copyOf(result);
        }

        void remove(UUID playerId) { sessions.remove(playerId); }
        void clear() { sessions.clear(); }
        int size() { return sessions.size(); }

        /** Package-private overflow seam prevents tests needing billions of samples. */
        boolean setSequenceForTest(UUID playerId, long sequence) {
            Session session = sessions.get(playerId);
            if (session == null || sequence < 0) return false;
            session.sequence = sequence;
            return true;
        }

        private static long safeAdd(long value, long increment) {
            return value > Long.MAX_VALUE - increment ? Long.MAX_VALUE : value + increment;
        }
    }
}
