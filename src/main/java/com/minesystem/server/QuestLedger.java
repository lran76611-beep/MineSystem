package com.minesystem.server;

import com.google.gson.JsonObject;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * What this world's players have done, kept by the server.
 *
 * <p>This is the end of the line for a claim: "step 3 is done", "this reward was paid". It lives
 * in the world save rather than in a client's config folder, because a quest's progress is a fact
 * about the world, and a client's copy of it is a view - one that can be edited by hand, lost with
 * an install, or simply be for a different save.
 *
 * <p>Keyed by player, because the companion is each player's own. Two players on one server keep
 * two ledgers in one file: they are not a team, and one finishing a quest must not finish it for
 * the other.
 */
public class QuestLedger extends SavedData {

    /** The name this data is stored under in the world's data folder. */
    public static final String DATA_NAME = "minesystem_quests";

    /** One player's record: what is done, how far the rest got, and what has been paid. */
    public static class PlayerRecord {
        /** questId -> when it was finished, as an epoch millisecond. */
        public final Map<String, Long> completed = new LinkedHashMap<>();
        /** Actual authenticated server profile name for newly settled quests; absent on history. */
        public final Map<String, String> completionActors = new LinkedHashMap<>();
        /** Quest ids with at least one step settled from shared FTB team completion. */
        public final Map<String, Long> ftbMirroredCompletions = new LinkedHashMap<>();
        /** The server-approved roadmap that gameplay event detectors may advance for this player. */
        public String activeGoalSet = "";
        /** "questId/stepId" -> recorded progress. */
        public final Map<String, Long> stepProgress = new LinkedHashMap<>();
        /** "questId/rewardId" -> when it was paid. */
        public final Map<String, Long> paidRewards = new LinkedHashMap<>();
        /** Quest ids this player added, so the agent's own quests are per player too. */
        public final Map<String, String> customQuests = new LinkedHashMap<>();
        /** Goal-set ids namespace goal completion and payouts independently of quests. */
        public final Map<String, String> goalStates = new LinkedHashMap<>();
        /** Quest ids the player deliberately abandoned; retained as lifecycle history. */
        public final Map<String, Long> abandoned = new LinkedHashMap<>();
        /** Archived definition JSON; never included in active quest snapshots. */
        public final Map<String, String> archivedQuestDefinitions = new LinkedHashMap<>();
        /** Quest id -> archive time in epoch milliseconds. */
        public final Map<String, Long> archivedQuestDeletedAt = new LinkedHashMap<>();

        public boolean isEmpty() {
            return completed.isEmpty() && completionActors.isEmpty() && ftbMirroredCompletions.isEmpty()
                    && (activeGoalSet == null || activeGoalSet.isBlank())
                    && stepProgress.isEmpty() && paidRewards.isEmpty() && customQuests.isEmpty()
                    && goalStates.isEmpty() && abandoned.isEmpty() && archivedQuestDefinitions.isEmpty()
                    && archivedQuestDeletedAt.isEmpty();
        }
    }

    private final Map<UUID, PlayerRecord> players = new LinkedHashMap<>();

    /** The record for a player, created on first use. */
    public PlayerRecord record(UUID player) {
        return players.computeIfAbsent(player, id -> new PlayerRecord());
    }

    /** The record for a player, or null when they have never done anything. */
    public PlayerRecord peek(UUID player) {
        return players.get(player);
    }

    public long progressOf(UUID player, String questId, String stepId) {
        PlayerRecord record = players.get(player);
        if (record == null) return 0L;
        Long value = record.stepProgress.get(QuestAuthority.stepKey(questId, stepId));
        return value == null ? 0L : value;
    }

    public boolean isCompleted(UUID player, String questId) {
        PlayerRecord record = players.get(player);
        return record != null && record.completed.containsKey(questId);
    }

    public long completedAt(UUID player, String questId) {
        PlayerRecord record = players.get(player);
        if (record == null) return 0L;
        Long when = record.completed.get(questId);
        return when == null ? 0L : when;
    }

    public boolean isPaid(UUID player, String questId, String rewardId) {
        PlayerRecord record = players.get(player);
        return record != null && record.paidRewards.containsKey(QuestAuthority.rewardKey(questId, rewardId));
    }

