package com.minesystem.goals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class GoalGraphLayoutTest {

    @Test
    void preservesSuppliedCoordinatesWhenTheSetHasACompleteCoordinateMap() {
        GoalSet set = new GoalSet();
        BaseGoal first = node("first");
        first.x = 12.0;
        first.y = 4.0;
        BaseGoal second = node("second");
        second.x = 42.0;
        second.y = 15.0;
        second.requires.add("first");
        set.nodes.addAll(List.of(first, second));

        Map<String, GoalGraphLayout.Point> points = GoalGraphLayout.layout(set);
        assertTrue(points.get("first").imported());
        assertEquals(12.0, points.get("first").x());
        assertEquals(4.0, points.get("first").y());
        assertEquals(42.0, points.get("second").x());
        assertEquals(15.0, points.get("second").y());
    }

    @Test
    void preservesAvailableCoordinatesAndLayersOnlyMissingNodes() {
        GoalSet set = new GoalSet();
        BaseGoal authored = node("authored");
        authored.x = 7.0;
        authored.y = 11.0;
        BaseGoal fallback = node("fallback");
        fallback.requires.add("authored");
        BaseGoal later = node("later");
        later.requires.add("fallback");
        set.nodes.addAll(List.of(authored, fallback, later));

        Map<String, GoalGraphLayout.Point> points = GoalGraphLayout.layout(set);
        assertTrue(points.get("authored").imported());
        assertEquals(7.0, points.get("authored").x());
        assertEquals(11.0, points.get("authored").y());
        assertFalse(points.get("fallback").imported());
        assertTrue(points.get("fallback").x() > points.get("authored").x());
        assertTrue(points.get("later").x() > points.get("fallback").x());
    }

    @Test
    void incompleteCoordinatesUseBoundedLayeringForCyclesAndDanglingLinks() {
        GoalSet set = new GoalSet();
        BaseGoal first = node("first");
        BaseGoal second = node("second");
        BaseGoal third = node("third");
        first.requires.add("second");
        second.requires.add("first");
        third.requires.add("missing");
        first.x = 9.0; // A mixed coordinate map must not mix incompatible coordinate systems.
        set.nodes.addAll(List.of(first, second, third));

        Map<String, GoalGraphLayout.Point> points = GoalGraphLayout.layout(set);
        assertEquals(3, points.size());
        assertFalse(points.get("first").imported());
        for (GoalGraphLayout.Point point : points.values()) {
            assertTrue(Double.isFinite(point.x()));
            assertTrue(Double.isFinite(point.y()));
            assertTrue(point.column() >= 0 && point.column() < set.nodes.size());
        }
    }

    private static BaseGoal node(String id) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        return goal;
    }
}
