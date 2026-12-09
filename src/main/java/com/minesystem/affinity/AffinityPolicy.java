package com.minesystem.affinity;

import com.minesystem.state.CompanionState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The single write path for relationship evidence and its rolling movement limits. */
public final class AffinityPolicy {
    public static final String SOURCE_GAMEPLAY = "gameplay";
    public static final String SOURCE_GOAL = "goal";
    public static final String SOURCE_QUEST = "quest";
    public static final String SOURCE_AI = "ai";
    public static final String SOURCE_NEGLECT = "neglect";
    public static final String SOURCE_INTEGRATION = "integration";
    public static final String SOURCE_LEGACY = "legacy";
    public static final String AI_MARKER = "\u0000ai";
    public static final int AI_DAILY_CAP = 12;
    public static final long AI_DAY_MILLIS = 24L * 60 * 60 * 1000;

    private AffinityPolicy() { }

    public static boolean isGameplayCappedSource(String source) {
        return SOURCE_GAMEPLAY.equals(source) || SOURCE_GOAL.equals(source) || SOURCE_QUEST.equals(source);
    }

    public static int gameplayCap(String dimension) {
        return switch (dimension == null ? "" : dimension) {
            case Affinity.REGARD -> 3;
            case Affinity.TRUST -> 4;
            case Affinity.FAMILIARITY -> 2;
            case Affinity.CURIOSITY -> 3;
            case Affinity.CLOSENESS -> 2;
            default -> 0;
        };
    }

    public enum Status { APPLIED, DUPLICATE, REJECTED, NO_CHANGE, UNAVAILABLE }
    public record Result(Status status, int applied, int before, int after, String message) {
        public boolean changed() { return status == Status.APPLIED && applied != 0; }
    }

    public static Result apply(CompanionState state, AffinityEvent event) {
        if (state == null || event == null) return new Result(state == null ? Status.UNAVAILABLE : Status.REJECTED,
                0, 0, 0, state == null ? "state unavailable" : "event is null");
        List<Result> results = applyAll(state, List.of(event));
        return results.isEmpty() ? new Result(Status.UNAVAILABLE, 0, 0, 0, "state unavailable") : results.get(0);
    }

    /** Batch validation precedes all writes; persistence failure restores every in-memory ledger. */
    public static List<Result> applyAll(CompanionState state, List<AffinityEvent> events) {
        if (events == null || events.isEmpty()) return List.of();
        if (state == null) {
            List<Result> out = new ArrayList<>();
            for (int i = 0; i < events.size(); i++) out.add(new Result(Status.UNAVAILABLE, 0, 0, 0, "state unavailable"));
            return out;
        }
        synchronized (state) {
            for (AffinityEvent event : events) {
                String issue = validate(event);
                if (issue != null) return rejectedBatch(state, events, issue);
            }
            String gameplayIssue = capIssue(state, events, false);
            String aiIssue = gameplayIssue == null ? capIssue(state, events, true) : null;
            if (gameplayIssue != null || aiIssue != null) {
                String issue = gameplayIssue != null ? gameplayIssue : aiIssue;
                Set<String> rejectedBefore = state.affinityLog().rejectedEventIds();
                for (AffinityEvent event : events) {
                    if (!event.eventId().isBlank()
                            && !state.affinityLog().containsEvent(event.eventId(), event.dimension()))
                        state.affinityLog().rememberRejected(event.eventId(), event.dimension());
                }
                if (!state.saveMeta()) {
                    state.affinityLog().restoreRejectedEventIds(rejectedBefore);
                    return unavailableBatch(state, events);
                }
                return rejectedBatch(state, events, issue);
            }

            Map<String, Integer> affinityBefore = state.affinity().snapshot();
            List<AffinityLog.Entry> rowsBefore = state.affinityLog().all();
            Set<String> idsBefore = state.affinityLog().eventIds();
            Set<String> rejectedBefore = state.affinityLog().rejectedEventIds();
            List<AffinityLog.SourceMovement> movementsBefore = state.affinityLog().sourceMovements();
            List<Result> results = new ArrayList<>();
            boolean changed = false;
            for (AffinityEvent event : events) {
                Result result = applyLocked(state, event);
                results.add(result);
                changed |= result.changed();
            }
            boolean idsChanged = !idsBefore.equals(state.affinityLog().eventIds());
            if ((changed || idsChanged) && !state.saveMeta()) {
                for (Map.Entry<String, Integer> entry : affinityBefore.entrySet()) state.affinity().set(entry.getKey(), entry.getValue());
                state.affinityLog().restore(rowsBefore, idsBefore);
                state.affinityLog().restoreRejectedEventIds(rejectedBefore);
                state.affinityLog().restoreSourceMovements(movementsBefore);
                return unavailableBatch(state, events);
            }
            return results;
        }
    }

    public static Result apply(CompanionState state, String dimension, int delta, String evidence, String source) {
        return apply(state, new AffinityEvent("", source, dimension, delta, evidence));
    }

