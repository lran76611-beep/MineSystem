package com.minesystem.avatar;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * How AUI resolves the selectors the HUD's thinking indicator relies on.
 *
 * <p>This exists because the indicator failed twice and the reason needed to be
 * established rather than assumed. The first attempt hid the dots with
 * {@code display: none} and revealed them through {@code .bubble.thinking .dots};
 * nothing appeared. The second used opacity with the same selector and the dots
 * appeared but never moved, which pointed at style resolution rather than animation.
 *
 * <p>The two shapes under test differ only in how the state is expressed: matching a
 * class on the ancestor and descending, versus matching the element directly. If the
 * first does not resolve, no amount of keyframe work will show, which is exactly the
 * dead end this pins down.
 */
class HudSelectorResolutionTest {

    private static Document documentWith(String css) {
        Document document = new Document("test://hud-selector", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(css, cache, "test://hud-selector.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        return document;
    }

    private static Element div(Document document, String className) {
        Element element = new Element(document, "div");
        element.setAttribute("class", className);
        return element;
    }

    @Test
    void descendantUnderACompoundAncestorResolves() {
        Document document = documentWith("""
                .dots { opacity: 0; }
                .bubble.thinking .dots { opacity: 1; }
                """);

        Element bubble = div(document, "bubble thinking");
        Element dots = div(document, "dots");
        document.body.appendChild(bubble);
        bubble.appendChild(dots);

        assertEquals("1", dots.getComputedStyle().opacity,
                "a compound ancestor plus descendant must resolve, or the HUD cannot "
                        + "express its state through selectors at all");
    }

    @Test
    void theSameRuleDoesNotApplyWithoutTheStateClass() {
        // The other half of the contract: if this matched unconditionally the dots
        // would be visible outside the thinking state, which is its own bug.
        Document document = documentWith("""
                .dots { opacity: 0; }
                .bubble.thinking .dots { opacity: 1; }
                """);

        Element bubble = div(document, "bubble");
        Element dots = div(document, "dots");
        document.body.appendChild(bubble);
        bubble.appendChild(dots);

        assertEquals("0", dots.getComputedStyle().opacity);
    }

    @Test
    void addingAStateClassToAnAncestorDoesNotRecomputeDescendants() {
        // Pins down the engine behaviour that decided the HUD's design, so a future
        // change to how the indicator is shown can rely on a tested fact rather than
        // on a guess. The tree is built, then the state class is added — exactly what
        // the HUD does when a reply starts.
        Document document = documentWith("""
                .dots { opacity: 0; }
                .bubble.thinking .dots { opacity: 1; }
                """);

        Element bubble = div(document, "bubble");
        Element dots = div(document, "dots");
        document.body.appendChild(bubble);
        bubble.appendChild(dots);
        assertEquals("0", dots.getComputedStyle().opacity);

        bubble.getClassList().add("thinking");

        // The descendant keeps its computed value: an ancestor's class change does not
        // reach it. This is why the dots cannot be revealed by a state class on an
        // ancestor, and why the HUD sets their visibility inline instead.
        assertEquals("0", dots.getComputedStyle().opacity,
                "if this ever starts recomputing, the inline workaround can be revisited");
    }
}
