package com.minesystem.avatar;

import com.minesystem.client.NoticeFeed;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies 0.15.187 Amber Companion Slate Day/Night tokens, gentle 3-wing & composer choreography,
 * uniform #hudPin scale, and 60FPS hover/press/tab-glide micro-interactions.
 */
class HudSlateAndMotionTest {

    private static final Path OVERLAY = Path.of(
            "src/main/resources/assets/apricityui/apricity/overlays/avatar.html");

    private static Document loadOverlay(String name, int width, int height) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        Element.register(com.sighs.apricityui.element.Svg.TAG_NAME,
                (document, tag) -> new com.sighs.apricityui.element.Svg(document));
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

    private static boolean setNight(boolean night) throws Exception {
        Field f = AisysPageTheme.class.getDeclaredField("night");
        f.setAccessible(true);
        boolean prev = f.getBoolean(null);
        f.setBoolean(null, night);
        return prev;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    void dayAndNightPalettesApplyAcrossSlateWingsComposerAndDim() throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        boolean prevNight = AisysPageTheme.isNight();
        Document doc = loadOverlay("test/slate-theme.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);

            for (boolean night : new boolean[]{false, true}) {
                setNight(night);
                hud.applyHudTheme(doc);
                HudPalette pal = HudPalette.forTheme(night);

                assertEquals(night ? "theme-dark" : "theme-light", doc.documentElement.getAttribute("class"));
                Element pin = doc.getElementById("hudPin");
                assertEquals(pal.glass, pin.getInlineStylePropertyValue("background"));
                assertEquals(pal.hair, pin.getInlineStylePropertyValue("border"));
                assertEquals("14px", pin.getInlineStylePropertyValue("border-radius"));
                assertEquals(pal.shSlate, pin.getInlineStylePropertyValue("box-shadow"));
                assertCompactShadow("shSlate", pal.shSlate);
                assertCompactShadow("shWing", pal.shWing);

                Element island = doc.getElementById("pinIsland");
                assertEquals(pal.amberWash, island.getInlineStylePropertyValue("background"));

                Element homeBar = doc.getElementById("pinHome").querySelector(".ph-home-bar");
                assertNotNull(homeBar);
                assertEquals(pal.homeBar, homeBar.getInlineStylePropertyValue("background"));

                Element list = doc.getElementById("noticeList");
                assertEquals(pal.glass, list.getInlineStylePropertyValue("background"));
                assertEquals(pal.hair, list.getInlineStylePropertyValue("border"));

                Element compose = doc.getElementById("hudCompose");
                assertEquals(pal.glass, compose.getInlineStylePropertyValue("background"));
                assertEquals(pal.hair, compose.getInlineStylePropertyValue("border"));

                HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(1280, 720);
                HudCommandDeck.renderRightWing(doc, m, HudCommandDeck.GoalSnapshot.EMPTY, null, List.of(), null, null);
                Element wing = doc.getElementById("deckRightWing");
                assertEquals(pal.glass, wing.getInlineStylePropertyValue("background"));
                assertEquals(pal.hair, wing.getInlineStylePropertyValue("border"));

                String dimMax = HudPalette.dimRgba(night, 1.0);
                Matcher alphaMatch = Pattern.compile("rgba\\([^,]+,[^,]+,[^,]+,\\s*([0-9.]+)\\)").matcher(dimMax);
                assertTrue(alphaMatch.matches(), dimMax);
                double alpha = Double.parseDouble(alphaMatch.group(1));
                assertEquals(night ? 0.48 : 0.34, alpha, 1e-3);
            }
        } finally {
            setNight(prevNight);
            doc.disposeLifecycle();
            AisysConfig.SPEC.setConfig(null);
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    @Test
    void outwardWingChoreographyUniformPinScaleAndSmoothComposer(@TempDir Path temp) throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);

        Document doc = loadOverlay("test/slate-choreo.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));
            setField(hud, "pickViewportWidth", 1280.0);
            setField(hud, "pickViewportHeight", 720.0);
            setField(hud, "pickWidth", 250.0);
            setField(hud, "pickHeight", 355.0);
            setField(hud, "pickLeft", 1018.0);
            setField(hud, "pick", HudAvatar.Pick.UP);
            setField(hud, "pickFrom", HudAvatar.restPose());
            setField(hud, "pickTo", new double[]{-400.0, -200.0, 1.0, 1.0});

            Method drawPick = HudAvatar.class.getDeclaredMethod("drawPick", Document.class, Element.class, double.class);
            drawPick.setAccessible(true);
            Element pin = doc.getElementById("hudPin");
            Element rightWing = doc.getElementById("deckRightWing");
            Element leftWing = doc.getElementById("noticeList");
            Element compose = doc.getElementById("hudCompose");

            // Beat 1 (u = 0.12): ONLY Right Wing is visible and enters Right -> Left (+X -> 0).
            drawPick.invoke(hud, doc, pin, 0.12);
            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            assertEquals("none", pin.getInlineStylePropertyValue("display"));
            assertEquals("none", compose.getInlineStylePropertyValue("display"));
            assertEquals("none", leftWing.getInlineStylePropertyValue("display"));
            double rDx1 = parseTranslateX(rightWing.getInlineStylePropertyValue("transform"));
            assertTrue(rDx1 > 0.0, "Right Wing must enter Right -> Left (+X -> 0): " + rDx1);

            // Beat 2 (u = 0.34): Right + Center (#hudPin & #hudCompose) are visible, Left Wing still hidden.
            drawPick.invoke(hud, doc, pin, 0.34);
            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            assertEquals("flex", pin.getInlineStylePropertyValue("display"));
            assertEquals("flex", compose.getInlineStylePropertyValue("display"));
            assertEquals("none", leftWing.getInlineStylePropertyValue("display"));
            double rDx2 = parseTranslateX(rightWing.getInlineStylePropertyValue("transform"));
            assertTrue(rDx2 > 0.0 && rDx2 < rDx1, "Right Wing continues gliding Left: " + rDx2);
            double pinDx2 = parseTranslatePairX(pin.getInlineStylePropertyValue("transform"));
            assertTrue(pinDx2 > 0.0, "Center #hudPin must enter Right -> Left (+X -> 0): " + pinDx2);
            double compDx2 = parseTranslatePairX(compose.getInlineStylePropertyValue("transform"));
            assertTrue(compDx2 > 0.0, "Composer must enter Right -> Left (+X -> 0): " + compDx2);

            // Beat 3 (u = 0.65): Right + Center + Left Wing are all visible, every panel moving Right -> Left (+X -> 0).
            drawPick.invoke(hud, doc, pin, 0.65);

            String pinTf = pin.getInlineStylePropertyValue("transform");
            Matcher scaleM = Pattern.compile("scale\\(([0-9.]+),\\s*([0-9.]+)\\)").matcher(pinTf);
            assertTrue(scaleM.find(), "uniform scale expected: " + pinTf);
            assertEquals(Double.parseDouble(scaleM.group(1)), Double.parseDouble(scaleM.group(2)), 1e-4,
                    "X and Y scale must be equal so text never squashes");
            double pinDx3 = parseTranslatePairX(pinTf);
            assertTrue(pinDx3 > 0.0 && pinDx3 < pinDx2, "Center #hudPin glides Left towards 0: " + pinDx3);

            assertEquals("flex", leftWing.getInlineStylePropertyValue("display"));
            assertEquals("1", leftWing.getInlineStylePropertyValue("opacity"));
            double lDx3 = parseTranslateX(leftWing.getInlineStylePropertyValue("transform"));
            assertTrue(lDx3 > 0.0, "Left Wing must enter Right -> Left (+X -> 0): " + lDx3);

            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            assertEquals("1", rightWing.getInlineStylePropertyValue("opacity"));
            assertEquals("none", rightWing.getInlineStylePropertyValue("transform"), "Right Wing settled by u=0.65");

            assertEquals("flex", compose.getInlineStylePropertyValue("display"));
            assertEquals("1", compose.getInlineStylePropertyValue("opacity"));
            double compDx3 = parseTranslatePairX(compose.getInlineStylePropertyValue("transform"));
            assertTrue(compDx3 > 0.0 && compDx3 < compDx2, "Composer glides Left towards 0: " + compDx3);

            // Settled (u = 1.0): all three panels + composer visible and settled at transform: none.
            drawPick.invoke(hud, doc, pin, 1.0);
            assertEquals("none", rightWing.getInlineStylePropertyValue("transform"));
            assertEquals("none", pin.getInlineStylePropertyValue("transform"));
            assertEquals("none", compose.getInlineStylePropertyValue("transform"));
            assertEquals("none", leftWing.getInlineStylePropertyValue("transform"));

            Element dim = doc.getElementById("hudDim");
            assertEquals("1", dim.getInlineStylePropertyValue("opacity"));
            assertNotEquals(HudPalette.current().dimRgba(0.0), dim.getInlineStylePropertyValue("background"));

            // Explicit DOM paint order: #hudDim < #hud < #hudSubtitle < #hudChip < #hudEditBar < #hudPin < #noticeList < #hudCompose < #deckRightWing < #noticeToast < #nbStage
            String html = Files.readString(OVERLAY, StandardCharsets.UTF_8);
            int idxDim = html.indexOf("id=\"hudDim\"");
            int idxHud = html.indexOf("id=\"hud\"");
            int idxSub = html.indexOf("id=\"hudSubtitle\"");
            int idxChip = html.indexOf("id=\"hudChip\"");
            int idxEdit = html.indexOf("id=\"hudEditBar\"");
            int idxPin = html.indexOf("id=\"hudPin\"");
            int idxLeft = html.indexOf("id=\"noticeList\"");
            int idxComp = html.indexOf("id=\"hudCompose\"");
            int idxRight = html.indexOf("id=\"deckRightWing\"");
            int idxToast = html.indexOf("id=\"noticeToast\"");
            int idxStage = html.indexOf("id=\"nbStage\"");
            assertTrue(idxDim > 0 && idxDim < idxHud && idxHud < idxSub && idxSub < idxChip
                    && idxChip < idxEdit && idxEdit < idxPin && idxPin < idxLeft
                    && idxLeft < idxComp && idxComp < idxRight && idxRight < idxToast
                    && idxToast < idxStage,
                    "DOM paint order must place #noticeList after #hudPin and keep #nbStage on top");
        } finally {
            doc.disposeLifecycle();
            AisysConfig.SPEC.setConfig(null);
            NoticeFeed.reset();
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    @Test
    void symmetricalRetractWaveMovesLeftCenterRightIntoRightNeighbor(@TempDir Path temp) throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);

        Document doc = loadOverlay("test/slate-retract.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));
            setField(hud, "pickViewportWidth", 1280.0);
            setField(hud, "pickViewportHeight", 720.0);
            setField(hud, "pickWidth", 250.0);
            setField(hud, "pickHeight", 355.0);
            setField(hud, "pickLeft", 1018.0);
            setField(hud, "pick", HudAvatar.Pick.DOWN);
            setField(hud, "pickFrom", new double[]{-400.0, -200.0, 1.0, 1.0});
            setField(hud, "pickTo", HudAvatar.restPose());

            Method drawPick = HudAvatar.class.getDeclaredMethod("drawPick", Document.class, Element.class, double.class);
            drawPick.setAccessible(true);
            Element pin = doc.getElementById("hudPin");
            Element rightWing = doc.getElementById("deckRightWing");
            Element leftWing = doc.getElementById("noticeList");
            Element compose = doc.getElementById("hudCompose");

            // Beat 1 (t = 0.12, u = 0.88): all 3 panels visible, Left Wing visibly moving Left -> Right (+dx > 0).
            drawPick.invoke(hud, doc, pin, 0.12);
            assertEquals("flex", leftWing.getInlineStylePropertyValue("display"));
            assertEquals("flex", pin.getInlineStylePropertyValue("display"));
            assertEquals("flex", compose.getInlineStylePropertyValue("display"));
            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            double lDx1 = parseTranslateX(leftWing.getInlineStylePropertyValue("transform"));
            assertTrue(lDx1 > 0.0, "Left Wing must retract Left -> Right (+dx > 0): " + lDx1);

            // Beat 2 (t = 0.60, u = 0.40): Left hidden; Center + Compose visibly gliding Left -> Right (+dx > 0) under Right.
            drawPick.invoke(hud, doc, pin, 0.60);
            assertEquals("none", leftWing.getInlineStylePropertyValue("display"));
            assertEquals("flex", pin.getInlineStylePropertyValue("display"));
            assertEquals("flex", compose.getInlineStylePropertyValue("display"));
            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            double pinDx2 = parseTranslatePairX(pin.getInlineStylePropertyValue("transform"));
            assertTrue(pinDx2 > 0.0, "Center #hudPin must retract Left -> Right (+dx > 0): " + pinDx2);
            double compDx2 = parseTranslatePairX(compose.getInlineStylePropertyValue("transform"));
            assertTrue(compDx2 > 0.0, "Composer must retract Left -> Right (+dx > 0): " + compDx2);

            // Beat 3 (t = 0.82, u = 0.18): Left & Center hidden; Right Wing visibly gliding Left -> Right (+dx > 0).
            drawPick.invoke(hud, doc, pin, 0.82);
            assertEquals("none", leftWing.getInlineStylePropertyValue("display"));
            assertEquals("none", pin.getInlineStylePropertyValue("display"));
            assertEquals("none", compose.getInlineStylePropertyValue("display"));
            assertEquals("flex", rightWing.getInlineStylePropertyValue("display"));
            double rDx3 = parseTranslateX(rightWing.getInlineStylePropertyValue("transform"));
            assertTrue(rDx3 > 0.0, "Right Wing must retract Left -> Right (+dx > 0): " + rDx3);

            // End (t = 1.0, u = 0.0): everything cleanly hides.
            drawPick.invoke(hud, doc, pin, 1.0);
            assertEquals("none", leftWing.getInlineStylePropertyValue("display"));
            assertEquals("none", pin.getInlineStylePropertyValue("display"));
            assertEquals("none", compose.getInlineStylePropertyValue("display"));
            assertEquals("none", rightWing.getInlineStylePropertyValue("display"));
            assertEquals("none", doc.getElementById("hudDim").getInlineStylePropertyValue("display"));
        } finally {
            doc.disposeLifecycle();
            AisysConfig.SPEC.setConfig(null);
            NoticeFeed.reset();
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    private static double parseTranslateX(String transform) {
        Matcher m = Pattern.compile("translateX\\(([-0-9.]+)px\\)").matcher(transform);
        assertTrue(m.find(), "translateX expected in: " + transform);
        return Double.parseDouble(m.group(1));
    }

    private static double parseTranslatePairX(String transform) {
        Matcher m = Pattern.compile("translate\\(([-0-9.]+)px,\\s*[-0-9.]+px\\)").matcher(transform);
        assertTrue(m.find(), "translate(x, y) expected in: " + transform);
        return Double.parseDouble(m.group(1));
    }

    @Test
    void hoverPressAndTabSwitchMicroInteractions() throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        Document doc = loadOverlay("test/slate-micro.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            HudNoticeDock dock = new HudNoticeDock();
            Element row0 = doc.getElementById("noticeRow0");
            row0.setAttribute("data-kind", "CARD");

            dock.hover(doc, "noticeRow0", null);
            assertEquals("translateX(2px)", row0.getInlineStylePropertyValue("transform"));

            dock.hover(doc, "noticeRow0", "noticeRow0");
            assertEquals("translateX(2px) scale(0.975)", row0.getInlineStylePropertyValue("transform"));

            dock.hover(doc, "noticeTabCard", "noticeTabCard");
            assertEquals("translateY(-1px) scale(0.975)", doc.getElementById("noticeTabCard").getInlineStylePropertyValue("transform"));

            assertTrue(dock.runLocal(doc, HudNoticeDock.ACTION_TAB + "CARD"));
            String glideTf = doc.getElementById("noticeRows").getInlineStylePropertyValue("transform");
            assertTrue(glideTf != null && glideTf.startsWith("translateY("), "tab switch triggers Y glide: " + glideTf);

            HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(1280, 720);
            HudCommandDeck.renderRightWing(doc, m, HudCommandDeck.GoalSnapshot.EMPTY, null, List.of(), "btnOpenGoals", "btnOpenGoals");
            assertEquals("translateY(-1px) scale(0.975)", doc.getElementById("btnOpenGoals").getInlineStylePropertyValue("transform"));
        } finally {
            doc.disposeLifecycle();
            NoticeFeed.reset();
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    @Test
    void dayModeEliminatesDarkNavyAndWhiteOnIvoryAcrossAllHudSections() throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        boolean prevNight = AisysPageTheme.isNight();
        Document doc = loadOverlay("test/slate-day-parity.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            setNight(false);
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            hud.applyHudTheme(doc);

            HudPalette day = HudPalette.DAY;
            com.minesystem.tasks.Quest quest = new com.minesystem.tasks.Quest("q1", "工业机械零件制作", "", "ai", "");
            com.minesystem.tasks.Step doneStep = new com.minesystem.tasks.Step("s0", com.minesystem.tasks.Step.COLLECT, "", 1, "收集 准备基础工具");
            doneStep.status = com.minesystem.tasks.Step.DONE;
            com.minesystem.tasks.Step curStep = new com.minesystem.tasks.Step("s1", com.minesystem.tasks.Step.COLLECT, "", 25, "收集 采集粗铁矿石并熔炼");
            quest.steps.addAll(List.of(doneStep, curStep));
            com.minesystem.tasks.TaskHudProjection proj = com.minesystem.tasks.TaskHudProjection.from(quest, false);

            Method renderTaskProj = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, com.minesystem.tasks.TaskHudProjection.class);
            renderTaskProj.setAccessible(true);
            renderTaskProj.invoke(hud, doc, proj);

            HudCommandDeck.GoalSnapshot activeGoal = new HudCommandDeck.GoalSnapshot(
                    true, "set1", "工业之路", "第一章", "g1", "制作高炉", "建造高炉冶炼钢锭",
                    1, 4, List.of("经验 x20"),
                    List.of(new HudCommandDeck.RoadmapNode("g1", "制作高炉", HudCommandDeck.NodeState.CURRENT, true)),
                    true);
            HudCommandDeck.renderCornerGoal(doc, activeGoal, 210.0);
            HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(1280, 720);
            HudCommandDeck.renderRightWing(doc, m, activeGoal, proj, List.of("铁锭 x4"), null, null);

            Method renderPool = HudAvatar.class.getDeclaredMethod("renderStaticMessagePool",
                    Document.class, List.class, double.class, boolean.class, HudCommandDeck.DeckMetrics.class);
            renderPool.setAccessible(true);
            renderPool.invoke(hud, doc, List.of(
                    new HudPinData.Message("user", "帮我看看下一步要做什么"),
                    new HudPinData.Message("assistant", "先去采集25个铁矿石再熔炼。")
            ), 250.0, false, m);

            HudNoticeDock dock = new HudNoticeDock();
            dock.applyTheme(doc, day);

            for (String id : new String[]{
                    "pinGoal", "pinTask", "ptRow0", "ptRow1", "ptTx1", "ptC1", "ptField1", "pinTaskTitle",
                    "noticeDock", "noticeLatestPreview", "noticeList", "deckRightWing",
                    "deckGoalRw0", "deckTaskRw0", "pinMessages", "msgText0", "msgText1"}) {
                Element el = doc.getElementById(id);
                assertNotNull(el, id);
                String bg = String.valueOf(el.getInlineStylePropertyValue("background")).toLowerCase(java.util.Locale.ROOT);
                String color = String.valueOf(el.getInlineStylePropertyValue("color")).toLowerCase(java.util.Locale.ROOT);
                assertFalse(bg.contains("30,36,58") || bg.contains("30, 36, 58")
                        || bg.contains("36,42,60") || bg.contains("36, 42, 60")
                        || bg.contains("24,30,44") || bg.contains("24, 30, 44"),
                        id + " leaked night background in Day mode: " + bg);
                assertFalse(color.contains("#ffffff") || color.contains("#eceef6"),
                        id + " leaked night white text in Day mode: " + color);
            }
            assertEquals(day.ink, doc.getElementById("ptRow1").getInlineStylePropertyValue("color"));
            assertEquals(day.sky, doc.getElementById("ptC1").getInlineStylePropertyValue("color"));
            assertEquals(day.rwText, doc.getElementById("deckGoalRw0").getInlineStylePropertyValue("color"));
            assertEquals(day.rwText, doc.getElementById("deckTaskRw0").getInlineStylePropertyValue("color"));
        } finally {
            setNight(prevNight);
            doc.disposeLifecycle();
            NoticeFeed.reset();
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    @Test
    void stateATaskCounterAndStateBMessageTextNeverOverflowPinRightEdge() throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        boolean prevNight = AisysPageTheme.isNight();
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        Element.register(com.sighs.apricityui.element.Svg.TAG_NAME,
                (document, tag) -> new com.sighs.apricityui.element.Svg(document));
        String html = Files.readString(OVERLAY, StandardCharsets.UTF_8);
        String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/tokens.css"),
                StandardCharsets.UTF_8) + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        String path = "test/slate-overflow-check.html";
        HTML.putTemple(path, html);
        Document doc = new Document(path, false);
        try (var context = Document.withContext(doc)) {
            setNight(false);
            doc.applyViewport(false);
            var parsed = HTML.create(doc, path);
            assertNotNull(parsed);
            doc.documentElement = parsed.documentElement();
            doc.head = parsed.head();
            doc.body = parsed.body();
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            com.sighs.apricityui.parser.CSS.readCSS(css, doc.CSSCache, "test://hud-overflow.css", new Size(1280, 720));
            doc.rebuildSelectorIndex();
            doc.documentElement.invalidateStyle();
            doc.body.invalidateStyle();

            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            hud.applyHudTheme(doc);

            // State A: 250px #hudPin with long step text + "0/25" counter.
            Element pin = doc.getElementById("hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setInlineStyleProperty("right", "12px");
            pin.setInlineStyleProperty("bottom", "12px");
            pin.setInlineStyleProperty("width", "250px");

            com.minesystem.tasks.Quest quest = new com.minesystem.tasks.Quest("q1", "工业机械零件制作", "", "ai", "");
            com.minesystem.tasks.Step curStep = new com.minesystem.tasks.Step(
                    "s0", com.minesystem.tasks.Step.COLLECT, "", 25,
                    "收集 采集并熔炼大量粗铁矿石以制作全套精炼工业机械零件");
            quest.steps.add(curStep);
            com.minesystem.tasks.TaskHudProjection proj = com.minesystem.tasks.TaskHudProjection.from(quest, false);
            Method renderTaskProj = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, com.minesystem.tasks.TaskHudProjection.class);
            renderTaskProj.setAccessible(true);
            renderTaskProj.invoke(hud, doc, proj);

            com.minesystem.client.ui.AuiDom.touch(doc.body);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);

            var pinTaskBox = doc.getElementById("pinTask").getBoundingClientRect();
            var ptC0Box = doc.getElementById("ptC0").getBoundingClientRect();
            assertTrue(ptC0Box.width > 0.0, "ptC0 must be laid out");
            assertTrue(ptC0Box.left + ptC0Box.width <= pinTaskBox.left + pinTaskBox.width - 2.0,
                    "ptC0 right (" + (ptC0Box.left + ptC0Box.width) + ") must stay inside pinTask right ("
                            + (pinTaskBox.left + pinTaskBox.width) + ")");

            // State B: deckMode center panel with long message text.
            HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(1280, 720);
            pin.setInlineStyleProperty("width", m.centerW() + "px");
            doc.getElementById("pinTask").setInlineStyleProperty("display", "none");
            doc.getElementById("pinMessages").setInlineStyleProperty("display", "flex");
            Method renderPool = HudAvatar.class.getDeclaredMethod("renderStaticMessagePool",
                    Document.class, List.class, double.class, boolean.class, HudCommandDeck.DeckMetrics.class);
            renderPool.setAccessible(true);
            renderPool.invoke(hud, doc, List.of(
                    new HudPinData.Message("assistant",
                            "这是一段非常长的测试对话消息用来验证在指挥台模式下消息文本不会超出右侧边框导致文字溢出屏幕边缘的情况 0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
            ), m.centerW(), true, m);

            com.minesystem.client.ui.AuiDom.touch(doc.body);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);

            var pinBox = pin.getBoundingClientRect();
            var msgBox = doc.getElementById("msgText0").getBoundingClientRect();
            assertTrue(msgBox.width > 0.0, "msgText0 must be laid out");
            assertTrue(msgBox.left + msgBox.width <= pinBox.left + pinBox.width - 2.0,
                    "msgText0 right (" + (msgBox.left + msgBox.width) + ") must stay inside hudPin right ("
                            + (pinBox.left + pinBox.width) + ")");
        } finally {
            setNight(prevNight);
            doc.disposeLifecycle();
            NoticeFeed.reset();
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    @Test
    void slimCornerHudDayNightParityAndRetiredDeckElementsStayHidden(@TempDir Path temp) throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        boolean prevNight = AisysPageTheme.isNight();
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);
        Document doc = loadOverlay("test/slate-slim-corner-parity.html", 1280, 720);
        try (var context = Document.withContext(doc)) {
            HudAvatar hud = new HudAvatar();
            setField(hud, "document", doc);
            setField(hud, "enabled", true);
            setField(hud, "pinned", true);
            setField(hud, "boundStore", new com.minesystem.chat.ChatStore(temp.resolve("chat").toFile()));

            for (boolean night : new boolean[]{false, true}) {
                setNight(night);
                hud.applyHudTheme(doc);
                HudPalette pal = HudPalette.forTheme(night);
                assertEquals(pal.glass, doc.getElementById("hudPin").getInlineStylePropertyValue("background"));
                assertEquals(pal.glass, doc.getElementById("noticeList").getInlineStylePropertyValue("background"));
                assertEquals(pal.hair, doc.getElementById("noticeList").getInlineStylePropertyValue("border"));
                assertEquals(pal.glass2, doc.getElementById("pinTask").getInlineStylePropertyValue("background"));
            }

            // Both in normal gameplay and while Quick Chat is open, retired deck / corner-chat elements stay hidden
            Method settlePin = HudAvatar.class.getDeclaredMethod("settlePin", Document.class, long.class);
            settlePin.setAccessible(true);
            for (boolean quickChatOpen : new boolean[]{false, true}) {
                HudAvatar.testComposePageOpenOverride = quickChatOpen;
                settlePin.invoke(hud, doc, 1_000L);
                for (String hiddenId : new String[]{
                        "pinMessages", "deckRightWing", "pinDeckRibbon", "pinCornerToggles", "hudDim", "hudCompose"}) {
                    Element el = doc.getElementById(hiddenId);
                    assertNotNull(el, hiddenId);
                    assertEquals("none", el.getInlineStylePropertyValue("display"),
                            hiddenId + " must stay display:none (quickChatOpen=" + quickChatOpen + ")");
                }
            }
        } finally {
            HudAvatar.testComposePageOpenOverride = null;
            setNight(prevNight);
            doc.disposeLifecycle();
            AisysConfig.SPEC.setConfig(null);
            NoticeFeed.reset();
            Size.clearViewportOverride();
            assertFalse(AisysConfig.SPEC.isLoaded(), "config must end unloaded");
        }
    }

    private static void assertCompactShadow(String name, String shadow) {
        Matcher m = Pattern.compile("^0\\s+(\\d+)px\\s+(\\d+)px\\s+rgba\\(").matcher(shadow);
        assertTrue(m.find(), name + " must be a clean vertical outer shadow: " + shadow);
        int offsetY = Integer.parseInt(m.group(1));
        int blur = Integer.parseInt(m.group(2));
        assertTrue(offsetY <= 6, name + " vertical offset must stay compact so shadow aligns with sidebar: " + shadow);
        assertTrue(blur >= 10 && blur <= 20, name + " blur must stay FBO-free (>=10px) and tight (<=20px): " + shadow);
    }
}
