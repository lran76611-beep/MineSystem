package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * How the portrait's layers have to express visibility, and why not with classes.
 *
 * <p>The cross-fade used classes: {@code .portrait-layer} transparent, {@code .active}
 * opaque, {@code .fading} holding the outgoing one. Measured here, a class change stops
 * being applied once the element's style has been resolved — and layout resolves every
 * element, so in the running game the switch was inert from the first frame: the incoming
 * layer never became visible while the outgoing one stayed exactly as it was, its clip no
 * longer advancing because the frame loop keyed off the class. That is the reported
 * freeze with the new expression absent.
 *
 * <p>The fix writes opacity and z-index inline, which does reach the computed style, and
 * the frame loop keys off that inline value. These tests pin both facts; if the first ever
 * starts passing, the inline writes can be reconsidered.
 */
class PortraitLayerClassTest {

    private static Document documentWith(String css) {
        Document document = new Document("test://layer-class", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Map<String, Map<String, CSS.Declaration>> cache = new LinkedHashMap<>();
        CSS.readCSS(css, cache, "test://layer-class.css");
        document.CSSCache.putAll(cache);
        document.rebuildSelectorIndex();
        return document;
    }

    private static Element layer(Document document, String extraClass) {
        Element e = new Element(document, "div");
        e.setAttribute("class", extraClass == null ? "portrait-layer" : "portrait-layer " + extraClass);
        return e;
    }

    private static final String STYLES = """
            .portrait-layer { opacity: 0; z-index: 1; transition: opacity 420ms ease; }
            .portrait-layer.fading { opacity: 1; z-index: 1; }
            .portrait-layer.active { opacity: 1; z-index: 2; }
            """;

    @Test
    void classChosenBeforeAnyReadIsApplied() {
        // Why the class approach looked correct: nothing has resolved these layers yet,
        // so the value is still live.
        Document d = documentWith(STYLES);
        Element idle = layer(d, "active");
        Element smile = layer(d, null);
        d.body.appendChild(idle);
        d.body.appendChild(smile);

        assertEquals("1", idle.getComputedStyle().opacity);
        assertEquals("2", idle.getComputedStyle().zIndex);
        assertEquals("0", smile.getComputedStyle().opacity);
    }

    @Test
    void aClassChangeAfterInsertionDoesNotReachTheStyle() {
        // The switch's real sequence. Both halves fail, in opposite directions.
        Document d = documentWith(STYLES);
        Element idle = layer(d, "active");
        Element smile = layer(d, null);
        d.body.appendChild(idle);
        d.body.appendChild(smile);

        // Models the layout pass the game always runs first. Without this read the class
        // change below still applies — which is why a test that skips it reports the class
        // approach as working.
        assertEquals("0", smile.getComputedStyle().opacity);
        assertEquals("1", idle.getComputedStyle().opacity);

        smile.getClassList().add("active");
        idle.getClassList().remove("active");

        assertEquals("0", smile.getComputedStyle().opacity,
                "the incoming layer never becomes visible");
        assertEquals("1", idle.getComputedStyle().opacity,
                "and the outgoing one keeps its old value, so it stays on screen while its "
                        + "clip no longer advances — the reported freeze");
    }

    @Test
    void inlineOpacityAndZIndexDoReachTheStyle() {
        // The mechanism the frame loop and the fade now depend on.
        Document d = documentWith(STYLES);
        Element smile = layer(d, null);
        d.body.appendChild(smile);
        assertEquals("0", smile.getComputedStyle().opacity);

        smile.setInlineStyleProperty("z-index", "2");
        smile.setInlineStyleProperty("opacity", "1");

        assertEquals("1", smile.getComputedStyle().opacity);
        assertEquals("2", smile.getComputedStyle().zIndex);
    }

    @Test
    void theFrameLoopCanTellAVisibleLayerFromAHiddenOne() {
        // isPumped reads this inline value: a hidden layer is opacity 0, everything else is
        // pumped — including the outgoing one at 1, so it keeps animating through the fade.
        Document d = documentWith(STYLES);
        Element idle = layer(d, "active");
        Element smile = layer(d, null);
        d.body.appendChild(idle);
        d.body.appendChild(smile);

        // Hidden as authored: no inline value, and the sheet's 0 applies.
        assertFalse(isPumped(smile), "an untouched layer is not pumped");

        smile.setInlineStyleProperty("opacity", "1");
        idle.setInlineStyleProperty("opacity", "1");   // held during the fade
        assertTrue(isPumped(smile));
        assertTrue(isPumped(idle), "the outgoing layer must keep being pumped, or it freezes");

        idle.setInlineStyleProperty("opacity", "0");   // fade finished
        assertFalse(isPumped(idle));
    }

    @Test
    void clearingOnlyTheTransitionKeepsOpacity() {
        // The suppressed-fade restore used to clear the whole style attribute, which would
        // now wipe the opacity the layer needs to be visible at all.
        Document d = documentWith(STYLES);
        Element e = layer(d, null);
        d.body.appendChild(e);
        e.setInlineStyleProperty("transition", "none");
        e.setInlineStyleProperty("opacity", "1");

        e.removeInlineStyleProperty("transition");

        assertEquals("1", e.getInlineStylePropertyValue("opacity"));
        assertEquals("", e.getInlineStylePropertyValue("transition"));
        assertEquals("1", e.getComputedStyle().opacity, "the layer is still visible");
    }

    /** Mirrors AisysPortraitStage.isPumped, which is private to the stage. */
    private static boolean isPumped(Element layer) {
        String value = layer.getInlineStylePropertyValue("opacity");
        return value != null && !value.isBlank() && !"0".equals(value.trim());
    }
}
