package com.minesystem.avatar;

import com.minesystem.client.ui.AisysPageScale;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import com.minesystem.tasks.TaskHudProjection;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.style.Text;
import com.sighs.apricityui.style.StyleScope;
import net.minecraft.locale.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Production overlay layout without a game window, GPU upload or player-backed stores. */
class HudNativeDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private Language previous;

    @BeforeEach
    void setup() {
        Size.clearViewportOverride();
        previous = Language.getInstance();
        Element.register("canvas", (d, t) -> new com.sighs.apricityui.element.Canvas(d));
        Element.register("svg", (d, t) -> new com.sighs.apricityui.element.Svg(d));
    }

    @AfterEach
    void cleanup() {
        Language.inject(previous);
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void dockNoticesDeferActiveAnimationAndRetireReadCards(@org.junit.jupiter.api.io.TempDir Path temp) throws Exception {
        com.minesystem.knowledge.CardStore.init(temp.toFile());
        Document d = overlay(854, 720, "card-lifecycle");
        HudNoticeDock notice = new HudNoticeDock();
        notice.attach();
        try (var context = Document.withContext(d)) {
            var card = new com.minesystem.knowledge.KnowledgeCard();
            card.id = "notice-a";
            card.title = "Notice";
            com.minesystem.knowledge.CardStore.save(card);
            notice.tick(d, "corner-bottom-right", false, false, false, 1000);
            assertTrue(notice.isPlayingForTest());
            notice.tick(d, "corner-bottom-right", false, true, false, 1100);
            assertFalse(notice.isPlayingForTest());
            assertEquals("1", byId(d, "noticeNumCard").getTextContent());
            notice.frame(d, 10000);
            assertFalse(notice.isPlayingForTest());
            notice.tick(d, "corner-bottom-right", false, false, false, 11000);
            assertTrue(notice.isPlayingForTest());
            com.minesystem.knowledge.CardStore.markRead(card.id);
            notice.tick(d, "corner-bottom-right", false, false, false, 11100);
            assertFalse(notice.isPlayingForTest());
            assertFalse(notice.hasTargets());
            card.summary = "Updated";
            com.minesystem.knowledge.CardStore.save(card);
            notice.tick(d, "corner-bottom-right", false, true, false, 12000);
            notice.detach();
            assertFalse(notice.hasTargets());
            notice.attach();
            notice.tick(d, "corner-bottom-right", false, false, false, 13000);
            assertTrue(notice.hasTargets());
            assertFalse(notice.isPlayingForTest(),
                    "reattachment rebuilds the count but cannot replay the old queued event");
        } finally {
            notice.detach();
            d.remove();
        }
    }

    /**
     * Field report 2026-11-15 01:17: with four rows the phone's content is 329 px (as here), yet the hold kept
     * 842 px from a layout seen once, and opening the inventory brought it back for about a second only. The
     * hold now reads the content (the body's foot, which a held min-height does not stretch), learns only a
     * height seen on two ticks, and lets go of anything more than PIN_HOLD_SLACK_PX above the content.
     */
    @Test
    void aWrongHeldPhoneHeightLetsGoAndAOneTickLayoutIsNeverLearned() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        Method hold = HudAvatar.class.getDeclaredMethod("holdPinHeight", Document.class);
        hold.setAccessible(true);
        language("zh_cn");
        try (var client = new PickupClient()) {
            CountingDocument d = client.overlay(1280, 720, "hold-content");
            try (var context = Document.withContext(d)) {
                HudAvatar hud = pickupHud(d, new HudLayoutState.Box(.8281, .2961, .1688, .3879));
                Element pin = byId(d, "hudPin"), list = byId(d, "pinMessages");
                byId(d, "pinBody").setInlineStyleProperty("min-height", "0px");
                render.invoke(hud, d, TaskHudProjection.from(quest("zh_cn"), false));
                commit(d);
                double pw = pin.getBoundingClientRect().width;
                for (int i = 0; i < 4; i++)
                    AuiDom.place(list, HudAvatar.createPinnedMessage(d, "assistant", "观测者",
                            "整理好我再来安排下一步，先找根树枝弄点木头。".repeat(i + 1), pw, i == 3 ? 6 : 3), null);
                AuiDom.childrenChanged(list);
                commit(d);
                for (int tick = 0; tick < 4; tick++) { hold.invoke(hud, d); commit(d); }
                double natural = pin.getBoundingClientRect().height;
                assertTrue(natural > 110 && natural < 450, "natural " + natural);

                // What the field build kept: a frame far taller than its content.
                setHudField(hud, "pinHeldHeight", 842.0);
                pin.setInlineStyleProperty("min-height", "842px");
                commit(d);
                assertTrue(pin.getBoundingClientRect().height > 700, "fixture: the wrong hold is in effect");
                hold.invoke(hud, d);
                commit(d);
                assertEquals(natural, pin.getBoundingClientRect().height, 1.5, "a hold far above the content lets go");

                // A layout seen for one tick only is not learned.
                Element spike = HudAvatar.createPinnedMessage(d, "assistant", "观测者", "很长的一行。".repeat(40), pw, 6);
                AuiDom.place(list, spike, null);
                AuiDom.childrenChanged(list);
                commit(d);
                hold.invoke(hud, d);
                spike.remove();
                AuiDom.childrenChanged(list);
                commit(d);
                for (int tick = 0; tick < 3; tick++) { hold.invoke(hud, d); commit(d); }
                assertEquals(natural, pin.getBoundingClientRect().height, 1.5, "a one-tick layout is never held");

                // Showing the live/planning working line expands the phone; hiding it once done reclaims its height
                // instead of leaving permanent empty space below #pinHome (0.15.222).
                assertTrue(HudAvatar.renderPinWorkingState(d, true, "规划 · 第 2 轮 · 看目标", "· · ·"));
                commit(d);
                for (int tick = 0; tick < 3; tick++) { hold.invoke(hud, d); commit(d); }
                double working = pin.getBoundingClientRect().height;
                assertTrue(working > natural + 5, "the working/planning line adds a row: " + natural + " -> " + working);
                HudAvatar.renderPinWorkingState(d, false, "", "");
                commit(d);
                for (int tick = 0; tick < 3; tick++) { hold.invoke(hud, d); commit(d); }
                assertEquals(natural, pin.getBoundingClientRect().height, 1.5,
                        "hiding the working/planning line must reclaim its height back to natural");
            } finally { d.disposeLifecycle(); }
        }
    }

    /**
     * Regression for 0.15.221: claiming a goal reward hides #noticeLatestPreview (a ~30-45px guide row,
     * smaller than PIN_HOLD_SLACK_PX=48). Without tracking structural row visibility in holdPinHeight /
     * syncPinHoldStructure, #hudPin kept its taller min-height permanently, leaving dead space below #pinHome.
     */
    @Test
    void hidingNoticeLatestPreviewReclaimsSidebarHeightImmediately() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        Method hold = HudAvatar.class.getDeclaredMethod("holdPinHeight", Document.class);
        hold.setAccessible(true);
        Method syncStructure = HudAvatar.class.getDeclaredMethod("syncPinHoldStructure", Document.class);
        syncStructure.setAccessible(true);
        language("zh_cn");
        try (var client = new PickupClient()) {
            CountingDocument d = client.overlay(1280, 720, "preview-reclaim");
            try (var context = Document.withContext(d)) {
                HudAvatar hud = pickupHud(d, new HudLayoutState.Box(.8281, .2961, .1688, .3879));
                Element pin = byId(d, "hudPin");
                Element preview = byId(d, "noticeLatestPreview");
                Element hint = byId(d, "noticeLatestHint");
                Element dock = byId(d, "noticeDock");
                byId(d, "pinBody").setInlineStyleProperty("min-height", "0px");
                byId(d, "pinMessages").setInlineStyleProperty("display", "none");
                dock.setInlineStyleProperty("display", "flex");
                render.invoke(hud, d, TaskHudProjection.from(quest("zh_cn"), false));
                commit(d);
                for (int tick = 0; tick < 4; tick++) { hold.invoke(hud, d); commit(d); }
                double compact = pin.getBoundingClientRect().height;

                // Show the unread goal-reward guide preview row (2 lines: title + hint, typically ~32-44px < 48px slack).
                byId(d, "noticeLatestTag").setTextContent("目标奖励");
                byId(d, "noticeLatestTitle").setTextContent("燧石 ×4 已完成");
                hint.setTextContent("点击打开目标页领取奖励");
                hint.setInlineStyleProperty("display", "block");
                preview.setInlineStyleProperty("display", "flex");
                commit(d);
                for (int tick = 0; tick < 4; tick++) { hold.invoke(hud, d); commit(d); }
                double withPreview = pin.getBoundingClientRect().height;
                assertTrue(withPreview > compact + 12.0,
                        "preview guide row should enlarge phone height: " + compact + " -> " + withPreview);
                assertTrue(withPreview - compact <= HudAvatar.PIN_HOLD_SLACK_PX,
                        "repro condition: preview row height (" + (withPreview - compact)
                                + ") is within PIN_HOLD_SLACK_PX (" + HudAvatar.PIN_HOLD_SLACK_PX + ")");

                // Claiming the reward hides #noticeLatestPreview without touching the tracked quest revision.
                preview.setInlineStyleProperty("display", "none");
                syncStructure.invoke(hud, d);
                commit(d);
                assertEquals(compact, pin.getBoundingClientRect().height, 1.5,
                        "same-tick syncPinHoldStructure must immediately reclaim the hidden preview's height");

                // Subsequent ticks must stay compact rather than re-holding the old height.
                for (int tick = 0; tick < 3; tick++) { hold.invoke(hud, d); commit(d); }
                assertEquals(compact, pin.getBoundingClientRect().height, 1.5,
                        "phone must remain compact after preview disappears");

                // Also verify holdPinHeight itself reclaims height when a preview's second hint line hides.
                preview.setInlineStyleProperty("display", "flex");
                hint.setInlineStyleProperty("display", "block");
                commit(d);
                for (int tick = 0; tick < 4; tick++) { hold.invoke(hud, d); commit(d); }
                double twoLinePreview = pin.getBoundingClientRect().height;
                hint.setInlineStyleProperty("display", "none");
                commit(d);
                hold.invoke(hud, d);
                commit(d);
                double oneLinePreview = pin.getBoundingClientRect().height;
                assertTrue(oneLinePreview < twoLinePreview - 3.0,
                        "hiding preview hint line must also shrink phone height: " + twoLinePreview + " -> " + oneLinePreview);

                // Also verify shrinking #pinTask content (3 steps -> empty state, without changing pinnedTaskRevision)
                // reclaims vertical space immediately once holdPinHeight runs.
                preview.setInlineStyleProperty("display", "none");
                syncStructure.invoke(hud, d);
                commit(d);
                for (int tick = 0; tick < 3; tick++) { hold.invoke(hud, d); commit(d); }
                double fullTaskHeight = pin.getBoundingClientRect().height;
                render.invoke(hud, d, (TaskHudProjection) null);
                commit(d);
                hold.invoke(hud, d);
                commit(d);
                double emptyTaskHeight = pin.getBoundingClientRect().height;
                assertTrue(emptyTaskHeight < fullTaskHeight - 10.0,
                        "shrinking tracked task content must reclaim height even if revision is unchanged: "
                                + fullTaskHeight + " -> " + emptyTaskHeight);
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void taskRowsAndEmptyStateUseTheActualProjectionRenderer() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        for (String locale : new String[]{"en_us", "zh_cn"}) {
            language(locale);
            for (int width : new int[]{360, 640, 960}) {
                Document d = overlay(width, 720, "tasks-" + locale + width);
                try (var context = Document.withContext(d)) {
                    Element pin = byId(d, "hudPin");
                    pin.setInlineStyleProperty("display", "flex");
                    pin.setInlineStyleProperty("right", "12px");
                    pin.setInlineStyleProperty("bottom", "12px");
                    pin.setInlineStyleProperty("width", "216px");
                    HudAvatar hud = new HudAvatar();
                    Quest q = quest(locale);
                    render.invoke(hud, d, TaskHudProjection.from(q, false));
                    commit(d);
                    Element card = byId(d, "pinTask");
                    assertVisible(card);
                    contained(card, pin, "task card within pin at " + width);
                    java.util.List<Element> rows = new java.util.ArrayList<>();
                    for (int i = 0; i < HudAvatar.TASK_ROWS; i++) rows.add(byId(d, "ptRow" + i));
                    // Fixed rows, state written inline: one star of the three is shown per row.
                    String[] states = {"Done", "Now", "Later"};
                    for (int i = 0; i < 3; i++)
                        for (String state : states)
                            assertEquals(state.equals(states[i]) ? "flex" : "none",
                                    byId(d, "ptMk" + i + state).getInlineStylePropertyValue("display"), "row " + i + " " + state);
                    double bottom = Double.NEGATIVE_INFINITY;
                    for (Element row : rows) {
                        assertVisible(row);
                        var rect = row.getBoundingClientRect();
                        assertTrue(rect.top >= bottom - .02, "step rows cannot overlap");
                        contained(row, card, "row in task card");
                        contained(row, pin, "row in visible pin");
                        bottom = rect.top + rect.height;
                    }
                    assertEquals("25%", byId(d, "pinTaskBarFill").getInlineStylePropertyValue("width"));
                    assertVisible(byId(d, "pinTaskMore"));
                    Element first = rows.get(0);
                    render.invoke(hud, d, TaskHudProjection.from(q, false));
                    assertSame(first, byId(d, "ptRow0"), "the rows are fixed in the markup");

                    render.invoke(hud, d, (TaskHudProjection) null);
                    commit(d);
                    assertVisible(card);
                    assertVisible(byId(d, "pinTaskEmpty"));
                    contained(byId(d, "pinTaskEmpty"), pin, "empty state is readable");
                    for (String id : new String[]{"pinTaskTitle", "pinTaskBar", "pinTaskSteps", "pinTaskMore", "pinTaskStatus"})
                        assertEquals("none", byId(d, id).getInlineStylePropertyValue("display"), id);
                    for (int i = 0; i < HudAvatar.TASK_ROWS; i++)
                        assertEquals("none", byId(d, "ptRow" + i).getInlineStylePropertyValue("display"));
                    assertVisible(byId(d, "pinTaskEmptyHint"));

                    q.steps.forEach(s -> s.status = Step.DONE);
                    q.doneAt = 1700000000000L;
                    render.invoke(hud, d, TaskHudProjection.from(q, false));
                    commit(d);
                    assertVisible(byId(d, "pinTaskStatus"));
                    assertEquals(HudPalette.current().glass2, card.getInlineStylePropertyValue("background"),
                            "local completion keeps the ordinary card until the server settles it");
                    String waiting = byId(d, "pinTaskStatus").getTextContent();
                    render.invoke(hud, d, TaskHudProjection.from(q, true));
                    commit(d);
                    assertNotEquals(waiting, byId(d, "pinTaskStatus").getTextContent());
                    assertEquals(HudPalette.current().sageWash, card.getInlineStylePropertyValue("background"),
                            "server-settled completion uses its distinct sage tint");
                    assertEquals("100%", byId(d, "pinTaskBarFill").getInlineStylePropertyValue("width"));
                } finally { d.disposeLifecycle(); }
            }
        }
    }

    @Test
    void subtitleComputesTheYaheiChainAndReferenceFontSize() throws Exception {
        Document d = overlay(960, 540, "font");
        try (var context = Document.withContext(d)) {
            byId(d, "hudSubtitle").setInlineStyleProperty("display", "flex");
            AuiDom.setText(byId(d, "hudSubtitleText"), "A synthetic reply / 测试字幕");
            commit(d);
            Text text = Text.of(byId(d, "hudSubtitleText"));
            assertEquals(14.4, text.fontSize, .01);
            assertTrue(text.fontFamily.contains("Microsoft YaHei"));
            assertTrue(text.fontFamily.contains("Microsoft YaHei UI"));
            assertTrue(text.fontFamily.contains("Noto Sans SC"));
            assertTrue(text.fontFamily.contains("sans-serif"));
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void realDocumentZoomAtGuiTwoThreeFourClearsTheVanillaHud() throws Exception {
        // Headless GUI-mode fallback is given the GUI-sized window, exactly as the base GUI viewport.
        // Real GLFW/window acquisition and rasterized font selection remain live acceptance.
        for (int guiScale : new int[]{2, 3, 4}) {
            Document d = overlay(1920 / guiScale, 1080 / guiScale, "scale-" + guiScale);
            try (var context = Document.withContext(d)) {
                AisysPageScale.apply(d, guiScale);
                d.applyViewport(false);
                assertEquals(AisysPageScale.zoomForGuiScale(guiScale), d.getViewport().zoom(), 1e-6);
                assertEquals(960, d.getViewportSize().width(), 1);
                assertEquals(540, d.getViewportSize().height(), 1);
                d.body.setInlineStyleProperty("width", "960px");
                d.body.setInlineStyleProperty("height", "540px");
                css(d, 960, 540);
                Element subtitle = byId(d, "hudSubtitle");
                subtitle.setInlineStyleProperty("display", "flex");
                int clearance = HudLayout.subtitleBottom(d.getViewportSize().height());
                subtitle.setInlineStyleProperty("bottom", clearance + "px");
                AuiDom.setText(byId(d, "hudSubtitleText"), "A synthetic reply.");
                commit(d);
                var rect = subtitle.getBoundingClientRect();
                assertTrue(rect.height > 0);
                assertTrue(540 - rect.top - rect.height >= clearance - .02, "committed subtitle clears the HUD at GUI " + guiScale);
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void aLineSizedFromItsWholeSentenceStaysOnOneLineWithItsOutline() throws Exception {
        Document d = overlay(1280, 720, "subtitle-one-line");
        try (var context = Document.withContext(d)) {
            Element subtitle = byId(d, "hudSubtitle"), words = byId(d, "hudSubtitleText");
            subtitle.setInlineStyleProperty("display", "flex");
            commit(d);
            assertEquals("none", subtitle.getComputedStyle().get("transform"),
                    "the native stylesheet does not use percentage-translate centering");
            HudAvatar.placeSubtitle(d, subtitle, null, 0.0, null);
            assertEquals("none", subtitle.getInlineStylePropertyValue("transform"));
            assertEquals("280.0px", subtitle.getInlineStylePropertyValue("left"), "explicit left centers by its 80em width");
            AuiDom.setText(words, "铁");
            commit(d);
            double oneLine = words.getBoundingClientRect().height;
            for (String line : new String[]{"天亮之前别乱跑太远，恶地这地方白天晒、晚上冷，路还长。",
                    "铁锭还差两块。熔炉在你身后，燃料不用省。", "Copper ingots: 3 more, then the press.",
                    "你现在看到的我，就是你以为的那个\"系统\"：绑在你身上的那种，你走到哪儿我跟到哪儿。"}) {
                double box = HudAvatar.subtitleTextWidth(line, HudAvatar.SUBTITLE_TEXT_EM * 9.0,
                        HudLayout.subtitleWidth(1280, 9.0) - 3.6 * 9.0 - 2.0);
                words.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.1fpx", box));
                AuiDom.setText(words, line);
                commit(d);
                assertEquals(oneLine, words.getBoundingClientRect().height, .5, "no early break: " + line);
            }
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void idleSubtitleWaveBarsHaveNoNativeMinimumHeight() throws Exception {
        Document d = overlay(960, 540, "subtitle-wave-rest-height");
        try (var context = Document.withContext(d)) {
            byId(d, "hudSubtitle").setInlineStyleProperty("display", "flex");
            Element wave = byId(d, "hudSubtitleWave");
            commit(d);
            assertEquals(HudAvatar.SUBTITLE_BARS, wave.getChildren().size());
            for (Element bar : wave.getChildren())
                assertEquals(0.0, bar.getBoundingClientRect().height, 0.02, "a quiet subtitle has no dotted baseline");

            HudAvatar.paintBars(wave, new HudWave(HudAvatar.SUBTITLE_BARS).kick('铁', 1), 0.0, 23.4);
            commit(d);
            assertTrue(wave.getChildren().stream().anyMatch(bar -> bar.getBoundingClientRect().height > 0.0),
                    "speech still raises the subtitle waveform");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void theTypedLineHoldsItsBoxSoTheCentredSubtitleDoesNotSlide() throws Exception {
        for (int width : new int[]{640, 960}) {
            Document d = overlay(width, 540, "subtitle-typing-" + width);
            try (var context = Document.withContext(d)) {
                Element subtitle = byId(d, "hudSubtitle"), words = byId(d, "hudSubtitleText");
                subtitle.setInlineStyleProperty("display", "flex");
                HudAvatar.placeSubtitle(d, subtitle, new HudLayoutState.Anchor(.5, .2, 1.0));
                AuiDom.setText(byId(d, "hudSubtitleName"), "观察者");
                AuiDom.setText(byId(d, "hudSubtitleCount"), "1 / 2");
                byId(d, "hudSubtitleCount").setInlineStyleProperty("display", "block");
                String line = "铁锭还差两块。熔炉在你身后，燃料不用省。";
                double box = HudAvatar.subtitleTextWidth(line, HudAvatar.SUBTITLE_TEXT_EM * 9.0,
                        HudLayout.subtitleWidth(width, 9.0) - 3.6 * 9.0 - 2.0);
                words.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.1fpx", box));
                double left = Double.NaN;
                for (int typed : new int[]{1, 6, line.length()}) {
                    AuiDom.setText(words, line.substring(0, typed));
                    commit(d);
                    var rect = words.getBoundingClientRect();
                    assertEquals(box, rect.width, .2, "the line box keeps the whole sentence's width");
                    if (Double.isNaN(left)) left = rect.left;
                    assertEquals(left, rect.left, .2, "the first word stays put while the line types");
                }
                assertTextContained(words);
                contained(byId(d, "hudSubtitleCount"), d.body, "the count is on screen");
                // Every bar of the waveform is a real box under the words.
                Element wave = byId(d, "hudSubtitleWave");
                assertEquals(HudAvatar.SUBTITLE_BARS, wave.getChildren().size());
                HudAvatar.paintBars(wave, new HudWave(HudAvatar.SUBTITLE_BARS).kick('铁', 1), 2.0, 23.4);
                commit(d);
                for (Element bar : wave.getChildren()) assertTrue(bar.getBoundingClientRect().height >= 1.9);
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void theNoticeChipsAreARowOfThePhoneAndPickingItUpMovesItsVisibleBox() throws Exception {
        Document d = overlay(960, 540, "pickup");
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(d, pin, null, "right");
            Element dock = byId(d, "noticeDock");
            dock.setInlineStyleProperty("display", "flex");
            byId(d, "noticeCountCard").setInlineStyleProperty("display", "flex");
            AuiDom.setText(byId(d, "noticeNumCard"), "2");
            byId(d, "noticeCountQuest").setInlineStyleProperty("display", "flex");
            AuiDom.setText(byId(d, "noticeNumQuest"), "1");
            commit(d);
            contained(dock, pin, "the chips are inside the phone");
            assertTrue(dock.getBoundingClientRect().top < byId(d, "pinHome").getBoundingClientRect().top,
                    "the chips sit above the home bar");

            var rest = pin.getBoundingClientRect();
            byId(d, "pinComposeSlot").setInlineStyleProperty("display", "block");
            commit(d);
            double width = pin.getOffsetWidth(), height = pin.getOffsetHeight();
            assertEquals(rest.width, width, 0.5, "the offset width is the box at rest");
            double top = 540 - 12 - height, left = 960 - 12 - width;
            pin.setInlineStyleProperty("transform", HudAvatar.heldTransform(left, top, width, height, 960, 540));
            AuiDom.touch(pin);
            commit(d);
            double[] box = HudAvatar.heldBox(width, height, 960, 540);
            var seen = pin.getBoundingClientRect();
            assertEquals(box[0], seen.left, 1.0, "in hand, left");
            assertEquals(box[1], seen.top, 1.0, "in hand, top");
            assertEquals(box[2], seen.width, 1.0, "in hand, scaled width");
            assertEquals(box[3], seen.height, 1.0, "in hand, scaled height");
            contained(byId(d, "pinComposeSlot"), pin, "the message box's slot is inside the phone in hand");
            assertEquals(width, pin.getOffsetWidth(), 0.5, "the transform leaves the layout box alone");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void pickupRestGeometryUsesSavedAndAutomaticLeftAndRightPlacements() throws Exception {
        Document d = overlay(960, 540, "pickup-rest-layouts");
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(byId(d, "pinBody"), false);
            for (String side : new String[]{"left", "right"}) {
                HudLayoutState.Box saved = new HudLayoutState.Box(side.equals("left") ? 0.025 : 0.84,
                        0.12, 0.14, 0.2);
                for (HudLayoutState.Box layout : new HudLayoutState.Box[]{null, saved}) {
                    pin.setInlineStyleProperty("transform", "none");
                    HudAvatar.placePin(d, pin, layout, side);
                    commit(d);
                    Element.DOMRect rest = pin.getBoundingClientRect();
                    assertTrue(rest.width > 0 && rest.height > 0);
                    pin.setInlineStyleProperty("transform", HudAvatar.heldTransform(
                            rest.left, rest.top, rest.width, rest.height, 960, 540));
                    AuiDom.touch(pin);
                    commit(d);
                    double[] expected = HudAvatar.heldBox(rest.width, rest.height, 960, 540);
                    Element.DOMRect actual = pin.getBoundingClientRect();
                    assertEquals(expected[0], actual.left, 1.0, side + " held in the middle, left");
                    assertEquals(expected[1], actual.top, 1.0, side + " raised top");
                    assertEquals(expected[2], actual.width, 1.0, side + " raised width");
                    assertEquals(expected[3], actual.height, 1.0, side + " raised height");
                }
            }
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void theComposeSlotSitsInThePhoneInHandAndHandsOffItsLastRaisedBox() throws Exception {
        Document d = overlay(854, 480, "compose-raised-handoff");
        try (var context = Document.withContext(d)) {
            HudAvatar hud = new HudAvatar();
            attachHudDocument(hud, d);
            Element pin = byId(d, "hudPin"), slot = byId(d, "pinComposeSlot"), box = byId(d, "hudCompose");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(d, pin, null, "right");
            slot.setInlineStyleProperty("display", "block");
            slot.setInlineStyleProperty("width", "30px");
            commit(d);
            Element.DOMRect rest = pin.getBoundingClientRect();
            Element.DOMRect slotAtRest = slot.getBoundingClientRect();

            double[] raised = HudAvatar.heldBox(rest.width, rest.height, 854, 480);
            pin.setInlineStyleProperty("transform", HudAvatar.heldTransform(rest.left, rest.top,
                    rest.width, rest.height, 854, 480));
            AuiDom.touch(pin);
            commit(d);
            Element.DOMRect visualSlot = slot.getBoundingClientRect();
            double scale = raised[2] / rest.width;
            double[] compose = HudAvatar.composeSlotBox(visualSlot.left, visualSlot.top,
                    visualSlot.width, visualSlot.height, scale);
            box.setInlineStyleProperty("font-size", compose[0] + "px");
            box.setInlineStyleProperty("width", compose[1] + "px");
            box.setInlineStyleProperty("left", compose[2] + "px");
            box.setInlineStyleProperty("top", compose[3] + "px");
            box.setInlineStyleProperty("bottom", "auto");
            box.setInlineStyleProperty("display", "flex");
            commit(d);
            contained(box, slot, "composer remains inside a narrow transformed slot");

            setHudField(hud, "pick", HudAvatar.Pick.HELD);
            setHudField(hud, "pickupBox", raised);
            double[] lastVisible = hud.composeBoxFraction();
            assertNotNull(lastVisible);
            box.setInlineStyleProperty("display", "none");
            commit(d);
            assertArrayEquals(lastVisible, hud.composeBoxFraction(), 1e-12,
                    "the page can re-place against the cached phone box after the HUD box is hidden");
            setHudField(hud, "pick", HudAvatar.Pick.REST);
            assertNull(hud.composeBoxFraction(), "the cached raised geometry is not reused at rest");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void holdingAltDefersActiveAndQueuedBannersBeforeProgressAdvances() throws Exception {
        com.minesystem.client.NoticeFeed.reset();
        Document d = overlay(960, 540, "phone-hold-event");
        HudNoticeDock notice = new HudNoticeDock();
        try (var context = Document.withContext(d)) {
            com.minesystem.client.NoticeFeed.heartbeat(true);
            assertTrue(com.minesystem.client.NoticeFeed.quest("hold-active", "Active", "", "quests", "quests"));
            notice.phone(new HudNoticeDock.Phone(708, 100, 240, 420, true, false, 1));
            notice.tick(d, "corner-bottom-right", false, null, false, false, false, 1000L);
            assertTrue(notice.isPlayingForTest());
            assertTrue(com.minesystem.client.NoticeFeed.quest("hold-queued", "Queued", "", "quests", "quests"));
            boolean quiet = HudAvatar.noticeToastDeferred(false, false, true, true);
            assertTrue(quiet, "the key event must defer before the first positive progress");
            assertFalse(HudAvatar.noticeToastDeferred(false, false, true, false), "hidden-phone corner fallback stays usable");
            notice.tick(d, "corner-bottom-right", false, null, quiet, false, false, 1001L);
            assertFalse(notice.isPlayingForTest());
            assertEquals(2, notice.waitingKeys().size(), "active and newly queued notices both survive");
            String source = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
            assertTrue(source.contains("noticeToastDeferred(quiet, false, false, false)"),
                    "with 3-column pickup retired, tickNoticeDock passes non-pickup state");
        } finally {
            notice.detach();
            com.minesystem.client.NoticeFeed.reset();
            d.disposeLifecycle();
        }
    }

    /**
     * 0.15.154: the phone grew a step with each message sent until it filled the screen. Its height hold only
     * ever grew, so one height learned from a wrong layout stayed for good. Landing now drops the hold, and
     * the next rest layout re-baselines it from the phone's own content.
     */
    @Test
    void landingDropsAHeightHeldFromBeforeThePickUp() throws Exception {
        try (var client = new PickupClient()) {
            CountingDocument d = client.overlay(960, 540, "pick-no-ratchet");
            try (var context = Document.withContext(d)) {
                HudAvatar hud = pickupHud(d, new HudLayoutState.Box(.84, .3, .14, .2));
                Element pin = byId(d, "hudPin");
                Method hold = HudAvatar.class.getDeclaredMethod("holdPinHeight", Document.class);
                hold.setAccessible(true);
                hold.invoke(hud, d);
                hold.invoke(hud, d);
                commit(d);
                double rest = pin.getBoundingClientRect().height;
                assertTrue(rest > 0.0 && rest < 400.0, "natural height " + rest);
                long now = 1_000L;
                for (int cycle = 0; cycle < 3; cycle++) {
                    // A height learned from a wrong layout, as the field build kept: far taller than the content.
                    setHudField(hud, "pinHeldHeight", 500.0);
                    pin.setInlineStyleProperty("min-height", "500px");
                    commit(d);
                    setHudField(hud, "mouseMode", true);
                    stepPickup(hud, now, true);
                    assertEquals(HudAvatar.Pick.REST, getHudField(hud, "pick"),
                            "3-column pickup is retired; #hudPin stays at REST");
                    for (int tick = 0; tick < 3; tick++) {
                        hold.invoke(hud, d);
                        commit(d);
                    }
                    double after = pin.getBoundingClientRect().height;
                    assertEquals(rest, after, 1.0, "cycle " + cycle + ": oversized pinHeldHeight drops back to natural height");
                    now += 100;
                }
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void hiddenSavedPhoneNoticesUseItsFittedRestFootEvenWhenHiddenInHand() throws Exception {
        Document d = overlay(640, 540, "hidden-phone-anchor");
        Method phone = HudAvatar.class.getDeclaredMethod("noticePhone", Document.class);
        phone.setAccessible(true);
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            byId(d, "pinBody").setInlineStyleProperty("min-height", "220px");
            for (boolean right : new boolean[]{true, false}) for (double top : new double[]{.12, .8}) {
                HudLayoutState.Box saved = new HudLayoutState.Box(right ? .9 : .02, top, .12, .1);
                HudAvatar hud = hudForPin(saved);
                attachHudDocument(hud, d);
                pin.setInlineStyleProperty("display", "flex");
                pin.setInlineStyleProperty("transform", "none");
                pin.setAttribute("data-raised", "0");
                HudAvatar.placePin(d, pin, saved, right ? "right" : "left");
                commit(d);
                Element.DOMRect rest = pin.getBoundingClientRect();
                phone.invoke(hud, d);
                assertTrue(rest.width > saved.width() * 640, "the minimum header width really expanded this box");
                setHudField(hud, "pick", HudAvatar.Pick.HELD);
                setHudField(hud, "pickupBox", HudAvatar.heldBox(rest.width, rest.height, 640, 540));
                pin.setAttribute("data-raised", "1");
                pin.setInlineStyleProperty("transform", HudAvatar.heldTransform(
                        rest.left, rest.top, rest.width, rest.height, 640, 540));
                pin.setInlineStyleProperty("display", "none");
                commit(d);
                HudNoticeDock.Phone hidden = (HudNoticeDock.Phone) phone.invoke(hud, d);
                assertFalse(hidden.shown());
                assertEquals(rest.left, hidden.left(), .2);
                assertEquals(rest.width, hidden.width(), .2);
                assertEquals(rest.top + rest.height, hidden.top(), .2, "hidden top denotes the original fitted foot");
                assertEquals(right ? 1 : -1, hidden.align());
                assertEquals(saved, ((HudLayoutState) getHudField(hud, "layoutDraft")).pin());
            }
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void hiddenRaisedComposerRecomputesItsSlotAfterViewportResizeWithoutPublishing() throws Exception {
        CountingDocument d = overlayCounting(640, 360, "compose-resize");
        try (var client = new PickupClient(); var context = Document.withContext(d)) {
            HudAvatar hud = new HudAvatar();
            attachHudDocument(hud, d);
            Element pin = byId(d, "hudPin"), slot = byId(d, "pinComposeSlot"), box = byId(d, "hudCompose");
            pin.setInlineStyleProperty("display", "flex");
            slot.setInlineStyleProperty("display", "block");
            HudAvatar.placePin(d, pin, null, "right");
            commit(d);
            Element.DOMRect rest = pin.getBoundingClientRect();
            double[] raised = HudAvatar.heldBox(rest.width, rest.height, 640, 360);
            pin.setInlineStyleProperty("transform", HudAvatar.heldTransform(
                    rest.left, rest.top, rest.width, rest.height, 640, 360));
            commit(d);
            Element.DOMRect before = slot.getBoundingClientRect();
            double[] fitted = HudAvatar.composeSlotBox(before.left, before.top, before.width, before.height, raised[2] / rest.width);
            box.setInlineStyleProperty("font-size", fitted[0] + "px");
            box.setInlineStyleProperty("width", fitted[1] + "px");
            box.setInlineStyleProperty("left", fitted[2] + "px");
            box.setInlineStyleProperty("top", fitted[3] + "px");
            box.setInlineStyleProperty("bottom", "auto");
            box.setInlineStyleProperty("display", "flex");
            commit(d);
            setHudField(hud, "pick", HudAvatar.Pick.HELD);
            setHudField(hud, "pickupBox", raised);
            double[] original = hud.composeBoxFraction();
            assertNotNull(original);
            box.setInlineStyleProperty("display", "none");
            client.resize(d, 800, 500);
            d.resetCallCounts();
            double[] resized = hud.composeBoxFraction();
            assertNotNull(resized);
            assertEquals(0, d.flushCalls);
            assertEquals(0, d.commitCalls);
            Element.DOMRect after = slot.getBoundingClientRect();
            double[] wanted = HudAvatar.composeSlotBox(after.left, after.top, after.width, after.height, 1.0);
            assertEquals(wanted[2], resized[0] * 800, .2);
            assertEquals(wanted[3], resized[1] * 500, .2);
            assertEquals(wanted[1], resized[2] * 800, .2);
            assertEquals(Math.min(after.height, 2.8 * wanted[0]), resized[3] * 500, .2);
            assertNotEquals(original[0], resized[0], 1e-4, "do not stretch the old fractions into the new viewport");
            assertEquals("none", box.getInlineStylePropertyValue("display"));
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void slimCornerSavedPhoneRefitsOnResizeWithoutOpeningComposeOrPublishing() throws Exception {
        try (var client = new PickupClient()) {
            for (boolean right : new boolean[]{false, true}) {
                CountingDocument d = client.overlay(960, 540, "held-resize-" + right);
                try (var context = Document.withContext(d)) {
                    HudLayoutState.Box saved = new HudLayoutState.Box(right ? .84 : .02, .12, .14, .2);
                    HudAvatar hud = pickupHud(d, saved);
                    Element pin = byId(d, "hudPin");
                    stepPickup(hud, 1_000L, true);
                    assertEquals(HudAvatar.Pick.REST, getHudField(hud, "pick"));
                    assertFalse(HudAvatar.composePageOpen());
                    commit(d);
                    String preference = com.minesystem.config.AisysConfig.HUD_LAYOUT.get();
                    long now = 2_000L;
                    for (int[] viewport : new int[][]{{640, 360}, {1280, 720}}) {
                        client.resize(d, viewport[0], viewport[1]);
                        d.resetCallCounts();
                        stepPickup(hud, now, false);
                        assertEquals(0, d.flushCalls);
                        assertEquals(0, d.commitCalls);
                        HudAvatar.placePin(d, pin, saved, right ? "right" : "left");
                        commit(d);
                        Method phone = HudAvatar.class.getDeclaredMethod("noticePhone", Document.class);
                        phone.setAccessible(true);
                        HudNoticeDock.Phone notice = (HudNoticeDock.Phone) phone.invoke(hud, d);
                        assertFalse(notice.raised(), "slim corner HUD stays at rest");
                        contained(pin, d.body, "saved corner phone fits after viewport change");
                        assertEquals(preference, com.minesystem.config.AisysConfig.HUD_LAYOUT.get());
                        now += 300L;
                    }
                } finally { d.disposeLifecycle(); }
            }
        }
    }

    @Test
    void retiredPickupLeavesComposerSlotHiddenAndPhoneAtRest() throws Exception {
        try (var client = new PickupClient()) {
            CountingDocument d = client.overlay(960, 540, "pickup-slot-at-start");
            try (var context = Document.withContext(d)) {
                HudAvatar hud = pickupHud(d, new HudLayoutState.Box(.84, .12, .14, .2));
                byId(d, "pinBody").setInlineStyleProperty("min-height", "0px");
                commit(d);
                Element pin = byId(d, "hudPin"), slot = byId(d, "pinComposeSlot");
                double restHeight = pin.getOffsetHeight();

                d.resetCallCounts();
                stepPickup(hud, 1_000L, false);
                assertEquals(HudAvatar.Pick.REST, getHudField(hud, "pick"));
                assertEquals("none", slot.getComputedStyle().get("display"));
                assertEquals(0, d.flushCalls);
                assertEquals(0, d.commitCalls);

                stepPickup(hud, 1_000L, true);
                assertEquals(HudAvatar.Pick.REST, getHudField(hud, "pick"), "pickup is retired in 0.15.194");
                assertEquals("none", slot.getInlineStylePropertyValue("display"),
                        "retired #pinComposeSlot stays hidden");
                commit(d);
                assertEquals(restHeight, pin.getOffsetHeight(), 0.5);
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void retiredPickupKeepsDimHiddenAndSubtitleVisible() throws Exception {
        try (var client = new PickupClient()) {
            CountingDocument d = client.overlay(960, 540, "pick-reversal");
            try (var context = Document.withContext(d)) {
                HudAvatar hud = pickupHud(d, new HudLayoutState.Box(.84, .12, .14, .2));
                Element pin = byId(d, "hudPin"), dim = byId(d, "hudDim");
                stepPickup(hud, 1_000L, true);
                assertEquals(HudAvatar.Pick.REST, getHudField(hud, "pick"));
                assertEquals("none", dim.getInlineStylePropertyValue("display"));
                assertEquals("none", byId(d, "pinComposeSlot").getInlineStylePropertyValue("display"));
                assertNotEquals("1", pin.getAttribute("data-raised"));
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void phoneBannerRemainsQueuedThroughPickupAndResumesAtLanding() throws Exception {
        com.minesystem.client.NoticeFeed.reset();
        Document d = overlay(960, 540, "phone-banner-retention");
        HudNoticeDock notice = new HudNoticeDock();
        try (var context = Document.withContext(d)) {
            com.minesystem.client.NoticeFeed.heartbeat(true);
            assertTrue(com.minesystem.client.NoticeFeed.quest("pickup-q", "Queued notice", "",
                    "quests", "quests"));
            String key = "n:" + com.minesystem.client.NoticeFeed.items().get(0).serial();

            notice.phone(new HudNoticeDock.Phone(560, 70, 348, 458, true, true, 1));
            notice.tick(d, "corner-bottom-right", false, null,
                    HudAvatar.noticeToastDeferred(false, true), true, false, 10_000L);
            assertEquals("none", byId(d, HudNoticeDock.TOAST_ID).getComputedStyle().get("display"));
            assertEquals(List.of(key), notice.waitingKeys(), "raised-phone notices wait while its list is open");

            notice.phone(new HudNoticeDock.Phone(700, 20, 240, 500, true, false, 1));
            notice.tick(d, "corner-bottom-right", false, null,
                    HudAvatar.noticeToastDeferred(false, true), false, false, 10_100L);
            assertEquals("none", byId(d, HudNoticeDock.TOAST_ID).getComputedStyle().get("display"));
            assertEquals(List.of(key), notice.waitingKeys(), "the reversing motion also retains the item");

            notice.phone(new HudNoticeDock.Phone(708, 100, 240, 420, true, false, 1));
            notice.tick(d, "corner-bottom-right", false, null,
                    HudAvatar.noticeToastDeferred(false, false), false, false, 10_200L);
            assertTrue(notice.isPlayingForTest());
            assertTrue(notice.waitingKeys().isEmpty(), "the queued banner starts once the phone lands");
        } finally {
            notice.detach();
            com.minesystem.client.NoticeFeed.reset();
            d.disposeLifecycle();
        }
    }

    @Test
    void phoneModeNoticeListStaysBesideThePhoneAndInsideAConstrainedViewport() throws Exception {
        com.minesystem.client.NoticeFeed.reset();
        Document d = overlay(360, 220, "notice-list-phone-fit");
        HudNoticeDock notice = new HudNoticeDock();
        try (var context = Document.withContext(d)) {
            com.minesystem.client.NoticeFeed.heartbeat(true);
            for (int i = 0; i < HudNoticeDock.LIST_ROWS; i++)
                assertTrue(com.minesystem.client.NoticeFeed.quest("fit-q" + i, "Notice " + i, "",
                        "quests", "quests"));
            for (boolean right : new boolean[]{true, false}) {
                double left = right ? 164 : 16;
                notice.phone(new HudNoticeDock.Phone(left, 40, 180, 160, true, true, right ? 1 : -1));
                notice.tick(d, "corner-bottom-right", false, null,
                        HudAvatar.noticeToastDeferred(false, true), true, false,
                        right ? 10_000L : 10_100L);
                commit(d);
                Element list = byId(d, HudNoticeDock.LIST_ID);
                assertEquals("flex", list.getInlineStylePropertyValue("display"));
                contained(list, d.body, "the complete list remains in the viewport");
                Element.DOMRect rect = list.getBoundingClientRect();
                assertTrue(rect.width > 0 && rect.height > 0, "Left Wing has a visible box");
                assertTrue(byId(d, HudNoticeDock.ROWS_ID).getChildren().size() >= HudNoticeDock.LIST_ROWS);
                for (int row = 0; row < HudNoticeDock.LIST_ROWS; row++) {
                    Element rowEl = byId(d, HudNoticeDock.ROW_PREFIX + row);
                    if (!"none".equals(rowEl.getInlineStylePropertyValue("display"))) {
                        contained(rowEl, list, "visible notice row fits its list frame");
                    }
                }
            }
        } finally {
            notice.detach();
            com.minesystem.client.NoticeFeed.reset();
            d.disposeLifecycle();
        }
    }

    @Test
    void logRowsStayInsideThePhoneAtTwoLinesAndTheLabelIsOneLine() throws Exception {
        for (int width : new int[]{360, 640, 1280}) {
            Document d = overlay(width, 720, "player-" + width);
            try (var context = Document.withContext(d)) {
                Element pin = byId(d, "hudPin");
                pin.setInlineStyleProperty("display", "flex");
                HudAvatar.placePin(d, pin, null, "right");
                Element list = byId(d, "pinMessages");
        list.setInlineStyleProperty("display", "flex");
                list.setInlineStyleProperty("display", "flex");
                String longText = "这是一段必须在手机终端里最多两行显示的玩家消息。".repeat(5);
                Element longRow = playerRow(d, list, longText, width);
                Element shortRow = playerRow(d, list, "好", width);
                commit(d);
                for (Element row : new Element[]{longRow, shortRow}) {
                    contained(row, list, "log row stays within the list at " + width);
                    contained(row, pin, "log row stays within the phone at " + width);
                    Element text = row.querySelector(".hud-pin-message-text");
                    assertTextContained(text);
                    Element who = row.querySelector(".hud-pin-message-who");
                    assertEquals(1, Text.wrap(who, Text.of(who)).lines().size(), "the label is one line");
                }
                Element longText_ = longRow.querySelector(".hud-pin-message-text");
                int lines = Text.wrap(longText_, Text.of(longText_)).lines().size();
                assertTrue(lines >= 1 && lines <= 2, "a long line is cut to two: " + lines);
                assertTrue(longText_.getTextContent().endsWith("…"));
            } finally { d.disposeLifecycle(); }
        }
    }


    @Test
    void minimumSavedPhoneWidthFitsNativeHeaderAndContentAt640() throws Exception {
        language("en_us");
        for (String side : new String[]{"left", "right"}) {
            Document d = overlay(640, 720, "saved-pin-minimum-" + side);
            try (var context = Document.withContext(d)) {
                double savedLeft = side.equals("right") ? 0.88 : 0.02;
                HudLayoutState.Box saved = new HudLayoutState.Box(savedLeft, 0.1, 0.12, 0.15);
                HudAvatar hud = hudForPin(saved);
                Element pin = byId(d, "hudPin");
                pin.setAttribute("data-side", side);
                pin.setInlineStyleProperty("display", "flex");
                HudAvatar.applyPinFoldState(byId(d, "pinBody"), false);
                HudAvatar.placePin(d, pin, saved, side);
                renderPhoneBar(hud, d);
                commit(d);

                double effectiveWidth = pin.getBoundingClientRect().width;
                assertTrue(effectiveWidth > 640 * HudLayoutState.MIN_PIN_WIDTH,
                        "a minimum saved box widens only its effective native placement to fit the header");
                assertEquals(effectiveWidth, effectivePinWidth(hud, d), .1,
                        "task and log sizing use the effective phone width");
                var initial = pin.getBoundingClientRect();
                if (side.equals("right")) assertEquals(640.0, initial.left + initial.width, .2);
                else assertEquals(640 * savedLeft, initial.left, .2);

                java.util.List<Element> rows = populatePhone(d, hud, effectiveWidth);
                // Reapply the real placement seam after population so all descendants use its final width.
                HudAvatar.placePin(d, pin, saved, side);
                commit(d);

                Element clock = byId(d, "pinClock"), island = byId(d, "pinIsland"), dot = byId(d, "pinDot");
                var clockBox = clock.getBoundingClientRect();
                var islandBox = island.getBoundingClientRect();
                var dotBox = dot.getBoundingClientRect();
                assertTrue(clockBox.left + clockBox.width <= islandBox.left + .2,
                        "the native clock clears the island at the minimum saved width");
                assertTrue(islandBox.left + islandBox.width <= dotBox.left + .2,
                        "the native island clears the busy dot at the minimum saved width");
                contained(clock, pin, "clock remains inside the phone");
                contained(island, pin, "island remains inside the phone");
                contained(dot, pin, "busy dot remains inside the phone");
                contained(byId(d, "pinTask"), pin, "the actual task renderer uses the effective width");
                for (Element row : rows) {
                    contained(row, byId(d, "pinMessages"), "each log row uses the effective width");
                    contained(row, pin, "each log row remains inside the phone");
                    assertTextContained(row.querySelector(".hud-pin-message-text"));
                }
                var phone = pin.getBoundingClientRect();
                assertTrue(phone.left >= -.03 && phone.left + phone.width <= 640.03,
                        "saved placement is clamped inside the viewport on the " + side);
                assertEquals(saved, new HudLayoutState.Box(savedLeft, 0.1, 0.12, 0.15),
                        "the saved layout preference is not rewritten");
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void busyDotGraceEndsAt800msAndFoldOrCoverageInvalidatesIt() throws Exception {
        Document d = overlay(640, 720, "busy-dot-hold");
        try (var context = Document.withContext(d)) {
            HudAvatar hud = hudForPin(new HudLayoutState.Box(.05, .1, .3, .5));
            Element pin = byId(d, "hudPin"), dot = byId(d, "pinDot");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(d, pin, null, "right");

            setHudPhase(hud, HudAvatar.Phase.WORKING);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.WORKING, 1_000L, true);
            commit(d);
            assertEquals(HudPalette.current().sky, dot.getInlineStylePropertyValue("background"));
            assertEquals("ph-busy 0.9s ease-in-out infinite", dot.getInlineStylePropertyValue("animation"));

            setHudPhase(hud, HudAvatar.Phase.IDLE);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 1_799L, true);
            commit(d);
            assertEquals(HudPalette.current().sky, dot.getInlineStylePropertyValue("background"), "799 ms remains held");
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 1_800L, true);
            commit(d);
            assertEquals(HudPalette.current().sage, dot.getInlineStylePropertyValue("background"), "800 ms is idle");
            assertEquals("none", dot.getInlineStylePropertyValue("animation"));

            setHudPhase(hud, HudAvatar.Phase.WORKING);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.WORKING, 2_000L, true);
            setHudPhase(hud, HudAvatar.Phase.IDLE);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 2_100L, false); // folded
            commit(d);
            assertEquals(HudPalette.current().sage, dot.getInlineStylePropertyValue("background"));
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 2_200L, true);
            commit(d);
            assertEquals(HudPalette.current().sage, dot.getInlineStylePropertyValue("background"), "unfold cannot resurrect old work");

            setHudPhase(hud, HudAvatar.Phase.WORKING);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.WORKING, 3_000L, true);
            setHudPhase(hud, HudAvatar.Phase.IDLE);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 3_100L, false); // covered
            commit(d);
            assertEquals(HudPalette.current().sage, dot.getInlineStylePropertyValue("background"));
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 3_200L, true);
            commit(d);
            assertEquals(HudPalette.current().sage, dot.getInlineStylePropertyValue("background"), "uncover cannot resurrect old work");

            setHudPhase(hud, HudAvatar.Phase.WORKING);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.WORKING, 3_300L, true);
            commit(d);
            assertEquals(HudPalette.current().sky, dot.getInlineStylePropertyValue("background"), "eligible new work shows immediately");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void islandPhoneTaskAndLogWidthsStayStableAcrossStatesAt640MinimumSavedWidth() throws Exception {
        language("en_us");
        Document d = overlay(640, 720, "phone-width-state-stability");
        try (var context = Document.withContext(d)) {
            HudLayoutState.Box saved = new HudLayoutState.Box(.88, .1, .12, .15);
            HudAvatar hud = hudForPin(saved);
            Element pin = byId(d, "hudPin");
            pin.setAttribute("data-side", "right");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(byId(d, "pinBody"), false);
            HudAvatar.placePin(d, pin, saved, "right");
            setHudPhase(hud, HudAvatar.Phase.IDLE);
            renderPhoneBarAt(hud, d, HudAvatar.IslandState.IDLE, 1_000L, true);
            commit(d);

            double initialPhoneWidth = pin.getBoundingClientRect().width;
            assertTrue(initialPhoneWidth > 640 * saved.width(), "the speaking reserve widens the minimum saved phone");
            java.util.List<Element> rows = populatePhone(d, hud, initialPhoneWidth);
            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);
            Element task = byId(d, "pinTask"), log = byId(d, "pinMessages");
            double taskWidth = task.getBoundingClientRect().width;
            double logWidth = log.getBoundingClientRect().width;
            double rowWidth = rows.get(0).getBoundingClientRect().width;

            HudAvatar.IslandState[] islands = {HudAvatar.IslandState.IDLE, HudAvatar.IslandState.SPEAKING,
                    HudAvatar.IslandState.WORKING, HudAvatar.IslandState.IDLE};
            HudAvatar.Phase[] phases = {HudAvatar.Phase.IDLE, HudAvatar.Phase.SPEAKING,
                    HudAvatar.Phase.WORKING, HudAvatar.Phase.IDLE};
            for (int i = 0; i < islands.length; i++) {
                setHudPhase(hud, phases[i]);
                renderPhoneBarAt(hud, d, islands[i], 1_100L + i * 100L, true);
                HudAvatar.placePin(d, pin, saved, "right");
                commit(d);
                assertEquals(initialPhoneWidth, pin.getBoundingClientRect().width, .1, "phone state " + islands[i]);
                assertEquals(taskWidth, task.getBoundingClientRect().width, .1, "task width state " + islands[i]);
                assertEquals(logWidth, log.getBoundingClientRect().width, .1, "log width state " + islands[i]);
                assertEquals(rowWidth, rows.get(0).getBoundingClientRect().width, .1, "row width state " + islands[i]);
            }
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void populatedSavedPhoneTopUsesItsLaidOutHeightAndTracksFoldAndResize() throws Exception {
        language("en_us");
        Document d = overlay(640, 720, "saved-pin-populated-top");
        try (var context = Document.withContext(d)) {
            HudLayoutState.Box saved = new HudLayoutState.Box(.05, .8, .12, .15);
            HudAvatar hud = hudForPin(saved);
            Element pin = byId(d, "hudPin"), body = byId(d, "pinBody");
            pin.setAttribute("data-side", "right");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(body, false);
            HudAvatar.placePin(d, pin, saved, "right");
            renderPhoneBar(hud, d);
            java.util.List<Element> rows = populatePhone(d, hud, pin.getBoundingClientRect().width);
            commit(d);

            var oversized = pin.getBoundingClientRect();
            assertTrue(oversized.height > 720 * (1.0 - saved.top()), "the populated task and four two-line rows exceed the saved remaining height");
            assertTrue(oversized.top + oversized.height > 720.0,
                    "the unadjusted saved top would clip the populated phone");
            for (Element row : rows)
                assertEquals(2, Text.wrap(row.querySelector(".hud-pin-message-text"),
                        Text.of(row.querySelector(".hud-pin-message-text"))).lines().size(),
                        "the regression uses four genuinely two-line native log rows");

            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);
            var fitted = pin.getBoundingClientRect();
            assertTrue(fitted.top < 720 * saved.top());
            assertTrue(fitted.top + fitted.height <= 720.03,
                    "the actual laid-out phone height determines its saved top clamp");
            contained(byId(d, "pinTask"), pin, "the task card remains visible after top clamping");
            for (Element row : rows) contained(row, pin, "each populated log row remains visible after top clamping");

            HudAvatar.applyPinFoldState(body, true);
            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);
            assertEquals(720 * saved.top(), pin.getBoundingClientRect().top, .2,
                    "folding the whole body restores the saved top when the short phone fits");
            HudAvatar.applyPinFoldState(body, false);
            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);
            assertTrue(pin.getBoundingClientRect().top < 720 * saved.top(),
                    "unfolding remeasures the populated phone instead of retaining a stale clamp");

            HudLayoutState.Box resized = new HudLayoutState.Box(.05, .8, .3, .15);
            setHudPinLayout(hud, resized);
            HudAvatar.placePin(d, pin, resized, "right");
            commit(d);
            var afterResize = pin.getBoundingClientRect();
            assertEquals(640 * .3, afterResize.width, .2,
                    "a resize above the header minimum keeps its saved width");
            assertTrue(afterResize.left >= 0 && afterResize.left + afterResize.width <= 640.03);
            assertTrue(afterResize.top + afterResize.height <= 720.03,
                    "the resized content is fitted against its new native height");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void tickSettleLeavesPendingWorkAloneButThreeArgumentEventFitCommits() throws Exception {
        CountingDocument d = overlayCounting(640, 720, "pin-settle-commit-boundary");
        try (var context = Document.withContext(d)) {
            HudLayoutState.Box saved = new HudLayoutState.Box(.05, .8, .3, .15);
            Element pin = byId(d, "hudPin");
            pin.setAttribute("data-side", "right");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);

            HudAvatar hud = hudForPin(saved);
            attachHudDocument(hud, d);
            d.resetCallCounts();
            pin.setAttribute("class", "pending-settle-style-recalc");
            AuiDom.touch(pin);
            assertTrue(d.hasPendingRenderState(), "the fixture has render work queued before the per-tick settle");

            settlePinPlacement(hud);

            assertEquals(0, d.flushCalls, "per-tick settling must not flush pending style recalculation");
            assertEquals(0, d.commitCalls, "per-tick settling must not commit render state");
            assertTrue(d.hasPendingRenderState(), "pending render work survives per-tick settling");
            assertTrue(styleScope(d).flushPendingUpdates(),
                    "the class-change style recalc was still pending after settle and its geometry getters");

            pin.setAttribute("class", "pending-event-style-recalc");
            AuiDom.touch(pin);
            d.resetCallCounts();
            HudAvatar.fitPinToViewport(d, pin, saved); // Event-triggered three-argument compatibility path.
            assertEquals(1, d.flushCalls, "event measurement flushes pending style updates before measuring");
            assertEquals(1, d.commitCalls, "event measurement commits pending geometry when required");
            assertFalse(d.hasPendingRenderState(), "the event measurement leaves no queued render work");
            assertFalse(styleScope(d).flushPendingUpdates(), "event measurement drained the pending style recalculation");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void unlaidPhoneIsIgnoredAndSubHalfPixelTopDifferenceDoesNotWrite() throws Exception {
        Document d = overlay(640, 720, "pin-fit-zero-and-subpixel");
        try (var context = Document.withContext(d)) {
            HudLayoutState.Box saved = new HudLayoutState.Box(.05, .8, .3, .15);
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(byId(d, "pinBody"), true);
            HudAvatar.placePin(d, pin, saved, "right");
            commit(d);

            pin.setInlineStyleProperty("top", "575.75px");
            AuiDom.touch(pin);
            commit(d);
            assertTrue(pin.getBoundingClientRect().height > 0.0, "the folded phone has a real native box");
            assertEquals(575.75, pin.getBoundingClientRect().top, .02);
            HudAvatar.fitPinToViewport(d, pin, saved, false);
            assertEquals("575.75px", pin.getInlineStylePropertyValue("top"),
                    "a 0.25px correction is below the write threshold");

            pin.setInlineStyleProperty("display", "none");
            pin.setInlineStyleProperty("top", "123.4px");
            AuiDom.touch(pin);
            commit(d);
            assertEquals(0.0, pin.getBoundingClientRect().height, .001, "display:none has no laid-out height");
            HudAvatar.fitPinToViewport(d, pin, saved, false);
            assertEquals("123.4px", pin.getInlineStylePropertyValue("top"),
                    "an unlaid/zero-height phone does not receive a speculative position");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void tickSettleReclampsSavedLayoutAfterContentFoldAndResize() throws Exception {
        language("en_us");
        Document d = overlay(640, 720, "saved-pin-tick-settle-content-fold-resize");
        try (var context = Document.withContext(d)) {
            HudLayoutState.Box saved = new HudLayoutState.Box(.05, .8, .12, .15);
            HudAvatar hud = hudForPin(saved);
            attachHudDocument(hud, d);
            Element pin = byId(d, "hudPin"), body = byId(d, "pinBody");
            pin.setAttribute("data-side", "right");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.applyPinFoldState(body, false);
            HudAvatar.placePin(d, pin, saved, "right");
            renderPhoneBar(hud, d);
            commit(d);
            double shortHeight = pin.getBoundingClientRect().height;

            java.util.List<Element> rows = populatePhone(d, hud, pin.getBoundingClientRect().width);
            settlePinPlacement(hud); // Geometry queries may already observe the new box without a document commit.
            commit(d);
            assertTrue(pin.getBoundingClientRect().height > shortHeight,
                    "the task and four real log rows increase the phone's measured content height");
            for (Element row : rows)
                assertEquals(2, Text.wrap(row.querySelector(".hud-pin-message-text"),
                        Text.of(row.querySelector(".hud-pin-message-text"))).lines().size());
            settlePinPlacement(hud);
            commit(d);
            assertTrue(pin.getBoundingClientRect().top + pin.getBoundingClientRect().height <= 720.03,
                    "the next tick uses the committed content height to keep the saved phone in view");
            assertTrue(pin.getBoundingClientRect().top < 720 * saved.top());

            HudAvatar.applyPinFoldState(body, true);
            settlePinPlacement(hud);
            commit(d);
            settlePinPlacement(hud);
            commit(d);
            assertEquals(720 * saved.top(), pin.getBoundingClientRect().top, .2,
                    "after the folded height commits, settling restores the saved top");

            HudAvatar.applyPinFoldState(body, false);
            settlePinPlacement(hud);
            commit(d);
            settlePinPlacement(hud);
            commit(d);
            assertTrue(pin.getBoundingClientRect().top + pin.getBoundingClientRect().height <= 720.03,
                    "unfolding reuses the committed expanded height and reclamps on the following tick");

            HudLayoutState.Box resized = new HudLayoutState.Box(.05, .8, .3, .15);
            setHudPinLayout(hud, resized);
            settlePinPlacement(hud);
            commit(d);
            settlePinPlacement(hud);
            commit(d);
            assertEquals(640 * resized.width(), pin.getBoundingClientRect().width, .2,
                    "the resized saved width is applied without replacing its preference");
            assertTrue(pin.getBoundingClientRect().top + pin.getBoundingClientRect().height <= 720.03,
                    "the resized content height also settles within the viewport");
            assertEquals(resized, ((HudLayoutState) getHudField(hud, "layoutDraft")).pin(),
                    "viewport clamping does not rewrite saved layout coordinates or dimensions");
        } finally { d.disposeLifecycle(); }
    }
    @Test
    void scaledSubtitleChipAndExplicitPinUseProductionPlacement() throws Exception {
        for (int width : new int[]{360, 640, 1280}) {
            for (double scale : new double[]{1.0, 1.5, 1.8}) {
                Document d = overlay(width, 720, "layout-" + width + "-" + scale);
                try (var context = Document.withContext(d)) {
                    Element subtitle = byId(d, "hudSubtitle"), chip = byId(d, "hudChip"), pin = byId(d, "hudPin");
                    for (Element widget : new Element[]{subtitle, chip, pin}) widget.setInlineStyleProperty("display", "flex");
                    AuiDom.setText(byId(d, "hudSubtitleName"), "Companion");
                    String said = "测试字幕，完整显示 / A synthetic reply.";
                    Element words = byId(d, "hudSubtitleText");
                    // Use production's explicit line breaks; white-space: pre deliberately disables AUI wrapping.
                    double font = 9.0 * scale;
                    double fontPx = HudAvatar.SUBTITLE_TEXT_EM * font;
                    var lines = HudAvatar.subtitleLines(said, HudAvatar.subtitleMeasure(words, fontPx),
                            HudLayout.subtitleWidth(width, font) - 3.6 * font - 2.0, fontPx);
                    AuiDom.setText(words, lines.text());
                    words.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.1fpx", lines.width()));
                    var anchor = new HudLayoutState.Anchor(.5, .2, scale);
                    var box = new HudLayoutState.Box(.05, .1, .3, .5);
                    var state = new HudLayoutState(anchor, box, null);
                    HudAvatar.placeSubtitle(d, subtitle, anchor);
                    HudAvatar.placePin(d, pin, box, "right");
                    commit(d);
                    double shortWidth = 0.0;
                    for (String value : new String[]{"Listening", "观察者：查百科：机械动力 洗涤…"}) {
                        AuiDom.setText(byId(d, "hudChipText"), value);
                        HudAvatar.placeChip(d, chip, state);
                        commit(d);
                        for (Element widget : new Element[]{subtitle, chip, pin}) {
                            assertVisible(widget);
                            contained(widget, d.body, "custom layout remains in viewport at " + width + "/" + scale);
                        }
                        assertEquals(width * .05, pin.getBoundingClientRect().left, .1);
                        assertEquals(72, pin.getBoundingClientRect().top, .1);
                        assertTrue(pin.getBoundingClientRect().width >= width * .3,
                                "the saved width is an effective minimum when the status bar needs more room");
                        assertTrue(pin.getBoundingClientRect().height < 360, "the phone sizes to its content");
                        var s = subtitle.getBoundingClientRect(); var c = chip.getBoundingClientRect();
                        assertEquals(width / 2.0, s.left + s.width / 2, .1);
                        assertEquals(width / 2.0, c.left + c.width / 2, 2.0,
                                "short and long native chip boxes stay centred at " + width + "/" + scale);
                        assertTrue(c.top + c.height <= s.top - 5, "following chip clears the custom subtitle");
                        assertEquals(List.of(lines.text().split("\n", -1)), Text.wrap(words, Text.of(words)).lines(),
                                "native subtitle lines preserve production's explicit breaks at " + width + "/" + scale);
                        assertTextContained(byId(d, "hudSubtitleText"));
                        assertTextContained(byId(d, "hudChipText"));
                        if (shortWidth == 0.0) shortWidth = c.width;
                        else assertTrue(c.width > shortWidth, "the longer glyph run receives a wider native box");
                    }
                    HudLayoutState.Anchor independent = new HudLayoutState.Anchor(.32, .35, scale);
                    HudAvatar.placeChip(d, chip, new HudLayoutState(anchor, box, independent));
                    commit(d);
                    var independentlyPlaced = chip.getBoundingClientRect();
                    assertEquals(width * .32, independentlyPlaced.left + independentlyPlaced.width / 2.0, 2.0,
                            "a separately saved chip keeps its own centre");
                } finally { d.disposeLifecycle(); }
            }
        }
    }

    @Test
    void phoneAndSubtitleCoexistAndTheLogNeverOverflowsThePhone() throws Exception {
        for (int width : new int[]{360, 640, 960}) {
            Document d = overlay(width, 720, "pin-log-" + width);
            try (var context = Document.withContext(d)) {
                Element pin = byId(d, "hudPin"), subtitle = byId(d, "hudSubtitle");
                HudAvatar.placePin(d, pin, null, "right");
                pin.setInlineStyleProperty("display", "flex");
                subtitle.setInlineStyleProperty("display", "flex");
                AuiDom.setText(byId(d, "hudSubtitleName"), "观察者");
                AuiDom.setText(byId(d, "hudSubtitleText"), "河对岸的山壁上，露着三块。");
                HudAvatar.placeSubtitle(d, subtitle, new HudLayoutState.Anchor(.5, .2, 1.0));
                AuiDom.setText(byId(d, "pinClock"), "21:34");
                AuiDom.setText(byId(d, "pinIslandText"), "观察者");
                Element head = byId(d, "pinHead");
                Element list = byId(d, "pinMessages"), workingRow = byId(d, "pinWorking");
                list.setInlineStyleProperty("display", "flex");
                assertTrue(HudAvatar.renderPinWorkingState(d, true, "查百科", "· ·"));
                double pinWidth = HudLayout.automaticPinWidth(width);
                for (int i = 0; i < HudAvatar.LOG_ROWS; i++) {
                    Element row = HudAvatar.createPinnedMessage(d, i % 2 == 0 ? "user" : "assistant",
                            i % 2 == 0 ? "你" : "观察者", "较早的一行对话 " + i + "，继续阅读。".repeat(i + 1), pinWidth);
                    AuiDom.place(list, row, null);
                }
                AuiDom.childrenChanged(list);
                commit(d);
                assertVisible(pin);
                assertVisible(subtitle);
                assertEquals(21.6, head.getBoundingClientRect().height, .1, "the status bar stays a fixed 2.4rem");
                contained(byId(d, "pinIsland"), pin, "the island sits in the phone at " + width);
                assertEquals("查百科", byId(d, "pinWorkingTag").getTextContent());
                contained(workingRow, pin, "the live tool line is inside the phone");
                assertTrue(list.scrollHeight <= list.getBoundingClientRect().height + 1.0, "the log has nothing to scroll");
                int visibleRows = 0;
                for (Element row : list.getChildren()) {
                    if ("none".equalsIgnoreCase(row.getInlineStylePropertyValue("display"))) continue;
                    contained(row, pin, "every log row is inside the phone at " + width);
                    visibleRows++;
                }
                assertEquals(HudAvatar.LOG_ROWS, visibleRows, "all appended log rows were checked at " + width);
                var phone = pin.getBoundingClientRect();
                assertTrue(phone.top >= 0 && phone.top + phone.height <= 720.01, "the phone stays on screen");

                // The follow window is still held while a screen covers the HUD (the compose page peeks it).
                long now = 100L;
                long held = now + 400L;
                for (long tick = now + 50L; tick <= now + 5_000L; tick += 50L)
                    held = HudAvatar.holdPinFollowWhileCovered(held, true, tick);
                assertEquals(now + 5_400L, held, "a live window is held while a screen covers the HUD");
                assertEquals(0L, HudAvatar.cancelPinFollow(now + 400L), "manual navigation cancels pending follow");

                // The animated dots update within the fixed line, without changing its geometry.
                double workingHeight = workingRow.getBoundingClientRect().height;
                HudAvatar.renderPinWorkingState(d, true, "查百科", "· · ·");
                commit(d);
                assertEquals(workingHeight, workingRow.getBoundingClientRect().height, .1);
            } finally { d.disposeLifecycle(); }
        }
    }

    @Test
    void editorHandlesAndToolbarAreRealNativeHitTargets() throws Exception {
        for (String locale : new String[]{"en_us", "zh_cn"}) {
            language(locale);
            for (int width : new int[]{360, 640, 1280}) {
                Document d = overlay(width, 720, "editor-" + locale + width);
                try (var context = Document.withContext(d)) {
                    for (String id : new String[]{"hudSubtitle", "hudChip", "hudPin"})
                        byId(d, id).setInlineStyleProperty("display", "flex");
                    HudAvatar.placeSubtitle(d, byId(d, "hudSubtitle"), new HudLayoutState.Anchor(.5, .2, 1));
                    HudAvatar.placeChip(d, byId(d, "hudChip"), new HudLayoutState(null, null, new HudLayoutState.Anchor(.5, .4, 1)));
                    HudAvatar.placePin(d, byId(d, "hudPin"), new HudLayoutState.Box(.05, .1, .3, .5), "right");
                    HudAvatar.paintLayoutEditor(d, true);
                    commit(d);
                    for (String id : new String[]{"hudSubtitleHandle", "hudPinHandle", "hudChipHandle",
                            "hudEditBar", "hudEditReset", "hudEditCancel", "hudEditDone"}) {
                        Element target = byId(d, id);
                        assertVisible(target);
                        contained(target, d.body, id + " is reachable at " + width);
                        if (id.startsWith("hudEdit") && !id.equals("hudEditBar")) assertTextContained(target);
                    }
                    HudAvatar.paintLayoutEditor(d, false);
                    commit(d);
                    for (String id : new String[]{"hudSubtitleHandle", "hudPinHandle", "hudChipHandle", "hudEditBar"})
                        assertEquals("none", byId(d, id).getInlineStylePropertyValue("display"));
                } finally { d.disposeLifecycle(); }
            }
        }
    }

    /** A bare client only supplies page/window state; no constructor, game loop, files or native window. */
    private static final class PickupClient implements AutoCloseable {
        private final java.lang.reflect.Field instance;
        private final Object previousClient;

        PickupClient() throws Exception {
            assertFalse(com.minesystem.config.AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
            instance = java.util.Arrays.stream(net.minecraft.client.Minecraft.class.getDeclaredFields())
                    .filter(f -> java.lang.reflect.Modifier.isStatic(f.getModifiers())
                            && f.getType() == net.minecraft.client.Minecraft.class).findFirst().orElseThrow();
            instance.setAccessible(true);
            previousClient = instance.get(null);
            var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object bare = ((sun.misc.Unsafe) field.get(null)).allocateInstance(net.minecraft.client.Minecraft.class);
            var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
            com.minesystem.config.AisysConfig.SPEC.correct(config);
            com.minesystem.config.AisysConfig.SPEC.setConfig(config);
            instance.set(null, bare);
        }

        CountingDocument overlay(int width, int height, String suffix) throws Exception {
            Object bare = instance.get(null);
            instance.set(null, previousClient);
            try { return overlayCounting(width, height, suffix); }
            finally { instance.set(null, bare); }
        }

        void resize(Document d, int width, int height) throws Exception {
            Object bare = instance.get(null);
            instance.set(null, previousClient);
            try { resizeOverlay(d, width, height); }
            finally { instance.set(null, bare); }
        }

        @Override public void close() throws Exception {
            instance.set(null, previousClient);
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            com.minesystem.client.NoticeFeed.reset();
        }
    }

    private static HudAvatar pickupHud(Document d, HudLayoutState.Box saved) throws Exception {
        var state = new HudLayoutState(new HudLayoutState.Anchor(.5, .2, 1.0), saved, null);
        com.minesystem.config.AisysConfig.HUD_LAYOUT.set(state.serialize());
        HudAvatar hud = new HudAvatar();
        attachHudDocument(hud, d);
        setHudField(hud, "enabled", true);
        setHudField(hud, "pinned", true);
        setHudField(hud, "mouseMode", true);
        Element pin = byId(d, "hudPin");
        pin.setInlineStyleProperty("display", "flex");
        byId(d, "pinBody").setInlineStyleProperty("min-height", "120px");
        byId(d, "hudSubtitle").setInlineStyleProperty("display", "flex");
        byId(d, "hudSubtitle").setInlineStyleProperty("width", "120px");
        HudAvatar.placePin(d, pin, saved, saved.left() > .5 ? "right" : "left");
        commit(d);
        return hud;
    }

    private static void stepPickup(HudAvatar hud, long now, boolean fromTick) throws Exception {
        Method step = HudAvatar.class.getDeclaredMethod("stepPickup", long.class, boolean.class);
        step.setAccessible(true);
        step.invoke(hud, now, fromTick);
    }

    private static void resizeOverlay(Document d, int width, int height) {
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        d.applyViewport(false);
        d.body.setInlineStyleProperty("width", width + "px");
        d.body.setInlineStyleProperty("height", height + "px");
        commit(d);
    }

    private static HudAvatar hudForPin(HudLayoutState.Box box) throws Exception {
        HudAvatar hud = new HudAvatar();
        setHudPinLayout(hud, box);
        return hud;
    }

    private static void setHudPinLayout(HudAvatar hud, HudLayoutState.Box box) throws Exception {
        var draft = HudAvatar.class.getDeclaredField("layoutDraft");
        draft.setAccessible(true);
        draft.set(hud, new HudLayoutState(null, box, null));
        var editing = HudAvatar.class.getDeclaredField("layoutEditing");
        editing.setAccessible(true);
        editing.setBoolean(hud, true);
    }

    private static void attachHudDocument(HudAvatar hud, Document d) throws Exception {
        var field = HudAvatar.class.getDeclaredField("document");
        field.setAccessible(true);
        field.set(hud, d);
    }

    private static void setHudField(HudAvatar hud, String name, Object value) throws Exception {
        var field = HudAvatar.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(hud, value);
    }

    private static Object getHudField(HudAvatar hud, String name) throws Exception {
        var field = HudAvatar.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(hud);
    }

    private static StyleScope styleScope(Document d) throws Exception {
        var field = Document.class.getDeclaredField("style");
        field.setAccessible(true);
        return (StyleScope) field.get(d);
    }

    private static void settlePinPlacement(HudAvatar hud) throws Exception {
        Method settle = HudAvatar.class.getDeclaredMethod("settlePinPlacement");
        settle.setAccessible(true);
        settle.invoke(hud);
    }

    private static void setHudPhase(HudAvatar hud, HudAvatar.Phase phase) throws Exception {
        var field = HudAvatar.class.getDeclaredField("phase");
        field.setAccessible(true);
        field.set(hud, phase);
    }

    private static void renderPhoneBarAt(HudAvatar hud, Document d, HudAvatar.IslandState island,
                                         long now, boolean eligible) throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderPhoneBar", Document.class,
                HudAvatar.IslandState.class, long.class, boolean.class);
        render.setAccessible(true);
        render.invoke(hud, d, island, now, eligible);
    }

    private static void renderPhoneBar(HudAvatar hud, Document d) throws Exception {
        // Geometry uses the production renderer without requiring a live Minecraft window.
        renderPhoneBarAt(hud, d, HudAvatar.IslandState.WORKING, 1_000L, true);
    }

    private static double effectivePinWidth(HudAvatar hud, Document d) throws Exception {
        Method width = HudAvatar.class.getDeclaredMethod("pinWidth", Document.class);
        width.setAccessible(true);
        return (double) width.invoke(hud, d);
    }

    private static java.util.List<Element> populatePhone(Document d, HudAvatar hud, double width) throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        render.invoke(hud, d, TaskHudProjection.from(quest("en_us"), false));
        Element list = byId(d, "pinMessages");
        list.setInlineStyleProperty("display", "flex");
        java.util.List<Element> rows = new java.util.ArrayList<>();
        String history = "这是一条在真实手机宽度中需要分成两行显示的历史消息，供布局回归测试使用。".repeat(3);
        for (int i = 0; i < HudAvatar.LOG_ROWS; i++) {
            boolean user = i % 2 == 0;
            Element row = HudAvatar.createPinnedMessage(d, user ? "user" : "assistant",
                    user ? "You" : "Companion", history + i, width);
            AuiDom.place(list, row, null);
            rows.add(row);
        }
        AuiDom.childrenChanged(list);
        return rows;
    }

    private static Element playerRow(Document d, Element list, String text, int width) {
        Element row = HudAvatar.createPinnedMessage(d, "user", text);
        AuiDom.place(list, row, null);
        AuiDom.childrenChanged(list);
        return row;
    }

    private static void assertTextContained(Element element) {
        Text text = Text.of(element);
        var wrapped = Text.wrap(element, text);
        var inner = com.sighs.apricityui.layout.Box.of(element).innerSize();
        StringBuilder all = new StringBuilder();
        for (String line : wrapped.lines()) {
            assertTrue(Text.measureLine(text, line) <= inner.width() + .02,
                    "painted text exceeds the native content box: " + line + " / " + inner.width());
            all.append(line);
        }
        assertEquals(element.getTextContent().replace("\n", ""), all.toString());
        assertTrue(wrapped.lines().size() * text.lineHeight <= inner.height() + .02, "all wrapped lines fit vertically");
    }

    @Test
    void longCurrentStepAndTitleWrapWholeAndTheCountNeverSplits() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        language("zh_cn");
        Document d = overlay(640, 720, "long-step");
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setInlineStyleProperty("right", "12px");
            pin.setInlineStyleProperty("bottom", "12px");
            pin.setInlineStyleProperty("width", "216px");
            HudAvatar hud = new HudAvatar();
            Quest q = new Quest("long-hud", "起步：准备铁源与燧石、圆石、木头各 16", "", "ai", "");
            Step done = new Step("s0", Step.COLLECT, "minecraft:stone", 1, "石头");
            done.status = Step.DONE;
            Step now = new Step("s1", Step.COLLECT, "gtceu:raw_pyrite", 16,
                    "挖粗黄铁矿（FeS₂，前期铁源）；挖完 16 圆石记得先在任务书勾「挖矿」「连锁挖矿」");
            Step later = new Step("s2", Step.CUSTOM, "", 1, "之后的下一步");
            q.steps.add(done); q.steps.add(now); q.steps.add(later);
            TaskHudProjection projection = TaskHudProjection.from(q, false);
            String fullLabel = projection.steps().get(1).label();
            assertTrue(fullLabel.contains("×16"), "the concrete part survives: " + fullLabel);
            render.invoke(hud, d, TaskHudProjection.from(quest("zh_cn"), false));
            commit(d);
            render.invoke(hud, d, projection);
            commit(d);

            Element title = byId(d, "pinTaskTitle");
            for (int pad = 0; pad < 44; pad++) {
                q.title = "采".repeat(pad) + "准备材料各 16";
                render.invoke(hud, d, TaskHudProjection.from(q, false));
                commit(d);
                var titleLines = Text.wrap(title, Text.of(title)).lines();
                for (int i = 1; i < titleLines.size(); i++) {
                    String a = titleLines.get(i - 1), b = titleLines.get(i);
                    assertFalse(!a.isEmpty() && !b.isEmpty() && Character.isDigit(a.charAt(a.length() - 1))
                            && Character.isDigit(b.charAt(0)), "title count split across lines: " + titleLines);
                }
            }
            render.invoke(hud, d, projection);
            commit(d);

            Element card = byId(d, "pinTask");
            Element tx = byId(d, "ptTx1");
            Text text = Text.of(tx);
            var lines = Text.wrap(tx, text).lines();
            assertTrue(lines.size() >= 3, "fixture wraps to several lines: " + lines);
            assertEquals(tx.getTextContent().replaceAll("\\s+", ""), String.join("", lines).replaceAll("\\s+", ""));
            double needed = lines.size() * text.lineHeight;
            assertTrue(tx.getBoundingClientRect().height + .5 >= needed,
                    "label box " + tx.getBoundingClientRect().height + " shows all " + lines.size() + " lines (" + needed + ")");
            Element row = byId(d, "ptRow1");
            Element next = byId(d, "ptRow2");
            assertTrue(row.getBoundingClientRect().height + .5 >= needed, "row grows with the wrapped label");
            var r = row.getBoundingClientRect();
            assertTrue(next.getBoundingClientRect().top >= r.top + r.height - .02, "the next row starts below the wrapped one");
            contained(row, card, "wrapped row in card");
            contained(next, card, "next row in card");
            contained(card, pin, "card in pin");
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void aStepBecomingCurrentReservesAllItsWrappedLines() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        language("zh_cn");
        Document d = overlay(640, 720, "reserve-lines");
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setInlineStyleProperty("right", "12px");
            pin.setInlineStyleProperty("bottom", "12px");
            pin.setInlineStyleProperty("width", "216px");
            HudAvatar hud = new HudAvatar();
            Quest q = new Quest("reserve-hud", "测试任务", "", "ai", "");
            Step a = new Step("s0", Step.COLLECT, "minecraft:stone", 4, "石头");
            Step b = new Step("s1", Step.COLLECT, "minecraft:dirt", 4, "泥土");
            Step c = new Step("s2", Step.COLLECT, "gtceu:raw_pyrite", 16,
                    "挖粗黄铁矿（FeS₂，前期铁源）；挖完 16 圆石记得先在任务书勾「挖矿」「连锁挖矿」");
            Step e = new Step("s3", Step.CUSTOM, "", 1, "之后");
            a.status = Step.DONE;
            q.steps.add(a); q.steps.add(b); q.steps.add(c); q.steps.add(e);
            render.invoke(hud, d, TaskHudProjection.from(q, false));
            commit(d);
            Element tx = byId(d, "ptTx2");
            assertEquals("0px", tx.getInlineStylePropertyValue("min-height"), "a later row reserves nothing");
            b.status = Step.DONE;
            render.invoke(hud, d, TaskHudProjection.from(q, false));
            commit(d);
            tx = byId(d, "ptTx1");
            String shown = tx.getTextContent();
            int lines = HudAvatar.wrappedLines(shown, Double.parseDouble(tx.getInlineStylePropertyValue("width").replace("px", "")), 0.84 * 9.0);
            assertTrue(lines >= 3, "fixture needs several lines: " + lines);
            double need = lines * HudAvatar.TASK_LABEL_LINE_HEIGHT_PX;
            String min = tx.getInlineStylePropertyValue("min-height");
            assertTrue(min != null && min.endsWith("px") && Double.parseDouble(min.replace("px", "")) >= need - .01,
                    "the current label reserves " + lines + " lines (" + need + "px): " + min);
            assertTrue(byId(d, "ptMini1").getBoundingClientRect().top + .02 >= tx.getBoundingClientRect().top + need,
                    "the progress bar sits below every line");
            contained(byId(d, "ptRow1"), byId(d, "pinTask"), "row in card");
            contained(byId(d, "pinTask"), pin, "card in pin");
            b.status = Step.PENDING;
            render.invoke(hud, d, TaskHudProjection.from(q, false));
            commit(d);
            assertEquals("0px", byId(d, "ptTx2").getInlineStylePropertyValue("min-height"));
        } finally { d.disposeLifecycle(); }
    }

    @Test
    void structuredTaskStepSeparatesDescriptionFromColoredObjectiveAndFtbLocationFields() throws Exception {
        Method render = HudAvatar.class.getDeclaredMethod("renderTaskProjection", Document.class, TaskHudProjection.class);
        render.setAccessible(true);
        language("zh_cn");
        Document d = overlay(640, 720, "structured-step");
        try (var context = Document.withContext(d)) {
            Element pin = byId(d, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            pin.setInlineStyleProperty("right", "12px");
            pin.setInlineStyleProperty("bottom", "12px");
            pin.setInlineStyleProperty("width", "216px");
            HudAvatar hud = new HudAvatar();

            com.minesystem.goals.GoalSet set = new com.minesystem.goals.GoalSet();
            set.id = "cnh";
            set.chapters.add(new com.minesystem.goals.GoalSet.Chapter("ch1", "新地平线", 0));
            com.minesystem.goals.BaseGoal welcome = new com.minesystem.goals.BaseGoal();
            welcome.id = "welcome";
            welcome.title = "欢迎来到CTNH!";
            welcome.chapter = "ch1";
            welcome.ftbQuestId = "1B4FFE71B4C66E14";
            com.minesystem.goals.BaseGoal.Completion check = new com.minesystem.goals.BaseGoal.Completion();
            check.type = Step.FTB_TASK;
            check.target = "5CE79CE60BD5FC4D";
            check.originalType = "checkmark";
            welcome.completions.add(check);
            set.nodes.add(welcome);

            Quest q = new Quest("structured-hud", "第一块安山合金锭", "", "ai", "");
            q.goalSetId = "cnh";
            q.goalId = "welcome";
            q.steps.add(new Step("s0", Step.COLLECT, "minecraft:andesite", 4, "采安山岩×4"));
            q.steps.add(new Step("s1", Step.FTB_TASK, "5CE79CE60BD5FC4D", 1, "点击任务书完成确认"));

            TaskHudProjection proj = TaskHudProjection.fromGoalSet(q, false, id -> "cnh".equals(id) ? set : null);
            render.invoke(hud, d, proj);
            commit(d);

            HudPalette pal = HudPalette.current();
            Element card = byId(d, "pinTask");
            Element tx0 = byId(d, "ptTx0");
            Element c0 = byId(d, "ptC0");
            Element field0 = byId(d, "ptField0");
            assertEquals("采安山岩×4", tx0.getTextContent(), "Line 1 shows clean description without inline target");
            assertFalse(tx0.getTextContent().contains(" · "), "no raw separator clutter on Line 1");
            assertEquals("0/4", c0.getTextContent());
            assertEquals(pal.sky, c0.getInlineStylePropertyValue("color"), "count badge uses sky accent color");
            assertTrue(field0.getTextContent().contains("minecraft:andesite ×4"),
                    "Line 2 shows structured objective field: " + field0.getTextContent());
            assertEquals(pal.sky, field0.getInlineStylePropertyValue("color"), "objective field uses sky accent color");

            Element c1 = byId(d, "ptC1");
            Element field1 = byId(d, "ptField1");
            assertEquals("待确认", c1.getTextContent(), "FTB confirmation step carries confirm badge");
            assertEquals(pal.amberAccentText, c1.getInlineStylePropertyValue("color"), "confirm badge uses amber accent color");
            assertTrue(field1.getTextContent().contains("新地平线") && field1.getTextContent().contains("欢迎来到CTNH!"),
                    "FTB confirmation step carries chapter/quest fixed field: " + field1.getTextContent());
            assertEquals(pal.amberAccentText, field1.getInlineStylePropertyValue("color"), "FTB location uses amber accent color");

            contained(byId(d, "ptRow0"), card, "countable row in card");
            contained(byId(d, "ptRow1"), card, "confirmation row in card");
            contained(card, pin, "card in pin");
        } finally { d.disposeLifecycle(); }
    }

    private static Quest quest(String locale) {
        Quest q = new Quest("synthetic-hud", locale.equals("zh_cn") ? "测试任务" : "Test quest", "", "ai", "");
        for (int i = 0; i < 4; i++) q.steps.add(new Step("s" + i, Step.COLLECT, "minecraft:stone", 8,
                locale.equals("zh_cn") ? "石头" : "Stone"));
        q.steps.get(0).status = Step.DONE;
        q.steps.get(1).progress = 2;
        return q;
    }

    private static Document overlay(int width, int height, String suffix) throws Exception {
        return overlay(width, height, suffix, false);
    }

    private static CountingDocument overlayCounting(int width, int height, String suffix) throws Exception {
        return (CountingDocument) overlay(width, height, suffix, true);
    }

    private static Document overlay(int width, int height, String suffix, boolean countDocumentCalls) throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", Integer.toString(width));
        System.setProperty("aui.test.viewport.height", Integer.toString(height));
        String path = "test/hud79-" + suffix + ".html";
        HTML.putTemple(path, Files.readString(ASSETS.resolve("overlays/avatar.html")));
        Document d = countDocumentCalls ? new CountingDocument(path, false) : new Document(path, false);
        try (var context = Document.withContext(d)) {
            d.applyViewport(false);
            var parsed = HTML.create(d, path);
            d.documentElement = parsed.documentElement(); d.head = parsed.head(); d.body = parsed.body();
            d.body.setInlineStyleProperty("width", width + "px");
            d.body.setInlineStyleProperty("height", height + "px");
            css(d, width, height);
        }
        return d;
    }

    private static void css(Document d, int width, int height) throws Exception {
        String html = Files.readString(ASSETS.resolve("overlays/avatar.html"));
        String css = Files.readString(ASSETS.resolve("aisys/tokens.css"))
                + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        CSS.readCSS(css, d.CSSCache, "test://hud79.css", new Size(width, height));
        d.rebuildSelectorIndex(); d.documentElement.invalidateStyle(); d.body.invalidateStyle();
    }

    private static Element byId(Document d, String id) { return AuiDom.byId(d, id); }
    private static void commit(Document d) {
        AuiDom.touch(d.body); d.flushPendingStyleUpdates(); d.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(d);
    }
    private static void assertVisible(Element e) {
        assertNotEquals("none", e.getInlineStylePropertyValue("display"));
        var r = e.getBoundingClientRect();
        assertTrue(r.width > 0 && r.height > 0, e.getAttribute("id") + " has a visible native box");
    }
    private static void contained(Element e, Element parent, String why) {
        var r = e.getBoundingClientRect(); var p = parent.getBoundingClientRect();
        assertTrue(r.left >= p.left - .03 && r.top >= p.top - .03
                && r.left + r.width <= p.left + p.width + .03 && r.top + r.height <= p.top + p.height + .03,
                why + ": child=" + r.left + "," + r.top + "," + r.width + "," + r.height
                        + " parent=" + p.left + "," + p.top + "," + p.width + "," + p.height);
    }
    private static void language(String locale) throws Exception {
        JsonObject translations = JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/minesystem/lang/" + locale + ".json"))).getAsJsonObject();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) { return translations.has(key) ? translations.get(key).getAsString() : fallback; }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    private static final class CountingDocument extends Document {
        int flushCalls;
        int commitCalls;

        CountingDocument(String path, boolean inWorld) { super(path, inWorld); }

        @Override public void flushPendingStyleUpdates() {
            flushCalls++;
            super.flushPendingStyleUpdates();
        }

        @Override public void commitRenderState() {
            commitCalls++;
            super.commitRenderState();
        }

        void resetCallCounts() {
            flushCalls = 0;
            commitCalls = 0;
        }
    }
}
