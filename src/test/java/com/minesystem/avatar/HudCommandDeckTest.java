package com.minesystem.avatar;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.minesystem.tasks.TaskHudProjection;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the 0.15.179/0.15.180 Opus Command Deck metrics, goal roadmap, State A/B rendering, and AUI contract. */
class HudCommandDeckTest {

    private static final Path OVERLAY = Path.of(
            "src/main/resources/assets/apricityui/apricity/overlays/avatar.html");

    private static Document loadOverlay(String name) throws Exception {
        String html = Files.readString(OVERLAY, StandardCharsets.UTF_8);
        HTML.putTemple(name, html);
        Document doc = new Document(name, false);
        var parsed = HTML.create(doc, name);
        assertNotNull(parsed);
        doc.documentElement = parsed.documentElement();
        doc.head = parsed.head();
        doc.body = parsed.body();
        doc.rebuildSelectorIndex();
        return doc;
    }

    private static GoalSet sampleGoalSet() {
        GoalSet set = new GoalSet();
        set.id = "main_line";
        set.title = "主线";
        set.chapters.add(new GoalSet.Chapter("ch1", "初识工坊", 0));

        BaseGoal g1 = new BaseGoal();
        g1.id = "g1";
        g1.title = "收集原木";
        g1.desc = "砍伐橡木并制作工作台。";
        g1.chapter = "ch1";

        BaseGoal g2 = new BaseGoal();
        g2.id = "g2";
        g2.title = "冶炼第一块铁锭";
        g2.desc = "建造高炉并熔炼粗铁矿石，为后续机械加工准备基础材料。";
        g2.chapter = "ch1";
        g2.requires.add("g1");
        g2.rewards.add(new Reward("r1", Reward.XP, "", 50, ""));

        BaseGoal g3 = new BaseGoal();
        g3.id = "g3";
        g3.title = "水车动力";
        g3.desc = "制作水车与传动轴。";
        g3.chapter = "ch1";
        g3.requires.add("g2");

        BaseGoal g4 = new BaseGoal();
        g4.id = "g4";
        g4.title = "机械压片机";
        g4.desc = "压制铁板。";
        g4.chapter = "ch1";
        g4.requires.add("g3");

        set.nodes.addAll(List.of(g1, g2, g3, g4));
        return set;
    }

    private static GoalProgress sampleGoalProgress() {
        GoalProgress p = new GoalProgress("main_line");
        p.completed.add("g1");
        p.routeGoalId = "g2";
        return p;
    }

    private static Quest sampleQuest() {
        Quest q = new Quest();
        q.id = "q_workshop";
        q.title = "工坊扩建准备";
        for (int i = 0; i < 7; i++) {
            Step s = new Step();
            s.type = "collect";
            s.target = "minecraft:iron_ingot";
            s.desc = "收集 铁锭 #" + (i + 1);
            s.amount = 4;
            s.progress = i < 2 ? 4 : i == 2 ? 2 : 0;
            s.status = i < 2 ? Step.DONE : Step.PENDING;
            q.steps.add(s);
        }
        q.rewards.add(new Reward("qr1", Reward.TEXT, "", 1, "经验 +50"));
        return q;
    }

    @Test
    void deckMetricsMatchOpusSpecAt854And1280() {
        HudCommandDeck.DeckMetrics m720 = HudCommandDeck.DeckMetrics.compute(1280, 720);
        assertEquals(9.0, m720.rem(), 1e-9);
        assertEquals(1.0, m720.kB(), 1e-9);
        assertEquals(12, m720.inset());
        assertFalse(m720.compactVh());
        assertEquals(211, m720.wA());
        assertEquals(475, m720.hAMax());
        assertEquals(1139, m720.wD());
        assertEquals(576, m720.hD());
        assertEquals(15, m720.gap());
        assertEquals(344, m720.leftW());
        assertEquals(399, m720.centerW());
        assertEquals(366, m720.rightW());
        assertTrue(m720.xL() + m720.leftW() < m720.xC(), "Left Wing and Center do not overlap");
        assertTrue(m720.xC() + m720.centerW() < m720.xR(), "Center and Right Wing do not overlap");

        HudCommandDeck.DeckMetrics m480 = HudCommandDeck.DeckMetrics.compute(854, 480);
        assertEquals(8.0, m480.rem(), 1e-9);
        assertEquals(0.85, m480.kB(), 1e-9);
        assertEquals(8, m480.inset());
        assertTrue(m480.compactVh());
        assertEquals(180, m480.wA());
        assertEquals(317, m480.hAMax());
        assertEquals(760, m480.wD());
        assertEquals(384, m480.hD());
        assertEquals(10, m480.gap());
        assertEquals(229, m480.leftW());
        assertEquals(266, m480.centerW());
        assertEquals(245, m480.rightW());
        assertTrue(m480.xL() + m480.leftW() < m480.xC());
        assertTrue(m480.xC() + m480.centerW() < m480.xR());
    }

