package com.minesystem.persona;

import com.minesystem.affinity.Affinity;
import com.google.gson.Gson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Durable, persona-scoped unlock, delivery, and manual-read progress. */
public final class StoryProgress {
    public static final int VERSION = 1;
    public Map<String, Set<String>> unlocked = new LinkedHashMap<>();
    public Map<String, Set<String>> pending = new LinkedHashMap<>();
    public Map<String, Set<String>> presented = new LinkedHashMap<>();
    /** Manual read receipts are independent of unlock and in-character delivery state. */
    public Map<String, Set<String>> read = new LinkedHashMap<>();

    /** Marks newly eligible chapters and returns whether persistence changed. */
    public synchronized boolean refresh(Persona persona, Affinity affinity) {
        if (persona == null || persona.backstory == null || persona.backstory.chapters == null) return false;
        ensureMaps();
        String personaId = safePersonaId(persona.id);
        Map<String, Integer> current = affinity == null ? Map.of() : affinity.snapshot();
        Set<String> known = values(unlocked, personaId);
        Set<String> waiting = values(pending, personaId);
        Set<String> done = values(presented, personaId);
        boolean changed = false;
        for (Persona.Chapter chapter : persona.backstory.chapters) {
            if (chapter == null || chapter.id == null || chapter.id.isBlank() || !chapter.unlockedBy(current)) continue;
            if (known == null || !known.contains(chapter.id)) {
                set(unlocked, personaId).add(chapter.id);
                known = values(unlocked, personaId);
                changed = true;
            }
            if ((done == null || !done.contains(chapter.id))
                    && (waiting == null || !waiting.contains(chapter.id))) {
                set(pending, personaId).add(chapter.id);
                waiting = values(pending, personaId);
                changed = true;
            }
        }
        return changed;
    }

    /** First pending chapter in authored order, or null. */
    public synchronized Persona.Chapter firstPending(Persona persona) {
        if (persona == null || persona.backstory == null || persona.backstory.chapters == null) return null;
        Set<String> waiting = values(pending, safePersonaId(persona.id));
        Set<String> known = values(unlocked, safePersonaId(persona.id));
        if (waiting == null || known == null) return null;
        for (Persona.Chapter chapter : persona.backstory.chapters) {
            if (chapter != null && chapter.id != null && known.contains(chapter.id) && waiting.contains(chapter.id)) return chapter;
        }
        return null;
    }

    public synchronized boolean isPending(String personaId, String chapterId) { return contains(pending, personaId, chapterId); }
    public synchronized boolean isPresented(String personaId, String chapterId) { return contains(presented, personaId, chapterId); }
    public synchronized boolean isUnlocked(String personaId, String chapterId) { return contains(unlocked, personaId, chapterId); }
    public synchronized boolean isRead(String personaId, String chapterId) { return contains(read, personaId, chapterId); }

    /** Persists a manual receipt only for an unlocked chapter; delivery flags are untouched. */
    public synchronized boolean markRead(String personaId, String chapterId) {
        if (chapterId == null || chapterId.isBlank() || !isUnlocked(personaId, chapterId)) return false;
        ensureMaps();
        return set(read, personaId).add(chapterId);
    }

    public record ChapterState(boolean unlocked, boolean pending, boolean presented) { }

    public synchronized ChapterState chapterState(String personaId, String chapterId) {
        return new ChapterState(isUnlocked(personaId, chapterId), isPending(personaId, chapterId),
                isPresented(personaId, chapterId));
    }

    /** Commits one successful delivery. Reading does not call or alter this method. */
    public synchronized boolean markPresented(String personaId, String chapterId) {
        if (chapterId == null || chapterId.isBlank()) return false;
        ensureMaps();
        String id = safePersonaId(personaId);
        boolean changed = set(presented, id).add(chapterId);
        set(pending, id).remove(chapterId);
        set(unlocked, id).add(chapterId);
        return changed;
    }

    public synchronized List<String> presentedIds(String personaId) {
        Set<String> done = values(presented, safePersonaId(personaId));
        return done == null ? List.of() : new ArrayList<>(done);
    }

    /** Defensive normalisation after Gson reads an old or hand-edited slot. */
    public synchronized void normalize() {
        unlocked = normalizeMap(unlocked);
        pending = normalizeMap(pending);
        presented = normalizeMap(presented);
        read = normalizeMap(read);
        for (String personaId : new ArrayList<>(presented.keySet())) {
            Set<String> done = presented.get(personaId);
            set(unlocked, personaId).addAll(done);
            set(pending, personaId).removeAll(done);
        }
        for (String personaId : new ArrayList<>(pending.keySet())) {
            Set<String> waiting = pending.get(personaId);
            Set<String> known = unlocked.get(personaId);
            if (known == null) pending.remove(personaId);
            else {
                waiting.retainAll(known);
                if (waiting.isEmpty() && !presented.containsKey(personaId)) pending.remove(personaId);
            }
        }
        for (String personaId : new ArrayList<>(read.keySet())) {
            Set<String> known = unlocked.get(personaId);
            if (known == null) read.remove(personaId);
            else read.get(personaId).retainAll(known);
        }
    }

    public synchronized String toJson() {
        return new Gson().toJson(this);
    }

    private static Map<String, Set<String>> normalizeMap(Map<String, Set<String>> input) {
        Map<String, Set<String>> output = new LinkedHashMap<>();
        if (input == null) return output;
        for (Map.Entry<String, Set<String>> entry : input.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) continue;
            LinkedHashSet<String> values = new LinkedHashSet<>();
            if (entry.getValue() != null) for (String value : entry.getValue())
                if (value != null && !value.isBlank()) values.add(value);
            if (!values.isEmpty()) output.put(entry.getKey(), values);
        }
        return output;
    }

    private void ensureMaps() {
        if (unlocked == null) unlocked = new LinkedHashMap<>();
        if (pending == null) pending = new LinkedHashMap<>();
        if (presented == null) presented = new LinkedHashMap<>();
        if (read == null) read = new LinkedHashMap<>();
    }
    private static Set<String> set(Map<String, Set<String>> map, String personaId) {
        return map.computeIfAbsent(safePersonaId(personaId), ignored -> new LinkedHashSet<>());
    }
    private static Set<String> values(Map<String, Set<String>> map, String personaId) {
        return map == null ? null : map.get(safePersonaId(personaId));
    }
    private static String safePersonaId(String id) { return id == null || id.isBlank() ? "observer" : id; }
    private static boolean contains(Map<String, Set<String>> map, String personaId, String chapterId) {
        if (chapterId == null || chapterId.isBlank()) return false;
        Set<String> values = values(map, personaId);
        return values != null && values.contains(chapterId);
    }
}
