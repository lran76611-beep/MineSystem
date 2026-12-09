package com.minesystem.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lays a card's prose out as lines a player can read.
 *
 * <p>A section is one string the model wrote, and left alone that string is exactly what it is. The
 * card that prompted this had eight separate facts - five materials, two summoning steps, two
 * recipes - inside a single 300-character paragraph, because the tool asks for one value per field
 * and the model answered in one paragraph. Nothing about it is wrong; it is unreadable. The reader
 * has to hold the whole thing in mind to find the one line they came back for, and the labels that
 * would let them skip - {@code TNT：}, {@code 盖亚之魂：} - are buried in the middle of it.
 *
 * <p>So the text goes through three rules, in this order:
 *
 * <ol>
 *   <li>A newline the model wrote is a line, and so is a sentence end ({@code 。！？；}). The
 *       punctuation is where the writer already decided that one thought stops, and it costs
 *       nothing to honour it.</li>
 *   <li>A line opening with {@code 标签：} draws that label in its own colour. This is what turns a
 *       paragraph of materials into a list you can scan: the eye finds {@code TNT：}, {@code
 *       花药台：}, {@code 魔力池：} without reading anything between them.</li>
 *   <li>An id, a tag or a snake_case name draws in a second colour, because those are the words a
 *       player copies into a search box or a command, and they must not read as prose.</li>
 *   <li>A quantity ({@code ×6}, {@code 100%}, {@code 16／10}) draws in a third, because a recipe is
 *       read by looking for how much of something - and "how much" is the one part a reader cannot
 *       guess from the shape of the line.</li>
 * </ol>
 *
 * <p>Pure, and free of Minecraft: these rules are the part that can go quietly wrong - an id
 * coloured inside a Chinese word, a sentence split where it should not be - so they are checked
 * without a client. See {@code CardTextTest}, which includes the real paragraph that started this.
 */
public final class CardText {

    /** How one run of a line is drawn. */
    public enum Kind {
        /** Ordinary text. */
        PLAIN,
        /** The {@code 名称：} that opens a labelled entry. */
        LABEL,
        /** An id, a tag or a snake_case name. */
        CODE,
        /**
         * A quantity: {@code ×6}, {@code 8 个}, {@code 100%}, {@code 16／10}.
         *
         * <p>Its own kind because a recipe is read by scanning for the numbers, and in ordinary ink
         * they are the hardest thing on the card to pick out - the eye has to read every word to
         * find the four characters that say how much.
         */
        NUMBER
    }

    /** A stretch of a line that shares one kind. */
    public record Run(String text, Kind kind) {
    }

    /** One line: its runs, and whether it is an item of a list. */
    public record Line(List<Run> runs, boolean bullet) {
    }

    /** A ceiling on the lines one section may draw, so a runaway value cannot build a huge page. */
    public static final int MAX_LINES = 200;

    /**
     * How long a label may be.
     *
     * <p>Twelve characters covers {@code 召唤盖亚 I：} and stops a whole clause that merely ends in
     * a colon from being painted as a label - which is the difference between a list of names and
     * an accidental rainbow.
     */
    private static final int MAX_LABEL_CHARS = 12;

    /**
     * Characters that end a thought.
     *
     * <p>The ASCII full stop is deliberately absent. In this text a period is far more often part
     * of something else - {@code minecraft:iron_ingot}, {@code 1.5}, a version number - and a line
     * broken inside an id would be a new way to be unreadable rather than a fix.
     */
    private static final String SENTENCE_ENDERS = "。！？；!?;";

    /** A namespaced id or a tag: {@code botania:mana_bomb}, {@code #minecraft:smelts_to_glass}. */
    private static final String NAMESPACED = "#?[a-z0-9_]+:[a-z0-9_/]+";

    /** A bare snake_case name, which in this mod's material is always an id: {@code pure_daisy}. */
    private static final String SNAKE = "[a-z][a-z0-9]*_[a-z0-9_]+";

    /**
     * A quantity, with the multiplication sign that usually introduces it: {@code ×6}, {@code 100%}.
     *
     * <p>The space before a percent sign belongs to the token and a space before anything else does
     * not, which is why it is one optional group: a bare {@code \s*} at the end swallowed the space
     * after {@code ×6 + 沙子} and painted it, leaving a stray blue gap in the middle of a recipe.
     */
    private static final String AMOUNT = "((?:[×✕xX]\\s*)?\\d+(?:[./／]\\d+)*(?:\\s*%)?)";

    /**
     * Everything inside a line that is not prose, tried in this order at each position.
     *
     * <p>Backticked text first because it is code whatever it says; then the two id shapes, so a
     * name with digits in it stays one token; then a quantity, which is last because a number
     * inside an id belongs to the id. Group 1 is the backticked span and group 2 the quantity.
     */
    private static final Pattern MARKUP =
            Pattern.compile("`([^`]+)`|" + NAMESPACED + "|" + SNAKE + "|" + AMOUNT);

