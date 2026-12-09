package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.goals.*;
import com.google.gson.JsonObject;
import java.util.*;

/** A turn-local outbox, never reconstructed from transcript text or model-supplied origin flags. */
public final class AdvicePublication implements AutoCloseable {
    private static final ThreadLocal<AdvicePublication> ACTIVE = new ThreadLocal<>();
    private final CompanionState state;
    private final String owner;
    private final boolean proactive;
    private final boolean planned;
    private final String publication = UUID.randomUUID().toString();
    private final List<PendingQuest> quests = new ArrayList<>();
    private final List<PendingQuest> collaboratedQuests = new ArrayList<>();
    private final LinkedHashMap<String, Integer> advisedItems = new LinkedHashMap<>();
    private PendingGoal goal;
    private boolean settled;
    private record PendingQuest(Quest quest, String definition) {}
    private record PendingGoal(String set, String node, String branch, String title) {}

    private AdvicePublication(CompanionState state, boolean proactive, boolean planned) {
        this.state = state; this.owner = state == null ? "" : state.affinityOwnerKey();
        this.proactive = proactive; this.planned = planned;
    }
    public static AdvicePublication begin(CompanionState state, boolean proactive) {
        if (ACTIVE.get() != null) throw new IllegalStateException("nested advice publication");
        AdvicePublication pending = new AdvicePublication(state, proactive, false); ACTIVE.set(pending); return pending;
    }
    /** Opens a short-lived publication scope for automatically planned or promoted guidance quests. */
    public static AdvicePublication beginPlanned(CompanionState state) {
        if (ACTIVE.get() != null) throw new IllegalStateException("nested advice publication");
        AdvicePublication pending = new AdvicePublication(state, true, true); ACTIVE.set(pending); return pending;
    }
    public boolean hasPendingQuests() { return !quests.isEmpty(); }
    public static CompanionState currentState() {
        AdvicePublication pending = ACTIVE.get();
        return pending != null && !pending.settled && pending.currentOwner() ? pending.state : null;
    }
    public static boolean questCreated(CompanionState state, Quest quest) {
        AdvicePublication pending = ACTIVE.get();
        if (pending == null || pending.state != state || !pending.currentOwner() || !pending.proactive
                || pending.settled || quest == null || pending.quests.size() >= 4) return false;
        pending.quests.add(new PendingQuest(quest,PublishedAdviceEvidence.definition(quest))); return true;
    }
    /** Records a player-requested task with real detectable steps created during an active user turn. */
    public static boolean questCollaborated(CompanionState state, Quest quest) {
        AdvicePublication pending = ACTIVE.get();
        if (pending == null || pending.state != state || !pending.currentOwner() || pending.proactive
                || pending.settled || quest == null || pending.collaboratedQuests.size() >= 4
                || !PublishedAdviceEvidence.hasCheckableStep(quest)) return false;
        pending.collaboratedQuests.removeIf(q -> Objects.equals(q.quest.id, quest.id));
        pending.collaboratedQuests.add(new PendingQuest(quest, PublishedAdviceEvidence.definition(quest)));
        return true;
    }
    /** Records a concrete item whose recipe, info, or card was looked up in this conversational turn. */
    public static boolean itemAdvised(String itemId, int baselineCount) {
        AdvicePublication pending = ACTIVE.get();
        String normalized = PublishedAdviceEvidence.normalizeItemId(itemId);
        if (pending == null || pending.planned || !pending.currentOwner() || pending.settled
                || normalized == null || baselineCount < 0) return false;
        if (!pending.advisedItems.containsKey(normalized) && pending.advisedItems.size() >= 8) return false;
        pending.advisedItems.merge(normalized, baselineCount, Math::min);
        return true;
    }
    /** Explicit recommendation is distinct from merely fulfilling a player's create-task request. */
    public static boolean recommendQuest(Quest quest) {
        AdvicePublication pending = ACTIVE.get();
        if (pending == null || !pending.currentOwner() || pending.settled || quest == null
                || !Quest.ACTIVE.equals(quest.status()) || pending.quests.size() >= 4) return false;
        pending.quests.removeIf(q -> Objects.equals(q.quest.id, quest.id));
        pending.quests.add(new PendingQuest(quest, PublishedAdviceEvidence.definition(quest)));
        return true;
    }
    public static String recommendGoal(String setId, String nodeId) {
        AdvicePublication pending = ACTIVE.get();
        if (pending == null || !pending.currentOwner() || pending.settled) return "Error: recommendation requires an active conversational turn.";
        CompanionState state = pending.state;
        GoalSet set = GoalRegistry.find(setId);
        BaseGoal goal = set == null ? null : set.node(nodeId);
        if (goal == null || state.goals() == null || !setId.equals(state.goals().goalSetId)
                || state.goals().isCompleted(nodeId) || !state.goals().available(set).contains(goal))
            return "Error: recommend only an unlocked, unfinished node of the current goal line.";
        String branch = goal.branch == null ? "" : goal.branch;
        if (!branch.isBlank() && state.goals().chosenBranches.containsKey(branch))
            return "Error: that branch already has an actual choice; it cannot become prior advice.";
        pending.goal = new PendingGoal(setId,nodeId,branch,goal.title);
        return "建议已暂存，将随本轮成功的最终回复明确发布；失败或取消不会登记建议来源。";
    }
    /** The exact explicit advice is part of the final published message, not an invisible tool flag. */
    public String appendTo(String text) {
        if (!currentOwner() || settled || text == null || text.isBlank()) return text;
        StringBuilder out = new StringBuilder(text);
        for (PendingQuest q : quests) out.append("\n\n我建议你试试任务「").append(title(q.quest.title)).append("」。");
        if (goal != null) out.append("\n\n我建议接下来推进「").append(title(goal.title)).append("」。");
        return out.toString();
    }
    /** Call only after the sink accepted the complete final message and the turn binding is still current. */
    public boolean published(CompanionState current, long now) {
        if (settled || state == null || current != state || !currentOwner()) return false;
        settled = true;
        synchronized (state) {
            JsonObject before = state.publishedAdviceEvidence().toJson();
            for (PendingQuest pending : quests) {
                Quest q = pending.quest;
                if (!pending.definition.equals(PublishedAdviceEvidence.definition(q))) continue;
                long publishedAt = planned && q.createdAt > 0 && q.createdAt < now ? q.createdAt : now;
                state.publishedAdviceEvidence().questPublished(owner, q, publication + ":" + q.id, publishedAt);
            }
            for (PendingQuest pending : collaboratedQuests) {
                Quest q = pending.quest;
                if (!pending.definition.equals(PublishedAdviceEvidence.definition(q))) continue;
                long publishedAt = q.createdAt > 0 && q.createdAt < now ? q.createdAt : now;
                state.publishedAdviceEvidence().collaboratedQuestPublished(owner, q, publication + ":collab:" + q.id, publishedAt);
            }
            for (Map.Entry<String, Integer> item : advisedItems.entrySet()) {
                state.publishedAdviceEvidence().itemPublished(owner, item.getKey(), item.getValue(),
                        publication + ":item:" + item.getKey(), now);
            }
            if (goal != null && state.goals() != null && goal.set.equals(state.goals().goalSetId))
                state.publishedAdviceEvidence().goalPublished(owner,goal.set,goal.node,goal.branch,publication,now);
            if (before.equals(state.publishedAdviceEvidence().toJson())) return true;
            if (state.saveMeta()) return true;
            state.publishedAdviceEvidence().restore(before); return false;
        }
    }
    private boolean currentOwner() { return state != null && owner.equals(state.affinityOwnerKey()); }
    private static String title(String title) {
        String value = title == null ? "" : title.replace('\n',' ').replace('\r',' ');
        return value.length() <= 80 ? value : value.substring(0,80);
    }
    @Override public void close() {
        if (ACTIVE.get() == this) ACTIVE.remove();
        settled = true; quests.clear(); collaboratedQuests.clear(); advisedItems.clear(); goal = null;
    }
}
