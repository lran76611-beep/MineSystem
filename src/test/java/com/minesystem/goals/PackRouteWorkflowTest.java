package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteWorkflowTest {
    @TempDir Path root;

    private record Fixture(CompanionState state, GoalSet set) { }

    private Fixture fixture(String directory) {
        CompanionState state = CompanionState.load(root.resolve(directory).toFile());
        GoalSet set = new GoalSet();
        set.id = "SYNTHETIC_WORKFLOW_SET";
        set.chapters.add(new GoalSet.Chapter("SYNTHETIC_CHAPTER", "Synthetic chapter", 0));
        BaseGoal goal = new BaseGoal();
        goal.id = "SYNTHETIC_GOAL";
        goal.title = "Synthetic goal";
        goal.chapter = "SYNTHETIC_CHAPTER";
        set.nodes.add(goal);
        state.setGoals(new GoalProgress(set.id));
        return new Fixture(state, set);
    }

    private static JsonObject args(String... pairs) {
        JsonObject args = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) args.addProperty(pairs[i], pairs[i + 1]);
        return args;
    }

    private static String run(Fixture fixture, String... pairs) {
        return PackRouteTool.execute(fixture.state(), fixture.set(), args(pairs));
    }

    private static String token(String result) {
        Matcher matcher = Pattern.compile("analysis_token=([^; ]+)").matcher(result);
        assertTrue(matcher.find(), result);
        return matcher.group(1);
    }

    private static String run(Fixture fixture, JsonObject args) {
        return PackRouteTool.execute(fixture.state(), fixture.set(), args);
    }

    private static void writeSections(Fixture fixture, String token) {
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "SYNTHETIC_CHAPTER", java.util.List.of("SYNTHETIC_GOAL")))
                .startsWith(PackRouteTool.CHAPTER_WRITTEN));
        assertTrue(run(fixture, PackRouteSectionArgs.overviewArgs(token, java.util.List.of("SYNTHETIC_CHAPTER"), "SYNTHETIC_GOAL"))
                .startsWith("Overview saved"));
    }

    private static String saveAnalysis(Fixture fixture) {
        String token = token(run(fixture, "action", "begin"));
        String inspected = run(fixture, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 0, 10));
        assertTrue(inspected.contains("goals read this session 1/1"), inspected);
        writeSections(fixture, token);
        return run(fixture, PackRouteSectionArgs.routeArgs("finish", token));
    }

    @Test void savedLatchTracksSuccessfulStoreWriteAndSurvivesDiagnosticFailureAndLaterErrors() throws Exception {
        Fixture fixture = fixture("authoritative-save");
        assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
        try (var scope = PackRouteTool.openAnalysisSession()) {
            String token = token(run(fixture, "action", "begin"));
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
            run(fixture, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 0, 1));
            assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("not finished"));
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
            writeSections(fixture, token);

            Field diagnosticsField = PackRouteTool.class.getDeclaredField("DIAGNOSTIC_PROGRESS");
            diagnosticsField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<Map<CompanionState, PackRouteTool.DiagnosticProgress>> diagnostics =
                    (ThreadLocal<Map<CompanionState, PackRouteTool.DiagnosticProgress>>) diagnosticsField.get(null);
            Map<CompanionState, PackRouteTool.DiagnosticProgress> original = diagnostics.get();
            diagnostics.set(new IdentityHashMap<>() {
                @Override public PackRouteTool.DiagnosticProgress put(CompanionState state,
                                                                      PackRouteTool.DiagnosticProgress value) {
                    throw new IllegalStateException("synthetic diagnostic-only failure");
                }
            });
            try {
                assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("Pack route finished"));
                assertTrue(PackRouteTool.analysisSavedThisSession(fixture.state()));
                assertTrue(run(fixture, "action", "inspect", "analysis_token", token).contains("expired"));
                run(fixture, "action", "begin");
                assertTrue(PackRouteTool.analysisSavedThisSession(fixture.state()),
                        "subsequent analysis must not clear an earlier successful save");
            } finally {
                diagnostics.set(original);
            }
        }
        assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()), "closing discards the private session latch");
    }

    @Test void savedLatchIsIdentityScopedNestedAndThreadLocal() {
        Fixture saved = fixture("nested-saved");
        Fixture other = fixture("nested-other");
        try (var outer = PackRouteTool.openAnalysisSession()) {
            assertTrue(saveAnalysis(saved).contains("Pack route finished"));
            assertTrue(PackRouteTool.analysisSavedThisSession(saved.state()));
            assertFalse(PackRouteTool.analysisSavedThisSession(other.state()));
            AtomicBoolean parallelScopeCleanedUp = new AtomicBoolean(false);
            Thread thread = new Thread(() -> {
                if (PackRouteTool.analysisSavedThisSession(saved.state())) return;
                try (var parallel = PackRouteTool.openAnalysisSession()) {
                    if (!saveAnalysis(other).contains("Pack route finished")
                            || !PackRouteTool.analysisSavedThisSession(other.state())) return;
                }
                parallelScopeCleanedUp.set(!PackRouteTool.analysisSavedThisSession(other.state())
                        && !PackRouteTool.analysisSavedThisSession(saved.state()));
            });
            thread.start();
            try { thread.join(); } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(interrupted);
            }
            assertTrue(parallelScopeCleanedUp.get(), "parallel session has an independent latch and cleanup");
            assertTrue(PackRouteTool.analysisSavedThisSession(saved.state()), "other thread cannot alter caller's saved fact");
            try (var nested = PackRouteTool.openAnalysisSession()) {
                assertFalse(PackRouteTool.analysisSavedThisSession(saved.state()));
                assertTrue(run(saved, "action", "read").contains("Current saved route is valid"));
                assertFalse(PackRouteTool.analysisSavedThisSession(saved.state()), "reading a saved route is not a new save");
            }
            assertTrue(PackRouteTool.analysisSavedThisSession(saved.state()), "closing a nested scope restores its caller's fact");
        }
        assertFalse(PackRouteTool.analysisSavedThisSession(saved.state()));
    }

    @Test void exceptionalExitAlsoDiscardsSavedLatch() {
        Fixture exceptional = fixture("exception-cleanup");
        assertThrows(IllegalStateException.class, () -> PackRouteTool.withAnalysisSession(() -> {
            assertTrue(saveAnalysis(exceptional).contains("Pack route finished"));
            assertTrue(PackRouteTool.analysisSavedThisSession(exceptional.state()));
            throw new IllegalStateException("synthetic scoped failure");
        }));
        assertFalse(PackRouteTool.analysisSavedThisSession(exceptional.state()),
                "exception exit also discards the private session latch");
    }


    @Test void failedRevisionConflictDoesNotLatchAsSaved() throws Exception {
        Fixture fixture = fixture("failed-save");
        try (var scope = PackRouteTool.openAnalysisSession()) {
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
            String token = token(run(fixture, "action", "begin"));
            run(fixture, PackRouteSectionArgs.inspectArgs(token, "SYNTHETIC_CHAPTER", 0, 10));
            writeSections(fixture, token);
            PackRouteStore store = PackRouteTool.store(fixture.state());
            assertTrue(store.update(store.snapshot().revision(), "conflicting external route", "other-graph", false));
            assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("stale"));
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
        }
    }
    @Test void existingRouteReadAndContextExposeFixedStateWithoutPrivateTokens() throws Exception {
        Fixture fixture = fixture("existing-route");
        PackRouteStore store = PackRouteTool.store(fixture.state());
        assertTrue(store.update("0", "Full saved route summary", PackRouteTool.fingerprint(fixture.set()), false));
        Path routeFile = fixture.state().worldDir().toPath().resolve("pack-route.json");
        byte[] originalRoute = Files.readAllBytes(routeFile);
        fixture.state().goals().routeGoalId = "SYNTHETIC_GOAL";
        fixture.state().goals().routeSummary = "Separate target execution plan";

        try (var scope = PackRouteTool.openAnalysisSession()) {
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
            String read = run(fixture, "action", "read");
            assertTrue(read.contains("saved: true; current: true; paused: false; analysis_running: false"), read);
            assertTrue(read.contains("Full saved route summary"), read);
            assertTrue(read.contains("next_call: none"), read);
            assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
            String context = PackRouteTool.context(fixture.state(), fixture.set());
            assertTrue(context.contains("saved=true; current=true; paused=false; analysis_running=false"), context);
            assertTrue(context.contains("Full saved route summary"), context);
            assertTrue(context.contains("Current selected goal (preserved): SYNTHETIC_GOAL"), context);
            assertFalse(context.contains("analysis_token="), context);
            assertFalse(context.contains("Coverage:"), context);
            assertTrue(fixture.state().goals().routeSummary.equals("Separate target execution plan"));
        }
            assertArrayEquals(originalRoute, Files.readAllBytes(routeFile), "read/context must not rewrite a valid saved summary");
    }

    @Test void missingAndRunningRouteStatusesAreExplicitAndRunningNeverSuggestsRestart() throws Exception {
        Fixture fixture = fixture("missing-running");
        String idle = PackRouteTool.read(fixture.state(), fixture.set(), false);
        assertTrue(idle.contains("saved: false; current: false; paused: false; analysis_running: false"), idle);
        assertTrue(idle.contains("pack_route(action=begin) once"), idle);

        String busy = PackRouteTool.read(fixture.state(), fixture.set(), true);
        assertTrue(busy.contains("analysis_running: true"), busy);
        assertTrue(busy.contains("they can do other things"), busy);
        assertTrue(busy.contains("do not begin again or poll"), busy);
        assertFalse(busy.contains("next_call={\"action\":\"begin\"}"), busy);
        assertFalse(busy.contains("analysis_token="), busy);
        assertFalse(busy.contains("Coverage:"), busy);

        String context = PackRouteTool.context(fixture.state(), fixture.set());
        assertTrue(context.contains("saved=false; current=false; paused=false; analysis_running=false"), context);
        assertFalse(context.contains("analysis_token="), context);
        String runningContext = PackRouteTool.context(fixture.state(), fixture.set(), true);
        assertTrue(runningContext.contains("analysis_running=true"), runningContext);
        assertTrue(runningContext.contains("already running; wait"), runningContext);
        assertFalse(runningContext.contains("analysis_token="), runningContext);
        assertFalse(runningContext.contains("Coverage:"), runningContext);
    }
}
