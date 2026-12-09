package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The goal page's structure, built the way the renderer builds it.
 *
 * <p>Written because the chapter headings did not appear on screen while the nodes under them did,
 * and every other part had been shown correct: the file on disk carries its chapters, the loader
 * reads them, and the grouping over the real 403-node set produces 15 groups. So the remaining
 * question was the DOM itself - whether the headings are really among the children once the whole
 * set is added, and whether the engine gives them a box.
 *
 * <p>Deliberately uses the same DOM calls the renderer does, and a set the size of the real one:
 * this is the case that a one-node test would not have exercised.
 */
class GoalsChapterRenderTest {

    private static final String PAGE = "assets/apricityui/apricity/screens/goals.html";
    private static final String TOKENS = "assets/apricityui/apricity/aisys/tokens.css";
    private static final String UI = "assets/apricityui/apricity/aisys/ui.css";
    private static final String GOALS_CSS = "assets/apricityui/apricity/aisys/opus-goals.css";

    private static Document page() throws Exception {
        Document document = new Document("test://goals", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(resource(TOKENS), cache, "test://tokens.css");
        CSS.readCSS(resource(UI), cache, "test://ui.css");
        CSS.readCSS(resource(GOALS_CSS), cache, "test://goals.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();

        Element body = new Element(document, "div");
        body.setAttribute("class", "body opus-goals");
        Element detail = new Element(document, "div");
        detail.setAttribute("class", "detail");
        document.body.appendChild(body);
        body.appendChild(detail);
        Size.setViewportOverride(512, 288);
        return document;
    }

    /** A set shaped like the imported one: many chapters, many nodes. */
    private static GoalSet manyChapters(int chapters, int perChapter) {
        GoalSet set = new GoalSet();
        set.id = "ftb";
        for (int c = 0; c < chapters; c++) {
            String chapterId = "chapter" + c;
            set.chapters.add(new GoalSet.Chapter(chapterId, "章节" + c, c));
            for (int n = 0; n < perChapter; n++) {
                BaseGoal goal = new BaseGoal();
                goal.id = chapterId + "_node" + n;
                goal.title = "节点 " + n;
                goal.chapter = chapterId;
                set.nodes.add(goal);
            }
        }
        return set;
    }

    /** Builds the detail column exactly as renderDetail does. */
    private static Element build(Document document, GoalSet set, GoalProgress progress) {
        Element detail = find(document.body, "detail");
        for (AisysGoalsUi.ChapterGroup group : AisysGoalsUi.groupedByChapter(set, progress)) {
            Element head = AuiDom.create(document, "div", "chapter");
            head.setTextContent(AisysGoalsUi.chapterLabel(group, progress));
            detail.appendChild(head);
            for (BaseGoal goal : group.nodes()) {
                Element node = AuiDom.create(document, "div", "node locked");
                Element title = AuiDom.create(document, "div", "t");
                title.setTextContent(goal.title);
                node.appendChild(title);
                detail.appendChild(node);
            }
        }
        AuiDom.childrenChanged(detail);
        return detail;
    }

    @Test
    void completedUnclaimedGoalsUseTheHoneyBarInsteadOfGreenOrPurple() throws Exception {
        Document document = ScreenThemeDomTest.page("goals", 720);
        try (var context = Document.withContext(document)) {
            for (Object[] state : List.of(new Object[]{"unclaimed", 0xFFD9A441},
                    new Object[]{"done", 0xFF9ACA9F}, new Object[]{"available", 0xFF9DB8E6})) {
                Element node = AuiDom.create(document, "div", "node " + state[0]);
                document.getElementById("detail").appendChild(node);
                assertEquals(state[1], com.sighs.apricityui.layout.Box.of(node).getBorderLeftSide().color().getValue(), (String) state[0]);
            }
        } finally { document.disposeLifecycle(); }
        assertEquals("node unclaimed",
                com.minesystem.goals.GoalPresentation.nodeClass(true, true, false));
        assertEquals("node done",
                com.minesystem.goals.GoalPresentation.nodeClass(true, false, false));
        assertEquals("node available",
                com.minesystem.goals.GoalPresentation.nodeClass(false, false, true));
    }


    @Test
    void everyChapterHeadingIsInTheDetailColumn() throws Exception {
        Document document = page();
        GoalSet set = manyChapters(15, 27);        // 405 nodes, the size of the real import
        Element detail = build(document, set, new GoalProgress("ftb"));

        List<Element> heads = new ArrayList<>();
        List<Element> nodes = new ArrayList<>();
        for (Element child : detail.getChildren()) {
            String classes = child.getAttribute("class");
            if (classes == null) continue;
            if (classes.contains("chapter")) heads.add(child);
            if (classes.contains("node")) nodes.add(child);
        }

        System.out.println("[minesystem] detail children=" + detail.getChildren().size()
                + " chapterHeads=" + heads.size() + " nodes=" + nodes.size());

        assertEquals(15, heads.size(), "every chapter must have a heading in the column");
        assertEquals(405, nodes.size(), "and every node must still be there");
        // The headings are interleaved, not all at the top: the first child is a heading.
        assertTrue(detail.getChildren().get(0).getAttribute("class").contains("chapter"),
                "the first child is a chapter heading");
    }

    @Test
    void aChapterHeadingGetsABoxFromTheEngine() throws Exception {
        // Not just present in the DOM: it has to be given width and height, or it exists invisibly -
        // which is exactly what a missing heading on screen would be.
        Document document = page();
        GoalSet set = manyChapters(3, 4);
        Element detail = build(document, set, new GoalProgress("ftb"));

        Element head = null;
        for (Element child : detail.getChildren()) {
            String classes = child.getAttribute("class");
            if (classes != null && classes.contains("chapter")) {
                head = child;
                break;
            }
        }
        assertFalse(head == null, "a chapter heading exists");

        double width = Size.of(head).width();
        double height = Size.of(head).height();
        System.out.println("[minesystem] heading box " + width + "x" + height
                + " text=[" + head.getTextContent() + "]");

        assertTrue(width > 0, "the heading has a width, or it cannot show its text");
        assertTrue(height > 0, "and a height");
        assertTrue(head.getTextContent().contains("章节0"), head.getTextContent());
    }

    @Test
    void aChapterHeadingIsPaintedSomewhereVisible() throws Exception {
        // Position as well as size: an element with a box that is laid out outside the column would
        // be clipped, which looks the same as absent.
        Document document = page();
        Element detail = build(document, manyChapters(2, 2), new GoalProgress("ftb"));

        Element head = null;
        for (Element child : detail.getChildren()) {
            String classes = child.getAttribute("class");
            if (classes != null && classes.contains("chapter")) {
                head = child;
                break;
            }
        }
        assertFalse(head == null);

        // DOMRect exposes plain fields (x, y, width, height, left/top/right/bottom), not accessors.
        var box = detail.getBoundingClientRect();
        var headBox = head.getBoundingClientRect();
        System.out.println("[minesystem] detail " + box.width + "x" + box.height
                + " at " + box.x + "," + box.y
                + " | heading " + headBox.width + "x" + headBox.height
                + " at " + headBox.x + "," + headBox.y);

        assertTrue(headBox.width > 0 && headBox.height > 0,
                "the heading has a box to be drawn in");
        // Inside the column rather than beside it: an element laid out outside its parent is clipped
        // by it, which looks the same on screen as not existing.
        assertTrue(headBox.x >= box.x - 1,
                "the heading is not to the left of its column: heading x=" + headBox.x
                        + " column x=" + box.x);
        assertTrue(headBox.right <= box.right + 1,
                "nor past its right edge: heading right=" + headBox.right
                        + " column right=" + box.right);
    }

    // ---- harness -----------------------------------------------------------

    private static String resource(String path) throws Exception {
        try (java.io.InputStream in = GoalsChapterRenderTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing shipped resource: " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String styleBlock(String html) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<style[^>]*>(.*?)</style>", java.util.regex.Pattern.DOTALL).matcher(html);
        return m.find() ? m.group(1) : "";
    }

    private static Element find(Element element, String className) {
        if (element == null) return null;
        String classes = element.getAttribute("class");
        if (classes != null) {
            for (String part : classes.split("\\s+")) {
                if (part.equals(className)) return element;
            }
        }
        for (Element child : element.getChildren()) {
            Element hit = find(child, className);
            if (hit != null) return hit;
        }
        return null;
    }

    @Test
    void pickingAChapterNarrowsTheDetailToIt() {
        // The reason chapter navigation exists: the screenshot that started this was the middle of a
        // 51-node chapter, so the heading that would have said where the player was had scrolled out
        // of sight. A wall of 403 nodes cannot show structure by itself.
        GoalSet set = manyChapters(3, 20);
        GoalProgress progress = new GoalProgress("ftb");

        // Every chapter when nothing is picked.
        AisysGoalsUi.selectChapter(null);
        assertEquals(3, AisysGoalsUi.visibleGroups(set, progress).size(), "all chapters by default");

        // Only the picked one afterwards - asked of the function that decides what to show, so the
        // assertion is about the real decision rather than about a filter in a caller.
        AisysGoalsUi.selectChapter("chapter1");
        List<AisysGoalsUi.ChapterGroup> focused = AisysGoalsUi.visibleGroups(set, progress);
        assertEquals(1, focused.size(), "one chapter is shown when one is picked");
        assertEquals("chapter1", focused.get(0).chapter().id);
        assertEquals(20, focused.get(0).nodes().size(), "and all of its nodes with it");

        // And clearing it brings everything back, which is how the player returns to the full view.
        AisysGoalsUi.selectChapter(null);
        assertEquals(3, AisysGoalsUi.visibleGroups(set, progress).size());
    }

    @Test
    void aChapterRowCarriesItsIdForTheClickHandler() throws Exception {
        // The screen reads a clicked row's id, so the row has to carry one; a row without it would
        // silently do nothing when clicked.
        Document document = page();
        Element row = AuiDom.create(document, "div", "chapter-row");
        row.setAttribute("data-chapter", "3B2B86CD639FF0B5");
        assertEquals("3B2B86CD639FF0B5", AisysGoalsUi.pickedChapter(row));
        assertEquals(null, AisysGoalsUi.pickedChapter(AuiDom.create(document, "div", "set")),
                "a line row is not a chapter row");
    }

    @Test
    void unlockedNodesComeFirst() {
        // The request: a chapter is mostly locked at any given moment, so in declaration order the
        // few things the player can act on are scattered through a wall of ones they cannot.
        //
        // "Locked" has to be made true: a node only blocks when it has a prerequisite that is not
        // done. Naming one "locked" proves nothing - the first draft of this test did exactly that
        // and passed its names straight through the sort, which is how the sort was shown to be
        // working on state rather than on labels.
        GoalSet set = new GoalSet();
        set.id = "ftb";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        set.nodes.add(locked("locked1", "c1", "gate"));
        set.nodes.add(nodeOf("free1", "c1"));
        set.nodes.add(locked("locked2", "c1", "gate"));
        set.nodes.add(nodeOf("free2", "c1"));

        List<BaseGoal> ordered = AisysGoalsUi
                .visibleGroups(set, new GoalProgress("ftb")).get(0).nodes();

        List<String> ids = new ArrayList<>();
        for (BaseGoal goal : ordered) ids.add(goal.id);
        assertEquals(List.of("free1", "free2", "locked1", "locked2"), ids,
                "everything unlocked first, and the pack's own order kept inside each group");
    }

    @Test
    void finishedNodesGoLast() {
        // The node already done is the one the player has least reason to look at twice - and by the
        // end of a pack it is the most numerous.
        GoalSet set = new GoalSet();
        set.id = "ftb";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        set.nodes.add(nodeOf("done1", "c1"));
        set.nodes.add(locked("blocked1", "c1", "gate"));
        set.nodes.add(nodeOf("free1", "c1"));
        set.nodes.add(nodeOf("done2", "c1"));

        GoalProgress progress = new GoalProgress("ftb");
        progress.complete("done1");
        progress.complete("done2");

        List<BaseGoal> ordered = AisysGoalsUi.visibleGroups(set, progress).get(0).nodes();
        List<String> ids = new ArrayList<>();
        for (BaseGoal goal : ordered) ids.add(goal.id);
        assertEquals(List.of("free1", "blocked1", "done1", "done2"), ids,
                "actionable, then blocked, then finished");
    }

    @Test
    void theOrderFollowsProgressAndNotTheFile() {
        // The same set, ordered two ways depending on what the player has done: finishing the thing
        // that was blocking a node must move it to the front. A sort that did not follow the progress
        // would pass the test above and still show a stale order.
        GoalSet set = new GoalSet();
        set.id = "ftb";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        BaseGoal first = nodeOf("first", "c1");
        BaseGoal second = nodeOf("second", "c1");
        second.requires.add("first");
        set.nodes.add(first);
        set.nodes.add(second);

        GoalProgress before = new GoalProgress("ftb");
        List<String> orderedBefore = new ArrayList<>();
        for (BaseGoal goal : AisysGoalsUi.visibleGroups(set, before).get(0).nodes()) {
            orderedBefore.add(goal.id);
        }
        assertEquals(List.of("first", "second"), orderedBefore,
                "only the first is reachable, so it leads");

        // Finish it: the second becomes reachable and must move ahead of the first, which is now
        // finished.
        GoalProgress after = new GoalProgress("ftb");
        after.complete("first");
        List<String> orderedAfter = new ArrayList<>();
        for (BaseGoal goal : AisysGoalsUi.visibleGroups(set, after).get(0).nodes()) {
            orderedAfter.add(goal.id);
        }
        assertEquals(List.of("second", "first"), orderedAfter,
                "the newly reachable node leads and the finished one drops behind");
    }

    @Test
    void everyNodeIsStillShownExactlyOnce() {
        // Ordering must not be a filter: a node dropped by the sort would look like a node the pack
        // never declared.
        GoalSet set = manyChapters(4, 9);
        GoalProgress progress = new GoalProgress("ftb");
        progress.complete(set.nodes.get(0).id);

        int shown = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AisysGoalsUi.ChapterGroup group : AisysGoalsUi.visibleGroups(set, progress)) {
            for (BaseGoal goal : group.nodes()) {
                shown++;
                assertTrue(seen.add(goal.id), "a node appeared twice: " + goal.id);
            }
        }
        assertEquals(36, shown, "every node is shown once, in some order");
    }

    private static BaseGoal nodeOf(String id, String chapterId) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = id;
        goal.chapter = chapterId;
        return goal;
    }

