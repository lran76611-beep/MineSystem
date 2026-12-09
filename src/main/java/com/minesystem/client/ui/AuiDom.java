package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.Drawer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Helpers for mutating an AUI document from Java.
 *
 * <p>AUI only repaints what its frame queue has been told about, so a bare
 * createElement/appendChild/setTextContent from Java can update the DOM without
 * ever reaching the paint list — the change stays invisible. This class applies
 * the same contract AUI's own runtime UI code uses.
 *
 * <p>Marking must stay <em>scoped to the changed element</em>. AUI resolves a
 * REORDER up to the nearest stacking/clipping ancestor and rebuilds only that
 * subtree; marking {@code body} instead resolves all the way to the document
 * paint root, which forces {@code rebuildAll} — clearing and rebuilding the
 * whole paint list on every change, which looks like the page blanking and
 * re-rendering.
 */
@OnlyIn(Dist.CLIENT)
public final class AuiDom {

    /** Geometry + pixels. Correct for changing an existing element's text. */
    private static final int CONTENT = Drawer.RELAYOUT | Drawer.REPAINT;

    /** Content plus paint order. Needed only when elements are added/removed. */
    private static final int STRUCTURE = CONTENT | Drawer.REORDER;

    private AuiDom() {
    }

    /** Null-safe element lookup on a live document. */
    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    /** Creates a detached element prepared for insertion. */
    public static Element create(Document document, String tagName, String className) {
        Element element = Element.init(document.createElement(tagName));
        if (className != null && !className.isBlank()) {
            element.setAttribute("class", className);
        }
        return element;
    }

    /**
     * Marks an existing element whose text/geometry changed. No REORDER, so AUI
     * re-lays out and repaints in place instead of rebuilding the paint list.
     */
    public static void touch(Element element) {
        if (element == null || element.document == null) return;
        element.document.markDirty(element, CONTENT);
    }

    /**
     * Marks an existing element for repaint only (no RELAYOUT or REORDER). Safe for
     * pure paint-only updates such as opacity, color, background-color, box-shadow, or transform.
     */
    public static void repaint(Element element) {
        if (element == null || element.document == null) return;
        element.document.markDirty(element, Drawer.REPAINT);
    }

    /**
     * Marks a freshly inserted element. REORDER resolves to the nearest clipping
     * ancestor (e.g. a scrolling list), so only that subtree is rebuilt.
     */
    public static void inserted(Element element) {
        if (element == null || element.document == null) return;
        element.document.markDirty(element, STRUCTURE);
    }

    /** Marks a container whose children were rebuilt wholesale. */
    public static void childrenChanged(Element container) {
        if (container == null || container.document == null) return;
        container.document.markDirty(container, STRUCTURE);
    }

    /**
     * Brings {@code target} inside the visible part of the scrolling {@code container}.
     *
     * <p>Returns false when the geometry is not there yet, which is the normal answer on the frame
     * an element was created: AUI resolves layout from the dirty queue, so an element inserted
     * during {@code init} measures zero until the first frame has committed. The caller is
     * expected to try again rather than treat that as "already visible" - a silent no-op there is
     * exactly how a "jump to this entry" would quietly stop jumping.
     *
     * <p>Uses the element's rect and the container's own scroll offset rather than
     * {@code scrollTo(targetRect.top)}: the container may itself be scrolled, so the raw rect is
     * in screen space and would be wrong on any scroll but the first.
     */
    public static boolean reveal(Element container, Element target) {
        if (container == null || target == null) return false;
        try {
            Element.DOMRect box = target.getBoundingClientRect();
            Element.DOMRect view = container.getBoundingClientRect();
            if (box.height <= 0.0 || view.height <= 0.0) return false;

            double top = box.top - view.top + container.getScrollTop();
            double bottom = top + box.height;
            double offset = container.getScrollTop();
            if (top < offset) {
                container.scrollTo(container.getScrollLeft(), Math.max(0.0, top));
            } else if (bottom > offset + view.height) {
                container.scrollTo(container.getScrollLeft(), bottom - view.height);
            }
            return true;
        } catch (Throwable t) {
            // A scroll that cannot be worked out is not worth failing a render over; the entry is
            // still highlighted, which is the part the player needs.
            return true;
        }
    }

    /**
     * Appends {@code child} to {@code parent}, or inserts it before {@code before} when
     * that is a live child of the same parent.
     *
     * <p>Insertion matters to the transcript: a finished turn's tool rows and cards belong
     * above the reply that concluded it, which is the order a replayed transcript
     * produces. Falling back to append when the anchor is gone keeps a stale reference
     * from dropping the element entirely.
     */
    public static void place(Element parent, Element child, Element before) {
        if (parent == null || child == null) return;
        Document.runWithContext(parent.document, () -> {
            if (before != null && before.parentElement == parent) {
                parent.insertBefore(child, before);
            } else {
                parent.appendChild(child);
            }
        });
    }

    /**
     * Sets the value of a text control safely.
     *
     * <p>{@code Element.setValue} updates the value but does <em>not</em> clamp the
     * caret, so clearing a field that had focus leaves the cursor past the end.
     * The next keystroke then throws inside the framework's insert path
     * ({@code substring(0, cursor)} on an empty string). Re-seat a nonzero caret or
     * selection, but do not re-seat an already-zero selection: AUI clamps scroll by
     * measuring the entire ancestor flex tree, which is costly before layout commits.
     */
    public static void setControlValue(Element element, String value) {
        if (element == null) return;
        var text = element instanceof com.sighs.apricityui.element.AbstractText control ? control : null;
        // Inspect before shortening the value; selection getters clamp to its current length.
        boolean reset = text != null && (text.getCursor() != 0 || text.getSelectionStart() != 0
                || text.getSelectionEnd() != 0);
        element.setValue(value == null ? "" : value);
        if (reset) text.setSelectionRange(0, 0);
    }

    /** Sets an element's text and repaints it in place. */
    public static void setText(Element element, String text) {
        if (element == null) return;
        element.setTextContent(text == null ? "" : text);
        touch(element);
    }

    /** Commits layout inside the document's context via ApricityUI 1.3.x {@code layout.LayoutCommit}. */
    public static void commitLayout(Document document) {
        if (document == null || document.isDisposed()) return;
        Document.runWithContext(document, () -> com.sighs.apricityui.layout.LayoutCommit.commit(document));
    }

    /** Recomputes an element's own computed style against its previous raw style in AUI 1.3.x. */
    public static void recomputeStyleSelf(Element element) {
        if (element == null) return;
        element.recomputeStyleSelf(element.getRawComputedStyle());
    }

    /** Invalidates layout caches for a subtree via {@code Element.getLayout()}. */
    public static void invalidateLayoutSubtree(Element element) {
        if (element == null) return;
        var layout = element.getLayout();
        if (layout != null) layout.invalidateLayoutSubtree();
    }

    /** Invalidates scroll version via {@code Element.getLayout()}. */
    public static void invalidateScrollVersion(Element element) {
        if (element == null) return;
        var layout = element.getLayout();
        if (layout != null) layout.invalidateScrollVersion();
    }

    /** Reads committed world transform matrix via {@code Element.getLayout()}. */
    public static org.joml.Matrix4f committedWorldTransform(Element element) {
        if (element == null) return null;
        var layout = element.getLayout();
        return layout == null ? null : layout.getCommittedWorldTransform();
    }
}
