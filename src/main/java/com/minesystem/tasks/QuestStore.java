package com.minesystem.tasks;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.HashSet;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.Set;
import java.util.function.Supplier;
/**
 * Quest persistence, scoped to the world/server the client is currently in.
 *
 * <p>Definitions and progress are cached per active companion slot for offline display.
 * Completion, inventory consumption and rewards belong to the server; local reads and
 * completion requests must not manufacture settlement or relationship evidence.
 */
@OnlyIn(Dist.CLIENT)
public final class QuestStore {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    private static final String FALLBACK_KEY = "default";

    /** The store for the active slot, kept between calls; see {@link #forCurrentWorld}. */
    private static QuestStore cached;

    private final File file;
    private final File removedHistoryFile;
    private final File dir;
    private final File readWatermarkFile;
    private final List<Quest> quests;
    private final List<Quest> removedHistory;
    private long readThrough;
    private boolean readWatermarkLoaded;
    private boolean serverSnapshotReceived;
    private final File trackedTaskFile;
    private final Map<String, Quest> questsById = new HashMap<>();
    private final Map<String, Long> taskTokens = new HashMap<>();
    private long nextTaskToken = 1L;
    private final Set<String> serverSettledTaskIds = new HashSet<>();
    private String trackedTaskId;
    private boolean trackingPaused;
    private boolean trackingPersistenceError;
    /** Changes only when the selected task's display projection may have changed. */
    private long taskRevision;
    private QuestStore(File dir, File file, File removedHistoryFile,
                       List<Quest> quests, List<Quest> removedHistory) {
        this.dir = dir;
        this.file = file;
        this.removedHistoryFile = removedHistoryFile;
        this.readWatermarkFile = readMarkerFor(dir);
        this.trackedTaskFile = new File(dir, "tracked-task.json");
        this.quests = quests;
        this.removedHistory = removedHistory;
        rebuildQuestIndex();
        loadTrackedTaskPreference();
    }

    /** The saved task choice; only explicit actions or server lifecycle events change it. */
    public synchronized String trackedTaskId() {
        return trackedTaskId;
    }

    /** Whether the player locally paused automatic HUD task selection. */
    public synchronized boolean trackingPaused() {
        return trackingPaused;
    }

    /** The selected task from this store, resolved without reading disk or scanning history. */
    public synchronized Quest trackedTask() {
        return trackedTaskId == null ? null : questsById.get(trackedTaskId);
    }

    /** True only for settlement observed in an authoritative server snapshot. */
    public synchronized boolean isServerSettled(Quest quest) {
        return quest != null && quest.id != null && quest.doneAt > 0L
                && questsById.get(quest.id) == quest && serverSettledTaskIds.contains(quest.id);
    }

    /** O(1) stamp for HUD consumers to avoid rescanning the selected quest every frame. */
    public synchronized long taskRevision() {
        return taskRevision;
    }

    private void markTaskChanged() {
        taskRevision++;
    }

    /** Stable token for a task object as rendered into a document. */
    public synchronized long taskToken(Quest quest) {
        if (quest == null || quest.id == null || questsById.get(quest.id) != quest) return -1L;
        Long token = taskTokens.get(quest.id);
        return token == null ? -1L : token;
    }

    /** Rejects DOM actions rendered for a replaced task, even when its id was reused. */
    public synchronized boolean matchesTask(String id, long token) {
        return id != null && token > 0L && questsById.containsKey(id)
                && java.util.Objects.equals(taskTokens.get(id), token);
    }

    public enum TrackingResult { TRACKED, UNTRACKED, STALE, NOT_TRACKABLE, PERSISTENCE_FAILED }

    /** Explicitly selects or unselects one exact active task, persisting before changing memory. */
    public synchronized TrackingResult toggleTrackedTask(String id, long expectedToken) {
        if (!matchesTask(id, expectedToken)) return TrackingResult.STALE;
        Quest quest = questsById.get(id);
        if (id.equals(trackedTaskId)) {
            if (!persistTrackedTask(null, true)) return TrackingResult.PERSISTENCE_FAILED;
            trackedTaskId = null;
            trackingPaused = true;
            markTaskChanged();
            return TrackingResult.UNTRACKED;
        }
        if (!isTrackable(quest)) return TrackingResult.NOT_TRACKABLE;
        if (!persistTrackedTask(id, false)) return TrackingResult.PERSISTENCE_FAILED;
        trackedTaskId = id;
        trackingPaused = false;
        markTaskChanged();
        return TrackingResult.TRACKED;
    }

