package com.minesystem.client.ui;

import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.render.AABB;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.render.RenderNode;
import com.sighs.apricityui.style.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Reads the shipped native page and measures its real text, not a browser approximation. */
class PackRouteResultDomTest {
    @TempDir Path root;
    @AfterEach void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    private static Element id(Document document, String name) {
        Element result = document.getElementById(name);
        assertNotNull(result, name);
        return result;
    }
    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }
    private record Fixture(CompanionState state, GoalSet set) {}
    private Fixture fixture() {
        var state = CompanionState.load(root.resolve("synthetic-slot").toFile());
        var set = new GoalSet(); set.id = "synthetic-pack"; set.title = "Synthetic pack";
        state.setGoals(new GoalProgress(set.id));
        state.goals().routeGoalId = "existing-choice";
        state.goals().routeSummary = "Independent execution plan";
        return new Fixture(state, set);
    }

    @Test void completeLiteralResultFitsNativeWidthAndScrollsWithoutChatOrMutation() throws Exception {
        Fixture f = fixture();
        String summary = "<button data-claim-node=\"fake\">literal only</button>\n"
                + "主线与可选分支；以当前游戏配方为准，未知之处待核实。\n".repeat(100) + "FINAL_MARKER";
        assertTrue(PackRouteTool.store(f.state).update("0", summary, PackRouteTool.fingerprint(f.set), false));
        Path file = f.state.worldDir().toPath().resolve("pack-route.json");
        byte[] before = Files.readAllBytes(file);
        for (int width : List.of(360, 640, 1000)) {
            Document document = ScreenThemeDomTest.page("goals", width, 540);
            try (var ignored = Document.withContext(document)) {
                AisysGoalsUi.renderPackRoute(document, f.state, f.set);
                AisysGoalsUi.showPackRoute(document, true);
                layout(document);
                Element panel = id(document, "packRoutePanel"), text = id(document, "packRouteText");
                assertEquals(summary, AisysGoalsUi.readPackRouteText(text), "full final summary, no clipping or parsing");
                assertNull(text.querySelector("button"), "model output is literal text, never an action");
                assertTrue(id(document, "packRouteStatus").getTextContent().contains("current goal line"));
                assertTrue(panel.getBoundingClientRect().width > 0 && panel.getBoundingClientRect().height > 0);
                assertTrue(id(document, "goalBrowser").getBoundingClientRect().height < .01);
                assertTrue(id(document, "activate").getBoundingClientRect().height < .01);
                List<Element> lines = text.querySelectorAll(".route-line");
                assertFalse(lines.isEmpty(), "route text must be split into cullable .route-line chunks");
                for (Element lineEl : lines) {
                    assertTrue(lineEl.getTextContent().length() <= AisysGoalsUi.ROUTE_CHUNK_MAX_CHARS,
                            "each chunk stays bounded for FontAtlas safety");
                    Text metrics = Text.of(lineEl);
                    double inner = Box.of(lineEl).innerSize().width();
                    assertTrue(inner > 0);
                    var wrapped = Text.wrap(lineEl, metrics);
                    for (String line : wrapped.lines())
                        assertTrue(Text.measureLine(metrics, line) <= inner + 1, "painted text must fit at " + width);
                    assertTrue(lineEl.getBoundingClientRect().height + 1 >= wrapped.lines().size() * metrics.lineHeight,
                            "all chunk lines have native geometry");
                }
                // Repeated 1 Hz render ticks with unchanged content must reuse existing DOM nodes (no rebuild/thrash).
                Element firstBefore = lines.get(0);
                Element lastBefore = lines.get(lines.size() - 1);
                AisysGoalsUi.renderPackRoute(document, f.state, f.set);
                List<Element> linesAfter = text.querySelectorAll(".route-line");
                assertEquals(lines.size(), linesAfter.size());
                assertSame(firstBefore, linesAfter.get(0), "unchanged route must not rebuild DOM children");
                assertSame(lastBefore, linesAfter.get(linesAfter.size() - 1), "unchanged route must reuse tail chunk");
                assertTrue(panel.scrollHeight > panel.getBoundingClientRect().height, "long result is scrollable");
                panel.setScrollTop(panel.scrollHeight);
                for (int i = 0; i < 300; i++) document.stepScrollRender();
                assertTrue(panel.getScrollTop() > 0, "real painted scroll offset advances");
                assertEquals(panel.getTargetScrollTop(), panel.getScrollTop(), .5);
                AisysGoalsUi.showPackRoute(document, false);
                layout(document);
                assertTrue(panel.getBoundingClientRect().height < .01);
                assertEquals("false", id(document, AisysGoalsUi.PACK_ROUTE_ID).getAttribute("aria-expanded"));
            } finally { document.disposeLifecycle(); }
        }
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals("existing-choice", f.state.goals().routeGoalId);
        assertEquals("Independent execution plan", f.state.goals().routeSummary);
        assertFalse(Files.exists(f.state.worldDir().toPath().resolve("chat.jsonl")));
    }

    @Test void hugePackRouteSplitsLongLinesAndCullsOffscreenChunksInViewport() throws Exception {
        Fixture f = fixture();
        StringBuilder huge = new StringBuilder();
        huge.append("【概况】\n这是一个拥有 61 个章节的大型整合包，包含主线农耕、烹饪、科技与探索。\n\n");
        huge.append("【主线顺序】\n");
        for (int i = 1; i <= 120; i++) {
            if (i > 1) huge.append(" → ");
            huge.append("第").append(i).append("阶段：解锁核心配方并完成章节里程碑（含前置依赖核验）");
        }
        huge.append("\n\n【各章定位】\n");
        for (int i = 1; i <= 65; i++) {
            huge.append("- 章节 ").append(i).append("（食旅纪行·分卷").append(i)
                    .append("）：承接前序资源产出，推进关键工作台与自动化产线，补齐农作物杂交、烹饪锅具、能源网络与次元传送门前置材料，"
                            + "并为后续 Boss 讨伐、维度探索与终局全图鉴收集提供稳定的材料保障与可选支线切换方案（具体合成表以游戏内 JEI 实时配方为准，"
                            + "若遇到模组魔改冲突则优先核对主线章节前置任务并记录当前阶段产出瓶颈）。\n");
        }
        huge.append("END_OF_HUGE_ROUTE");
        String summary = huge.toString();
        assertTrue(summary.length() > 14_000, "stress fixture should represent a large real-world modpack route: " + summary.length());
        assertTrue(PackRouteTool.store(f.state).update("0", summary, PackRouteTool.fingerprint(f.set), false));

        Document document = ScreenThemeDomTest.page("goals", 640, 540);
        try (var ignored = Document.withContext(document)) {
            AisysGoalsUi.renderPackRoute(document, f.state, f.set);
            AisysGoalsUi.showPackRoute(document, true);
            layout(document);
            Element panel = id(document, "packRoutePanel"), text = id(document, "packRouteText");
            assertEquals(summary, AisysGoalsUi.readPackRouteText(text), "chunking must be 100% lossless");
            List<Element> lines = text.querySelectorAll(".route-line");
            assertTrue(lines.size() > 80, "long single lines and 65 chapters must split into many cullable chunks");
            assertTrue(lines.get(0).getAttribute("class").contains("route-heading"), "【...】 headings are styled");
            for (Element line : lines) {
                assertTrue(line.getTextContent().length() <= AisysGoalsUi.ROUTE_CHUNK_MAX_CHARS,
                        "no single chunk may exceed the FontAtlas chunk cap");
            }

            AABB clip = RenderNode.overflowClipBox(Rect.of(panel), panel);
            assertTrue(clip.isValid(), "scrolling route panel must have a valid overflow clip box");
            int culledAtTop = 0;
            int visibleWrappedLines = 0;
            for (Element line : lines) {
                if (RenderNode.isFullyCulled(Rect.of(line), clip, clip)) {
                    culledAtTop++;
                } else {
                    visibleWrappedLines += Text.wrap(line, Text.of(line)).lines().size();
                }
            }
            assertTrue(culledAtTop >= lines.size() * 0.75,
                    "vast majority of off-screen chunks must be culled before FontDrawer runs (culled="
                            + culledAtTop + "/" + lines.size() + ")");
            assertTrue(visibleWrappedLines > 0 && visibleWrappedLines <= 60,
                    "visible rasterized lines per frame must stay far below the 2-page FontAtlas limit (got "
                            + visibleWrappedLines + ")");
            assertFalse(RenderNode.isFullyCulled(Rect.of(lines.get(0)), clip, clip), "top chunk visible at scroll=0");
            assertTrue(RenderNode.isFullyCulled(Rect.of(lines.get(lines.size() - 1)), clip, clip),
                    "bottom chunk culled at scroll=0");

            // Scroll to the bottom: top chunk becomes culled and bottom chunk becomes visible.
            panel.setScrollTop(panel.scrollHeight);
            for (int i = 0; i < 300; i++) document.stepScrollRender();
            layout(document);
            AABB clipAtBottom = RenderNode.overflowClipBox(Rect.of(panel), panel);
            assertTrue(RenderNode.isFullyCulled(Rect.of(lines.get(0)), clipAtBottom, clipAtBottom),
                    "top chunk culled after scrolling to bottom");
            assertFalse(RenderNode.isFullyCulled(Rect.of(lines.get(lines.size() - 1)), clipAtBottom, clipAtBottom),
                    "bottom chunk visible after scrolling to bottom");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test void emptyAndCorruptReadsNeverCreateRepairOrReplaceRouteFiles() throws Exception {
        Fixture f = fixture();
        Path file = f.state.worldDir().toPath().resolve("pack-route.json");
        Document document = ScreenThemeDomTest.page("goals", 640, 540);
        try (var ignored = Document.withContext(document)) {
            AisysGoalsUi.renderPackRoute(document, f.state, f.set);
            assertFalse(Files.exists(file));
            assertTrue(id(document, "packRouteStatus").getTextContent().contains("No complete route"));
            assertEquals("", id(document, "packRouteText").getTextContent());
            Files.createDirectories(file.getParent()); Files.writeString(file, "{synthetic-invalid-json");
            byte[] corrupt = Files.readAllBytes(file);
            AisysGoalsUi.renderPackRoute(document, f.state, f.set);
            assertTrue(id(document, "packRouteStatus").getTextContent().contains("cannot be read"));
            assertEquals("", id(document, "packRouteText").getTextContent());
            assertArrayEquals(corrupt, Files.readAllBytes(file));
        } finally { document.disposeLifecycle(); }
    }

    @Test void stalePausedAndMissingOwnerAreHonestWithoutRetargeting() throws Exception {
        Fixture f = fixture();
        assertTrue(PackRouteTool.store(f.state).update("0", "Old retained result", "old-graph", true));
        byte[] before = Files.readAllBytes(f.state.worldDir().toPath().resolve("pack-route.json"));
        Document document = ScreenThemeDomTest.page("goals", 640, 540);
        try (var ignored = Document.withContext(document)) {
            AisysGoalsUi.renderPackRoute(document, f.state, f.set);
            assertEquals("Old retained result", id(document, "packRouteText").getTextContent());
            String status = id(document, "packRouteStatus").getTextContent();
            assertTrue(status.contains("out of date") && status.contains("paused"));
            AisysGoalsUi.renderPackRoute(document, null, null);
            assertEquals("", id(document, "packRouteText").getTextContent());
            assertTrue(id(document, "packRouteStatus").getTextContent().contains("reopen"));
        } finally { document.disposeLifecycle(); }
        assertArrayEquals(before, Files.readAllBytes(f.state.worldDir().toPath().resolve("pack-route.json")));
        assertTrue(PackRouteTool.store(f.state).snapshot().paused());
    }
}
