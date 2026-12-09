package com.minesystem.state;

import com.minesystem.chat.ChatStore;
import com.minesystem.tasks.QuestStore;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.util.Objects;

/**
 * Keeps the world-scoped parts of the companion pointed at the world the player is
 * actually in, and reloads them when that changes.
 *
 * <p>This exists because the per-world chat log and goal progress are stateful, so
 * they cannot be created once at startup the way the global affinity can. The
 * rebind is driven from the client tick, which is also where "entered a world"
 * first becomes observable.
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionContext {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String FALLBACK_KEY = "default";

    private final File configDir;
    private String currentKey;
    private String migratedLegacyKey;
    private boolean waitingForIdentity;
    private CompanionSlots slots;
    private CompanionState state;
    private ChatStore chatStore;

    public CompanionContext() {
        this(FMLPaths.CONFIGDIR.get().toFile());
    }

    /** Test seam: the config directory, so slot switching can be exercised headlessly. */
    CompanionContext(File configDir) {
        this.configDir = configDir;
    }

    /** Reloads if the player has moved to a different world. Returns true if reloaded. */
    public synchronized boolean refresh() {
        boolean allowLegacyMigration = !Boolean.FALSE.equals(
                com.minesystem.client.ClientQuestMirror.serverPlayerLinked());
        return refresh(worldKey(), allowLegacyMigration);
    }

    /** World identity seam for exercising cross-world transitions without a client. */
    synchronized boolean refresh(String key) {
        return refresh(key, true);
    }

    /** World identity seam with explicit control over whether a pre-UUID remote save may be adopted. */
    synchronized boolean refresh(String key, boolean allowLegacyMigration) {
        if (key == null) {
            if (waitingForIdentity && currentKey == null && slots == null && state == null
                    && chatStore != null && chatStore.file() == null) {
                return false;
            }
            waitingForIdentity = true;
            currentKey = null;
            migratedLegacyKey = null;
            slots = null;
            loadActiveSlot();
            return true;
        }
        waitingForIdentity = false;
        if (Objects.equals(key, currentKey) && state != null) return false;

        com.minesystem.activity.ActivityHistoryController.end();
        boolean migrated = allowLegacyMigration && WorldMigration.migrateRemoteSaveForKey(configDir, key);
        currentKey = key;
        migratedLegacyKey = migrated ? key : null;
        slots = CompanionSlots.open(configDir, key);
        loadActiveSlot();
        return true;
    }

    /** True when the current binding adopted a pre-UUID legacy remote save on this join. */
    public synchronized boolean migratedLegacyFor(String worldKey) {
        return worldKey != null && Objects.equals(worldKey, migratedLegacyKey);
    }

    /** (Re)loads the state and chat store of the currently active slot. */
    private void loadActiveSlot() {
        com.minesystem.activity.ActivityHistoryController.end();
        CompanionSlot slot = slots == null ? null : slots.active();
        if (slot == null) {
            // Fail closed: consumers must detach from the departing world even if disk creation
            // failed. A null state makes the next refresh retry; the empty store writes nowhere.
            state = null;
            if (chatStore == null || chatStore.file() != null) chatStore = new ChatStore(null);
            return;
        }
        state = CompanionState.load(slot.dir());
        chatStore = new ChatStore(ChatStore.logFileFor(slot.dir()));
        if (slots != null && slots.isActivated()) {
            com.minesystem.client.ClientSharedPackRoutes.applyToState(state);
        }
        LOGGER.info("[minesystem] companion bound to world '{}' slot '{}' (persona={}, affinity={})",
                currentKey, slot.id(), state.personaId(), state.affinity().snapshot());
    }

    /**
     * True once the player has chosen a persona and a slot for this save. Every
     * surface of the mod is closed until then - there is no relationship yet, so
     * there is nothing to talk to and nothing to show.
     */
    public synchronized boolean isActivated() {
        CompanionSlots current = slots();
        return current != null && current.isActivated();
    }

    /**
     * Brings the companion online on a slot: records the choice and loads it.
     * Returns true when the active slot changed.
     */
    public synchronized boolean activate(String slotId) {
        CompanionSlots current = slots();
        if (current == null || current.find(slotId) == null
                || current.personaOf(current.find(slotId)) == null) return false;
        current.activate(slotId);
        loadActiveSlot();
        return true;
    }

    /**
     * Switches to another slot of the current save: loads its state and chat log
     * and remembers the choice. Returns true when the active slot changed.
     */
    public synchronized boolean switchSlot(String slotId) {
        if (slots == null) refresh();
        if (slots == null || slots.find(slotId) == null
                || slots.personaOf(slots.find(slotId)) == null) return false;
        if (slots.active() != null && slotId.equals(slots.active().id())) return false;
        slots.activate(slotId);
        loadActiveSlot();
        return true;
    }
    /** Takes the current companion offline while retaining the slot for later re-entry. */
    public synchronized void deactivate() {
        com.minesystem.activity.ActivityHistoryController.end();
        if (slots != null) slots.deactivate();
    }

    /** The slots of the current save, or null before a world is bound. */
    public synchronized CompanionSlots slots() {
        if (slots == null && !waitingForIdentity) refresh();
        return slots;
    }

    /** The folder the active slot stores its files in, or null when unbound. */
    public synchronized File slotDir() {
        CompanionSlots current = slots();
        CompanionSlot slot = current == null ? null : current.active();
        return slot == null ? null : slot.dir();
    }

    /** Local player's authoritative UUID from the active client world, or empty before spawn. */
    public static String clientPlayerUuid(Minecraft minecraft) {
        if (minecraft == null || minecraft.player == null || minecraft.player.getUUID() == null) {
            return "";
        }
        return minecraft.player.getUUID().toString().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Stable, filesystem-safe key identifying the current world or server. Lives
     * here because this is the one place already reading Minecraft client state
     * when it needs to.
     */
    public static String worldKey() {
        return QuestStore.onClientThread(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.getSingleplayerServer() != null) {
                return WorldCompanionCleanup.singleplayerKey(minecraft.getSingleplayerServer()
                        .getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT));
            }
            if (minecraft.getCurrentServer() != null && minecraft.getCurrentServer().ip != null) {
                String ip = minecraft.getCurrentServer().ip;
                boolean modded = com.minesystem.client.ClientQuestMirror.remoteModPresent(minecraft);
                String playerUuid = clientPlayerUuid(minecraft);
                return WorldKeys.remote(ip, com.minesystem.client.ClientQuestMirror.worldIdentity(),
                        playerUuid, modded);
            }
            return FALLBACK_KEY;
        }, FALLBACK_KEY);
    }


    public synchronized CompanionState state() {
        if (state == null && !waitingForIdentity) refresh();
        return state;
    }

    public synchronized ChatStore chatStore() {
        if (chatStore == null && !waitingForIdentity) refresh();
        return chatStore;
    }

    /** Invalidates only the deleted world's binding, including same-path recreation in this session. */
    public synchronized boolean forgetDeletedWorld(java.nio.file.Path world) {
        if (world == null || !Objects.equals(currentKey, WorldCompanionCleanup.singleplayerKey(world))) return false;
        com.minesystem.activity.ActivityHistoryController.end();
        waitingForIdentity = false;
        currentKey = null;
        migratedLegacyKey = null;
        slots = null;
        state = null;
        chatStore = new ChatStore(null);
        return true;
    }

    /** The world key the current binding was made under. */
    public synchronized String boundWorldKey() {
        return currentKey;
    }
}
