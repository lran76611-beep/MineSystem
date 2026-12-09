package com.minesystem.affinity;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Bounded, private-text-free evidence for successfully published conversation turns. */
public final class ConversationAffinityEvidence {
    private static final Gson GSON = new Gson();
    private static final int MAX_OPENINGS = 8;
    private static final long CLOSENESS_WINDOW_MS = 5 * 60_000L;
    private static final long CURIOSITY_WINDOW_MS = 10 * 60_000L;
    private static final int MAX_CLOSENESS_PER_DAY = 2;

    public record Award(String dimension, String eventId) { }

    public static final class Opening {
        public String id = "";
        public long at;
        public boolean question;
        public boolean closenessConsumed;
        public boolean curiosityConsumed;
        public Opening() { }
        Opening(String id, long at, boolean question) {
            this.id = id;
            this.at = at;
            this.question = question;
        }
    }

    public String ownerKey = "";
    public String sessionKey = "";
    public String roundsDay = "";
    public int successfulRounds;
    public boolean roundAwarded;
    public String closenessDay = "";
    public int closenessAwards;
    public List<Opening> openings = new ArrayList<>();
    private transient boolean boundPending;

    /** Owner changes reset owner-scoped counters; session changes discard pending openings only. */
    public synchronized void bind(String owner, String session) {
        owner = owner == null ? "" : owner;
        session = session == null ? "" : session;
        if (!ownerKey.equals(owner)) {
            openings.clear();
            roundsDay = "";
            successfulRounds = 0;
            roundAwarded = false;
            closenessDay = "";
            closenessAwards = 0;
        } else if (!sessionKey.equals(session)) {
            openings.clear();
        }
        ownerKey = owner;
        sessionKey = session;
        boundPending = true;
    }

    /** Called only after a specifically proactive message has been successfully published. */
    public synchronized void publishedOpening(String text, long now) {
        if (!boundPending || text == null || text.isBlank() || now < 0) return;
        prune(now);
        String trimmed = text.stripTrailing();
        boolean question = trimmed.endsWith("?") || trimmed.endsWith("？");
        openings.add(new Opening(UUID.randomUUID().toString(), now, question));
        while (openings.size() > MAX_OPENINGS) openings.remove(0);
    }

    /** Called only after successful publication of the final reply to an actual user turn. */
    public synchronized List<Award> completedUserTurn(long responseAt, LocalDate day) {
        List<Award> awards = new ArrayList<>();
        if (!boundPending || day == null || responseAt < 0) return awards;
        String date = day.toString();
        if (!date.equals(roundsDay)) {
            roundsDay = date;
            successfulRounds = 0;
            roundAwarded = false;
        }
        if (successfulRounds < 10) successfulRounds++;
        if (successfulRounds == 10 && !roundAwarded) {
            awards.add(new Award(Affinity.FAMILIARITY, "conversation:round:" + date));
            roundAwarded = true;
        }
        if (!date.equals(closenessDay)) {
            closenessDay = date;
            closenessAwards = 0;
        }
        prune(responseAt);
        Opening closeness = null;
        Opening question = null;
        for (Opening opening : openings) {
            long age = responseAt - opening.at;
            if (!opening.closenessConsumed && age >= 0 && age <= CLOSENESS_WINDOW_MS
                    && (closeness == null || opening.at > closeness.at)) closeness = opening;
            if (opening.question && age >= 0 && age <= CURIOSITY_WINDOW_MS
                    && (question == null || opening.at > question.at)) question = opening;
        }
        if (closeness != null) {
            closeness.closenessConsumed = true;
            if (closenessAwards < MAX_CLOSENESS_PER_DAY) {
                closenessAwards++;
                awards.add(new Award(Affinity.CLOSENESS, "conversation:opening:" + closeness.id + ":closeness"));
            }
        }
        if (question != null && !question.curiosityConsumed) {
            question.curiosityConsumed = true;
            awards.add(new Award(Affinity.CURIOSITY, "conversation:opening:" + question.id + ":curiosity"));
        }
        return awards;
    }

    private void prune(long now) {
        openings.removeIf(o -> o == null || o.id == null || o.id.isBlank() || now < o.at
                || now - o.at > CURIOSITY_WINDOW_MS);
    }

    public synchronized void clearPending() { openings.clear(); boundPending = false; }
    public synchronized JsonObject toJson() { return GSON.toJsonTree(this).getAsJsonObject(); }

    public static ConversationAffinityEvidence fromJson(JsonObject json) {
        ConversationAffinityEvidence restored = json == null ? null : GSON.fromJson(json, ConversationAffinityEvidence.class);
        if (restored == null) restored = new ConversationAffinityEvidence();
        if (restored.openings == null) restored.openings = new ArrayList<>();
        if (restored.openings.size() > MAX_OPENINGS)
            restored.openings = new ArrayList<>(restored.openings.subList(restored.openings.size() - MAX_OPENINGS, restored.openings.size()));
        restored.successfulRounds = Math.max(0, Math.min(10, restored.successfulRounds));
        restored.closenessAwards = Math.max(0, Math.min(MAX_CLOSENESS_PER_DAY, restored.closenessAwards));
        restored.boundPending = false;
        return restored;
    }

    public synchronized void copyFrom(ConversationAffinityEvidence other) {
        if (other == null) return;
        ownerKey = other.ownerKey == null ? "" : other.ownerKey;
        sessionKey = other.sessionKey == null ? "" : other.sessionKey;
        roundsDay = other.roundsDay == null ? "" : other.roundsDay;
        successfulRounds = Math.max(0, Math.min(10, other.successfulRounds));
        roundAwarded = other.roundAwarded;
        closenessDay = other.closenessDay == null ? "" : other.closenessDay;
        closenessAwards = Math.max(0, Math.min(MAX_CLOSENESS_PER_DAY, other.closenessAwards));
        openings = new ArrayList<>();
        if (other.openings != null) for (Opening opening : other.openings)
            if (opening != null) openings.add(GSON.fromJson(GSON.toJson(opening), Opening.class));
        while (openings.size() > MAX_OPENINGS) openings.remove(0);
        boundPending = false;
    }
}
