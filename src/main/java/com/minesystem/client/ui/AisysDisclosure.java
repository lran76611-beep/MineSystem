package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** Native AUI height/chevron animator for disclosure bodies. */
@OnlyIn(Dist.CLIENT)
public final class AisysDisclosure {
    private static final double DURATION_MILLIS = 220.0;
    private static final double ENTRANCE_OFFSET = 2.0;
    private static final double OFFSET_OVERSHOOT = 0.6;
    private static final Map<Document, List<WeakReference<State>>> ACTIVE = new WeakHashMap<>();

    private AisysDisclosure() {
    }

    /**
     * Wraps an existing body in a clipping element and installs its disclosure click handler.
     * The caller owns the head/clip insertion order and any lazy-load-once policy.
     */
    public static Element wrap(Document document, Element head, Element chevron, Element body,
                               Element messages, Runnable beforeOpen) {
        if (document == null || document.isDisposed() || head == null || chevron == null
                || body == null || messages == null || head.document != document
                || chevron.document != document || body.document != document
                || messages.document != document) return null;

        Element clip = AuiDom.create(document, "div", "disclosure-clip");
        Element spacer = AuiDom.create(document, "div", "disclosure-spacer");
        Element content = AuiDom.create(document, "div", "disclosure-content");
        clip.setInlineStyleProperty("display", "none");
        clip.setInlineStyleProperty("height", "auto");
        clip.setInlineStyleProperty("overflow", "hidden");
        clip.setInlineStyleProperty("position", "relative");
        clip.setInlineStyleProperty("width", "100%");
        clip.setInlineStyleProperty("box-sizing", "border-box");
        clip.setInlineStyleProperty("min-height", "0");
        clip.setInlineStyleProperty("padding", "0");
        clip.setInlineStyleProperty("margin", "0");
        clip.setInlineStyleProperty("transition", "none");
        spacer.setInlineStyleProperty("display", "none");
        spacer.setInlineStyleProperty("height", "0px");
        spacer.setInlineStyleProperty("width", "100%");
        spacer.setInlineStyleProperty("box-sizing", "border-box");
        spacer.setInlineStyleProperty("padding", "0");
        spacer.setInlineStyleProperty("margin", "0");
        content.setInlineStyleProperty("position", "static");
        content.setInlineStyleProperty("width", "100%");
        content.setInlineStyleProperty("box-sizing", "border-box");
        content.setInlineStyleProperty("opacity", "1");
        content.setInlineStyleProperty("transform", "translateY(0px)");
        content.setInlineStyleProperty("pointer-events", "none");
        body.setInlineStyleProperty("display", "none");
        chevron.setInlineStyleProperty("transition", "none");
        chevron.setInlineStyleProperty("transform", "rotate(0deg)");

        Document.runWithContext(document, () -> {
            content.appendChild(body);
            clip.appendChild(spacer);
            clip.appendChild(content);
        });
        State state = new State(head, chevron, body, clip, spacer, content, beforeOpen);
        setAccessibility(state, false);
        head.addEventListener("click", event -> toggle(state));
        return clip;
    }

    /** Advances all live disclosure animations using the monotonic system clock. */
    public static void frame(Document document) {
        if (document == null) return;
        frameAt(document, System.nanoTime() / 1_000_000.0);
    }

    /** Deterministic frame entry point for package-local tests. */
    static void frameAt(Document document, double nowMillis) {
        if (document == null) return;
        if (document.isDisposed()) {
            List<WeakReference<State>> discarded = ACTIVE.remove(document);
            if (discarded != null) {
                for (WeakReference<State> reference : discarded) {
                    State state = reference.get();
                    if (state != null) state.active = false;
                }
            }
            return;
        }
        if (!Double.isFinite(nowMillis)) return;
        List<WeakReference<State>> states = ACTIVE.get(document);
        if (states == null) return;

        Iterator<WeakReference<State>> iterator = states.iterator();
        while (iterator.hasNext()) {
            State state = iterator.next().get();
            if (state == null || !state.active || !isAttached(document, state.clip)) {
                if (state != null) state.active = false;
                iterator.remove();
                continue;
            }
            if (motionReduced(document)) {
                finish(state, state.targetOpen);
                iterator.remove();
                continue;
            }

            if (!state.started) {
                state.started = true;
                state.startedAt = nowMillis;
                state.startHeight = state.paintedHeight;
                state.startAngle = state.paintedAngle;
                state.startOpacity = state.paintedOpacity;
                state.startOffset = state.paintedOffset;
                applyFrame(state, state.startHeight, state.startAngle,
                        state.startOpacity, state.startOffset);
                continue;
            }

            double elapsed = Math.max(0.0, nowMillis - state.startedAt);
            if (!Double.isFinite(elapsed)) elapsed = DURATION_MILLIS;
            if (elapsed >= DURATION_MILLIS) {
                finish(state, state.targetOpen);
                iterator.remove();
                continue;
            }

            double progress = ease(elapsed / DURATION_MILLIS);
            double targetHeight = state.targetOpen ? state.targetHeight : 0.0;
            double targetAngle = state.targetOpen ? 90.0 : 0.0;
            double targetOpacity = state.targetOpen ? 1.0 : 0.0;
            double targetOffset = state.targetOpen ? 0.0 : -ENTRANCE_OFFSET;
            double height = interpolate(state.startHeight, targetHeight, progress);
            double angle = interpolate(state.startAngle, targetAngle, progress);
            double opacity = interpolate(state.startOpacity, targetOpacity, progress);
            double sway = Math.sin(Math.PI * progress) * OFFSET_OVERSHOOT;
            double offset = interpolate(state.startOffset, targetOffset, progress)
                    + (state.targetOpen ? -sway : sway);
            applyFrame(state, height, angle, opacity, offset);
        }
        if (states.isEmpty()) ACTIVE.remove(document);
    }

