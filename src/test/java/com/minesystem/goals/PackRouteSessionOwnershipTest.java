package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteSessionOwnershipTest {
    @TempDir Path root;

    @Test void privateOwnActivityIsNotExternalBusyAndGivesItsOwnNextCall() {
        Fixture fixture = fixture("own-v-external");
        String external = PackRouteTool.context(fixture.state, fixture.set, true);
        assertTrue(external.contains("analysis_running=true"), external);
        assertTrue(external.contains("own_analysis_active=false"), external);
        assertTrue(external.contains("already running; wait"), external);

        try (PackRouteTool.AnalysisScope scope = PackRouteTool.openAnalysisSession()) {
            String begin = run(fixture, "begin");
            String token = token(begin);
            String read = run(fixture, "read");
            assertTrue(read.contains("analysis_running: false"), read);
            assertTrue(read.contains("own_analysis_active: true"), read);
            assertTrue(read.contains("analysis_token=" + token), read);
            assertTrue(read.contains("next_call={\"action\":\"inspect\""), read);
            String context = PackRouteTool.context(fixture.state, fixture.set, true);
            assertTrue(context.contains("analysis_running=true"), context);
            assertTrue(context.contains("own_analysis_active=true"), context);
            assertTrue(context.contains("continue the same private analysis"), context);
            assertFalse(context.contains("wait for the background analysis"), context);
        }
    }

    @Test void invalidatedGraphRevisionAndSelectionCannotBeRestartedInTheSamePrivateScope() throws Exception {
        assertInvalidated("graph", fixture -> fixture.set.node("goal").requirementItems.add("minecraft:stick"));
        assertInvalidated("revision", fixture -> {
            PackRouteStore store = PackRouteTool.store(fixture.state);
            assertTrue(store.update(store.snapshot().revision(), "synthetic external route", "other", false));
        });
        assertInvalidated("selection", fixture -> fixture.state.goals().routeGoalId = "goal");
    }

    @Test void pauseAndCurrentRouteReuseStopWithoutCreatingAnAnalysisToken() throws Exception {
        Fixture paused = fixture("paused");
        try (PackRouteTool.AnalysisScope scope = PackRouteTool.openAnalysisSession()) {
            String token = token(run(paused, "begin"));
            PackRouteStore store = PackRouteTool.store(paused.state);
            assertTrue(store.update(store.snapshot().revision(), "", "", true));
            String read = run(paused, "read");
            assertTrue(read.contains("paused"), read);
            assertFalse(read.contains("next_call={\"action\":\"begin\"}"), read);
            assertFalse(run(paused, "begin").contains("analysis_token=" + token));
        }

        Fixture current = fixture("current-reuse");
        PackRouteStore store = PackRouteTool.store(current.state);
        assertTrue(store.update(store.snapshot().revision(), "Valid synthetic current route",
                PackRouteTool.fingerprint(current.set), false));
        try (PackRouteTool.AnalysisScope scope = PackRouteTool.openAnalysisSession()) {
            String read = run(current, "read");
            assertTrue(read.contains("Current saved route is valid"), read);
            assertFalse(read.contains("next_call={\"action\":\"begin\"}"), read);
            assertFalse(run(current, "begin").contains("analysis_token="));
        }
    }

    private void assertInvalidated(String name, Invalidator invalidate) throws Exception {
        Fixture fixture = fixture(name);
        try (PackRouteTool.AnalysisScope scope = PackRouteTool.openAnalysisSession()) {
            String token = token(run(fixture, "begin"));
            invalidate.apply(fixture);
            String read = run(fixture, "read");
            assertTrue(read.contains("invalidated") || read.contains("changed"), read);
            assertFalse(read.contains("next_call={\"action\":\"begin\"}"), read);
            String secondBegin = run(fixture, "begin");
            assertTrue(secondBegin.contains("invalidated"), secondBegin);
            assertFalse(secondBegin.contains("analysis_token=" + token), secondBegin);
        }
    }

    private static String run(Fixture fixture, String action) {
        JsonObject args = new JsonObject(); args.addProperty("action", action);
        return PackRouteTool.execute(fixture.state, fixture.set, args);
    }

    private static String token(String result) {
        Matcher matcher = Pattern.compile("analysis_token=([^; ]+)").matcher(result);
        assertTrue(matcher.find(), result);
        return matcher.group(1);
    }

    private Fixture fixture(String name) {
        CompanionState state = CompanionState.load(root.resolve(name).toFile());
        GoalSet set = new GoalSet(); set.id = "synthetic-session-" + name;
        set.chapters.add(new GoalSet.Chapter("chapter", "Synthetic chapter", 0));
        BaseGoal goal = new BaseGoal(); goal.id = "goal"; goal.title = "Synthetic goal"; goal.chapter = "chapter";
        set.nodes.add(goal);
        state.setGoals(new GoalProgress(set.id));
        return new Fixture(state, set);
    }

    @FunctionalInterface
    private interface Invalidator { void apply(Fixture fixture) throws Exception; }

    private record Fixture(CompanionState state, GoalSet set) { }
}
