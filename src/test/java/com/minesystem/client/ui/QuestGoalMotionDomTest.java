package com.minesystem.client.ui;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.Step;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies Day/Night zero-FBO styling, scaleX progress, DOM reuse, and route sheet motion for Views 1 & 2. */
class QuestGoalMotionDomTest {
    @TempDir Path tempDir;

    @AfterEach
    void cleanup() {
        AisysGoalsUi.selectChapter(null);
        AisysGoalsUi.focusNode(null);
        AisysGoalsUi.resetDefaultTab();
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static void assertOpaque(Element element, String label) {
        String opacity = element.getComputedStyle().get("opacity");
        if (opacity != null && !opacity.isBlank()) {
            double value = Double.parseDouble(opacity);
            assertTrue(value <= 0.0001 || value >= 0.9999,
                    label + " must avoid 0 < opacity < 1 FBO trap, got " + opacity);
        }
    }

    @Test
    void questsRenderOpaqueInDayAndNightAndReuseTaskCardDomShells() throws Exception {
        for (boolean night : new boolean[]{false, true}) {
            QuestStore store = QuestStore.load(tempDir.resolve("quests-" + night).toFile());
            Quest first = new Quest("q-1", "First Task", "Desc", "ai", "");
            Step s1 = new Step("s1", Step.COLLECT, "minecraft:stone", 4, "Stone");
            Step s2 = new Step("s2", Step.CUSTOM, "", 1, "Next");
            first.steps.addAll(List.of(s1, s2));
            store.put(first);

            Quest second = new Quest("q-2", "Second Task", "", "ai", "");
            second.steps.add(new Step("s1", Step.CUSTOM, "", 1, "Only"));
            store.put(second);

            Document document = ScreenThemeDomTest.parsedPage("quests", 720, 480);
            AisysPageTheme.apply(document, night);
            try (var ignored = Document.withContext(document)) {
                AisysQuestUi.render(document, store, id -> null);
                document.flushPendingStyleUpdates();

                Element list = document.getElementById(AisysQuestUi.QUESTS_ID);
                assertNotNull(list);
                assertTrue(list.getAttribute("class").contains("aisys-stagger"),
                        "initial render applies stagger class");

                List<Element> cards = list.querySelectorAll(".task-card");
                assertEquals(2, cards.size());
                assertEquals("0ms", cards.get(0).getInlineStylePropertyValue("animation-delay"));
                assertEquals("35ms", cards.get(1).getInlineStylePropertyValue("animation-delay"));

                Element firstCard = cards.get(0);
                Element fillBefore = firstCard.querySelector(".task-progress-fill");
                assertNotNull(fillBefore);
                assertEquals("scaleX(0.0000)", fillBefore.getInlineStylePropertyValue("transform"));
                assertOpaque(firstCard, "active task-card (" + (night ? "night" : "day") + ")");

                Element laterStep = firstCard.querySelector(".step.later");
                assertNotNull(laterStep);
                assertOpaque(laterStep, "step.later");

                Element currentDot = firstCard.querySelector(".step.current .step-dot");
                assertNotNull(currentDot, "current step uses real DOM dot instead of ::before");

                // Update step progress and re-render with the same quest IDs: DOM shells must be reused.
                s1.status = Step.DONE;
                store.put(first);
                AisysQuestUi.render(document, store, id -> null);
                document.flushPendingStyleUpdates();

                assertFalse(list.getAttribute("class").contains("aisys-stagger"),
                        "in-place update removes stagger so cards do not replay entrance");
                List<Element> cardsAfter = list.querySelectorAll(".task-card");
                assertEquals(2, cardsAfter.size());
                Element firstCardAfter = cardsAfter.stream()
                        .filter(c -> "q-1".equals(c.getAttribute("data-task-id")))
                        .findFirst().orElse(null);
                assertSame(firstCard, firstCardAfter, "task-card DOM shell is reused on same IDs");
                Element fillAfter = firstCardAfter.querySelector(".task-progress-fill");
                assertSame(fillBefore, fillAfter, "progress fill node is reused for smooth scaleX glide");
                assertEquals("scaleX(0.5000)", fillAfter.getInlineStylePropertyValue("transform"));
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void goalsClearOpacityTrapsReuseNodesAndTogglePackRoutePanel() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "motion-set";
        set.title = "Motion Set";
        set.chapters.add(new GoalSet.Chapter("ch1", "Chapter 1", 0));

        BaseGoal doneGoal = new BaseGoal();
        doneGoal.id = "g-done";
        doneGoal.chapter = "ch1";
        doneGoal.title = "Done Goal";

        BaseGoal openGoal = new BaseGoal();
        openGoal.id = "g-open";
        openGoal.chapter = "ch1";
        openGoal.title = "Open Goal";

        BaseGoal lockedGoal = new BaseGoal();
        lockedGoal.id = "g-locked";
        lockedGoal.chapter = "ch1";
        lockedGoal.title = "Locked Goal";
        lockedGoal.requires = List.of("g-open");

        set.nodes.addAll(List.of(doneGoal, openGoal, lockedGoal));
        GoalProgress progress = new GoalProgress(set.id);
        progress.complete("g-done");

        for (boolean night : new boolean[]{false, true}) {
            Document document = ScreenThemeDomTest.parsedPage("goals", 720, 540);
            AisysPageTheme.apply(document, night);
            try (var ignored = Document.withContext(document)) {
                AisysGoalsUi.selectSet(set);
                AisysGoalsUi.selectChapter("ch1");
                AisysGoalsUi.renderDetail(document, set, progress);
                document.flushPendingStyleUpdates();

                Element detail = document.getElementById(AisysGoalsUi.DETAIL_ID);
                assertNotNull(detail);
                List<Element> nodes = detail.querySelectorAll(".node");
                assertEquals(2, nodes.size()); // g-open + g-locked in INCOMPLETE tab
                for (Element node : nodes) {
                    assertOpaque(node, "goal node (" + (night ? "night" : "day") + ")");
                }

                // Focus an already-rendered node: DOM shells should be reused in place.
                Element openNodeBefore = nodes.get(0);
                AisysGoalsUi.focusNode("g-open");
                AisysGoalsUi.renderDetail(document, set, progress);
                document.flushPendingStyleUpdates();
                List<Element> nodesAfter = detail.querySelectorAll(".node");
                assertSame(openNodeBefore, nodesAfter.get(0), "node shell is reused when focus changes");
                assertTrue(nodesAfter.get(0).getAttribute("class").contains("focused"));

                // Switching tabs inserts a new node list with aisys-stagger.
                AisysGoalsUi.focusNode(null);
                AisysGoalsUi.selectTab(com.minesystem.goals.GoalPresentation.Tab.COMPLETED);
                AisysGoalsUi.renderDetail(document, set, progress);
                document.flushPendingStyleUpdates();
                assertTrue(detail.getAttribute("class").contains("aisys-stagger"));
                assertEquals(1, detail.querySelectorAll(".node").size());

                // Route sheet open/close
                AisysGoalsUi.showPackRoute(document, true);
                document.flushPendingStyleUpdates();
                Element panel = document.getElementById("packRoutePanel");
                assertNotNull(panel);
                assertTrue(panel.getAttribute("class").contains("open"));
                assertEquals("flex", panel.getInlineStylePropertyValue("display"));

                AisysGoalsUi.showPackRoute(document, false);
                document.flushPendingStyleUpdates();
                assertFalse(panel.getAttribute("class").contains("open"));
                assertEquals("none", panel.getInlineStylePropertyValue("display"));
            } finally {
                document.disposeLifecycle();
            }
        }
    }
}
