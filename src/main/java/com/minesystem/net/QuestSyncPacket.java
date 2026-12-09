package com.minesystem.net;

import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The truth about a quest set, sent by the server.
 *
 * <p>Everything the client shows - the quest page, the agent's prompt, the tools, whether a step
 * looks done - comes from this once the server has answered, so the client cannot drift into
 * believing something the server will refuse to pay for.
 *
 * <p>Sent whole rather than as deltas: a set of quests is small, and a snapshot every time is one
 * thing to get right instead of two.
 */
public record QuestSyncPacket(List<String> questsJson, Map<String, Long> stepProgress,
                              Map<String, String> completed, Map<String, String> paidRewards, String refreshId) {
    /** Preserves the original snapshot constructor for non-refresh callers. */
    public QuestSyncPacket(List<String> questsJson, Map<String, Long> stepProgress,
                           Map<String, String> completed, Map<String, String> paidRewards) {
        this(questsJson, stepProgress, completed, paidRewards, "");
    }

    private static final Gson GSON = new Gson();

    public QuestSyncPacket {
        questsJson = questsJson == null ? List.of() : List.copyOf(questsJson);
        stepProgress = stepProgress == null ? Map.of() : Map.copyOf(stepProgress);
        completed = completed == null ? Map.of() : Map.copyOf(completed);
        paidRewards = paidRewards == null ? Map.of() : Map.copyOf(paidRewards);
        refreshId = refreshId == null ? "" : refreshId;
    }

    /** Builds a snapshot from the server ledger, with optional authoritative actor metadata in existing quest JSON. */
    public static QuestSyncPacket of(List<Quest> quests, Map<String, Long> stepProgress,
                                     Map<String, String> completed,
                                     Map<String, String> paidRewards) {
        return of(quests, stepProgress, completed, paidRewards, "", Map.of());
    }
    public static QuestSyncPacket of(List<Quest> quests, Map<String, Long> stepProgress,
                                     Map<String, String> completed,
                                     Map<String, String> paidRewards, String refreshId) {
        return of(quests, stepProgress, completed, paidRewards, refreshId, Map.of());
    }
    public static QuestSyncPacket of(List<Quest> quests, Map<String, Long> stepProgress,
                                     Map<String, String> completed, Map<String, String> paidRewards,
                                     String refreshId, Map<String, String> completionActors) {
        List<String> json = new ArrayList<>();
        for (Quest quest : quests) {
            JsonObject snapshot = quest.toJson();
            String actor = completionActors == null ? null : completionActors.get(quest.id);
            if (actor != null && !actor.isBlank()) snapshot.addProperty("completionActor", actor);
            json.add(GSON.toJson(snapshot));
        }
        return new QuestSyncPacket(json, stepProgress, completed, paidRewards, refreshId);
    }

    /** The quests in this snapshot, as objects. Malformed entries are skipped, not fatal. */
    public List<Quest> quests() {
        List<Quest> quests = new ArrayList<>();
        for (String json : questsJson) {
            try {
                var tree = JsonParser.parseString(json);
                Quest quest = GSON.fromJson(tree, Quest.class);
                if (quest == null || quest.id == null) continue;
                if (quest.steps == null) quest.steps = new ArrayList<>();
                if (quest.requires == null) quest.requires = new ArrayList<>();
                if (quest.rewards == null) quest.rewards = new ArrayList<>();
                if (quest.cardIds == null) quest.cardIds = new ArrayList<>();
                if (tree.isJsonObject() && tree.getAsJsonObject().has("completionActor"))
                    quest.completedBy = tree.getAsJsonObject().get("completionActor").getAsString();
                quests.add(quest);
            } catch (RuntimeException malformed) {
                // One unreadable quest must not cost the player the rest of the set.
            }
        }
        return quests;
    }


    public static void encode(QuestSyncPacket msg, net.minecraft.network.FriendlyByteBuf buf) {
        Packets.writeCount(buf, msg.questsJson().size());
        for (String json : msg.questsJson()) Packets.writeString(buf, json);

        Packets.writeCount(buf, msg.stepProgress().size());
        for (Map.Entry<String, Long> entry : msg.stepProgress().entrySet()) {
            Packets.writeString(buf, entry.getKey());
            buf.writeVarLong(Math.max(0L, entry.getValue()));
        }

        Packets.writeCount(buf, msg.completed().size());
        for (Map.Entry<String, String> entry : msg.completed().entrySet()) {
            Packets.writeString(buf, entry.getKey());
            Packets.writeString(buf, entry.getValue());
        }

        // Which rewards have been paid. Without this the page would go on offering a reward the
        // player already received, and the reason would be invisible - the whole class of problem
        // the reason-carrying result packet exists to avoid.
        Packets.writeCount(buf, msg.paidRewards().size());
        for (Map.Entry<String, String> entry : msg.paidRewards().entrySet()) {
            Packets.writeString(buf, entry.getKey());
            Packets.writeString(buf, entry.getValue());
        }
        Packets.writeString(buf, msg.refreshId());
    }

    public static QuestSyncPacket decode(net.minecraft.network.FriendlyByteBuf buf) {
        int count = Packets.readCount(buf);
        List<String> json = new ArrayList<>(count);
        for (int i = 0; i < count; i++) json.add(Packets.readString(buf));

        int progressCount = Packets.readCount(buf);
        Map<String, Long> progress = new LinkedHashMap<>();
        for (int i = 0; i < progressCount; i++) {
            String key = Packets.readString(buf);
            progress.put(key, buf.readVarLong());
        }

        int completedCount = Packets.readCount(buf);
        Map<String, String> completed = new LinkedHashMap<>();
        for (int i = 0; i < completedCount; i++) {
            String key = Packets.readString(buf);
            completed.put(key, Packets.readString(buf));
        }

        int paidCount = Packets.readCount(buf);
        Map<String, String> paid = new LinkedHashMap<>();
        for (int i = 0; i < paidCount; i++) {
            String key = Packets.readString(buf);
            paid.put(key, Packets.readString(buf));
        }
        return new QuestSyncPacket(json, progress, completed, paid, Packets.readString(buf));
    }

    public static void handle(QuestSyncPacket msg, java.util.function.Supplier<
            net.minecraftforge.network.NetworkEvent.Context> context) {
        net.minecraftforge.network.NetworkEvent.Context ctx = context.get();
        // The quest store and the pages are client-side objects, so this runs on the client thread.
        ctx.enqueueWork(() -> com.minesystem.client.ClientQuestMirror.accept(msg));
        ctx.setPacketHandled(true);
    }

    /** Unused, but keeps the JsonObject import meaningful for readers of the wire format. */
    static JsonObject emptyObject() {
        return new JsonObject();
    }

    /** A key for one step's progress, so both sides spell it the same way. */
    public static String stepKey(String questId, String stepId) {
        return questId + "/" + stepId;
    }

    /** A key for one reward's payout. The same spelling the server's ledger uses. */
    public static String rewardKey(String questId, String rewardId) {
        return questId + "/" + rewardId;
    }
}