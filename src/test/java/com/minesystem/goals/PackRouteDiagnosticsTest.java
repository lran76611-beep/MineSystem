package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteDiagnosticsTest {
    @TempDir Path root;

    private record Fixture(CompanionState state, GoalSet set) {}

    private Fixture fixture(String directory) {
        CompanionState state = CompanionState.load(root.resolve(directory).toFile());
        GoalSet set = new GoalSet(); set.id = "SYNTHETIC_PRIVATE_SET";
        set.chapters.add(new GoalSet.Chapter("SYNTHETIC_CHAPTER", "Synthetic chapter", 0));
        for (int i = 0; i < 2; i++) {
            BaseGoal goal = new BaseGoal(); goal.id = "SYNTHETIC_GOAL_" + i;
            goal.title = "Synthetic title"; goal.chapter = "SYNTHETIC_CHAPTER"; set.nodes.add(goal);
        }
        state.setGoals(new GoalProgress(set.id));
        return new Fixture(state, set);
    }

    private static String run(Fixture fixture, String... pairs) {
        JsonObject args = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) args.addProperty(pairs[i], pairs[i + 1]);
        return PackRouteTool.execute(fixture.state(), fixture.set(), args);
    }

    private static String run(Fixture fixture, JsonObject args) {
        return PackRouteTool.execute(fixture.state(), fixture.set(), args);
    }

    private static final java.util.List<String> GOALS = java.util.List.of("SYNTHETIC_GOAL_0", "SYNTHETIC_GOAL_1");

    private static String begin(Fixture fixture) {
        var match = java.util.regex.Pattern.compile("analysis_token=([^; ]+)").matcher(run(fixture, "action", "begin"));
        assertTrue(match.find());
        return match.group(1);
    }

    @Test void coverageAndSuccessfulPersistenceAreDifferentObservedStates() throws Exception {
        Fixture f = fixture("counts");
        Path route = f.state().worldDir().toPath().resolve("pack-route.json");
        assertEquals(PackRouteTool.DiagnosticStage.UNAVAILABLE, PackRouteTool.diagnosticProgress(f.state()).stage());
        try (var scope = PackRouteTool.openAnalysisSession()) {
            assertEquals(PackRouteTool.DiagnosticStage.NOT_STARTED, PackRouteTool.diagnosticProgress(f.state()).stage());
            String token = begin(f);
            var started = PackRouteTool.diagnosticProgress(f.state());
            assertEquals(1, started.totalChapters()); assertEquals(2, started.totalGoals());
            assertEquals(0, started.inspectedChapters()); assertFalse(started.savedThisSession());
            assertTrue(run(f, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 0, 1)).contains("Sections:"));
            var partial = PackRouteTool.diagnosticProgress(f.state());
            assertEquals(PackRouteTool.DiagnosticStage.INSPECTING, partial.stage());
            assertEquals(0, partial.inspectedChapters(), "no chapter written yet"); assertEquals(1, partial.inspectedGoals());
            assertTrue(run(f, PackRouteSectionArgs.routeArgs("finish", token)).contains("not finished"));
            assertFalse(PackRouteTool.diagnosticProgress(f.state()).savedThisSession());
            assertFalse(Files.exists(route));
            run(f, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 1, 2));
            assertTrue(run(f, PackRouteSectionArgs.chapterArgs(token, "SYNTHETIC_CHAPTER", GOALS)).startsWith(PackRouteTool.CHAPTER_WRITTEN));
            assertTrue(run(f, PackRouteSectionArgs.overviewArgs(token, java.util.List.of("SYNTHETIC_CHAPTER"), "SYNTHETIC_GOAL_0")).startsWith("Overview saved"));
            var covered = PackRouteTool.diagnosticProgress(f.state());
            assertEquals(PackRouteTool.DiagnosticStage.READY_TO_SAVE, covered.stage());
            assertEquals(2, covered.inspectedGoals()); assertFalse(covered.savedThisSession());
            assertFalse(covered.toString().contains(token));
            assertFalse(covered.toString().contains("SYNTHETIC"));
            assertFalse(Files.exists(route));
            assertTrue(run(f, PackRouteSectionArgs.routeArgs("finish", token)).contains("Pack route finished"));
            var saved = PackRouteTool.diagnosticProgress(f.state());
            assertEquals(PackRouteTool.DiagnosticStage.SAVED, saved.stage()); assertTrue(saved.savedThisSession());
            assertEquals(2, saved.inspectedGoals());
            byte[] before = Files.readAllBytes(route);
            for (int i = 0; i < 3; i++) assertEquals(saved, PackRouteTool.diagnosticProgress(f.state()));
            assertArrayEquals(before, Files.readAllBytes(route));
            String afterSaveBegin = run(f, "action", "begin");
            assertTrue(afterSaveBegin.contains("Current saved route is valid"), afterSaveBegin);
            assertFalse(afterSaveBegin.contains("analysis_token="), afterSaveBegin);
            assertEquals(PackRouteTool.DiagnosticStage.SAVED, PackRouteTool.diagnosticProgress(f.state()).stage());
            assertTrue(PackRouteTool.diagnosticProgress(f.state()).savedThisSession(), "a valid saved route remains authoritative");
            assertArrayEquals(before, Files.readAllBytes(route));
        }
        assertEquals(PackRouteTool.DiagnosticStage.UNAVAILABLE, PackRouteTool.diagnosticProgress(f.state()).stage());
        try (var scope = PackRouteTool.openAnalysisSession()) {
            run(f, "action", "read");
            var existing = PackRouteTool.diagnosticProgress(f.state());
            assertEquals(PackRouteTool.DiagnosticStage.SAVED_ROUTE_AVAILABLE, existing.stage());
            assertFalse(existing.savedThisSession()); assertEquals(-1, existing.totalGoals());
        }
    }

    @Test void snapshotsAreThreadAndNestedScopeLocalAndDisappearOnException() throws Exception {
        Fixture f = fixture("scope");
        try (var outer = PackRouteTool.openAnalysisSession()) {
            begin(f);
            var before = PackRouteTool.diagnosticProgress(f.state());
            AtomicReference<PackRouteTool.DiagnosticProgress> other = new AtomicReference<>();
            Thread thread = new Thread(() -> other.set(PackRouteTool.diagnosticProgress(f.state())));
            thread.start(); thread.join();
            assertEquals(PackRouteTool.DiagnosticStage.UNAVAILABLE, other.get().stage());
            assertThrows(IllegalStateException.class, () -> PackRouteTool.withAnalysisSession(() -> {
                assertEquals(PackRouteTool.DiagnosticStage.NOT_STARTED, PackRouteTool.diagnosticProgress(f.state()).stage());
                begin(f);
                throw new IllegalStateException("Synthetic scoped failure");
            }));
            assertEquals(before, PackRouteTool.diagnosticProgress(f.state()));
        }
        assertEquals(PackRouteTool.DiagnosticStage.UNAVAILABLE, PackRouteTool.diagnosticProgress(f.state()).stage());
        assertFalse(Files.exists(f.state().worldDir().toPath().resolve("pack-route.json")));
    }

    @Test @SuppressWarnings("unchecked")
    void diagnosticStorageFailureCannotChangeToolSuccessOrTokenRemoval() throws Exception {
        Fixture f = fixture("diagnostic-fault");
        var field = PackRouteTool.class.getDeclaredField("DIAGNOSTIC_PROGRESS"); field.setAccessible(true);
        var local = (ThreadLocal<java.util.Map<CompanionState, PackRouteTool.DiagnosticProgress>>) field.get(null);
        try (var scope = PackRouteTool.openAnalysisSession()) {
            String token = begin(f);
            run(f, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 0, 10));
            run(f, PackRouteSectionArgs.chapterArgs(token, "SYNTHETIC_CHAPTER", GOALS));
            run(f, PackRouteSectionArgs.overviewArgs(token, java.util.List.of("SYNTHETIC_CHAPTER"), "SYNTHETIC_GOAL_0"));
            var original = local.get();
            local.set(new java.util.IdentityHashMap<>() {
                @Override public PackRouteTool.DiagnosticProgress put(CompanionState state, PackRouteTool.DiagnosticProgress value) {
                    throw new IllegalStateException("Synthetic diagnostic-only fault");
                }
            });
            try {
                assertTrue(run(f, PackRouteSectionArgs.routeArgs("finish", token)).contains("Pack route finished"));
                assertTrue(run(f, "action", "inspect", "analysis_token", token).contains("expired"));
                assertTrue(run(f, "action", "read").contains("Current saved route is valid"));
                assertTrue(run(f, "action", "select", "goal_id", "SYNTHETIC_GOAL_0").contains("Selected unlocked goal"));
                assertEquals("SYNTHETIC_GOAL_0", f.state().goals().routeGoalId);
            } finally { local.set(original); }
        }
        assertNull(local.get());
    }

    @Test void observingMissingOrCorruptRouteDoesNotCreateOrRepairIt() throws Exception {
        Fixture f = fixture("read-only-observation");
        Path route = f.state().worldDir().toPath().resolve("pack-route.json");
        try (var scope = PackRouteTool.openAnalysisSession()) {
            PackRouteTool.diagnosticProgress(f.state());
            assertFalse(Files.exists(route));
            Files.writeString(route, "{SYNTHETIC_BROKEN_ROUTE");
            byte[] before = Files.readAllBytes(route);
            assertEquals(PackRouteTool.DiagnosticStage.NOT_STARTED, PackRouteTool.diagnosticProgress(f.state()).stage());
            assertArrayEquals(before, Files.readAllBytes(route));
        }
    }
}
