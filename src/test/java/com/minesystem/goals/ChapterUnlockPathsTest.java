package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The precomputed per-chapter unlock path that the planning brief carries (0.15.161). */
class ChapterUnlockPathsTest {
    private static BaseGoal node(GoalSet set, String id, String title, String chapter, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id; goal.title = title; goal.chapter = chapter;
        goal.requires = new ArrayList<>(List.of(requires));
        set.nodes.add(goal);
        return goal;
    }

    /** c1 lists its nodes in a scrambled order on purpose: opt(optional root), d, c, b, a; x lives in c2. */
    private static GoalSet set() {
        GoalSet set = new GoalSet(); set.id = "unlock-pack";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        set.chapters.add(new GoalSet.Chapter("c2", "第二章", 1));
        node(set, "opt", "选", "c1").optional = Boolean.TRUE;
        node(set, "d", "丁", "c1", "a", "x");
        node(set, "c", "丙", "c1", "b");
        node(set, "b", "乙", "c1", "a");
        node(set, "a", "甲", "c1");
        node(set, "x", "外", "c2");
        return set;
    }

    private static String line(String text, String title) {
        return text.lines().filter(l -> l.startsWith("- " + title + "｜")).findFirst().orElseThrow(() -> new AssertionError(title + " in:\n" + text));
    }

    @Test void orderIsTopologicalInsideTheChapterAndOptionalNodesComeAfterTheirTies() {
        assertEquals(List.of("a", "d", "b", "c", "opt"), ChapterUnlockPaths.order(set(), "c1"),
                "prerequisites first; among ready nodes the non-optional ones first, then list order");
        assertEquals(List.of("x"), ChapterUnlockPaths.order(set(), "c2"));
    }

    @Test void blockedNodesNameTheirMissingPrerequisitesTransitivelyAcrossChapters() {
        GoalSet set = set();
        String text = ChapterUnlockPaths.render(set, new GoalProgress(set.id), "c1");
        assertTrue(line(text, "甲").contains("｜可做"), text);
        assertTrue(line(text, "乙").contains("｜被挡") && line(text, "乙").contains("缺：甲"), text);
        assertTrue(line(text, "丙").contains("｜被挡") && line(text, "丙").contains("缺：甲、乙"), "transitive, deepest first: " + line(text, "丙"));
        assertTrue(line(text, "丁").contains("缺：甲、外"), "a cross-chapter prerequisite is named by title: " + line(text, "丁"));
        assertTrue(line(text, "甲").contains("完成后解锁：") && line(text, "甲").contains("乙") && line(text, "甲").contains("丁"), line(text, "甲"));
        assertTrue(text.indexOf("- 甲｜") < text.indexOf("- 丁｜") && text.indexOf("- 丁｜") < text.indexOf("- 乙｜")
                && text.indexOf("- 乙｜") < text.indexOf("- 丙｜") && text.indexOf("- 丙｜") < text.indexOf("- 选｜"), text);
    }

    @Test void completedNodesDropOutAndUnlockTheirDependents() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        progress.completed.add("a");
        String text = ChapterUnlockPaths.render(set, progress, "c1");
        assertFalse(text.contains("- 甲｜"), text);
        assertTrue(line(text, "乙").contains("｜可做") && !line(text, "乙").contains("缺："), text);
        assertTrue(line(text, "丁").contains("缺：外") && !line(text, "丁").contains("缺：甲"), text);
    }

    @Test void optionalAndSkippedMarkersAreShown() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        progress.skippedGoals.add("opt"); progress.skippedGoals.add("b");
        String text = ChapterUnlockPaths.render(set, progress, "c1");
        assertTrue(line(text, "选").contains("｜可选") && line(text, "选").contains("｜用户已跳过") && line(text, "选").contains("｜可做"), line(text, "选"));
        assertTrue(line(text, "乙").contains("｜用户已跳过") && !line(text, "乙").contains("可选"), line(text, "乙"));
        assertFalse(line(text, "甲").contains("已跳过") || line(text, "甲").contains("可选"), line(text, "甲"));
    }

    @Test void capsBoundNodesMissingPrerequisitesAndUnlocks() {
        GoalSet set = new GoalSet(); set.id = "cap-pack";
        set.chapters.add(new GoalSet.Chapter("c", "链", 0));
        for (int i = 0; i < 12; i++)
            node(set, "n" + i, "节点" + i, "c", i == 0 ? new String[0] : new String[]{"n" + (i - 1)});
        for (int i = 0; i < 6; i++) node(set, "s" + i, "分支" + i, "c", "n0");
        GoalProgress progress = new GoalProgress(set.id);
        String text = ChapterUnlockPaths.render(set, progress, "c");
        assertEquals(ChapterUnlockPaths.MAX_NODES, text.lines().filter(l -> l.startsWith("- ")).count(), text);
        assertTrue(text.length() <= ChapterUnlockPaths.CHAR_BUDGET, String.valueOf(text.length()));
        String first = line(text, "节点0");
        assertEquals(3, first.substring(first.indexOf("完成后解锁：")).split("、").length, "unlock titles capped at 3: " + first);
        String deep = line(text, "节点7");
        String missing = deep.substring(deep.indexOf("缺：") + 2).split("｜")[0];
        assertEquals(4, missing.replace("…", "").split("、").length, "missing capped at 4: " + deep);
        assertTrue(deep.contains("…"), "a cut list says so: " + deep);
    }

    @Test void nothingIncompleteOrUnknownChapterRendersNothing() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        assertEquals("", ChapterUnlockPaths.render(set, progress, "nope"));
        for (BaseGoal goal : set.nodes) progress.completed.add(goal.id);
        assertEquals("", ChapterUnlockPaths.render(set, progress, "c1"));
    }

    @Test void theBriefCarriesTheUnlockPathForTheChapterAndTheRulesSayNotToQueryForPrerequisites() {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        PlanningBrief.Bearings bearings = PlanningBrief.bearings(set, progress, null);
        assertEquals("c1", bearings.chapterId());
        assertTrue(bearings.unlockPaths().contains("- 甲｜可做") && bearings.unlockPaths().contains("缺：甲、乙"), bearings.unlockPaths());
        String rules = PackPlanningController.PLANNING_RULES;
        assertTrue(rules.contains("解锁路径") && rules.contains("不用再调用 query_goals"), rules);
        assertFalse(rules.contains("玩家"));
    }

    @Test void buildRendersTheSectionWithoutAndWithACurrentGoal(@TempDir Path root) {
        GoalSet set = set(); GoalProgress progress = new GoalProgress(set.id);
        CompanionState state = CompanionState.load(root.toFile());
        state.setGoals(progress);
        String noGoal = PlanningBrief.build(state, set, List.of(), List.of(), (name, args) -> "");
        assertTrue(noGoal.contains("「第一章」解锁路径") && noGoal.contains("- 甲｜可做"), noGoal);
        progress.routeGoalId = "a";
        String withGoal = PlanningBrief.build(state, set, List.of(), List.of(), (name, args) -> "");
        assertTrue(withGoal.contains("「第一章」解锁路径") && withGoal.contains("- 丙｜被挡"), withGoal);
        assertEquals(1, withGoal.split("解锁路径（", -1).length - 1, "one section, not two");
    }
}