package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CompanionTag;
import com.minesystem.chat.Notices;
import com.minesystem.chat.PanelLink;
import com.minesystem.net.QuestSyncPacket;
import com.minesystem.net.RewardResultPacket;
import com.minesystem.net.ServerPresencePacket;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
import com.minesystem.tasks.Reward;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The client's copy of what the server says the quests are.
 *
 * <p>The server owns quests truth, so this is where its answer lands: the quest store the pages and
 * the agent read is refreshed from each sync. Without this the client would keep its own idea of
 * what is done, the two would drift, and the drift would show up as a reward the server refuses to
 * pay with no visible reason.
 *
 * <p>Also where a refusal becomes visible. A reward that is "neither granted nor refused" is the
 * one state a player cannot act on, so the server sends the reason and this tells them - including
 * the case that matters most on an ordinary server: no server half installed, so nothing can be
 * paid at all.
 */
@OnlyIn(Dist.CLIENT)
public final class ClientQuestMirror {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Monotonic client receipt sequence; refresh feedback waits for a newer full snapshot. */
    private static volatile long snapshotGeneration;
    /** False until a server with our channel has said it is there. */
    private static volatile boolean serverPresent;
    /** Random world identity received from the server for this connection, or empty before arrival. */
    private static volatile String worldIdentity = "";
    /** Whether the server reports this player already linked, or null when unknown (older server/offline). */
    private static volatile Boolean serverPlayerLinked;
    /** The last thing the server told us, so the UI can explain a reward that cannot be paid. */
    private static volatile String absentReason = ServerPresencePacket.ABSENT;
    private static final Map<String, String> abandonStates = new java.util.HashMap<>();

    public static long snapshotGeneration() { return snapshotGeneration; }

    public static void markAbandonConfirm(String questId) {
        if (questId != null) abandonStates.put(questId, "confirm");
    }

    public static void markAbandonPending(String questId) {
        if (questId != null) abandonStates.put(questId, "pending");
    }

    public static void setAbandonError(String questId, String reason) {
        if (questId != null) abandonStates.put(questId, "error:" + (reason == null ? "未知错误" : reason));
    }

    public static void clearAbandonConfirm(String questId) {
        if (questId != null && "confirm".equals(abandonStates.get(questId))) abandonStates.remove(questId);
    }

    public static String abandonState(String questId) {
        if (questId == null) return "";
        Quest quest = questOf(questId);
        return quest == null ? abandonStates.getOrDefault(questId, "") : abandonState(quest);
    }

    /** Rendering a bound store must not look up a different global conversation/world. */
    public static String abandonState(Quest quest) {
        if (quest == null || quest.id == null) return "";
        if (quest.isAbandoned()) return "abandoned";
        return abandonStates.getOrDefault(quest.id, "");
    }

    private ClientQuestMirror() {
    }

    /** True when the server half answered, so rewards can actually be paid. */
    public static boolean serverPresent() {
        return serverPresent;
    }

    /** Current world's server-issued identity, or empty before {@link com.minesystem.net.WorldIdentityPacket} arrives. */
    public static String worldIdentity() {
        return worldIdentity;
    }

    /** Server-reported link status for the joining player, or null when the server did not send one. */
    public static Boolean serverPlayerLinked() {
        return serverPlayerLinked;
    }