    /** A node that cannot be started, because its prerequisite is not done. */
    private static BaseGoal locked(String id, String chapterId, String prerequisite) {
        BaseGoal goal = nodeOf(id, chapterId);
        goal.requires.add(prerequisite);
        return goal;
    }

    @Test
    void aChapterRowIsDrawnAsAChildOfItsLine() throws Exception {
        // The complaint was visual - the chapters read as siblings of the lines rather than as
        // children of one - so the difference has to be measured, not assumed. A line is a card:
        // a panel, a shadow, a full-width box. A chapter is subordinate: indented, flat, no shadow.
        Document document = page();
        // The page() helper builds only the detail column; the side column is added here because
        // this test is about the side column.
        Element side = AuiDom.create(document, "div", "goal-side");
        Element sets = AuiDom.create(document, "div", "goal-sets");
        side.appendChild(sets);
        find(document.body, "body").appendChild(side);
        assertNotNull(sets, "the side column exists");

        Element line = AuiDom.create(document, "div", "goal-set selected");
        Element lineName = AuiDom.create(document, "div", "n");
        lineName.setTextContent("整合包任务（FTB 导入）");
        line.appendChild(lineName);
        sets.appendChild(line);

        Element chapter = AuiDom.create(document, "div", "goal-chapter");
        Element chapterName = AuiDom.create(document, "div", "n");
        chapterName.setTextContent("初临世界");
        chapter.appendChild(chapterName);
        sets.appendChild(chapter);
        AuiDom.childrenChanged(sets);

        var lineBox = line.getBoundingClientRect();
        var chapterBox = chapter.getBoundingClientRect();
        System.out.println("[minesystem] line " + lineBox.x + "," + lineBox.y
                + " " + lineBox.width + "x" + lineBox.height
                + " | chapter " + chapterBox.x + "," + chapterBox.y
                + " " + chapterBox.width + "x" + chapterBox.height);

        assertTrue(chapterBox.height > 0, "the chapter row renders");
        // Indented, so it reads as belonging to the line above rather than starting a new one.
        assertTrue(chapterBox.x > lineBox.x,
                "the chapter is indented past its line: chapter x=" + chapterBox.x
                        + " line x=" + lineBox.x);
        // Narrower than the line, because it gives up room to the indent.
        assertTrue(chapterBox.width < lineBox.width,
                "and narrower, so the indent is real: chapter w=" + chapterBox.width
                        + " line w=" + lineBox.width);
    }

