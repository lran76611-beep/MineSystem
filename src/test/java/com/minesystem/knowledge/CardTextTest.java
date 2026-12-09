package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a card's prose is broken up for reading.
 *
 * <p>The first case below is the real field of a real card, copied out of the library unchanged: one
 * 300-character paragraph holding eleven separate facts, which is what a player had to read to find
 * out what TNT costs. Everything after it pins one rule of the layout, and the negatives matter as
 * much as the positives - a break invented inside an id, or a clause painted as a label, would make
 * the card worse rather than better, and neither would look wrong in a screenshot.
 */
class CardTextTest {

    /** The 怎么用 section of the card that prompted this, verbatim. */
    private static final String REAL_PARAGRAPH =
            "TNT：火药×5 + 沙子/红沙类（#minecraft:smelts_to_glass）×4。"
                    + "活木原木：白雏菊把深色橡木原木等原木转化而成。"
                    + "白雏菊本体：花药台里放 4 片白花瓣。"
                    + "花药台：圆石×6 + 任意花瓣（#botania:petals）。"
                    + "盖亚之魂：打盖亚守护者，盖亚 I 击杀者 8 个／助攻者 6 个，盖亚 II 为 16／10，"
                    + "掉落率均 100%。"
                    + "召唤盖亚 I：在信标处手持泰拉钢锭 Shift+右键。"
                    + "泰拉钢锭：魔力钢锭 + 魔力珍珠 + 魔力钻石，在泰拉凝聚板上合。"
                    + "魔力钢锭／珍珠／钻石分别为铁锭、末影珍珠、钻石经魔力池灌注。"
                    + "魔力池：活石×5；活石由白雏菊转化石头。"
                    + "泰拉凝聚板：青金石块×3 + 魔力钢块 + 水、火、地、风、魔力五种符文。";

    @Test
    void theRealParagraphBecomesOneLinePerFact() {
        List<CardText.Line> lines = CardText.lines(REAL_PARAGRAPH);

        // Eleven thoughts, and the one that had a 分号 inside it counts as two.
        assertEquals(11, lines.size(), "one line per fact: " + lines.size());
        assertEquals("TNT：", firstRun(lines.get(0), CardText.Kind.LABEL).text());
        assertEquals("活木原木：", firstRun(lines.get(1), CardText.Kind.LABEL).text());
        assertEquals("泰拉凝聚板：", firstRun(lines.get(10), CardText.Kind.LABEL).text());
    }

    @Test
    void theSentenceWithoutALabelIsStillOneLine() {
        // The eighth fact has no 名称： - it is a sentence about three materials at once. It must
        // still be its own line; the layout cannot depend on every fact being labelled.
        CardText.Line line = CardText.lines(REAL_PARAGRAPH).get(7);
        assertTrue(line.runs().get(0).text().startsWith("魔力钢锭／珍珠／钻石"),
                "no label is invented for a line that has none: " + line.runs());
        assertFalse(hasKind(line, CardText.Kind.LABEL));
    }

    @Test
    void anIdInsideALineIsItsOwnKind() {
        CardText.Line first = CardText.lines(REAL_PARAGRAPH).get(0);
        // The quantities a recipe is read for: this line is what TNT costs, and the two numbers
        // were the plainest thing on it before they had a colour of their own.
        assertEquals(List.of("×5", "×4"),
                runOf(first, CardText.Kind.NUMBER).stream()
                        .map(CardText.Run::text).toList());

        assertEquals("#minecraft:smelts_to_glass",
                runOf(first, CardText.Kind.CODE).get(0).text());
        // And a line with no id in it must stay uncoloured: colour that appears everywhere says
        // nothing, which is the failure mode of a rule like this one.
        CardText.Line plain = CardText.lines(REAL_PARAGRAPH).get(7);
        assertTrue(runOf(plain, CardText.Kind.CODE).isEmpty(),
                "this line has no id in it, so nothing may be coloured: " + plain.runs());
    }

