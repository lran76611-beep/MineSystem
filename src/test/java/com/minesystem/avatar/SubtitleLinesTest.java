package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.junit.jupiter.api.Assertions.*;

/** The subtitle is broken into lines by the mod; AUI's wrapping is off (white-space: pre). */
class SubtitleLinesTest {
    /** 16 px a character, as a stand-in for AUI's measurement. */
    private static final ToDoubleFunction<String> WIDTH = run -> 16.0 * run.codePointCount(0, run.length());

    @Test void aSentenceThatFitsStaysOnOneLine() {
        String sentence = "你现在认知里那个叫「系统」的东西，就是我。";
        HudAvatar.SubtitleLines lines = HudAvatar.subtitleLines(sentence, WIDTH, 1000, 14.4);
        assertEquals(sentence, lines.text());
        assertEquals(Math.ceil(16.0 * 21 + 2.0), lines.width(), 1e-9);
    }

    @Test void aLongSentenceSplitsEvenlyAfterPunctuation() {
        String sentence = "我这边正在把整个整合包的路线从头捋一遍——六百多个节点，看得眼睛都花了，后台还在慢慢整理。";
        List<String> lines = HudAvatar.breakSubtitle(sentence, WIDTH, 500);
        assertEquals(2, lines.size(), String.valueOf(lines));
        assertEquals(sentence, String.join("", lines));
        for (String line : lines) assertTrue(WIDTH.applyAsDouble(line) <= 500, line);
        assertTrue("，—".indexOf(lines.get(0).charAt(lines.get(0).length() - 1)) >= 0, "breaks after punctuation: " + lines);
        int a = lines.get(0).length(), b = lines.get(1).length();
        assertTrue(Math.abs(a - b) <= 8, "about even: " + lines);
    }

    @Test void noLineStartsWithClosingPunctuationOrEndsWithAnOpeningBracket() {
        String sentence = "一二三四五六七八九「十一」，二三四五六七八九十一二三四五六七八九十";
        for (double max : new double[] {160, 176, 192, 208, 224}) {
            for (String line : HudAvatar.breakSubtitle(sentence, WIDTH, max)) {
                assertFalse("，。」』）".indexOf(line.charAt(0)) >= 0, "starts with closing punctuation: " + line);
                assertFalse("「『（".indexOf(line.charAt(line.length() - 1)) >= 0, "ends with an opening bracket: " + line);
            }
        }
    }

    @Test void theBoxIsAsWideAsTheWidestLineAndNewlinesAreKept() {
        HudAvatar.SubtitleLines lines = HudAvatar.subtitleLines("短句。\n这一句长一些。", WIDTH, 1000, 14.4);
        assertEquals("短句。\n这一句长一些。", lines.text());
        assertEquals(Math.ceil(16.0 * 7 + 2.0), lines.width(), 1e-9);
        assertEquals(14.4, HudAvatar.subtitleLines("", WIDTH, 1000, 14.4).width(), 1e-9);
    }

    @Test void aRunWithoutPunctuationStillFitsEveryLine() {
        String sentence = "字".repeat(70);
        List<String> lines = HudAvatar.breakSubtitle(sentence, WIDTH, 400);
        assertEquals(3, lines.size());
        for (String line : lines) assertTrue(WIDTH.applyAsDouble(line) <= 400, line);
    }
}
