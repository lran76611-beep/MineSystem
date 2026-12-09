package com.minesystem.goals;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Deterministic, bounded graph placement for goal dependency views. */
public final class GoalGraphLayout {
    private GoalGraphLayout() {}

    public record Point(int column, int row, double x, double y, boolean imported) {}

    /**
     * Use all supplied positions that are complete; missing positions are laid out after them by
     * prerequisite depth. Without source coordinates use layered fallback; bounded relaxation
     * makes cycles and dangling links safe instead of recursing forever.
     */
    public static Map<String, Point> layout(GoalSet set) {
        if (set == null || set.nodes == null || set.nodes.isEmpty()) return Map.of();
        List<BaseGoal> nodes = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (BaseGoal goal : set.nodes) {
            if (goal != null && goal.id != null && !goal.id.isBlank() && ids.add(goal.id)) nodes.add(goal);
        }
        if (nodes.isEmpty()) return Map.of();
        List<BaseGoal> positioned = nodes.stream().filter(g -> finite(g.x) && finite(g.y)).toList();
        if (positioned.size() == nodes.size()) return fromCoordinates(nodes);
        if (positioned.isEmpty()) return layered(nodes, ids);
        return hybrid(nodes, ids, positioned);
    }

    private static boolean finite(Double value) {
        return value != null && Double.isFinite(value);
    }

    private static Map<String, Point> fromCoordinates(List<BaseGoal> nodes) {
        List<Double> columns = nodes.stream().map(g -> g.x).distinct().sorted().toList();
        Map<Double, Integer> columnIndex = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) columnIndex.put(columns.get(i), i);
        Map<Integer, List<BaseGoal>> groups = new TreeMap<>();
        for (BaseGoal goal : nodes) groups.computeIfAbsent(columnIndex.get(goal.x), ignored -> new ArrayList<>()).add(goal);
        Map<String, Point> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<BaseGoal>> entry : groups.entrySet()) {
            List<BaseGoal> row = entry.getValue();
            row.sort(Comparator.comparingDouble(g -> g.y));
            for (int i = 0; i < row.size(); i++) {
                BaseGoal goal = row.get(i);
                out.put(goal.id, new Point(entry.getKey(), i, goal.x, goal.y, true));
            }
        }
        return out;
    }
    /** Preserves complete authored positions while placing only nodes lacking positions. */
    private static Map<String, Point> hybrid(List<BaseGoal> nodes, Set<String> ids,
                                              List<BaseGoal> positioned) {
        Map<String, Point> out = new LinkedHashMap<>(fromCoordinates(positioned));
        Set<String> fixed = new LinkedHashSet<>();
        for (BaseGoal goal : positioned) fixed.add(goal.id);
        List<BaseGoal> missing = nodes.stream().filter(goal -> !fixed.contains(goal.id)).toList();
        Map<String, Integer> depth = new LinkedHashMap<>();
        for (BaseGoal goal : missing) depth.put(goal.id, 0);
        for (int pass = 0; pass < nodes.size(); pass++) {
            boolean changed = false;
            for (BaseGoal goal : missing) {
                int next = depth.get(goal.id);
                if (goal.requires != null) for (String dependency : goal.requires) {
                    if (!ids.contains(dependency) || dependency.equals(goal.id)) continue;
                    int candidate = fixed.contains(dependency) ? 1 : depth.get(dependency) + 1;
                    next = Math.max(next, Math.min(nodes.size(), candidate));
                }
                if (next > depth.get(goal.id)) { depth.put(goal.id, next); changed = true; }
            }
            if (!changed) break;
        }
        int lastColumn = out.values().stream().mapToInt(Point::column).max().orElse(-1);
        double maxX = positioned.stream().mapToDouble(goal -> goal.x).max().orElse(0);
        double maxY = positioned.stream().mapToDouble(goal -> goal.y).max().orElse(0);
        Map<Integer, List<BaseGoal>> groups = new TreeMap<>();
        for (BaseGoal goal : missing) groups.computeIfAbsent(depth.get(goal.id), ignored -> new ArrayList<>()).add(goal);
        for (Map.Entry<Integer, List<BaseGoal>> entry : groups.entrySet()) {
            List<BaseGoal> row = entry.getValue();
            for (int i = 0; i < row.size(); i++) {
                BaseGoal goal = row.get(i);
                double x = maxX + entry.getKey();
                double y = maxY + i + 1;
                if (!Double.isFinite(x)) x = maxX;
                if (!Double.isFinite(y)) y = maxY;
                out.put(goal.id, new Point(lastColumn + entry.getKey(), i, x, y, false));
            }
        }
        return out;
    }

    private static Map<String, Point> layered(List<BaseGoal> nodes, Set<String> ids) {
        Map<String, Integer> depth = new LinkedHashMap<>();
        for (BaseGoal goal : nodes) depth.put(goal.id, 0);
        // More passes than the longest acyclic path are unnecessary; cycles converge at this bound.
        for (int pass = 0; pass < nodes.size(); pass++) {
            boolean changed = false;
            for (BaseGoal goal : nodes) {
                int next = 0;
                if (goal.requires != null) {
                    for (String dependency : goal.requires) {
                        if (!ids.contains(dependency) || dependency.equals(goal.id)) continue;
                        next = Math.max(next, Math.min(nodes.size() - 1, depth.get(dependency) + 1));
                    }
                }
                if (next > depth.get(goal.id)) {
                    depth.put(goal.id, next);
                    changed = true;
                }
            }
            if (!changed) break;
        }
        Map<Integer, List<BaseGoal>> groups = new TreeMap<>();
        for (BaseGoal goal : nodes) groups.computeIfAbsent(depth.get(goal.id), ignored -> new ArrayList<>()).add(goal);
        Map<String, Point> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<BaseGoal>> entry : groups.entrySet()) {
            List<BaseGoal> row = entry.getValue();
            for (int i = 0; i < row.size(); i++) {
                BaseGoal goal = row.get(i);
                out.put(goal.id, new Point(entry.getKey(), i, entry.getKey(), i, false));
            }
        }
        return out;
    }
}