    private static void toggle(State state) {
        Document document = state.head.document;
        if (document == null || document.isDisposed() || !isAttached(document, state.clip)) {
            state.active = false;
            removeActive(state, document);
            return;
        }
        if (ancestorGatesInteraction(state.head)) return;

        boolean wasActive = state.active;
        double pinnedHeight = currentHeight(state);
        double pinnedAngle = state.paintedAngle;
        double pinnedOpacity = state.paintedOpacity;
        double pinnedOffset = state.paintedOffset;
        boolean opening = !state.targetOpen;
        state.targetOpen = opening;
        state.paintedHeight = pinnedHeight;
        state.paintedAngle = finiteOr(pinnedAngle, opening ? 0.0 : 90.0);
        state.paintedOpacity = clamp01(finiteOr(pinnedOpacity, opening ? 0.0 : 1.0));
        state.paintedOffset = finiteOr(pinnedOffset, opening ? ENTRANCE_OFFSET : 0.0);
        state.started = false;
        setAccessibility(state, opening);

        if (opening && state.beforeOpen != null) state.beforeOpen.run();
        if (opening && !wasActive) {
            if (!state.hasMeasuredNaturalHeight) {
                prepareFlowMeasurement(state);
                commitLayout(document);
                double naturalHeight = state.clip.getBoundingClientRect().height;
                if (!Double.isFinite(naturalHeight) || naturalHeight < 0.0) naturalHeight = 0.0;
                if (naturalHeight > 0.0) naturalHeight = Math.max(naturalHeight, bodyOuterHeight(state));
                state.targetHeight = naturalHeight;
                state.hasMeasuredNaturalHeight = naturalHeight > 0.0;
            } else {
                state.body.setInlineStyleProperty("display", "block");
                state.clip.setInlineStyleProperty("display", "block");
                state.clip.setInlineStyleProperty("height", "auto");
                state.clip.setInlineStyleProperty("pointer-events", "none");
            }
            state.paintedOpacity = 0.0;
            state.paintedOffset = ENTRANCE_OFFSET;
            state.paintedAngle = 0.0;
            prepareTransition(state, pinnedHeight);
            applyFrame(state, pinnedHeight, state.paintedAngle, state.paintedOpacity, state.paintedOffset);
            AuiDom.touch(state.clip);

            // Hidden ancestors can report zero even though their contents are nonempty. Keep
            // natural flow in that case so the body still appears when the ancestor is shown.
            if (state.targetHeight == 0.0 || motionReduced(document)) {
                finish(state, true);
                removeActive(state, document);
            } else {
                register(state, document);
            }
            return;
        }

        if (!opening && !wasActive) {
            // This is the settled open height (including any nested growth since it was opened).
            state.targetHeight = pinnedHeight;
            prepareTransition(state, pinnedHeight);
            state.hasMeasuredNaturalHeight = pinnedHeight > 0.0;
            AuiDom.touch(state.clip);
        }

        // An active reversal retains its measured target and all painted values. No layout
        // commit, DOM scan, transcript touch, or body style mutation is needed here.
        if (motionReduced(document)) {
            finish(state, opening);
            removeActive(state, document);
        } else {
            register(state, document);
        }
    }

