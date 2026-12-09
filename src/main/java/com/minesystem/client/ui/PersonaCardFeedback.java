package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.style.Style;
import com.sighs.apricityui.style.Transition;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Native pointer/focus feedback for persona cards.
 *
 * <p>The selected border and feedback shadow are painted inline on the visual
 * wrapper because an AUI class mutation does not always invalidate cached style.
 * The outer button stays as the hit box; the visual wrapper receives the full
 * paint state and lift so the pointer does not leave the card while it is moving.
 */
@OnlyIn(Dist.CLIENT)
public final class PersonaCardFeedback {
    private static final String BOUND = "data-feedback-bound";
    private static final String HOVER = "data-hover";
    private static final String FOCUS = "data-focus";
    private static final String DOWN = "data-down";
    private static final String LIFT_CSS = "data-feedback-lift-css";
    private static final String VISUAL = "persona-card-visual";
    private static final String REST_TRANSFORM = "translateY(0px)";
    private static final String HOVER_TRANSFORM = "translateY(-3px)";

    private PersonaCardFeedback() { }

    /** Installs feedback listeners once on a real, interactive persona card. */
    public static void bind(Document document, Element card) {
        if (!live(document, card) || !isPersonaCard(card) || card.hasAttribute(BOUND)) return;
        card.setAttribute(BOUND, "true");
        card.setAttribute(HOVER, "false");
        card.setAttribute(FOCUS, "false");
        card.setAttribute(DOWN, "false");
        card.setAttribute(LIFT_CSS, "0.0");
        card.addEventListener("mouseenter", event -> update(document, card, HOVER, true));
        card.addEventListener("mouseleave", event -> {
            if (document.isDisposed()) return;
            card.setAttribute(DOWN, "false");
            update(document, card, HOVER, false);
        });
        card.addEventListener("mousedown", event -> update(document, card, DOWN, true));
        card.addEventListener("mouseup", event -> update(document, card, DOWN, false));
        card.addEventListener("focus", event -> update(document, card, FOCUS, true));
        card.addEventListener("blur", event -> {
            if (document.isDisposed()) return;
            card.setAttribute(DOWN, "false");
            update(document, card, FOCUS, false);
        });
        paint(document, card);
    }

    /** Repaints the state after selection changes without disturbing event listeners. */
    public static void refresh(Document document, Element card) {
        if (!live(document, card) || !isPersonaCard(card)) return;
        paint(document, card);
    }

    private static void update(Document document, Element card, String attribute, boolean value) {
        if (!live(document, card)) return;
        Element visual = card.querySelector("." + VISUAL);
        // Capture before the event attribute itself or paint can invalidate the
        // committed matrix. This matters for a mousedown followed by
        // mouseleave in the same renderer tick.
        rememberCommittedLift(document, card, visual);
        boolean motionState = HOVER.equals(attribute) || FOCUS.equals(attribute);
        double liftStartCss = motionState ? currentLiftCss(document, card, visual) : 0.0;
        card.setAttribute(attribute, Boolean.toString(value));
        paint(document, card);
        if (!motionState || !live(document, visual)) return;

        /*
         * setInlineStyleProperty invalidates the element's computed-style cache
         * before the renderer can observe the old transform. Commit the new
         * target first, then explicitly seed Transition with the last committed
         * world position. This preserves a real intermediate frame and lets a
         * quick reversal start at the current lift instead of jumping to either
         * endpoint.
         */
        document.commitStyleRecalc();
        if (!live(document, visual)) return;
        Style target = visual.getRawComputedStyle();
        if (target == null) return;
        Style start = target.clone();
        start.transform = translateY(liftStartCss);
        Transition.create(visual, start, target);
        AuiDom.touch(visual);
    }

