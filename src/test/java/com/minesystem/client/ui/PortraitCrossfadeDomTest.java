package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.render.RenderNode;
import com.sighs.apricityui.style.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies real ApricityUI cross-fade rendering for portrait expression switches and
 * automatic return-to-idle transitions: live opacity interpolation, paint-list
 * {@code FilterPushNode}/{@code FilterPopNode} attachment via {@code REORDER}, opaque
 * backdrop holding, zero offscreen FBO overhead at rest, mid-fade reversal safety, and
 * reduced-motion instant swapping.
 */
class PortraitCrossfadeDomTest {

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @SuppressWarnings("unchecked")
    private static <T> T stageField(String name) throws Exception {
        var field = AisysPortraitStage.class.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(null);
    }

    private static PortraitTexture clipShell(long durationMs, boolean loop) throws Exception {
        var unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        var player = (PortraitTexture) ((sun.misc.Unsafe) unsafeField.get(null))
                .allocateInstance(PortraitTexture.class);
        setClipField(player, "running", false); // keep pump() a safe no-op without GL/worker threads
        setClipField(player, "steps", 48);
        setClipField(player, "durationMs", durationMs);
        setClipField(player, "loop", loop);
        setClipField(player, "requestedIndex", -1);
        setClipField(player, "decodedIndex", -1);
        setClipField(player, "cursor", -1);
        return player;
    }

    private static void setClipField(PortraitTexture player, String name, Object value) throws Exception {
        var field = PortraitTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(player, value);
    }

