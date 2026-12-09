package com.minesystem.affinity;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Optional goal gates for effective affinity; durable accumulation and audit remain untouched. */
public final class AffinityStages {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile AffinityStages CURRENT = new AffinityStages(Map.of());
    private final Map<String, Rule> rules;

    private AffinityStages(Map<String, Rule> rules) {
        this.rules = Collections.unmodifiableMap(new LinkedHashMap<>(rules));
    }

    public static AffinityStages current() { return CURRENT; }

    /** Existing files are authoritative. Invalid edits retain the last-known-good rules. */
    public static synchronized AffinityStages load(File configDir) {
        File file = new File(new File(configDir, "minesystem"), "affinity_stages.json");
        try {
            if (!file.exists()) {
                Files.createDirectories(file.toPath().getParent());
                Files.writeString(file.toPath(), "{\"goalSets\":{}}\n", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW);
            }
            AffinityStages loaded = parse(JsonParser.parseString(
                    Files.readString(file.toPath(), StandardCharsets.UTF_8)));
            CURRENT = loaded;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] invalid affinity stage configuration {}; keeping last-known-good rules: {}",
                    file, e.toString());
        }
        return CURRENT;
    }

    /** Returns a new value object; completing a milestone releases already accumulated values. */
    public Affinity project(Affinity raw, GoalSet set, GoalProgress progress) {
        Affinity result = new Affinity();
        Map<String, Integer> limits = caps(set, progress);
        Map<String, Integer> values = raw == null ? result.snapshot() : raw.snapshot();
        for (String dimension : Affinity.DIMENSIONS) {
            result.set(dimension, Math.min(values.get(dimension), limits.get(dimension)));
        }
        return result;
    }

    public Map<String, Integer> caps(GoalSet set, GoalProgress progress) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (String dimension : Affinity.DIMENSIONS) result.put(dimension, Affinity.MAX);
        // Never use a registry fallback or progress from a different goal line.
        if (set == null || set.id == null || set.id.isBlank() || progress == null
                || !set.id.equals(progress.goalSetId)) return Collections.unmodifiableMap(result);
        Rule rule = rules.get(set.id);
        if (rule == null) return Collections.unmodifiableMap(result);
        result.putAll(rule.baseCaps);
        synchronized (progress) {
            for (Stage stage : rule.stages) {
                if (!stage.unlocks(set, progress)) continue;
                for (var entry : stage.caps.entrySet()) {
                    result.merge(entry.getKey(), entry.getValue(), Math::max);
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static AffinityStages parse(JsonElement element) {
        if (element == null || element.isJsonNull()) return new AffinityStages(Map.of());
        JsonObject root = object(element, "root");
        JsonElement goalSets = root.get("goalSets");
        Map<String, Rule> rules = new LinkedHashMap<>();
        if (goalSets == null || goalSets.isJsonNull()) return new AffinityStages(rules);
        for (var entry : object(goalSets, "goalSets").entrySet()) {
            if (entry.getKey().isBlank()) throw new IllegalArgumentException("goal set id must not be blank");
            if (entry.getValue().isJsonNull()) continue;
            JsonObject rule = object(entry.getValue(), "goal set " + entry.getKey());
            rules.put(entry.getKey(), new Rule(readCaps(rule.get("baseCaps")), readStages(rule.get("stages"))));
        }
        return new AffinityStages(rules);
    }

    private static Map<String, Integer> readCaps(JsonElement element) {
        if (element == null || element.isJsonNull()) return Map.of();
        Map<String, Integer> caps = new LinkedHashMap<>();
        for (var entry : object(element, "caps").entrySet()) {
            if (!List.of(Affinity.DIMENSIONS).contains(entry.getKey())) {
                throw new IllegalArgumentException("unknown affinity dimension '" + entry.getKey() + "'");
            }
            if (entry.getValue().isJsonNull()) continue;
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("cap " + entry.getKey() + " must be an integer");
            }
            java.math.BigDecimal raw;
            try { raw = entry.getValue().getAsBigDecimal(); }
            catch (RuntimeException e) { throw new IllegalArgumentException("cap " + entry.getKey() + " must be an integer"); }
            int cap;
            if (raw.stripTrailingZeros().scale() > 0) throw new IllegalArgumentException("cap " + entry.getKey() + " must be an integer");
            if (raw.signum() < 0) {
                LOGGER.warn("[minesystem] negative affinity stage cap for {}; treating it as zero", entry.getKey());
                cap = 0;
            } else {
                cap = boundedInt(entry.getValue(), "cap " + entry.getKey(), 0, 100);
            }
            caps.put(entry.getKey(), cap);
        }
        return Collections.unmodifiableMap(caps);
    }

    private static List<Stage> readStages(JsonElement element) {
        if (element == null || element.isJsonNull()) return List.of();
        if (!element.isJsonArray()) throw new IllegalArgumentException("stages must be an array");
        List<Stage> result = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (JsonElement item : element.getAsJsonArray()) {
            JsonObject stage = object(item, "stage");
            String id = string(stage.get("id"), "stage id");
            if (!ids.add(id)) throw new IllegalArgumentException("duplicate stage id '" + id + "'");
            List<String> goals = new ArrayList<>();
            JsonElement goalIds = stage.get("goalIds");
            if (goalIds != null && !goalIds.isJsonNull()) {
                if (!goalIds.isJsonArray()) throw new IllegalArgumentException("goalIds must be an array");
                for (JsonElement goal : goalIds.getAsJsonArray()) goals.add(string(goal, "goal id"));
            }
            JsonElement percent = stage.get("minCompletionPercent");
            Integer threshold = percent == null || percent.isJsonNull() ? null
                    : boundedInt(percent, "minCompletionPercent", 0, 100);
            result.add(new Stage(List.copyOf(goals), threshold, readCaps(stage.get("caps"))));
        }
        return List.copyOf(result);
    }

    private static JsonObject object(JsonElement element, String label) {
        if (element == null || !element.isJsonObject()) throw new IllegalArgumentException(label + " must be an object");
        return element.getAsJsonObject();
    }

    private static String string(JsonElement element, String label) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()
                || element.getAsString().isBlank()) throw new IllegalArgumentException(label + " must be a non-empty string");
        // IDs are exact, including user-supplied spacing; trimming could match another goal.
        return element.getAsString();
    }

    private static int boundedInt(JsonElement element, String label, int min, int max) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(label + " must be an integer");
        }
        try {
            int value = element.getAsBigDecimal().intValueExact();
            if (value < min || value > max) throw new ArithmeticException();
            return value;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(label + " must be an integer in [" + min + ", " + max + "]");
        }
    }

    private record Rule(Map<String, Integer> baseCaps, List<Stage> stages) { }
    private record Stage(List<String> goalIds, Integer minCompletionPercent, Map<String, Integer> caps) {
        private boolean unlocks(GoalSet set, GoalProgress progress) {
            // Empty conditions do not silently release a cap after a hand-edit typo.
            if (goalIds.isEmpty() && minCompletionPercent == null) return false;
            for (String goalId : goalIds) {
                BaseGoal goal = set.node(goalId);
                if (goal == null || !progress.isCompleted(goalId)) return false;
                if (goal.branch != null && !goal.branch.isBlank()) {
                    String chosen = progress.chosen(goal.branch);
                    if (chosen != null && !chosen.equals(goalId)) return false;
                }
            }
            return minCompletionPercent == null || progress.completionPercent(set) >= minCompletionPercent;
        }
    }
}
