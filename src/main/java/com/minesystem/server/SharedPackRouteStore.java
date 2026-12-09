package com.minesystem.server;

import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteDraft;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ClientRouteSharePacket;
import com.minesystem.net.RouteTransferAssembler;
import com.minesystem.net.ServerSharedRoutePacket;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Server-owned shared cache of analyzed pack routes ({@code config/minesystem/shared-pack-routes.json}).
 *
 * <p>Option 1B: after the first player on a dedicated server finishes analyzing a modpack's route,
 * the server validates {@code (goalSetId, fingerprint, summary)}, persists it once, broadcasts it to
 * online players, and pushes it during future login handshakes so subsequent players reuse it with
 * zero LLM route-analysis calls.
 */
public final class SharedPackRouteStore {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_PLAYER_ASSEMBLERS = 64;

    private static volatile SharedPackRouteStore shared;
    private static final Map<UUID, RouteTransferAssembler> ASSEMBLERS = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, RouteTransferAssembler> eldest) {
            return size() > MAX_PLAYER_ASSEMBLERS;
        }
    };

    public record Entry(String goalSetId, String fingerprint, String summary) { }

    private final File file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean loaded;

    public SharedPackRouteStore() {
        this(FMLPaths.CONFIGDIR.get().resolve("minesystem/shared-pack-routes.json").toFile());
    }

    /** Package-private/test constructor accepting an explicit file. */
    public SharedPackRouteStore(File file) {
        if (file == null) throw new IllegalArgumentException("file is required");
        this.file = file;
    }

    public static SharedPackRouteStore shared() {
        SharedPackRouteStore instance = shared;
        if (instance == null) {
            synchronized (SharedPackRouteStore.class) {
                instance = shared;
                if (instance == null) {
                    instance = new SharedPackRouteStore();
                    shared = instance;
                }
            }
        }
        return instance;
    }

    public synchronized Entry get(String goalSetId) {
        ensureLoaded();
        return goalSetId == null ? null : entries.get(goalSetId);
    }

    public synchronized Entry getMatching(GoalSet serverSet) {
        if (serverSet == null || serverSet.id == null || serverSet.id.isBlank()) return null;
        ensureLoaded();
        Entry entry = entries.get(serverSet.id);
        if (entry == null || entry.summary().isBlank()) return null;
        return PackRouteTool.matchesSaved(serverSet, entry.fingerprint()) ? entry : null;
    }

    /**
     * Validates and stores an uploaded route. First valid route for a {@code (goalSetId, fingerprint)}
     * wins; when the server's {@code GoalSet} changes fingerprint, a new upload replaces the stale entry.
     */
    public synchronized boolean acceptUpload(String goalSetId, String fingerprint, String summary) {
        GoalSet serverSet = GoalRegistry.find(goalSetId);
        return acceptUpload(serverSet, goalSetId, fingerprint, summary);
    }

    public synchronized boolean acceptUpload(GoalSet serverSet, String goalSetId, String fingerprint, String summary) {
        if (serverSet == null || goalSetId == null || goalSetId.isBlank() || !goalSetId.equals(serverSet.id)) {
            return false;
        }
        if (fingerprint == null || fingerprint.isBlank() || !PackRouteTool.matchesSaved(serverSet, fingerprint)) {
            return false;
        }
        if (summary == null || summary.isBlank() || summary.length() > PackRouteDraft.MAX_RENDERED_SUMMARY) {
            return false;
        }
        ensureLoaded();
        Entry existing = entries.get(goalSetId);
        if (existing != null && !existing.summary().isBlank()
                && (existing.fingerprint().equals(fingerprint)
                || PackRouteTool.matchesSaved(serverSet, existing.fingerprint()))) {
            // First valid route for the current goal-set fingerprint wins.
            return false;
        }
        Entry next = new Entry(goalSetId, fingerprint, summary);
        Entry previous = entries.put(goalSetId, next);
        try {
            persist();
            return true;
        } catch (IOException failure) {
            if (previous == null) entries.remove(goalSetId);
            else entries.put(goalSetId, previous);
            LOGGER.warn("[minesystem] failed to persist shared pack route for '{}': {}",
                    goalSetId, failure.toString());
            return false;
        }
    }

    /** Sends all valid cached routes matching the dedicated server's current GoalSets to {@code player}. */
    public static void sendCachedTo(ServerPlayer player) {
        if (player == null || player.getServer() == null || !player.getServer().isDedicatedServer()) return;
        SharedPackRouteStore store = shared();
        for (GoalSet set : GoalRegistry.all().values()) {
            Entry matching = store.getMatching(set);
            if (matching == null) continue;
            sendEntryTo(player, matching);
        }
    }

    /** Handles one C2S route fragment from an authenticated player on a dedicated server. */
    public static void onClientFragment(ServerPlayer sender, ClientRouteSharePacket packet) {
        if (sender == null || packet == null || sender.getServer() == null || !sender.getServer().isDedicatedServer()) {
            return;
        }
        RouteTransferAssembler.CompletedRoute completed;
        synchronized (ASSEMBLERS) {
            completed = ASSEMBLERS.computeIfAbsent(sender.getUUID(), ignored -> new RouteTransferAssembler())
                    .accept(packet.transfer(), packet.goalSetId(), packet.fingerprint(),
                            packet.index(), packet.total(), packet.part(), packet.totalBytes());
        }
        if (completed == null) return;
        if (!shared().acceptUpload(completed.goalSetId(), completed.fingerprint(), completed.summary())) {
            return;
        }
        LOGGER.info("[minesystem] shared pack route cached from {} for '{}' ({} chars)",
                sender.getName().getString(), completed.goalSetId(), completed.summary().length());
        try {
            List<ServerSharedRoutePacket> packets = ServerSharedRoutePacket.split(
                    completed.goalSetId(), completed.fingerprint(), completed.summary());
            for (ServerPlayer target : sender.getServer().getPlayerList().getPlayers()) {
                for (ServerSharedRoutePacket part : packets) {
                    AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> target), part);
                }
            }
        } catch (RuntimeException bad) {
            LOGGER.warn("[minesystem] could not broadcast shared pack route '{}': {}",
                    completed.goalSetId(), bad.toString());
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        if (playerId == null) return;
        synchronized (ASSEMBLERS) {
            ASSEMBLERS.remove(playerId);
        }
    }

    private static void sendEntryTo(ServerPlayer player, Entry entry) {
        try {
            List<ServerSharedRoutePacket> packets = ServerSharedRoutePacket.split(
                    entry.goalSetId(), entry.fingerprint(), entry.summary());
            for (ServerSharedRoutePacket part : packets) {
                AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), part);
            }
        } catch (RuntimeException bad) {
            LOGGER.warn("[minesystem] could not push shared pack route '{}' to {}: {}",
                    entry.goalSetId(), player.getName().getString(), bad.toString());
        }
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        entries.clear();
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) return;
            JsonObject root = parsed.getAsJsonObject();
            if (!root.has("version") || root.get("version").getAsInt() != FORMAT_VERSION) return;
            if (!root.has("routes") || !root.get("routes").isJsonObject()) return;
            for (Map.Entry<String, JsonElement> item : root.getAsJsonObject("routes").entrySet()) {
                if (item.getKey().isBlank() || !item.getValue().isJsonObject()) continue;
                JsonObject obj = item.getValue().getAsJsonObject();
                String fp = obj.has("fingerprint") && obj.get("fingerprint").isJsonPrimitive()
                        ? obj.get("fingerprint").getAsString() : "";
                String sum = obj.has("summary") && obj.get("summary").isJsonPrimitive()
                        ? obj.get("summary").getAsString() : "";
                if (!fp.isBlank() && !sum.isBlank() && sum.length() <= PackRouteDraft.MAX_RENDERED_SUMMARY) {
                    entries.put(item.getKey(), new Entry(item.getKey(), fp, sum));
                }
            }
        } catch (Exception unreadable) {
            LOGGER.warn("[minesystem] shared-pack-routes.json unreadable ({}), starting empty",
                    unreadable.getClass().getSimpleName());
        }
    }

    private void persist() throws IOException {
        File parent = file.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())) {
            throw new IOException("cannot create shared-pack-routes directory");
        }
        JsonObject root = new JsonObject();
        root.addProperty("version", FORMAT_VERSION);
        JsonObject routes = new JsonObject();
        for (Entry entry : entries.values()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("fingerprint", entry.fingerprint());
            obj.addProperty("summary", entry.summary());
            routes.add(entry.goalSetId(), obj);
        }
        root.add("routes", routes);
        File temp = new File(file.getPath() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.writeString(temp.toPath(), root.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