    /**
     * A leading {@code 标签：}.
     *
     * <p>Clause punctuation is excluded from the label: without that, {@code 三样材料都齐了，于是：}
     * would be read as a name, and the whole line would change colour for no reason the reader can
     * see.
     */
    private static final Pattern LABEL =
            Pattern.compile("^([^：:，。、；！？（）()]{1," + MAX_LABEL_CHARS + "})[：:]");

    /** A list marker at the start of a line: a dash, a dot or a number. */
    private static final Pattern BULLET = Pattern.compile("^(?:[-*•·]|\\d+[.、)）])\\s+");

    /**
     * What a name may not look like: an id.
     *
     * <p>The label rule runs before the markup rules, and {@code minecraft:} is a perfectly good
     * prefix followed by a colon - so a line that began with an id was read as a label and the id
     * was then cut in half at its first digit. A label is a name, and a name is not a run of
     * lowercase letters, digits and underscores.
     */
    private static final Pattern ID_SHAPED = Pattern.compile("[a-z0-9_]+");

    private CardText() {
    }

    /**
     * The lines of a section's prose, in reading order.
     *
     * <p>Blank input yields no lines rather than one empty one, so a caller can append the result
     * without checking anything.
     */
    public static List<Line> lines(String text) {
        List<Line> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        for (String paragraph : text.split("\n")) {
            for (String sentence : sentences(paragraph)) {
                String trimmed = sentence.strip();
                if (trimmed.isEmpty()) continue;
                boolean bullet = BULLET.matcher(trimmed).find();
                String body = bullet ? BULLET.matcher(trimmed).replaceFirst("") : trimmed;
                List<Run> runs = runs(body);
                if (runs.isEmpty()) continue;
                out.add(new Line(runs, bullet));
                if (out.size() >= MAX_LINES) return out;
            }
        }
        return out;
    }

    /**
     * The runs of one line, without breaking it up.
     *
     * <p>Used for the lines that are already separate - a structured section's bullets - so a
     * colouring that applies to prose applies there too.
     */
    public static List<Run> runs(String line) {
        List<Run> out = new ArrayList<>();
        String rest = line == null ? "" : line.strip();
        if (rest.isEmpty()) return out;

        Matcher label = LABEL.matcher(rest);
        // An id is not a name: without this, a line opening with "minecraft:" was read as a label
        // and the id fell to the markup rules in pieces.
        if (label.find() && !ID_SHAPED.matcher(label.group(1)).matches()) {
            out.add(new Run(label.group(), Kind.LABEL));
            rest = rest.substring(label.end()).stripLeading();
        }

        StringBuilder plain = new StringBuilder();
        Matcher markup = MARKUP.matcher(rest);
        int at = 0;
        while (markup.find(at)) {
            if (markup.start() > at) plain.append(rest, at, markup.start());
            flush(out, plain);
            out.add(runFor(markup));
            at = markup.end();
        }
        if (at < rest.length()) plain.append(rest.substring(at));
        flush(out, plain);
        return out;
    }

    /**
     * The run a matched token becomes.
     *
     * <p>Group 1 is a backticked span and group 2 a quantity; the two id shapes have no group of
     * their own and are matched as themselves. Which alternative matched is the only thing that
     * decides the kind, and getting it wrong paints a number as an id or the reverse - both look
     * deliberate, which is why the pairing is asserted.
     */
    private static Run runFor(Matcher markup) {
        if (markup.group(1) != null) return new Run(markup.group(1), Kind.CODE);
        if (markup.group(2) != null) return new Run(markup.group(2), Kind.NUMBER);
        return new Run(markup.group(), Kind.CODE);
    }

    /** Adds the accumulated plain text as one run, if there is any. */
    private static void flush(List<Run> out, StringBuilder plain) {
        if (plain.length() == 0) return;
        out.add(new Run(plain.toString(), Kind.PLAIN));
        plain.setLength(0);
    }

    /** Cuts a paragraph after every sentence end, keeping the punctuation with its sentence. */
    private static List<String> sentences(String paragraph) {
        List<String> out = new ArrayList<>();
        if (paragraph == null || paragraph.isBlank()) return out;
        int start = 0;
        for (int i = 0; i < paragraph.length(); i++) {
            if (SENTENCE_ENDERS.indexOf(paragraph.charAt(i)) < 0) continue;
            out.add(paragraph.substring(start, i + 1));
            start = i + 1;
        }
        if (start < paragraph.length()) out.add(paragraph.substring(start));
        return out;
    }
}