    private static void paint(Document document, Element card) {
        if (!live(document, card)) return;
        Element visual = card.querySelector("." + VISUAL);
        if (!live(document, visual)) return;
        boolean selected = hasClass(card, "selected");
        boolean hovered = "true".equals(card.getAttribute(HOVER));
        boolean focused = "true".equals(card.getAttribute(FOCUS));
        boolean down = "true".equals(card.getAttribute(DOWN));
        boolean highlighted = hovered || focused;

        // AUI touch invalidates the committed world matrix. Preserve the last
        // valid visual/outer delta before any inline mutation so a second event
        // in the same renderer tick can still retarget from that lift.
        rememberCommittedLift(document, card, visual);

        // The button is only the stable pointer/focus hit box. Keep its paint
        // transparent and put the complete visual state on the moving wrapper.
        card.setInlineStyleProperty("border-color", "transparent");
        card.setInlineStyleProperty("box-shadow", "none");
        visual.setInlineStyleProperty("border-color", selected || highlighted || down
                ? "var(--amber)" : "var(--aisys-edge)");
        visual.setInlineStyleProperty("box-shadow", down
                ? "0 2px 8px rgba(47,43,51,.24)"
                : highlighted
                ? "0 5px 14px rgba(47,43,51,.24)"
                : selected
                ? "0 3px 10px rgba(47,43,51,.18)"
                : "var(--aisys-shadow-paper)");
        applyLift(document, visual, highlighted);
        AuiDom.touch(visual);
        AuiDom.touch(card);
    }

    /** Moves only the painted content, keeping the button's pointer geometry stable. */
    private static void applyLift(Document document, Element visual, boolean lifted) {
        if (!live(document, visual)) return;
        String transform = lifted ? HOVER_TRANSFORM : REST_TRANSFORM;
        if (transform.equals(visual.getInlineStylePropertyValue("transform"))) return;
        visual.setInlineStyleProperty("transform", transform);
        AuiDom.touch(visual);
    }

    private static boolean isPersonaCard(Element card) {
        return card.hasAttribute("data-id") && hasClass(card, "persona-card");
    }

    private static boolean hasClass(Element element, String name) {
        String classes = element.getAttribute("class");
        if (classes == null || classes.isBlank()) return false;
        for (String token : classes.split("\\s+")) if (name.equals(token)) return true;
        return false;
    }

    private static boolean live(Document document, Element element) {
        return document != null && element != null && !document.isDisposed()
                && element.document == document;
    }

    private static double currentLiftCss(Document document, Element card, Element visual) {
        double committed = committedLiftCss(document, card, visual);
        return Double.isFinite(committed) ? committed : storedLiftCss(card);
    }

    private static double committedLiftCss(Document document, Element card, Element visual) {
        if (!live(document, card) || !live(document, visual)) return Double.NaN;
        var cardWorld = AuiDom.committedWorldTransform(card);
        var visualWorld = AuiDom.committedWorldTransform(visual);
        if (cardWorld == null || visualWorld == null) return Double.NaN;
        double scale = document.getViewport() == null ? 1.0 : document.getViewport().renderScale();
        if (!Double.isFinite(scale) || Math.abs(scale) < 1.0e-6) scale = 1.0;
        double lift = (visualWorld.m31() - cardWorld.m31()) / scale;
        return Double.isFinite(lift) ? lift : Double.NaN;
    }

    private static void rememberCommittedLift(Document document, Element card, Element visual) {
        double lift = committedLiftCss(document, card, visual);
        if (!Double.isFinite(lift) || !live(document, card)) return;
        String encoded = Double.toString(lift);
        if (!encoded.equals(card.getAttribute(LIFT_CSS))) card.setAttribute(LIFT_CSS, encoded);
    }

    private static double storedLiftCss(Element card) {
        if (card == null) return 0.0;
        try {
            double stored = Double.parseDouble(card.getAttribute(LIFT_CSS));
            return Double.isFinite(stored) ? stored : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static String translateY(double cssY) {
        return "translateY(" + Double.toString(cssY) + "px)";
    }
}
