package com.minesystem.goals;

import com.minesystem.state.CompanionState;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteToolTest {
    @TempDir Path temp;
    private PackRouteTool.AnalysisScope scope;
    @org.junit.jupiter.api.BeforeEach void openWorkingSession() { scope = PackRouteTool.openAnalysisSession(); }
    @org.junit.jupiter.api.AfterEach void discardWorkingSession() { scope.close(); }

    @Test void workingTokensAreThreadLocalAndDiscardedOnEveryExit() throws Exception {
        Fixture fixture = fixture("ephemeral");
        String first = PackRouteTool.execute(fixture.state, fixture.set, args("action", "begin"));
        String token = token(first);
        assertFalse(PackRouteTool.context(fixture.state, fixture.set).contains(token), "environment context never carries private tokens");
        assertTrue(PackRouteTool.execute(fixture.state, fixture.set, args("action", "read")).contains(token), "the private tool read retains coverage and token access");
        var outside = new java.util.concurrent.atomic.AtomicReference<String>();
        Thread reader = new Thread(() -> outside.set(PackRouteTool.context(fixture.state, fixture.set)));
        reader.start(); reader.join();
        assertFalse(outside.get().contains(token));
        scope.close();
        assertFalse(PackRouteTool.inAnalysisSession());
        assertFalse(PackRouteTool.context(fixture.state, fixture.set).contains(token));
        assertTrue(PackRouteTool.execute(fixture.state, fixture.set, args("action", "inspect", "analysis_token", token))
                .contains("private to the temporary"));
        assertThrows(IllegalStateException.class, () -> PackRouteTool.withAnalysisSession(() -> {
            PackRouteTool.execute(fixture.state, fixture.set, args("action", "begin"));
            throw new IllegalStateException("synthetic failure");
        }));
        assertFalse(PackRouteTool.inAnalysisSession());
        scope = PackRouteTool.openAnalysisSession();
        assertTrue(PackRouteTool.execute(fixture.state, fixture.set, args("action", "inspect", "analysis_token", token))
                .contains("expired"));
        assertFalse(java.nio.file.Files.exists(fixture.state.worldDir().toPath().resolve("pack-route.json")));
    }

    private record Fixture(CompanionState state, GoalSet set) { }

    private Fixture fixture(String name) {
        CompanionState state = CompanionState.load(temp.resolve(name).toFile());
        GoalSet set = new GoalSet();
        set.id = "synthetic-pack";
        set.title = "Synthetic route";
        GoalSet.Chapter first = new GoalSet.Chapter("chapter-1", "Opening", 0);
        first.desc = "Begin safely";
        GoalSet.Chapter second = new GoalSet.Chapter("chapter-2", "Later", 1);
        second.desc = "Continue";
        set.chapters.add(first);
        set.chapters.add(second);

        BaseGoal start = goal("start", "Make the first tool", "chapter-1");
        start.branch = "approach-choice";
        start.information = "Public source information";
        start.requirementItems.add("minecraft:stone");
        start.rewardItems.add("minecraft:bread");
        start.taskHints = "Check the live recipe first";
        start.completion.type = "craft";
        start.completion.target = "minecraft:stone_pickaxe";
        BaseGoal alternative = goal("alternative", "Alternative opening", "chapter-1");
        alternative.branch = "approach-choice";
        BaseGoal locked = goal("locked", "Later task", "chapter-2");
        locked.requires.add("start");
        locked.requires.add("unknown-dependency");
        locked.minRequired = 1;
        BaseGoal ftb = goal("ftb-unknown", "External quest", "chapter-2");
        ftb.ftbQuestId = "external-quest-id";
        BaseGoal completed = goal("completed", "Already done", "chapter-2");
        set.nodes.add(start);
        set.nodes.add(alternative);
        set.nodes.add(locked);
        set.nodes.add(ftb);
        set.nodes.add(completed);
        state.setGoals(new GoalProgress(set.id));
        return new Fixture(state, set);
    }

    private static BaseGoal goal(String id, String title, String chapter) {
        BaseGoal goal = new BaseGoal(); goal.id = id; goal.title = title; goal.desc = "Definition for " + id;
        goal.chapter = chapter; return goal;
    }

    private static JsonObject args(String... pairs) {
        JsonObject args = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) args.addProperty(pairs[i], pairs[i + 1]);
        return args;
    }

    private static String run(Fixture fixture, String... pairs) {
        return PackRouteTool.execute(fixture.state(), fixture.set(), args(pairs));
    }

    private static String token(String beginResult) {
        Matcher matcher = Pattern.compile("analysis_token=([^; ]+)").matcher(beginResult);
        assertTrue(matcher.find(), beginResult);
        return matcher.group(1);
    }

    private static String run(Fixture fixture, JsonObject args) {
        return PackRouteTool.execute(fixture.state(), fixture.set(), args);
    }

    private static void inspectAll(Fixture fixture, String token) {
        for (GoalSet.Chapter chapter : fixture.set().chapters) {
            long goals = fixture.set().nodes.stream().filter(goal -> chapter.id.equals(goal.chapter)).count();
            for (int offset = 0; offset == 0 || offset < goals; offset += 3) {
                String page = run(fixture, PackRouteSectionArgs.inspectArgs(token, chapter.id, offset, 3));
                assertTrue(page.contains("Sections:"), page);
            }
        }
    }

    private static void writeAll(Fixture fixture, String token) {
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")))
                .startsWith(PackRouteTool.CHAPTER_WRITTEN));
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-2", List.of("locked", "completed")))
                .startsWith(PackRouteTool.CHAPTER_WRITTEN));
        assertTrue(run(fixture, PackRouteSectionArgs.overviewArgs(token, List.of("chapter-1", "chapter-2"), "locked"))
                .startsWith("Overview saved"));
    }

    private static String saveRoute(Fixture fixture) throws Exception {
        PackRouteStore store = PackRouteTool.store(fixture.state());
        String fingerprint = PackRouteTool.fingerprint(fixture.set());
        assertTrue(store.update(store.snapshot().revision(), "Saved pack route", fingerprint, false));
        return fingerprint;
    }

    @Test void analysisRequiresEverySectionAndDoesNotSelectOnFinish() throws Exception {
        Fixture fixture = fixture("coverage");
        GoalProgress progress = fixture.state().goals();
        String beforeId = progress.routeGoalId, beforeSummary = progress.routeSummary;
        String token = token(run(fixture, "action", "begin"));
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")))
                .contains("read the whole chapter first"), "a chapter is written only after all of it was read");
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("not finished"));
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("write_overview", token)).contains("先用 write_chapter 写完"));

        inspectAll(fixture, token);
        JsonObject placeholder = PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "locked"));
        placeholder.addProperty("difficulties", "无");
        String rejected = run(fixture, placeholder);
        assertTrue(rejected.contains("difficulties 需要具体内容"), rejected);
        assertTrue(rejected.contains("milestones 里的 locked 不是本章的目标"), rejected);
        writeAll(fixture, token);
        String saved = run(fixture, PackRouteSectionArgs.routeArgs("finish", token));
        assertTrue(saved.contains("Pack route finished"), saved);
        assertEquals(beforeId, progress.routeGoalId);
        assertEquals(beforeSummary, progress.routeSummary);
        PackRouteStore.Snapshot route = PackRouteTool.store(fixture.state()).snapshot();
        assertTrue(route.summary().startsWith("【概况】synthetic complete route based on the full graph"), route.summary());
        assertTrue(route.summary().contains("Opening [chapter-1] 主线"), route.summary());
        assertEquals(PackRouteTool.fingerprint(fixture.set()), route.fingerprint());
        String detail = run(fixture, "action", "read", "chapter", "chapter-1");
        assertTrue(detail.contains("定位：主线") && detail.contains("Make the first tool[start]"), detail);
        assertTrue(run(fixture, "action", "read", "chapter", "2").contains("章节 Later [chapter-2]"));
    }

    @Test void inspectReturnsFullDefinitionsAndMarksUnknownDefinitionsReadOnly() {
        Fixture fixture = fixture("definitions");
        String token = token(run(fixture, "action", "begin"));
        String first = run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-1", 0, 5));
        assertTrue(first.startsWith(PackRouteTool.CHAPTER_REF + "chapter-1"), first);
        assertTrue(first.contains("Begin safely"), "the first page opens with the chapter");
        assertTrue(first.contains("Public source information"), first);
        assertTrue(first.contains("minecraft:stone"), first);
        assertTrue(first.contains("Check the live recipe first"), first);
        assertFalse(first.contains("\"x\":"), "layout is not analysis material");
        String page = run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-2", 0, 5));
        assertTrue(page.contains("dependency mode: any 1 of 2 prerequisites required"), page);
        assertTrue(page.contains("unknown dependency definitions (read-only): [unknown-dependency]"), page);
        assertTrue(page.contains("no permission to publish or complete"), page);
        assertTrue(page.contains("FTB state unknown/read-only"), page);
        assertTrue(page.contains("goals read this session 5/5"), page);
        assertTrue(page.contains("This chapter is fully read"), page);
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("inspect", token)).contains("chapter is required"));
    }

    @Test void analysisTokenRejectsGraphStoreAndSelectionChanges() throws Exception {
        Fixture graphFixture = fixture("graph-stale");
        String graphToken = token(run(graphFixture, "action", "begin"));
        graphFixture.set().node("start").requirementItems.add("minecraft:stick"); // structural: text edits no longer stale a route
        assertTrue(run(graphFixture, "action", "inspect", "analysis_token", graphToken).contains("goal graph changed"));

        Fixture revisionFixture = fixture("revision-stale");
        String revisionToken = token(run(revisionFixture, "action", "begin"));
        PackRouteTool.store(revisionFixture.state()).update("0", "other route", "other-fingerprint", false);
        assertTrue(run(revisionFixture, "action", "inspect", "analysis_token", revisionToken).contains("saved route revision changed"));

        Fixture selectionFixture = fixture("selection-stale");
        String selectionToken = token(run(selectionFixture, "action", "begin"));
        selectionFixture.state().goals().routeGoalId = "start";
        assertTrue(run(selectionFixture, PackRouteSectionArgs.routeArgs("finish", selectionToken))
                .contains("current goal selection changed"));
    }

    @Test void explicitSelectionRequiresCurrentRouteAndPreservesExistingLockedGoal() throws Exception {
        Fixture fixture = fixture("preserve-selection");
        saveRoute(fixture);
        GoalProgress progress = fixture.state().goals();
        progress.routeGoalId = "locked";
        progress.routeSummary = "Existing target execution plan";
        String beforeSummary = progress.routeSummary;
        assertTrue(PackRouteTool.hasCurrentGoal(fixture.set(), progress), "locked-but-incomplete target remains current");
        String result = run(fixture, "action", "select", "goal_id", "start");
        assertTrue(result.contains("already selected"), result);
        assertTrue(result.contains("planning_selection=preserved; goal_id=locked"), result);
        PlanningOutcome outcome = PlanningOutcome.from(List.of(new PlanningOutcome.Call("pack_route",
                args("action", "select", "goal_id", "start"), result)), id -> "locked".equals(id) ? "Existing goal" : "Requested goal");
        String observation = outcome.observation("claim the requested goal instead");
        assertTrue(observation.contains("保留当前目标「Existing goal」"), observation);
        assertFalse(observation.contains("Requested goal"), observation);
        assertEquals("locked", progress.routeGoalId);
        assertEquals(beforeSummary, progress.routeSummary);
    }

    @Test void selectionUsesUnlockedEligibilityWithoutChoosingBranchOrCompletingAnything() throws Exception {
        Fixture fixture = fixture("select-initial");
        saveRoute(fixture);
        GoalProgress progress = fixture.state().goals();
        progress.routeSummary = "Separate execution plan";
        String result = run(fixture, "action", "select", "goal_id", "start");
        assertTrue(result.contains("Selected unlocked goal"), result);
        assertTrue(result.contains("planning_selection=selected; goal_id=start"), result);
        PlanningOutcome outcome = PlanningOutcome.from(List.of(new PlanningOutcome.Call("pack_route",
                args("action", "select", "goal_id", "start"), result)), id -> "start".equals(id) ? "Actual start goal" : null);
        assertTrue(outcome.observation(null).contains("选定目标「Actual start goal」"), outcome.observation(null));
        assertEquals("start", progress.routeGoalId);
        assertEquals("Separate execution plan", progress.routeSummary);
        var route = PackRouteTool.store(fixture.state()).snapshot();
        assertTrue(run(fixture, "action", "edit", "revision", route.revision(), "summary", "Revised whole-pack plan").contains("edited"));
        assertEquals("Separate execution plan", progress.routeSummary);
        assertTrue(progress.chosenBranches.isEmpty(), "selection does not commit an alternative branch");
        assertFalse(progress.isCompleted("start"));
        assertTrue(run(fixture, "action", "select", "goal_id", "alternative").contains("already selected"));
    }

    @Test void unknownFtbAndCompletedGoalsAreNotSelectable() throws Exception {
        Fixture fixture = fixture("authority");
        saveRoute(fixture);
        GoalProgress progress = fixture.state().goals();
        assertTrue(run(fixture, "action", "select", "goal_id", "ftb-unknown").contains("FTB unlock state is unknown"));
        assertEquals("", progress.routeGoalId);
        progress.complete("completed");
        assertTrue(run(fixture, "action", "select", "goal_id", "completed").contains("completed goals cannot be selected"));
        assertFalse(PackRouteTool.hasCurrentGoal(fixture.set(), progress));
    }

    @Test void manualEditsPauseResumeAndDeleteRequireFreshRevisionAndPreservePause() throws Exception {
        Fixture fixture = fixture("manual-actions");
        String fingerprint = PackRouteTool.fingerprint(fixture.set());
        PackRouteStore store = PackRouteTool.store(fixture.state());
        assertTrue(store.update("0", "initial", fingerprint, false));
        String revision = store.snapshot().revision();
        assertTrue(run(fixture, "action", "pause", "revision", revision).contains("paused"));
        PackRouteStore.Snapshot paused = store.snapshot();
        assertTrue(run(fixture, "action", "resume", "revision", revision).contains("stale"));
        assertTrue(run(fixture, "action", "resume", "revision", paused.revision()).contains("resumed"));
        PackRouteStore.Snapshot resumed = store.snapshot();
        assertTrue(run(fixture, "action", "edit", "revision", resumed.revision(), "summary", "player replacement").contains("edited"));
        PackRouteStore.Snapshot edited = store.snapshot();
        assertEquals("player replacement", edited.summary());
        assertEquals(fingerprint, edited.fingerprint());
        assertTrue(run(fixture, "action", "pause", "revision", edited.revision()).contains("paused"));
        PackRouteStore.Snapshot pausedAgain = store.snapshot();
        assertTrue(run(fixture, "action", "delete", "revision", pausedAgain.revision()).contains("deleted"));
        PackRouteStore.Snapshot deleted = store.snapshot();
        assertEquals("", deleted.summary());
        assertEquals("", deleted.fingerprint());
        assertTrue(deleted.paused());
        assertTrue(run(fixture, "action", "resume", "revision", "wrong").contains("stale"));
    }

    @Test void failedSelectionWriteRollsBackInMemoryTarget() throws Exception {
        Fixture fixture = fixture("failed-selection");
        saveRoute(fixture);
        java.nio.file.Files.delete(fixture.state().worldDir().toPath().resolve("goals.json"));
        java.nio.file.Files.createDirectory(fixture.state().worldDir().toPath().resolve("goals.json"));
        GoalProgress progress = fixture.state().goals();
        String response = run(fixture, "action", "select", "goal_id", "start");
        assertTrue(response.contains("could not be saved"), response);
        assertEquals("", progress.routeGoalId);
        assertEquals("", progress.routeSummary);
    }
    @Test void failedSectionPersistenceCannotCountTowardFinish() throws Exception {
        Fixture fixture = fixture("failed-section-write");
        String token = token(run(fixture, "action", "begin"));
        run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-1", 0, 10));
        Path sections = fixture.state().worldDir().toPath().resolve("pack-route-sections.json");
        java.nio.file.Files.createDirectory(sections);
        String chapterFailure = run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")));
        assertTrue(chapterFailure.startsWith("Error: pack route could not be read or saved"), chapterFailure);
        assertFalse(chapterFailure.startsWith(PackRouteTool.CHAPTER_WRITTEN));
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("chapter:chapter-1"));
        assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));

        java.nio.file.Files.delete(sections);
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")))
                .startsWith(PackRouteTool.CHAPTER_WRITTEN));
        run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-2", 0, 10));
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-2", List.of("locked", "completed")))
                .startsWith(PackRouteTool.CHAPTER_WRITTEN));
        java.nio.file.Files.delete(sections);
        java.nio.file.Files.createDirectory(sections);
        String overviewFailure = run(fixture, PackRouteSectionArgs.overviewArgs(token, List.of("chapter-1", "chapter-2"), "start"));
        assertTrue(overviewFailure.startsWith("Error: pack route could not be read or saved"), overviewFailure);
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("overview"));
        assertFalse(PackRouteTool.analysisSavedThisSession(fixture.state()));
    }

    @Test void staleTurnCannotRetargetAnotherSlotOrPersistIntoItsCapturedSlot() throws Exception {
        Fixture first = fixture("turn-first"), second = fixture("turn-second");
        saveRoute(first); saveRoute(second);
        var current = new java.util.concurrent.atomic.AtomicReference<>(first.state());
        String result = PackRouteTool.withTurnState(first.state(), () -> current.get() == first.state(), () -> {
            current.set(second.state());
            assertTrue(PackRouteTool.execute(first.state(), first.set(), args("action", "select", "goal_id", "start"))
                    .contains("binding changed"));
            return new PackRouteTool().execute(args("action", "select", "goal_id", "start"));
        });
        assertTrue(result.contains("binding changed"), result);
        assertEquals("", first.state().goals().routeGoalId);
        assertEquals("", second.state().goals().routeGoalId);
        assertEquals("", CompanionState.load(first.state().worldDir()).goals().routeGoalId);
        assertEquals("", CompanionState.load(second.state().worldDir()).goals().routeGoalId);
        assertTrue(run(first, "action", "select", "goal_id", "start").contains("Selected unlocked goal"),
                "finally restores the scope rather than leaking a stale binding");
    }

    @Test void activeReadContextAndRepeatedBeginResumeTheSameSession() {
        Fixture fixture = fixture("progress-resume");
        String first = run(fixture, "action", "begin");
        String token = token(first);
        run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-1", 0, 1));

        String read = run(fixture);
        assertTrue(read.contains("Analysis progress:"), read);
        assertTrue(read.contains("analysis_token=" + token), read);
        assertTrue(read.contains("goals read this session 1/5"), read);
        assertTrue(read.contains("\"action\":\"inspect\"") && read.contains("\"chapter\":\"chapter-1\",\"offset\":1"), read);
        assertFalse(read.contains("next_call={\"action\":\"begin\"}"), read);
        String context = PackRouteTool.context(fixture.state(), fixture.set());
        assertFalse(context.contains(token), context);
        assertTrue(context.contains("analysis_running=false"), context);
        assertTrue(context.contains("own_analysis_active=true"), context);

        String repeated = run(fixture, "action", "begin");
        assertEquals(token, token(repeated));
        assertTrue(repeated.contains("goals read this session 1/5"), repeated);
    }

    @Test void nextCallWalksTheChaptersInOrderAndOffersFinishOnlyWhenEverySectionIsWritten() throws Exception {
        Fixture fixture = fixture("progress-out-of-order");
        String token = token(run(fixture, "action", "begin"));
        String later = run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-2", 1, 2));
        assertTrue(later.contains("Returned goals [1,3) of this chapter's 3"), later);
        assertTrue(later.contains("\"action\":\"inspect\"") && later.contains("\"chapter\":\"chapter-1\",\"offset\":0"), later);
        String opening = run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-1", 0, 10));
        assertTrue(opening.contains("\"action\":\"write_chapter\"") && opening.contains("\"chapter\":\"chapter-1\""), opening);
        String written = run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")));
        assertTrue(written.contains("\"chapter\":\"chapter-2\",\"offset\":0"), "the unread first goal of chapter-2 is next: " + written);
        run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-2", 0, 10));
        assertTrue(run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-2", List.of("locked", "completed")))
                .contains("\"action\":\"write_overview\""));
        assertEquals("", PackRouteTool.store(fixture.state()).snapshot().summary(), "nothing is saved before finish");
        assertTrue(run(fixture, PackRouteSectionArgs.overviewArgs(token, List.of("chapter-1", "chapter-2"), "locked"))
                .contains("\"action\":\"finish\""));
        assertTrue(run(fixture, PackRouteSectionArgs.routeArgs("finish", token)).contains("Pack route finished"));
    }

    @Test void writtenSectionsSurviveAFailedSessionAndTheNextOneResumesFromTheFirstMissing() throws Exception {
        Fixture fixture = fixture("resume-sections");
        String token = token(run(fixture, "action", "begin"));
        run(fixture, PackRouteSectionArgs.inspectArgs(token, "chapter-1", 0, 10));
        run(fixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")));
        scope.close();
        scope = PackRouteTool.openAnalysisSession();
        String resumed = run(fixture, "action", "begin");
        assertTrue(resumed.contains("chapters written 1/2"), resumed);
        assertTrue(resumed.contains("\"chapter\":\"chapter-2\""), "chapter-1 is not read again: " + resumed);
        Fixture changed = fixture("resume-sections");
        changed.set().node("start").requirementItems.add("minecraft:stick");
        scope.close();
        scope = PackRouteTool.openAnalysisSession();
        assertTrue(run(changed, "action", "begin").contains("chapters written 0/2"));
    }

    @Test void invalidatedSessionsCannotBeginReplacementAnalyses() throws Exception {
        Fixture graph = fixture("replace-graph");
        String graphToken = token(run(graph, "action", "begin"));
        graph.set().node("start").requirementItems.add("minecraft:stick");
        String invalidGraph = run(graph, "action", "begin");
        assertTrue(invalidGraph.contains("invalidated"), invalidGraph);
        assertFalse(invalidGraph.contains("analysis_token=" + graphToken), invalidGraph);

        Fixture revision = fixture("replace-revision");
        String revisionToken = token(run(revision, "action", "begin"));
        PackRouteStore revisionStore = PackRouteTool.store(revision.state());
        assertTrue(revisionStore.update(revisionStore.snapshot().revision(), "other route", "other-fingerprint", false));
        String invalidRevision = run(revision, "action", "begin");
        assertTrue(invalidRevision.contains("invalidated"), invalidRevision);
        assertFalse(invalidRevision.contains("analysis_token=" + revisionToken), invalidRevision);

        Fixture selection = fixture("replace-selection");
        String selectionToken = token(run(selection, "action", "begin"));
        selection.state().goals().routeGoalId = "start";
        String invalidSelection = run(selection, "action", "begin");
        assertTrue(invalidSelection.contains("invalidated"), invalidSelection);
        assertFalse(invalidSelection.contains("analysis_token=" + selectionToken), invalidSelection);
    }

    @Test void legacyReadSchemaInvalidActionPausedAndReadOnlyPathsDoNotWriteGoalProgress() throws Exception {
        Fixture fixture = fixture("read-only-contract");
        Path goalsFile = fixture.state().worldDir().toPath().resolve("goals.json");
        byte[] before = java.nio.file.Files.readAllBytes(goalsFile);
        assertTrue(run(fixture).contains("next_call={\"action\":\"begin\"}"));
        JsonObject invalid = new JsonObject(); invalid.addProperty("action", 7);
        assertTrue(PackRouteTool.execute(fixture.state(), fixture.set(), invalid).contains("action must be a string"));
        JsonObject schema = new PackRouteTool().parametersSchema();
        assertEquals("[\"action\"]", schema.getAsJsonArray("required").toString());
        assertTrue(schema.getAsJsonObject("properties").getAsJsonObject("action").has("enum"));
        assertTrue(java.util.Arrays.equals(before, java.nio.file.Files.readAllBytes(goalsFile)));

        saveRoute(fixture);
        String currentRead = run(fixture);
        assertTrue(currentRead.contains("Pack route status: current"), currentRead);
        assertFalse(currentRead.contains("next_call={\"action\":\"begin\"}"), currentRead);
        Fixture paused = fixture("read-paused");
        PackRouteStore pausedStore = PackRouteTool.store(paused.state());
        assertTrue(pausedStore.update(pausedStore.snapshot().revision(), "saved route", "fingerprint", true));
        String pausedRead = run(paused);
        assertTrue(pausedRead.contains("paused by player"), pausedRead);
        assertFalse(pausedRead.contains("next_call={\"action\":\"begin\"}"), pausedRead);

        Fixture writable = fixture("read-only-state");
        Path slot = writable.state().worldDir().toPath();
        java.nio.file.Files.writeString(slot.resolve("slot.json"),
                "{\"name\":\"read-only\",\"persona\":\"observer\",\"affinity\":{\"trust\":0}}",
                java.nio.charset.StandardCharsets.UTF_8);
        CompanionState readOnly = CompanionState.loadReadOnly(slot.toFile(), slot.getFileName().toString(), "observer");
        assertNotNull(readOnly);
        Fixture readOnlyFixture = new Fixture(readOnly, writable.set());
        Path readOnlyGoals = slot.resolve("goals.json");
        byte[] readOnlyBefore = java.nio.file.Files.readAllBytes(readOnlyGoals);
        String token = token(run(readOnlyFixture, "action", "begin"));
        inspectAll(readOnlyFixture, token);
        assertTrue(run(readOnlyFixture, PackRouteSectionArgs.chapterArgs(token, "chapter-1", List.of("start", "alternative")))
                .contains("this state is read-only"));
        assertTrue(java.util.Arrays.equals(readOnlyBefore, java.nio.file.Files.readAllBytes(readOnlyGoals)));

        assertTrue(PackRouteTool.execute(fixture.state(), null, new JsonObject()).contains("no current goal graph"));
    }

}