    @Test
    void bothTheLineAndItsChapterSayTheyAreClickable() throws Exception {
        // Reported: the chapter rows did not show a hand cursor while the goal lines did. The cause is
        // how the engine decides it - it asks the element under the pointer and then walks UP its
        // ancestors - so a row whose ancestors set nothing gets the plain arrow. The lines resolved
        // a hand because their own rule sets it; the chapter rows had been given the hover background
        // but not the cursor.
        //
        // Both are asserted, because the interesting fact is the agreement between them: a chapter row
        // is clickable in exactly the same way a line is, and must look it.
        Document document = page();
        Element side = AuiDom.create(document, "div", "goal-side");
        Element sets = AuiDom.create(document, "div", "goal-sets");
        side.appendChild(sets);
        find(document.body, "body").appendChild(side);

        Element line = AuiDom.create(document, "div", "goal-set");
        Element lineName = AuiDom.create(document, "div", "n");
        line.appendChild(lineName);
        sets.appendChild(line);

        Element chapter = AuiDom.create(document, "div", "goal-chapter");
        Element chapterName = AuiDom.create(document, "div", "n");
        chapter.appendChild(chapterName);
        sets.appendChild(chapter);
        AuiDom.childrenChanged(sets);

        String lineCursor = line.getComputedStyle().cursor;
        String chapterCursor = chapter.getComputedStyle().cursor;
        System.out.println("[minesystem] cursor: line=[" + lineCursor
                + "] chapter=[" + chapterCursor + "]");

        assertEquals("pointer", lineCursor, "a goal line is clickable and says so");
        assertEquals("pointer", chapterCursor,
                "and so is a chapter row - it responds to a click in the same way");
    }

