package com.minesystem.goals;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Deterministic per-chapter unlock path, computed from the goal graph alone (no model calls) and carried in the
 * planning brief so the planner does not spend rounds on {@code query_goals} just to work out prerequisites.
 *
 * <p>Order: a topological order of a chapter's nodes over their in-chapter {@code requires} edges (prerequisites
 * cross-chapter are treated as outside the ordering but are named when they block a node). Among nodes that are ready
 * at the same time, non-optional nodes come first, then the set's own list order. Nodes caught in a cycle are
 * appended in list order. The order and the reverse "unlocks" index are cached per goal set (keyed by identity and
 * the structural {@link PackRouteTool#fingerprint}).
 */
final class ChapterUnlockPaths {
    private ChapterUnlockPaths() {}

    static final int MAX_NODES = 8, MAX_MISSING = 4, MAX_UNLOCKS = 3, CHAR_BUDGET = 1500, TITLE_LIMIT = 30;

    private record Graph(String fingerprint, Map<String, BaseGoal> byId, Map<String, List<String>> dependents,
                         Map<String, List<String>> orders) { }

    private static final Map<GoalSet, Graph> CACHE = new WeakHashMap<>();

    /** Node ids of the chapter in unlock order (all nodes, completed or not). */
    static List<String> order(GoalSet set, String chapterId) {
        if (set == null) return List.of();
        return graph(set).orders.getOrDefault(chapterId == null ? "" : chapterId, List.of());
    }

    /**
     * The compact section body for a chapter: up to {@link #MAX_NODES} incomplete nodes in unlock order within
     * {@link #CHAR_BUDGET} characters, or an empty string when there is nothing to show.
     */
    static String render(GoalSet set, GoalProgress progress, String chapterId) {
        if (set == null || progress == null) return "";
        Graph graph = graph(set);
        List<String> order = graph.orders.getOrDefault(chapterId == null ? "" : chapterId, List.of());
        if (order.isEmpty()) return "";
        Set<String> available = new HashSet<>();
        for (BaseGoal goal : progress.available(set)) available.add(goal.id);
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (String id : order) {
            if (shown >= MAX_NODES) break;
            BaseGoal goal = graph.byId.get(id);
            if (goal == null || progress.isCompleted(id)) continue;
            boolean open = available.contains(id);
            StringBuilder line = new StringBuilder("- ").append(title(goal)).append("｜").append(open ? "可做" : "被挡");
            if (goal.isOptional()) line.append("｜").append(PlanningBrief.OPTIONAL_MARK);
            if (progress.isSkipped(id)) line.append("｜").append(PlanningBrief.SKIPPED_MARK);
            if (!open) {
                List<String> missing = new ArrayList<>();
                collectMissing(goal, graph, progress, new HashSet<>(Set.of(id)), missing);
                if (!missing.isEmpty()) line.append("｜缺：").append(joinCapped(missing, MAX_MISSING));
            }
            List<String> unlocks = new ArrayList<>();
            for (String next : graph.dependents.getOrDefault(id, List.of())) {
                BaseGoal dependent = graph.byId.get(next);
                if (dependent != null && !progress.isCompleted(next) && !unlocks.contains(title(dependent)))
                    unlocks.add(title(dependent));
            }
            if (!unlocks.isEmpty()) line.append("｜完成后解锁：").append(joinCapped(unlocks, MAX_UNLOCKS));
            if (shown > 0 && out.length() + line.length() + 1 > CHAR_BUDGET) break;
            if (shown > 0) out.append('\n');
            out.append(line);
            shown++;
        }
        return out.toString();
    }

    /** Incomplete prerequisites, deepest first; for "any N of" nodes only as many as are still needed. */
    private static void collectMissing(BaseGoal goal, Graph graph, GoalProgress progress, Set<String> visited, List<String> out) {
        if (goal.requires == null || out.size() > MAX_MISSING) return;
        List<String> incomplete = new ArrayList<>();
        int done = 0;
        for (String id : goal.requires) {
            if (progress.isCompleted(id)) done++;
            else if (graph.byId.containsKey(id)) incomplete.add(id);
        }
        int needed = goal.requiredCount();
        int take = needed >= goal.requires.size() ? incomplete.size() : Math.max(0, Math.min(incomplete.size(), needed - done));
        for (int i = 0; i < take && out.size() <= MAX_MISSING; i++) {
            String id = incomplete.get(i);
            if (!visited.add(id)) continue;
            BaseGoal need = graph.byId.get(id);
            collectMissing(need, graph, progress, visited, out);
            if (out.size() <= MAX_MISSING) out.add(title(need));
        }
    }

    private static String joinCapped(List<String> items, int cap) {
        String joined = String.join("、", items.size() > cap ? items.subList(0, cap) : items);
        return items.size() > cap ? joined + "…" : joined;
    }

    private static String title(BaseGoal goal) {
        String title = goal.title == null || goal.title.isBlank() ? goal.id : goal.title.replace('\n', ' ').strip();
        return title.codePointCount(0, title.length()) <= TITLE_LIMIT ? title
                : title.substring(0, title.offsetByCodePoints(0, TITLE_LIMIT)) + "…";
    }

    private static Graph graph(GoalSet set) {
        String fingerprint = PackRouteTool.fingerprint(set);
        synchronized (CACHE) {
            Graph graph = CACHE.get(set);
            if (graph == null || !graph.fingerprint.equals(fingerprint)) {
                graph = build(set, fingerprint);
                CACHE.put(set, graph);
            }
            return graph;
        }
    }

    private static String chapterOf(BaseGoal goal) {
        return goal.chapter == null ? "" : goal.chapter;
    }

    private static Graph build(GoalSet set, String fingerprint) {
        Map<String, BaseGoal> byId = new LinkedHashMap<>();
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        Map<String, List<BaseGoal>> chapters = new LinkedHashMap<>();
        for (BaseGoal goal : set.nodes) {
            if (goal == null || goal.id == null) continue;
            byId.putIfAbsent(goal.id, goal);
            chapters.computeIfAbsent(chapterOf(goal), key -> new ArrayList<>()).add(goal);
            if (goal.requires != null)
                for (String required : goal.requires) dependents.computeIfAbsent(required, key -> new ArrayList<>()).add(goal.id);
        }
        Map<String, List<String>> orders = new LinkedHashMap<>();
        for (var entry : chapters.entrySet()) orders.put(entry.getKey(), topological(entry.getValue()));
        return new Graph(fingerprint, byId, dependents, orders);
    }

    private static List<String> topological(List<BaseGoal> nodes) {
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) index.putIfAbsent(nodes.get(i).id, i);
        int[] waiting = new int[nodes.size()];
        List<List<Integer>> next = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) next.add(new ArrayList<>());
        for (int i = 0; i < nodes.size(); i++) {
            BaseGoal goal = nodes.get(i);
            if (goal.requires == null) continue;
            Set<Integer> seen = new HashSet<>();
            for (String required : goal.requires) {
                Integer from = index.get(required);
                if (from == null || from == i || !seen.add(from)) continue;
                next.get(from).add(i);
                waiting[i]++;
            }
        }
        PriorityQueue<Integer> ready = new PriorityQueue<>((a, b) -> {
            int byOptional = Boolean.compare(nodes.get(a).isOptional(), nodes.get(b).isOptional());
            return byOptional != 0 ? byOptional : Integer.compare(a, b);
        });
        for (int i = 0; i < nodes.size(); i++) if (waiting[i] == 0) ready.add(i);
        List<String> order = new ArrayList<>();
        boolean[] placed = new boolean[nodes.size()];
        while (!ready.isEmpty()) {
            int at = ready.poll();
            placed[at] = true;
            order.add(nodes.get(at).id);
            for (int to : next.get(at)) if (--waiting[to] == 0) ready.add(to);
        }
        for (int i = 0; i < nodes.size(); i++) if (!placed[i]) order.add(nodes.get(i).id);
        return order;
    }
}