    private static void prepareFlowMeasurement(State state) {
        state.body.setInlineStyleProperty("display", "block");
        state.clip.setInlineStyleProperty("display", "block");
        state.clip.setInlineStyleProperty("height", "auto");
        state.clip.setInlineStyleProperty("pointer-events", "none");
        state.spacer.setInlineStyleProperty("display", "none");
        state.spacer.setInlineStyleProperty("height", "0px");
        state.content.setInlineStyleProperty("position", "static");
        state.content.removeInlineStyleProperty("left");
        state.content.removeInlineStyleProperty("top");
        state.content.setInlineStyleProperty("opacity", "1");
        state.content.setInlineStyleProperty("transform", "translateY(0px)");
        state.content.setInlineStyleProperty("pointer-events", "none");
    }

    private static void prepareTransition(State state, double height) {
        state.clip.setInlineStyleProperty("display", "block");
        state.clip.setInlineStyleProperty("height", "auto");
        state.clip.setInlineStyleProperty("pointer-events", "none");
        state.content.setInlineStyleProperty("position", "absolute");
        state.content.setInlineStyleProperty("left", "0");
        state.content.setInlineStyleProperty("top", "0");
        state.content.setInlineStyleProperty("width", "100%");
        state.content.setInlineStyleProperty("box-sizing", "border-box");
        state.content.setInlineStyleProperty("pointer-events", "none");
        state.spacer.setInlineStyleProperty("display", "block");
        state.spacer.setInlineStyleProperty("height", pixels(height));
        state.clip.setInlineStyleProperty("transition", "none");
        state.chevron.setInlineStyleProperty("transition", "none");
    }

    private static void register(State state, Document document) {
        state.active = true;
        List<WeakReference<State>> states = ACTIVE.computeIfAbsent(document, ignored -> new ArrayList<>());
        for (WeakReference<State> reference : states) {
            if (reference.get() == state) return;
        }
        states.add(new WeakReference<>(state));
    }

    private static void removeActive(State state, Document document) {
        if (document == null) return;
        List<WeakReference<State>> states = ACTIVE.get(document);
        if (states == null) return;
        states.removeIf(reference -> reference.get() == null || reference.get() == state);
        if (states.isEmpty()) ACTIVE.remove(document);
    }

    private static void finish(State state, boolean open) {
        state.active = false;
        state.started = false;
        state.targetOpen = open;
        if (open) {
            state.body.setInlineStyleProperty("display", "block");
            state.clip.setInlineStyleProperty("display", "block");
            state.clip.setInlineStyleProperty("height", "auto");
            state.spacer.setInlineStyleProperty("display", "none");
            state.spacer.setInlineStyleProperty("height", "0px");
            state.content.setInlineStyleProperty("position", "static");
            state.content.removeInlineStyleProperty("left");
            state.content.removeInlineStyleProperty("top");
            state.content.setInlineStyleProperty("opacity", "1");
            state.content.setInlineStyleProperty("transform", "translateY(0px)");
            state.content.removeInlineStyleProperty("pointer-events");
            state.clip.removeInlineStyleProperty("pointer-events");
            state.paintedHeight = finiteOr(state.targetHeight, state.paintedHeight);
            state.paintedAngle = 90.0;
            state.paintedOpacity = 1.0;
            state.paintedOffset = 0.0;
        } else {
            state.body.setInlineStyleProperty("display", "none");
            state.clip.setInlineStyleProperty("display", "none");
            state.clip.setInlineStyleProperty("height", "auto");
            state.spacer.setInlineStyleProperty("display", "none");
            state.spacer.setInlineStyleProperty("height", "0px");
            state.content.setInlineStyleProperty("opacity", "0");
            state.content.setInlineStyleProperty("transform", translation(-ENTRANCE_OFFSET));
            state.paintedHeight = 0.0;
            state.paintedAngle = 0.0;
            state.paintedOpacity = 0.0;
            state.paintedOffset = -ENTRANCE_OFFSET;
        }
        state.clip.setInlineStyleProperty("transition", "none");
        state.chevron.setInlineStyleProperty("transition", "none");
        state.chevron.setInlineStyleProperty("transform", rotation(state.paintedAngle));
        AuiDom.touch(state.clip);
    }

    private static void applyFrame(State state, double height, double angle,
                                   double opacity, double offset) {
        height = Math.max(0.0, finiteOr(height, 0.0));
        angle = Math.max(0.0, Math.min(90.0, finiteOr(angle, 0.0)));
        opacity = clamp01(finiteOr(opacity, 0.0));
        offset = finiteOr(offset, 0.0);
        state.paintedHeight = height;
        state.paintedAngle = angle;
        state.paintedOpacity = opacity;
        state.paintedOffset = offset;
        // The animated height belongs to the empty spacer, never the body/content plane.
        // Opacity and translation are the only content-plane values changed per frame.
        state.spacer.setInlineStyleProperty("height", pixels(height));
        state.content.setInlineStyleProperty("opacity", decimal(opacity));
        state.content.setInlineStyleProperty("transform", translation(offset));
        state.chevron.setInlineStyleProperty("transition", "none");
        state.chevron.setInlineStyleProperty("transform", rotation(angle));
    }

