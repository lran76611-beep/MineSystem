package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A card is read by picking words out of it, and the four kinds of word - heading, label, id,
 * quantity - are told apart by colour and by nothing else.
 *
 * <p>That is a heavier load than it sounds. The palette has been wrong in three directions and the
 * rule has since been turned around: pale (2.7:1 against the paper), bold, and then deeper than the
 * prose - which read as ink and left the sentence around it no contrast to be read through. A kind
 * is a hint inside the sentence now, so the four sit LIGHTER than the body text, and the numbers
 * that say so are computed here from the shipped files: legible on their own, a visible step below
 * the prose, far enough apart in hue to be told apart at a glance, and vivid enough to still read as
 * colours rather than as shades of grey. The next person to tweak a
 * hex value is told by a test rather than by a player.
 *
 * <p>Contrast is WCAG 2.1 ({@code (L1 + 0.05) / (L2 + 0.05)} on relative luminance); the floor is
 * 4.5:1, the AA threshold for body text, because what the floor protects is legibility - the
 * lightness is deliberately carrying the other half of the job.
 */
class CardColourContrastTest {

    private static final Path TOKENS = Path.of("src", "main", "resources", "assets", "apricityui",
            "apricity", "aisys", "tokens.css");
    private static final Path PAGE = Path.of("src", "main", "resources", "assets", "apricityui",
            "apricity", "screens", "cards.html");

    /** Page rule -> the token that paints it, in the order the palette lists the kinds. */
    private static final Map<String, String> KINDS = new LinkedHashMap<>();

    static {
        KINDS.put(".section-heading", "--aisys-heading");
        KINDS.put(".card-label", "--aisys-label");
        KINDS.put(".card-code", "--aisys-code");
        KINDS.put(".card-number", "--aisys-number");
    }

    /** The paper a card is read on: the row background and the detail pane both paint with it. */
    private static final String PAPER = "--aisys-panel";

    /** The prose the marked words sit inside: a kind is deliberately lighter than this, not darker. */
    private static final String INK = "--aisys-ink";

    /** WCAG AA for body text - the floor that keeps a kind readable once it has been found. */
    private static final double MIN_CONTRAST = 4.5;

    /** How far below the prose a kind has to sit, in contrast ratio points, to read as a hint. */
    private static final double MIN_LIGHTENING = 1.0;

    /** Minimum hue separation between any two kinds, in degrees. */
    private static final double MIN_HUE_GAP = 20.0;

    /**
     * Minimum HSL saturation. A kind faded towards the paper stops reading as a colour at all, which
     * is what the pale palettes were: three hues that had become one smudge.
     */
    private static final double MIN_SATURATION = 0.5;

    @Test
    void everyKindIsLegibleOnItsOwn() throws IOException {
        Map<String, String> tokens = tokens();
        for (Map.Entry<String, String> kind : KINDS.entrySet()) {
            String colour = token(tokens, kind.getValue());
            double contrast = contrast(colour, token(tokens, PAPER));
            assertTrue(contrast >= MIN_CONTRAST,
                    kind.getKey() + " (" + kind.getValue() + " = " + colour + ") sits at "
                            + round(contrast) + ":1 against the paper, below the " + MIN_CONTRAST
                            + ":1 that keeps it readable once it has been found");
        }
    }

    @Test
    void everyKindIsLighterThanTheProseAroundIt() throws IOException {
        // The reverse of the rule this class was first written with, and the design now: a kind is a
        // hint inside the sentence, so it sits lighter than the sentence rather than heavier. Deeper
        // marks were tried first - at that weight the labels read as ink rather than as marks, and
        // the prose lost the contrast that lets it be read through instead of only scanned.
        Map<String, String> tokens = tokens();
        String paper = token(tokens, PAPER);
        double ink = contrast(token(tokens, INK), paper);
        for (Map.Entry<String, String> kind : KINDS.entrySet()) {
            double contrast = contrast(token(tokens, kind.getValue()), paper);
            assertTrue(contrast < ink,
                    kind.getKey() + " is not lighter than the body text (" + round(contrast) + ":1 vs "
                            + round(ink) + ":1): a kind marks a word, it does not raise it");
            assertTrue(ink - contrast >= MIN_LIGHTENING,
                    kind.getKey() + " is lighter than the body text by only " + round(ink - contrast)
                            + ": a step that size is a rounding error, not a design");
        }
    }

