package com.minesystem.avatar;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * DOM contract for the HUD bubble across thinking, speaking, and idle phases.
 *
 * <p>The thinking frame must remain one fixed line while ordinary reply text must regain
 * normal wrapping. These assertions use the same AUI element and inline style path that
 * the HUD writes during a client tick.
 */
class HudBubbleLayoutTest {

    private static Document page() {
        Document document = new Document("test://hud-bubble", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Element bubble = new Element(document, "div");
        bubble.setAttribute("id", "bubble");
        document.body.appendChild(bubble);
        return document;
    }

    private static Element bubble(Document document) {
        return document.getElementById("bubble");
    }

    @Test
    void thinkingUsesAStableSingleLineLayout() {
        Document document = page();
        HudAvatar.applyBubbleLayout(bubble(document), HudAvatar.Phase.WORKING, 64);

        assertEquals("156px", bubble(document).getInlineStylePropertyValue("width"));
        assertEquals("nowrap", bubble(document).getInlineStylePropertyValue("white-space"));
        assertEquals("hidden", bubble(document).getInlineStylePropertyValue("overflow"));
    }

    @Test
    void speakingRestoresTheSentenceWidthAndWrapping() {
        Document document = page();
        HudAvatar.applyBubbleLayout(bubble(document), HudAvatar.Phase.WORKING, 64);
        HudAvatar.applyBubbleLayout(bubble(document), HudAvatar.Phase.SPEAKING, 64);

        assertEquals("160px", bubble(document).getInlineStylePropertyValue("width"));
        assertEquals("pre-wrap", bubble(document).getInlineStylePropertyValue("white-space"));
        assertEquals("visible", bubble(document).getInlineStylePropertyValue("overflow"));
    }

    @Test
    void idleKeepsNormalReplyWrappingAfterTheTurn() {
        Document document = page();
        HudAvatar.applyBubbleLayout(bubble(document), HudAvatar.Phase.WORKING, 32);
        HudAvatar.applyBubbleLayout(bubble(document), HudAvatar.Phase.IDLE, 32);

        assertEquals("pre-wrap", bubble(document).getInlineStylePropertyValue("white-space"));
        assertEquals("visible", bubble(document).getInlineStylePropertyValue("overflow"));
    }
}