    @Test
    void aBareSnakeCaseNameIsAnIdToo() {
        // From the same card's 规则与限制, verbatim: these two have no namespace, and they are still
        // the exact words the player has to recognise.
        CardText.Line line = CardText.lines(
                "魔力池要魔力供养（花＋魔力散布器等）才能做灌注；花药台与白雏菊的配方都在 "
                        + "petal_apothecary / pure_daisy 里；这是一条偏后期的线。").get(1);
        List<CardText.Run> codes = runOf(line, CardText.Kind.CODE);
        assertEquals(2, codes.size(), "both names, and nothing else: " + codes);
        assertEquals("petal_apothecary", codes.get(0).text());
        assertEquals("pure_daisy", codes.get(1).text());
    }

    @Test
    void aNewlineTheModelWroteIsALine() {
        List<CardText.Line> lines = CardText.lines("火药×5\n沙子×4\n圆石×6");
        assertEquals(3, lines.size());
        assertEquals("沙子×4", text(lines.get(1)));
        assertFalse(hasKind(lines.get(1), CardText.Kind.LABEL), "a bare value has no label");
    }

    @Test
    void aListWrittenWithDashesBecomesItems() {
        List<CardText.Line> lines = CardText.lines("- 火药×5\n- 沙子×4\n2. 圆石×6\n然后是说明。");
        assertEquals(4, lines.size());
        assertTrue(lines.get(0).bullet() && lines.get(1).bullet() && lines.get(2).bullet());
        assertEquals("火药×5", text(lines.get(0)), "the marker is not part of the words");
        assertEquals("圆石×6", text(lines.get(2)));
        assertFalse(lines.get(3).bullet(), "prose after a list is not the last item of it");
    }

    @Test
    void nothingIsBrokenUpWithoutAPunctuationTheWriterChose() {
        // A full stop is not a sentence end here: most periods in this material are inside an id,
        // a version number or a decimal, and a break invented inside one is a new unreadability.
        List<CardText.Line> lines = CardText.lines(
                "把 minecraft:iron_ingot 合成为 botania:mana_steel_ingot v1.2 用两个 1.5 份的量");
        assertEquals(1, lines.size());
        assertEquals(2, runOf(lines.get(0), CardText.Kind.CODE).size());
        // The two numbers are quantities by shape even though one is a version and one is a ratio:
        // telling those apart needs meaning, and guessing wrong is worse than colouring a version
        // number like the number it looks like.
        assertEquals(2, runOf(lines.get(0), CardText.Kind.NUMBER).size());
    }

    @Test
    void aQuantityIsItsOwnKind() {
        // The numbers are what a recipe is read for, and they were the plainest thing on the page.
        CardText.Line line = CardText.lines(
                "花药台：圆石×6 + 任意花瓣（#botania:petals）×4，掉落率 100%。").get(0);
        assertEquals(List.of("×6", "×4", "100%"),
                runOf(line, CardText.Kind.NUMBER).stream().map(CardText.Run::text).toList());
        // ...while an id in the same line stays an id, whatever digits it carries.
        assertEquals("#botania:petals", runOf(line, CardText.Kind.CODE).get(0).text());
    }

    @Test
    void digitsInsideAnIdAreNotAQuantity() {
        // An id is one token: splitting a number out of it would colour half of the word the player
        // copies into a command, and the other half would look like prose.
        List<CardText.Run> runs = CardText.runs("minecraft:1_20_test 与 3 个");
        assertEquals(CardText.Kind.CODE, runs.get(0).kind());
        assertEquals("minecraft:1_20_test", runs.get(0).text());
        assertEquals(CardText.Kind.NUMBER, runs.get(2).kind());
        assertEquals("3", runs.get(2).text());
    }