    // ---- persistence -------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Map.Entry<UUID, PlayerRecord> entry : players.entrySet()) {
            PlayerRecord record = entry.getValue();
            if (record.isEmpty()) continue;
            CompoundTag playerTag = new CompoundTag();
            playerTag.putString("uuid", entry.getKey().toString());
            writeLongMap(playerTag, "completed", record.completed);
            writeStringMap(playerTag, "completion_actors", record.completionActors);
            writeLongMap(playerTag, "ftb_mirrored_completions", record.ftbMirroredCompletions);
            if (record.activeGoalSet != null && !record.activeGoalSet.isBlank())
                playerTag.putString("active_goal_set", record.activeGoalSet);
            writeLongMap(playerTag, "step_progress", record.stepProgress);
            writeLongMap(playerTag, "paid_rewards", record.paidRewards);
            writeStringMap(playerTag, "custom_quests", record.customQuests);
            writeStringMap(playerTag, "goal_states", record.goalStates);
            writeLongMap(playerTag, "abandoned", record.abandoned);
            writeStringMap(playerTag, "archived_quests", record.archivedQuestDefinitions);
            writeLongMap(playerTag, "archived_quest_deleted_at", record.archivedQuestDeletedAt);
            list.add(playerTag);
        }
        tag.put("players", list);
        return tag;
    }

    /** Reads a ledger back. Named as the loader Forge expects. */
    public static QuestLedger load(CompoundTag tag) {
        QuestLedger ledger = new QuestLedger();
        ListTag list = tag.getList("players", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag playerTag = list.getCompound(i);
            UUID id = parseUuid(playerTag.getString("uuid"));
            if (id == null) continue;
            PlayerRecord record = new PlayerRecord();
            readLongMap(playerTag, "completed", record.completed);
            readStringMap(playerTag, "completion_actors", record.completionActors);
            readLongMap(playerTag, "ftb_mirrored_completions", record.ftbMirroredCompletions);
            record.activeGoalSet = playerTag.getString("active_goal_set");
            readLongMap(playerTag, "step_progress", record.stepProgress);
            readLongMap(playerTag, "paid_rewards", record.paidRewards);
            readStringMap(playerTag, "custom_quests", record.customQuests);
            readStringMap(playerTag, "goal_states", record.goalStates);
            readLongMap(playerTag, "abandoned", record.abandoned);
            readStringMap(playerTag, "archived_quests", record.archivedQuestDefinitions);
            readLongMap(playerTag, "archived_quest_deleted_at", record.archivedQuestDeletedAt);
            ledger.players.put(id, record);
        }
        return ledger;
    }

    /** The ledger of the running server, created on first use. */
    public static QuestLedger of(MinecraftServer server) {
        // Overworld's data storage is the one Forge keeps for a dimension-agnostic value.
        return server.overworld().getDataStorage()
                .computeIfAbsent(QuestLedger::load, QuestLedger::new, DATA_NAME);
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException notAUuid) {
            // A hand-edited or corrupt entry is dropped rather than taken as a player.
            return null;
        }
    }

    private static void writeLongMap(CompoundTag parent, String key, Map<String, Long> values) {
        if (values.isEmpty()) return;
        CompoundTag map = new CompoundTag();
        for (Map.Entry<String, Long> entry : values.entrySet()) map.putLong(entry.getKey(), entry.getValue());
        parent.put(key, map);
    }

    private static void readLongMap(CompoundTag parent, String key, Map<String, Long> into) {
        CompoundTag map = parent.getCompound(key);
        // Key order in a compound is not preserved by NBT, so progress is re-ordered by key when it matters.
        for (String name : new java.util.TreeSet<>(map.getAllKeys())) into.put(name, map.getLong(name));
    }

    private static void writeStringMap(CompoundTag parent, String key, Map<String, String> values) {
        if (values.isEmpty()) return;
        CompoundTag map = new CompoundTag();
        for (Map.Entry<String, String> entry : values.entrySet()) map.putString(entry.getKey(), entry.getValue());
        parent.put(key, map);
    }

    private static void readStringMap(CompoundTag parent, String key, Map<String, String> into) {
        CompoundTag map = parent.getCompound(key);
        for (String name : new java.util.TreeSet<>(map.getAllKeys())) into.put(name, map.getString(name));
    }

    /** A JSON view of one player's completion timestamps, for the sync packet. */
    public static JsonObject completedJson(PlayerRecord record) {
        JsonObject obj = new JsonObject();
        if (record == null) return obj;
        for (Map.Entry<String, Long> entry : record.completed.entrySet())
            obj.addProperty(entry.getKey(), Long.toString(entry.getValue()));
        return obj;
    }
}