    @Test
    void aChapterRowsChildInheritsTheCursorByWalkingUp() throws Exception {
        // Which is what the engine's lookup means in practice: the name inside a chapter row is not
        // clickable on its own, and the click still has to read as a hand because the row above it
        // says so. If this stopped working the row would look inert again, with the cursor set one
        // level too low to be seen.
        Document document = page();
        Element side = AuiDom.create(document, "div", "goal-side");
        Element sets = AuiDom.create(document, "div", "goal-sets");
        side.appendChild(sets);
        find(document.body, "body").appendChild(side);

        Element chapter = AuiDom.create(document, "div", "goal-chapter");
        Element name = AuiDom.create(document, "div", "n");
        name.setTextContent("初临世界");
        chapter.appendChild(name);
        sets.appendChild(chapter);
        AuiDom.childrenChanged(sets);

        // The child's own rule sets no cursor, so its computed value is empty - the engine walks up
        // from it and finds the row's. Asserting the row is what proves the walk has something to
        // find; asserting the child alone would be asserting the absence.
        String own = name.getComputedStyle().cursor;
        assertFalse("pointer".equals(own),
                "the label does not set its own cursor: " + own);
        assertEquals("pointer", chapter.getComputedStyle().cursor,
                "the row does, and that is what the walk reaches");
    }