    @Test
    void goalSnapshotBuildsDoneCurrentNextRoadmapAndFallback() {
        GoalSet set = sampleGoalSet();
        GoalProgress progress = sampleGoalProgress();
        HudCommandDeck.GoalSnapshot snap = HudCommandDeck.GoalSnapshot.from(set, progress);

        assertTrue(snap.active());
        assertEquals("main_line", snap.setId());
        assertEquals("主线", snap.setTitle());
        assertEquals("初识工坊", snap.chapterTitle());
        assertEquals("g2", snap.goalId());
        assertEquals(1, snap.doneCount());
        assertEquals(4, snap.totalCount());
        assertEquals(4, snap.roadmap().size());
        assertEquals(HudCommandDeck.NodeState.DONE, snap.roadmap().get(0).state());
        assertEquals(HudCommandDeck.NodeState.CURRENT, snap.roadmap().get(1).state());
        assertEquals(HudCommandDeck.NodeState.NEXT, snap.roadmap().get(2).state());
        assertFalse(snap.roadmap().get(2).unlocked());

        // Fallback to first unlocked incomplete node when routeGoalId is blank
        progress.routeGoalId = "";
        HudCommandDeck.GoalSnapshot fallback = HudCommandDeck.GoalSnapshot.from(set, progress);
        assertTrue(fallback.active());
        assertEquals("g2", fallback.goalId());
    }

    @Test
    void stateACornerGoalAndMessageCapWorkInNativeDom() throws Exception {
        Document doc = loadOverlay("test/deck-state-a.html");
        HudCommandDeck.GoalSnapshot active = HudCommandDeck.GoalSnapshot.from(sampleGoalSet(), sampleGoalProgress());
        HudCommandDeck.renderCornerGoal(doc, active, 228);

        assertEquals("当前目标 · 主线 · 初识工坊", doc.getElementById("pinGoalLine").getTextContent());
        assertEquals("1 / 4", doc.getElementById("pinGoalRatio").getTextContent());
        assertEquals("冶炼第一块铁锭", doc.getElementById("pinGoalTitle").getTextContent());
        assertEquals("25%", doc.getElementById("pinGoalFill").getInlineStylePropertyValue("width"));
        assertEquals("none", doc.getElementById("pinGoalEmpty").getInlineStylePropertyValue("display"));

        HudCommandDeck.renderCornerGoal(doc, HudCommandDeck.GoalSnapshot.EMPTY, 228);
        assertEquals("block", doc.getElementById("pinGoalEmpty").getInlineStylePropertyValue("display"));
        assertEquals("none", doc.getElementById("pinGoalTitle").getInlineStylePropertyValue("display"));

        assertEquals(3, HudAvatar.LOG_ROWS_COMPACT);
        assertEquals(3, HudAvatar.LOG_ROWS);
        String clamped = HudCommandDeck.clampLines("这是一段非常长的中文说明文本，用来验证行预算裁剪是否准确生效。", 100, 10, 2);
        assertTrue(clamped.endsWith("…"), clamped);
    }

