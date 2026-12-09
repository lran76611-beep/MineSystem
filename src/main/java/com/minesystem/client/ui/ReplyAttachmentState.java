package com.minesystem.client.ui;

/**
 * State for a chat page that attaches to a reply it did not start.
 *
 * <p>The attached page receives the loop's whole accumulated buffer on every render
 * frame. This object owns the expression parser and remembers the visible text so a
 * repeated poll does not rewrite the DOM. It has no client or DOM dependency, which
 * keeps the cross-screen lifecycle testable without launching Minecraft.
 */
public final class ReplyAttachmentState {

    /** Result of accepting one whole-buffer snapshot. */
    public record Frame(String expression, String visible, boolean changed) {
    }

    private ExpressionTagStream tags = new ExpressionTagStream();
    private String shown = "";

    /** Starts following a new reply and resolves the snapshot available at attach time. */
    public Frame begin(String raw) {
        tags = new ExpressionTagStream();
        shown = "";
        String expression = tags.accept(raw);
        String visible = visibleText(raw);
        shown = visible;
        return new Frame(expression, visible, !visible.isEmpty());
    }

    /** Accepts the next whole-buffer snapshot, returning only a newly visible body. */
    public Frame update(String raw) {
        String expression = tags.accept(raw);
        String visible = visibleText(raw);
        boolean changed = !visible.isEmpty() && !visible.equals(shown);
        if (changed) shown = visible;
        return new Frame(expression, visible, changed);
    }

    /** The last visible body accepted by this attachment. */
    public String shown() {
        return shown;
    }

    private String visibleText(String raw) {
        if (tags.isHoldingBack(raw)) return "";
        return tags.displayText(raw);
    }
}
