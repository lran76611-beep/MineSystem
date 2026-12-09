package com.minesystem.avatar;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether a frame's corner radius reaches the geometry the renderer uses.
 *
 * <p>The HUD frame kept drawing with square corners while reporting a radius in its
 * stylesheet, and then again when the value was set inline. Both routes reach the
 * same place — {@code Box.of} reads the radius out of the computed style, which is
 * where inline declarations land — so this checks that hand-off directly instead of
 * changing how the value is written a third time.
 *
 * <p>A zero radius here means the renderer has nothing to round with, and the fix
 * belongs in when the value is set rather than in the syntax used to set it.
 */
class HudCornerRadiusTest {

    private static Document documentWith(String css) {
        Document document = new Document("test://hud-radius", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(css, cache, "test://hud-radius.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        return document;
    }

    @Test
    void radiusFromTheStylesheetReachesTheBox() {
        Document document = documentWith(".frame { width: 48px; height: 48px; border-radius: 7px; }");
        Element frame = new Element(document, "div");
        frame.setAttribute("class", "frame");
        document.body.appendChild(frame);

        assertEquals("7px", frame.getComputedStyle().borderRadius);
        float[] radii = Box.of(frame).getCalculatedRadii(48, 48);
        assertTrue(radii[0] > 0, "a stylesheet radius must reach the box geometry");
    }

    @Test
    void radiusSetInlineAfterTheBoxWasBuiltAlsoReachesIt() {
        // The HUD's order: the element is built and laid out, then Java sets the size
        // and radius inline. If the box was already cached by then, the inline value
        // would be invisible to the renderer.
        Document document = documentWith(".frame { width: 48px; height: 48px; }");
        Element frame = new Element(document, "div");
        frame.setAttribute("class", "frame");
        document.body.appendChild(frame);

        // Force a read first, exactly as a layout pass would. The default here is
        // "0px" rather than "unset", which is why the box must not be trusted to have
        // kept a zero radius: the value can change after this point.
        assertEquals("0px", frame.getComputedStyle().borderRadius);
        float[] before = Box.of(frame).getCalculatedRadii(48, 48);
        assertTrue(before[0] == 0, "no radius yet");

        frame.setInlineStyleProperty("border-radius", "7px");

        assertEquals("7px", frame.getComputedStyle().borderRadius,
                "the inline value must be reflected in the computed style");
        float[] radii = Box.of(frame).getCalculatedRadii(48, 48);
        assertTrue(radii[0] > 0,
                "setting the radius after the box was first read must still reach the geometry");
    }
}
