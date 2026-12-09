package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.CSS;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Discriminating experiment: is a class change applied only until something reads the
 * computed style?
 *
 * <p>Two probes disagreed about whether a class change reaches the element's own computed
 * style, and the only difference was whether the style had been read beforehand. If that
 * is the variable, the rule is: the value is resolved once and then frozen — and since
 * layout resolves every element's style, a class change is inert in the running game even
 * though it looks fine in a test that never reads first.
 *
 * <p>That is what the portrait hit. Its layers are resolved during the first layout pass,
 * so the switch that adds {@code .active} to the incoming layer and removes it from the
 * outgoing one did nothing: the new expression stayed at opacity 0 and the old one — still
 * displayed — stopped being pumped, which is exactly "frozen, and the expression never
 * played".
 */
class ClassRecomputeExperimentTest {

    private static Document documentWith(String css) {
        Document document = new Document("test://recompute", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(css, cache, "test://recompute.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        return document;
    }

    private static final String RULES = """
            .layer { opacity: 0; }
            .layer.active { opacity: 1; }
            """;

    /** Adds the class after insertion; optionally reads the style before doing so. */
    private static String opacityAfterClassChange(boolean readFirst) {
        Document d = documentWith(RULES);
        Element element = new Element(d, "div");
        element.setAttribute("class", "layer");
        d.body.appendChild(element);

        if (readFirst) {
            assertEquals("0", element.getComputedStyle().opacity, "precondition");
        }
        element.getClassList().add("active");
        return element.getComputedStyle().opacity;
    }

    @Test
    void readingTheStyleFirstFreezesIt() {
        assertEquals("0", opacityAfterClassChange(true),
                "after the style has been resolved once, a class change no longer applies");
    }

    @Test
    void withoutAPriorReadTheClassChangeStillApplies() {
        assertEquals("1", opacityAfterClassChange(false),
                "nothing has resolved it yet, so the class is picked up");
    }

    @Test
    void thePriorReadIsTheDecidingVariable() {
        // Identical rules, identical mutation; only the earlier read differs.
        assertEquals("0", opacityAfterClassChange(true));
        assertEquals("1", opacityAfterClassChange(false));
    }
}
