package com.minesystem.goals;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Nodes that need several things at once, and the chapters they are grouped into.
 *
 * <p>Both exist for the same reason: an imported pack's quest is often more than one requirement,
 * and it is only readable in the chapter structure the pack wrote. Measured on one pack, 47% of
 * quests have more than one task and 29% have more than one the engine can actually watch - so a
 * single-condition node would have completed as soon as any one part was done, which is a different
 * quest from the one the pack wrote.
 */
class GoalConditionsTest {

    private static BaseGoal node(String id, BaseGoal.Completion... conditions) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        for (BaseGoal.Completion condition : conditions) goal.completions.add(condition);
        return goal;
    }

    private static BaseGoal.Completion condition(String type, String target, int amount) {
        BaseGoal.Completion condition = new BaseGoal.Completion();
        condition.type = type;
        condition.target = target;
        condition.amount = amount;
        return condition;
    }

    @Test
    void everyConditionIsRequired() {
        // The rule the format exists for. Two conditions, one met: not done.
        BaseGoal goal = node("q1",
                condition("collect", "minecraft:oak_log", 8),
                condition("kill", "minecraft:zombie", 3));
        GoalProgress progress = new GoalProgress("test");

        assertFalse(progress.conditionsMet("q1", goal), "nothing recorded yet");

        progress.setProgress("q1", goal.conditions().get(0), 8);
        assertFalse(progress.conditionsMet("q1", goal),
                "one of two conditions is not the node - the pack listed both");

        progress.setProgress("q1", goal.conditions().get(1), 3);
        assertTrue(progress.conditionsMet("q1", goal), "both met, so the node is met");
    }

    @Test
    void eachConditionKeepsItsOwnProgress() {
        // Stored per condition, because two numbers under one node id would overwrite each other.
        BaseGoal goal = node("q1",
                condition("collect", "minecraft:oak_log", 8),
                condition("kill", "minecraft:zombie", 3));
        GoalProgress progress = new GoalProgress("test");

        progress.setProgress("q1", goal.conditions().get(0), 5);
        progress.setProgress("q1", goal.conditions().get(1), 1);

        assertEquals(5, progress.progressOf("q1", goal.conditions().get(0)));
        assertEquals(1, progress.progressOf("q1", goal.conditions().get(1)),
                "the second condition did not overwrite the first");
    }

    @Test
    void aConditionNeedingMoreIsNotMetEarly() {
        BaseGoal goal = node("q1", condition("collect", "minecraft:stone", 64));
        GoalProgress progress = new GoalProgress("test");

        progress.setProgress("q1", goal.conditions().get(0), 63);
        assertFalse(progress.conditionsMet("q1", goal));
        progress.setProgress("q1", goal.conditions().get(0), 64);
        assertTrue(progress.conditionsMet("q1", goal));
    }

    @Test
    void aManualConditionIsMetOnlyByConfirmingIt() {
        // The distinction is who writes the value, not whether this reads it: the detection engine
        // writes objective conditions, and only the confirmation path writes a manual one. So an
        // observation cannot complete a node that needs a confirmation - nothing observing ever
        // touches that key - while confirming it does complete the node.
        //
        // An earlier version returned false outright for a manual condition, and the effect was that
        // confirming it recorded a value which was then ignored: a node whose only condition was
        // manual could never complete at all. That is the bug this pins.
        BaseGoal goal = node("q1",
                condition("collect", "minecraft:oak_log", 1),
                condition("custom", "去问村长", 1));
        GoalProgress progress = new GoalProgress("test");

        // What the detection engine does: the objective condition, and only it.
        progress.setProgress("q1", goal.conditions().get(0), 1);
        assertFalse(progress.conditionsMet("q1", goal),
                "the objective part is done, the confirmation has not happened");

        // What the confirmation path does.
        progress.setProgress("q1", goal.conditions().get(1), 1);
        assertTrue(progress.conditionsMet("q1", goal), "confirming it completes the node");
    }

    @Test
    void aNodeWhoseOnlyConditionIsManualCanStillComplete() {
        // The plain case of the same rule, and the one that was broken: a checkmark quest.
        BaseGoal goal = node("q1", condition("custom", "手动确认", 1));
        GoalProgress progress = new GoalProgress("test");

        assertFalse(progress.conditionsMet("q1", goal));
        progress.setProgress("q1", goal.conditions().get(0), 1);
        assertTrue(progress.conditionsMet("q1", goal), "a confirmation alone is enough");
    }

    @Test
    void theSingleConditionFormStillWorks() {
        // Hand-written goal sets use `completion`; every reader must see one condition either way.
        BaseGoal goal = new BaseGoal();
        goal.id = "old";
        goal.completion = condition("collect", "#minecraft:logs", 1);

        assertEquals(1, goal.conditions().size());
        assertEquals("collect", goal.conditions().get(0).type);
        assertTrue(goal.hasObjectiveCondition());
    }

    @Test
    void aNodeWithNeitherFormIsManualRatherThanBroken() {
        BaseGoal goal = new BaseGoal();
        goal.id = "empty";
        // The default field is manual, so an author who wrote nothing gets a node to confirm.
        assertEquals(1, goal.conditions().size());
        assertFalse(goal.hasObjectiveCondition());
    }

    @Test
    void conditionsSurviveAJsonRoundTrip() {
        BaseGoal goal = node("q1",
                condition("collect", "minecraft:oak_log", 8),
                condition("visit", "biome:minecraft:desert", 1));
        goal.chapter = "chapter_a";

        String json = new Gson().toJson(goal);
        BaseGoal restored = new Gson().fromJson(json, BaseGoal.class);

        assertEquals(2, restored.conditions().size());
        assertEquals("chapter_a", restored.chapter);
        assertEquals("minecraft:oak_log", restored.conditions().get(0).target);
        assertEquals(8, restored.conditions().get(0).amount);
        assertEquals("visit", restored.conditions().get(1).type);
    }

    @Test
    void conditionsHaveStableDistinctKeys() {
        // Progress is keyed by the condition, so two conditions in one node must not share a key -
        // and the same condition must keep its key across a reload.
        BaseGoal.Completion logs = condition("collect", "minecraft:oak_log", 8);
        BaseGoal.Completion stone = condition("collect", "minecraft:stone", 8);
        assertFalse(logs.key().equals(stone.key()));
        assertEquals(logs.key(), condition("collect", "minecraft:oak_log", 99).key(),
                "the amount is not part of the identity, or rebalancing would lose progress");
        assertEquals(logs.key(), condition("COLLECT", " minecraft:oak_log ", 8).key(),
                "case and spacing are not either");
    }

    // ---- chapters ----------------------------------------------------------

    @Test
    void nodesAreGroupedByChapterInOrder() {
        GoalSet set = new GoalSet();
        set.id = "pack";
        set.chapters.add(new GoalSet.Chapter("c2", "第二章", 2));
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 1));

        BaseGoal first = node("a");
        first.chapter = "c1";
        BaseGoal second = node("b");
        second.chapter = "c2";
        set.nodes.addAll(List.of(first, second));

        List<GoalSet.Chapter> ordered = set.chaptersInOrder();
        assertEquals("c1", ordered.get(0).id, "order_index decides the order, not declaration");
        assertEquals("c2", ordered.get(1).id);

        assertEquals(1, set.nodesIn("c1").size());
        assertEquals("a", set.nodesIn("c1").get(0).id);
        assertEquals("第二章", set.chapter("c2").title);
    }

    @Test
    void aChapterThatWasNotDeclaredStillShowsItsNodes() {
        // A node in a group nobody declared must be visible: the alternative is nodes that exist
        // and cannot be seen on the page at all.
        GoalSet set = new GoalSet();
        set.id = "pack";
        BaseGoal orphan = node("a");
        orphan.chapter = "undeclared";
        set.nodes.add(orphan);

        assertTrue(set.chaptersInOrder().stream().anyMatch(c -> c.id.equals("undeclared")));
        assertEquals(1, set.nodesIn("undeclared").size());
    }

    @Test
    void chaptersAreNotSeparateSets() {
        // The reason chapters are a field and not one set each: a prerequisite can point across
        // chapters, and a prerequisite only resolves within the same set.
        GoalSet set = new GoalSet();
        set.id = "pack";
        set.chapters.add(new GoalSet.Chapter("c1", "一", 1));
        set.chapters.add(new GoalSet.Chapter("c2", "二", 2));

        BaseGoal first = node("a");
        first.chapter = "c1";
        BaseGoal second = node("b");
        second.chapter = "c2";
        second.requires.add("a");
        set.nodes.addAll(List.of(first, second));

        GoalProgress progress = new GoalProgress("pack");
        assertFalse(progress.available(set).contains(second),
                "the cross-chapter prerequisite is resolved inside this set");
        progress.complete("a");
        assertTrue(progress.available(set).contains(second),
                "and finishing the other chapter's node opens it");
    }
}