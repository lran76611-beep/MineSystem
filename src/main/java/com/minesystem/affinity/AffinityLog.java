package com.minesystem.affinity;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
/**
 * Why a dimension moved. The reason is not decoration: the companion is told the
 * recent reasons, not the raw numbers, so this log is how it explains itself.
 *
 * <p>New entries also carry source, event id and before/after values. The extra
 * fields are deliberately optional so old slot files remain readable.
 */
public class AffinityLog {

    public static final int MAX_ENTRIES = 80;
    private static final Gson GSON = new Gson();

    public static class Entry {
        public long at;
        public String dimension;
        public int delta;
        /** Legacy and player-facing explanation. */
        public String reason;
        /** Where the evidence came from: gameplay, goal, quest, ai, or integration. */
        public String source;
        /** Stable event key used for idempotence; blank means legacy/unkeyed. */
        public String eventId;
        public int before;
        public int after;
        /** Verified before clamping; absent in legacy rows. */
        public boolean bossCapExempt;
        /** Original negative values for the one-time legacy floor correction. */
        public java.util.Map<String, Integer> migrationBefore;

        public Entry() {
        }

        public Entry(String dimension, int delta, String reason) {
            this(dimension, delta, reason, "legacy", "", 0, 0);
        }

        public Entry(String dimension, int delta, String reason, String source,
                     String eventId, int before, int after) {
            this.at = System.currentTimeMillis();
            this.dimension = dimension;
            this.delta = delta;
            this.reason = reason == null ? "" : reason;
            this.source = source == null ? "" : source;
            this.eventId = eventId == null ? "" : eventId;
            this.before = before;
            this.after = after;
        }

        public JsonObject toJson() {
            return GSON.toJsonTree(this).getAsJsonObject();
        }
    }

    /** Durable source movement keeps policy limits correct after display-log eviction. */
    public static class SourceMovement {
        public long at;
        public String source;
        public String dimension;
        public long amount;

        public SourceMovement() {
        }

