package com.minesystem.goals;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteFingerprintStabilityTest {
    private static GoalSet set(String importedHash) {
        GoalSet set = new GoalSet();
        set.id = "ftb";
        set.importedHash = importedHash;
        set.chapters.add(new GoalSet.Chapter("c1", "Chapter", 0));
        BaseGoal goal = new BaseGoal();
        goal.id = "g1";
        goal.title = "Goal";
        goal.desc = "Description";
        goal.taskHints = "hint";
        goal.chapter = "c1";
        set.nodes.add(goal);
        return set;
    }

    private static BaseGoal node(String id) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.chapter = "c1";
        return goal;
    }

    @Test void importCacheMetadataDoesNotChangeFingerprint() {
        String first = PackRouteTool.fingerprint(set("readable-text-v6:aaa:bbb:zh_cn"));
        String relaunch = PackRouteTool.fingerprint(set("readable-text-v6:ccc:bbb:zh_cn"));
        assertEquals(first, relaunch);
    }

    @Test void textChangesDoNotChangeFingerprint() {
        String before = PackRouteTool.fingerprint(set("h"));
        GoalSet edited = set("h");
        BaseGoal goal = edited.nodes.get(0);
        goal.taskHints = "可选节点：" + goal.taskHints;
        assertEquals(before, PackRouteTool.fingerprint(edited), "taskHints text (lang-derived) must not stale a route");
        goal.title = "Other title";
        assertEquals(before, PackRouteTool.fingerprint(edited), "title text must not stale a route");
        goal.desc = "Another description";
        goal.information = "info";
        edited.title = "Set title";
        edited.chapters.get(0).title = "Renamed chapter";
        assertEquals(before, PackRouteTool.fingerprint(edited), "descriptions and chapter titles are text too");
    }

    @Test void structuralChangesStillChangeFingerprint() {
        GoalSet base = set("h");
        String before = PackRouteTool.fingerprint(base);
        GoalSet added = set("h");
        added.nodes.add(node("g2"));
        String withNode = PackRouteTool.fingerprint(added);
        assertNotEquals(before, withNode, "a new node changes the graph");
        GoalSet edge = set("h");
        edge.nodes.add(node("g2"));
        edge.nodes.get(1).requires.add("g1");
        assertNotEquals(withNode, PackRouteTool.fingerprint(edge), "a new requires edge changes the graph");
        GoalSet moved = set("h");
        moved.nodes.get(0).chapter = "c2";
        assertNotEquals(before, PackRouteTool.fingerprint(moved), "chapter membership changes the graph");
        GoalSet condition = set("h");
        condition.nodes.get(0).completion.type = "collect";
        condition.nodes.get(0).completion.target = "minecraft:flint";
        assertNotEquals(before, PackRouteTool.fingerprint(condition), "the completion condition changes the graph");
    }

    @Test void aSaveCarryingTheLegacyFingerprintIsStillFresh() {
        GoalSet set = set("h");
        String legacy = PackRouteTool.legacyFingerprint(set);
        assertNotEquals(legacy, PackRouteTool.fingerprint(set), "formulas differ, which is why the legacy match is needed");
        var legacySave = new PackRouteStore.Snapshot("Saved route", legacy, "rev", false);
        assertFalse(PackPlanningController.routeMissing(legacySave, set), "upgrade must not relaunch the analysis");
        assertEquals(legacy, PackPlanningController.routeFingerprint(legacySave, set),
                "keys stay built from the saved fingerprint so readyKey is stable across the upgrade");
        var currentSave = new PackRouteStore.Snapshot("Saved route", PackRouteTool.fingerprint(set), "rev", false);
        assertFalse(PackPlanningController.routeMissing(currentSave, set));
        assertTrue(PackRouteTool.matchesSaved(set, legacy) && PackRouteTool.matchesSaved(set, PackRouteTool.fingerprint(set)));
    }

    @Test void aSaveOfADifferentGraphOrNoSummaryIsMissing() {
        GoalSet set = set("h");
        var other = set("h");
        other.nodes.add(node("g2"));
        var staleNew = new PackRouteStore.Snapshot("Saved route", PackRouteTool.fingerprint(other), "rev", false);
        var staleLegacy = new PackRouteStore.Snapshot("Saved route", PackRouteTool.legacyFingerprint(other), "rev", false);
        var blank = new PackRouteStore.Snapshot("", PackRouteTool.fingerprint(set), "rev", false);
        assertTrue(PackPlanningController.routeMissing(staleNew, set));
        assertTrue(PackPlanningController.routeMissing(staleLegacy, set));
        assertTrue(PackPlanningController.routeMissing(blank, set));
        assertEquals(PackRouteTool.fingerprint(set), PackPlanningController.routeFingerprint(staleNew, set),
                "a fresh analysis is keyed and saved with the current formula");
    }
}