    private static void setAccessibility(State state, boolean open) {
        String key = open ? "minesystem.chat.card.collapse" : "minesystem.chat.card.expand";
        String label = Component.translatable(key).getString();
        state.head.setAttribute("aria-expanded", Boolean.toString(open));
        state.head.setAttribute("aria-label", label);
        state.head.setAttribute("title", label);
    }

    private static double currentHeight(State state) {
        if (state.active) return Math.max(0.0, finiteOr(state.paintedHeight, 0.0));
        if (!state.targetOpen) return 0.0;
        double measured = state.clip.getBoundingClientRect().height;
        return Math.max(0.0, finiteOr(measured, state.paintedHeight));
    }

    private static double bodyOuterHeight(State state) {
        double bodyHeight = state.body.getBoundingClientRect().height;
        double margins = cssPixels(state.body.getComputedStyle().get("margin-top"))
                + cssPixels(state.body.getComputedStyle().get("margin-bottom"));
        double outerHeight = bodyHeight + margins;
        return Double.isFinite(outerHeight) && outerHeight >= 0.0 ? outerHeight : 0.0;
    }

    private static double cssPixels(String value) {
        if (value == null || value.isBlank()) return 0.0;
        String trimmed = value.trim();
        if (trimmed.endsWith("px")) trimmed = trimmed.substring(0, trimmed.length() - 2).trim();
        try {
            double pixels = Double.parseDouble(trimmed);
            return Double.isFinite(pixels) ? pixels : 0.0;
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static double ease(double progress) {
        double x = Math.max(0.0, Math.min(1.0, progress));
        return x * x * (3.0 - 2.0 * x);
    }

    private static double interpolate(double from, double to, double progress) {
        double value = from + (to - from) * progress;
        return Double.isFinite(value) ? value : to;
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static String pixels(double value) {
        return String.format(Locale.ROOT, "%.4fpx", Math.max(0.0, finiteOr(value, 0.0)));
    }

    private static String decimal(double value) {
        return String.format(Locale.ROOT, "%.4f", clamp01(finiteOr(value, 0.0)));
    }

    private static String translation(double pixels) {
        return String.format(Locale.ROOT, "translateY(%.4fpx)", finiteOr(pixels, 0.0));
    }

    private static String rotation(double degrees) {
        return String.format(Locale.ROOT, "rotate(%.4fdeg)", finiteOr(degrees, 0.0));
    }

    private static double finiteOr(double value, double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static void commitLayout(Document document) {
        Document.runWithContext(document, () -> {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static boolean ancestorGatesInteraction(Element head) {
        // AUI hit-tests descendants independently: pointer-events on the plane alone
        // does not gate a nested header. Check ancestors only, so this header can reverse.
        for (Element parent = head.parentElement; parent != null; parent = parent.parentElement) {
            String classes = parent.getAttribute("class");
            if (classes == null || !List.of(classes.trim().split("\\s+")).contains("disclosure-clip")) continue;
            if ("none".equals(parent.getInlineStylePropertyValue("display"))
                    || "none".equals(parent.getInlineStylePropertyValue("pointer-events"))) return true;
        }
        return false;
    }

    private static boolean motionReduced(Document document) {
        Element root = document.documentElement;
        if (root == null) return false;
        String className = root.getAttribute("class");
        if (className == null || className.isBlank()) return false;
        for (String name : className.trim().split("\\s+")) {
            if ("motion-reduced".equals(name)) return true;
        }
        return false;
    }

    private static boolean isAttached(Document document, Element element) {
        if (document == null || element == null || document.documentElement == null) return false;
        for (Element current = element; current != null; current = current.parentElement) {
            if (current == document.documentElement) return true;
        }
        return false;
    }

    private static final class State {
        private final Element head;
        private final Element chevron;
        private final Element body;
        private final Element clip;
        private final Element spacer;
        private final Element content;
        private final Runnable beforeOpen;
        private boolean targetOpen;
        private boolean active;
        private boolean hasMeasuredNaturalHeight;
        private boolean started;
        private double startedAt;
        private double startHeight;
        private double startAngle;
        private double startOpacity;
        private double startOffset;
        private double targetHeight;
        private double paintedHeight;
        private double paintedAngle;
        private double paintedOpacity;
        private double paintedOffset;

        private State(Element head, Element chevron, Element body, Element clip, Element spacer,
                      Element content, Runnable beforeOpen) {
            this.head = head;
            this.chevron = chevron;
            this.body = body;
            this.clip = clip;
            this.spacer = spacer;
            this.content = content;
            this.beforeOpen = beforeOpen;
        }
    }
}