    private static void commitFrame(Document doc) {
        try (var ignored = Document.withContext(doc)) {
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);
        }
    }

    private static boolean hasFilterPush(Document doc, Element target) {
        List<? extends RenderNode> list = doc.getPaintList();
        if (list == null) return false;
        for (RenderNode node : list) {
            if (node instanceof RenderNode.FilterPushNode push && push.target() == target) return true;
        }
        return false;
    }

    private static int filterPushIndex(Document doc, Element target) {
        List<? extends RenderNode> list = doc.getPaintList();
        if (list == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) instanceof RenderNode.FilterPushNode push && push.target() == target) return i;
        }
        return -1;
    }

    private static int contentNodeIndex(Document doc, Element target) {
        List<? extends RenderNode> list = doc.getPaintList();
        if (list == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (RenderNode.getRenderNodeTarget(list.get(i)) == target) return i;
        }
        return -1;
    }

    private static Document setupStage(String... expressions) throws Exception {
        Document doc = ScreenThemeDomTest.page("chat", 1024, 576);
        try (var ignored = Document.withContext(doc)) {
            Element portrait = doc.getElementById("portrait");
            Element layers = AuiDom.create(doc, "div", "portrait-layers");
            layers.setAttribute("id", "portraitLayers");
            portrait.appendChild(layers);
            AuiDom.inserted(layers);
            for (String expr : expressions) {
                Element layer = AuiDom.create(doc, "div", "portrait-layer");
                layer.setAttribute("id", "portraitLayer_" + expr);
                Element art = AuiDom.create(doc, "texture", "portrait-art");
                art.setAttribute("src", "apricityui:dynamic/test/" + expr);
                layer.appendChild(art);
                layers.appendChild(layer);
                AuiDom.inserted(layer);
            }
            Map<Document, Double> aspects = stageField("ASPECT");
            aspects.put(doc, 720.0 / 1142.0);
        }
        return doc;
    }

    @Test
    void expressionSwitchAndReturnToIdleBothCrossfadeSmoothlyWithZeroIdleFboCost() throws Exception {
        Document doc = setupStage("idle", "serious", "flustered");
        try {
            Element idle = doc.getElementById("portraitLayer_idle");
            Element serious = doc.getElementById("portraitLayer_serious");
            Element flustered = doc.getElementById("portraitLayer_flustered");

            PortraitTexture idleClip = clipShell(2000L, true);
            PortraitTexture seriousClip = clipShell(2000L, false);
            Map<Element, PortraitTexture> clips = stageField("CLIPS");
            Map<Document, String> resting = stageField("RESTING");
            clips.put(idle.getFirstElementChild(), idleClip);
            clips.put(serious.getFirstElementChild(), seriousClip);
            resting.put(doc, "idle");

            // 1. Initial show of resting idle: opaque immediately, zero FBOs, inactive layers skipped.
            AisysPortraitStage.play(doc, "idle", 1000L);
            setClipField(idleClip, "startedAt", 1000L);
            commitFrame(doc);
            assertEquals("1", idle.getComputedStyle().opacity);
            assertTrue(Filter.isDisabled(idle), "resting idle at opacity 1 must not trigger offscreen FBO");
            assertFalse(hasFilterPush(doc, idle), "resting idle paint list has no FilterPushNode");
            assertTrue(RenderNode.shouldSkip(serious), "hidden expression layer is skipped by renderer");
            assertTrue(RenderNode.shouldSkip(flustered), "unused expression layer is skipped by renderer");

            // 2. Switch idle -> serious: serious starts near 0 on top of opaque idle with FilterPushNode.
            AisysPortraitStage.play(doc, "serious", 2000L);
            setClipField(seriousClip, "startedAt", 2000L);
            commitFrame(doc);
            assertFalse(RenderNode.shouldSkip(serious));
            assertFalse(RenderNode.shouldSkip(idle));
            assertEquals("1", idle.getComputedStyle().opacity, "outgoing idle held opaque to avoid white flash");
            assertEquals("1", idle.getComputedStyle().zIndex);
            assertEquals("2", serious.getComputedStyle().zIndex);
            assertTrue(hasFilterPush(doc, serious), "fading incoming expression must have FilterPushNode in paint list");
            assertTrue(filterPushIndex(doc, serious) > contentNodeIndex(doc, idle),
                    "incoming expression must paint above opaque outgoing idle");
            float startOpacity = Filter.getFilterOf(serious).opacity();
            assertTrue(startOpacity > 0f && startOpacity < 0.05f, "fade must start near 0, got " + startOpacity);

            // Midpoint (210ms into 420ms fade): live FilterState reflects ~0.5 opacity.
            AisysPortraitStage.tick(doc, 2210L);
            commitFrame(doc);
            float midOpacity = Filter.getFilterOf(serious).opacity();
            assertTrue(midOpacity > 0.35f && midOpacity < 0.65f,
                    "midpoint opacity must be smoothly around 0.5, got " + midOpacity);
            assertEquals("1", idle.getComputedStyle().opacity, "backdrop remains opaque at midpoint");

            // Completion (420ms): serious reaches 1.0 (FilterPushNode dropped), idle hidden.
            AisysPortraitStage.tick(doc, 2420L);
            commitFrame(doc);
            assertEquals("1", serious.getComputedStyle().opacity);
            assertTrue(Filter.isDisabled(serious), "settled expression must drop offscreen FBO");
            assertFalse(hasFilterPush(doc, serious), "settled expression removes FilterPushNode");
            assertTrue(RenderNode.shouldSkip(idle), "retired idle is hidden after fade completes");

            // 3. One-shot clip finishes at t=4000ms -> automatic smooth cross-fade back to idle!
            assertTrue(seriousClip.hasFinished(4000L));
            AisysPortraitStage.tick(doc, 4000L);
            commitFrame(doc);
            assertFalse(RenderNode.shouldSkip(idle), "idle becomes visible when returning from finished clip");
            assertEquals("1", serious.getComputedStyle().opacity, "finished expression held opaque as backdrop");
            assertEquals("2", idle.getComputedStyle().zIndex);
            assertTrue(hasFilterPush(doc, idle),
                    "returning idle must rebuild paint list with FilterPushNode despite initial opacity: 1");
            assertTrue(filterPushIndex(doc, idle) > contentNodeIndex(doc, serious),
                    "returning idle must dissolve above the finished expression");

            // Midpoint of return-to-idle fade (t=4210ms):
            AisysPortraitStage.tick(doc, 4210L);
            commitFrame(doc);
            float returnMid = Filter.getFilterOf(idle).opacity();
            assertTrue(returnMid > 0.35f && returnMid < 0.65f,
                    "return-to-idle midpoint must fade smoothly around 0.5, got " + returnMid);

            // Completion of return-to-idle fade (t=4420ms):
            AisysPortraitStage.tick(doc, 4420L);
            commitFrame(doc);
            assertEquals("1", idle.getComputedStyle().opacity);
            assertFalse(hasFilterPush(doc, idle), "settled idle drops FilterPushNode again");
            assertTrue(RenderNode.shouldSkip(serious), "finished expression is cleanly hidden after return");
        } finally {
            AisysPortraitStage.uninstall(doc);
            doc.disposeLifecycle();
        }
    }

    @Test
    void rapidMidFadeReversalNeverBlanksReSelectedLayer() throws Exception {
        Document doc = setupStage("idle", "serious");
        try {
            Element idle = doc.getElementById("portraitLayer_idle");
            Element serious = doc.getElementById("portraitLayer_serious");

            AisysPortraitStage.play(doc, "idle", 1000L);
            commitFrame(doc);
            // Start idle -> serious, then reverse back to idle before 420ms finishes.
            AisysPortraitStage.play(doc, "serious", 2000L);
            AisysPortraitStage.tick(doc, 2140L);
            commitFrame(doc);
            float seriousAtReverse = Filter.getFilterOf(serious).opacity();
            assertTrue(seriousAtReverse > 0.1f && seriousAtReverse < 0.5f);

            AisysPortraitStage.play(doc, "idle", 2140L);
            commitFrame(doc);
            float idleResume = Filter.getFilterOf(idle).opacity();
            assertEquals(1.0f - seriousAtReverse, idleResume, 0.05f,
                    "reversing back to backdrop should continue seamlessly from its visible share");

            // Pass the original 2420ms deadline — stale FADE_DONE must never blank the re-selected idle!
            AisysPortraitStage.tick(doc, 2450L);
            commitFrame(doc);
            assertFalse(RenderNode.shouldSkip(idle), "re-selected idle must remain visible after old fade deadline");
            assertEquals("1", idle.getComputedStyle().opacity);
            assertTrue(RenderNode.shouldSkip(serious), "cancelled serious layer must be hidden");
        } finally {
            AisysPortraitStage.uninstall(doc);
            doc.disposeLifecycle();
        }
    }

    @Test
    void reducedMotionSwapsExpressionsImmediatelyWithoutFade() throws Exception {
        Document doc = setupStage("idle", "serious");
        try {
            try (var ignored = Document.withContext(doc)) {
                doc.documentElement.getClassList().add("motion-reduced");
            }
            Element idle = doc.getElementById("portraitLayer_idle");
            Element serious = doc.getElementById("portraitLayer_serious");

            AisysPortraitStage.play(doc, "idle", 1000L);
            commitFrame(doc);
            AisysPortraitStage.play(doc, "serious", 2000L);
            commitFrame(doc);

            assertEquals("1", serious.getComputedStyle().opacity, "reduced motion swaps immediately");
            assertFalse(hasFilterPush(doc, serious), "reduced motion creates no fade FBO");
            assertTrue(RenderNode.shouldSkip(idle), "reduced motion hides outgoing layer immediately");
        } finally {
            AisysPortraitStage.uninstall(doc);
            doc.disposeLifecycle();
        }
    }
}
