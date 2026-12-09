package com.minesystem.avatar;

import com.minesystem.client.ClientShop;
import com.minesystem.client.NoticeFeed;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.render.AABB;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.render.RenderNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end ApricityUI 1.2.7 DOM + layout + paintList verification for pure-Java {@link NoticeBeam}
 * + {@link HudNoticeDock} + static {@code #nbStage} pool in {@code overlays/avatar.html}.
 */
class HudNoticeBeamDomTest {
    private static final Path OVERLAY = Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html");
    private static final Pattern ROTATE_DEG = Pattern.compile("rotate\\(([-+]?[0-9]+(?:\\.[0-9]+)?)deg\\)");

    private Document activeDoc;

    @BeforeEach
    void setup() {
        Size.clearViewportOverride();
        Element.register("canvas", (d, t) -> new com.sighs.apricityui.element.Canvas(d));
        Element.register("svg", (d, t) -> new com.sighs.apricityui.element.Svg(d));
        if (!AisysConfig.SPEC.isLoaded()) {
            var config = CommentedConfig.inMemory();
            AisysConfig.SPEC.correct(config);
            AisysConfig.SPEC.setConfig(config);
        }
        ClientShop.reset();
        NoticeFeed.reset();
        NoticeFeed.heartbeat(true);
    }

    @AfterEach
    void cleanup() {
        if (activeDoc != null && !activeDoc.isDisposed()) {
            activeDoc.disposeLifecycle();
        }
        activeDoc = null;
        ClientShop.reset();
        NoticeFeed.reset();
        AisysConfig.SPEC.setConfig(null);
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void noticeBeamMaterializesWobblesFliesAbsorbsAndCleansUpInRealAuiDom() throws Exception {
        Document d = loadOverlay(1280, 720, "beam-lifecycle");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            showPhoneBottomRight(d, dock);
            commit(d);

            Element stage = AuiDom.byId(d, NoticeBeam.STAGE_ID);
            assertNotNull(stage, "#nbStage must be pre-parsed in overlays/avatar.html");
            assertEquals("none", stage.getInlineStylePropertyValue("display"));

            ClientShop.onSync("{\"available\":true,\"balance\":100}");
            long t0 = 10_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0 - 100L);
            commit(d);
            assertEquals("flex", AuiDom.byId(d, HudNoticeDock.POINTS_ID).getInlineStylePropertyValue("display"));
            assertEquals("100", AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent());
            assertEquals("none", AuiDom.byId(d, "noticeCountQuest").getInlineStylePropertyValue("display"));

            assertTrue(NoticeFeed.quest("q-stone", "任务完成：石器时代", "制作一把石镐", "owner", "quests"));
            assertTrue(NoticeFeed.reward("owner", "石器时代", "经验 ×16", false, "quests", "q-stone", ""));
            assertTrue(NoticeFeed.reward("owner", "石器时代", "系统积分 +20", false, "quests", "q-stone", ""));
            ClientShop.onSync("{\"available\":true,\"balance\":120}");

            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0);
            assertTrue(dock.isPlayingForTest(), "Notice should start playing");
            assertEquals("none", AuiDom.byId(d, "noticeCountQuest").getInlineStylePropertyValue("display"),
                    "Completed quests must not leave an unread quest badge");
            assertEquals("none", AuiDom.byId(d, HudNoticeDock.LATEST_PREVIEW_ID).getInlineStylePropertyValue("display"),
                    "Completed quests must not occupy the unread latest preview banner");
            assertEquals("flex", AuiDom.byId(d, HudNoticeDock.POINTS_ID).getInlineStylePropertyValue("display"));
            assertEquals("100", AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent(),
                    "Displayed balance holds at pre-completion value until beam lands");
            assertEquals("block", stage.getInlineStylePropertyValue("display"));

            // Advance into Stage 1 peak -> check renderability, positive viewport coords, zero z-index/FBO filters
            stepTo(dock, d, t0, t0 + 280L);
            commit(d);
            assertRenderableSubtree(d, stage, "#nbStage");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbEmblem"), "#nbEmblem");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbSvgQuest"), "#nbSvgQuest");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbOrbit"), "#nbOrbit");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbCapWrap"), "#nbCapWrap");

            // Stage 2: CW & CCW chime wobble
            double maxCw = 0.0;
            double minCcw = 0.0;
            boolean sawDots = false;
            for (long t = t0 + 360L; t <= t0 + 1220L; t += 16L) {
                dock.frame(d, t);
                Element swing = AuiDom.byId(d, "nbSwing");
                String tf = swing.getInlineStylePropertyValue("transform");
                if (tf != null) {
                    Matcher m = ROTATE_DEG.matcher(tf);
                    if (m.find()) {
                        double deg = Double.parseDouble(m.group(1));
                        if (deg > maxCw) maxCw = deg;
                        if (deg < minCcw) minCcw = deg;
                    }
                }
                if ("block".equals(AuiDom.byId(d, "nbDot0").getInlineStylePropertyValue("display"))) {
                    sawDots = true;
                }
            }
            assertTrue(maxCw > 8.0, "Expected CW swing > +8 deg, got " + maxCw);
            assertTrue(minCcw < -6.0, "Expected CCW swing < -6 deg, got " + minCcw);
            assertTrue(sawDots, "Expected chime spark dots during Stage 2 wobble");

            // Stage 3: Curved light-beam flight towards #noticePoints (360 + 850 + 420 + 320 = 1950ms)
            stepTo(dock, d, t0 + 1220L, t0 + 2150L);
            commit(d);
            for (int s = 0; s < NoticeBeam.SEGMENTS; s++) {
                assertRenderableSubtree(d, AuiDom.byId(d, "nbSeg0_" + s), "#nbSeg0_" + s);
            }
            assertRenderableSubtree(d, AuiDom.byId(d, "nbCore0"), "#nbCore0");
            Element head0 = AuiDom.byId(d, "nbHead0");
            assertRenderableSubtree(d, head0, "#nbHead0");
            double startHeadX = head0.getBoundingClientRect().left;
            double startHeadY = head0.getBoundingClientRect().top;
            assertEquals("100", AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent(),
                    "Balance remains held mid-flight");

            stepTo(dock, d, t0 + 2150L, t0 + 2350L);
            commit(d);
            double midHeadX = head0.getBoundingClientRect().left;
            double midHeadY = head0.getBoundingClientRect().top;
            assertTrue(midHeadX > startHeadX && midHeadY > startHeadY,
                    "Beam head should travel towards bottom-right points balance pill");

            // Stage 4: Arrival ripples + #noticePoints pop + balance roll-up
            stepTo(dock, d, t0 + 2350L, t0 + 2700L);
            commit(d);
            long midBalance = Long.parseLong(AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent());
            assertTrue(midBalance > 100L && midBalance <= 120L,
                    "Points balance should start rolling up on arrival, got " + midBalance);
            assertEquals("block", AuiDom.byId(d, "nbRip0_0").getInlineStylePropertyValue("display"));
            String pointsShadow = AuiDom.byId(d, HudNoticeDock.POINTS_ID).getInlineStylePropertyValue("box-shadow");
            assertNotNull(pointsShadow);
            assertNotEquals("none", pointsShadow);

            // Cleanup after Stage 4 finishes
            stepTo(dock, d, t0 + 2700L, t0 + 3600L);
            commit(d);
            assertFalse(dock.isPlayingForTest(), "Dock should finish playing");
            assertEquals("none", stage.getInlineStylePropertyValue("display"));
            assertEquals("none", AuiDom.byId(d, HudNoticeDock.POINTS_ID).getInlineStylePropertyValue("transform"));
            assertEquals("none", AuiDom.byId(d, HudNoticeDock.POINTS_ID).getInlineStylePropertyValue("box-shadow"));
            assertEquals("120", AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent(),
                    "Points balance finishes cleanly at updated total");
            assertEquals("none", AuiDom.byId(d, "noticeCountQuest").getInlineStylePropertyValue("display"));
            assertTrue(NoticeFeed.items().isEmpty(), "Transient quest completion notice retires after beam completes");
        } finally {
            dock.detach();
        }
    }

    @Test
    void mergedBurstFansOutMultipleBeamsAndCleansUp() throws Exception {
        Document d = loadOverlay(1280, 720, "beam-merged");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            showPhoneBottomRight(d, dock);
            commit(d);

            assertTrue(NoticeFeed.quest("q-1", "任务1", "说明1", "owner", "quests"));
            assertTrue(NoticeFeed.goal("g-1", "目标1", "说明3", "owner", "goals", "g-1", "set-1", false));
            assertTrue(NoticeFeed.refused("owner", "系统", "背包已满", "quests", "q-other", ""));

            long t0 = 20_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0);
            commit(d);
            assertEquals("block", AuiDom.byId(d, "nbSvgMerged").getInlineStylePropertyValue("display"));
            assertEquals("flex", AuiDom.byId(d, "nbMix").getInlineStylePropertyValue("display"));

            // Advance into flight (360 + 850 + 420 + 320 + 180 = 2130ms)
            stepTo(dock, d, t0, t0 + 2130L);
            commit(d);
            assertRenderableSubtree(d, AuiDom.byId(d, "nbHead0"), "#nbHead0");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbHead1"), "#nbHead1");
            assertRenderableSubtree(d, AuiDom.byId(d, "nbHead2"), "#nbHead2");

            stepTo(dock, d, t0 + 2130L, t0 + 3500L);
            commit(d);
            assertFalse(dock.isPlayingForTest());
            assertEquals("none", AuiDom.byId(d, NoticeBeam.STAGE_ID).getInlineStylePropertyValue("display"));
        } finally {
            dock.detach();
        }
    }

    @Test
    void hiddenPhoneTargetsDockedEdge() throws Exception {
        Document d = loadOverlay(1280, 720, "beam-hidden-phone");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            dock.phone(new HudNoticeDock.Phone(1050.0, 700.0, 218.0, 288.0, false, false, 1));
            commit(d);

            assertTrue(NoticeFeed.quest("q-edge", "隐藏手机测试", "飞向边缘", "owner", "quests"));
            long t0 = 30_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0);
            stepTo(dock, d, t0, t0 + 2350L);
            commit(d);

            Element head = AuiDom.byId(d, "nbHead0");
            assertRenderableSubtree(d, head, "#nbHead0");
            Element.DOMRect box = head.getBoundingClientRect();
            assertTrue(box.left > 750.0 && box.top > 450.0,
                    "Expected beam head near hidden phone edge (1159, 693), got " + box.left + "," + box.top);

            dock.clearBeam(d);
            assertEquals("none", AuiDom.byId(d, NoticeBeam.STAGE_ID).getInlineStylePropertyValue("display"));
        } finally {
            dock.detach();
        }
    }

    @Test
    void raisedLeftWingShowsEmptyStateAndPopulatesStaticPoolWithHoverAndCloseTarget() throws Exception {
        Document d = loadOverlay(1280, 720, "left-wing-pool");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            showPhoneBottomRight(d, dock);
            dock.phone(new HudNoticeDock.Phone(440.0, 72.0, 399.0, 576.0, true, true, 0));
            commit(d);

            long t0 = 40_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, true, false, t0);
            commit(d);

            Element list = AuiDom.byId(d, HudNoticeDock.LIST_ID);
            assertEquals("flex", list.getInlineStylePropertyValue("display"), "Left Wing opens even when empty");
            assertEquals("flex", AuiDom.byId(d, HudNoticeDock.EMPTY_ID).getInlineStylePropertyValue("display"));
            assertEquals("none", AuiDom.byId(d, "noticeRow0").getInlineStylePropertyValue("display"));
            assertEquals("71.00px", list.getInlineStylePropertyValue("left"));
            assertEquals("72.00px", list.getInlineStylePropertyValue("top"));
            assertEquals("344.00px", list.getInlineStylePropertyValue("width"));
            assertEquals("576.00px", list.getInlineStylePropertyValue("height"));

            Element closeBtn = AuiDom.byId(d, HudNoticeDock.LIST_CLOSE_ID);
            Element.DOMRect closeRect = closeBtn.getBoundingClientRect();
            var closeTarget = dock.targetAt(d, closeRect.left + 2.0, closeRect.top + 2.0);
            assertNotNull(closeTarget);
            assertEquals(HudNoticeDock.ACTION_CLOSE, closeTarget.action());

            // Completed quests never populate the unread list
            assertTrue(NoticeFeed.quest("q-wing", "任务完成：工坊起步", "制作工作台", "owner", "quests"));
            dock.tick(d, "corner-bottom-right", false, null, false, true, false, t0 + 50L);
            commit(d);
            assertEquals("flex", AuiDom.byId(d, HudNoticeDock.EMPTY_ID).getInlineStylePropertyValue("display"));
            assertEquals("0", AuiDom.byId(d, "noticeTabNumAll").getTextContent());

            assertTrue(NoticeFeed.goal("g-wing", "目标达成：工坊起步", "制作工作台", "owner", "goals", "g-wing", "set-1", false));
            dock.tick(d, "corner-bottom-right", false, null, false, true, false, t0 + 100L);
            commit(d);
            assertEquals("none", AuiDom.byId(d, HudNoticeDock.EMPTY_ID).getInlineStylePropertyValue("display"));
            assertEquals("flex", AuiDom.byId(d, "noticeRow0").getInlineStylePropertyValue("display"));
            assertEquals("1", AuiDom.byId(d, "noticeTabNumAll").getTextContent());
            assertEquals("1", AuiDom.byId(d, "noticeTabNumGoal").getTextContent());

            dock.hover(d, "noticeRow0");
            assertEquals("translateX(2px)", AuiDom.byId(d, "noticeRow0").getInlineStylePropertyValue("transform"));
            dock.hover(d, null);
            assertEquals("none", AuiDom.byId(d, "noticeRow0").getInlineStylePropertyValue("transform"));

            dock.applyPickup(d, 0.0, true);
            assertEquals("none", list.getInlineStylePropertyValue("display"));
        } finally {
            dock.detach();
        }
    }

    @Test
    void highRefreshFramesPaceNoticeBeamWhileFlushingTransitionsAndIdleNeedsNoFrame() throws Exception {
        Document d = loadOverlay(1280, 720, "beam-pacing");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            showPhoneBottomRight(d, dock);
            ClientShop.onSync("{\"available\":true,\"balance\":50}");
            long t0 = 50_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0 - 100L);
            commit(d);
            assertFalse(dock.needsFrame(), "idle dock must not request per-frame updates");

            assertTrue(NoticeFeed.quest("q-pace", "节流测试", "高刷帧平滑完成", "owner", "quests"));
            ClientShop.onSync("{\"available\":true,\"balance\":75}");
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0);
            assertTrue(dock.needsFrame(), "active notice beam requests per-frame updates");

            // Simulate a 240Hz monitor (4ms per frame) through the entire lifecycle.
            for (long t = t0 + 4L; t <= t0 + 3800L; t += 4L) {
                dock.frame(d, t);
            }
            commit(d);
            assertFalse(dock.isPlayingForTest(), "beam must complete cleanly under 240Hz pacing");
            assertFalse(dock.needsFrame(), "dock returns to zero per-frame work after cleanup");
            assertEquals("none", AuiDom.byId(d, NoticeBeam.STAGE_ID).getInlineStylePropertyValue("display"));
            assertEquals("75", AuiDom.byId(d, HudNoticeDock.POINTS_NUM_ID).getTextContent());
        } finally {
            dock.detach();
        }
    }

    @Test
    void noticeBeamFlightAndSubtitleWaveAnimateAt60FpsWithoutPerFrameRelayout() throws Exception {
        assertTrue(NoticeBeam.FRAME_INTERVAL_MS <= 16L, "NoticeBeam must run at >=60 FPS cadence");
        assertEquals(9, NoticeBeam.SEGMENTS);
        assertEquals(9, NoticeBeam.GLINTS);

        Document d = loadOverlay(1280, 720, "zero-relayout-motion");
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        try (var ctx = Document.withContext(d)) {
            showPhoneBottomRight(d, dock);
            long t0 = 60_000L;
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0 - 100L);
            commit(d);

            assertTrue(NoticeFeed.quest("q-smooth", "丝滑测试", "零重排光束", "owner", "quests"));
            dock.tick(d, "corner-bottom-right", false, null, false, false, false, t0);

            // Step into Stage 3 mid-flight so first flight frame initializes fixed box geometry once.
            stepTo(dock, d, t0, t0 + 2100L);
            commit(d);
            // Step one smooth 60fps frame (+16ms) during mid-flight: all moving beam parts must skip RELAYOUT!
            dock.frame(d, t0 + 2116L);
            for (int s = 0; s < NoticeBeam.SEGMENTS; s++) {
                Element seg = AuiDom.byId(d, "nbSeg0_" + s);
                assertFalse(seg.hasDirtyFlag(com.sighs.apricityui.render.Drawer.RELAYOUT),
                        "nbSeg0_" + s + " must not trigger RELAYOUT mid-flight");
                assertTrue(seg.getInlineStylePropertyValue("transform").contains("translate("),
                        "nbSeg0_" + s + " must move via GPU transform");
            }
            assertFalse(AuiDom.byId(d, "nbCore0").hasDirtyFlag(com.sighs.apricityui.render.Drawer.RELAYOUT),
                    "nbCore0 must not trigger RELAYOUT mid-flight");
            assertFalse(AuiDom.byId(d, "nbHead0").hasDirtyFlag(com.sighs.apricityui.render.Drawer.RELAYOUT),
                    "nbHead0 must not trigger RELAYOUT mid-flight");

            // Subtitle waveform bars: first call sets max height once; subsequent frames use scaleY with ZERO RELAYOUT!
            AuiDom.byId(d, "hudSubtitle").setInlineStyleProperty("display", "flex");
            Element wave = AuiDom.byId(d, "hudSubtitleWave");
            HudWave hw = new HudWave(HudAvatar.SUBTITLE_BARS);
            HudAvatar.paintBars(wave, hw.kick('铁', 1), 0.0, 23.4);
            commit(d);
            HudAvatar.paintBars(wave, hw.kick('矿', 2), 0.0, 23.4);
            for (Element bar : wave.getChildren()) {
                assertFalse(bar.hasDirtyFlag(com.sighs.apricityui.render.Drawer.RELAYOUT),
                        "subtitle wave bar must animate via scaleY without RELAYOUT");
            }
            commit(d);
            assertTrue(wave.getChildren().stream().anyMatch(b -> b.getBoundingClientRect().height > 1.0),
                    "scaleY waveform bars must retain accurate visual height");
            HudAvatar.paintBars(wave, hw.rest(), 0.0, 23.4);
            commit(d);
            for (Element bar : wave.getChildren()) {
                assertEquals(0.0, bar.getBoundingClientRect().height, 0.05, "rested scaleY(0) bar must have 0 height");
            }
        } finally {
            dock.detach();
        }
    }

    private static void showPhoneBottomRight(Document d, HudNoticeDock dock) {
        Element pin = AuiDom.byId(d, "hudPin");
        pin.setInlineStyleProperty("display", "flex");
        pin.setInlineStyleProperty("left", "1050px");
        pin.setInlineStyleProperty("top", "420px");
        pin.setInlineStyleProperty("width", "218px");
        dock.phone(new HudNoticeDock.Phone(1050.0, 420.0, 218.0, 288.0, true, false, 1));
    }

    private static void stepTo(HudNoticeDock dock, Document d, long from, long to) {
        for (long t = from + 16L; t <= to; t += 16L) {
            dock.frame(d, t);
        }
    }

    private Document loadOverlay(int width, int height, String tag) throws Exception {
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        Size.setViewportOverride(width, height);
        String path = "test/" + tag + ".html";
        String html = Files.readString(OVERLAY, StandardCharsets.UTF_8);
        HTML.putTemple(path, html);
        Document d = new Document(path, false);
        activeDoc = d;
        var parsed = HTML.create(d, path);
        assertNotNull(parsed);
        d.documentElement = parsed.documentElement();
        d.head = parsed.head();
        d.body = parsed.body();

        try (InputStream cssIn = Document.class.getClassLoader().getResourceAsStream("assets/apricityui/apricity/global.css")) {
            if (cssIn != null) {
                CSS.readCSS(new String(cssIn.readAllBytes(), StandardCharsets.UTF_8), d.CSSCache, "global.css", new Size(width, height));
            }
        }
        d.rebuildSelectorIndex();
        d.documentElement.invalidateStyle();
        d.body.invalidateStyle();
        commit(d);
        return d;
    }

    private static void assertRenderableSubtree(Document d, Element el, String label) {
        assertNotNull(el, label + " must exist");
        boolean inPaintList = false;
        for (RenderNode node : d.getPaintList()) {
            if (RenderNode.getRenderNodeTarget(node) == el) {
                inPaintList = true;
                break;
            }
        }
        assertTrue(inPaintList, label + " must be in Document paintList");
        assertFalse(RenderNode.shouldSkip(el), label + " must not be skipped");
        AABB clip = new AABB(0, 0, 1280, 720);
        Rect rect = Rect.of(el);
        assertFalse(RenderNode.isFullyCulled(rect, clip), label + " must not be culled");
        Element.DOMRect box = el.getBoundingClientRect();
        assertTrue(box.left >= 0.0 && box.top >= 0.0 && box.width > 0.0 && box.height > 0.0,
                label + " must have positive viewport rect, got " + box.left + "," + box.top + " " + box.width + "x" + box.height);
        var st = el.getComputedStyle();
        assertTrue("auto".equals(st.zIndex) || "0".equals(st.zIndex), label + " must not set zIndex, got " + st.zIndex);
        assertEquals("normal", st.mixBlendMode, label + " must not use offscreen mix-blend-mode");
        assertFalse(st.filter != null && (st.filter.contains("blur(") || st.filter.contains("brightness(") || st.filter.contains("drop-shadow(")),
                label + " must not use offscreen filter: " + st.filter);
    }

    private static void commit(Document d) {
        AuiDom.touch(d.body);
        d.flushPendingStyleUpdates();
        d.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(d);
    }
}
