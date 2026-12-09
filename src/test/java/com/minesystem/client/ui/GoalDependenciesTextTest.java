package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import org.junit.jupiter.api.Test;

/**
 * What the goal page decides a node is waiting for.
 *
 * <p>This was the visible half of a real defect: dependencies were being resolved onto the wrong
 * chapter, so nodes that should have been gated unlocked - and the page did not show dependencies at
 * all, so a locked node looked locked for no reason. In an imported pack most nodes are locked at
 * any given time, so "what do I do next" had no answer on the page.
 *
 * <p>Asserted against the DECISION rather than the sentence, deliberately: a translation key in a
 * unit test is returned as the bare key with its arguments dropped, because there are no language
 * files on the classpath. An assertion on the rendered text would therefore pass without checking
 * any of the values - which is a worse test than none, since it looks like coverage.
 */
class GoalDependenciesTextTest {

    private static BaseGoal node(String id, String title, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = title;
        for (String required : requires) goal.requires.add(required);
        return goal;
    }

    private static GoalSet setOf(BaseGoal... nodes) {
        GoalSet set = new GoalSet();
        set.id = "pack";
        for (BaseGoal goal : nodes) set.nodes.add(goal);
        return set;
    }

    private static AisysGoalsUi.DependencyStatus status(GoalSet set, GoalProgress progress, String nodeId) {
        return AisysGoalsUi.dependencyStatus(set, progress, set.node(nodeId));
    }

    @Test
    void aNodeWithNoPrerequisitesSaysNothing() {
        // Most nodes in a hand-written set, and the first ones in any set: a line on every one of
        // them would be noise.
        GoalSet set = setOf(node("a", "取得木头"));
        AisysGoalsUi.DependencyStatus status = status(set, new GoalProgress("pack"), "a");
        assertFalse(status.worthShowing());
        assertEquals("", AisysGoalsUi.dependencyText(set, new GoalProgress("pack"), set.node("a")));
    }

    @Test
    void pendingPrerequisitesAreNamed() {
        // Named, not counted: "needs 3 more" does not say which, and which is the whole question.
        GoalSet set = setOf(node("a", "取得木头"), node("b", "制作工作台"),
                node("c", "烧出木炭", "a", "b"));
        GoalProgress progress = new GoalProgress("pack");
        progress.complete("a");

        AisysGoalsUi.DependencyStatus status = status(set, progress, "c");
        assertFalse(status.satisfied());
        assertEquals(1, status.missing().size());
        assertTrue(status.missing().contains("制作工作台"),
                "the outstanding prerequisite is named: " + status.missing());
        assertFalse(status.missing().contains("取得木头"),
                "and the finished one is not listed as missing: " + status.missing());
    }

    @Test
    void severalOutstandingPrerequisitesAreAllNamed() {
        GoalSet set = setOf(node("a", "取得木头"), node("b", "制作工作台"),
                node("c", "烧出木炭", "a", "b"));
        AisysGoalsUi.DependencyStatus status = status(set, new GoalProgress("pack"), "c");
        assertEquals(2, status.missing().size());
        assertTrue(status.missing().contains("取得木头"), status.missing().toString());
        assertTrue(status.missing().contains("制作工作台"), status.missing().toString());
        assertEquals(2, status.needed());
        assertEquals(2, status.total());
    }

    @Test
    void anUnknownPrerequisiteIsNamedById() {
        // A dangling reference should not come out blank: an id at least says something is wrong.
        GoalSet set = setOf(node("a", "取得木头", "missing_node"));
        AisysGoalsUi.DependencyStatus status = status(set, new GoalProgress("pack"), "a");
        assertTrue(status.missing().contains("missing_node"), status.missing().toString());
    }

    @Test
    void allPrerequisitesMetIsReportedAsSatisfied() {
        GoalSet set = setOf(node("a", "取得木头"), node("b", "制作工作台"),
                node("c", "烧出木炭", "a", "b"));
        GoalProgress progress = new GoalProgress("pack");
        progress.complete("a");
        progress.complete("b");

        AisysGoalsUi.DependencyStatus status = status(set, progress, "c");
        assertTrue(status.satisfied());
        assertTrue(status.missing().isEmpty(), "nothing is outstanding");
    }

    @Test
    void aPartlyMetRequirementIsStillPending() {
        // "Any one of three" with none done: pending, and all three are named so the player can pick.
        GoalSet set = setOf(node("a", "路一"), node("b", "路二"), node("c", "路三"),
                node("d", "汇合", "a", "b", "c"));
        set.node("d").minRequired = 1;
        GoalProgress progress = new GoalProgress("pack");

        AisysGoalsUi.DependencyStatus before = status(set, progress, "d");
        assertFalse(before.satisfied());
        assertEquals(3, before.missing().size());
        assertEquals(1, before.needed(), "one route is enough");

        progress.complete("b");
        AisysGoalsUi.DependencyStatus after = status(set, progress, "d");
        assertTrue(after.satisfied(), "one of three is enough once it is done");
        assertEquals(2, after.missing().size(),
                "the other routes are simply not needed, and are not called missing");
    }

    @Test
    void aRequirementCountOfTwoOfThreeIsRespected() {
        // A pack may ask for two of three routes; the page must not claim satisfaction after one.
        GoalSet set = setOf(node("a", "路一"), node("b", "路二"), node("c", "路三"),
                node("d", "汇合", "a", "b", "c"));
        set.node("d").minRequired = 2;
        GoalProgress progress = new GoalProgress("pack");

        progress.complete("a");
        assertFalse(status(set, progress, "d").satisfied(), "one of two is not enough");
        assertEquals(2, status(set, progress, "d").needed());

        progress.complete("c");
        assertTrue(status(set, progress, "d").satisfied(), "two of three is the requirement met");
    }

    @Test
    void theRenderedLineNamesTheRightKeyForEachCase() {
        // The sentence itself cannot be asserted here - a translation key in a unit test is the bare
        // key - but which key is chosen can be, and that is the branch that matters.
        GoalSet set = setOf(node("a", "取得木头"), node("c", "烧出木炭", "a"));
        GoalProgress progress = new GoalProgress("pack");

        String pending = AisysGoalsUi.dependencyText(set, progress, set.node("c"));
        assertTrue(pending.contains("depsPending"), pending);

        progress.complete("a");
        String met = AisysGoalsUi.dependencyText(set, progress, set.node("c"));
        assertTrue(met.contains("depsMet"), met);
    }
}
