package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Every spelling of an item a search should accept, and the rules for matching and ranking one.
 *
 * <p>Why this exists: the model is handed a player's sentence and has to turn it into an item, and
 * the tools accepted only an id or a name in the player's <em>current</em> language. A model working
 * in English therefore produced "Diamond Sword" for something whose id is {@code diamond_sword} and
 * matched nothing, and a player's own words only worked when the game was already in their language.
 * The answer is not a better guess. It is to register every spelling that is already true of an
 * item - its id, its bare path, its translation key, its name in the loaded language and its English
 * name - and to compare them with the separators flattened, so that a space, an underscore, a hyphen
 * and a dot are the same character to a search.
 *
 * <p>Ranking exists for the same reason matching does. A search for "sword" matches two hundred
 * things, the reply is paged, and the page is all the model gets to see - so which twenty come first
 * decides what it can answer with. Ordering by the registry would make that registration order,
 * which is an accident of loading. {@link #rank} orders by how well a spelling answers the query
 * instead: a name before an id before a translation key, an exact hit before a prefix before a
 * substring, and at equal strength the shorter spelling, since the closer name is the shorter one.
 *
 * <p>Pure on purpose: strings in, strings out, no game. Everything that needs the registry or the
 * language files stays in {@link KnowledgeSupport}; the rules that decide what matches and what
 * comes first live here so that they can be checked without one.
 */
public final class NameIndex {

    /** Where a spelling comes from, which is what decides how strong a match on it is. */
    public enum Kind {
        /** A name a player would recognise: the loaded language's, or English. */
        NAME,
        /** An id or its bare path - a machine's spelling, not a person's. */
        ID,
        /** A translation key: how the name is written in a file. */
        KEY
    }

    /** How strong a match was. Lower is stronger; an unmatched item ranks {@link #UNRANKED}. */
    public static final int UNRANKED = Integer.MAX_VALUE;

    /** One spelling of one item, kept with where it came from so a match on it can be graded. */
    private record Alias(String text, Kind kind) {
    }

    /** Normalised alias to the ids it names. A list because a name can belong to more than one item. */
    private final Map<String, List<String>> byAlias;

    /** Id to its normalised aliases, for the per-item test and the ranking. */
    private final Map<String, List<Alias>> byId;

    private NameIndex(Map<String, List<String>> byAlias, Map<String, List<Alias>> byId) {
        this.byAlias = byAlias;
        this.byId = byId;
    }

    /** An index with nothing in it, so a caller that could not build one still has something to hold. */
    public static NameIndex empty() {
        return new NameIndex(new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    /**
     * A search key: lower case, and every separator between words reduced to one space.
     *
     * <p>The flattening is the point of the method. The same item is written {@code diamond_sword} in
     * its id, "Diamond Sword" as its English name, {@code item.minecraft.diamond_sword} as its
     * translation key and 「钻石剑」 in Chinese - four spellings of one thing, and only one of them is
     * what the player said. Chinese names have no separators, so this leaves them alone.
     */
    public static String normalize(String raw) {
        if (raw == null) return "";
        String lowered = raw.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lowered.length());
        boolean pendingSpace = false;
        for (int i = 0; i < lowered.length(); i++) {
            char c = lowered.charAt(i);
            boolean separator = c == '_' || c == '-' || c == '.' || c == ':' || c == '/'
                    || c == '#' || Character.isWhitespace(c);
            if (separator) {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * The one item a query names, or null when it names none or more than one.
     *
     * <p>An exact hit wins, and a query that hits several items exactly is refused rather than
     * resolved to whichever came first: the two cases a caller must be able to tell apart are "there
     * is one" and "there are several", because the second is answered by listing candidates and
     * letting the model ask again.
     */
    public String resolve(String query) {
        String key = normalize(query);
        if (key.isEmpty()) return null;

        String exact = only(byAlias.get(key));
        if (exact != null) return exact;

        List<String> substring = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byAlias.entrySet()) {
            if (!entry.getKey().contains(key)) continue;
            for (String id : entry.getValue()) {
                if (!substring.contains(id)) substring.add(id);
            }
            if (substring.size() > 1) return null;
        }
        return substring.size() == 1 ? substring.get(0) : null;
    }

    /** Whether one item answers to a query - the per-item test a registry scan needs. */
    public boolean matches(String id, String query) {
        String key = normalize(query);
        if (key.isEmpty()) return true;
        List<Alias> aliases = byId.get(id);
        if (aliases == null) return false;
        for (Alias alias : aliases) {
            if (alias.text().contains(key)) return true;
        }
        return false;
    }

    /**
     * How well one item answers a query: {@link #UNRANKED} when it does not, and otherwise lower for
     * a better answer.
     *
     * <p>The grades, in order: a name equal to the query, a name starting with it, a name containing
     * it, then the same three for an id, then a translation key at any strength. A name outranks an
     * id at every strength because the name is what the player said - an id only reaches the item
     * because the model already knew it, so it cannot be the better answer to an unknown name.
     */
    public int rank(String id, String query) {
        String key = normalize(query);
        if (key.isEmpty()) return 0;
        List<Alias> aliases = byId.get(id);
        if (aliases == null) return UNRANKED;
        int best = UNRANKED;
        for (Alias alias : aliases) {
            int grade = grade(alias, key);
            if (grade < best) best = grade;
        }
        return best;
    }

    /** A query's answers, best first, capped; the cap is a page, not a filter. */
    public List<String> rankedCandidates(String query, int limit) {
        String key = normalize(query);
        if (key.isEmpty()) return List.of();

        List<Hit> hits = new ArrayList<>();
        for (Map.Entry<String, List<Alias>> entry : byId.entrySet()) {
            int rank = rank(entry.getKey(), key);
            if (rank == UNRANKED) continue;
            hits.add(new Hit(entry.getKey(), rank, shortest(entry.getValue())));
        }
        // A tie is settled by the shorter spelling and then by the id, so that the same query answers
        // in the same order twice: this list is shown to the model, and a reordered list reads as a
        // different answer.
        hits.sort(Comparator.comparingInt(Hit::rank)
                .thenComparingInt(Hit::length)
                .thenComparing(Hit::id));

        List<String> found = new ArrayList<>();
        for (Hit hit : hits) {
            if (found.size() >= limit) break;
            found.add(hit.id());
        }
        return found;
    }

    /** Every item that answers to a query, in id order, capped. */
    public List<String> candidates(String query, int limit) {
        List<String> found = new ArrayList<>();
        String key = normalize(query);
        if (key.isEmpty()) return found;
        List<String> ids = new ArrayList<>();
        for (String id : byId.keySet()) {
            if (matches(id, key)) ids.add(id);
        }
        java.util.Collections.sort(ids);
        for (String id : ids) {
            if (found.size() >= limit) break;
            found.add(id);
        }
        return found;
    }

    /** How many items answer to a query, so a caller can say whether a list was cut short. */
    public int candidateCount(String query) {
        String key = normalize(query);
        if (key.isEmpty()) return 0;
        int count = 0;
        for (String id : byId.keySet()) {
            if (matches(id, key)) count++;
        }
        return count;
    }

    /** How many aliases are held, for the build log. */
    public int aliasCount() {
        return byAlias.size();
    }

    /** How many items are described, for the build log. */
    public int itemCount() {
        return byId.size();
    }

    private static int grade(Alias alias, String key) {
        boolean exact = alias.text().equals(key);
        boolean prefix = alias.text().startsWith(key);
        boolean contains = alias.text().contains(key);
        if (!contains) return UNRANKED;
        return switch (alias.kind()) {
            case NAME -> exact ? 0 : prefix ? 1 : 2;
            case ID -> exact ? 3 : prefix ? 4 : 5;
            case KEY -> 6;
        };
    }

    private static int shortest(List<Alias> aliases) {
        int best = Integer.MAX_VALUE;
        for (Alias alias : aliases) {
            best = Math.min(best, alias.text().length());
        }
        return best;
    }

    private static String only(List<String> ids) {
        if (ids == null || ids.isEmpty()) return null;
        String first = ids.get(0);
        for (String id : ids) {
            if (!id.equals(first)) return null;
        }
        return first;
    }

    /** One item's place in a ranking: how well it answered, and how short its best spelling was. */
    private record Hit(String id, int rank, int length) {
    }

    /** Collects ids and their spellings; one item can be added many times, under many names. */
    public static final class Builder {

        private final Map<String, List<String>> byAlias = new LinkedHashMap<>();
        private final Map<String, List<Alias>> byId = new LinkedHashMap<>();

        /** Registers one spelling of one item as a name, the kind that carries the query's meaning. */
        public Builder add(String id, String alias) {
            return add(id, alias, Kind.NAME);
        }

        /**
         * Registers one spelling of one item, saying where it came from.
         *
         * <p>Blank and null aliases are ignored rather than stored: a missing translation would
         * otherwise make every item answer to the empty string.
         */
        public Builder add(String id, String alias, Kind kind) {
            if (id == null || id.isBlank() || alias == null) return this;
            String key = normalize(alias);
            if (key.isEmpty()) return this;

            List<String> ids = byAlias.computeIfAbsent(key, k -> new ArrayList<>());
            if (!ids.contains(id)) ids.add(id);

            List<Alias> aliases = byId.computeIfAbsent(id, k -> new ArrayList<>());
            Alias entry = new Alias(key, kind == null ? Kind.NAME : kind);
            if (!aliases.contains(entry)) aliases.add(entry);
            return this;
        }

        public NameIndex build() {
            return new NameIndex(byAlias, byId);
        }
    }
}