package com.minesystem.client.ui;

import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.sighs.apricityui.element.Svg;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.AfterEach;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the task workflow against the shipped page and AUI's own DOM parser. */
class QuestWorkflowDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");

    @AfterEach
    void clearAuiViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
        Size.clearViewportOverride();
    }

    private static String asset(String path) throws Exception {
        return Files.readString(ASSETS.resolve(path), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static Document page() throws Exception {
        Element.register(Svg.TAG_NAME, (document, tag) -> new Svg(document));
        System.setProperty("aui.test.viewport.width", "720");
        System.setProperty("aui.test.viewport.height", "480");
        Document document = new Document("test://quest-workflow", false);
        String html = asset("screens/quests.html");
        String path = "test/quest-workflow.html";
        HTML.putTemple(path, html);
        HTML.DocumentRoot parsed;
        try (var context = Document.withContext(document)) {
            parsed = HTML.create(document, path);
        }
        assertNotNull(parsed, "the shipped task page must parse through ApricityUI");
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(asset("aisys/tokens.css"), cache, "test://tokens.css");
        CSS.readCSS(asset("aisys/ui.css").replace("@import \"tokens.css\";", ""), cache, "test://ui.css");
        CSS.readCSS(asset("aisys/amber.css"), cache, "test://amber.css");
        CSS.readCSS(asset("aisys/opus-tasks.css"), cache, "test://opus-tasks.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        Size.setViewportOverride(720, 480);
        return document;
    }

    @Test
    void serverDoneTasksCollapseAndAbandonedTasksStayOutOfTheBoard(@TempDir Path directory) throws Exception {
        Document document = page();
        QuestStore store = QuestStore.load(directory.toFile());

        Quest active = new Quest("active-q", "Active task", "Current and later", "ai", "");
        Step current = new Step("s1", Step.COLLECT, "minecraft:stone", 4, "Gather stone");
        current.progress = 2;
        Step later = new Step("s2", Step.CUSTOM, "", 1, "Speak to the guide");
        active.steps.add(current);
        active.steps.add(later);
        active.goalSetId = "route-one";
        active.goalId = "goal-one";
        active.rewards.add(new Reward("xp", Reward.XP, "", 2, ""));
        active.rewards.add(new Reward("note", Reward.TEXT, "", 1, "A note"));
        store.put(active);

        Quest done = new Quest("done-q", "Finished task", "", "ai", "");
        Step finished = new Step("s1", Step.CUSTOM, "", 1, "Finished");
        finished.status = Step.DONE;
        finished.completedAt = 1_700_000_000_000L;
        done.steps.add(finished);
        done.doneAt = 1_700_000_000_000L;
        store.put(done);

        Quest abandoned = new Quest("abandoned-q", "Hidden history", "", "ai", "");
        abandoned.abandonedAt = 1_700_000_000_001L;
        abandoned.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Must remain stored"));
        store.put(abandoned);

        var set = new com.minesystem.goals.GoalSet();
        set.id = active.goalSetId;
        var goal = new com.minesystem.goals.BaseGoal();
        goal.id = active.goalId;
        goal.title = "Actual linked goal";
        set.nodes.add(goal);
        assertNull(store.trackedTaskId(), "viewing and opening the task board never auto-selects a task");
        AisysQuestUi.render(document, store, id -> set.id.equals(id) ? set : null);
        Element list = document.getElementById(AisysQuestUi.QUESTS_ID);
        assertNotNull(list);
        assertTrue(list.getTextContent().contains("Active task"));
        assertTrue(list.getTextContent().contains("Finished task"));
        assertFalse(list.getTextContent().contains("Hidden history"), "abandon hides, never deletes, history");
        assertTrue(store.get("abandoned-q") != null, "rendering must not remove the saved quest");

        Element currentRow = byClass(list, "current");
        Element laterRow = byClass(list, "later");
        assertNotNull(currentRow, "first server-pending step is current");
        assertTrue(currentRow.getTextContent().contains("Collect minecraft:stone ×4"),
                "the shipped DOM presents the concrete tracked target despite its generic description");
        assertNotNull(laterRow, "subsequent pending steps remain later");
        Element goalLink = byClass(list, "goal-link");
        assertNotNull(goalLink);
        assertEquals("route-one", goalLink.getAttribute("data-goal-set"));
        assertEquals("goal-one", goalLink.getAttribute("data-goal"));
        assertTrue(goalLink.getTextContent().contains(goal.title));

        Element track = byAttribute(list, "data-track");
        assertNotNull(track);
        assertEquals("active-q", track.getAttribute("data-task-id"));
        assertEquals(Long.toString(store.taskToken(active)), track.getAttribute("data-task-token"));
        assertEquals("active-q", AisysQuestUi.attribute(track, "data-track"));
        Element ask = byAttribute(list, "data-ask");
        Element abandon = byAttribute(list, "data-abandon");
        assertEquals("active-q", ask.getAttribute("data-task-id"));
        assertNotNull(ask.getAttribute("data-task-token"));
        assertEquals("active-q", abandon.getAttribute("data-task-id"));
        assertNotNull(abandon.getAttribute("data-task-token"));
        assertEquals("active-q", goalLink.getAttribute("data-task-id"));
        assertNotNull(goalLink.getAttribute("data-task-token"));
        assertNull(AisysQuestUi.attribute(ask, "data-track"), "asking about a task cannot select it");
        assertNull(AisysQuestUi.attribute(goalLink, "data-track"), "following a goal cannot select its task");
        assertNull(store.trackedTaskId(), "rendering actionable controls remains non-mutating");
        assertEquals("active-q", byAttribute(list, "data-ask").getAttribute("data-ask"));
        assertEquals("active-q", byAttribute(list, "data-abandon").getAttribute("data-abandon"));
        assertTrue(byClass(list, "q-prize").getTextContent().contains("2 XP"));
        assertTrue(list.getTextContent().contains("A note"));

        Element completedWrap = byClass(list, "done-wrap");
        assertNotNull(completedWrap, "server-confirmed completion is archived separately");
        assertFalse(completedWrap.getAttribute("class").contains("open"), "completed archive starts collapsed");
        assertTrue(list.getTextContent().contains("2023-11-14T22:13:20Z"), "doneAt is visible as history evidence");
    }

    @Test
    void everyStepStatesWhatItNeedsIncludingTheLinkedQuestsOwnConditions(@TempDir Path directory) throws Exception {
        Document document = page();
        QuestStore store = QuestStore.load(directory.toFile());
        Quest q = new Quest("ingots-q", "熔炉烧粗矿", "", "ai", "");
        q.goalSetId = "route-ingots";
        q.goalId = "goal-ingots";
        Step copper = new Step("s1", Step.SMELT, "minecraft:copper_ingot", 16,
                "背包粗黄铜矿×24 全丢熔炉烧成 minecraft:copper_ingot（只需 16，多的留着）");
        Step iron = new Step("s2", Step.SMELT, "minecraft:iron_ingot", 16, "minecraft:iron_ingot 全烧成，正好 16 个，别挪用");
        Step book = new Step("s3", Step.FTB_QUEST, "5BA86B01337A91D5", 1,
                "回任务书确认「矿物锭」，领粗铁块×6＋粗铜块×6");
        q.steps.addAll(List.of(copper, iron, book));
        store.put(q);

        var set = new com.minesystem.goals.GoalSet();
        set.id = q.goalSetId;
        set.chapters.add(new com.minesystem.goals.GoalSet.Chapter("ch1", "第一章", 0));
        var goal = new com.minesystem.goals.BaseGoal();
        goal.id = q.goalId;
        goal.title = "矿物锭";
        goal.chapter = "ch1";
        goal.ftbQuestId = "5BA86B01337A91D5";
        goal.completions.add(condition(Step.SMELT, "minecraft:iron_ingot", 16));
        goal.completions.add(condition(Step.SMELT, "minecraft:copper_ingot", 16));
        set.nodes.add(goal);

        AisysQuestUi.render(document, store, id -> set.id.equals(id) ? set : null);
        Element list = document.getElementById(AisysQuestUi.QUESTS_ID);
        String text = list.getTextContent();
        assertEquals(3, countByClass(list, "step-need"), "each pending step says what it needs: " + text);
        assertEquals(1, countByClass(list, "step-ftb-loc"), "FTB confirmation step carries chapter/quest location: " + text);
        assertTrue(text.contains("第一章") && text.contains("矿物锭"), "FTB location names chapter and quest: " + text);
        assertTrue(text.contains("待确认") || text.contains("Confirm"), "FTB confirmation step shows confirm pill: " + text);
        assertTrue(text.contains("Needs: ") || text.contains("需要："), "the requirement line is labelled: " + text);
        assertTrue(text.contains("Quest book requires: ") || text.contains("任务书要求："),
                "an FTB step spells out its quest's conditions: " + text);
        assertTrue(text.contains("minecraft:iron_ingot ×16"), text);
        assertTrue(text.contains("minecraft:copper_ingot ×16"), text);
        assertFalse(text.contains("5BA86B01337A91D5"), "no raw FTB quest id is shown as a requirement: " + text);

        Element current = byClass(list, "current");
        assertNotNull(current, "the first pending step is current");
        assertTrue(current.getTextContent().contains("minecraft:copper_ingot ×16"),
                "the current step names its concrete target: " + current.getTextContent());
    }

    private static com.minesystem.goals.BaseGoal.Completion condition(String type, String target, int amount) {
        com.minesystem.goals.BaseGoal.Completion completion = new com.minesystem.goals.BaseGoal.Completion();
        completion.type = type;
        completion.target = target;
        completion.amount = amount;
        return completion;
    }

    private static int countByClass(Element parent, String expected) {
        if (parent == null) return 0;
        int count = 0;
        String classes = parent.getAttribute("class");
        if (classes != null) for (String part : classes.split("\\s+")) if (expected.equals(part)) count++;
        for (Element child : parent.getChildren()) count += countByClass(child, expected);
        return count;
    }

    @Test
    void stepProgressSitsApartFromTheStepText(@TempDir Path directory) throws Exception {
        Document document = page();
        QuestStore store = QuestStore.load(directory.toFile());
        Quest q = new Quest("gap-q", "Gap task", "", "ai", "");
        Step s = new Step("s1", Step.COLLECT, "minecraft:stone", 16, "Dig");
        q.steps.add(s);
        store.put(q);
        AisysQuestUi.render(document, store, id -> null);
        Element list = document.getElementById(AisysQuestUi.QUESTS_ID);
        Element text = byClass(list, "step-text");
        Element progress = byClass(list, "step-progress");
        assertNotNull(progress);
        document.flushPendingStyleUpdates();
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
        var t = text.getBoundingClientRect();
        var p = progress.getBoundingClientRect();
        assertTrue(p.left >= t.left + t.width + 3,
                "the count must not touch the step text (x16 / 0/16): text " + t.left + "+" + t.width + " progress " + p.left);
    }


    @Test
    void onlyServerDoneAtCanArchiveTasksAndEmptyStepsAreNotImplicitCompletion(@TempDir Path directory) throws Exception {
        Document document = page();
        QuestStore store = QuestStore.load(directory.toFile());

        Quest numericOnly = new Quest("numeric-only", "Progress is not completion", "", "ai", "");
        Step threshold = new Step("s1", Step.COLLECT, "minecraft:stone", 1, "Collect stone");
        threshold.progress = 1;
        numericOnly.steps.add(threshold);
        store.put(numericOnly);

        Quest empty = new Quest("empty", "Empty without server evidence", "", "ai", "");
        store.put(empty);

        Quest serverDoneEmpty = new Quest("server-done-empty", "Server-confirmed empty task", "", "ai", "");
        serverDoneEmpty.doneAt = 1_700_000_000_000L;
        store.put(serverDoneEmpty);

        AisysQuestUi.render(document, store, id -> null);
        Element list = document.getElementById(AisysQuestUi.QUESTS_ID);
        assertTrue(list.getTextContent().contains("Progress is not completion"));
        assertTrue(list.getTextContent().contains("Empty without server evidence"));
        Element completed = byClass(list, "done-wrap");
        assertNotNull(completed);
        assertTrue(completed.getTextContent().contains("Server-confirmed empty task"));
        assertFalse(completed.getTextContent().contains("Progress is not completion"));
    }
    private static Element byClass(Element parent, String expected) {
        if (parent == null) return null;
        String classes = parent.getAttribute("class");
        if (classes != null) for (String part : classes.split("\\s+")) if (expected.equals(part)) return parent;
        for (Element child : parent.getChildren()) {
            Element found = byClass(child, expected);
            if (found != null) return found;
        }
        return null;
    }

    private static Element byAttribute(Element parent, String expected) {
        if (parent == null) return null;
        if (parent.hasAttribute(expected)) return parent;
        for (Element child : parent.getChildren()) {
            Element found = byAttribute(child, expected);
            if (found != null) return found;
        }
        return null;
    }
}
