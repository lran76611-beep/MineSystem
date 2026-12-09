package com.minesystem.goals;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteMapTest {
    @TempDir Path dir;

    @Test void mapUsesAliasesAndPrerequisitesInsteadOfIds() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        String text = map.text();
        assertTrue(text.contains("2 章，3 个目标"), text);
        assertTrue(text.contains("## c1 开局（2 个目标）"), text);
        assertTrue(text.contains("g2 铁器时代 ｜ 手动 ｜ ← g1"), text);
        assertTrue(text.contains("g3 击败首领 ｜ 手动 ｜ ← g2"), text);
        assertFalse(text.contains(RouteFixture.G1), "raw goal ids must not reach the model");
        assertFalse(text.contains(RouteFixture.C1), "raw chapter ids must not reach the model");
    }

    @Test void aliasesTurnIntoIdsAndBack() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        JsonObject real = map.toReal(RouteFixture.structureAliases());
        assertTrue(real.getAsJsonObject("roles").has(RouteFixture.C1));
        JsonObject stage = real.getAsJsonArray("stages").get(1).getAsJsonObject();
        assertEquals(RouteFixture.C2, stage.getAsJsonArray("chapters").get(0).getAsString());
        assertEquals(RouteFixture.G3, stage.get("end_goal").getAsString());
        JsonObject path = map.toReal(RouteFixture.mainLineAliases());
        assertEquals(RouteFixture.G2, path.getAsJsonArray("main_path").get(1).getAsString());
        assertEquals("main_path 里的 g9 不是目标 ID；c2 缺失",
                map.toAlias("main_path 里的 g9 不是目标 ID；" + RouteFixture.C2 + " 缺失"));
    }

    @Test void unknownAliasesAreLeftForValidation() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteMap map = PackRouteMap.build(fixture.set, fixture.graph());
        JsonObject args = RouteFixture.mainLineAliases();
        args.add("main_path", RouteFixture.array("g1", "g99"));
        assertEquals("g99", map.toReal(args).getAsJsonArray("main_path").get(1).getAsString());
    }

    @Test void proseAliasesBecomeTitlesAndIds() {
        RouteFixture fixture = new RouteFixture(dir);
        PackRouteSections.Graph graph = fixture.graph();
        var aliases = PackRouteMap.aliases(graph);
        assertEquals("先做「铁器时代」[" + RouteFixture.G2 + "]，再去「后期」。",
                PackRouteMap.titled(graph, aliases, "先做g2，再去c2。"));
        assertEquals("[" + RouteFixture.G3 + "]（击败首领）收尾", PackRouteMap.titled(graph, aliases, "g3（击败首领）收尾"));
        assertEquals("g99 与 log2 不变", PackRouteMap.titled(graph, aliases, "g99 与 log2 不变"));
    }
}
