package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The transcript during a reasoning gap: the thinking row has to stay the last thing on screen.
 *
 * <p>Written after a real turn that stalled for five minutes while the model reasoned. The order was
 * user, then the thinking row, then a tool row per lookup appended <em>after</em> it — so each lookup
 * pushed the placeholder further up, and once the transcript filled the panel it scrolled out of view.
 * What was left at the bottom was the last tool's name, motionless, which is what a working companion
 * must never look like: the dots kept animating, just somewhere the player was not looking.
 *
 * <p>These drive {@link AisysChatUi.LiveToolRow}, the same unit the chat screen polls, rather than
 * appending rows here. A test that placed its own rows would have agreed with the old code — the
 * anchor is the thing that was wrong, and it is only checked if the production code chooses it.
 */
class ChatThinkingRowTest {

    private static Document page() {
        Document document = new Document("test://chat", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        // The transcript container the screen renders into; nothing else of the page is needed,
        // since the ordering is a property of the DOM and not of the styling.
        Element messages = new Element(document, "div");
        messages.setAttribute("id", AisysChatUi.MESSAGES_ID);
        document.body.appendChild(messages);
        return document;
    }

    private static Element transcript(Document document) {
        return document.getElementById(AisysChatUi.MESSAGES_ID);
    }

    private static List<String> classesOf(Document document) {
        List<String> out = new ArrayList<>();
        for (Element child : transcript(document).getChildren()) {
            String classes = child.getAttribute("class");
            out.add(classes == null ? "" : classes);
        }
        return out;
    }

    /** The turn as the screen runs it: the placeholder first, then the live row polled. */
    private static Element startTurn(Document document) {
        return AisysChatUi.appendThinkingMessage(document, "ai", "思考中");
    }

    @Test
    void theThinkingRowStaysTheLastThingOnScreenWhileLookupsRun() {
        Document document = page();
        Element reply = startTurn(document);
        assertNotNull(reply, "the placeholder must be appended to the transcript");
        AisysChatUi.LiveToolRow live = new AisysChatUi.LiveToolRow();

        live.update(document, "查 MC百科：幽冥锤", true, reply);
        live.update(document, "查 MC百科：卷轴撰写台", true, reply);

        List<String> classes = classesOf(document);
        assertEquals(2, classes.size(), "one live row, not one per lookup: " + classes);
        assertTrue(classes.get(0).contains("tool"), classes.toString());
        // The live row must be above the placeholder, or the placeholder is what scrolls away.
        assertTrue(classes.get(1).contains("thinking"),
                "the thinking row must stay the newest row, got " + classes);

        // And it must still carry the animated dots, not just the label.
        Element dots = firstChildWithClass(reply, "dots");
        assertNotNull(dots, "the thinking row must keep its dots");
        assertEquals(3, dots.getChildren().size(), "three dots, staggered by the page's animation");
    }

    @Test
    void aFinishedLookupStopsPulsingRatherThanClaimingItStillRuns() {
        Document document = page();
        Element reply = startTurn(document);
        AisysChatUi.LiveToolRow live = new AisysChatUi.LiveToolRow();

        live.update(document, "查 MC百科：幽冥锤", true, reply);
        Element running = live.element();
        assertTrue(running.getAttribute("class").contains("running"), "in flight, so it pulses");

        // The same lookup, now returned. Only the label used to be compared, so the row kept its
        // pulse - claiming work that had stopped for the whole reasoning gap that followed.
        live.update(document, "查 MC百科：幽冥锤", false, reply);

        List<String> classes = classesOf(document);
        assertEquals(2, classes.size(), "the row is replaced, not duplicated: " + classes);
        assertFalse(classes.get(0).contains("running"),
                "a returned lookup must not keep the pulse: " + classes);
        assertTrue(classes.get(1).contains("thinking"), classes.toString());
    }

    @Test
    void aFinishedLookupStaysOnScreenAsTheTurnsRecord() {
        Document document = page();
        Element reply = startTurn(document);
        AisysChatUi.LiveToolRow live = new AisysChatUi.LiveToolRow();

        live.update(document, "查 MC百科：幽冥锤", true, reply);
        // The label clears when the next model round starts with no lookup yet. That is not an
        // instruction to erase: the last lookup is the turn's visible record, and removing it here
        // is what made the record vanish mid-reply.
        live.update(document, null, false, reply);

        assertEquals(2, classesOf(document).size(),
                "clearing the label must not remove the row: " + classesOf(document));
        assertNotNull(live.element(), "the row is still the live one");
        assertFalse(live.element().getAttribute("class").contains("running"),
                "and it is not still pulsing");
    }

    @Test
    void anUnchangedStateWritesNothing() {
        Document document = page();
        Element reply = startTurn(document);
        AisysChatUi.LiveToolRow live = new AisysChatUi.LiveToolRow();

        live.update(document, "查 MC百科：幽冥锤", true, reply);
        Element first = live.element();
        // The screen polls this every frame; rewriting on every poll would rebuild the row at
        // twenty times a second.
        live.update(document, "查 MC百科：幽冥锤", true, reply);

        assertEquals(first, live.element(), "an unchanged poll must leave the row in place");
    }

    @Test
    void clearingRemovesTheRowAndItsState() {
        Document document = page();
        Element reply = startTurn(document);
        AisysChatUi.LiveToolRow live = new AisysChatUi.LiveToolRow();

        live.update(document, "查 MC百科：幽冥锤", true, reply);
        live.clear(document);

        assertEquals(1, classesOf(document).size(),
                "only the reply row remains: " + classesOf(document));
        assertNull(live.element(), "and no row is tracked");

        // The cleared state must not suppress a later row that happens to reuse the label.
        live.update(document, "查 MC百科：幽冥锤", true, reply);
        assertNotNull(live.element(), "the same label after a clear is a new row");
        assertEquals(2, classesOf(document).size(), classesOf(document).toString());
    }

    private static Element firstChildWithClass(Element parent, String className) {
        for (Element child : parent.getChildren()) {
            String classes = child.getAttribute("class");
            if (classes != null && classes.contains(className)) return child;
        }
        return null;
    }
}