    @Test
    void aDeepLinkChangesTheGraphChapterBeforeItsFirstRender() throws Exception {
        Element.register(com.sighs.apricityui.element.Svg.TAG_NAME,
                (owner, tag) -> new com.sighs.apricityui.element.Svg(owner));
        Document document = page();
        try {
            Element detail = find(document.body, "detail");
            detail.setAttribute("id", AisysGoalsUi.DETAIL_ID);
            Element graph = AuiDom.create(document, "div", "goal-graph");
            graph.setAttribute("id", AisysGoalsUi.GRAPH_ID);
            find(document.body, "body").appendChild(graph);
            GoalSet set = manyChapters(2, 1);
            AisysGoalsUi.selectSet(set);
            assertEquals("chapter0", AisysGoalsUi.selectedChapter());
            AisysGoalsUi.focusNode("chapter1_node0");

            AisysGoalsUi.renderDetail(document, set, new GoalProgress(set.id));

            assertEquals("chapter1", AisysGoalsUi.selectedChapter());
            assertTrue(graph.getChildren().stream().anyMatch(element ->
                    "chapter1_node0".equals(element.getAttribute("data-node"))),
                    "the first graph render must already contain the deep-linked chapter");
            assertFalse(graph.getChildren().stream().anyMatch(element ->
                    "chapter0_node0".equals(element.getAttribute("data-node"))),
                    "the previous chapter must not remain in the graph");
        } finally {
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
        }
    }

    /**
     * Links and stars share one canvas and one coordinate space, so every star is painted exactly where
     * its click target sits. They used to be DOM strips whose length and angle mixed percentages of the
     * box's width and height, which put lines off their stars on the wide graph.
     */
    @Test
    void graphStarsArePaintedUnderTheirClickTargetsOnOneCanvas() throws Exception {
        Element.register("CANVAS", (owner, tag) -> new com.sighs.apricityui.element.Canvas(owner));
        Document document = page();
        try {
            Element detail = find(document.body, "detail");
            detail.setAttribute("id", AisysGoalsUi.DETAIL_ID);
            Element graph = AuiDom.create(document, "div", "goal-graph");
            graph.setAttribute("id", AisysGoalsUi.GRAPH_ID);
            find(document.body, "body").appendChild(graph);
            GoalSet set = manyChapters(1, 6);
            AisysGoalsUi.selectSet(set);
            AisysGoalsUi.renderDetail(document, set, new GoalProgress(set.id));

            Element canvasElement = document.getElementById(AisysGoalsUi.GRAPH_CANVAS_ID);
            assertNotNull(canvasElement, "links and stars are painted on a canvas");
            var canvas = (com.sighs.apricityui.element.Canvas) canvasElement;
            List<Element> targets = graph.getChildren().stream()
                    .filter(element -> element.getAttribute("data-node") != null).toList();
            assertEquals(6, targets.size());
            for (Element target : targets) {
                assertEquals("", target.getTextContent(), "the star is painted, not a glyph drawn from the box origin");
                assertTrue(target.getInlineStylePropertyValue("transform") == null
                        || target.getInlineStylePropertyValue("transform").isBlank(), "no translate to go stale");
                double x = Double.parseDouble(target.getInlineStylePropertyValue("left").replace("%", ""));
                double y = Double.parseDouble(target.getInlineStylePropertyValue("top").replace("%", ""));
                int px = (int) Math.round(x / 100 * canvas.getWidth());
                int py = (int) Math.round(y / 100 * canvas.getHeight());
                assertTrue((canvas.getSurface().getRGB(px, py) >>> 24) > 0,
                        "a star is painted at its target's centre: " + target.getAttribute("data-node"));
            }
        } finally {
            Element.register("CANVAS", Element::new);
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
        }
    }