        public SourceMovement(long at, String source, String dimension, long amount) {
            this.at = at;
            this.source = source == null ? "" : source;
            this.dimension = dimension == null ? "" : dimension;
            this.amount = amount;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    /** Durable idempotence keys are kept separately from the bounded display log. */
    private final Set<String> appliedEventIds = new LinkedHashSet<>();
    private final Set<String> rejectedEventIds = new LinkedHashSet<>();
    /** Durable source totals are separate from the bounded display log as well. */
    private final List<SourceMovement> sourceMovements = new ArrayList<>();
    /** One batch audit receipt, excluded from reward/source movement accounting. */
    public synchronized void recordLegacyFloorMigration(java.util.Map<String, Integer> before) {
        final String id = "legacy-affinity-floor-0-100";
        if (before == null || before.isEmpty() || containsEvent(id, "all")) return;
        Entry entry = new Entry("all", 0, "Legacy affinity values were normalized to the supported floor.",
                "legacy", id, 0, 0);
        entry.migrationBefore = new java.util.LinkedHashMap<>(before);
        entries.add(entry);
        rememberApplied(id, "all");
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
    }

    public synchronized void record(String dimension, int delta, String reason) {
        record(dimension, delta, reason, "legacy", "", 0, 0);
    }

    public synchronized void record(String dimension, int delta, String reason,
                                     String source, String eventId, int before, int after) {
        recordVerified(dimension, delta, reason, source, eventId, before, after,
                AffinityPolicy.isBossExemptFact(source, dimension, delta, eventId));
    }

    synchronized void recordVerified(String dimension, int delta, String reason,
                                     String source, String eventId, int before, int after, boolean bossCapExempt) {
        if (delta == 0) return;
        Entry entry = new Entry(dimension, delta, reason, source, eventId, before, after);
        entry.bossCapExempt = bossCapExempt;
        entries.add(entry);
        rememberApplied(eventId, dimension);
        if (isAiEvidence(entry)) {
            sourceMovements.add(new SourceMovement(entry.at, AffinityPolicy.SOURCE_AI, entry.dimension, Math.abs((long) delta)));
        } else if (AffinityPolicy.isGameplayCappedSource(entry.source) && !isBossExemptEntry(entry)) {
            sourceMovements.add(new SourceMovement(entry.at, AffinityPolicy.SOURCE_GAMEPLAY, entry.dimension, Math.abs((long) delta)));
        }
        pruneSourceMovements(System.currentTimeMillis() - AffinityPolicy.AI_DAY_MILLIS);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
    }

    synchronized void rememberApplied(String eventId, String dimension) {
        if (eventId != null && !eventId.isBlank()) appliedEventIds.add(eventKey(eventId, dimension));
    }

    private static boolean isBossExemptEntry(Entry entry) {
        return AffinityPolicy.isBossExemptFact(entry.source, entry.dimension, entry.delta, entry.eventId)
                || (entry.bossCapExempt && entry.delta > 0 && entry.delta <= 8
                && AffinityPolicy.isBossExemptFact(entry.source, entry.dimension, 8, entry.eventId));
    }

    /** Total AI movement for a dimension in the rolling policy window. */
    public synchronized long sourceMovementSince(String source, String dimension, long sinceMillis) {
        long total = 0;
        for (SourceMovement movement : sourceMovements) {
            if (movement.at < sinceMillis) continue;
            if ((source == null || source.equals(movement.source))
                    && (dimension == null || dimension.equals(movement.dimension))) {
                total += movement.amount;
            }
        }
        return total;
    }

    public synchronized List<SourceMovement> sourceMovements() {
        return new ArrayList<>(sourceMovements);
    }

    /** Restores the durable source ledger written by newer slot files. */
    public synchronized void restoreSourceMovements(List<SourceMovement> restored) {
        sourceMovements.clear();
        if (restored == null) return;
        for (SourceMovement movement : restored) {
            if (movement == null || movement.amount <= 0 || movement.dimension == null
                    || movement.dimension.isBlank()) continue;
            sourceMovements.add(new SourceMovement(movement.at, movement.source,
                    movement.dimension, movement.amount));
        }
    }

    /** True when this event/dimension pair was already applied. */
    public synchronized boolean containsEvent(String eventId, String dimension) {
        if (eventId == null || eventId.isBlank()) return false;
        if (dimension != null && (appliedEventIds.contains(eventKey(eventId, dimension))
                || appliedEventIds.contains(eventId))) return true;
        for (Entry entry : entries) {
            if (eventId.equals(entry.eventId)
                    && (dimension == null || dimension.equals(entry.dimension))) return true;
        }
        return false;
    }

    /** Idempotence keys survive the bounded recent-evidence log in slot.json. */
    public synchronized Set<String> eventIds() {
        return new LinkedHashSet<>(appliedEventIds);
    }

    /** Restores legacy entries and the optional durable idempotence keys. */
    public synchronized void restore(List<Entry> restored, Set<String> rememberedEventIds) {
        restore(restored);
        if (rememberedEventIds != null) {
            for (String eventId : rememberedEventIds) {
                if (eventId != null && !eventId.isBlank()) appliedEventIds.add(eventId);
            }
        }
    }

    public synchronized boolean containsRejectedEvent(String eventId, String dimension) {
        return eventId != null && !eventId.isBlank()
                && (rejectedEventIds.contains(eventKey(eventId, dimension)) || rejectedEventIds.contains(eventId));
    }
    public synchronized Set<String> rejectedEventIds() { return new LinkedHashSet<>(rejectedEventIds); }
    public synchronized void rememberRejected(String eventId, String dimension) {
        if (eventId != null && !eventId.isBlank()) rejectedEventIds.add(eventKey(eventId, dimension));
    }
    public synchronized void restoreRejectedEventIds(Set<String> ids) {
        rejectedEventIds.clear();
        if (ids != null) for (String id : ids) if (id != null && !id.isBlank()) rejectedEventIds.add(id);
    }
    public synchronized List<Entry> recent(int count) {
        int start = Math.max(0, entries.size() - Math.max(0, count));
        return new ArrayList<>(entries.subList(start, entries.size()));
    }

    /** Total movement of a dimension within the last {@code millis}. */
    public synchronized int movementSince(String dimension, long sinceMillis) {
        int total = 0;
        for (Entry entry : entries) {
            if (entry.at < sinceMillis) continue;
            if (dimension == null || dimension.equals(entry.dimension)) total += entry.delta;
        }
        return total;
    }

    public synchronized void clear() {
        entries.clear();
        appliedEventIds.clear();
        rejectedEventIds.clear();
        sourceMovements.clear();
    }
    public synchronized List<Entry> all() {
        return new ArrayList<>(entries);
    }

    public synchronized void restore(List<Entry> restored) {
        entries.clear();
        appliedEventIds.clear();
        sourceMovements.clear();
        rejectedEventIds.clear();
        if (restored != null) {
            for (Entry entry : restored) {
                if (entry == null) continue;
                entries.add(entry);
                if (entry.eventId != null && !entry.eventId.isBlank())
                    appliedEventIds.add(eventKey(entry.eventId, entry.dimension));
                if (isAiEvidence(entry)) sourceMovements.add(new SourceMovement(entry.at, AffinityPolicy.SOURCE_AI, entry.dimension, Math.abs((long) entry.delta)));
                else if (AffinityPolicy.isGameplayCappedSource(entry.source)
                        && !isBossExemptEntry(entry))
                    sourceMovements.add(new SourceMovement(entry.at, AffinityPolicy.SOURCE_GAMEPLAY, entry.dimension, Math.abs((long) entry.delta)));
            }
        }
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
    }

    private static boolean isAiEvidence(Entry entry) {
        return entry != null && (AffinityPolicy.SOURCE_AI.equals(entry.source)
                || (entry.reason != null && entry.reason.startsWith(AffinityPolicy.AI_MARKER)));
    }

    /**
     * Player- and prompt-facing explanation text with internal or legacy corrupted AI prefixes stripped.
     *
     * <p>Earlier builds prepended {@link AffinityPolicy#AI_MARKER} ({@code "\u0000ai"}) to AI reasons
     * before {@link AffinityEvent} ran {@link String#trim()}, which stripped {@code '\u0000'} and
     * persisted bare {@code "ai"} glued onto non-ASCII Chinese reasons. Strip both forms here so
     * existing saves render cleanly without mutating legitimate English words like {@code "air"}.
     */
    public static String displayReason(Entry entry) {
        return entry == null ? "" : displayReason(entry.reason, entry.source);
    }

    public static String displayReason(String reason, String source) {
        if (reason == null || reason.isBlank()) return "";
        String text = reason;
        if (text.startsWith(AffinityPolicy.AI_MARKER)) {
            text = text.substring(AffinityPolicy.AI_MARKER.length());
        } else if (AffinityPolicy.SOURCE_AI.equals(source)
                && text.startsWith("ai")
                && text.length() > 2
                && text.charAt(2) > 0x7F) {
            text = text.substring(2);
        }
        return text.trim();
    }

    private void pruneSourceMovements(long sinceMillis) {
        sourceMovements.removeIf(movement -> movement == null || movement.at < sinceMillis);
    }

    private static String eventKey(String eventId, String dimension) {
        return eventId + "\u0000" + String.valueOf(dimension);
    }
}
