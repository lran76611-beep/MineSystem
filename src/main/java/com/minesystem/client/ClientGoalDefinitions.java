package com.minesystem.client;

import com.minesystem.goals.GoalRegistry;
import com.minesystem.net.GoalDefinitionAssembler;
import com.minesystem.net.GoalDefinitionPacket;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The goal definitions a server pushed for this connection.
 *
 * <p>A dedicated server is the only side that can read the pack's quest files, so a client that
 * reads its own config folder has no goals at all there: the whole-page analysis reports "no
 * current goal graph", progress is dropped by the goal mirror, and the tracker has nothing to
 * track. The server therefore sends the documents it loaded and this is where they land.
 *
 * <p>The set is published only when the server says it has finished, so the registry never holds
 * half a roadmap. It is dropped on disconnect: the definitions belong to that server, and keeping
 * them would let one world's roadmap answer for the next one.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientGoalDefinitions {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final GoalDefinitionAssembler ASSEMBLER = new GoalDefinitionAssembler();
    private static final Map<String, String> DOCUMENTS = new LinkedHashMap<>();
    private static boolean received;

    private ClientGoalDefinitions() {
    }

    /** One fragment (or the end marker) of the server's definition set. */
    public static void accept(GoalDefinitionPacket packet) {
        GoalDefinitionAssembler.Result result = ASSEMBLER.accept(packet);
        if (result.end()) {
            publish();
            return;
        }
        if (!result.complete()) return;
        DOCUMENTS.put(result.fileName(), result.json());
    }

    /** True once the server for this connection has sent its set, empty or not. */
    public static boolean received() {
        return received;
    }

    /** Called on leaving a world, so the next server answers for itself. */
    public static void reset() {
        ASSEMBLER.reset();
        DOCUMENTS.clear();
        received = false;
        GoalRegistry.clearInjected();
    }

    private static void publish() {
        GoalRegistry.inject(Map.copyOf(DOCUMENTS));
        received = true;
        LOGGER.info("[minesystem] goal definitions from the server: {}", DOCUMENTS.keySet());
        ClientSharedPackRoutes.applyToActiveCompanion();
        // Progress that arrived before the definition could not be matched to a set; it can now.
        ClientGoalMirror.retryPendingAfterDefinitions();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.screen instanceof AisysGoalsScreen screen) screen.refreshProgress();
    }
}