    private static void commitLayout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    /**
     * The map used to stretch x and y independently to fill a wide, low box, which squashed every
     * chapter flat. Both axes now share one scale, centred, and the panel height follows the chapter.
     */
    @Test
    void graphKeepsTheChapterProportions() {
        double[] wide = AisysGoalsUi.graphTransform(1000, 300, 22, 4);
        assertEquals((1000 - 2 * AisysGoalsUi.GRAPH_PAD_X) / 22, wide[0], 1e-9, "a wide chapter fits the width");
        assertEquals(AisysGoalsUi.GRAPH_PAD_X, wide[1], 1e-9);
        assertEquals((300 - 4 * wide[0]) / 2, wide[2], 1e-9, "and is centred vertically at the same scale");
        double[] tall = AisysGoalsUi.graphTransform(1000, 300, 4, 22);
        assertEquals((300 - 2 * AisysGoalsUi.GRAPH_PAD_Y) / 22, tall[0], 1e-9, "a tall chapter fits the height");
        assertEquals((1000 - 4 * tall[0]) / 2, tall[1], 1e-9, "and is centred horizontally");
        double[] small = AisysGoalsUi.graphTransform(1000, 300, 2, 1);
        assertEquals(AisysGoalsUi.GRAPH_UNIT_MAX, small[0], 1e-9, "a small chapter is not blown up");
        assertEquals((1000 - 2 * AisysGoalsUi.GRAPH_UNIT_MAX) / 2, small[1], 1e-9);
        double[] single = AisysGoalsUi.graphTransform(400, 150, 0, 0);
        assertEquals(200, single[1], 1e-9);
        assertEquals(75, single[2], 1e-9, "one star sits in the middle");

        assertEquals(4 * AisysGoalsUi.GRAPH_UNIT_MAX + 2 * AisysGoalsUi.GRAPH_PAD_Y,
                AisysGoalsUi.graphHeightFor(1680, 900, 22, 4), 1.0, "a wide chapter gets a strip of its own height");
        assertEquals(900 * AisysGoalsUi.GRAPH_HEIGHT_SHARE, AisysGoalsUi.graphHeightFor(1000, 900, 4, 22), 1.0,
                "a tall chapter is capped at a share of the column");
        assertEquals(AisysGoalsUi.GRAPH_HEIGHT_MIN, AisysGoalsUi.graphHeightFor(1000, 900, 10, 0), 1e-9,
                "a single row still gets a usable panel");
        assertEquals(AisysGoalsUi.GRAPH_HEIGHT_MIN, AisysGoalsUi.graphHeightFor(1000, 100, 4, 22), 1e-9,
                "a short window never squeezes the panel below its minimum");
    }

    @Test
    void graphBitmapBoundsPendingNarrowAndPathologicalLayouts() {
        for (double[] box : List.of(new double[]{0, 0}, new double[]{20, 3},
                new double[]{600, 90}, new double[]{1_000_000, 1_000_000},
                new double[]{Double.NaN, Double.POSITIVE_INFINITY})) {
            int[] bitmap = AisysGoalsUi.graphBitmapSize(box[0], box[1]);
            assertTrue(bitmap[0] > 0 && bitmap[1] > 0, "positive bitmap for " + List.of(box[0], box[1]));
            assertTrue(bitmap[0] <= AisysGoalsUi.GRAPH_BITMAP_SIDE_MAX);
            assertTrue(bitmap[1] <= AisysGoalsUi.GRAPH_BITMAP_SIDE_MAX);
            assertTrue((long) bitmap[0] * bitmap[1] <= AisysGoalsUi.GRAPH_BITMAP_PIXELS_MAX);
        }
        assertEquals(600, AisysGoalsUi.graphBitmapSize(0, 0)[0], "pending layout uses a safe fallback width");
        assertEquals(150, AisysGoalsUi.graphBitmapSize(0, 0)[1], "pending layout uses a safe fallback height");
    }

