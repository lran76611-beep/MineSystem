package com.minesystem.client.ui;

import com.minesystem.avatar.HudBubbleLifetime;
import com.minesystem.avatar.HudSentenceTimeline;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/** Local presentation only: never acknowledges a reply or touches runtime HUD/voice state. */
public final class SettingsHudPreview {
    private record Content(String portrait, String line, String corner, int size, int chars, int seconds,
                           String mode, int speed, String pinSide) { }
    private static final class State {
        Content content;
        final HudSentenceTimeline timeline = new HudSentenceTimeline();
        String paintedLine;
        long startedAt;
        long finishedAt = -1;
        int remainingPercent = -1;
        boolean hidden;
        Boolean timerVisible;
    }
    private static final Map<Document, State> STATES = new WeakHashMap<>();
    private SettingsHudPreview() { }

    public static void replay(Document document) {
        STATES.remove(document);
    }

    /** Legacy callers retain the bubble-only, code-point-bounded preview. */
    public static boolean frame(Document document, String portraitSrc, String realLine, String corner,
                                int size, int chars, int seconds, long now) {
        return frame(document, portraitSrc, realLine, corner, size, chars, seconds, "bubble", 8, "right", now);
    }

    public static boolean frame(Document document, String portraitSrc, String realLine, String corner,
                                int size, int chars, int seconds, String mode, int speed, String pinSide, long now) {
        if (document == null || document.isDisposed()) return false;
        Element stage = document.getElementById("hudPreview");
        Element bubble = document.getElementById("hudPreviewBubble");
        if (stage == null || bubble == null) return false;
        boolean subtitle = "subtitle".equals(mode);
        speed = Math.max(4, Math.min(16, speed));
        Content content = new Content(portraitSrc, realLine, corner, size, Math.max(1, chars), Math.max(0, seconds),
                subtitle ? "subtitle" : "bubble", speed, "left".equals(pinSide) ? "left" : "right");
        State state = STATES.computeIfAbsent(document, ignored -> new State());
        boolean changed = !content.equals(state.content);
        if (changed) {
            state.content = content;
            state.startedAt = now;
            state.finishedAt = -1;
            state.remainingPercent = -1;
            state.timerVisible = null;
            state.paintedLine = null;
            state.hidden = false;
            stage.setAttribute("data-corner", corner);
            stage.setAttribute("data-mode", content.mode());
            stage.setAttribute("data-speed", Integer.toString(speed));
            stage.setAttribute("data-pin-side", content.pinSide());
            stage.setAttribute("data-size", Integer.toString(size));
            stage.setAttribute("data-countdown", seconds <= 0 ? "until-next" : Integer.toString(seconds));
            Element portrait = document.getElementById("hudPreviewPortrait");
            if (portrait != null) {
                if (portraitSrc == null || portraitSrc.isBlank()) portrait.removeAttribute("src");
                else portrait.setAttribute("src", portraitSrc);
                portrait.setInlineStyleProperty("height", size + "px");
                portrait.setInlineStyleProperty("width", Math.round(size * 0.75f) + "px");
            }
            Element pin = document.getElementById("hudPreviewPin");
            if (pin != null) AuiDom.setText(pin, bounded(realLine, 240));
            paintLayout(stage, portrait, bubble, pin, content);
            state.timeline.begin(1L, false);
            if (subtitle) {
                state.timeline.append(realLine, now, speed, 1600L);
                state.timeline.end(now, speed, 1600L);
            }
            bubble.removeInlineStyleProperty("display");
            AuiDom.touch(stage);
        }
        if (subtitle) {
            state.timeline.tick(now, speed, 1600L);
            var current = state.timeline.current();
            if (current != null) paint(bubble, state, current.text());
            else if (state.finishedAt < 0) {
                state.finishedAt = now;
                if (state.paintedLine == null) paint(bubble, state, "");
            }
        } else paint(bubble, state, bounded(realLine, content.chars()));
        boolean playing = subtitle && state.finishedAt < 0;
        long countdownStart = subtitle ? state.finishedAt : state.startedAt;
        long elapsed = playing ? 0L : Math.max(0, now - countdownStart);
        long deadline = playing ? Long.MAX_VALUE : HudBubbleLifetime.deadline(countdownStart, content.seconds());
        boolean hidden = !playing && content.seconds() > 0 && now >= deadline;
        if (state.hidden != hidden) {
            bubble.setInlineStyleProperty("display", hidden ? "none" : "block");
            state.hidden = hidden;
        }
        int percent = content.seconds() <= 0 || playing ? 100
                : (int) Math.max(0L, 100L - Math.min(100L, elapsed * 100L / (content.seconds() * 1000L)));
        Element timer = document.getElementById("hudPreviewTimer");
        if (timer != null) {
            boolean visible = content.seconds() > 0 && !playing;
            if (!Boolean.valueOf(visible).equals(state.timerVisible)) {
                timer.setInlineStyleProperty("display", visible ? "block" : "none");
                state.timerVisible = visible;
            }
            if (state.remainingPercent != percent) {
                timer.setInlineStyleProperty("width", percent + "%");
                state.remainingPercent = percent;
            }
        }
        return changed;
    }