    @Test
    void everyKindIsVividRatherThanGrey() throws IOException {
        // Two things a kind can lose. It can lose its depth, which the test above holds, and it can
        // lose its saturation, which is how the pale palettes failed: hues faded far enough towards
        // the paper that "which kind is this" stopped having an answer.
        Map<String, String> tokens = tokens();
        for (Map.Entry<String, String> kind : KINDS.entrySet()) {
            String colour = token(tokens, kind.getValue());
            double saturation = saturation(colour);
            assertTrue(saturation >= MIN_SATURATION,
                    kind.getKey() + " (" + colour + ") is " + round(saturation * 100)
                            + "% saturated, under the " + round(MIN_SATURATION * 100)
                            + "% that keeps a kind a colour rather than a shade of grey");
        }
    }

    @Test
    void theFourKindsAreFourHuesNotFourShades() throws IOException {
        // Four colours of one hue would pass every contrast check above and be useless: "is this an
        // id or a quantity" is answered by hue, at a glance, without reading the word.
        Map<String, String> tokens = tokens();
        List<String> names = new ArrayList<>(KINDS.values());
        for (int i = 0; i < names.size(); i++) {
            for (int j = i + 1; j < names.size(); j++) {
                double gap = hueGap(hue(token(tokens, names.get(i))), hue(token(tokens, names.get(j))));
                assertTrue(gap >= MIN_HUE_GAP, names.get(i) + " and " + names.get(j) + " are "
                        + round(gap) + " degrees apart in hue, below the " + MIN_HUE_GAP
                        + " degrees that tells two kinds apart at a glance");
            }
        }
    }

    @Test
    void thePagePaintsEachKindWithItsToken() throws IOException {
        // The palette is only the design if the page reads it. A rule that names a literal hex
        // value instead would pass everything above while ignoring every number in this file.
        String page = Files.readString(PAGE, StandardCharsets.UTF_8);
        for (Map.Entry<String, String> kind : KINDS.entrySet()) {
            Matcher painted = Pattern.compile(Pattern.quote(kind.getKey())
                            + "\\s*\\{[^}]*color:\\s*var\\((--aisys-[a-z-]+)\\)", Pattern.DOTALL)
                    .matcher(page);
            assertTrue(painted.find(), kind.getKey() + " is drawn with no token from the palette");
            assertEquals(kind.getValue(), painted.group(1),
                    kind.getKey() + " must be painted with its own token");
        }
    }

    // ---- helpers -----------------------------------------------------------

    /** Declared colour tokens, keyed by name including the leading dashes. */
    private static Map<String, String> tokens() throws IOException {
        String css = Files.readString(TOKENS, StandardCharsets.UTF_8);
        Map<String, String> found = new LinkedHashMap<>();
        Matcher declared = Pattern.compile("(--aisys-[a-z-]+):\\s*(#[0-9a-fA-F]{6})\\s*;")
                .matcher(css);
        while (declared.find()) found.put(declared.group(1), declared.group(2));
        return found;
    }

    private static String token(Map<String, String> tokens, String name) {
        String colour = tokens.get(name);
        assertTrue(colour != null, name + " is not declared in " + TOKENS);
        return colour;
    }

    private static double contrast(String a, String b) {
        double first = luminance(a);
        double second = luminance(b);
        return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    }

    /** WCAG relative luminance: sRGB channels linearised, then weighted for the eye. */
    private static double luminance(String hex) {
        return 0.2126 * linear(channel(hex, 0)) + 0.7152 * linear(channel(hex, 1))
                + 0.0722 * linear(channel(hex, 2));
    }

    private static double linear(int value) {
        double c = value / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static int channel(String hex, int index) {
        return Integer.parseInt(hex.substring(1 + index * 2, 3 + index * 2), 16);
    }

    /** Hue in degrees, 0-360. */
    private static double hue(String hex) {
        double r = channel(hex, 0) / 255.0;
        double g = channel(hex, 1) / 255.0;
        double b = channel(hex, 2) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double span = max - min;
        double h;
        if (span == 0) {
            h = 0;
        } else if (max == r) {
            h = 60 * (((g - b) / span) % 6);
        } else if (max == g) {
            h = 60 * ((b - r) / span + 2);
        } else {
            h = 60 * ((r - g) / span + 4);
        }
        return (h + 360) % 360;
    }

    /** HSL saturation, 0-1: how far the colour sits from being a shade of grey. */
    private static double saturation(String hex) {
        double r = channel(hex, 0) / 255.0;
        double g = channel(hex, 1) / 255.0;
        double b = channel(hex, 2) / 255.0;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        if (max == min) return 0;
        double lightness = (max + min) / 2;
        double span = max - min;
        return lightness < 0.5 ? span / (max + min) : span / (2 - max - min);
    }

    /** Shortest way round the colour wheel, so 355 and 5 are ten degrees apart, not 350. */
    private static double hueGap(double a, double b) {
        double gap = Math.abs(a - b) % 360;
        return Math.min(gap, 360 - gap);
    }

    private static String round(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }
}
