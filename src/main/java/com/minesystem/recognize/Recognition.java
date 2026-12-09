package com.minesystem.recognize;

import com.minesystem.affinity.Affinity;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One thing the companion noticed happening in the world.
 *
 * <p>This is the neutral half of a recognition: what happened, said the way a
 * witness would state it. It deliberately carries no persona voice — the phrasing
 * that reaches the player is the model's job, guided by the persona. If
 * recognizers had to write in-character themselves, every one of them would need
 * to know the character, and third parties could not reasonably add any.
 *
 * @param type       journal kind, e.g. {@code first_craft}; a {@code first_} prefix
 *                   makes {@link com.minesystem.journal.EventJournal} record it
 *                   only once per subject
 * @param subject    what it was about (an item id, a dimension, an entity id)
 * @param detail     human-readable extra, shown in the journal entry
 * @param narration  one neutral sentence, used when the companion brings it up
 * @param affinity   relationship movement; empty for purely informational events
 * @param expression optional expression name to use when speaking of it, or null
 * @param once       record at most once per subject, for kinds the {@code first_}
 *                   naming convention does not cover
 */
public record Recognition(
        String type,
        String subject,
        String detail,
        String narration,
        Map<String, Integer> affinity,
        String expression,
        boolean once,
        Map<String, String> affinityEventIds) {

    public Recognition(String type, String subject, String detail, String narration,
                       Map<String, Integer> affinity, String expression, boolean once) {
        this(type, subject, detail, narration, affinity, expression, once, Map.of());
    }

    public Recognition {
        affinityEventIds = affinityEventIds == null ? Map.of() : Map.copyOf(affinityEventIds);
    }

    public Recognition withAffinityEventId(String dimension, String eventId) {
        Map<String, String> ids = new LinkedHashMap<>(affinityEventIds);
        ids.put(dimension, eventId);
        return new Recognition(type, subject, detail, narration, affinity, expression, once, ids);
    }

    /** A recognition that only records, with no relationship effect or expression. */
    public static Recognition note(String type, String subject, String detail, String narration) {
        return new Recognition(type, subject, detail, narration, Map.of(), null, false);
    }

    /** Fluent affinity movement; the personality tables stay the only source of scale. */
    public Recognition withAffinity(String dimension, int delta) {
        Map<String, Integer> moved = new LinkedHashMap<>(affinity);
        moved.merge(dimension, delta, Integer::sum);
        return new Recognition(type, subject, detail, narration, moved, expression, once, affinityEventIds);
    }

    /** Fluent expression, chosen from the names the persona actually declares. */
    public Recognition withExpression(String name) {
        return new Recognition(type, subject, detail, narration, affinity, name, once, affinityEventIds);
    }

    /** Marks this as belonging to a subject that should only be recorded once. */
    public Recognition withOnce() {
        return new Recognition(type, subject, detail, narration, affinity, expression, true, affinityEventIds);
    }

    /** Convenience for the common "crafting something new" style of regard bump. */
    public Recognition withRegard(int delta) {
        return withAffinity(Affinity.REGARD, delta);
    }

    public JsonObject toJson() {
        JsonObject object = new JsonObject();
        object.addProperty("type", type);
        object.addProperty("subject", subject);
        object.addProperty("detail", detail);
        if (expression != null) object.addProperty("expression", expression);
        return object;
    }
}
