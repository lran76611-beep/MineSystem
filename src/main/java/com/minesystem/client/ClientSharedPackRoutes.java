package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteStore;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.net.AisysNetwork;
import com.minesystem.net.ClientRouteSharePacket;
import com.minesystem.net.RouteTransferAssembler;
import com.minesystem.net.ServerSharedRoutePacket;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Client-side cache and uploader for server-shared pack routes on the current connection.
 *
 * <p>Cleared on disconnect so one server's shared route never leaks into another world. Whenever a
 * shared route arrives from the server or a companion slot becomes active on this server, a slot
 * that has no fresh matching local route (and is not paused) adopts it into {@link PackRouteStore}
 * immediately without starting LLM route analysis.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientSharedPackRoutes {

    private static final Logger LOGGER = LogUtils.getLogger();

    private record SharedEntry(String goalSetId, String fingerprint, String summary) { }

    private static final RouteTransferAssembler ASSEMBLER = new RouteTransferAssembler();
    private static final Map<String, SharedEntry> CACHED = new LinkedHashMap<>();

    private ClientSharedPackRoutes() {
    }

    public static synchronized void reset() {
        ASSEMBLER.reset();
        CACHED.clear();
    }

    public static void accept(ServerSharedRoutePacket packet) {
        if (packet == null) return;
        RouteTransferAssembler.CompletedRoute completed;
        synchronized (ClientSharedPackRoutes.class) {
            completed = ASSEMBLER.accept(packet.transfer(), packet.goalSetId(), packet.fingerprint(),
                    packet.index(), packet.total(), packet.part(), packet.totalBytes());
            if (completed == null) return;
            CACHED.put(completed.goalSetId(),
                    new SharedEntry(completed.goalSetId(), completed.fingerprint(), completed.summary()));
        }
        LOGGER.info("[minesystem] received shared pack route from server for '{}' ({} chars)",
                completed.goalSetId(), completed.summary().length());
        applyToActiveCompanion();
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft != null && minecraft.screen instanceof AisysGoalsScreen screen) {
                screen.refreshProgress();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Adopts any matching server-pushed route onto the currently active companion slot. */
    public static void applyToActiveCompanion() {
        try {
            if (Minecraft.getInstance() == null) return;
            CompanionContext context = AisysMod.companion();
            if (context != null && context.isActivated() && context.state() != null) {
                applyToState(context.state());
            }
        } catch (Throwable ignored) {
        }
    }

    /** Resolves the state's active GoalSet and adopts a matching cached server route if eligible. */
    public static boolean applyToState(CompanionState state) {
        if (state == null || state.isReadOnly()) return false;
        String goalSetId = state.goals() == null ? "" : state.goals().goalSetId;
        GoalSet set = (goalSetId == null || goalSetId.isBlank())
                ? GoalRegistry.get(null)
                : GoalRegistry.find(goalSetId);
        return applyToState(state, set);
    }

    /** Explicit-GoalSet seam for deterministic headless tests and live adoption. */
    public static boolean applyToState(CompanionState state, GoalSet set) {
        if (state == null || state.isReadOnly() || set == null || set.id == null || set.id.isBlank()) {
            return false;
        }
        SharedEntry shared;
        synchronized (ClientSharedPackRoutes.class) {
            shared = CACHED.get(set.id);
        }
        if (shared == null || shared.summary().isBlank()
                || !PackRouteTool.matchesSaved(set, shared.fingerprint())) {
            return false;
        }
        try {
            PackRouteStore store = PackRouteTool.store(state);
            PackRouteStore.Snapshot snapshot = store.snapshot();
            if (snapshot.paused()) return false;
            if (!snapshot.summary().isBlank()
                    && (snapshot.fingerprint().equals(shared.fingerprint())
                    || PackRouteTool.matchesSaved(set, snapshot.fingerprint()))) {
                return false;
            }
            return store.update(snapshot.revision(), shared.summary(), shared.fingerprint(), false);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("[minesystem] could not adopt shared pack route for '{}': {}",
                    set.id, failure.toString());
            return false;
        }
    }

    /** Called after local LLM route analysis finishes saving a route. */
    public static void onLocalRouteAnalyzed(CompanionState state, String goalSetId,
                                            String fingerprint, String summary) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean remoteDedicated = ClientQuestMirror.serverPresent()
                && (minecraft == null || minecraft.getSingleplayerServer() == null);
        uploadIfNeeded(goalSetId, fingerprint, summary, remoteDedicated,
                packet -> AisysNetwork.CHANNEL_INSTANCE.sendToServer(packet));
    }

    /** Pure upload gate & chunker for both runtime C2S upload and unit tests. */
    public static boolean uploadIfNeeded(String goalSetId, String fingerprint, String summary,
                                         boolean remoteDedicated, Consumer<ClientRouteSharePacket> sender) {
        if (!remoteDedicated || sender == null || goalSetId == null || goalSetId.isBlank()
                || fingerprint == null || fingerprint.isBlank()
                || summary == null || summary.isBlank()) {
            return false;
        }
        synchronized (ClientSharedPackRoutes.class) {
            SharedEntry existing = CACHED.get(goalSetId.trim());
            if (existing != null && fingerprint.trim().equals(existing.fingerprint())) {
                return false;
            }
        }
        try {
            List<ClientRouteSharePacket> packets = ClientRouteSharePacket.split(goalSetId, fingerprint, summary);
            for (ClientRouteSharePacket packet : packets) {
                sender.accept(packet);
            }
            synchronized (ClientSharedPackRoutes.class) {
                CACHED.put(goalSetId.trim(), new SharedEntry(goalSetId.trim(), fingerprint.trim(), summary));
            }
            LOGGER.info("[minesystem] uploaded analyzed pack route '{}' ({} fragments) to server",
                    goalSetId, packets.size());
            return true;
        } catch (RuntimeException failure) {
            LOGGER.warn("[minesystem] could not upload analyzed pack route '{}': {}",
                    goalSetId, failure.toString());
            return false;
        }
    }
}