    public static String validate(AffinityEvent event) {
        if (event == null) return "event is null";
        if (!List.of(Affinity.DIMENSIONS).contains(event.dimension())) return "unknown dimension '" + event.dimension() + "'";
        if (event.delta() == 0) return "delta must not be zero";
        if (event.evidence().isBlank()) return "evidence is required";
        if (Affinity.REGARD.equals(event.dimension()) && event.delta() < 0) {
            if (!SOURCE_NEGLECT.equals(event.source())) return "regard does not decrease from ordinary evidence";
            if (event.delta() < -2) return "neglect may lower regard by at most 2 per confirmed pattern";
        }
        if (Affinity.FAMILIARITY.equals(event.dimension()) && event.delta() < 0) return "familiarity does not decrease from an event";
        return null;
    }

    private static Result applyLocked(CompanionState state, AffinityEvent event) {
        if (!event.eventId().isBlank() && state.affinityLog().containsEvent(event.eventId(), event.dimension())) {
            int value = state.affinity().get(event.dimension());
            return new Result(Status.DUPLICATE, 0, value, value, "event already applied");
        }
        if (state.affinityLog().containsRejectedEvent(event.eventId(), event.dimension())) {
            int value = state.affinity().get(event.dimension());
            return new Result(Status.DUPLICATE, 0, value, value, "event was previously rejected");
        }
        int before = state.affinity().get(event.dimension());
        boolean allowRegardLoss = SOURCE_NEGLECT.equals(event.source()) && event.delta() < 0 && event.delta() >= -2;
        int applied = state.affinity().apply(event.dimension(), event.delta(), Affinity.TRUST.equals(event.dimension()), allowRegardLoss);
        int after = state.affinity().get(event.dimension());
        if (applied == 0) {
            state.affinityLog().rememberApplied(event.eventId(), event.dimension());
            return new Result(Status.NO_CHANGE, 0, before, after, "value did not change");
        }
        state.affinityLog().recordVerified(event.dimension(), applied, event.evidence(),
                sourceOf(event.source()), event.eventId(), before, after, isTrustedBossRecognition(event));
        return new Result(Status.APPLIED, applied, before, after, "applied");
    }

    private static String capIssue(CompanionState state, List<AffinityEvent> events, boolean ai) {
        long since = System.currentTimeMillis() - AI_DAY_MILLIS;
        Map<String, Long> pending = new HashMap<>();
        Set<String> pendingIds = new java.util.HashSet<>();
        Affinity preview = new Affinity();
        state.affinity().snapshot().forEach(preview::set);
        String source = ai ? SOURCE_AI : SOURCE_GAMEPLAY;
        for (AffinityEvent event : events) {
            if (!event.eventId().isBlank() && (state.affinityLog().containsEvent(event.eventId(), event.dimension())
                    || state.affinityLog().containsRejectedEvent(event.eventId(), event.dimension()))) continue;
            if (!event.eventId().isBlank()
                    && !pendingIds.add(event.eventId() + "\u0000" + event.dimension())) continue;
            boolean allowRegardLoss = SOURCE_NEGLECT.equals(event.source()) && event.delta() < 0 && event.delta() >= -2;
            int actual = preview.apply(event.dimension(), event.delta(), Affinity.TRUST.equals(event.dimension()), allowRegardLoss);
            boolean matching = ai ? isAiEvent(event) : isGameplayCappedSource(event.source());
            if (!matching || isTrustedBossRecognition(event)) continue;
            int limit = ai ? AI_DAILY_CAP : gameplayCap(event.dimension());
            long moved = state.affinityLog().sourceMovementSince(source, event.dimension(), since);
            long requested = pending.getOrDefault(event.dimension(), 0L) + Math.abs((long) actual);
            if (moved + requested > limit) return (ai ? "daily limit" : "daily gameplay limit")
                    + " for " + event.dimension() + " reached (" + limit + ")";
            pending.put(event.dimension(), requested);
        }
        return null;
    }

    /** Exact built-in boss fact; excluded from both cap and its movement ledger. */
    public static boolean isBossExemptFact(String source, String dimension, int delta, String eventId) {
        return SOURCE_GAMEPLAY.equals(source) && Affinity.REGARD.equals(dimension) && delta == 8
                && ("recognition:milestone:minecraft:ender_dragon".equals(eventId)
                || "recognition:milestone:minecraft:wither".equals(eventId));
    }
    private static boolean isTrustedBossRecognition(AffinityEvent event) {
        return isBossExemptFact(event.source(), event.dimension(), event.delta(), event.eventId());
    }

    private static List<Result> unavailableBatch(CompanionState state, List<AffinityEvent> events) {
        List<Result> results = new ArrayList<>();
        for (AffinityEvent event : events) {
            int value = state.affinity().get(event.dimension());
            results.add(new Result(Status.UNAVAILABLE, 0, value, value, "affinity state persistence failed"));
        }
        return results;
    }

    private static List<Result> rejectedBatch(CompanionState state, List<AffinityEvent> events, String problem) {
        List<Result> out = new ArrayList<>();
        for (AffinityEvent event : events) {
            String dimension = event == null ? "" : event.dimension();
            int value = state.affinity().get(dimension);
            out.add(new Result(Status.REJECTED, 0, value, value, problem));
        }
        return out;
    }
    private static boolean isAiEvent(AffinityEvent event) {
        return SOURCE_AI.equals(event.source()) || event.evidence().startsWith(AI_MARKER);
    }
    private static String sourceOf(String source) { return source == null || source.isBlank() ? SOURCE_LEGACY : source; }
}