    @Test
    void anIdAtTheStartOfALineIsNotMistakenForALabel() {
        // Found by the test above, whose fixture happens to open with an id: "minecraft:" is a
        // nine-character prefix followed by a colon, so the label rule claimed it and the id was
        // then cut in half at its first digit. That is the worst kind of wrong - the fragment is
        // what the player would copy into a command.
        List<CardText.Run> runs = CardText.runs("minecraft:1_20_test 与 3 个");
        assertEquals(CardText.Kind.CODE, runs.get(0).kind());
        assertEquals("minecraft:1_20_test", runs.get(0).text());

        // A real label is untouched, including a mixed one, and a bare id needs no colon at all.
        assertEquals(CardText.Kind.LABEL,
                CardText.runs("召唤盖亚 I：在信标处手持泰拉钢锭").get(0).kind());
        assertEquals(CardText.Kind.CODE, CardText.runs("pure_daisy 把石头转化").get(0).kind());
    }


    @Test
    void aClauseThatMerelyEndsInAColonIsNotALabel() {
        // The guard that keeps the colour meaning something: a label is a name, and a whole clause
        // with a 逗号 in it is not one.
        CardText.Line line = CardText.lines("三样材料都齐了，于是：可以合成。").get(0);
        assertFalse(hasKind(line, CardText.Kind.LABEL), "that is a sentence, not a name");
    }

    @Test
    void aLabelTooLongToBeANameIsNotOne() {
        CardText.Line line = CardText.lines("这是一个非常长的标签用来测试长度限制：" + "内容").get(0);
        assertFalse(hasKind(line, CardText.Kind.LABEL));
    }

    @Test
    void backtickedTextIsCodeWhateverItSays() {
        CardText.Line line = CardText.lines("把它放进 `petal apothecary` 里").get(0);
        assertEquals("petal apothecary", runOf(line, CardText.Kind.CODE).get(0).text());
        assertFalse(text(line).contains("`"), "the backticks are markup, not content");
    }

    @Test
    void blankInputDrawsNothing() {
        // So a caller can append the result without checking anything, and an empty section does
        // not leave a blank line behind.
        assertTrue(CardText.lines(null).isEmpty());
        assertTrue(CardText.lines("").isEmpty());
        assertTrue(CardText.lines("   \n  \n").isEmpty());
        assertTrue(CardText.runs("  ").isEmpty());
    }

    @Test
    void theColouredKindsCarryNoWeightInThePage() throws IOException {
        // Bold was the answer here for one revision and it was the wrong one: at this size, four
        // bold kinds at once read as shouting and leave the prose with nothing to stand out from.
        // What carries the kind instead is depth of colour, which CardColourContrastTest measures.
        // This is the other half of that promise - the page must not quietly grow the weight back,
        // and since a page that did would still render, it is read rather than eyeballed.
        String page = Files.readString(
                Path.of("src/main/resources/assets/apricityui/apricity/screens/cards.html"),
                StandardCharsets.UTF_8);
        for (String rule : new String[]{"\\.section-heading", "\\.card-label", "\\.card-code",
                "\\.card-number"}) {
            Matcher bold = Pattern.compile(rule + "\\s*\\{[^}]*font-weight:\\s*bold",
                    Pattern.DOTALL).matcher(page);
            assertFalse(bold.find(), rule + " must not be bold: the colour carries the kind");
        }
    }

    // ---- helpers -----------------------------------------------------------

    private static String text(CardText.Line line) {
        StringBuilder sb = new StringBuilder();
        for (CardText.Run run : line.runs()) sb.append(run.text());
        return sb.toString();
    }

    private static boolean hasKind(CardText.Line line, CardText.Kind kind) {
        return !runOf(line, kind).isEmpty();
    }

    private static List<CardText.Run> runOf(CardText.Line line, CardText.Kind kind) {
        return line.runs().stream().filter(run -> run.kind() == kind).toList();
    }

    private static CardText.Run firstRun(CardText.Line line, CardText.Kind kind) {
        List<CardText.Run> runs = runOf(line, kind);
        assertFalse(runs.isEmpty(), "expected a " + kind + " run in: " + line.runs());
        return runs.get(0);
    }
}
