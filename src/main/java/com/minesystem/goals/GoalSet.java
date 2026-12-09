package com.minesystem.goals;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A named collection of goal nodes forming one roadmap. */
public class GoalSet {

    private static final Gson GSON = new Gson();

    public String id = "";
    public String title = "";
    public String desc = "";
    public List<BaseGoal> nodes = new ArrayList<>();
    /**
     * The chapters this set's nodes are grouped into, in display order.
     *
     * <p>Chapters group nodes; they are not separate sets. A prerequisite may point across chapters
     * - one measured pack had 31 such dependencies out of 273 - and a prerequisite can only be
     * resolved within the same set, so splitting chapters into their own sets would break exactly
     * the dependencies that need to keep working.
     *
     * <p>Empty is normal: a hand-written set with no chapters reads as one unnamed group.
     */
    public List<Chapter> chapters = new ArrayList<>();
    /** Optional mod ids the whole set needs. */
    public List<String> requiresMod = new ArrayList<>();
    /**
     * A digest of whatever this set was generated from, for generated sets.
     *
     * <p>Empty for a hand-written set, which is never regenerated. Only an imported set carries one
     * and it is what stops the output being rewritten when nothing changed.
     */
    public String importedHash = "";

    /** One chapter: an id, a display title, and where it sits in the order. */
    public static class Chapter {
        public String id = "";
        public String title = "";
        public int order;
        /** The FTB chapter's own description, when imported. */
        public String desc = "";

        public Chapter() {
        }

        public Chapter(String id, String title, int order) {
            this.id = id;
            this.title = title;
            this.order = order;
        }
    }

    /** The chapters in display order, with an unnamed group added for nodes declaring none. */
    public List<Chapter> chaptersInOrder() {
        List<Chapter> ordered = new ArrayList<>();
        java.util.Set<String> declared = new java.util.LinkedHashSet<>();
        if (chapters != null) {
            List<Chapter> sorted = new ArrayList<>(chapters);
            sorted.sort(java.util.Comparator.comparingInt(c -> c.order));
            for (Chapter chapter : sorted) {
                if (chapter == null || chapter.id == null || chapter.id.isBlank()) continue;
                ordered.add(chapter);
                declared.add(chapter.id);
            }
        }
        // A node whose chapter was never declared still has to be visible, so its group is added
        // at the end rather than dropped - the alternative is nodes that exist and cannot be seen.
        java.util.Set<String> used = new java.util.LinkedHashSet<>();
        for (BaseGoal goal : nodes) {
            if (goal.chapter == null || goal.chapter.isBlank()) continue;
            used.add(goal.chapter);
        }
        for (String id : used) {
            if (!declared.contains(id)) ordered.add(new Chapter(id, id, ordered.size()));
        }
        return ordered;
    }

    /** The nodes of one chapter, in declaration order. */
    public List<BaseGoal> nodesIn(String chapterId) {
        List<BaseGoal> result = new ArrayList<>();
        for (BaseGoal goal : nodes) {
            String id = goal.chapter == null ? "" : goal.chapter;
            String wanted = chapterId == null ? "" : chapterId;
            if (id.equals(wanted)) result.add(goal);
        }
        return result;
    }

    /** The chapter a node declares, or null. */
    public Chapter chapter(String chapterId) {
        for (Chapter chapter : chaptersInOrder()) {
            if (chapter.id.equals(chapterId)) return chapter;
        }
        return null;
    }

    public BaseGoal node(String nodeId) {
        if (nodeId == null) return null;
        for (BaseGoal goal : nodes) {
            if (nodeId.equals(goal.id)) return goal;
        }
        return null;
    }

    /** Nodes grouped by branch name, in declaration order. */
    public Map<String, List<BaseGoal>> branchGroups() {
        Map<String, List<BaseGoal>> groups = new LinkedHashMap<>();
        for (BaseGoal goal : nodes) {
            if (goal.branch == null || goal.branch.isBlank()) continue;
            groups.computeIfAbsent(goal.branch, key -> new ArrayList<>()).add(goal);
        }
        return groups;
    }

    public JsonObject toJson() {
        return GSON.toJsonTree(this).getAsJsonObject();
    }

    /**
     * Authoring checks. Returns human-readable warnings rather than throwing, so a
     * malformed pack loads partially instead of not at all.
     *
     * <p>The important one: a node outside a branch group must never require a node
     * inside one. Since only one route per group is ever taken, such a requirement
     * can never be satisfied and the dependent node becomes unreachable - a dead
     * quest line, which is easy to write and hard to notice.
     */
    public List<String> validate() {
        List<String> warnings = new ArrayList<>();
        Map<String, String> branchOf = new LinkedHashMap<>();
        for (BaseGoal goal : nodes) {
            if (goal.id == null || goal.id.isBlank()) {
                warnings.add("a node has no id");
                continue;
            }
            if (branchOf.put(goal.id, goal.branch == null ? "" : goal.branch) != null) {
                warnings.add("duplicate node id: " + goal.id);
            }
        }

        for (BaseGoal goal : nodes) {
            if (goal.requires == null) continue;
            for (String required : goal.requires) {
                if (!branchOf.containsKey(required)) {
                    warnings.add(goal.id + " requires unknown node '" + required + "'");
                    continue;
                }
                String requiredBranch = branchOf.get(required);
                if (!requiredBranch.isBlank() && !requiredBranch.equals(goal.branch)) {
                    warnings.add(goal.id + " requires branch node '" + required
                            + "' from group '" + requiredBranch
                            + "' - only one route per group is taken, so " + goal.id + " is unreachable");
                }
            }
        }

        // A branch group whose members have differing prerequisites is almost always
        // a mistake: the choice would appear at different times.
        Map<String, String> groupRequires = new LinkedHashMap<>();
        for (BaseGoal goal : nodes) {
            if (goal.branch == null || goal.branch.isBlank()) continue;
            String key = goal.requires == null ? "" : String.join(",", goal.requires);
            String seen = groupRequires.putIfAbsent(goal.branch, key);
            if (seen != null && !seen.equals(key)) {
                warnings.add("branch group '" + goal.branch
                        + "' has routes with different prerequisites; the choice will appear inconsistently");
            }
        }
        return warnings;
    }
}
