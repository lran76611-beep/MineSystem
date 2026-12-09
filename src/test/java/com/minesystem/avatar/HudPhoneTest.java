package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The phone HUD's pure rules (docs/DESIGN_HUD_PHONE.html): subtitle states, typing, waveform, clock, log. */
class HudPhoneTest {

    @Test
    void herLineWinsOverTheToolRowAndNothingShowsBehindAPage() {
        assertEquals(HudAvatar.SubtitleState.SPEAKING, HudAvatar.subtitleState(true, true, false, false));
        assertEquals(HudAvatar.SubtitleState.WORKING, HudAvatar.subtitleState(false, true, false, false));
        assertEquals(HudAvatar.SubtitleState.HIDDEN, HudAvatar.subtitleState(false, false, false, false));
        assertEquals(HudAvatar.SubtitleState.SAMPLE, HudAvatar.subtitleState(false, false, false, true));
        assertEquals(HudAvatar.SubtitleState.HIDDEN, HudAvatar.subtitleState(true, true, true, true));
    }

    @Test
    void gapsBetweenHerSentencesDoNotFlipTheStrip() {
        var S = HudAvatar.SubtitleState.class;
        // Still generating between two sentences: her last line stays rather than the tool row.
        assertEquals(HudAvatar.SubtitleState.SPEAKING, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.WORKING,
                HudAvatar.SubtitleState.SPEAKING, 300, 0, false));
        assertEquals(HudAvatar.SubtitleState.WORKING, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.WORKING,
                HudAvatar.SubtitleState.SPEAKING, HudAvatar.SPEECH_HOLD_MS, 0, false), "a long gap is a real lookup");
        // A moment with nothing (between a tool and her line, or between voice clips) keeps what was there.
        assertEquals(HudAvatar.SubtitleState.WORKING, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.HIDDEN,
                HudAvatar.SubtitleState.WORKING, 5_000, 100, false));
        assertEquals(HudAvatar.SubtitleState.SPEAKING, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.HIDDEN,
                HudAvatar.SubtitleState.SPEAKING, 100, 100, false));
        assertEquals(HudAvatar.SubtitleState.HIDDEN, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.HIDDEN,
                HudAvatar.SubtitleState.SPEAKING, 100, HudAvatar.HIDE_HOLD_MS, false), "then it goes");
        assertEquals(HudAvatar.SubtitleState.HIDDEN, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.HIDDEN,
                HudAvatar.SubtitleState.SPEAKING, 0, 0, true), "never behind a page");
        assertEquals(HudAvatar.SubtitleState.SPEAKING, HudAvatar.holdSubtitleState(HudAvatar.SubtitleState.SPEAKING,
                HudAvatar.SubtitleState.WORKING, 9_000, 9_000, false), "a new line shows at once");
        assertNotNull(S);
    }


    @Test
    void pinWorkingHoldExpiresAt800msAndHardResetClearsAllPresentationCaches() throws Exception {
        assertTrue(HudAvatar.shouldHoldPinWorking(true, 100L, 899L, true), "799 ms remains a transient gap");
        assertFalse(HudAvatar.shouldHoldPinWorking(true, 100L, 900L, true), "800 ms retires the row");
        assertFalse(HudAvatar.shouldHoldPinWorking(true, 100L, 899L, false), "fold/coverage bypasses the hold");

        HudAvatar hud = new HudAvatar();
        setField(hud, "shownPinWorking", "old tool");
        setField(hud, "lastPinWorkingAt", 100L);
        setField(hud, "pinWorkingTag", "obsolete label");
        setField(hud, "pinWorkingDots", "· ·");
        setField(hud, "lastBusyAt", 100L);
        setField(hud, "shownSubtitleState", HudAvatar.SubtitleState.SPEAKING);
        setField(hud, "lastSpeechAt", 100L);
        setField(hud, "lastLiveAt", 100L);

        var reset = HudAvatar.class.getDeclaredMethod("resetTimeline");
        reset.setAccessible(true);
        reset.invoke(hud);

        assertNull(getField(hud, "shownPinWorking"));
        assertEquals(0L, (long) getField(hud, "lastPinWorkingAt"));
        assertEquals("", getField(hud, "pinWorkingTag"));
        assertEquals("", getField(hud, "pinWorkingDots"));
        assertEquals(Long.MIN_VALUE, (long) getField(hud, "lastBusyAt"));
        assertEquals(HudAvatar.SubtitleState.HIDDEN, getField(hud, "shownSubtitleState"));
        assertEquals(0L, (long) getField(hud, "lastSpeechAt"));
        assertEquals(0L, (long) getField(hud, "lastLiveAt"));
        assertFalse(HudAvatar.shouldHoldPinWorking(getField(hud, "shownPinWorking") != null, 100L, 899L, true));
        assertFalse(HudAvatar.busyDotVisible((long) getField(hud, "lastBusyAt"), 899L, true));
    }

    private static void setField(HudAvatar hud, String name, Object value) throws Exception {
        var field = HudAvatar.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(hud, value);
    }

    private static Object getField(HudAvatar hud, String name) throws Exception {
        var field = HudAvatar.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(hud);
    }

    @Test
    void thePerTickSettleNeverCommitsTheOverlay() throws Exception {
        String hud = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/avatar/HudAvatar.java"), java.nio.charset.StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String settle = hud.substring(hud.indexOf("private void settlePinPlacement()"),
                hud.indexOf("\n    }\n", hud.indexOf("private void settlePinPlacement()")));
        // Committing the overlay's render state from the client tick made the whole HUD strobe in game.
        assertTrue(settle.contains("fitPinToViewport(current, pin, layout().pin(), false);"), settle);
        assertFalse(settle.contains("commitRenderState") || settle.contains("flushPendingStyleUpdates"), settle);
    }

    @Test
    void pHidesTheWholePhoneButLayoutAlwaysShowsIt() {
        assertTrue(HudAvatar.phoneVisible(true, false, false));
        assertFalse(HudAvatar.phoneVisible(true, false, true), "hidden with P");
        assertTrue(HudAvatar.phoneVisible(true, true, HudAvatar.pinChatFolded(true, true, false)),
                "laying out shows it even when hidden");
        assertTrue(HudAvatar.phoneVisible(true, false, HudAvatar.pinChatFolded(true, false, true)),
                "the compose page shows the conversation");
    }

    @Test
    void theNewestLogLineGetsMoreRoomThanOlderOnes() {
        assertTrue(HudAvatar.NEWEST_LOG_LINES > HudAvatar.OLDER_LOG_LINES && HudAvatar.OLDER_LOG_LINES >= 2);
        double font = 0.85 * 9.0, width = 150;
        String text = "巫妖塔的箱子还没翻干净——先把剩下的箱子都清完，再下那座中型空心矿山，羽扇多半就在里面。".repeat(2);
        String newest = HudAvatar.clampLines(text, width, font, HudAvatar.NEWEST_LOG_LINES);
        String older = HudAvatar.clampLines(text, width, font, HudAvatar.OLDER_LOG_LINES);
        assertTrue(newest.length() > older.length(), newest + " / " + older);
    }

    @Test
    void theLineTypesFromOneCharacterToAll() {
        assertEquals(1, HudAvatar.revealedCount(20, 0, 16));
        assertEquals(1, HudAvatar.revealedCount(20, -5, 16));
        assertEquals(9, HudAvatar.revealedCount(20, 500, 16));
        assertEquals(20, HudAvatar.revealedCount(20, 60_000, 16));
        assertEquals(0, HudAvatar.revealedCount(0, 500, 16));
    }

    @Test
    void theLineBoxIsSizedFromTheWholeSentenceAndCapped() {
        double font = 12.0;
        double short_ = HudAvatar.subtitleTextWidth("嗯。", font, 400);
        double longer = HudAvatar.subtitleTextWidth("铁锭还差两块。熔炉在你身后。", font, 400);
        assertTrue(short_ < longer);
        assertEquals(400, HudAvatar.subtitleTextWidth("很长".repeat(80), font, 400), 1e-9);
        assertEquals(font, HudAvatar.subtitleTextWidth("", font, 400), 1e-9);
        // Too long for one line: two even lines rather than a full one and a stub.
        String two = "你现在看到的我，就是你以为的那个系统：绑在你身上的那种，你走到哪儿我跟到哪儿。";
        double whole = HudAvatar.subtitleTextWidth(two, font, 10_000);
        double split = HudAvatar.subtitleTextWidth(two, font, whole - 40);
        assertTrue(split < whole * 0.6 && split > whole * 0.5, "about half: " + split + " of " + whole);
    }

    @Test
    void theWaveformIsUnevenDeterministicAndFlatOnPauses() {
        HudWave a = new HudWave(40), b = new HudWave(40);
        double[] first = a.kick('铁', 3);
        assertArrayEqualsWithin(first, b.kick('铁', 3));
        double min = 1, max = 0;
        for (double v : first) {
            assertTrue(v >= 0 && v <= 1, "levels stay in 0..1");
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        assertTrue(max - min > 0.2, "not a flat or even bar: " + min + ".." + max);
        HudWave quiet = new HudWave(40);
        for (double v : quiet.kick('。', 4)) assertTrue(v < 0.25, "punctuation drops the voice");
        for (double v : a.rest()) assertEquals(0.0, v, 0.0);
        assertTrue(HudWave.quiet(' ') && HudWave.quiet('，') && !HudWave.quiet('a') && !HudWave.quiet('铁'));
    }

    @Test
    void theClockReadsTheWorldsTimeOfDay() {
        assertEquals("06:00", HudAvatar.gameClock(0));
        assertEquals("12:00", HudAvatar.gameClock(6000));
        assertEquals("00:00", HudAvatar.gameClock(18000));
        assertEquals("05:30", HudAvatar.gameClock(23500));
        assertEquals("06:00", HudAvatar.gameClock(24000 * 3));
    }

    @Test
    void theLogShowsTheNewestRowsAndTheWheelStepsBack() {
        List<HudPinData.Message> lines = new ArrayList<>();
        for (int i = 0; i < 9; i++) lines.add(new HudPinData.Message(i % 2 == 0 ? "user" : "assistant", "line " + i));
        assertEquals(List.of(lines.get(5), lines.get(6), lines.get(7), lines.get(8)), HudAvatar.logWindow(lines, 4, 0));
        assertEquals(List.of(lines.get(3), lines.get(4), lines.get(5), lines.get(6)), HudAvatar.logWindow(lines, 4, 2));
        assertEquals(lines.subList(0, 4), HudAvatar.logWindow(lines, 4, 99), "never past the oldest line");
        assertEquals(List.of(lines.get(0)), HudAvatar.logWindow(lines.subList(0, 1), 4, 0));
        assertEquals(List.of(), HudAvatar.logWindow(List.of(), 4, 0));
        assertEquals(1, HudAvatar.stepLogOffset(0, 1, 9, 4));
        assertEquals(5, HudAvatar.stepLogOffset(5, 1, 9, 4), "five lines beyond the four shown");
        assertEquals(0, HudAvatar.stepLogOffset(0, -1, 9, 4));
        assertEquals(0, HudAvatar.stepLogOffset(0, 1, 3, 4), "nothing to step through");
    }

    @Test
    void logLinesAreCutToTwoMeasuredLines() {
        double font = 0.85 * 9.0, width = 120;
        assertEquals("嗯。", HudAvatar.clampLines("嗯。", width, font, 2));
        assertEquals("a b", HudAvatar.clampLines("a\n b", width, font, 2), "one flat line");
        String cut = HudAvatar.clampLines("河对岸的山壁上，露着三块铁矿。再往东一点，还有一条很长的峡谷，里面应该有更多。", width, font, 2);
        assertTrue(cut.endsWith("…"), cut);
        assertTrue(HudLayout.estimateTextWidth(cut, font) <= 2 * (width - font) + 1e-9, cut);
        assertEquals("", HudAvatar.clampLines(null, width, font, 2));
        assertTrue(HudAvatar.logTextWidth(216, "观测者 ›", font) < HudAvatar.logTextWidth(216, "你 ›", font));
        assertEquals(36.0, HudAvatar.logTextWidth(10, "你 ›", font), 1e-9);
    }

    @Test
    void theIslandIsAPillWhenIdleAndGrowsForHerNameAndWave() {
        double idle = HudAvatar.islandWidth(HudAvatar.IslandState.IDLE, "");
        double speaking = HudAvatar.islandWidth(HudAvatar.IslandState.SPEAKING, "观测者");
        double working = HudAvatar.islandWidth(HudAvatar.IslandState.WORKING, "查询中…");
        assertEquals(4.6 * 9.0, idle, 1e-9);
        assertTrue(speaking > idle && working >= idle);
        assertTrue(speaking > HudAvatar.islandWidth(HudAvatar.IslandState.WORKING, "观测者"), "the wave needs room");
    }

    @Test
    void thePhoneIsHeldInTheMiddleFillingMostOfTheScreen() {
        double vw = 1280, vh = 720, w = 250, h = 355, left = vw - 12 - w, top = vh - 12 - h;
        HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);
        double[] box = HudAvatar.heldBox(w, h, vw, vh);
        assertEquals(m.xC(), box[0], 1e-9, "Center column xC");
        assertEquals(m.y0(), box[1], 1e-9, "Center column y0");
        assertEquals(m.centerW(), box[2], 1e-9, "Center column width C");
        assertEquals(m.hD(), box[3], 1e-9, "Center column height H_D");
        double[] pose = HudAvatar.heldPose(left, top, w, h, vw, vh);
        assertEquals(m.xC() - left, pose[0], 1e-9);
        assertEquals(m.y0() - top, pose[1], 1e-9);
        assertEquals(1.0, pose[2], 1e-9);
        assertEquals(1.0, pose[3], 1e-9);
        assertEquals("translate(0.0px, 0.0px) scale(1.0000, 1.0000)", HudAvatar.REST_TRANSFORM);
    }

    @Test
    void theWayUpMovesSmoothlyButDrawsTheTextAtAFewSizes() {
        double[] from = HudAvatar.restPose(), to = {-500, -300, 2.375, 1};
        java.util.Set<Double> scales = new java.util.TreeSet<>();
        double lastX = 0;
        for (int i = 0; i <= 60; i++) {
            double[] pose = HudAvatar.pickPose(from, to, i / 60.0);
            assertTrue(pose[0] <= lastX + 1e-9, "it keeps going one way");
            lastX = pose[0];
            assertEquals(0.0, Math.IEEEremainder(pose[2], HudAvatar.PICKUP_SCALE_STEP), 1e-9, "scale on a step: " + pose[2]);
            scales.add(pose[2]);
        }
        assertArrayEqualsWithin(to, HudAvatar.pickPose(from, to, 1.0));
        assertArrayEqualsWithin(from, HudAvatar.pickPose(from, to, 0.0));
        assertTrue(scales.size() <= (2.375 - 1) / HudAvatar.PICKUP_SCALE_STEP + 1.5, "bounded sizes: " + scales);
        assertTrue(HudAvatar.pickEase(0.5) > 0.5, "eases out");
    }

    @Test
    void bannersWaitForTheWholePickUpAndResumeAtRest() {
        assertTrue(HudAvatar.noticeToastDeferred(false, true));
        assertTrue(HudAvatar.noticeToastDeferred(true, false));
        assertFalse(HudAvatar.noticeToastDeferred(false, false), "phone banners resume at rest");
        assertTrue(HudAvatar.noticeToastDeferred(false, false, true, true), "the hold defers before the first leg");
        assertFalse(HudAvatar.noticeToastDeferred(false, false, true, false), "hidden-phone fallback stays usable");
    }

    @Test
    void theOverlayPutsTheNoticeChipsAndTheMessageSlotInThePhone() throws Exception {
        String html = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/assets/apricityui/apricity/overlays/avatar.html"), java.nio.charset.StandardCharsets.UTF_8);
        int pin = html.indexOf("<aside class=\"hud-pin\" id=\"hudPin\">"), end = html.indexOf("</aside>");
        int dock = html.indexOf("id=\"noticeDock\""), slot = html.indexOf("id=\"pinComposeSlot\""),
                home = html.indexOf("id=\"pinHome\"");
        assertTrue(pin < dock && dock < slot && slot < home && home < end, "chips, then the slot, then the home bar");
        int left = html.indexOf("id=\"noticeList\""),
                compose = html.indexOf("id=\"hudCompose\""),
                right = html.indexOf("id=\"deckRightWing\""),
                toast = html.indexOf("id=\"noticeToast\""),
                stage = html.indexOf("id=\"nbStage\"");
        assertTrue(end > 0 && end < left && left < compose && compose < right && right < toast && toast < stage,
                "Paint order: #hudPin < #noticeList < #hudCompose < #deckRightWing < #noticeToast < #nbStage");
        assertTrue(html.indexOf("id=\"hudDim\"") < html.indexOf("id=\"hud\""), "the dim is behind everything");
        assertTrue(html.contains("#hudPin { transform-origin: 0px 0px; }"));
    }

    @Test
    void theBannerDropsUnderTheIslandAndTheListOpensBesideThePhoneInHand() {
        var phone = new HudNoticeDock.Phone(700, 200, 240, 320, true, false, 1);
        double[] banner = HudNoticeDock.bannerBox(phone, 540);
        assertEquals(1.0, banner[3], 0.0, "placed by its top");
        assertEquals(200 + HudNoticeDock.PHONE_HEAD_PX, banner[1], 1e-9, "under the status bar");
        assertTrue(banner[0] >= 700 && banner[0] + banner[2] <= 940, "inside the phone's screen");
        var hidden = new HudNoticeDock.Phone(708, 528, 240, 0, false, false, 1);
        double[] alone = HudNoticeDock.bannerBox(hidden, 540);
        assertEquals(0.0, alone[3], 0.0, "rises from the hidden phone's corner, by its bottom");
        assertEquals(540 - 528 + HudNoticeDock.GAP_PX, alone[1], 1e-9);
        var held = new HudNoticeDock.Phone(322, 54, 307, 432, true, true, 1);
        double[] list = HudNoticeDock.listBox(held, 960, 540);
        double[] deck = HudNoticeDock.deckBox(960, 540);
        assertEquals(deck[3], list[0], 1e-9, "Left Wing starts at X0");
        assertEquals(540 - (deck[4] + deck[1]), list[1], 1e-9, "its foot level with H_D");
        assertEquals(HudNoticeDock.FONT_PX * deck[8], list[2], 1e-9, "font scaled by kB");
        assertTrue(list[0] + list[4] < 322, "Left Wing beside Center Column, not over it");
    }

    @Test
    void slimCornerHudRetiresPickupAndWiresQuickChatCompactNotices() throws Exception {
        String hud = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/avatar/HudAvatar.java"), java.nio.charset.StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String phonePickable = hud.substring(hud.indexOf("private boolean phonePickable()"),
                hud.indexOf("\n    }\n", hud.indexOf("private boolean phonePickable()")));
        assertTrue(phonePickable.contains("return false;"),
                "3-column Command Deck pickup is retired; phonePickable() returns false");
        assertTrue(hud.contains("inline(AuiDom.byId(current, \"pinMessages\"), \"display\", \"none\");"),
                "recent messages live in Quick Chat; #pinMessages stays hidden in the corner HUD");
        assertTrue(hud.contains("noticeDock.renderCompactPopup(current, noticePhone(current), quickChatNoticeOpen);"),
                "Quick Chat click toggles compact corner-beside #noticeList");
        assertTrue(hud.contains("public boolean closeQuickChatNotices()")
                        && hud.contains("public void updateQuickChatHover()")
                        && hud.contains("public boolean handleQuickChatScroll(double delta)"),
                "Quick Chat notice popup interaction hooks are exposed on HudAvatar");
        assertFalse(hud.contains("{\"notice\", HudNoticeDock.DOCK_ID, HudNoticeDock.HANDLE_ID}"),
                "the chips are not a separate widget in the layout editor any more");
        String frame = hud.substring(hud.indexOf("public void frame()"), hud.indexOf("\n    }\n", hud.indexOf("public void frame()")));
        assertFalse(frame.contains("commitRenderState") || frame.contains("flushPendingStyleUpdates"));
        String html = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/assets/apricityui/apricity/overlays/avatar.html"), java.nio.charset.StandardCharsets.UTF_8);
        String dim = html.substring(html.indexOf(".hud-dim {"), html.indexOf("}", html.indexOf(".hud-dim {")));
        assertFalse(dim.contains("gradient"), "the dim is a flat colour: " + dim);
    }

    private static void assertArrayEqualsWithin(double[] expected, double[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], actual[i], 1e-12);
    }
}