    @Test
    void graphCanvasAlignsPixelEdgesStarsAndCenteredHitTargetsAcrossResizeAndTheme() throws Exception {
        for (int viewportWidth : List.of(360, 1280)) {
        Element.register("CANVAS", (owner, tag) -> new com.sighs.apricityui.element.Canvas(owner));
        Document document = ScreenThemeDomTest.page("goals", viewportWidth, 600);
        try {
            GoalSet set = new GoalSet();
            set.id = "graph-test";
            set.chapters.add(new GoalSet.Chapter("chapter", "章节", 0));
            BaseGoal first = nodeOf("first", "chapter");
            BaseGoal second = nodeOf("second", "chapter");
            second.requires.add(first.id);
            set.nodes.add(first);
            set.nodes.add(second);
            AisysGoalsUi.selectSet(set);
            AisysGoalsUi.renderDetail(document, set, new GoalProgress(set.id));
            document.flushPendingStyleUpdates();
            Document.runWithContext(document, () -> {
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);
            });
            // The production screen fits storage after the first native layout, before painting; the
            // star targets it moves are laid out by the frame that follows.
            AisysGoalsUi.fitGraph(document);
            commitLayout(document);

            Element graph = document.getElementById(AisysGoalsUi.GRAPH_ID);
            assertNotNull(graph);
            var graphBox = graph.getBoundingClientRect();
            assertTrue(graphBox.width > 0 && graphBox.height > 0, "the actual goal graph has a native box");
            var canvas = (com.sighs.apricityui.element.Canvas)
                    document.getElementById(AisysGoalsUi.GRAPH_CANVAS_ID);
            var canvasInner = com.sighs.apricityui.layout.Box.of(canvas).innerSize();
            assertArrayEquals(AisysGoalsUi.graphBitmapSize(canvasInner.width(), canvasInner.height()),
                    new int[]{canvas.getWidth(), canvas.getHeight()});
            var canvasBox = canvas.getBoundingClientRect();
            List<Element> targets = graph.getChildren().stream()
                    .filter(element -> element.getAttribute("data-node") != null).toList();
            assertEquals(2, targets.size());
            int[][] pixels = new int[targets.size()][2];
            for (int i = 0; i < targets.size(); i++) {
                Element target = targets.get(i);
                assertEquals("", target.getTextContent(), "stars are painted, not origin-aligned glyphs");
                assertTrue(target.getInlineStylePropertyValue("transform") == null
                        || target.getInlineStylePropertyValue("transform").isBlank(), "hit targets do not use translate");
                assertTrue(target.getBoundingClientRect().width > 0, "the transparent button remains clickable");
                assertEquals(target.getAttribute("data-node"), AisysGoalsUi.pickedNode(target));
                var targetBox = target.getBoundingClientRect();
                pixels[i][0] = (int) Math.round((targetBox.x + targetBox.width / 2 - canvasBox.x)
                        * canvas.getWidth() / canvasBox.width);
                pixels[i][1] = (int) Math.round((targetBox.y + targetBox.height / 2 - canvasBox.y)
                        * canvas.getHeight() / canvasBox.height);
                assertTrue((canvas.getSurface().getRGB(pixels[i][0], pixels[i][1]) >>> 24) > 0,
                        "the center of each real hit box covers its canvas star: " + target.getAttribute("data-node"));
            }
            int midX = (pixels[0][0] + pixels[1][0]) / 2;
            int midY = (pixels[0][1] + pixels[1][1]) / 2;
            assertTrue((canvas.getSurface().getRGB(midX, midY) >>> 24) > 0,
                    "the dependency edge is painted between its pixel-aligned stars");

            int oldWidth = canvas.getWidth();
            graph.setInlineStyleProperty("width", (graphBox.width + 80) + "px");
            graph.setInlineStyleProperty("height", (graphBox.height + 20) + "px");
            graph.setInlineStyleProperty("flex", "none");
            AuiDom.touch(graph);
            document.flushPendingStyleUpdates();
            Document.runWithContext(document, () -> {
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);
            });
            AisysGoalsUi.fitGraph(document);
            commitLayout(document);
            var resizedBox = graph.getBoundingClientRect();
            assertTrue(resizedBox.width > graphBox.width,
                    "the fixture committed a wider native graph box: " + graphBox.width + " -> " + resizedBox.width);
            var resizedInner = com.sighs.apricityui.layout.Box.of(canvas).innerSize();
            var resizedCanvasBox = canvas.getBoundingClientRect();
            assertArrayEquals(AisysGoalsUi.graphBitmapSize(resizedInner.width(), resizedInner.height()),
                    new int[]{canvas.getWidth(), canvas.getHeight()}, "bitmap follows the committed canvas inner box");
            assertTrue(canvas.getWidth() > oldWidth, "a changed graph box gets a resized bitmap");

            for (boolean night : List.of(true, false)) {
                AisysPageTheme.apply(document, night);
                AisysGoalsUi.fitGraph(document);
                assertEquals(night ? "night" : "day", canvas.getAttribute("data-theme"), "theme change redraws the canvas");
                for (Element target : targets) {
                    var targetBox = target.getBoundingClientRect();
                    int x = (int) Math.round((targetBox.x + targetBox.width / 2 - resizedCanvasBox.x)
                            * canvas.getWidth() / resizedCanvasBox.width);
                    int y = (int) Math.round((targetBox.y + targetBox.height / 2 - resizedCanvasBox.y)
                            * canvas.getHeight() / resizedCanvasBox.height);
                    assertTrue((canvas.getSurface().getRGB(x, y) >>> 24) > 0,
                            "resized native target stays on its star: " + viewportWidth + "/" + target.getAttribute("data-node"));
                }
            }
        } finally {
            Element.register("CANVAS", Element::new);
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
        }
    }

    @Test
    void fitGraphNeverFightsAuiSyncSurfaceToLayoutAcrossSteadyFrames() throws Exception {
        Element.register("CANVAS", (owner, tag) -> new com.sighs.apricityui.element.Canvas(owner));
        Document document = ScreenThemeDomTest.page("goals", 1280, 720);
        try {
            GoalSet set = new GoalSet();
            set.id = "steady-frame-test";
            set.chapters.add(new GoalSet.Chapter("chapter", "章节", 0));
            BaseGoal first = nodeOf("first", "chapter");
            BaseGoal second = nodeOf("second", "chapter");
            second.requires.add(first.id);
            set.nodes.add(first);
            set.nodes.add(second);
            AisysGoalsUi.selectSet(set);
            AisysGoalsUi.renderDetail(document, set, new GoalProgress(set.id));
            commitLayout(document);

            var canvas = (com.sighs.apricityui.element.Canvas)
                    document.getElementById(AisysGoalsUi.GRAPH_CANVAS_ID);
            assertNotNull(canvas);
            var syncSurface = com.sighs.apricityui.element.Canvas.class.getDeclaredMethod("syncSurfaceToLayout");
            syncSurface.setAccessible(true);
            var surfaceDirtyField = com.sighs.apricityui.element.Canvas.class.getDeclaredField("surfaceDirty");
            surfaceDirtyField.setAccessible(true);

            // Settle initial height + canvas layout over the first 3 render frames.
            for (int frame = 0; frame < 3; frame++) {
                AisysGoalsUi.fitGraphHeight(document);
                AisysGoalsUi.fitGraph(document);
                commitLayout(document);
                syncSurface.invoke(canvas);
            }
            // Clear dirty flag as drawCanvas() -> syncTexture() does after the GPU upload completes.
            surfaceDirtyField.setBoolean(canvas, false);
            var settledSurface = canvas.getSurface();
            String settledBox = canvas.getAttribute("data-box");
            assertNotNull(settledSurface);

            // Subsequent steady frames must allocate zero new surfaces, leave surfaceDirty=false,
            // and never fight Canvas.syncSurfaceToLayout().
            for (int frame = 0; frame < 10; frame++) {
                AisysGoalsUi.fitGraphHeight(document);
                AisysGoalsUi.fitGraph(document);
                syncSurface.invoke(canvas);
                assertSame(settledSurface, canvas.getSurface(),
                        "steady frame " + frame + " must not reallocate the Canvas BufferedImage");
                assertFalse(surfaceDirtyField.getBoolean(canvas),
                        "steady frame " + frame + " must not dirty or repaint the Canvas surface");
                assertEquals(settledBox, canvas.getAttribute("data-box"));
            }
        } finally {
            Element.register("CANVAS", Element::new);
            AisysGoalsUi.focusNode(null);
            AisysGoalsUi.selectChapter(null);
            AisysGoalsUi.resetDefaultTab();
            document.disposeLifecycle();
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }
    @Test
    void expandedGoalUiUsesFilteredPlayerHintsAndOmitsAnEmptyHintRow() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/client/ui/AisysGoalsUi.java"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(source.contains("GoalPresentation.playerHint(goal.taskHints)"));
        assertTrue(source.contains("if (!hints.isBlank())"), "binding-only text must not create an empty row");
        assertTrue(source.contains("StepText.names(hints)"), "the rendered player text is the filtered copy");
        assertFalse(source.contains("StepText.names(goal.taskHints)"), "stored/model hints are never rendered directly");
    }

}
