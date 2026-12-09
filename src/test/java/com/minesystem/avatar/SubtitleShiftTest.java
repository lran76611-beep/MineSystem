package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The subtitle's words sit in the middle of the strip, not at the left of a wider line box. */
class SubtitleShiftTest {

    private static final double FONT = HudAvatar.SUBTITLE_TEXT_EM * 9.0;

    @Test
    void aOneLineSentenceIsShiftedByItsWholeOutlineAllowance() {
        String line = "铁锭还差两块。";
        double box = HudAvatar.subtitleTextWidth(line, FONT, 10_000);
        double drawn = HudLayout.estimateTextWidth(line, FONT);
        double shift = HudAvatar.subtitleTextShift(line, FONT, 10_000);
        assertEquals(Math.floor(box - drawn), shift, 1e-9);
        // Centred margin box: the words start (box - drawn) / 2 right of where they did, which is the gap
        // they used to leave on the right.
        assertTrue(shift > 0);
    }

    @Test
    void aSplitSentenceIsCentredByItsLongerLine() {
        String sentence = "天黑了，你脚底下这块草地连棵树都没有，露天地里过夜——要么赶紧垒个土围子把自己塞进去，要么就硬撑到天亮。";
        double max = 600;
        double box = HudAvatar.subtitleTextWidth(sentence, FONT, max);
        double shift = HudAvatar.subtitleTextShift(sentence, FONT, max);
        int total = sentence.codePointCount(0, sentence.length());
        double longest = HudLayout.estimateTextWidth(sentence, FONT) * Math.ceil(total / 2.0) / total;
        assertTrue(box < max, "the sentence is split into even lines");
        assertEquals(Math.floor(box - longest), shift, 1e-9);
        assertTrue(shift < box / 4, "only the unused part of the box moves it");
    }

    @Test
    void nothingToShowMovesNothing() {
        assertEquals(0.0, HudAvatar.subtitleTextShift("", FONT, 400), 1e-9);
        assertEquals(0.0, HudAvatar.subtitleTextShift(null, FONT, 400), 1e-9);
    }

    @Test
    void aMeasuredSentenceThatFitsStaysOnOneLine() {
        // The 0.15.144 case: 41 characters whose per-character guess ran a few pixels over the strip and split
        // the sentence although AUI's own measurement fits it.
        String sentence = "至于正经活儿，路线我这边还在盘，盘完自然给你开单，你先把这一夜糊弄过去，别糊弄到被什么东西叼走。";
        int total = sentence.codePointCount(0, sentence.length());
        double drawn = HudLayout.estimateTextWidth(sentence, FONT);
        double measured = drawn + 2.0 * total;     // AUI's 1px outline: about 2px a character
        double max = measured + 8;                  // fits by a few pixels
        assertTrue(HudAvatar.subtitleTextWidth(sentence, FONT, max) < max, "the per-character guess splits it");
        double box = HudAvatar.subtitleTextWidthMeasured(sentence, measured, FONT, max);
        assertEquals(Math.ceil(measured + 2.0), box, 1e-9);
        double shift = HudAvatar.subtitleTextShiftMeasured(sentence, measured, box, FONT);
        assertEquals(Math.floor(box - drawn), shift, 1e-9);
    }

    @Test
    void aMeasuredSentenceThatDoesNotFitSplitsEvenly() {
        double measured = 1000;
        double box = HudAvatar.subtitleTextWidthMeasured("字".repeat(60), measured, FONT, 688);
        assertTrue(box >= 500 && box < 540, "two even lines with a little slack: " + box);
        assertEquals(FONT, HudAvatar.subtitleTextWidthMeasured("", 0, FONT, 688), 1e-9);
    }

    @Test
    void theNativeWidthAddsCharactersUpOneByOneLikeAuisLineBreaking() {
        // A stand-in for Text.measureLine: 14 px a glyph plus a 2 px outline allowance per measured run.
        java.util.function.ToDoubleFunction<String> measure = run -> 14.0 * run.codePointCount(0, run.length()) + 2.0;
        String sentence = "你现在认知里那个叫「系统」的东西，就是我。";
        int total = sentence.codePointCount(0, sentence.length());
        double summed = HudAvatar.sumOfCodePoints(sentence, measure);
        assertEquals(16.0 * total, summed, 1e-9);
        assertTrue(summed > measure.applyAsDouble(sentence), "one piece counts the outline once and runs short");
        assertEquals(32.0, HudAvatar.sumOfCodePoints("\uD83D\uDE00字", measure), 1e-9, "a surrogate pair is one character");
    }

    @Test
    void aFinalTextThatOnlyAddsATagDoesNotReplayTheLine() {
        assertEquals("", HudAvatar.authoritativeVisibleTail("绑定已经成了。往后的路我陪你走。", "绑定已经成了。往后的路我陪你走。"));
        assertEquals("\n第二句。", HudAvatar.authoritativeVisibleTail("第一句。 ", "第一句。\n第二句。"));
        assertNull(HudAvatar.authoritativeVisibleTail("第一句。", "完全不同的一句。"));
    }
}
