package com.minesystem.affinity;

import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Text-free receipts for explicit advice actually delivered to this owner. */
public final class PublishedAdviceEvidence {
    public static final int MAX_QUESTS = 128;
    public static final int MAX_BRANCHES = 64;
    public static final int MAX_ITEMS = 64;
    public static final long ITEM_ADVICE_TTL_MS = 24L * 60 * 60 * 1000L;
    private static final Set<String> CHECKABLE_STEP_TYPES = Set.of(
            Step.COLLECT, Step.PLACE, Step.KILL, Step.VISIT, Step.ADVANCEMENT, Step.XP,
            Step.FTB_TASK, Step.FTB_QUEST);
    private record QuestReceipt(String owner, String id, String definition, String publication, long at) {}
    public record GoalReceipt(String owner, String set, String node, String branch, String publication, long at) {}
    private record ItemReceipt(String owner, String itemId, int baselineCount, String publication, long at) {}
    private final LinkedHashMap<String, QuestReceipt> quests = new LinkedHashMap<>();
    private final LinkedHashMap<String, QuestReceipt> collaboratedQuests = new LinkedHashMap<>();
    private final LinkedHashMap<String, GoalReceipt> branches = new LinkedHashMap<>();
    private final LinkedHashMap<String, ItemReceipt> items = new LinkedHashMap<>();
    private GoalReceipt line;