    /**
     * True when the remote server has our channel (negotiated during login before play packets arrive)
     * or has already sent a presence/identity packet. Vanilla/non-modded servers return false.
     */
    public static boolean remoteModPresent(Minecraft minecraft) {
        if (serverPresent) return true;
        try {
            var listener = minecraft == null ? null : minecraft.getConnection();
            if (listener != null && listener.getConnection() != null) {
                return com.minesystem.net.AisysNetwork.CHANNEL_INSTANCE.isRemotePresent(listener.getConnection());
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static String absentReason() {
        return absentReason;
    }


    /** Applies a snapshot from the server to the client's store and the pages reading it. */
    public static void accept(QuestSyncPacket packet) {
        if (packet == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;

        serverPresent = true;
        List<Quest> quests = packet.quests();
        Map<String, Long> progress = packet.stepProgress();
        Map<String, String> completed = packet.completed();
        Map<String, String> paid = packet.paidRewards();
        com.minesystem.state.CompanionState state = AisysMod.companion() == null
                ? null : AisysMod.companion().state();

        // The store is the same one the page and the agent read, so this is the only write needed.
        QuestStore store = QuestStore.forCurrentWorld();
        List<Quest> previous = store.list();

        for (Quest quest : quests) {
            applyServerState(quest, previous, progress, completed, paid, state);
        }
        store.replaceFromServer(quests);
        snapshotGeneration++;


        // The chat page may be open on the quest list; let it redraw rather than show a stale list.
        for (Quest quest : quests) {
            if (quest.isAbandoned()) abandonStates.put(quest.id, "abandoned");
        }
        if (minecraft.screen instanceof AisysQuestScreen questScreen) questScreen.onServerSnapshot(packet.refreshId());
        LOGGER.debug("[minesystem] quest snapshot applied: {} quests", quests.size());
    }

    /** Copies the server's ledger onto one quest, by ids. */
    private static void applyServerState(Quest quest, List<Quest> previous,
                                         Map<String, Long> progress, Map<String, String> completed,
                                         Map<String, String> paidRewards,
                                         com.minesystem.state.CompanionState state) {
        // Carry over what the client already knew, so a quest the server does not track does not
        // lose the progress the client had recorded for it.
        //
        // The two booleans below are what gate the completion notice. "Known" matters as much as
        // "was done": a quest this client has never seen - a first sync, or its own file gone - is
        // a first sighting rather than a change, and announcing it would read out the server's
        // whole ledger as though it had just happened.
        boolean known = false;
        boolean wasDone = false;
        for (Quest old : previous) {
            if (!old.id.equals(quest.id)) continue;
            // Completion and payment come exclusively from this server snapshot.
            known = true;
            wasDone = old.doneAt != 0L;
        }
        quest.doneAt = 0;
        for (Step step : quest.steps) {
            String key = QuestSyncPacket.stepKey(quest.id, step.id);
            boolean done = completed.containsKey(key) || completed.containsKey(quest.id);
            step.status = done ? Step.DONE : Step.PENDING;
            step.completedAt = done ? timestamp(completed.getOrDefault(key, completed.get(quest.id))) : 0;
            step.progress = Math.max(0, progress.getOrDefault(key, 0L));
            if (!done && step.consume) step.progress = Math.min(step.progress, Math.max(0, step.amount - 1));
        }
        // What the server has already paid. A reward the player received must not be offered
        // again, and this is the only place that knows - the client's own record is a guess.
        for (Reward reward : quest.rewards) {
            String paidAt = paidRewards.get(QuestSyncPacket.rewardKey(quest.id, reward.id));
            reward.claimedAt = timestamp(paidAt);
        }

        String when = completed.get(quest.id);
        if (when != null) {
            // The server says it is finished, so it is finished here: the two must not disagree.
            for (Step step : quest.steps) {
                step.status = Step.DONE;
                step.progress = Math.max(step.progress, step.amount);
            }
            try {
                quest.doneAt = Long.parseLong(when);
            } catch (NumberFormatException e) {
                quest.doneAt = System.currentTimeMillis();
            }
            com.minesystem.tasks.QuestStore.recordCompletionEvidence(state, quest);
        }
        if (when != null && known && !wasDone) {
            CompletionBatch.addQuest(quest.id, quest.title, quest.completedBy, taskChapter(quest));
        }
    }

    /** Resolves only an explicit goal association; standalone tasks have no invented chapter. */
    private static String taskChapter(Quest quest) {
        if (quest == null || quest.goalSetId == null || quest.goalSetId.isBlank()
                || quest.goalId == null || quest.goalId.isBlank()) return "";
        try {
            var set = com.minesystem.goals.GoalRegistry.find(quest.goalSetId);
            var goal = set == null ? null : set.node(quest.goalId);
            if (goal == null || goal.chapter == null || goal.chapter.isBlank() || set.chapters == null) return "";
            for (var chapter : set.chapters)
                if (chapter != null && goal.chapter.equals(chapter.id)
                        && chapter.title != null && !chapter.title.isBlank()) return chapter.title;
        } catch (RuntimeException unavailable) {
            return "";
        }
        return "";
    }

    public static void onOperationResult(com.minesystem.net.QuestOperationResultPacket packet) {
        if (packet == null) return;
        String state = abandonStates.get(packet.questId());
        if ("abandon".equals(packet.operation()) && state != null && "pending".equals(state)) {
            abandonStates.put(packet.questId(), packet.success() ? "success" : "error:" + packet.reason());
        }
        if (!"abandon".equals(packet.operation())) ClientGoalMirror.onOperationResult(packet);
        com.mojang.logging.LogUtils.getLogger().info("[minesystem] operation result (op={}, ok={}): {}",
                packet.operation(), packet.success(), packet.reason());
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.screen instanceof AisysQuestScreen questScreen)
            questScreen.onOperationResult(packet);

    }

    /** Reports what became of a reward, as a notice whose name walks to whatever owed it. */
    public static void onRewardResult(RewardResultPacket packet) {
        if (packet == null) return;
        ClientGoalMirror.onRewardResult(packet);
        boolean goalReward = packet.goalSetId() != null && !packet.goalSetId().isBlank();
        Quest quest = goalReward ? null : questOf(packet.questId());
        com.minesystem.goals.GoalSet set = null;
        if (goalReward) {
            try {
                set = com.minesystem.goals.GoalRegistry.all().get(packet.goalSetId());
            } catch (RuntimeException unavailable) {
                /* Preserve an id-only fallback when definitions are unavailable. */
            }
        }
        Notices.Line notice = rewardNotice(packet, quest, set);
        String ownerKey = goalReward ? PanelLink.command(PanelLink.GOALS, packet.questId(), packet.goalSetId())
                : PanelLink.command(PanelLink.QUESTS, packet.questId());
        String panel = notice.board() == Notices.Board.GOALS ? PanelLink.GOALS
                : notice.board() == Notices.Board.FTB ? PanelLink.FTB : PanelLink.QUESTS;
        if (packet.granted() && notice.board() != Notices.Board.FTB) {
            // The HUD notice dock puts the reward on its quest or goal; the chat batch is the fallback.
            boolean docked = NoticeFeed.reward(ownerKey, notice.name(), notice.detail(), goalReward, panel,
                    notice.id(), notice.goalSetId());
            if (!docked || NoticeFeed.alsoChat())
                CompletionBatch.addReward(ownerKey + "/" + packet.rewardId(), notice.detail());
        } else if (!packet.granted()) {
            boolean docked = NoticeFeed.refused(ownerKey, notice.detail(), notice.name(), panel, notice.id(),
                    notice.goalSetId());
            if (!docked || NoticeFeed.alsoChat()) Notices.send(notice);
        } else Notices.send(notice);
    }

    /** Records the world identity and player link status sent by the server, then rebinds the save. */
    public static void onWorldIdentity(com.minesystem.net.WorldIdentityPacket packet) {
        if (packet == null) return;
        String id = packet.worldIdentity() == null ? "" : packet.worldIdentity().trim();
        worldIdentity = id;
        serverPlayerLinked = packet.playerLinkedKnown() ? Boolean.valueOf(packet.playerLinked()) : null;
        serverPresent = true;
        AisysMod.refreshCompanionBinding();
    }

    /** Records whether the other side has the server half. */
    public static void onServerPresence(ServerPresencePacket packet) {
        if (packet == null) return;
        serverPresent = packet.present();
        if (!packet.detail().isBlank()) absentReason = packet.detail();
        if (!serverPresent) {
            com.mojang.logging.LogUtils.getLogger().info("[minesystem] server presence absent: {}", absentReason);
        }
        AisysMod.refreshCompanionBinding();
    }

    /** Called when the client leaves a world, so the next server is asked again. */
    public static void reset() {
        ClientGoalDefinitions.reset();
        ClientSharedPackRoutes.reset();
        ClientGoalMirror.reset();
        CompletionBatch.reset();
        serverPresent = false;
        worldIdentity = "";
        serverPlayerLinked = null;
        absentReason = ServerPresencePacket.ABSENT;
        snapshotGeneration = 0;
        abandonStates.clear();
    }

    private static void tell(String message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) return;
        minecraft.player.sendSystemMessage(Component.literal(message));
    }
    private static long timestamp(String value) {
        try { return value == null ? 0 : Long.parseLong(value); }
        catch (NumberFormatException invalid) { return 0; }
    }


    /** The client's copy of a quest, or null when the id names something else - a goal node. */
    private static Quest questOf(String id) {
        try {
            return QuestStore.forCurrentWorld().get(id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Packet ownership wins over colliding quest/node ids and over the currently browsed line. */
    static Notices.Line rewardNotice(RewardResultPacket packet, Quest quest,
                                      com.minesystem.goals.GoalSet set) {
        boolean goalReward = packet.goalSetId() != null && !packet.goalSetId().isBlank();
        String name = packet.questId();
        String target = packet.questId();
        Reward reward = null;
        boolean mappedToFtb = false;
        if (goalReward) {
            var goal = set != null && packet.goalSetId().equals(set.id) ? set.node(packet.questId()) : null;
            if (goal != null) {
                if (goal.title != null && !goal.title.isBlank()) name = goal.title;
                if (goal.rewards != null) for (Reward candidate : goal.rewards)
                    if (packet.rewardId().equals(candidate.id)) { reward = candidate; break; }
                mappedToFtb = goal.ftbQuestId != null && !goal.ftbQuestId.isBlank();
                if (mappedToFtb) target = goal.ftbQuestId;
            }
        } else if (quest != null && packet.questId().equals(quest.id)) {
            if (quest.title != null && !quest.title.isBlank()) name = quest.title;
            reward = quest.rewardById(packet.rewardId());
        }
        String description = reward == null ? packet.rewardId() : reward.describe();
        Notices.Board board = mappedToFtb ? Notices.Board.FTB
                : goalReward ? Notices.Board.GOALS : Notices.Board.QUESTS;
        String setId = goalReward && !mappedToFtb ? packet.goalSetId() : "";
        return packet.granted() ? Notices.rewardGranted(description, board, target, name, setId)
                : Notices.rewardRefused(description, packet.reason(), board, target, name, setId);

    }
    /** The quests the server sent, for a caller that wants them without the store. */
    public static List<Quest> lastQuests() {
        try {
            return new ArrayList<>(QuestStore.forCurrentWorld().list());
        } catch (Throwable t) {
            return List.of();
        }
    }
}