package com.minesystem.goals;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteDraftTest {
    @TempDir Path dir;

    private static PackRouteDraft complete(RouteFixture fixture, PackRouteMap map) {
        PackRouteDraft draft = new PackRouteDraft("fp");
        PackRouteSections.Graph graph = fixture.graph();
        assertEquals(List.of(), draft.write(1, graph, map.toReal(RouteFixture.structureAliases())));
        assertEquals(List.of(), draft.write(2, graph, map.toReal(RouteFixture.mainLineAliases())));
        assertEquals(List.of(), draft.write(3, graph, RouteFixture.notesArgs()));
        return draft;
    }

    @Test void stepsAdvanceInOrderAndRenderARoute() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        PackRouteDraft draft = new PackRouteDraft("fp");
        assertEquals(1, draft.nextStep());
        PackRouteDraft done = complete(fixture, map);
        assertEquals(0, done.nextStep());
        assertEquals(3, done.stepsDone());
        String route = done.render(fixture.graph(), PackRouteDraft.MAX_RENDERED_SUMMARY);
        for (String section : List.of("【概况】", "【发展阶段】", "【主线顺序】", "【开局指引】", "【关键瓶颈】", "【风险与未知】", "【各章定位】"))
            assertTrue(route.contains(section), section + "\n" + route);
        assertTrue(route.contains("铁器时代"), route);
        assertFalse(route.matches("(?s).*(?<![A-Za-z0-9_])g[0-9]+(?![A-Za-z0-9_]).*"), "no alias may leave the analysis: " + route);
        assertTrue(route.length() <= PackRouteDraft.MAX_RENDERED_SUMMARY);
    }

    @Test void aRouteLongerThanTheOldTwelveThousandIsSavedWhenEveryFieldIsWithinItsCap() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        PackRouteDraft draft = new PackRouteDraft("fp");
        PackRouteSections.Graph graph = fixture.graph();
        draft.write(1, graph, map.toReal(RouteFixture.structureAliases()));
        draft.write(2, graph, map.toReal(RouteFixture.mainLineAliases()));
        // Short fields that name goals often: each alias grows to its title and id once rendered.
        String crowded = "先做g1再做g2，".repeat(70);
        JsonObject notes = new JsonObject();
        for (String field : List.of("overview", "bottlenecks", "optional", "risks")) notes.addProperty(field, crowded);
        assertEquals(List.of(), draft.write(3, graph, notes), "only each field's own cap applies");
        String route = draft.render(graph, PackRouteDraft.MAX_RENDERED_SUMMARY);
        assertTrue(route.length() > 12000, "the case that failed in the game: " + route.length());
    }

    @Test void structureRejectsMissingRolesAndUncoveredMainChapters() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        JsonObject args = map.toReal(RouteFixture.structureAliases());
        args.getAsJsonArray("stages").remove(1);
        List<String> problems = new PackRouteDraft("fp").write(1, fixture.graph(), args);
        assertTrue(problems.stream().anyMatch(p -> p.contains("没有放进任何阶段")), problems.toString());

        JsonObject missing = map.toReal(RouteFixture.structureAliases());
        missing.getAsJsonObject("roles").remove(RouteFixture.C2);
        problems = new PackRouteDraft("fp").write(1, fixture.graph(), missing);
        assertTrue(problems.stream().anyMatch(p -> p.contains("roles 缺少 1 个章节")), problems.toString());
    }

    @Test void mainLineRejectsUnknownGoalsAndNothingIsKept() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        PackRouteDraft draft = new PackRouteDraft("fp");
        draft.write(1, fixture.graph(), map.toReal(RouteFixture.structureAliases()));
        JsonObject args = RouteFixture.mainLineAliases();
        args.add("main_path", RouteFixture.array("g1", "g99"));
        assertFalse(draft.write(2, fixture.graph(), map.toReal(args)).isEmpty());
        assertEquals(2, draft.nextStep());
        assertNull(draft.mainLine());
    }

    @Test void savedStepsReloadAndAStaleFingerprintStartsOver() throws Exception {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        PackRouteDraft draft = new PackRouteDraft("fp");
        draft.write(1, fixture.graph(), map.toReal(RouteFixture.structureAliases()));
        draft.save(dir.toFile());
        PackRouteDraft loaded = PackRouteDraft.load(dir.toFile(), "fp", fixture.graph());
        assertEquals(2, loaded.nextStep());
        assertEquals(1, PackRouteDraft.load(dir.toFile(), "other", fixture.graph()).nextStep());
    }

    @Test void chapterDetailNamesRoleStageAndGoals() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        String detail = complete(fixture, map).chapterDetail(fixture.graph(), RouteFixture.C1, 60);
        assertTrue(detail.contains("主线"), detail);
        assertTrue(detail.contains("开局起步"), detail);
        assertTrue(detail.contains("砍树"), detail);
    }
}