    /** Explicitly selects an exact active task without toggle semantics. */
    public synchronized boolean selectTrackedTask(String id, long expectedToken) {
        if (!matchesTask(id, expectedToken)) return false;
        Quest quest = questsById.get(id);
        if (!isExplicitlyTrackable(quest)) return false;
        // Retry even an idempotent choice so a prior or external persistence failure is reported.
        if (!persistTrackedTask(id, false)) return false;
        boolean changed = !id.equals(trackedTaskId) || trackingPaused;
        trackedTaskId = id;
        trackingPaused = false;
        if (changed) markTaskChanged();
        return true;
    }

    /** Whether the most recent preference read/write/clear failed. */
    public synchronized boolean trackingPersistenceError() {
        return trackingPersistenceError;
    }

    private void rebuildQuestIndex() {
        questsById.clear();
        taskTokens.clear();
        for (Quest quest : quests) {
            if (quest == null || quest.id == null || questsById.containsKey(quest.id)) continue;
            questsById.put(quest.id, quest);
            taskTokens.put(quest.id, nextTaskToken++);
        }
    }

    private boolean persistTrackedTask(String id, boolean paused) {
        Path temporary = null;
        try {
            if (id == null && !paused) Files.deleteIfExists(trackedTaskFile.toPath());
            else {
                JsonObject root = new JsonObject();
                if (id != null) root.addProperty("taskId", id);
                root.addProperty("paused", paused);
                temporary = Files.createTempFile(dir.toPath(), "tracked-task-", ".tmp");
                Files.writeString(temporary, root.toString(), StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, trackedTaskFile.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                    Files.move(temporary, trackedTaskFile.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                temporary = null;
            }
            trackingPersistenceError = false;
            return true;
        } catch (Exception e) {
            trackingPersistenceError = true;
            LOGGER.warn("[minesystem] failed to persist selected task in {}: {}",
                    trackedTaskFile, e.toString());
            return false;
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (Exception ignored) { }
            }
        }
    }

    private void loadTrackedTaskPreference() {
        if (!trackedTaskFile.isFile()) return;
        try {
            JsonObject root = JsonParser.parseString(
                    Files.readString(trackedTaskFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            trackingPaused = root.has("paused") && root.get("paused").getAsBoolean();
            if (trackingPaused) return;
            String wanted = root.has("taskId") && !root.get("taskId").isJsonNull()
                    ? root.get("taskId").getAsString() : null;
            Quest quest = wanted == null || wanted.isBlank() ? null : questsById.get(wanted);
            if (isTrackable(quest)) {
                trackedTaskId = wanted;
                return;
            }
            persistTrackedTask(null, false);
        } catch (Exception e) {
            trackingPersistenceError = true;
            LOGGER.warn("[minesystem] failed to read selected task in {}: {}",
                    trackedTaskFile, e.toString());
            persistTrackedTask(null, false);
        }
    }

    private void clearInvalidTrackedTask() {
        if (trackedTaskId == null) return;
        Quest selected = questsById.get(trackedTaskId);
        if (isTrackable(selected)) return;
        trackedTaskId = null;
        markTaskChanged();
        persistTrackedTask(null, trackingPaused);
    }

    private boolean isTrackable(Quest quest) {
        return quest != null && quest.id != null && !quest.id.isBlank()
                && !quest.isAbandoned() && quest.doneAt <= 0L && !quest.steps.isEmpty()
                && quest.unlockedBy(quests);
    }

    private boolean isExplicitlyTrackable(Quest quest) {
        return isTrackable(quest) && !Quest.DONE.equals(quest.status())
                && !serverSettledTaskIds.contains(quest.id);
    }

    /** Server snapshots alone may fill an empty selection; reads and local guesses cannot. */
    private void continueTrackingFromServer() {
        clearInvalidTrackedTask();
        if (trackingPaused || trackedTaskId != null) return;
        Quest next = quests.stream().filter(this::isTrackable)
                .min(java.util.Comparator.comparingLong((Quest quest) -> quest.createdAt)
                        .thenComparing(quest -> quest.id)).orElse(null);
        if (next != null && persistTrackedTask(next.id, false)) {
            trackedTaskId = next.id;
            markTaskChanged();
        }
    }


    /**
     * The store for the slot the client currently has active: quests belong to a slot, next
     * to its affinity and conversation, so switching slots switches them too.
     *
     * <p>Cached, because the detection engine asks for it every second. Reading the file each
     * time would be a disk hit per tick for a list that only this class ever writes.
     */
    public static synchronized QuestStore forCurrentWorld() {
        File slotDir = com.minesystem.AisysMod.companion() == null
                ? null : com.minesystem.AisysMod.companion().slotDir();
        return forSlot(slotDir, slotDir == null ? fallbackDirectory() : slotDir);
    }

    /** Pure slot-bound snapshot: no fallback, directory creation, line merge or preference repair. */
    public static synchronized List<Quest> referenceSnapshot(File slotDir) {
        java.util.Objects.requireNonNull(slotDir, "A bound slot is required");
        List<Quest> source;
        if (cached != null && sameDir(cached.dir, slotDir)) {
            synchronized (cached) { source = cached.list(); }
        } else {
            File file = new File(slotDir, "quests.json");
            if (!file.exists()) return List.of();
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
                if (!parsed.isJsonArray()) throw new IllegalArgumentException();
                source = new ArrayList<>();
                for (JsonElement element : parsed.getAsJsonArray()) {
                    Quest quest = GSON.fromJson(element, Quest.class);
                    if (quest == null || quest.id == null || quest.id.isBlank()) throw new IllegalArgumentException();
                    // A snapshot is read the same way the store reads the file: same kinds on screen.
                    migrateStepTypes(quest);
                    source.add(quest);
                }
            } catch (Exception unavailable) {
                throw new IllegalStateException("Task reference catalogue is unavailable");
            }
        }
        List<Quest> snapshots = new ArrayList<>();
        for (Quest quest : source) if (quest != null) snapshots.add(GSON.fromJson(GSON.toJsonTree(quest), Quest.class));
        return List.copyOf(snapshots);
    }

    /** Resolve the fallback before comparing cache ownership, including while unbound. */
    static synchronized QuestStore forSlot(File slotDir, File fallbackDir) {
        File directory = slotDir == null ? java.util.Objects.requireNonNull(fallbackDir) : slotDir;
        if (cached != null && sameDir(cached.dir, directory)) return cached;
        cached = load(directory);
        // Quests that came from a pack's line are refreshed here rather than at load, so a
        // slot switch and a fresh start both pick up whatever the files now say.
        cached.mergeLines();
        cached.ensureReadWatermark();
        // The pack's own record of what the player has already done is NOT applied here. It used to
        // be, and it must not be now: the server adopts that history into the ledger it pays from,
        // and if the client also adopted it into its local copy the two could disagree - the client
        // showing a reward as already given while the server still considers it owed. One adoption,
        // on the side that owns the answer.
        return cached;
    }

    /** True when a quest of this id exists locally. */
    public synchronized boolean has(String id) {
        return get(id) != null;
    }

    /** Drops the cached store, so the next call reloads from disk. */
    public static synchronized void invalidate() {
        cached = null;
    }

    private static boolean sameDir(File a, File b) {
        if (a == null || b == null) return a == b;
        return a.getAbsolutePath().equals(b.getAbsolutePath());
    }

    /**
     * Replaces the stored quests with the server's set.
     *
     * <p>The server owns quests, so when it sends its set the client's copy becomes that set -
     * otherwise the two would drift and the drift would surface as a reward the server refuses to
     * pay with nothing on screen to explain it. The local file is still written, but as a cache:
     * the pages and the agent read it while offline, and the next sync overrules it.
     */
    public synchronized void replaceFromServer(List<Quest> fromServer) {
        if (fromServer == null) return;
        Set<String> incomingIds = new java.util.HashSet<>();
        for (Quest quest : fromServer) {
            if (quest != null && quest.id != null) incomingIds.add(quest.id);
        }

        Map<String, Quest> archived = new LinkedHashMap<>();
        for (Quest quest : removedHistory) {
            if (quest != null && quest.id != null && !incomingIds.contains(quest.id))
                archived.put(quest.id, quest);
        }
        for (Quest quest : quests) {
            if (quest != null && quest.id != null && !incomingIds.contains(quest.id))
                archived.putIfAbsent(quest.id, quest);
        }
        List<Quest> nextHistory = new ArrayList<>(archived.values());
        boolean historyChanged = !removedHistory.equals(nextHistory);
        removedHistory.clear();
        removedHistory.addAll(nextHistory);

        quests.clear();
        quests.addAll(fromServer);
        rebuildQuestIndex();
        serverSnapshotReceived = true;
        serverSettledTaskIds.clear();
        for (Quest quest : quests) {
            if (quest != null && quest.id != null && quest.doneAt > 0L && !quest.isAbandoned())
                serverSettledTaskIds.add(quest.id);
        }
        continueTrackingFromServer();
        markTaskChanged();
        save();
        if (historyChanged) saveRemovedHistory();
    }

    /** Disk caches alone must never produce a current reward reminder. */
    public synchronized String pendingRewardContext() {
        return PendingRewardContext.describe(quests, serverSnapshotReceived);
    }

    private static File fallbackDirectory() {
        return new File(FMLPaths.CONFIGDIR.get().toFile(), "minesystem/quests");
    }

    public static synchronized QuestStore load(File slotDir) {
        if (slotDir == null) slotDir = fallbackDirectory();
        if (!slotDir.exists() && !slotDir.mkdirs()) {
            LOGGER.warn("[minesystem] could not create quest dir {}", slotDir);
        }
        File file = new File(slotDir, "quests.json");
        File removedHistoryFile = new File(slotDir, "removed-quests.json");
        List<Quest> quests = new ArrayList<>();
        List<Quest> removedHistory = new ArrayList<>();
        boolean questsMigrated = readQuests(file, quests);
        boolean historyMigrated = readQuests(removedHistoryFile, removedHistory);
        QuestStore store = new QuestStore(slotDir, file, removedHistoryFile, quests, removedHistory);
        // An older file wrote some steps as craft or smelt, which a player who already owns the
        // items can never finish. They were converted on read, so write the file back at once:
        // what is on disk then matches what the player is shown, and the next load has nothing to
        // convert. The same write the store already does after any other change.
        if (questsMigrated) store.save();
        if (historyMigrated) store.saveRemovedHistory();
        return store;
    }

    /**
     * Reads one quest file into {@code into}, converting step kinds that an older version stored
     * as a gameplay counter (see {@link Step#storedType}).
     *
     * @return true when a step kind had to be migrated
     */
    private static boolean readQuests(File file, List<Quest> into) {
        boolean migrated = false;
        if (file.isFile()) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
                if (parsed.isJsonArray()) {
                    for (JsonElement element : parsed.getAsJsonArray()) {
                        try {
                            Quest quest = GSON.fromJson(element, Quest.class);
                            if (quest != null && quest.id != null) {
                                if (quest.steps == null) quest.steps = new ArrayList<>();
                                if (quest.requires == null) quest.requires = new ArrayList<>();
                                if (quest.rewards == null) quest.rewards = new ArrayList<>();
                                migrated |= migrateStepTypes(quest);
                                into.add(quest);
                            }
                        } catch (Exception bad) {
                            LOGGER.warn("[minesystem] skipping malformed quest entry in {}", file);
                        }
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read {}: {}", file, e.toString());
            }
        }
        return migrated;
    }

    /**
     * Rewrites step kinds that only a gameplay event could credit into {@code collect}, keeping
     * everything the player has already earned.
     *
     * <p>{@code craft} and {@code smelt} count crafting and smelting events, so a step written that
     * way stays at 0 for a player who already owns the items or got them another way, while the
     * quest book it mirrors only asks for having them (see {@link Step#storedType}). Only the kind
     * changes: status, progress and the timestamps are left exactly as they were, so a finished
     * step stays finished.
     *
     * <p>The server ledger applies the same rule ({@link Step#migrateStoredTypes}) to the custom
     * quests it keeps, so both sides agree on the kind progress is checked against.
     *
     * @return true when a kind changed
     */
    private static boolean migrateStepTypes(Quest quest) {
        return quest != null && Step.migrateStoredTypes(quest.steps);
    }

    /**
     * Refreshes the quests that come from a line, keeping the progress they had.
     *
     * <p>A line is a file the pack owns, so it is re-read rather than remembered: a fix to a
     * typo, a rebalanced amount, a reward that was wrong - all of it applies on the next load.
     * What must not be re-read is the player's progress, so everything earned is carried over by
     * id ({@link Quest#carryProgressFrom}), and quests the line no longer defines are dropped.
     *
     * <p>Only line quests are touched. A quest the companion wrote is the player's own work and
     * stays exactly where it is.
     *
     * @return true when the stored list changed
     */
    private synchronized boolean mergeLines() {
        Map<String, Quest> previous = new LinkedHashMap<>();
        List<Quest> kept = new ArrayList<>();
        for (Quest quest : quests) {
            if (QuestLine.isFromLine(quest)) previous.put(quest.id, quest);
            else kept.add(quest);
        }

        List<Quest> fromLines = new ArrayList<>();
        for (QuestLine line : QuestLines.all().values()) {
            for (Quest quest : line.namespaced()) {
                quest.carryProgressFrom(previous.get(quest.id));
                fromLines.add(quest);
            }
        }

        boolean changed = fromLines.size() != previous.size();
        if (!changed) {
            for (Quest quest : fromLines) {
                // A re-read copy always differs in identity, so identity is not the test:
                // whether the line still describes the same quests is.
                changed = !previous.containsKey(quest.id);
                if (changed) break;
            }
        }

        quests.clear();
        quests.addAll(kept);
        quests.addAll(fromLines);
        rebuildQuestIndex();
        serverSettledTaskIds.removeIf(id -> {
            Quest current = questsById.get(id);
            return current == null || current.doneAt <= 0L || current.isAbandoned();
        });
        clearInvalidTrackedTask();

        markTaskChanged();
        // Written back whenever a line is present: the file then reflects what is actually
        // being played, which is what the pages and the tools read.
        if (!fromLines.isEmpty() || changed) save();
        return changed;
    }

    /** Re-reads the quest lines; used when the pack's files may have changed. */
    public synchronized void refreshLines() {
        QuestLines.invalidate();
        mergeLines();
    }

    public synchronized void save() {
        try {
            JsonArray array = new JsonArray();
            for (Quest quest : quests) array.add(quest.toJson());
            Files.writeString(file.toPath(), GSON.toJson(array), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] failed to write {}: {}", file, e.toString());
        }
    }

    /** Writes removed server tasks to a separate history cache instead of discarding them. */
    private synchronized void saveRemovedHistory() {
        try {
            JsonArray array = new JsonArray();
            for (Quest quest : removedHistory) array.add(quest.toJson());
            Files.writeString(removedHistoryFile.toPath(), GSON.toJson(array), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] failed to write removed quest history {}: {}",
                    removedHistoryFile, e.toString());
        }
    }


    public synchronized List<Quest> list() {
        return new ArrayList<>(quests);
    }
    /** Number of quests created after the player's last visit to the quest board. */
    public synchronized int unreadCount() {
        ensureReadWatermark();
        int count = 0;
        for (Quest quest : quests) {
            if (quest.createdAt > readThrough) count++;
        }
        return count;
    }

    /** Marks all quests currently in the board as read. */
    public synchronized void markRead() {
        ensureReadWatermark();
        long newest = Math.max(System.currentTimeMillis(), newestCreatedAt());
        if (newest <= readThrough) return;
        readThrough = newest;
        saveReadWatermark();
    }


    public synchronized Quest get(String id) {
        return id == null ? null : questsById.get(id);
    }

    /** Inserts or replaces by id. */
    public synchronized void put(Quest quest) {
        if (quest == null || quest.id == null) return;
        quests.removeIf(existing -> quest.id.equals(existing.id));
        quests.add(quest);
        questsById.put(quest.id, quest);
        serverSettledTaskIds.remove(quest.id);
        taskTokens.put(quest.id, nextTaskToken++);
        clearInvalidTrackedTask();
        markTaskChanged();
    }

    public synchronized boolean remove(String id) {
        if (id == null) return false;
        boolean removed = quests.removeIf(quest -> id.equals(quest.id));
        if (removed) {
            questsById.remove(id);
            taskTokens.remove(id);
            serverSettledTaskIds.remove(id);
            clearInvalidTrackedTask();
            markTaskChanged();
        }
        return removed;
    }

    /**
     * Recorded progress for a step, or -1 when the step is not tracked at all.
     *
     * <p>This used to count the inventory on the spot, which was only ever right for collect
     * steps and could not express a kill count. The engine records progress as it is detected
     * (see {@code StepTracker}), and this reads what it recorded.
     */
    public int progressOf(Step step) {
        if (step == null || !step.isTracked()) return -1;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, step.progress));
    }

    /** Records progress for a step and returns true when the value changed. */
    public synchronized boolean setProgress(Step step, long progress) {
        if (step == null || step.isDone()) return false;
        long next = Math.max(0L, progress);
        if (next == step.progress) return false;
        if (step.progress <= 0 && next > 0) step.startedAt = System.currentTimeMillis();
        step.progress = next;
        markTaskChanged();
        return true;
    }

    /** Records one quest completion in the client relationship ledger. */
    public static com.minesystem.affinity.AffinityPolicy.Result recordCompletionEvidence(
            com.minesystem.state.CompanionState state, Quest quest) {
        if (state == null || quest == null) {
            return new com.minesystem.affinity.AffinityPolicy.Result(
                    com.minesystem.affinity.AffinityPolicy.Status.UNAVAILABLE,
                    0, 0, 0, "state unavailable");
        }
        if (quest.ftbMirroredCompletion) {
            int current = state.affinity().get(com.minesystem.affinity.Affinity.TRUST);
            return new com.minesystem.affinity.AffinityPolicy.Result(
                    com.minesystem.affinity.AffinityPolicy.Status.NO_CHANGE, 0, current, current,
                    "shared FTB completion is unattributed");
        }
        if (state.journal() != null) {
            state.journal().recordOnce(com.minesystem.journal.JournalEntry.QUEST_DONE,
                    quest.id, quest.title);
        }
        if (state.publishedAdviceEvidence().confirmsQuest(state.affinityOwnerKey(), quest)) {
            return com.minesystem.affinity.AffinityPolicy.apply(state,
                    new com.minesystem.affinity.AffinityEvent("quest:" + quest.id,
                            com.minesystem.affinity.AffinityPolicy.SOURCE_QUEST,
                            com.minesystem.affinity.Affinity.TRUST, 1,
                            "完成了她确认建议的任务「" + quest.title + "」"));
        }
        if (state.publishedAdviceEvidence().confirmsCollaboratedQuest(state.affinityOwnerKey(), quest)) {
            String day = java.time.LocalDate.ofInstant(
                    java.time.Instant.ofEpochMilli(quest.doneAt > 0L ? quest.doneAt : System.currentTimeMillis()),
                    java.time.ZoneId.systemDefault()).toString();
            return com.minesystem.affinity.AffinityPolicy.apply(state,
                    new com.minesystem.affinity.AffinityEvent("quest-collab:" + day,
                            com.minesystem.affinity.AffinityPolicy.SOURCE_QUEST,
                            com.minesystem.affinity.Affinity.TRUST, 1,
                            "认真完成了和她一起定下的任务「" + quest.title + "」"));
        }
        int current = state.affinity().get(com.minesystem.affinity.Affinity.TRUST);
        return new com.minesystem.affinity.AffinityPolicy.Result(
                com.minesystem.affinity.AffinityPolicy.Status.NO_CHANGE, 0, current, current,
                "quest provenance unknown or player-directed");
    }
    /** Requests authoritative confirmation; a client observation is never settlement. */
    public synchronized boolean requestStepCompletion(Quest quest, Step step) {
        if (quest == null || step == null || step.isDone() || quest.isAbandoned()) return false;
        if (questsById.get(quest.id) != quest || quest.step(step.id) != step) return false;
        if (!com.minesystem.client.ClientQuestAuthority.canReachServer()) return false;
        if (step.isManual()) {
            com.minesystem.client.ClientQuestAuthority.confirmStep(quest.id, step.id);
            return true;
        }
        // Cached counter totals are not fresh observations: reporting them again can
        // double-credit events. Re-read the server's verdict instead of marking locally.
        return com.minesystem.client.ClientQuestAuthority.requestRefresh();
    }

    /** Legacy callers now request confirmation without mutating their local projection. */
    public synchronized void completeStep(Quest quest, Step step) {
        requestStepCompletion(quest, step);
    }

    /** The legacy state argument cannot authorize client-side journal/trust writes. */
    public synchronized void completeStep(Quest quest, Step step,
                                          com.minesystem.state.CompanionState state) {
        requestStepCompletion(quest, step);
    }

    /**
     * Hands over whatever a just-finished quest gives, and leaves the rest waiting.
     *
     * <p>Called once, from the moment the quest closes, so a reward cannot be granted twice and
     * a quest that cannot pay out yet keeps the debt visible instead of dropping it.
     *
     * @return outcomes per reward id
     */
    public synchronized java.util.Map<String, RewardGrant.Outcome> grantRewards(Quest quest) {
        java.util.Map<String, RewardGrant.Outcome> outcomes = new java.util.LinkedHashMap<>();
        if (quest == null || quest.isAbandoned()) return outcomes;
        for (Reward reward : quest.rewards) {
            RewardGrant.Outcome outcome = RewardGrant.request(quest.id, reward);
            outcomes.put(reward.id, outcome);
        }
        return outcomes;
    }

    /** Grants the rewards still waiting, and reports each one. */
    public synchronized java.util.Map<String, RewardGrant.Outcome> claimPendingRewards(Quest quest) {
        java.util.Map<String, RewardGrant.Outcome> outcomes = new java.util.LinkedHashMap<>();
        if (quest == null || quest.isAbandoned()) return outcomes;
        for (Reward reward : quest.pendingRewards()) {
            outcomes.put(reward.id, RewardGrant.request(quest.id, reward));
        }
        save();
        return outcomes;
    }

    /**
     * Marks a quest finished without paying for it, for work done before this mod was here.
     *
     * <p>Used by the FTB import: a quest the pack already counts as complete is complete, and its
     * rewards are marked claimed rather than granted. The player received whatever the pack
     * promised through FTB; paying our version of the same reward again would be inventing a debt
     * the pack never had, and the alternative - pretending the quest is unfinished - would ask
     * them to do it all over.
     *
     * @param when when the pack recorded it as finished, or 0
     */
    public synchronized void backfill(Quest quest, long when) {
        if (quest == null) return;
        for (Step step : quest.steps) {
            if (step.isDone()) continue;
            step.status = Step.DONE;
            step.completedAt = when > 0 ? when : System.currentTimeMillis();
            step.progress = Math.max(step.progress, step.amount);
        }
        if (quest.doneAt == 0L) quest.doneAt = when > 0 ? when : System.currentTimeMillis();
        for (Reward reward : quest.rewards) {
            if (reward.claimedAt == 0L) reward.claimedAt = quest.doneAt;
        }
        markTaskChanged();
        LOGGER.info("[minesystem] quest {} marked finished from imported progress", quest.id);
    }

    /** The quests that are not blocked by their prerequisites, optionally including done ones. */
    public synchronized List<Quest> unlocked(boolean includeDone) {
        List<Quest> result = new ArrayList<>();
        List<Quest> snapshot = new ArrayList<>(quests);
        for (Quest quest : snapshot) {
            if (quest.isAbandoned() || (!includeDone && Quest.DONE.equals(quest.status()))) continue;
            if (quest.unlockedBy(snapshot)) result.add(quest);
        }
        return result;
    }

    /** Reads client state from the agent thread without deadlocking on it. */
    public static <T> T onClientThread(Supplier<T> supplier, T fallback) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return fallback;
        if (minecraft.isSameThread()) {
            try {
                return supplier.get();
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] client-thread read failed: {}", t.toString());
                return fallback;
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        minecraft.execute(() -> {
            try {
                future.complete(supplier.get());
            } catch (Throwable t) {
                future.complete(fallback);
            }
        });
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] client-thread read timed out: {}", e.toString());
            return fallback;
        }
    }
    private void ensureReadWatermark() {
        if (readWatermarkLoaded) return;
        if (readWatermarkFile.isFile()) {
            try {
                JsonObject root = JsonParser.parseString(
                        Files.readString(readWatermarkFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                readThrough = root.has("readThrough") ? root.get("readThrough").getAsLong() : 0L;
                readWatermarkLoaded = true;
                return;
            } catch (Exception ignored) {
                // A damaged marker is rebuilt from the quests that already exist.
            }
        }
        readThrough = newestCreatedAt();
        readWatermarkLoaded = true;
        saveReadWatermark();
    }

    private long newestCreatedAt() {
        long newest = 0L;
        for (Quest quest : quests) newest = Math.max(newest, quest.createdAt);
        return newest;
    }

    private void saveReadWatermark() {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("readThrough", readThrough);
            Files.writeString(readWatermarkFile.toPath(), root.toString(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot save quest read watermark: {}", e.toString());
        }
    }

    private static File readMarkerFor(File dir) {
        File parent = dir == null ? null : dir.getParentFile();
        return parent == null
                ? new File(dir == null ? new File(".") : dir, ".read-watermark")
                : new File(parent, dir.getName() + ".read-watermark");
    }

}
