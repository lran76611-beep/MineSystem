package com.minesystem.goals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PackRouteSectionsTest {
    @TempDir Path root;
    @Test void meaningfulContentStripsUnicodeWhitespaceAndPunctuationBeforeCountingCodePoints() {
        assertNotNull(PackRouteSections.fieldError("field", "\u2003…，。—!?\u00a0", 20));
        assertNotNull(PackRouteSections.fieldError("field", " N ／ A ！ ", 20));
        assertNotNull(PackRouteSections.fieldError("field", "😀😀😀😀😀!", 20));
        assertNull(PackRouteSections.fieldError("field", "😀😀😀😀😀😀", 6));
        assertNotNull(PackRouteSections.fieldError("field", "😀".repeat(7), 6));
        assertNull(PackRouteSections.fieldError("field", "无：本章只是奖励兑换", 300));
    }

    @Test void repeatedPlaceholderOnlyContentStillRequiresAnExplanation() {
        for (String value : List.of("无".repeat(6), "TBD".repeat(3), "暂无，未知；待定。", "N / A！".repeat(4)))
            assertNotNull(PackRouteSections.fieldError("field", value, 300), value);
        assertNull(PackRouteSections.fieldError("field", "无：本章只是奖励兑换", 300));
        assertNull(PackRouteSections.fieldError("field", "TBD：需在实际服务器核实能源消耗", 300));
    }

    @Test void chapterSummaryClippingPreservesSupplementaryCharactersAtTheBoundary() {
        PackRouteSections.Graph graph = graph(1, 8, 1);
        PackRouteSections sections = new PackRouteSections("unicode-boundary");
        writeOnlyChapter(sections, graph, "chapter-0", graph.goalsByChapter().get("chapter-0"));
        PackRouteSections.Chapter chapter = sections.chapter("chapter-0");
        String prefix = "解".repeat(59) + "😀";
        for (String unlocks : List.of(prefix, prefix + "后续解锁")) {
            assertNull(PackRouteSections.fieldError("unlocks", unlocks, 300));
            sections.restoreChapter("chapter-0", new PackRouteSections.Chapter(chapter.role(), chapter.roleReason(),
                    chapter.prerequisiteIds(), chapter.prerequisites(), chapter.milestones(), unlocks, chapter.difficulties()));
            assertTrue(sections.writeOverview(graph, overviewArgs(graph, 1, false)).isEmpty());
            String rendered = sections.render(graph, PackRouteSections.MAX_RENDERED_SUMMARY);
            String line = rendered.lines().filter(value -> value.startsWith("- ")).findFirst().orElseThrow();
            assertEquals("- " + graph.chapterTitles().get("chapter-0") + " [chapter-0] 支线："
                    + prefix + (unlocks.equals(prefix) ? "" : "…"), line);
            assertTrue(line.codePoints().noneMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE));
        }
    }

    @Test void expandedRepeatedStageAndMainPathLabelsCannotOverflowGlobalSummary() {
        PackRouteSections.Graph stageGraph = graph(1, 600, 1);
        PackRouteSections stageSections = new PackRouteSections("stage-fingerprint");
        writeOnlyChapter(stageSections, stageGraph, "chapter-0", stageGraph.goalsByChapter().get("chapter-0"));
        JsonObject repeatedStages = overviewArgs(stageGraph, 12, false);
        repeatedStages.addProperty("overview", "主题与模组风格有实际依据");
        for (JsonElement element : repeatedStages.getAsJsonArray("stages"))
            element.getAsJsonObject().addProperty("note", "阶段目标推进方向详述".repeat(30));
        for (String field : List.of("main_path_note", "opening", "bottlenecks", "optional", "risks"))
            repeatedStages.addProperty(field, "具备足够具体内容，供玩家参考。".repeat(53));
        List<String> problems = stageSections.writeOverview(stageGraph, repeatedStages);
        assertTrue(problems.stream().anyMatch(value -> value.contains("超过摘要上限")), problems.toString());
        assertNull(stageSections.overview(), "an unrepresentable overview must not be accepted");

        PackRouteSections.Graph pathGraph = graph(1, 1, 40);
        PackRouteSections pathSections = new PackRouteSections("path-fingerprint");
        writeOnlyChapter(pathSections, pathGraph, "chapter-0", pathGraph.goalsByChapter().get("chapter-0"));
        JsonObject longPath = overviewArgs(pathGraph, 1, true);
        problems = pathSections.writeOverview(pathGraph, longPath);
        assertTrue(problems.stream().anyMatch(value -> value.contains("超过摘要上限")), problems.toString());
        assertNull(pathSections.overview());
    }

    @Test void renderingKeepsEveryGlobalSectionAndDropsOnlyWholeChapterRows() {
        PackRouteSections.Graph graph = graph(120, 100, 1);
        PackRouteSections sections = new PackRouteSections("many-chapters");
        for (String chapter : graph.chapterIds())
            writeOnlyChapter(sections, graph, chapter, graph.goalsByChapter().get(chapter));
        assertTrue(sections.writeOverview(graph, overviewArgs(graph, 1, false)).isEmpty());

        String rendered = sections.render(graph, PackRouteSections.MAX_RENDERED_SUMMARY);
        assertTrue(rendered.length() <= PackRouteSections.MAX_RENDERED_SUMMARY);
        for (String heading : List.of("【概况】", "【发展阶段】", "【主线顺序】", "【开局指引】",
                "【关键瓶颈】", "【支线与可选】", "【风险与未知】", "【各章定位】"))
            assertTrue(rendered.contains(heading), heading);
        assertTrue(rendered.contains("风险与未知的完整全局结论"));
        List<String> chapterLines = rendered.lines().filter(line -> line.startsWith("- ")).toList();
        assertTrue(chapterLines.size() < graph.chapterIds().size(), "chapter rows should be dropped when needed");
        for (String line : chapterLines) {
            assertTrue(graph.chapterIds().stream().anyMatch(id -> {
                String expected = "- " + graph.chapterTitles().get(id) + " [" + id + "] 支线：章节产出已经说明并且有后续解锁";
                return line.equals(expected);
            }), "a chapter row must be complete, not a partial line: " + line);
        }
    }

    @Test void malformedSavedSectionIsDiscardedInsteadOfResumed() throws Exception {
        PackRouteSections.Graph graph = graph(1, 8, 1);
        PackRouteSections sections = new PackRouteSections("saved-fingerprint");
        writeOnlyChapter(sections, graph, "chapter-0", graph.goalsByChapter().get("chapter-0"));
        assertTrue(sections.writeOverview(graph, overviewArgs(graph, 1, false)).isEmpty());
        sections.save(root.toFile());
        assertTrue(PackRouteSections.load(root.toFile(), "saved-fingerprint", graph).missing(graph).isEmpty());
        assertEquals(List.of("chapter:chapter-0", "overview"),
                PackRouteSections.load(root.toFile(), "different-fingerprint", graph).missing(graph));

        java.nio.file.Files.writeString(PackRouteSections.file(root.toFile()).toPath(),
                "{\"version\":1,\"fingerprint\":\"saved-fingerprint\",\"chapters\":{\"chapter-0\":{\"role\":\"支线\"}}}");
        PackRouteSections reset = PackRouteSections.load(root.toFile(), "saved-fingerprint", graph);
        assertEquals(List.of("chapter:chapter-0", "overview"), reset.missing(graph));
        assertEquals("", reset.render(graph, PackRouteSections.MAX_RENDERED_SUMMARY));
    }


    private static PackRouteSections.Graph graph(int chapterCount, int titleLength, int goalsPerChapter) {
        List<String> chapters = new ArrayList<>();
        Map<String, String> chapterTitles = new LinkedHashMap<>();
        Map<String, List<String>> goalsByChapter = new LinkedHashMap<>();
        Map<String, String> goalTitles = new LinkedHashMap<>();
        Map<String, Integer> goalIndex = new LinkedHashMap<>();
        int position = 0;
        for (int c = 0; c < chapterCount; c++) {
            String chapter = "chapter-" + c;
            chapters.add(chapter);
            chapterTitles.put(chapter, "C".repeat(titleLength) + c);
            List<String> goals = new ArrayList<>();
            for (int g = 0; g < goalsPerChapter; g++) {
                String goal = "g" + c + "-" + g;
                goals.add(goal);
                goalTitles.put(goal, goalsPerChapter == 40 ? "G".repeat(300) + goal : "目标 " + goal);
                goalIndex.put(goal, position++);
            }
            goalsByChapter.put(chapter, goals);
        }
        return new PackRouteSections.Graph(List.copyOf(chapters), chapterTitles, goalsByChapter, goalTitles, goalIndex);
    }

    private static void writeOnlyChapter(PackRouteSections sections, PackRouteSections.Graph graph,
                                         String chapter, List<String> goals) {
        JsonObject args = new JsonObject();
        args.addProperty("role", "支线");
        args.addProperty("role_reason", "本章承担独立支线并给出明确定位");
        args.add("prerequisite_ids", new JsonArray());
        args.addProperty("prerequisites", "无前置，因为本章可以独立开始");
        JsonArray milestones = new JsonArray();
        for (String goal : goals.subList(0, Math.min(goals.size(), Math.min(2, goals.size())))) milestones.add(goal);
        args.add("milestones", milestones);
        args.addProperty("unlocks", "章节产出已经说明并且有后续解锁");
        args.addProperty("difficulties", "主要困难与尚待核实之处已经说明");
        assertTrue(sections.writeChapter(graph, chapter, args).isEmpty(), chapter);
    }

    private static JsonObject overviewArgs(PackRouteSections.Graph graph, int stageCount, boolean longPath) {
        JsonObject args = new JsonObject();
        args.addProperty("overview", "整合包主题与核心模组关系清晰");
        JsonArray stages = new JsonArray();
        for (int i = 0; i < stageCount; i++) {
            JsonObject stage = new JsonObject();
            stage.addProperty("name", "阶段 " + i);
            JsonArray chapters = new JsonArray();
            chapters.add(graph.chapterIds().get(0));
            stage.add("chapters", chapters);
            stage.addProperty("end_goal", graph.goalsByChapter().get(graph.chapterIds().get(0)).get(0));
            stage.addProperty("note", "此阶段目标、推进方向和完成条件都已说明");
            stages.add(stage);
        }
        args.add("stages", stages);
        JsonArray path = new JsonArray();
        if (longPath) {
            for (String id : graph.allGoals()) path.add(id);
        } else {
            path.add(graph.goalsByChapter().get(graph.chapterIds().get(0)).get(0));
        }
        args.add("main_path", path);
        args.addProperty("main_path_note", "关键路径按目标依赖顺序推进并解释原因");
        args.addProperty("opening", "开局先收集木材并制作基础工具");
        args.addProperty("bottlenecks", "关键机器材料及其制作方法都有明确说明");
        args.addProperty("optional", "支线内容与可选玩法已经区分并且说明");
        args.addProperty("risks", "风险与未知的完整全局结论");
        return args;
    }
}
