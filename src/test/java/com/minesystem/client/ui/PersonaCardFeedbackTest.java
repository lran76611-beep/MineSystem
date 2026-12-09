package com.minesystem.client.ui;
import com.sighs.apricityui.layout.LayoutCommit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.minesystem.persona.Persona;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.element.Input;
import com.sighs.apricityui.element.Texture;
import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.style.StyleFrameCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the production persona-card feedback through native events and committed geometry. */
class PersonaCardFeedbackTest {
    private net.minecraft.locale.Language previousLanguage;

    @BeforeEach
    void installNativeFixturesAndEnglish() throws Exception {
        Element.register("input", (document, tag) -> new Input(document));
        Element.register("texture", (document, tag) -> new Texture(document));
        Element.register("canvas", (document, tag) -> new Canvas(document));
        previousLanguage = net.minecraft.locale.Language.getInstance();
        useLanguage("en_us");
    }

    @AfterEach
    void clearViewport() {
        Element.register("canvas", Element::new);
        if (previousLanguage != null) net.minecraft.locale.Language.inject(previousLanguage);
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void hoverAndFocusAreVisibleAndReversibleForSelectedAndUnselectedCards() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 640, 720);
        try {
            Persona first = persona("first", "First", "A first example.");
            Persona second = persona("second", "Second", "A second example.");
            AisysPersonaUi.render(document, List.of(first, second), first.id, "");
            layout(document);
            // The gallery's one-shot list-enter animation also owns the outer card
            // transform. Let it settle before sampling the inner visual world Y.
            advanceMotion(document, 320);
            layout(document);
            Element cards = document.getElementById("cards");
            Element selected = cards.querySelector("[data-id=first]");
            Element candidate = cards.querySelector("[data-id=second]");
            Element placeholder = cards.querySelector(".placeholder");
            assertNotNull(selected);
            assertNotNull(candidate);
            assertNotNull(placeholder);
            Element candidateVisual = motionTarget(candidate);
            Element selectedVisual = motionTarget(selected);
            assertNotNull(candidateVisual, "the candidate exposes a paint target for motion");
            assertNotNull(selectedVisual, "the selected card exposes a paint target for motion");
            assertTrue(selected.getAttribute("class").contains("selected"),
                    "selection state is owned by the outer persona card");
            assertFalse(candidate.getAttribute("class").contains("selected"),
                    "the unselected outer persona card has no selected class");
            double selectedTop = selected.getBoundingClientRect().top;
            double candidateTop = candidate.getBoundingClientRect().top;
            double selectedWidth = selected.getBoundingClientRect().width;
            double candidateWidth = candidate.getBoundingClientRect().width;
            double candidateRestY = worldY(candidateVisual);
            double selectedRestY = worldY(selectedVisual);
            double candidateTargetY = candidateRestY - 3.0 * renderScale(document);
            double selectedTargetY = selectedRestY - 3.0 * renderScale(document);
            assertTrue(Double.isFinite(candidateRestY),
                    "candidate has a committed world transform: " + motionSnapshot(document, candidate, candidateVisual));
            assertTrue(Double.isFinite(selectedRestY),
                    "selected card has a committed world transform: " + motionSnapshot(document, selected, selectedVisual));
            assertEquals(candidateTop, candidate.getBoundingClientRect().top, .01,
                    "hover baseline outer geometry is stable: "
                            + motionSnapshot(document, candidate, candidateVisual));
            String candidateRestShadow = candidateVisual.getComputedStyle().get("box-shadow");
            String candidateRestBorder = candidateVisual.getComputedStyle().get("border-color");
            boolean selectedBefore = "true".equals(selected.getAttribute("aria-pressed"));
            boolean candidateBefore = "true".equals(candidate.getAttribute("aria-pressed"));

            fire(candidate, "mouseenter");
            assertEquals("true", candidate.getAttribute("data-hover"));
            assertEquals("translateY(-3px)", candidateVisual.getInlineStylePropertyValue("transform"),
                    "hover writes a real visual lift instead of opacity-only feedback");
            assertEquals("transparent", candidate.getInlineStylePropertyValue("border-color"),
                    "hover leaves the outer hit box borderless");
            assertEquals("none", candidate.getInlineStylePropertyValue("box-shadow"),
                    "hover leaves the outer hit box shadowless");
            assertEquals("var(--amber)", candidateVisual.getInlineStylePropertyValue("border-color"),
                    "hover paints the visual wrapper border");
            String candidateTargetShadow = candidateVisual.getComputedStyle().get("box-shadow");
            String candidateTargetBorder = candidateVisual.getComputedStyle().get("border-color");
            assertTrue(candidate.getBoundingClientRect().top >= candidateTop - .01
                            && candidate.getBoundingClientRect().top <= candidateTop + .01,
                    "the outer card hit box stays fixed during hover: "
                            + motionSnapshot(document, candidate, candidateVisual));
            assertEquals(candidateWidth, candidate.getBoundingClientRect().width, .01,
                    "hover leaves the outer card width fixed: "
                            + motionSnapshot(document, candidate, candidateVisual));
            MotionProbe candidateMid = new MotionProbe(candidateVisual);
            advanceMotion(document, 28, candidateMid);
            String midFrame = motionSnapshot(document, candidate, candidateVisual);
            assertTrue(candidateMid.isLiftedFrom(candidateRestY, candidateTargetY),
                    "a committed intermediate frame moves the visual world matrix: restY="
                            + candidateRestY
                            + " restShadow=" + candidateRestShadow + " targetShadow=" + candidateTargetShadow
                            + " restBorder=" + candidateRestBorder + " targetBorder=" + candidateTargetBorder
                            + " frame=" + candidateMid + " snapshot=" + midFrame);
            auditMotion("candidate-hover-mid", candidateMid, candidateRestY, candidateTargetY,
                    renderScale(document));
            fire(candidate, "mousedown");
            assertEquals("true", candidate.getAttribute("data-down"));
            fire(candidate, "mouseup");
            assertEquals("false", candidate.getAttribute("data-down"),
                    "press feedback does not leave the card latched");
            advanceMotion(document, 220);
            layout(document);
            double candidateHoverY = worldY(candidateVisual);
            assertLift(document, candidateRestY, candidateHoverY,
                    "hover reaches the requested approximately 3 CSS px lift");
            fire(candidate, "mouseleave");
            assertEquals("false", candidate.getAttribute("data-hover"));
            assertEquals("translateY(0px)", candidateVisual.getInlineStylePropertyValue("transform"));

            MotionProbe candidateReverse = new MotionProbe(candidateVisual);
            advanceMotion(document, 28, candidateReverse);
            assertTrue(candidateReverse.isBetween(candidateHoverY, candidateRestY),
                    "quick reverse still exposes an intermediate world-matrix Y before rest: "
                            + candidateReverse + " snapshot="
                            + motionSnapshot(document, candidate, candidateVisual));
            auditMotion("candidate-endpoint-return-mid", candidateReverse, candidateHoverY,
                    candidateRestY, renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            double candidateRestAfterLeaveY = worldY(candidateVisual);
            assertEquals(candidateRestY, candidateRestAfterLeaveY, .5,
                    "leaving hover returns the visual world matrix to its original Y");
            assertEquals(candidateTop, candidate.getBoundingClientRect().top, .01,
                    "leaving hover returns the card to its original geometry");
            assertEquals(candidateWidth, candidate.getBoundingClientRect().width, .01,
                    "leaving hover returns the card to its original width");

            String selectedRestShadow = selectedVisual.getComputedStyle().get("box-shadow");
            String selectedRestBorder = selectedVisual.getComputedStyle().get("border-color");
            fire(selected, "focus");
            assertEquals("true", selected.getAttribute("data-focus"));
            String selectedTargetShadow = selectedVisual.getComputedStyle().get("box-shadow");
            String selectedTargetBorder = selectedVisual.getComputedStyle().get("border-color");
            assertEquals("translateY(-3px)", selectedVisual.getInlineStylePropertyValue("transform"),
                    "focus also lifts a selected card");
            assertEquals("transparent", selected.getInlineStylePropertyValue("border-color"),
                    "focus leaves the selected outer hit box borderless");
            assertEquals("none", selected.getInlineStylePropertyValue("box-shadow"),
                    "focus leaves the selected outer hit box shadowless");
            assertEquals("var(--amber)", selectedVisual.getInlineStylePropertyValue("border-color"),
                    "focus paints the selected visual wrapper border");
            MotionProbe selectedMid = new MotionProbe(selectedVisual);
            advanceMotion(document, 28, selectedMid);
            assertTrue(selectedMid.isLiftedFrom(selectedRestY, selectedTargetY),
                    "focus exposes an intermediate world-matrix lift on the selected card: restY=" + selectedRestY
                            + " restShadow=" + selectedRestShadow + " targetShadow=" + selectedTargetShadow
                            + " restBorder=" + selectedRestBorder
                            + " targetBorder=" + selectedTargetBorder + " frame=" + selectedMid
                            + " snapshot=" + motionSnapshot(document, selected, selectedVisual));
            auditMotion("selected-focus-mid", selectedMid, selectedRestY, selectedTargetY,
                    renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            assertLift(document, selectedRestY, worldY(selectedVisual),
                    "focus reaches the same lift on the selected card");
            assertEquals(selectedBefore, "true".equals(selected.getAttribute("aria-pressed")));
            fire(selected, "blur");
            assertEquals("false", selected.getAttribute("data-focus"));
            advanceMotion(document, 220);
            layout(document);
            assertEquals(selectedRestY, worldY(selectedVisual), .5,
                    "leaving focus restores the selected visual world matrix");
            assertEquals(selectedTop, selected.getBoundingClientRect().top, .01,
                    "leaving focus returns the selected card to its original geometry");
            assertEquals(selectedWidth, selected.getBoundingClientRect().width, .01,
                    "leaving focus returns the selected card to its original width");
            assertEquals(selectedBefore, "true".equals(selected.getAttribute("aria-pressed")));
            assertEquals(candidateBefore, "true".equals(candidate.getAttribute("aria-pressed")));
            assertTrue(selected.getAttribute("class").contains("selected"),
                    "selected class remains on the outer card after focus feedback");
            assertEquals("", placeholder.getInlineStylePropertyValue("transform"),
                    "the inert placeholder has no interaction transform");
            assertNull(placeholder.querySelector(".persona-card-visual"),
                    "the inert placeholder has no persona visual wrapper");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void rapidReverseAndCombinedFocusKeepCommittedLiftContinuous() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 640, 720);
        try {
            Persona first = persona("first", "First", "A first example.");
            AisysPersonaUi.render(document, List.of(first), first.id, "");
            layout(document);
            advanceMotion(document, 320);
            layout(document);

            Element card = document.getElementById("cards").querySelector("[data-id=first]");
            assertNotNull(card);
            Element visual = motionTarget(card);
            assertNotNull(visual);
            double restY = worldY(visual);
            double targetY = restY - 3.0 * renderScale(document);

            // Enter, sample an actual mid-flight frame, then reverse immediately.
            fire(card, "mouseenter");
            MotionProbe quickHover = new MotionProbe(visual);
            advanceMotion(document, 28, quickHover);
            assertTrue(quickHover.isLiftedFrom(restY, targetY),
                    "hover has a strict intermediate frame before rapid reverse: " + quickHover);
            auditMotion("rapid-hover-mid", quickHover, restY, targetY, renderScale(document));
            double beforeReverseY = worldY(visual);
            fire(card, "mouseleave");
            MotionProbe reverseCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforeReverseY, reverseCommit.worldY, .25,
                    "mouseleave keeps the last committed world position after the renderer tick");
            auditMotion("rapid-leave-commit0", reverseCommit, quickHover.worldY, restY,
                    renderScale(document));
            MotionProbe quickLeave = new MotionProbe(visual);
            advanceMotion(document, 28, quickLeave);
            assertTrue(quickLeave.isBetween(quickHover.worldY, restY),
                    "rapid reverse remains between its sampled mid-flight Y and rest: "
                            + quickLeave);
            auditMotion("rapid-leave-mid", quickLeave, quickHover.worldY, restY,
                    renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            assertEquals(restY, worldY(visual), .5,
                    "rapid reverse eventually returns the visual to rest");

            // A press paints while the pointer is still over the card. That
            // paint touches the visual and can invalidate its committed matrix;
            // leaving in the same renderer tick must still start from the
            // sampled mid-flight lift rather than falling back to rest.
            fire(card, "mouseenter");
            MotionProbe sameTickHover = new MotionProbe(visual);
            advanceMotion(document, 28, sameTickHover);
            assertTrue(sameTickHover.isLiftedFrom(restY, targetY),
                    "same-tick sequence starts from a strict hover intermediate frame: "
                            + sameTickHover);
            auditMotion("same-tick-hover-mid", sameTickHover, restY, targetY,
                    renderScale(document));
            double beforePressLeaveY = worldY(visual);
            fire(card, "mousedown");
            assertEquals("true", card.getAttribute("data-down"));
            fire(card, "mouseleave");
            assertEquals("false", card.getAttribute("data-hover"));
            assertEquals("false", card.getAttribute("data-down"));
            MotionProbe sameTickLeaveCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforePressLeaveY, sameTickLeaveCommit.worldY, .25,
                    "mousedown then mouseleave retains the current lift after the renderer tick");
            auditMotion("same-tick-leave-commit0", sameTickLeaveCommit,
                    sameTickHover.worldY, restY, renderScale(document));
            MotionProbe sameTickLeave = new MotionProbe(visual);
            advanceMotion(document, 28, sameTickLeave);
            assertTrue(sameTickLeave.isBetween(sameTickHover.worldY, restY),
                    "same-tick leave reverses from the sampled lift without a jump to rest: "
                            + sameTickLeave);
            auditMotion("same-tick-leave-mid", sameTickLeave,
                    sameTickHover.worldY, restY, renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            assertEquals(restY, worldY(visual), .5,
                    "same-tick press and leave eventually return the visual to rest");

            // Focus joins an in-flight hover. Repeating the same target must
            // preserve the committed position and continue upward; leaving the
            // pointer must keep the lift while focus remains active.
            fire(card, "mouseenter");
            MotionProbe combinedHover = new MotionProbe(visual);
            advanceMotion(document, 28, combinedHover);
            assertTrue(combinedHover.isLiftedFrom(restY, targetY),
                    "combined state starts from a real hover intermediate frame: " + combinedHover);
            auditMotion("combined-hover-mid", combinedHover, restY, targetY,
                    renderScale(document));

            double beforeFocusY = worldY(visual);
            fire(card, "focus");
            assertEquals("true", card.getAttribute("data-focus"));
            MotionProbe focusCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforeFocusY, focusCommit.worldY, .25,
                    "focus joining hover keeps the last committed world position after the renderer tick");
            auditMotion("combined-focus-commit0", focusCommit, combinedHover.worldY, targetY,
                    renderScale(document));
            MotionProbe combinedFocus = new MotionProbe(visual);
            advanceMotion(document, 28, combinedFocus);
            assertTrue(combinedFocus.isBetween(combinedHover.worldY, targetY),
                    "focus joining hover continues toward the same target: " + combinedFocus);
            auditMotion("combined-focus-mid", combinedFocus, combinedHover.worldY, targetY,
                    renderScale(document));

            double beforeRepeatFocusY = worldY(visual);
            fire(card, "focus");
            MotionProbe repeatFocusCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforeRepeatFocusY, repeatFocusCommit.worldY, .25,
                    "repeated focus at the same target keeps the last committed position after the renderer tick");
            auditMotion("combined-repeat-focus-commit0", repeatFocusCommit, combinedFocus.worldY, targetY,
                    renderScale(document));
            MotionProbe repeatedFocus = new MotionProbe(visual);
            advanceMotion(document, 28, repeatedFocus);
            assertTrue(repeatedFocus.isLiftedFrom(restY, targetY),
                    "repeated focus keeps a strict intermediate lift: " + repeatedFocus);
            assertTrue(repeatedFocus.worldY < combinedFocus.worldY + .1,
                    "repeated focus continues upward instead of restarting at rest: hover="
                            + combinedFocus + " repeated=" + repeatedFocus);
            auditMotion("combined-repeat-focus-mid", repeatedFocus, restY, targetY,
                    renderScale(document));

            double beforePointerLeaveY = worldY(visual);
            fire(card, "mouseleave");
            assertEquals("false", card.getAttribute("data-hover"));
            assertEquals("true", card.getAttribute("data-focus"));
            MotionProbe pointerLeaveCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforePointerLeaveY, pointerLeaveCommit.worldY, .25,
                    "mouseleave while focused keeps the last committed position after the renderer tick");
            auditMotion("combined-pointer-leave-commit0", pointerLeaveCommit, restY, targetY,
                    renderScale(document));
            MotionProbe pointerLeave = new MotionProbe(visual);
            advanceMotion(document, 28, pointerLeave);
            assertTrue(pointerLeave.isLiftedFrom(restY, targetY),
                    "focus keeps the visual lifted after pointer leave: " + pointerLeave);
            auditMotion("combined-pointer-leave-mid", pointerLeave, restY, targetY,
                    renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            assertLift(document, restY, worldY(visual),
                    "focus keeps the selected visual at the lift after pointer leave");

            double beforeBlurY = worldY(visual);
            fire(card, "blur");
            assertEquals("false", card.getAttribute("data-focus"));
            MotionProbe blurCommit = commitMotionAtRendererTick(document, visual);
            assertEquals(beforeBlurY, blurCommit.worldY, .25,
                    "blur keeps the last committed world position after the renderer tick");
            auditMotion("combined-blur-commit0", blurCommit, targetY, restY,
                    renderScale(document));
            MotionProbe blur = new MotionProbe(visual);
            advanceMotion(document, 28, blur);
            assertTrue(blur.isBetween(targetY, restY),
                    "blur exposes a strict intermediate return from the focused lift: " + blur);
            auditMotion("combined-blur-mid", blur, targetY, restY, renderScale(document));
            advanceMotion(document, 220);
            layout(document);
            assertEquals(restY, worldY(visual), .5,
                    "blur eventually restores the visual world matrix to rest");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void selectionRefreshKeepsCardNodesAndDoubleClickSemantics() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 640, 720);
        try {
            Persona first = persona("first", "First", "A first example.");
            Persona second = persona("second", "Second", "A second example.");
            AisysPersonaUi.render(document, List.of(first, second), first.id, "");
            layout(document);
            Element cards = document.getElementById("cards");
            Element firstCard = cards.querySelector("[data-id=first]");
            Element secondCard = cards.querySelector("[data-id=second]");
            assertNotNull(firstCard.querySelector(".persona-card-visual"),
                    "the first production card has the required visual wrapper");
            assertNotNull(secondCard.querySelector(".persona-card-visual"),
                    "the second production card has the required visual wrapper");
            int[] doubleClicks = {0};
            secondCard.addEventListener("dblclick", event -> doubleClicks[0]++);

            AisysPersonaUi.select(document, List.of(first, second), second.id);

            assertSame(firstCard, cards.querySelector("[data-id=first]"),
                    "selection refresh does not rebuild the first card");
            assertSame(secondCard, cards.querySelector("[data-id=second]"),
                    "selection refresh does not rebuild the second card");
            assertFalse(firstCard.getAttribute("class").contains("selected"),
                    "selection refresh removes selected from the old outer card");
            assertTrue(secondCard.getAttribute("class").contains("selected"),
                    "selection refresh puts selected on the new outer card");
            fire(secondCard, "dblclick");
            assertEquals(1, doubleClicks[0], "feedback listeners preserve double-click delivery");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void feedbackListenersAreSafeAfterDocumentDisposal() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 640, 720);
        AisysPersonaUi.render(document, List.of(persona("first", "First", "A first example.")), "first", "");
        Element card = document.getElementById("cards").querySelector(".persona-card");
        document.disposeLifecycle();
        assertDoesNotThrow(() -> {
            fire(card, "mouseenter");
            fire(card, "focus");
            fire(card, "mouseleave");
            fire(card, "blur");
        });
    }

    private static boolean advanceMotion(Document document, long waitMillis) throws InterruptedException {
        return advanceMotion(document, waitMillis, null);
    }

    private static boolean advanceMotion(Document document, long waitMillis, MotionProbe probe)
            throws InterruptedException {
        document.flushPendingStyleUpdates();
        // Establish the transition's start frame before waiting. AUI records
        // transition start time during stepMotionRender; sleeping first would
        // only capture its initial endpoint and could make a false pass look
        // like an intermediate frame.
        stepMotionFrame(document, null);
        Thread.sleep(waitMillis);
        return stepMotionFrame(document, probe);
    }

    private static MotionProbe commitMotionAtRendererTick(Document document, Element visual) {
        document.flushPendingStyleUpdates();
        MotionProbe probe = new MotionProbe(visual);
        stepMotionFrame(document, probe);
        assertTrue(probe.changed && Double.isFinite(probe.worldY),
                "renderer tick commits a finite motion world matrix: " + probe);
        return probe;
    }

    private static boolean stepMotionFrame(Document document, MotionProbe probe) {
        boolean[] changed = {false};
        Document.runWithContext(document, () -> {
            // Keep the same per-render caches as Base.drawDocumentInContext. In
            // particular, TransformFrameCache prevents geometry queries after
            // a transform step from falling back to the previous committed
            // world matrix.
            com.sighs.apricityui.render.RectFrameCache.begin();
            com.sighs.apricityui.render.TransformFrameCache.begin();
            com.sighs.apricityui.layout.LayoutMeasureCache.begin();
            StyleFrameCache.begin();
            try {
                // Mirror Base.drawDocumentInContext: pending inline styles and dirty render
                // state are committed before the motion/scroll steps, then their roots are
                // committed in the same branch as the real renderer.
                boolean styleChanged = document.commitPendingStyleRecalcForRender();
                boolean committedStyle = styleChanged && document.commitRenderStateForMotion();
                if (!styleChanged && document.hasPendingRenderState()) document.commitRenderState();
                changed[0] = document.stepMotionRender();
                boolean scrollChanged = document.stepScrollRender();
                if (committedStyle) {
                    var styleRoots = document.drainMotionGeometryRoots();
                    var layoutRoots = document.drainMotionLayoutRoots();
                    var geometryRoots = document.drainMotionGeometryRoots();
                    if (styleRoots == null || !layoutRoots.isEmpty()
                            || (changed[0] && geometryRoots.isEmpty())) {
                        com.minesystem.client.ui.AuiDom.commitLayout(document);
                    } else {
                        if (!geometryRoots.isEmpty()) styleRoots.addAll(geometryRoots);
                        if (scrollChanged)
                            LayoutCommit.commitScrollTranslation(document, document.getScrollShifts());
                        LayoutCommit.commitTransforms(document, styleRoots);
                    }
                    document.discardScrollShifts();
                    document.commitMotionHitTest();
                } else if (scrollChanged) {
                    var layoutRoots = document.drainMotionLayoutRoots();
                    var geometryRoots = document.drainMotionGeometryRoots();
                    if (!layoutRoots.isEmpty()
                            || (changed[0] && geometryRoots.isEmpty())) {
                        com.minesystem.client.ui.AuiDom.commitLayout(document);
                        document.discardScrollShifts();
                    } else {
                        LayoutCommit.commitScrollTranslation(document, document.getScrollShifts());
                        if (!geometryRoots.isEmpty())
                            LayoutCommit.commitTransforms(document, geometryRoots);
                        document.discardScrollShifts();
                    }
                    document.commitMotionHitTest();
                } else if (changed[0]) {
                    var layoutRoots = document.drainMotionLayoutRoots();
                    var geometryRoots = document.drainMotionGeometryRoots();
                    if (!layoutRoots.isEmpty()) com.minesystem.client.ui.AuiDom.commitLayout(document);
                    else if (!geometryRoots.isEmpty())
                        LayoutCommit.commitTransforms(document, geometryRoots);
                    else com.minesystem.client.ui.AuiDom.commitLayout(document);
                    document.commitMotionHitTest();
                }
                if (probe != null) probe.capture(changed[0]);
            } finally {
                StyleFrameCache.end();
                com.sighs.apricityui.layout.LayoutMeasureCache.end();
                com.sighs.apricityui.render.TransformFrameCache.end();
                com.sighs.apricityui.render.RectFrameCache.end();
            }
        });
        return changed[0];
    }

    private static final class MotionProbe {
        private final Element element;
        private double worldY = Double.NaN;
        private boolean changed;

        private MotionProbe(Element element) {
            this.element = element;
        }

        private void capture(boolean changed) {
            this.changed = changed;
            worldY = worldY(element);
        }

        private boolean isLiftedFrom(double restY, double targetY) {
            return changed && Double.isFinite(worldY)
                    && worldY < restY - .1
                    && worldY > targetY + .1;
        }

        private boolean isBetween(double first, double second) {
            if (!changed || !Double.isFinite(worldY)) return false;
            return worldY > Math.min(first, second) + .1
                    && worldY < Math.max(first, second) - .1;
        }

        @Override
        public String toString() {
            return "MotionProbe{changed=" + changed + ", worldY=" + worldY + "}";
        }
    }

    private static Element motionTarget(Element card) {
        return card.querySelector(".persona-card-visual");
    }

    private static double worldY(Element element) {
        var world = AuiDom.committedWorldTransform(element);
        return world == null ? Double.NaN : world.m31();
    }

    private static void assertLift(Document document, double restY, double liftedY, String message) {
        assertTrue(Double.isFinite(restY) && Double.isFinite(liftedY),
                message + ": both world-matrix Y values are finite (rest=" + restY
                        + ", lifted=" + liftedY + ")");
        double expectedWorldDisplacement = 3.0 * renderScale(document);
        // Headless fixtures use renderScale=1 while the in-game GUI commonly
        // commits the same CSS transform at renderScale=2. Assert the physical
        // displacement from the active document instead of hardcoding either.
        assertEquals(expectedWorldDisplacement, restY - liftedY,
                Math.max(.75, expectedWorldDisplacement * .25), message + " (rest=" + restY
                + ", lifted=" + liftedY + ")");
    }

    private static double renderScale(Document document) {
        var viewport = document == null ? null : document.getViewport();
        double scale = viewport == null ? 1.0 : viewport.renderScale();
        return Double.isFinite(scale) && scale > 0.0 ? scale : 1.0;
    }

    private static void auditMotion(String label, MotionProbe probe, double restY, double targetY,
                                    double renderScale) {
        System.out.println("PersonaCardFeedbackTest.motion label=" + label
                + " restY=" + restY
                + " targetY=" + targetY
                + " worldY=" + probe.worldY
                + " renderScale=" + renderScale
                + " changed=" + probe.changed);
    }

    private static String motionSnapshot(Document document, Element card, Element visual) {
        Element parent = visual.parentElement;
        var renderer = visual.getRenderer();
        var cardRenderer = card.getRenderer();
        var layout = visual.getLayout();
        var committed = layout == null ? null : layout.getCommittedRect();
        var committedWorld = layout == null ? null : layout.getCommittedWorldTransform();
        var renderPosition = layout == null ? null : layout.position.get();
        var renderBox = layout == null ? null : layout.box.get();
        var renderStyle = renderer == null ? null : renderer.computedStyle.get();
        return "outer=" + rect(card.getBoundingClientRect())
                + " parent=" + (parent == null ? "<null>" : rect(parent.getBoundingClientRect()))
                + " visual=" + rect(visual.getBoundingClientRect())
                + " committed=" + committedRect(committed)
                + " committedWorld=" + String.valueOf(committedWorld)
                + " renderPosition=" + String.valueOf(renderPosition)
                + " renderBox=" + (renderBox == null ? "<null>" : renderBox)
                + " inlineTransform=" + visual.getInlineStylePropertyValue("transform")
                + " computedTransform=" + styleValue(visual.getComputedStyle(), "transform")
                + " rawTransform=" + styleValue(visual.getRawComputedStyle(), "transform")
                + " renderTransform=" + (renderer == null ? "<null>" : renderer.transform.get())
                + " renderStyleTransform=" + styleValue(renderStyle, "transform")
                + " transition=" + styleValue(visual.getComputedStyle(), "transition")
                + " animation=" + styleValue(visual.getComputedStyle(), "animation")
                + " animationName=" + styleValue(visual.getComputedStyle(), "animation-name")
                + " animationPlayState=" + styleValue(visual.getComputedStyle(), "animation-play-state")
                + " visualBoxShadow=" + styleValue(visual.getComputedStyle(), "box-shadow")
                + " visualBorderColor=" + styleValue(visual.getComputedStyle(), "border-color")
                + " outerBoxShadow=" + styleValue(card.getComputedStyle(), "box-shadow")
                + " outerRenderBoxShadow=" + (cardRenderer == null ? "<null>"
                        : styleValue(cardRenderer.computedStyle.get(), "box-shadow"))
                + " outerBorderColor=" + styleValue(card.getComputedStyle(), "border-color")
                + " outerRenderBorderColor=" + (cardRenderer == null ? "<null>"
                        : styleValue(cardRenderer.computedStyle.get(), "border-color"))
                + " hover=" + card.getAttribute("data-hover")
                + " focus=" + card.getAttribute("data-focus")
                + " selected=" + card.getAttribute("aria-pressed")
                + " visualVersion=" + document.getVisualVersion()
                + " pendingRender=" + document.hasPendingRenderState()
                + " pendingVisual=" + document.hasPendingVisualWork()
                + " dirtyMask=" + document.getGlobalDirtyMask()
                + " dirty=" + dirtySummary(document);
    }

    private static String styleValue(com.sighs.apricityui.style.Style style, String property) {
        return style == null ? "<null>" : String.valueOf(style.get(property));
    }

    private static String rect(Element.DOMRect rect) {
        return rect == null ? "<null>"
                : "[left=" + rect.left + ",top=" + rect.top + ",right=" + rect.right
                        + ",bottom=" + rect.bottom + ",width=" + rect.width + ",height=" + rect.height + "]";
    }

    private static String committedRect(com.sighs.apricityui.render.Rect rect) {
        if (rect == null) return "<null>";
        return "[position=" + String.valueOf(rect.position) + ",box=" + String.valueOf(rect.box) + "]";
    }

    private static String dirtySummary(Document document) {
        StringBuilder summary = new StringBuilder("[");
        int count = 0;
        for (Element dirty : document.getDirtyElements()) {
            if (count++ > 0) summary.append(", ");
            if (count > 12) {
                summary.append("...");
                break;
            }
            summary.append(dirty.getAttribute("id"))
                    .append("/").append(dirty.getAttribute("class"))
                    .append(":").append(dirtyFlags(dirty));
        }
        return summary.append("]").toString();
    }

    private static String dirtyFlags(Element element) {
        StringBuilder flags = new StringBuilder();
        appendFlag(flags, element, 1, "repaint");
        appendFlag(flags, element, 2, "reorder");
        appendFlag(flags, element, 4, "relayout");
        appendFlag(flags, element, 8, "hittest");
        appendFlag(flags, element, 16, "commit-layout");
        return flags.length() == 0 ? "clean" : flags.toString();
    }

    private static void appendFlag(StringBuilder flags, Element element, int mask, String name) {
        if (element.hasDirtyFlag(mask)) {
            if (flags.length() > 0) flags.append("|");
            flags.append(name);
        }
    }

    private static void useLanguage(String locale) throws Exception {
        JsonObject translations;
        try (var input = PersonaCardFeedbackTest.class.getResourceAsStream(
                "/assets/minesystem/lang/" + locale + ".json")) {
            assertNotNull(input, locale);
            translations = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                    net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(),
                        net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static void fire(Element element, String type) {
        element.dispatchEvent(new Event(element, type, false));
    }

    private static Persona persona(String id, String name, String example) {
        Persona persona = new Persona();
        persona.id = id;
        persona.codename = name;
        persona.name = name;
        persona.realName = "Private name";
        persona.speechExamples = new String[]{example};
        return persona;
    }
}