    @Test
    void stateBCommandDeckRendersAllThreeHeightMatchedNonOverlappingColumns() throws Exception {
        for (int[] vp : new int[][]{{1280, 720}, {854, 480}}) {
            Document doc = loadOverlay("test/deck-state-b-" + vp[0] + ".html");
            HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vp[0], vp[1]);
            HudCommandDeck.GoalSnapshot goal = HudCommandDeck.GoalSnapshot.from(sampleGoalSet(), sampleGoalProgress());
            TaskHudProjection fullTask = TaskHudProjection.fromDeck(sampleQuest(), false, q -> null, 7);

            HudCommandDeck.renderDeckRibbon(doc, goal, fullTask, m.centerW(), m.kB());
            assertEquals("冶炼第一块铁锭", doc.getElementById("ribGoal").getTextContent());
            assertEquals("1/4", doc.getElementById("ribGoalRatio").getTextContent());
            assertEquals("工坊扩建准备", doc.getElementById("ribTask").getTextContent());
            assertEquals("2/7", doc.getElementById("ribTaskRatio").getTextContent());

            HudCommandDeck.renderRightWing(doc, m, goal, fullTask, fullTask.rewards(), "btnOpenGoals");
            HudCommandDeck.applyRightWingPickup(doc, m, 1.0, false);

            Element wing = doc.getElementById("deckRightWing");
            assertEquals("flex", wing.getInlineStylePropertyValue("display"));
            assertEquals(m.xR() + "px", wing.getInlineStylePropertyValue("left"));
            assertEquals(m.y0() + "px", wing.getInlineStylePropertyValue("top"));
            assertEquals(m.rightW() + "px", wing.getInlineStylePropertyValue("width"));
            assertEquals(m.hD() + "px", wing.getInlineStylePropertyValue("height"));
            assertEquals(HudPalette.current().amberWashHot, doc.getElementById("btnOpenGoals").getInlineStylePropertyValue("background"));
            assertEquals("flex", doc.getElementById("deckTaskStep0").getInlineStylePropertyValue("display"));
            assertEquals("flex", doc.getElementById("deckTaskRewards").getInlineStylePropertyValue("display"));

            double[] leftBox = HudNoticeDock.deckBox(vp[0], vp[1]);
            double[] centerBox = HudAvatar.heldBox(250, 355, vp[0], vp[1]);
            assertEquals(m.hD(), leftBox[1], 1e-6, "Left Wing height == H_D");
            assertEquals(m.hD(), centerBox[3], 1e-6, "Center Column height == H_D");
            assertTrue(leftBox[3] + leftBox[5] < centerBox[0], "Left Wing does not overlap Center");
            assertTrue(centerBox[0] + centerBox[2] < m.xR(), "Center does not overlap Right Wing");

            List<HudPinData.Message> msgs = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                msgs.add(new HudPinData.Message(i % 2 == 0 ? "user" : "assistant", "消息内容 " + i));
            }
            int deckMsgs = HudAvatar.deckVisibleMessageCount(msgs, 0, m);
            if (vp[1] >= 600) {
                assertTrue(deckMsgs >= 6 && deckMsgs <= 8, "Expected 6-8 messages in deck mode, got " + deckMsgs);
            } else {
                assertTrue(deckMsgs >= 4 && deckMsgs <= 8, "Expected 4-8 messages in compact deck mode, got " + deckMsgs);
            }
        }
    }

    @Test
    void overlayHtmlContainsZeroForbiddenCssFeatures() throws Exception {
        String html = Files.readString(OVERLAY, StandardCharsets.UTF_8)
                .replaceAll("/\\*[\\s\\S]*?\\*/", "")
                .replaceAll("<!--[\\s\\S]*?-->", "");
        for (String forbidden : List.of("z-index", "backdrop-filter", "mix-blend-mode",
                "text-shadow", "overflow: auto", "overflow:auto", "overflow: scroll", "overflow:scroll")) {
            assertFalse(html.contains(forbidden), "Forbidden CSS found in avatar.html: " + forbidden);
        }
        assertTrue(HudMouseTargets.DECK_CONTROLS.isEmpty(),
                "3-column Alt Command Deck controls are retired in 0.15.194");
    }

    @Test
    void slimCornerHudStaysAtRestWithCustomAndAutoLayouts(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        String[] layouts = {"v1;pin=0.0031,0.2760,0.1688,0.3879", ""};
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        try {
            for (int caseIdx = 0; caseIdx < layouts.length; caseIdx++) {
                String layoutSpec = layouts[caseIdx];
                System.setProperty("aui.test.viewport.width", "1280");
                System.setProperty("aui.test.viewport.height", "720");
                Document doc = loadOverlay("test/slim-rest-regression-" + caseIdx + ".html");
                try (var ctx = Document.withContext(doc)) {
                    doc.applyViewport(false);
                    doc.body.setInlineStyleProperty("width", "1280px");
                    doc.body.setInlineStyleProperty("height", "720px");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();

                    com.minesystem.config.AisysConfig.HUD_LAYOUT.set(layoutSpec);
                    HudLayoutState parsed = HudLayoutState.parse(layoutSpec);

                    HudAvatar hud = new HudAvatar();
                    setField(hud, "document", doc);
                    setField(hud, "enabled", true);
                    setField(hud, "pinned", true);
                    setField(hud, "mouseMode", true);
                    setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat-" + caseIdx).toFile()));

                    Element pin = doc.getElementById("hudPin");
                    pin.setInlineStyleProperty("display", "flex");
                    pin.setAttribute("data-side", "right");
                    doc.getElementById("pinBody").setInlineStyleProperty("min-height", "120px");
                    HudAvatar.placePin(doc, pin, parsed.pin(), "right");
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();

                    if (parsed.pin() != null) {
                        assertTrue(pin.getBoundingClientRect().width >= 180.0,
                                "State A custom pin width must be >= 180px, got " + pin.getBoundingClientRect().width);
                    }

                    long now = 10_000L;
                    for (int t = 0; t < 4; t++) {
                        now += 50L;
                        invoke(hud, "stepPickup", new Class<?>[]{long.class, boolean.class}, now, true);
                        invoke(hud, "settlePin", new Class<?>[]{Document.class, long.class}, doc, now);
                    }
                    doc.flushPendingStyleUpdates();
                    doc.commitRenderState();

                    assertEquals("REST", String.valueOf(getField(hud, "pick")),
                            "3-column pickup is retired; #hudPin stays at REST");
                    assertNotEquals("1", pin.getAttribute("data-raised"));
                    for (String hiddenId : List.of("pinMessages", "pinDeckRibbon", "pinCornerToggles",
                            "deckRightWing", "hudDim", "hudCompose", "pinComposeSlot")) {
                        assertEquals("none", doc.getElementById(hiddenId).getInlineStylePropertyValue("display"),
                                hiddenId + " must stay hidden in slim corner HUD");
                    }
                    if (parsed.pin() != null) {
                        assertEquals(parsed.pin().left() * 1280.0, pin.getBoundingClientRect().left, 2.0,
                                "Corner left position should match saved layout");
                    }
                } finally {
                    doc.disposeLifecycle();
                }
            }
        } finally {
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
        }
    }

    private static void setField(HudAvatar target, String name, Object value) throws Exception {
        var f = HudAvatar.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object getField(HudAvatar target, String name) throws Exception {
        var f = HudAvatar.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Object invoke(HudAvatar target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = HudAvatar.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    @Test
    void zeroFractionalOpacityAcrossStateAStateBAndMidPickup(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Document doc = loadOverlay("test/deck-zero-fbo.html");
        try (var ctx = Document.withContext(doc)) {
            doc.applyViewport(false);
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));

            Element pin = doc.getElementById("hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setAttribute("data-side", "right");
            HudAvatar.placePin(doc, pin, null, "right");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            // State A: Slim corner HUD at rest
            assertNoFractionalOpacity(doc.body, "Slim corner HUD at rest");

            // Quick Chat open with compact corner-beside #noticeList
            HudAvatar.testComposePageOpenOverride = true;
            setField(hud, "quickChatNoticeOpen", true);
            invoke(hud, "tickNoticeDock", new Class<?>[]{long.class}, 20_000L);
            assertNoFractionalOpacity(doc.body, "Quick Chat with compact notice popup");
        } finally {
            HudAvatar.testComposePageOpenOverride = null;
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            doc.disposeLifecycle();
        }
    }

    private static void assertNoFractionalOpacity(Element root, String phase) {
        if (root == null) return;
        String id = root.getAttribute("id");
        String op = root.getInlineStylePropertyValue("opacity");
        if (op != null && !op.isBlank()) {
            double v = Double.parseDouble(op);
            assertFalse(v > 0.0 && v < 1.0, phase + ": element #" + id + " has fractional inline opacity=" + op);
        }
        for (Element child : root.getChildren()) {
            assertNoFractionalOpacity(child, phase);
        }
    }

    @Test
    void renderDeckRightWingDoesZeroDomMutationsWhenIdle() throws Exception {
        Document doc = loadOverlay("test/deck-idle-guard.html");
        try (var ctx = Document.withContext(doc)) {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "deckContentActive", true);

            invoke(hud, "renderDeckRightWing", new Class<?>[]{Document.class}, doc);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            assertFalse(doc.hasPendingRenderState());

            // Second call with unchanged state must do 0 DOM mutations (no pending render state)
            invoke(hud, "renderDeckRightWing", new Class<?>[]{Document.class}, doc);
            assertFalse(doc.hasPendingRenderState(), "Idle renderDeckRightWing must not dirty any DOM element");
        } finally {
            doc.disposeLifecycle();
        }
    }

    @Test
    void layoutDragPinNonResizeSkipsFlushAndCommit() throws Exception {
        final int[] flushCalls = {0};
        final int[] commitCalls = {0};
        String html = Files.readString(OVERLAY, StandardCharsets.UTF_8);
        HTML.putTemple("test/deck-drag-nocommit.html", html);
        Document doc = new Document("test/deck-drag-nocommit.html", false) {
            @Override
            public com.sighs.apricityui.layout.Position getMouseDocumentPosition() {
                return new com.sighs.apricityui.layout.Position(140.0, 130.0);
            }

            @Override
            public void flushPendingStyleUpdates() {
                flushCalls[0]++;
                super.flushPendingStyleUpdates();
            }

            @Override
            public void commitRenderState() {
                commitCalls[0]++;
                super.commitRenderState();
            }
        };
        var parsed = HTML.create(doc, "test/deck-drag-nocommit.html");
        doc.documentElement = parsed.documentElement();
        doc.head = parsed.head();
        doc.body = parsed.body();
        doc.rebuildSelectorIndex();
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        try (var ctx = Document.withContext(doc)) {
            doc.applyViewport(false);
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "layoutEditing", true);
            setField(hud, "dragTarget", "pin");
            setField(hud, "dragResize", false);
            setField(hud, "dragStartX", 100.0);
            setField(hud, "dragStartY", 100.0);
            setField(hud, "dragStartWidth", 250.0);
            setField(hud, "dragStartHeight", 320.0);
            HudLayoutState start = HudLayoutState.AUTOMATIC.withPin(new HudLayoutState.Box(0.5, 0.3, 0.2, 0.4));
            setField(hud, "layoutDraft", start);
            setField(hud, "dragStartLayout", start);

            flushCalls[0] = 0;
            commitCalls[0] = 0;

            hud.layoutDrag();

            assertEquals(0, flushCalls[0], "layoutDrag (non-resize) must not call flushPendingStyleUpdates");
            assertEquals(0, commitCalls[0], "layoutDrag (non-resize) must not call commitRenderState");
            Element pin = doc.getElementById("hudPin");
            assertEquals("680.0px", pin.getInlineStylePropertyValue("left"));
            assertEquals("246.0px", pin.getInlineStylePropertyValue("top"));
        } finally {
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            doc.disposeLifecycle();
        }
    }

    @Test
    void cornerSectionTogglesPersistAndControlStateAOnly(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Document doc = loadOverlay("test/deck-corner-toggles.html");
        try (var ctx = Document.withContext(doc)) {
            doc.applyViewport(false);
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "mouseMode", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));

            Element pin = doc.getElementById("hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(doc, pin, null, "right");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            long now = 30_000L;
            invoke(hud, "stepPickup", new Class<?>[]{long.class, boolean.class}, now, true);
            assertEquals("REST", String.valueOf(getField(hud, "pick")));

            // Toggle Goal and Task OFF in slim corner HUD
            invoke(hud, "togglePinSection", new Class<?>[]{String.class}, "goal");
            invoke(hud, "togglePinSection", new Class<?>[]{String.class}, "task");

            assertFalse(com.minesystem.config.AisysConfig.HUD_PIN_SHOW_GOAL.get());
            assertFalse(com.minesystem.config.AisysConfig.HUD_PIN_SHOW_TASK.get());
            assertEquals("none", doc.getElementById("pinGoal").getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("pinTask").getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("pinMessages").getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("deckRightWing").getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("pinCornerToggles").getInlineStylePropertyValue("display"));

            // Restore defaults -> #pinGoal and #pinTask return, #pinMessages stays hidden
            invoke(hud, "togglePinSection", new Class<?>[]{String.class}, "goal");
            invoke(hud, "togglePinSection", new Class<?>[]{String.class}, "task");
            assertEquals("flex", doc.getElementById("pinGoal").getInlineStylePropertyValue("display"));
            assertEquals("flex", doc.getElementById("pinTask").getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("pinMessages").getInlineStylePropertyValue("display"));
        } finally {
            com.minesystem.config.AisysConfig.HUD_PIN_SHOW_GOAL.set(true);
            com.minesystem.config.AisysConfig.HUD_PIN_SHOW_TASK.set(true);
            com.minesystem.config.AisysConfig.HUD_PIN_SHOW_CHAT.set(true);
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            doc.disposeLifecycle();
        }
    }

    @Test
    void stateBMessagesAreTopAlignedImmediatelyBelowRibbon(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Document doc = loadOverlay("test/deck-msg-top-align.html");
        try (var ctx = Document.withContext(doc)) {
            doc.applyViewport(false);
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            var store = new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile());
            var u = new com.google.gson.JsonObject();
            u.addProperty("role", "user");
            u.addProperty("content", "你好");
            store.add(u);
            var a = new com.google.gson.JsonObject();
            a.addProperty("role", "assistant");
            a.addProperty("content", "你好！有什么我可以帮你的？");
            store.add(a);

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "mouseMode", true);
            setField(hud, "boundStore", store);

            Element pin = doc.getElementById("hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(doc, pin, null, "right");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            long now = 40_000L;
            invoke(hud, "stepPickup", new Class<?>[]{long.class, boolean.class}, now, true);
            now += 300L;
            invoke(hud, "stepPickup", new Class<?>[]{long.class, boolean.class}, now, true);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            Element.DOMRect ribbonRect = doc.getElementById("pinDeckRibbon").getBoundingClientRect();
            Element.DOMRect msg0Rect = doc.getElementById("msgRow0").getBoundingClientRect();
            double gap = msg0Rect.top - (ribbonRect.top + ribbonRect.height);
            assertTrue(gap >= 0.0 && gap <= 20.0,
                    "Expected #msgRow0 top within <= 20px below #pinDeckRibbon bottom, got gap=" + gap);
        } finally {
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            doc.disposeLifecycle();
        }
    }

    @Test
    void quickChatCompactNoticePopupOpensBesideSlimCornerHudAndClosesOnExit(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Document doc = loadOverlay("test/slim-compose-compact-notice.html");
        try (var ctx = Document.withContext(doc)) {
            doc.applyViewport(false);
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));

            Element pin = doc.getElementById("hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setAttribute("data-side", "right");
            doc.getElementById("pinBody").setInlineStyleProperty("min-height", "120px");
            HudAvatar.placePin(doc, pin, null, "right");
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            // Quick Chat opens with compact #noticeList toggled open beside #hudPin
            HudAvatar.testComposePageOpenOverride = true;
            setField(hud, "quickChatNoticeOpen", true);
            invoke(hud, "tickNoticeDock", new Class<?>[]{long.class}, 50_000L);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();

            Element noticeList = doc.getElementById("noticeList");
            Element rightWing = doc.getElementById("deckRightWing");
            assertEquals("REST", String.valueOf(getField(hud, "pick")));
            assertEquals("flex", noticeList.getInlineStylePropertyValue("display"),
                    "Compact #noticeList must open beside #hudPin while Quick Chat is active");
            assertEquals("flex", pin.getInlineStylePropertyValue("display"));
            assertEquals("none", rightWing.getInlineStylePropertyValue("display"),
                    "Retired #deckRightWing must stay hidden");
            assertEquals("none", doc.getElementById("pinMessages").getInlineStylePropertyValue("display"));

            Element.DOMRect leftRect = noticeList.getBoundingClientRect();
            Element.DOMRect pinRect = pin.getBoundingClientRect();
            assertTrue(leftRect.left + leftRect.width <= pinRect.left - 8.0,
                    "Compact #noticeList must sit beside #hudPin without overlapping: "
                            + leftRect.left + "+" + leftRect.width + " vs " + pinRect.left);

            // Closing Quick Chat closes the compact notice popup cleanly
            HudAvatar.testComposePageOpenOverride = false;
            invoke(hud, "tickNoticeDock", new Class<?>[]{long.class}, 50_100L);
            assertEquals("none", noticeList.getInlineStylePropertyValue("display"),
                    "Compact #noticeList must close when Quick Chat closes");
        } finally {
            HudAvatar.testComposePageOpenOverride = null;
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            doc.disposeLifecycle();
        }
    }
}