    /**
     * Places the reply on the mock game screen for the chosen presentation.
     *
     * <p>Written inline rather than through {@code [data-mode]} / {@code [data-corner]} selectors: this
     * engine evaluates attribute and class selectors once, so a stylesheet rule keyed on them would keep
     * showing whichever presentation the page opened with. The data attributes stay for tests and tools.
     */
    static void paintLayout(Element stage, Element portrait, Element bubble, Element pin, Content content) {
        boolean subtitle = "subtitle".equals(content.mode());
        String corner = content.corner() == null ? "bottom_right" : content.corner();
        boolean right = corner.endsWith("_right");
        boolean top = corner.startsWith("top_");
        if (subtitle) {
            stage.setInlineStyleProperty("flex-direction", "column");
            stage.setInlineStyleProperty("justify-content", "flex-end");
            stage.setInlineStyleProperty("align-items", "center");
            stage.setInlineStyleProperty("padding-bottom", "3.6rem");
        } else {
            stage.setInlineStyleProperty("flex-direction", right ? "row-reverse" : "row");
            stage.setInlineStyleProperty("justify-content", "flex-start");
            stage.setInlineStyleProperty("align-items", top ? "flex-start" : "flex-end");
            stage.setInlineStyleProperty("padding-bottom", "1rem");
        }
        if (portrait != null) portrait.setInlineStyleProperty("display", subtitle ? "none" : "block");
        bubble.setInlineStyleProperty("max-width", subtitle ? "62%" : "45%");
        // AUI wraps against a definite width, not only a maximum, including after a pane resize.
        bubble.setInlineStyleProperty("width", subtitle ? "62%" : "45%");
        bubble.setInlineStyleProperty("box-sizing", "border-box");
        bubble.setInlineStyleProperty("word-break", "break-all");
        bubble.setInlineStyleProperty("background", subtitle ? "rgba(18, 20, 34, 0.78)" : "rgba(252, 251, 250, 0.95)");
        bubble.setInlineStyleProperty("color", subtitle ? "#ECEEF6" : "#2F2B33");
        bubble.setInlineStyleProperty("border-left-color", subtitle ? "#E8B65A" : "#D9A441");
        if (pin != null) {
            if ("left".equals(content.pinSide())) {
                pin.removeInlineStyleProperty("right");
                pin.setInlineStyleProperty("left", "1.2%");
            } else {
                pin.removeInlineStyleProperty("left");
                pin.setInlineStyleProperty("right", "1.2%");
            }
            AuiDom.touch(pin);
        }
        if (portrait != null) AuiDom.touch(portrait);
        AuiDom.touch(bubble);
    }

    private static void paint(Element bubble, State state, String text) {
        if (Objects.equals(state.paintedLine, text)) return;
        AuiDom.setText(bubble, text);
        state.paintedLine = text;
    }

    private static String bounded(String text, int chars) {
        if (text == null) return "";
        return text.codePointCount(0, text.length()) <= chars ? text
                : text.substring(0, text.offsetByCodePoints(0, chars)) + "…";
    }
}
