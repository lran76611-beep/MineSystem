package com.minesystem.affinity;

/**
 * One auditable piece of evidence that may change the companion's standing.
 *
 * <p>The event id is stable for a fact that must only count once, and unique for
 * a repeated observation such as a login. Source is data rather than an enum so
 * integrations can add a useful label without changing the save format.
 */
public record AffinityEvent(
        String eventId,
        String source,
        String dimension,
        int delta,
        String evidence) {

    public AffinityEvent {
        eventId = eventId == null ? "" : eventId.trim();
        source = source == null ? "" : source.trim();
        dimension = dimension == null ? "" : dimension.trim();
        String rawEvidence = evidence == null ? "" : evidence;
        if (rawEvidence.startsWith(AffinityPolicy.AI_MARKER)) {
            rawEvidence = rawEvidence.substring(AffinityPolicy.AI_MARKER.length());
            if (source.isBlank() || AffinityPolicy.SOURCE_LEGACY.equals(source)) {
                source = AffinityPolicy.SOURCE_AI;
            }
        }
        evidence = rawEvidence.trim();
    }

    public boolean usable() {
        return !dimension.isBlank() && !evidence.isBlank();
    }

    public static AffinityEvent of(String eventId, String source, String dimension,
                                   int delta, String evidence) {
        return new AffinityEvent(eventId, source, dimension, delta, evidence);
    }
}
