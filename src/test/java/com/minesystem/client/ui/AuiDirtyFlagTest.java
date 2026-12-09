package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.Drawer;
import com.sighs.apricityui.render.RenderQueue;
import org.junit.jupiter.api.Test;

/**
 * The dirty flags an AUI mutation must raise, and on which element.
 *
 * <p>Expanding a card left the reply below it in place, so the growing card painted over
 * it. The layout maths were correct — a collapsed card measured 50px and 1498px once
 * opened — the problem was that only the card itself was marked. In AUI a RELAYOUT flag
 * rebuilds the marked element's PARENT (see {@code RenderQueue.commit}), so marking the
 * card re-lays out the card and nothing else; the element underneath never moves.
 *
 * <p>These pin the flag values and that contract, so the rule is visible rather than
 * rediscovered. {@code Document} cannot be constructed with a live render queue here, so
 * the marking is asserted on the element, which is the half {@code RenderQueue.markDirty}
 * writes to.
 */
class AuiDirtyFlagTest {

    /** Reads the flag constants rather than restating them, so a change is caught. */
    @Test
    void theFlagValuesAreWhatTheCodeAssumes() {
        assertEquals(1, Drawer.REPAINT);
        assertEquals(2, Drawer.REORDER);
        assertEquals(4, Drawer.RELAYOUT);
        assertEquals(16, Drawer.COMMIT_LAYOUT);
        // The combination AuiDom uses, asserted so a renumbering cannot silently change
        // what touch() and childrenChanged() mean.
        assertEquals(5, Drawer.RELAYOUT | Drawer.REPAINT, "AuiDom.touch = RELAYOUT|REPAINT");
        assertEquals(7, Drawer.REORDER | Drawer.RELAYOUT | Drawer.REPAINT,
                "AuiDom.inserted/childrenChanged = REPAINT|REORDER|RELAYOUT");
    }

    @Test
    void layoutFlagsLiveOnTheParentSoMarkingAChildLeavesTheContainerStale() {
        // The rule the expand handler now follows. AUI's layout flags describe the element
        // whose CHILDREN need re-flowing: appending to a parent flags the parent, and
        // RenderQueue.commit resolves a RELAYOUT back to the marked element's parent. So
        // marking the card re-lays out the card and never touches its siblings — which is
        // exactly why the reply below an expanding card stayed put and was painted over.
        Document document = new Document("test://dirty", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);

        Element messages = new Element(document, "div");
        messages.setAttribute("class", "messages");
        document.body.appendChild(messages);

        // Clear whatever the tree construction itself raised, so the marking below is the
        // only thing under test.
        messages.clearDirtyFlags();
        Element card = new Element(document, "div");
        Element body = new Element(document, "div");
        card.appendChild(body);
        card.clearDirtyFlags();
        assertFalse(messages.hasDirtyFlag(Drawer.RELAYOUT), "precondition");

        // Inserting a child marks the PARENT — the container whose layout changed.
        messages.appendChild(card);
        assertTrue(messages.hasDirtyFlag(Drawer.RELAYOUT),
                "appendChild must flag the parent, since the parent's layout changed");

        messages.clearDirtyFlags();
        card.clearDirtyFlags();

        // Marking the child does NOT reach the parent. This is the failing shape: only the
        // card was marked, so the transcript was never re-flowed.
        card.addDirtyFlags(Drawer.RELAYOUT | Drawer.REPAINT);
        assertTrue(card.hasDirtyFlag(Drawer.RELAYOUT), "the card carries the flag");
        assertFalse(messages.hasDirtyFlag(Drawer.RELAYOUT),
                "marking a child does not mark its parent: this is why marking the card "
                        + "alone left the reply underneath where it was");

        // Marking the container is what re-flows the siblings.
        AuiDom.childrenChanged(messages);
        assertTrue(messages.hasDirtyFlag(Drawer.RELAYOUT | Drawer.REORDER),
                "childrenChanged must mark the container for re-layout and re-order");
    }

    @Test
    void aDisconnectedElementCarriesNoFlags() {
        // RenderQueue.markDirty returns early for a disconnected element, so marking one
        // is a no-op and that must not be mistaken for a repaint.
        Document document = new Document("test://dirty2", false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        Element orphan = new Element(document, "div");

        RenderQueue queue = new RenderQueue(document);
        queue.markDirty(orphan, Drawer.RELAYOUT | Drawer.REPAINT);
        assertFalse(orphan.hasDirtyFlag(Drawer.RELAYOUT),
                "an unconnected element is skipped, not queued");
    }
}
