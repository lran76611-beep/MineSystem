package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A checkbox and its label have to end up beside each other, in the row that holds them.
 *
 * <p>Written after shipping a "fix" that was not one. The toolsOnly row was reported as an empty
 * unlabelled box; the diagnosis was that the page's {@code input, select { width: 100% }} stretched the
 * bare checkbox across the row and pushed the label out of the column. The repair wrapped it in
 * {@code .ctl} - and was never measured, only asserted textually (the HTML contains the span). It did
 * not help: {@code .ctl} is only styled as {@code .field .ctl}, so inside a {@code .row} it is an
 * unstyled span and the width still came from the input.
 *
 * <p>So this measures. The numbers are printed so a failure shows what the layout actually did rather
 * than just that an assertion failed.
 */
class CheckboxControlLayoutTest {

    private static final String PAGE = "assets/apricityui/apricity/screens/settings.html";
    private static final String TOKENS = "assets/apricityui/apricity/aisys/tokens.css";
    private static final String UI = "assets/apricityui/apricity/aisys/ui.css";
    /** The class the page puts on its checkbox inputs, so the rule for them applies. */
    /** The field rule's selector, so a change back to a bare `input` is caught here. */
    private static final String FIELD_SELECTOR = "input[type=\"text\"]";

    private static String resource(String path) throws Exception {
        try (java.io.InputStream in = CheckboxControlLayoutTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing shipped resource: " + path);
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static String styleBlock(String html) {
        int open = html.indexOf("<style>");
        int close = html.indexOf("</style>");
        return open < 0 || close < 0 ? "" : html.substring(open + "<style>".length(), close);
    }

    /**
     * The toolsOnly row, built as the page declares it.
     *
     * <p>Reproduced rather than parsed because the failure is in how the CSS treats this structure:
     * {@code div.row > span.ctl > input[type=checkbox]} plus {@code span.hint}. If the page's markup
     * changes shape, this test stops describing it - which is the trade a structural test makes.
     */
    private static Document page() throws Exception {
        Document document = new Document("test://settings", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        String html = resource(PAGE);
        CSS.readCSS(resource(TOKENS), cache, "test://tokens.css");
        CSS.readCSS(resource(UI), cache, "test://ui.css");
        CSS.readCSS(styleBlock(html), cache, "test://settings.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();

        Element row = new Element(document, "div");
        row.setAttribute("class", "row");
        Element ctl = new Element(document, "span");
        ctl.setAttribute("class", "ctl");
        Element box = new Element(document, "input");
        // The page's markup: no class, the rule is scoped by type.
        box.setAttribute("type", "checkbox");
        // Mirrors the page's markup, which carries this class. The first version of this test omitted it
        // and measured a layout the page does not produce - so it reported "no change" for a real fix.
        box.setAttribute("id", AisysSettingsUi.TOOLS_ONLY_ID);
        Element label = new Element(document, "span");
        label.setAttribute("class", "hint");
        label.setTextContent("只看支持工具调用的模型");

        document.body.appendChild(row);
        row.appendChild(ctl);
        ctl.appendChild(box);
        row.appendChild(label);
        Size.setViewportOverride(512, 288);
        return document;
    }

    private static <T> T withTimeout(java.util.concurrent.Callable<T> work, long millis) throws Exception {
        AtomicReference<T> out = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                out.set(work.call());
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "test-layout");
        thread.setDaemon(true);
        thread.start();
        thread.join(millis);
        if (thread.isAlive()) {
            throw new AssertionError("layout did not finish in " + millis + "ms");
        }
        if (failure.get() != null) throw new AssertionError("layout threw", failure.get());
        return out.get();
    }

    @Test
    void theFieldRuleDoesNotMatchCheckboxesOnEitherPage() throws Exception {
        // The bug was a bare `input` selector, which matched checkboxes as well and stretched them. The
        // fix is scoping the field rule to text inputs, so the assertion is on the selector. Asserted for
        // both pages that have checkboxes: proactive.html was written with the scoped form, and settings
        // is now brought in line with it.
        // Only settings.html now: the proactive form was merged into it as a tab, so its checkboxes are
        // this page's checkboxes and are covered by the same rule.
        for (String page : new String[]{"settings.html"}) {
            page = "assets/apricityui/apricity/screens/" + page;
            String html = resource(page);
            assertTrue(html.contains(FIELD_SELECTOR),
                    page + " must scope its field rule to text inputs, or every checkbox is stretched");
            assertFalse(java.util.regex.Pattern.compile("(?m)^\\s*input,\\s*$").matcher(html).find(),
                    page + " has a bare `input,` selector, which would match checkboxes again");
            // And every checkbox needs a size, because AUI gives an unstyled one no width at all.
            assertTrue(html.contains("input[type=\"checkbox\"]"),
                    page + " must size its checkboxes, or they collapse to nothing");
        }
    }

    @Test
    void theCheckboxIsSizedAndItsLabelSitsBesideIt() throws Exception {
        Document document = page();

        var g = withTimeout(() -> {
            Element row = document.getElementById(AisysSettingsUi.TOOLS_ONLY_ID).parentElement.parentElement;
            Element box = document.getElementById(AisysSettingsUi.TOOLS_ONLY_ID);
            Element label = row.getChildren().get(row.getChildren().size() - 1);
            return new double[]{
                    row.getBoundingClientRect().width,
                    row.getBoundingClientRect().height,
                    box.getBoundingClientRect().x,
                    box.getBoundingClientRect().width,
                    box.getBoundingClientRect().right,
                    label.getBoundingClientRect().x,
                    label.getBoundingClientRect().width,
                    label.getBoundingClientRect().y,
                    label.getBoundingClientRect().height,
            };
        }, 8000);

        System.out.println("[minesystem] row " + g[0] + "x" + g[1]
                + " | box x=" + g[2] + " w=" + g[3] + " right=" + g[4]
                + " | label x=" + g[5] + " w=" + g[6] + " y=" + g[7] + " h=" + g[8]);

        // The checkbox must be a control, not a container: stretching it across the row is what made a
        // bare box with no visible label, and it leaves the click target somewhere other than the mark.
        // A visible control, not a collapsed one and not a row-wide one: AUI gives an unstyled checkbox
        // no width, so zero is the failure the size rule prevents.
        assertTrue(g[3] > 0, "the checkbox must have a width, or it cannot be seen or clicked");
        assertTrue(g[3] < g[0] / 2,
                "the checkbox must not fill the row: box " + g[3] + " of row " + g[0]);

        // And the label must be laid out, with a real box.
        assertTrue(g[6] > 0, "the label must have a width to be drawn in: " + g[6]);
        assertTrue(g[8] > 0, "and a height: " + g[8]);

        // Beside the box rather than wrapped onto another line: at this row width there is room, so a
        // wrap means the control is taking more space than the mark it draws.
        assertTrue(g[5] >= g[4] - 1,
                "the label must start at or after the checkbox's right edge: label x=" + g[5]
                        + " box right=" + g[4]);
        assertTrue(Math.abs(g[7] - (g[1] - g[8]) / 2) < 1.0 || g[7] < g[1],
                "the label must be inside the row: label y=" + g[7] + " row height=" + g[1]);
    }
}