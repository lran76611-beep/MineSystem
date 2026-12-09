package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudLayoutTest {

    @Test
    void subtitleKeepsItsOwnProportionWhateverTheGuiScale() {
        // A fixed 22% of the viewport: 1440p is a 720 document px viewport at the overlay's 2x.
        assertEquals(159, HudLayout.subtitleBottom(720));
        assertEquals(124, HudLayout.subtitleBottom(560));
        // Inventory HUD+ columns reach about 72 GUI px at GUI 4 on 1440p: 144 document px, under 159.
        assertTrue(HudLayout.subtitleBottom(720) > 72 * 4 / HudLayout.DOCUMENT_SCALE);
        assertEquals(32, HudLayout.subtitleBottom(Double.NaN), "unknown viewport before the first layout");
        assertEquals(32, HudLayout.subtitleBottom(0));
        assertEquals(720.0, HudLayout.subtitleWidth(1280, 9.0), 1e-9);
        assertEquals(0.66 * 640, HudLayout.subtitleWidth(640, 9.0), 1e-9);
        assertAgreesWithPageScale();
    }

    private static void assertAgreesWithPageScale() {
        assertEquals(com.minesystem.client.ui.AisysPageScale.SCALE, HudLayout.DOCUMENT_SCALE);
    }

    @Test
    void progressBarNeverDividesByZeroOrOverflows() {
        assertEquals(0, HudLayout.progressPercent(0, 0));
        assertEquals(33, HudLayout.progressPercent(1, 3));
        assertEquals(100, HudLayout.progressPercent(5, 3));
    }

    @Test
    void playerBubblesGetAnExplicitWidthThatWrapsLongTextInsideThePin() {
        double max = (Math.min(1920 / 2.0 * 0.205, 180) - 2 - 2 * 0.9 * 9) * 0.85;
        double longLine = HudLayout.userBubbleWidth("有没有什么入门引导的任务，能帮我总结一下作为新手应该先做什么", 960);
        assertEquals(max, longLine, 1e-9, "a long line wraps at the reference's 85% of the list");
        double shortLine = HudLayout.userBubbleWidth("好", 960);
        assertTrue(shortLine < longLine, "a short line keeps a compact bubble");
        assertTrue(shortLine >= 2 * 0.9 * 9 + 2 * 0.75 * 9, "never narrower than two glyphs and padding");
        assertTrue(HudLayout.userBubbleWidth("abc", 960) < HudLayout.userBubbleWidth("一二三", 960),
                "Latin text is estimated narrower than CJK");
        assertTrue(HudLayout.userBubbleWidth("x", Double.NaN) > 0);
    }

    @Test
    void subtitleBarWidthAndSentenceCount() {
        assertEquals("100%", HudLayout.progressWidth(1.0));
        assertEquals("50%", HudLayout.progressWidth(0.5));
        assertEquals("0%", HudLayout.progressWidth(-1));
        assertEquals("100%", HudLayout.progressWidth(Double.NaN));
        assertEquals("", HudLayout.sentenceCount(0, 0, false), "a one-line reply has no count");
        assertEquals("1 / 1…", HudLayout.sentenceCount(0, 0, true), "still arriving");
        assertEquals("2 / 5", HudLayout.sentenceCount(1, 3, false));
    }

    @Test
    void theStatusChipWidthEstimateTracksShortAndLongText() {
        double short_ = HudLayout.estimateTextWidth("观测者：…", 7.38);
        double long_ = HudLayout.estimateTextWidth("观测者：查百科：机械动力 洗涤…", 7.38);
        assertTrue(long_ > short_);
        assertEquals(2 * 7.38, HudLayout.estimateTextWidth("一二", 7.38), 1e-9);
        assertEquals(0.0, HudLayout.estimateTextWidth(null, 7.38), 1e-9);
    }

    @Test
    void aResizedPinnedWindowSizesPlayerBubblesToItsOwnWidth() {
        String text = "做一个测试，能不能查询到机械动力的洗涤";
        assertEquals(HudLayout.userBubbleWidth(text, 960),
                HudLayout.userBubbleWidthForPin(text, HudLayout.automaticPinWidth(960)), 1e-9,
                "the automatic window gives the same width as before");
        double narrow = HudLayout.userBubbleWidthForPin(text, 150);
        assertEquals((150 - 2 - 2 * 0.9 * 9) * 0.85, narrow, 1e-9,
                "a narrower window wraps at 85% of its own list");
        assertTrue(HudLayout.userBubbleWidthForPin(text, 400) > narrow,
                "a wider window gives a wider bubble");
        assertTrue(HudLayout.userBubbleWidthForPin(text, Double.NaN) > 0);
    }

    @Test
    void onlyKnownStepTypesGetAVerb() {
        assertEquals("minesystem.hud.task.verb.collect", HudLayout.verbKey("collect"));
        assertNull(HudLayout.verbKey("custom"), "manual steps read as written");
        assertNull(HudLayout.verbKey(null));
    }
}