    public synchronized void questPublished(String owner, Quest quest, String publication, long at) {
        if (!valid(owner) || quest == null || !valid(quest.id) || !valid(publication) || at <= 0
                || quest.isAbandoned() || Quest.DONE.equals(quest.status())) return;
        quests.remove(quest.id);
        quests.put(quest.id, new QuestReceipt(owner, quest.id, definition(quest), publication, at));
        trim(quests, MAX_QUESTS);
    }
    public synchronized boolean confirmsQuest(String owner, Quest quest) {
        if (quest == null || !valid(owner) || !Quest.DONE.equals(quest.status())) return false;
        QuestReceipt receipt = quests.get(quest.id);
        return receipt != null && owner.equals(receipt.owner) && definition(quest).equals(receipt.definition)
                && quest.doneAt >= receipt.at;
    }
    /** Player-requested quests created in conversation with at least one game-detectable step. */
    public synchronized void collaboratedQuestPublished(String owner, Quest quest, String publication, long at) {
        if (!valid(owner) || quest == null || !valid(quest.id) || !valid(publication) || at <= 0
                || quest.isAbandoned() || Quest.DONE.equals(quest.status()) || !hasCheckableStep(quest)) return;
        collaboratedQuests.remove(quest.id);
        collaboratedQuests.put(quest.id, new QuestReceipt(owner, quest.id, definition(quest), publication, at));
        trim(collaboratedQuests, MAX_QUESTS);
    }
    public synchronized boolean confirmsCollaboratedQuest(String owner, Quest quest) {
        if (quest == null || !valid(owner) || !Quest.DONE.equals(quest.status()) || !hasCheckableStep(quest)) return false;
        QuestReceipt receipt = collaboratedQuests.get(quest.id);
        return receipt != null && owner.equals(receipt.owner) && definition(quest).equals(receipt.definition)
                && quest.doneAt >= receipt.at;
    }
    public static boolean hasCheckableStep(Quest quest) {
        if (quest == null || quest.steps == null || quest.steps.isEmpty()) return false;
        for (Step step : quest.steps) {
            if (step != null && CHECKABLE_STEP_TYPES.contains(Step.storedType(step.type))) return true;
        }
        return false;
    }
    /** Text-free receipt for an item whose recipe, info, or card was looked up and delivered in chat. */
    public synchronized void itemPublished(String owner, String itemId, int baselineCount, String publication, long at) {
        String normalized = normalizeItemId(itemId);
        if (!valid(owner) || normalized == null || baselineCount < 0 || !valid(publication) || at <= 0) return;
        ItemReceipt existing = items.get(normalized);
        int keptBaseline = existing != null && owner.equals(existing.owner)
                ? Math.min(existing.baselineCount, baselineCount) : baselineCount;
        items.remove(normalized);
        items.put(normalized, new ItemReceipt(owner, normalized, keptBaseline, publication, at));
        trim(items, MAX_ITEMS);
    }
    public synchronized boolean hasPendingItems(String owner) {
        if (!valid(owner) || items.isEmpty()) return false;
        for (ItemReceipt receipt : items.values()) {
            if (owner.equals(receipt.owner)) return true;
        }
        return false;
    }
    public synchronized List<String> pendingItemIds(String owner, long now) {
        if (!valid(owner) || items.isEmpty()) return List.of();
        pruneItems(now);
        List<String> out = new ArrayList<>();
        for (ItemReceipt receipt : items.values()) {
            if (owner.equals(receipt.owner)) out.add(receipt.itemId);
        }
        return out;
    }
    /** Consumes a matching item receipt when crafted/placed after advice delivery. */
    public synchronized Optional<AffinityEvent> itemCraftedOrPlaced(String owner, String itemId,
                                                                    String displayName, long now) {
        String normalized = normalizeItemId(itemId);
        if (!valid(owner) || normalized == null || now <= 0) return Optional.empty();
        pruneItems(now);
        ItemReceipt receipt = items.get(normalized);
        if (receipt == null || !owner.equals(receipt.owner) || now < receipt.at) return Optional.empty();
        items.remove(normalized);
        return Optional.of(itemFollowThroughEvent(normalized, displayName));
    }
    /** Consumes a matching item receipt when live inventory rises strictly above the pre-advice baseline. */
    public synchronized Optional<AffinityEvent> itemAcquiredInInventory(String owner, String itemId,
                                                                        int liveCount, String displayName, long now) {
        String normalized = normalizeItemId(itemId);
        if (!valid(owner) || normalized == null || liveCount <= 0 || now <= 0) return Optional.empty();
        pruneItems(now);
        ItemReceipt receipt = items.get(normalized);
        if (receipt == null || !owner.equals(receipt.owner) || now < receipt.at
                || liveCount <= receipt.baselineCount) return Optional.empty();
        items.remove(normalized);
        return Optional.of(itemFollowThroughEvent(normalized, displayName));
    }
    /** Atomically settles an item advice follow-through with full rollback on persistence failure. */
    public static boolean settleItemCraftOrPlace(CompanionState state, String itemId, String displayName, long now) {
        if (state == null || itemId == null || itemId.isBlank()) return false;
        return settleItem(state, () -> state.publishedAdviceEvidence()
                .itemCraftedOrPlaced(state.affinityOwnerKey(), itemId, displayName, now));
    }
    public static boolean settleItemInventory(CompanionState state, String itemId, int liveCount,
                                              String displayName, long now) {
        if (state == null || itemId == null || itemId.isBlank() || liveCount <= 0) return false;
        return settleItem(state, () -> state.publishedAdviceEvidence()
                .itemAcquiredInInventory(state.affinityOwnerKey(), itemId, liveCount, displayName, now));
    }
    private static boolean settleItem(CompanionState state, java.util.function.Supplier<Optional<AffinityEvent>> check) {
        synchronized (state) {
            JsonObject before = state.publishedAdviceEvidence().toJson();
            Optional<AffinityEvent> maybe = check.get();
            if (maybe.isEmpty()) {
                if (before.equals(state.publishedAdviceEvidence().toJson()) || state.saveMeta()) return false;
                state.publishedAdviceEvidence().restore(before);
                return false;
            }
            AffinityPolicy.Result result = AffinityPolicy.apply(state, maybe.get());
            if (result.status() == AffinityPolicy.Status.UNAVAILABLE) {
                state.publishedAdviceEvidence().restore(before);
                return false;
            }
            if (result.status() == AffinityPolicy.Status.DUPLICATE && !state.saveMeta()) {
                state.publishedAdviceEvidence().restore(before);
                return false;
            }
            return result.changed();
        }
    }
    private static AffinityEvent itemFollowThroughEvent(String itemId, String displayName) {
        String label = displayName == null || displayName.isBlank() ? itemId : displayName.trim();
        return new AffinityEvent("advice:item:" + itemId,
                AffinityPolicy.SOURCE_GAMEPLAY, Affinity.TRUST, 1,
                "照着刚查的资料做出了「" + label + "」");
    }
    private void pruneItems(long now) {
        if (now <= 0) return;
        items.values().removeIf(r -> r == null || now < r.at || now - r.at > ITEM_ADVICE_TTL_MS);
    }
    public static String normalizeItemId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > 192 || !trimmed.contains(":")) return null;
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || colon >= trimmed.length() - 1) return null;
        return trimmed;
    }
    public synchronized void goalPublished(String owner, String set, String node, String branch,
                                            String publication, long at) {
        if (!valid(owner) || !valid(set) || !valid(node) || !valid(publication) || at <= 0) return;
        GoalReceipt receipt = new GoalReceipt(owner, set, node, branch == null ? "" : branch, publication, at);
        line = receipt;
        if (!receipt.branch.isBlank()) {
            String key = set + "\u0000" + receipt.branch;
            branches.remove(key); branches.put(key, receipt); trim(branches, MAX_BRANCHES);
        }
    }
    /** Consumes the first actual choice, including agreement; mere viewing never calls this. */
    public synchronized Optional<AffinityEvent> branchChoice(String owner, String set, String branch,
                                                             String node, long at) {
        String key = set + "\u0000" + branch;
        GoalReceipt receipt = branches.get(key);
        if (!matches(receipt, owner, at) || !valid(node)) return Optional.empty();
        branches.remove(key);
        return receipt.node.equals(node) ? Optional.empty() : Optional.of(deviation(receipt, "branch"));
    }
    /** Only a newly completed objective is evidence of advancing a different goal line. */
    public synchronized Optional<AffinityEvent> goalAdvanced(String owner, String actualSet, long at) {
        GoalReceipt receipt = line;
        if (!matches(receipt, owner, at) || !valid(actualSet)) return Optional.empty();
        line = null;
        return receipt.set.equals(actualSet) ? Optional.empty() : Optional.of(deviation(receipt, "line"));
    }
    private static AffinityEvent deviation(GoalReceipt receipt, String kind) {
        // One published recommendation can explain only one surprising choice, not two rewards.
        return new AffinityEvent("advice:deviation:" + receipt.publication,
                AffinityPolicy.SOURCE_GOAL, Affinity.CURIOSITY, 1,
                "玩家实际选择了与已发布" + ("branch".equals(kind) ? "分支" : "目标线") + "建议不同的方向");
    }
    private static boolean matches(GoalReceipt receipt, String owner, long at) {
        return receipt != null && Objects.equals(owner, receipt.owner) && at >= receipt.at;
    }
    private static boolean valid(String value) { return value != null && !value.isBlank() && value.length() <= 2048; }
    private static <T> void trim(LinkedHashMap<String,T> map, int max) {
        while (map.size() > max) map.remove(map.keySet().iterator().next());
    }
    public synchronized JsonObject toJson() {
        Gson gson = new Gson(); JsonObject out = new JsonObject();
        out.add("quests", gson.toJsonTree(quests.values()));
        out.add("branches", gson.toJsonTree(branches.values()));
        if (!collaboratedQuests.isEmpty()) out.add("collaboratedQuests", gson.toJsonTree(collaboratedQuests.values()));
        if (!items.isEmpty()) out.add("items", gson.toJsonTree(items.values()));
        if (line != null) out.add("line", gson.toJsonTree(line));
        return out;
    }
    public synchronized void restore(JsonObject json) {
        quests.clear(); collaboratedQuests.clear(); branches.clear(); items.clear(); line = null;
        if (json == null) return;
        Gson gson = new Gson();
        if (json.has("quests") && json.get("quests").isJsonArray()) for (JsonElement e : json.getAsJsonArray("quests")) {
            try {
                QuestReceipt q = gson.fromJson(e, QuestReceipt.class);
                if (q != null && valid(q.owner) && valid(q.id) && valid(q.publication)
                        && q.definition != null && q.definition.matches("[0-9a-f]{64}") && q.at > 0) quests.put(q.id, q);
            } catch (RuntimeException ignored) { }
            trim(quests, MAX_QUESTS);
        }
        if (json.has("collaboratedQuests") && json.get("collaboratedQuests").isJsonArray()) for (JsonElement e : json.getAsJsonArray("collaboratedQuests")) {
            try {
                QuestReceipt q = gson.fromJson(e, QuestReceipt.class);
                if (q != null && valid(q.owner) && valid(q.id) && valid(q.publication)
                        && q.definition != null && q.definition.matches("[0-9a-f]{64}") && q.at > 0) collaboratedQuests.put(q.id, q);
            } catch (RuntimeException ignored) { }
            trim(collaboratedQuests, MAX_QUESTS);
        }
        if (json.has("branches") && json.get("branches").isJsonArray()) for (JsonElement e : json.getAsJsonArray("branches")) {
            GoalReceipt g = readGoal(gson,e);
            if (g != null && !g.branch.isBlank()) branches.put(g.set + "\u0000" + g.branch,g);
            trim(branches, MAX_BRANCHES);
        }
        if (json.has("items") && json.get("items").isJsonArray()) for (JsonElement e : json.getAsJsonArray("items")) {
            try {
                ItemReceipt item = gson.fromJson(e, ItemReceipt.class);
                String normalized = item == null ? null : normalizeItemId(item.itemId);
                if (item != null && valid(item.owner) && normalized != null && item.baselineCount >= 0
                        && valid(item.publication) && item.at > 0) {
                    items.put(normalized, new ItemReceipt(item.owner, normalized, item.baselineCount, item.publication, item.at));
                }
            } catch (RuntimeException ignored) { }
            trim(items, MAX_ITEMS);
        }
        if (json.has("line")) line = readGoal(gson,json.get("line"));
    }
    private static GoalReceipt readGoal(Gson gson, JsonElement e) {
        try {
            GoalReceipt g = gson.fromJson(e,GoalReceipt.class);
            return g != null && valid(g.owner) && valid(g.set) && valid(g.node) && valid(g.publication)
                    && g.branch != null && g.branch.length() <= 2048 && g.at > 0 ? g : null;
        } catch (RuntimeException ignored) { return null; }
    }
    /** Progress and mutable server receipt metadata do not change a task's definition. */
    public static String definition(Quest quest) {
        JsonObject json = new Gson().toJsonTree(quest).getAsJsonObject();
        for (String key : List.of("doneAt","abandonedAt","completedBy","affinityOrigin","ftbMirroredCompletion")) json.remove(key);
        if (json.has("steps") && json.get("steps").isJsonArray()) for (JsonElement e : json.getAsJsonArray("steps")) {
            if (e.isJsonObject()) for (String key : List.of("status","progress","startedAt","completedAt")) e.getAsJsonObject().remove(key);
        }
        if (json.has("rewards") && json.get("rewards").isJsonArray()) for (JsonElement e : json.getAsJsonArray("rewards"))
            if (e.isJsonObject()) e.getAsJsonObject().remove("claimedAt");
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
