package com.minesystem.client.ui;

import javax.annotation.Nullable;

/**
 * Pulls a leading expression tag out of a streaming reply.
 *
 * <p>The convention is that a reply may begin with a tag like {@code [e:smile]},
 * naming one of the persona's expressions. It is at the start, and there is at most
 * one per reply: the tag states the attitude of the whole line, and a tag appearing
 * mid-sentence would make the portrait flicker while the text arrives.
 *
 * <p>Streaming is the reason this is a stateful object rather than a regex. A chunk
 * boundary can fall inside the tag — {@code "[e:sm"} now, {@code "ile] 你好"} next —
 * so the text cannot be emitted as it arrives if a tag might still be forming. The
 * solution is to hold back only the inconclusive prefix: while the buffer starts
 * with {@code "["} and has not yet resolved into a tag or into ordinary text, the
 * display shows nothing and waits. That is at most a few characters' delay, and it
 * avoids both showing a tag and showing text that then has to be taken back.
 *
 * <p>Once resolved, {@link #displayText()} returns the reply with the tag removed,
 * ready to be written to the bubble as-is. Every call is idempotent, which suits a
 * caller that flushes on every rendered frame.
 */
public final class ExpressionTagStream {

    /** Longest a tag may be before it is treated as ordinary text. */
    private static final int MAX_TAG_CHARS = 48;

    private final String prefix;

    /** True once the leading text can no longer become a tag. */
    private boolean resolved;
    /** The expression named by the tag, or null when there was none. */
    private String expression;
    /** Index in the buffer where the visible reply starts. */
    private int bodyStart;

    public ExpressionTagStream() {
        this("e:");
    }

    /** Test seam: the tag form is fixed in practice, but keeping it injectable
     * makes the prefix/body logic readable against the literal it parses. */
    ExpressionTagStream(String prefix) {
        this.prefix = prefix;
    }

    /**
     * Feeds the whole buffer (not a delta) and returns the expression to switch to
     * when the tag has just been resolved for the first time.
     *
     * <p>Whole-buffer input rather than deltas keeps this stateless in the caller's
     * terms: it can be handed the same accumulated text on every frame without
     * double-counting.
     */
    @Nullable
    public String accept(String buffer) {
        if (resolved) return null;
        if (buffer == null) return null;

        String trimmedLeading = stripLeading(buffer);

        if (trimmedLeading.isEmpty()) return null;          // nothing to judge yet
        if (trimmedLeading.charAt(0) != '[') {
            // Ordinary reply; the tag was never going to appear.
            resolved = true;
            bodyStart = buffer.length() - trimmedLeading.length();
            return null;
        }

        int close = trimmedLeading.indexOf(']');
        if (close < 0) {
            // Could still be a tag in progress. Only give up if it has grown far too
            // long to be one, which means the model is writing bracket prose.
            if (trimmedLeading.length() > MAX_TAG_CHARS) {
                resolved = true;
                bodyStart = buffer.length() - trimmedLeading.length();
            }
            return null;
        }
        if (close > MAX_TAG_CHARS) {
            resolved = true;
            bodyStart = buffer.length() - trimmedLeading.length();
            return null;
        }

        String inner = trimmedLeading.substring(1, close).strip();
        String name = null;
        if (inner.toLowerCase(java.util.Locale.ROOT).startsWith(prefix)) {
            name = inner.substring(prefix.length()).strip();
        }

        resolved = true;
        if (name == null || name.isEmpty()) {
            // "[...]" that is not one of ours: leave it in the text untouched, since
            // the author may legitimately have written brackets.
            bodyStart = buffer.length() - trimmedLeading.length();
            return null;
        }

        expression = name;
        // Start right after the tag. The separating space is trimmed at display time
        // rather than here: streaming may deliver "]" before the space exists, so a
        // decision made now would be based on a buffer that is still growing.
        bodyStart = buffer.length() - trimmedLeading.length() + close + 1;
        return name;
    }

    /** True once the leading text has been classified one way or the other. */
    public boolean isResolved() {
        return resolved;
    }

    /** The expression named by the tag, or null when there was none. */
    @Nullable
    public String expression() {
        return expression;
    }

    /**
     * True while the reply is being withheld because a tag may still be forming.
     * The caller can show a placeholder rather than an empty bubble.
     */
    public boolean isHoldingBack(String buffer) {
        return !resolved && buffer != null && buffer.length() > 0;
    }

    /**
     * The visible reply: the buffer with any leading expression tag removed, and
     * without the whitespace that separated the tag from the text.
     *
     * <p>Leading whitespace is only dropped when a tag was actually removed. An
     * ordinary reply keeps its own spacing, which may be meaningful.
     */
    public String displayText(String buffer) {
        if (buffer == null) return "";
        if (!resolved) return "";
        int start = Math.min(bodyStart, buffer.length());
        String body = buffer.substring(start);
        if (expression != null) {
            int i = 0;
            while (i < body.length() && Character.isWhitespace(body.charAt(i))) i++;
            body = body.substring(i);
        }
        return body;
    }

    /** Removes any leading tag from a complete string, for replay of stored history. */
    public static String stripLeadingTag(String text) {
        if (text == null) return "";
        ExpressionTagStream stream = new ExpressionTagStream();
        stream.accept(text);
        // A complete message always resolves; if it somehow does not, showing the
        // original is better than showing nothing.
        return stream.isResolved() ? stream.displayText(text) : text;
    }

    /** The expression a complete string names, or null. For replay and tests. */
    @Nullable
    public static String expressionOf(String text) {
        if (text == null) return null;
        ExpressionTagStream stream = new ExpressionTagStream();
        return stream.accept(text);
    }

    private static String stripLeading(String value) {
        int i = 0;
        while (i < value.length() && Character.isWhitespace(value.charAt(i))) i++;
        return value.substring(i);
    }
}
