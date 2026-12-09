package com.minesystem.state;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.affinity.ConversationAffinityEvidence;
import com.minesystem.goals.GoalProgress;
import com.minesystem.journal.EventJournal;
import com.minesystem.persona.StoryProgress;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;

/**
 * Everything the companion remembers, split along one deliberate line:
 *
 * <ul>
 *   <li><b>Per slot</b> - persona choice, affinity standing and story progress. These are the
 *       relationship with the player in this save slot; a new world or slot starts its own line.</li>
 *   <li><b>Per world/slot</b> - journal, goal progress and chat log. These are the specific
 *       history of one world and relationship line; mixing them across saves would confuse the
 *       companion's account of events.</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionState {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private final File worldDir;      // the slot's folder
    private final File metaFile;      // slot.json inside it
    private String personaId = "observer";
    private final Affinity affinity = new Affinity();
    /** True only when the persisted slot contains every dimension needed for an honest preview. */
    private boolean affinitySnapshotAvailable;
    private final AffinityLog affinityLog = new AffinityLog();
    private final ConversationAffinityEvidence conversationAffinityEvidence = new ConversationAffinityEvidence();
    private final com.minesystem.affinity.PublishedAdviceEvidence publishedAdviceEvidence = new com.minesystem.affinity.PublishedAdviceEvidence();
    private final StoryProgress storyProgress = new StoryProgress();
    // A legacy snapshot or a legal effective unlock keeps names from regressing under new caps.
    private final java.util.Map<String, java.util.Map<String, Integer>> nameUnlockEvidence = new java.util.LinkedHashMap<>();

    /** Pending one-time legacy floor correction; retained until data, audit and receipt commit together. */
    private java.util.Map<String, Integer> pendingAffinityFloorMigration;
    private File pendingAffinityFloorMigrationSource;
    private EventJournal journal;
    private GoalProgress goalProgress;

    private int affinitySaveTransactionDepth;
    private final boolean readOnly;
    /**
     * Journal timestamp already reacted to by unprompted speech for this save.
     * Persisted because otherwise every restart would treat the whole journal as
     * news and the companion would greet the player with week-old events.
     */
    private long lastProactiveJournalAt;
    /** Whether this save's greeting has been said; one per save. */
    private boolean firstMeetingDone;
    private boolean goalInvitationOffered;
    /** Fingerprint of the concrete dialogue included in the last successful review. */
    private String lastAffinityReviewEvidenceHash = "";
    /** Last Minecraft day whose conversation-based affinity review completed successfully. */
    private long lastAffinityReviewDay = -1L;


    private CompanionState(File slotDir) {
        this(slotDir, false);
    }

    private CompanionState(File slotDir, boolean readOnly) {
        this.worldDir = slotDir;
        this.metaFile = new File(slotDir, "slot.json");
        this.readOnly = readOnly;
    }

    /** Loads the state stored in one slot's folder. */
    public static CompanionState load(File slotDir) {
        if (!slotDir.exists() && !slotDir.mkdirs()) {
            LOGGER.warn("[minesystem] cannot create slot dir {}", slotDir);
        }
        CompanionState state = new CompanionState(slotDir);
        state.loadMeta(true);
        state.loadWorld();
        return state;
    }

    /** Loads an existing slot without creating directories, normalizing files, or saving. */
    public static CompanionState loadReadOnly(File slotDir, String expectedSlotId, String expectedPersonaId) {
        if (slotDir == null || expectedSlotId == null || expectedPersonaId == null
                || !slotDir.isDirectory() || !expectedSlotId.equals(slotDir.getName())) return null;
        File meta = new File(slotDir, "slot.json");
        if (!meta.isFile()) return null;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(meta.toPath(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            String owner = CompanionSlots.personaFromMetadata(root, expectedSlotId);
            if (owner == null || !expectedPersonaId.equals(owner)) return null;
        } catch (Exception invalid) {
            return null;
        }
        CompanionState state = new CompanionState(slotDir, true);
        state.loadMeta(false);
        if (!expectedPersonaId.equals(state.personaId())) return null;
        state.loadSavedGoalsReadOnly();
        return state;
    }

    /** Immutable activity projection sourced only from this slot's persisted files. */
    public record InspectionStats(Integer messageCount, Long firstMessageAt, Long lastMessageAt,
                                  Integer completedTasks, Integer completedGoals) { }

    public static InspectionStats inspectionStatsReadOnly(File slotDir) {
        Integer messages = null;
        Long first = null, last = null;
        if (slotDir != null && slotDir.isDirectory()) {
            File chat = new File(slotDir, "chat.jsonl");
            if (chat.isFile()) {
                messages = 0;
                try (var reader = Files.newBufferedReader(chat.toPath(), StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank()) continue;
                        try {
                            JsonElement parsed = JsonParser.parseString(line);
                            if (!parsed.isJsonObject()) throw new IllegalArgumentException("chat record is not an object");
                            JsonObject row = parsed.getAsJsonObject();
                            if (!row.has("role") || !row.get("role").isJsonPrimitive()
                                    || !row.get("role").getAsJsonPrimitive().isString())
                                throw new IllegalArgumentException("chat record has no string role");
                            String role = row.get("role").getAsString();
                            if (row.has("ts") && !row.get("ts").isJsonNull()) {
                                if (!isNonnegativeIntegralLong(row.get("ts")))
                                    throw new IllegalArgumentException("chat timestamp is not a nonnegative integer");
                                long at = row.get("ts").getAsLong();
                                if (at > 0 && ("user".equals(role) || "assistant".equals(role))) {
                                    first = first == null ? at : Math.min(first, at);
                                    last = last == null ? at : Math.max(last, at);
                                }
                            }
                            if ("user".equals(role) || "assistant".equals(role)) messages++;
                        } catch (Exception invalid) {
                            messages = null;
                            first = last = null;
                            break;
                        }
                    }
                } catch (Exception unreadable) { messages = null; first = last = null; }
            }
        }
        return new InspectionStats(messages, first, last,
                completedTasksReadOnly(slotDir), completedGoalsReadOnly(slotDir));
    }

    /** Completion count requires a server-settled receipt; null means unavailable or malformed. */
    public static Integer completedTasksReadOnly(File slotDir) {
        java.util.List<InspectionQuest> quests = inspectionQuestsReadOnly(slotDir);
        if (quests == null) return null;
        int count = 0;
        for (InspectionQuest stored : quests) {
            com.minesystem.tasks.Quest quest = stored.quest();
            if (quest.isAbandoned() || com.minesystem.tasks.Quest.ABANDONED.equals(stored.persistedStatus())) continue;
            if (quest.doneAt > 0) count++;
        }
        return count;
    }

    /** Counts persisted quests that are not settled, completed, or abandoned; null means unavailable. */
    public static Integer ongoingTasksReadOnly(File slotDir) {
        java.util.List<InspectionQuest> quests = inspectionQuestsReadOnly(slotDir);
        if (quests == null) return null;
        int count = 0;
        for (InspectionQuest stored : quests) {
            com.minesystem.tasks.Quest quest = stored.quest();
            if (com.minesystem.tasks.Quest.DONE.equals(stored.persistedStatus())
                    || com.minesystem.tasks.Quest.ABANDONED.equals(stored.persistedStatus())
                    || quest.doneAt > 0 || quest.isAbandoned()
                    || com.minesystem.tasks.Quest.DONE.equals(quest.status())
                    || com.minesystem.tasks.Quest.ABANDONED.equals(quest.status())) continue;
            if (!com.minesystem.tasks.Quest.ACTIVE.equals(quest.status())) return null;
            count++;
        }
        return count;
    }

    private record InspectionQuest(com.minesystem.tasks.Quest quest, String persistedStatus) { }

    /** Parse only persisted quest records; malformed rows must not look like an empty count. */
    private static java.util.List<InspectionQuest> inspectionQuestsReadOnly(File slotDir) {
        if (slotDir == null || !slotDir.isDirectory()) return null;
        File file = new File(slotDir, "quests.json");
        if (!file.isFile()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            if (!parsed.isJsonArray()) return null;
            java.util.List<InspectionQuest> quests = new java.util.ArrayList<>();
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (JsonElement item : parsed.getAsJsonArray()) {
                if (!item.isJsonObject()) return null;
                JsonObject stored = item.getAsJsonObject();
                if (!hasNonblankString(stored, "id") || !ids.add(stored.get("id").getAsString())
                        || !validOptionalTimestamp(stored, "abandonedAt")
                        || !validOptionalTimestamp(stored, "doneAt")) return null;
                String persistedStatus = null;
                if (stored.has("status")) {
                    JsonElement status = stored.get("status");
                    if (!status.isJsonPrimitive() || !status.getAsJsonPrimitive().isString()) return null;
                    persistedStatus = status.getAsString();
                    if (!com.minesystem.tasks.Quest.ACTIVE.equals(persistedStatus)
                            && !com.minesystem.tasks.Quest.DONE.equals(persistedStatus)
                            && !com.minesystem.tasks.Quest.ABANDONED.equals(persistedStatus)) return null;
                }
                if (stored.has("steps")) {
                    if (!stored.get("steps").isJsonArray()) return null;
                    for (JsonElement step : stored.getAsJsonArray("steps")) {
                        if (!step.isJsonObject()) return null;
                        JsonObject stepObject = step.getAsJsonObject();
                        if (stepObject.has("status")) {
                            JsonElement status = stepObject.get("status");
                            if (!status.isJsonPrimitive() || !status.getAsJsonPrimitive().isString()) return null;
                            String value = status.getAsString();
                            if (!com.minesystem.tasks.Step.PENDING.equals(value)
                                    && !com.minesystem.tasks.Step.DONE.equals(value)
                                    && !com.minesystem.tasks.Step.FAILED.equals(value)) return null;
                        }
                    }
                }
                com.minesystem.tasks.Quest quest = GSON.fromJson(stored, com.minesystem.tasks.Quest.class);
                if (quest == null || quest.id == null || quest.id.isBlank() || quest.steps == null) return null;
                for (com.minesystem.tasks.Step step : quest.steps) {
                    if (step == null || step.status == null
                            || (!com.minesystem.tasks.Step.PENDING.equals(step.status)
                            && !com.minesystem.tasks.Step.DONE.equals(step.status)
                            && !com.minesystem.tasks.Step.FAILED.equals(step.status))) return null;
                }
                quests.add(new InspectionQuest(quest, persistedStatus));
            }
            return quests;
        } catch (Exception invalid) { return null; }
    }

    private static boolean hasNonblankString(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive()
                && object.get(key).getAsJsonPrimitive().isString() && !object.get(key).getAsString().isBlank();
    }

    private static boolean validOptionalTimestamp(JsonObject object, String key) {
        return !object.has(key) || isNonnegativeIntegralLong(object.get(key));
    }

    private static boolean isNonnegativeIntegralLong(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return false;
        try {
            return new java.math.BigDecimal(value.getAsString()).longValueExact() >= 0L;
        } catch (RuntimeException invalid) { return false; }
    }

    private static boolean isIntegralInt(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return false;
        try {
            new java.math.BigDecimal(value.getAsString()).intValueExact();
            return true;
        } catch (RuntimeException invalid) { return false; }
    }

    /** Completion count from the slot's authoritative saved goals file; null means unavailable. */
    public static Integer completedGoalsReadOnly(File slotDir) {
        if (slotDir == null || !slotDir.isDirectory()) return null;
        File file = new File(slotDir, "goals.json");
        if (!file.isFile()) return null;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!root.has("completed") || !root.get("completed").isJsonArray()) return null;
            int count = 0;
            for (JsonElement item : root.getAsJsonArray("completed")) {
                if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()
                        || item.getAsString().isBlank()) return null;
                count++;
            }
            return count;
        } catch (Exception invalid) { return null; }
    }



    /** Stores a receipt only for this state's owner and an already unlocked chapter. */
    public synchronized boolean recordReadChapter(String expectedPersonaId, String chapterId) {
        if (readOnly || expectedPersonaId == null || !expectedPersonaId.equals(personaId)
                || !storyProgress.isUnlocked(personaId, chapterId)) return false;
        if (storyProgress.isRead(personaId, chapterId)) return true;
        if (!storyProgress.markRead(personaId, chapterId)) return false;
        if (saveMeta()) return true;
        java.util.Set<String> read = storyProgress.read.get(personaId);
        if (read != null) read.remove(chapterId);
        return false;
    }



    private void loadSavedGoalsReadOnly() {
        File file = new File(worldDir, "goals.json");
        if (!file.isFile()) return;
        try {
            goalProgress = GoalProgress.fromJson(JsonParser.parseString(
                    Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (Exception ignored) { goalProgress = null; }
    }


    // ---- accessors ---------------------------------------------------------

    public String personaId() {
        return personaId;
    }

    public void setPersonaId(String id) {
        if (id == null || id.isBlank()) return;
        personaId = id;
        saveMeta();
    }

    public Affinity affinity() {
        return affinity;
    }
    public ConversationAffinityEvidence conversationAffinityEvidence() { return conversationAffinityEvidence; }
    public com.minesystem.affinity.PublishedAdviceEvidence publishedAdviceEvidence() { return publishedAdviceEvidence; }

    /**
     * Atomically commits published conversation evidence and its affinity rewards.
     * Policy save requests are intercepted until both ledgers are ready; exactly one
     * durable metadata replacement follows, with full in-memory rollback on failure.
     */
    public synchronized boolean commitConversationAffinityTurn(String expectedOwner, String session,
            boolean userInitiated, boolean proactiveOpening, String publishedText, long at) {
        return commitConversationAffinityTurn(expectedOwner, session, userInitiated, proactiveOpening, publishedText, at, null);
    }
    public synchronized boolean commitConversationAffinityTurn(String expectedOwner, String session,
            boolean userInitiated, boolean proactiveOpening, String publishedText, long at,
            com.minesystem.affinity.AdvicePublication advice) {
        if (readOnly || expectedOwner == null || !expectedOwner.equals(affinityOwnerKey())
                || at < 0 || publishedText == null || publishedText.isBlank()
                || (!userInitiated && !proactiveOpening)) return false;
        java.util.Map<String, Integer> affinityBefore = affinity.snapshot();
        java.util.List<AffinityLog.Entry> rowsBefore = affinityLog.all();
        java.util.Set<String> idsBefore = affinityLog.eventIds();
        java.util.Set<String> rejectedBefore = affinityLog.rejectedEventIds();
        java.util.List<AffinityLog.SourceMovement> movementsBefore = affinityLog.sourceMovements();
        ConversationAffinityEvidence evidenceBefore = ConversationAffinityEvidence.fromJson(
                conversationAffinityEvidence.toJson());
        JsonObject adviceBefore = publishedAdviceEvidence.toJson();
        try {
            conversationAffinityEvidence.bind(expectedOwner, session);
            java.util.List<ConversationAffinityEvidence.Award> awards;
            if (proactiveOpening) {
                conversationAffinityEvidence.publishedOpening(publishedText, at);
                awards = java.util.List.of();
            } else {
                java.time.LocalDate day = java.time.LocalDate.ofInstant(
                        java.time.Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault());
                awards = conversationAffinityEvidence.completedUserTurn(at, day);
            }
            java.util.List<com.minesystem.affinity.AffinityEvent> events = new java.util.ArrayList<>();
            for (ConversationAffinityEvidence.Award award : awards) events.add(
                    new com.minesystem.affinity.AffinityEvent(award.eventId(),
                            com.minesystem.affinity.AffinityPolicy.SOURCE_GAMEPLAY,
                            award.dimension(), 1, conversationAwardReason(award)));
            affinitySaveTransactionDepth++;
            java.util.List<com.minesystem.affinity.AffinityPolicy.Result> results;
            try {
                if (advice != null && !advice.published(this, at))
                    throw new IllegalStateException("advice publication unavailable");
                results = com.minesystem.affinity.AffinityPolicy.applyAll(this, events);
            } finally { affinitySaveTransactionDepth--; }
            if (results.stream().anyMatch(r -> r.status() == com.minesystem.affinity.AffinityPolicy.Status.UNAVAILABLE))
                throw new IllegalStateException("conversation affinity policy unavailable");
            if (!saveMeta()) throw new IllegalStateException("conversation metadata persistence failed");
            return true;
        } catch (Throwable failure) {
            for (java.util.Map.Entry<String, Integer> entry : affinityBefore.entrySet()) affinity.set(entry.getKey(), entry.getValue());
            affinityLog.restore(rowsBefore, idsBefore);
            affinityLog.restoreRejectedEventIds(rejectedBefore);
            affinityLog.restoreSourceMovements(movementsBefore);
            conversationAffinityEvidence.copyFrom(evidenceBefore);
            publishedAdviceEvidence.restore(adviceBefore);
            return false;
        }
    }
    public String affinityOwnerKey() { return worldDir.getAbsolutePath() + "\u0000" + personaId; }

    static String conversationAwardReason(ConversationAffinityEvidence.Award award) {
        if (award == null || award.dimension() == null) return "完成了一轮对话交流";
        return switch (award.dimension()) {
            case Affinity.FAMILIARITY -> "今天一起聊满了十轮";
            case Affinity.CLOSENESS -> "回应了她的主动搭话";
            case Affinity.CURIOSITY -> "回答了她主动问起的问题";
            default -> "完成了一轮对话交流";
        };
    }

    public boolean hasAffinitySnapshot() { return affinitySnapshotAvailable; }
    /** A read-only projection; accumulation and audit always use affinity(). */
    public Affinity effectiveAffinity() {
        return com.minesystem.affinity.AffinityStages.current()
                .project(affinity, affinityGoalSet(), goalProgress);
    }

    public java.util.Map<String, Integer> affinityCaps() {
        return com.minesystem.affinity.AffinityStages.current()
                .caps(affinityGoalSet(), goalProgress);
    }

    private com.minesystem.goals.GoalSet affinityGoalSet() {
        if (goalProgress == null || goalProgress.goalSetId == null || goalProgress.goalSetId.isBlank()) return null;
        return com.minesystem.goals.GoalRegistry.all().get(goalProgress.goalSetId);
    }

    /** Previously delivered names remain usable without opening new facets above the cap. */
    public synchronized java.util.List<String> knownNames(com.minesystem.persona.Persona persona) {
        if (persona == null) return java.util.List.of();
        java.util.Map<String, Integer> effective = effectiveAffinity().snapshot();
        java.util.List<String> names = persona.knownNames(effective);
        if (persona.realNameUnlocked(effective) && (nameUnlockEvidence.get(persona.id) == null
                || !persona.realNameUnlocked(nameUnlockEvidence.get(persona.id)))) {
            nameUnlockEvidence.put(persona.id, effective);
            saveMeta();
        }
        java.util.Map<String, Integer> historical = nameUnlockEvidence.get(persona.id);
        if (historical != null && persona.realNameUnlocked(historical)
                && !names.contains(persona.realName.trim())) names.add(persona.realName.trim());
        if (persona.realName != null && !persona.realName.isBlank()
                && persona.backstory != null && persona.backstory.chapters != null) {
            for (com.minesystem.persona.Persona.Chapter chapter : persona.backstory.chapters) {
                if (chapter != null && chapter.text != null && chapter.text.contains(persona.realName)
                        && storyProgress.isPresented(persona.id, chapter.id)) {
                    if (!names.contains(persona.realName.trim())) names.add(persona.realName.trim());
                    break;
                }
            }
        }
        return names;
    }

    public AffinityLog affinityLog() {
        return affinityLog;
    }

    public StoryProgress storyProgress() {
        return storyProgress;
    }

    public EventJournal journal() {
        return journal;
    }

    /** Journal timestamp invisible to unprompted speech; see the field's note. */
    public long lastProactiveJournalAt() {
        return lastProactiveJournalAt;
    }

    public void setLastProactiveJournalAt(long value) {
        if (value <= lastProactiveJournalAt) return;
        lastProactiveJournalAt = value;
        saveMeta();
    }
    /** Restores a proactive journal watermark after a request that never completed. */
    public synchronized void restoreLastProactiveJournalAt(long value) {
        long restored = Math.max(0L, value);
        if (restored == lastProactiveJournalAt) return;
        lastProactiveJournalAt = restored;
        saveMeta();
    }

    public boolean goalInvitationOffered() { return goalInvitationOffered; }

    /** Persist the offer so a refusal or a restart cannot turn it into repeated pressure. */
    public void markGoalInvitationOffered() {
        goalInvitationOffered = true;
        saveMeta();
    }

    /** Roll back an offer claimed for a proactive request rejected before admission. */
    public void restoreGoalInvitationOffered(boolean value) {
        if (goalInvitationOffered == value) return;
        goalInvitationOffered = value;
        saveMeta();
    }

    public boolean firstMeetingDone() {
        return firstMeetingDone;
    }

    public void markFirstMeetingDone() {
        if (firstMeetingDone) return;
        firstMeetingDone = true;
        saveMeta();
    }

    /** Hands the greeting back after a failed attempt, so it can be tried again. */
    public void clearFirstMeeting() {
        if (!firstMeetingDone) return;
        firstMeetingDone = false;
        saveMeta();
    }

    public synchronized long lastAffinityReviewDay() {
        return lastAffinityReviewDay;
    }

    public synchronized String lastAffinityReviewEvidenceHash() {
        return lastAffinityReviewEvidenceHash;
    }

    /** Persists a successful daily review without allowing time or evidence to move backwards. */
    public synchronized boolean markAffinityReviewDay(long day) {
        return markAffinityReviewDay(day, lastAffinityReviewEvidenceHash);
    }

    /** Records both the successful day and the evidence that was actually reviewed. */
    public synchronized boolean markAffinityReviewDay(long day, String evidenceHash) {
        if (day < 0 || day <= lastAffinityReviewDay) return true;
        long previousDay = lastAffinityReviewDay;
        String previousHash = lastAffinityReviewEvidenceHash;
        lastAffinityReviewDay = day;
        lastAffinityReviewEvidenceHash = evidenceHash == null ? "" : evidenceHash;
        if (saveMeta()) return true;
        lastAffinityReviewDay = previousDay;
        lastAffinityReviewEvidenceHash = previousHash;
        return false;
    }

    public GoalProgress goals() {
        return goalProgress;
    }

    public void setGoals(GoalProgress progress) {
        this.goalProgress = progress;
        saveWorld();
    }

    public File worldDir() {
        return worldDir;
    }

    /** Whether this state is an inspection-only projection and must never persist changes. */
    public boolean isReadOnly() {
        return readOnly;
    }

    // ---- persistence -------------------------------------------------------

    /** Reads persona and affinity from slot.json (or a migrated companion.json). */
    private void loadMeta(boolean normalizeStoryProgress) {
        File source = metaFile.isFile() ? metaFile : new File(worldDir, "companion.json");
        if (!source.isFile()) return;
        try {
            String raw = Files.readString(source.toPath(), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            java.util.Map<String, Integer> legacyNegativeAffinity = new java.util.LinkedHashMap<>();
            if (root.has("persona") && !root.get("persona").isJsonNull()) personaId = root.get("persona").getAsString();
            if (root.has("affinity") && root.get("affinity").isJsonObject()) {
                JsonObject values = root.getAsJsonObject("affinity");
                affinitySnapshotAvailable = java.util.Arrays.stream(Affinity.DIMENSIONS).allMatch(d -> values.has(d) && isIntegralInt(values.get(d)));
                for (var entry : values.entrySet()) {
                    if (!isIntegralInt(entry.getValue())) continue;
                    int value = entry.getValue().getAsInt();
                    if (java.util.List.of(Affinity.DIMENSIONS).contains(entry.getKey()) && value < 0) legacyNegativeAffinity.put(entry.getKey(), value);
                    affinity.set(entry.getKey(), value);
                }
            }
            if (root.has("nameUnlockEvidence") && root.get("nameUnlockEvidence").isJsonObject()) {
                for (var entry : root.getAsJsonObject("nameUnlockEvidence").entrySet()) {
                    if (!entry.getValue().isJsonObject()) continue;
                    java.util.Map<String, Integer> values = new java.util.LinkedHashMap<>();
                    for (var value : entry.getValue().getAsJsonObject().entrySet()) {
                        if (java.util.List.of(Affinity.DIMENSIONS).contains(value.getKey()) && value.getValue().isJsonPrimitive()
                                && value.getValue().getAsJsonPrimitive().isNumber()) values.put(value.getKey(), Affinity.clamp(value.getValue().getAsInt()));
                    }
                    nameUnlockEvidence.put(entry.getKey(), values);
                }
            } else nameUnlockEvidence.put(personaId, affinity.snapshot());
            if (root.has("lastProactiveJournalAt") && !root.get("lastProactiveJournalAt").isJsonNull()) lastProactiveJournalAt = root.get("lastProactiveJournalAt").getAsLong();
            if (root.has("firstMeetingDone") && !root.get("firstMeetingDone").isJsonNull()) firstMeetingDone = root.get("firstMeetingDone").getAsBoolean();
            if (root.has("goalInvitationOffered") && !root.get("goalInvitationOffered").isJsonNull()) goalInvitationOffered = root.get("goalInvitationOffered").getAsBoolean();
            if (root.has("lastAffinityReviewDay") && !root.get("lastAffinityReviewDay").isJsonNull()) lastAffinityReviewDay = root.get("lastAffinityReviewDay").getAsLong();
            if (root.has("lastAffinityReviewEvidenceHash") && !root.get("lastAffinityReviewEvidenceHash").isJsonNull()) lastAffinityReviewEvidenceHash = root.get("lastAffinityReviewEvidenceHash").getAsString();

            java.util.List<AffinityLog.Entry> restoredLog = new java.util.ArrayList<>();
            if (root.has("affinityLog") && root.get("affinityLog").isJsonArray()) for (JsonElement element : root.getAsJsonArray("affinityLog")) {
                if (element.isJsonObject()) restoredLog.add(GSON.fromJson(element, AffinityLog.Entry.class));
            }
            java.util.Set<String> rememberedEventIds = new java.util.LinkedHashSet<>();
            if (root.has("affinityEventIds") && root.get("affinityEventIds").isJsonArray()) for (JsonElement element : root.getAsJsonArray("affinityEventIds")) {
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() && !element.getAsString().isBlank()) rememberedEventIds.add(element.getAsString());
            }
            if (!restoredLog.isEmpty() || !rememberedEventIds.isEmpty()) affinityLog.restore(restoredLog, rememberedEventIds);
            java.util.Set<String> rejectedAffinityIds = new java.util.LinkedHashSet<>();
            if (root.has("affinityRejectedEventIds") && root.get("affinityRejectedEventIds").isJsonArray()) for (JsonElement element : root.getAsJsonArray("affinityRejectedEventIds"))
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) rejectedAffinityIds.add(element.getAsString());
            affinityLog.restoreRejectedEventIds(rejectedAffinityIds);
            if (root.has("affinitySourceMovements") && root.get("affinitySourceMovements").isJsonArray()) {
                java.util.List<AffinityLog.SourceMovement> movements = new java.util.ArrayList<>();
                for (JsonElement element : root.getAsJsonArray("affinitySourceMovements")) if (element.isJsonObject()) movements.add(GSON.fromJson(element, AffinityLog.SourceMovement.class));
                affinityLog.restoreSourceMovements(movements);
            }
            if (root.has("conversationAffinityEvidence") && root.get("conversationAffinityEvidence").isJsonObject()) conversationAffinityEvidence.copyFrom(ConversationAffinityEvidence.fromJson(root.getAsJsonObject("conversationAffinityEvidence")));
            if (root.has("publishedAdviceEvidence") && root.get("publishedAdviceEvidence").isJsonObject()) publishedAdviceEvidence.restore(root.getAsJsonObject("publishedAdviceEvidence"));
            if (root.has("storyProgress") && root.get("storyProgress").isJsonObject()) {
                StoryProgress restoredProgress = GSON.fromJson(root.getAsJsonObject("storyProgress"), StoryProgress.class);
                if (restoredProgress != null) {
                    storyProgress.unlocked = restoredProgress.unlocked;
                    storyProgress.pending = restoredProgress.pending;
                    storyProgress.presented = restoredProgress.presented;
                    storyProgress.read = restoredProgress.read == null ? new java.util.LinkedHashMap<>() : restoredProgress.read;
                    if (normalizeStoryProgress) storyProgress.normalize();
                }
            }
            if (!readOnly && !legacyNegativeAffinity.isEmpty()
                    && !affinityLog.containsEvent("legacy-affinity-floor-0-100", "all")) {
                pendingAffinityFloorMigration = new java.util.LinkedHashMap<>(legacyNegativeAffinity);
                pendingAffinityFloorMigrationSource = source;
                if (persistAffinityFloorMigration(source)) completeAffinityFloorMigration();
                else LOGGER.warn("[minesystem] legacy affinity floor migration persistence failed for {}; retrying on next save/load", source.getName());
            }
        } catch (Exception e) {
            LOGGER.warn("[minesystem] companion.json unreadable: {}", e.toString());
        }
    }

    private void loadWorld() {
        journal = EventJournal.load(new File(worldDir, "journal.json"));

        File goalsFile = new File(worldDir, "goals.json");
        if (goalsFile.isFile()) {
            try {
                String raw = Files.readString(goalsFile.toPath(), StandardCharsets.UTF_8);
                goalProgress = GoalProgress.fromJson(JsonParser.parseString(raw).getAsJsonObject());
            } catch (Exception e) {
                LOGGER.warn("[minesystem] goals.json unreadable: {}", e.toString());
            }
        }
        if (goalProgress == null) goalProgress = new GoalProgress();
    }

    /** Atomically patch only known negative dimensions and append the one-time audit/receipt. */
    private boolean persistAffinityFloorMigration(File source) {
        File tempFile = new File(source.getPath() + ".tmp");
        try {
            JsonObject root = JsonParser.parseString(Files.readString(source.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject affinityJson = root.has("affinity") && root.get("affinity").isJsonObject()
                    ? root.getAsJsonObject("affinity") : new JsonObject();
            for (String dimension : pendingAffinityFloorMigration.keySet()) affinityJson.addProperty(dimension, 0);
            root.add("affinity", affinityJson);
            JsonArray log = root.has("affinityLog") && root.get("affinityLog").isJsonArray()
                    ? root.getAsJsonArray("affinityLog") : new JsonArray();
            AffinityLog.Entry audit = new AffinityLog.Entry("all", 0,
                    "Legacy affinity values were normalized to the supported floor.",
                    "legacy", "legacy-affinity-floor-0-100", 0, 0);
            audit.migrationBefore = new java.util.LinkedHashMap<>(pendingAffinityFloorMigration);
            log.add(audit.toJson());
            root.add("affinityLog", log);
            JsonArray ids = root.has("affinityEventIds") && root.get("affinityEventIds").isJsonArray()
                    ? root.getAsJsonArray("affinityEventIds") : new JsonArray();
            ids.add("legacy-affinity-floor-0-100" + '\0' + "all");
            root.add("affinityEventIds", ids);
            Files.writeString(tempFile.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tempFile.toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tempFile.toPath(), source.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception e) {
            if (tempFile.isFile()) tempFile.delete();
            return false;
        }
    }

    private void completeAffinityFloorMigration() {
        affinityLog.recordLegacyFloorMigration(pendingAffinityFloorMigration);
        pendingAffinityFloorMigration = null;
        pendingAffinityFloorMigrationSource = null;
    }

    public synchronized boolean saveMeta() {
        if (readOnly) return false;
        if (affinitySaveTransactionDepth > 0) return true;
        if (pendingAffinityFloorMigration != null) {
            if (!persistPendingAffinitySave()) return false;
            completeAffinityFloorMigration();
            return true;
        }
        File tempFile = new File(metaFile.getPath() + ".tmp");
        try {
            JsonObject root = new JsonObject();
            if (metaFile.isFile()) {
                try {
                    root = JsonParser.parseString(Files.readString(metaFile.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (Exception ignored) { }
            } else {
                File legacy = new File(worldDir, "companion.json");
                if (legacy.isFile()) {
                    try { root = JsonParser.parseString(Files.readString(legacy.toPath(), StandardCharsets.UTF_8)).getAsJsonObject(); }
                    catch (Exception ignored) { }
                }
            }
            writeCurrentMetaFields(root, true);
            Files.writeString(tempFile.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            moveMetaTemp(tempFile);
            return true;
        } catch (Exception e) {
            if (tempFile.isFile()) tempFile.delete();
            LOGGER.warn("[minesystem] companion.json write failed: {}", e.toString());
            return false;
        }
    }

    /** Commit current state and a pending floor correction in one target-file replacement. */
    private boolean persistPendingAffinitySave() {
        File source = pendingAffinityFloorMigrationSource;
        File tempFile = new File(metaFile.getPath() + ".tmp");
        try {
            JsonObject root = new JsonObject();
            if (source != null && source.isFile())
                root = JsonParser.parseString(Files.readString(source.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject affinityJson = root.has("affinity") && root.get("affinity").isJsonObject()
                    ? root.getAsJsonObject("affinity") : new JsonObject();
            for (var entry : affinity.snapshot().entrySet()) affinityJson.addProperty(entry.getKey(), entry.getValue());
            root.add("affinity", affinityJson);

            JsonArray log = root.has("affinityLog") && root.get("affinityLog").isJsonArray()
                    ? root.getAsJsonArray("affinityLog") : new JsonArray();
            java.util.Set<String> historicalKeys = new java.util.LinkedHashSet<>();
            for (JsonElement element : log) if (element.isJsonObject()) historicalKeys.add(affinityLogKey(element.getAsJsonObject()));
            for (AffinityLog.Entry entry : affinityLog.all()) {
                JsonObject entryJson = entry.toJson();
                if (historicalKeys.add(affinityLogKey(entryJson))) log.add(entryJson);
            }
            AffinityLog.Entry audit = new AffinityLog.Entry("all", 0,
                    "Legacy affinity values were normalized to the supported floor.",
                    "legacy", "legacy-affinity-floor-0-100", 0, 0);
            audit.migrationBefore = new java.util.LinkedHashMap<>(pendingAffinityFloorMigration);
            log.add(audit.toJson());
            root.add("affinityLog", log);

            JsonArray ids = root.has("affinityEventIds") && root.get("affinityEventIds").isJsonArray()
                    ? root.getAsJsonArray("affinityEventIds") : new JsonArray();
            java.util.Set<String> eventIds = new java.util.LinkedHashSet<>();
            for (JsonElement id : ids) if (id.isJsonPrimitive()) eventIds.add(id.getAsString());
            eventIds.addAll(affinityLog.eventIds());
            eventIds.add("legacy-affinity-floor-0-100" + '\0' + "all");
            JsonArray mergedIds = new JsonArray();
            for (String id : eventIds) mergedIds.add(id);
            root.add("affinityEventIds", mergedIds);
            writeCurrentMetaFields(root, false);
            Files.writeString(tempFile.toPath(), GSON.toJson(root), StandardCharsets.UTF_8);
            moveMetaTemp(tempFile);
            return true;
        } catch (Exception e) {
            try { Files.deleteIfExists(tempFile.toPath()); } catch (Exception ignored) { }
            LOGGER.warn("[minesystem] companion.json pending migration save failed: {}", e.toString());
            return false;
        }
    }

    private static String affinityLogKey(JsonObject entry) {
        return jsonValue(entry, "at", "0") + "|" + jsonValue(entry, "dimension", "") + "|"
                + jsonValue(entry, "eventId", "") + "|" + jsonValue(entry, "delta", "0");
    }

    private static String jsonValue(JsonObject object, String name, String fallback) {
        return !object.has(name) || object.get(name).isJsonNull() ? fallback : object.get(name).getAsString();
    }

    private void writeCurrentMetaFields(JsonObject root, boolean writeAffinityHistory) {
        root.addProperty("persona", personaId);
        root.addProperty("lastProactiveJournalAt", lastProactiveJournalAt);
        root.addProperty("firstMeetingDone", firstMeetingDone);
        root.addProperty("goalInvitationOffered", goalInvitationOffered);
        root.addProperty("lastAffinityReviewDay", lastAffinityReviewDay);
        root.addProperty("lastAffinityReviewEvidenceHash", lastAffinityReviewEvidenceHash);
        if (writeAffinityHistory) {
            root.add("affinity", GSON.toJsonTree(affinity.snapshot()));
            JsonArray log = new JsonArray();
            for (AffinityLog.Entry entry : affinityLog.all()) log.add(entry.toJson());
            root.add("affinityLog", log);
            JsonArray eventIds = new JsonArray();
            for (String eventId : affinityLog.eventIds()) eventIds.add(eventId);
            root.add("affinityEventIds", eventIds);
        }
        root.add("nameUnlockEvidence", GSON.toJsonTree(nameUnlockEvidence));
        JsonArray rejectedEventIds = new JsonArray();
        for (String eventId : affinityLog.rejectedEventIds()) rejectedEventIds.add(eventId);
        root.add("affinityRejectedEventIds", rejectedEventIds);
        JsonArray sourceMovements = new JsonArray();
        for (AffinityLog.SourceMovement movement : affinityLog.sourceMovements()) sourceMovements.add(GSON.toJsonTree(movement));
        root.add("affinitySourceMovements", sourceMovements);
        root.add("storyProgress", GSON.toJsonTree(storyProgress));
        root.add("conversationAffinityEvidence", conversationAffinityEvidence.toJson());
        root.add("publishedAdviceEvidence", publishedAdviceEvidence.toJson());
    }

    private void moveMetaTemp(File tempFile) throws Exception {
        try {
            Files.move(tempFile.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(tempFile.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public synchronized boolean saveWorld() {
        if (readOnly) return false;
        if (goalProgress == null) return true;
        File goalsFile = new File(worldDir, "goals.json");
        File tempFile = new File(goalsFile.getPath() + ".tmp");
        try {
            Files.writeString(tempFile.toPath(), GSON.toJson(goalProgress.toJson()), StandardCharsets.UTF_8);
            try {
                Files.move(tempFile.toPath(), goalsFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tempFile.toPath(), goalsFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception e) {
            try { Files.deleteIfExists(tempFile.toPath()); } catch (Exception ignored) { }
            LOGGER.warn("[minesystem] goals.json write failed: {}", e.toString());
            return false;
        }
    }

    /**
     * Mirrors {@link com.minesystem.tasks.QuestStore}'s rule: sanitising loses
     * information for non-ASCII names, so a hash of the original is appended when
     * characters were dropped. Without it, differently-named CJK saves collide.
     */
    private static String safeName(String key) {
        if (key == null || key.isBlank()) return "default";
        String safe = key.trim().toLowerCase().replaceAll("[^a-z0-9._-]", "_");
        if (!safe.equals(key.trim().toLowerCase())) {
            safe = safe + "-" + Integer.toHexString(key.trim().hashCode());
        }
        if (safe.length() > 96) safe = safe.substring(0, 96);
        return safe.isBlank() ? "default" : safe;
    }
}
