package com.minesystem.agent;

/**
 * Reads a {@code speak} call's arguments while they are still arriving, so what she says can reach
 * the bubble and the voice as it is written rather than after the call is complete.
 *
 * <p>Only the first top-level object is read, and only its {@code expression} and {@code text}
 * strings. Everything else is skipped without being understood: the arguments are a model's
 * output, and a stream that can be cut at any byte must never throw - the complete arguments are
 * read properly once the call has arrived, and that reading is what is stored.
 */
final class SpeakStream {

    interface Listener {
        /** The expression, once its string has closed. */
        void onExpression(String expression);

        /** The next piece of the spoken text, already unescaped. */
        void onText(String delta);
    }

    private enum State { START, KEY_OR_END, IN_KEY, COLON, VALUE, IN_STRING, IN_OTHER, AFTER_VALUE, DONE }

    private final Listener listener;
    private State state = State.START;
    private final StringBuilder key = new StringBuilder();
    private final StringBuilder value = new StringBuilder();
    private String field = "";
    private boolean escape;
    /** Remaining hex digits of a backslash-u escape, or -1. */
    private int unicodeLeft = -1;
    private int unicode;
    /** A high surrogate waiting for its partner. */
    private char pendingHigh;
    /** Nesting inside a skipped object or array value, and whether that skip is inside a string. */
    private int otherDepth;
    private boolean otherInString;
    private boolean otherEscape;

    SpeakStream(Listener listener) {
        this.listener = listener;
    }

    void feed(String piece) {
        if (piece == null) return;
        for (int i = 0; i < piece.length() && state != State.DONE; i++) step(piece.charAt(i));
        flush();
    }

    /** Text decoded from one piece goes out as one delta, not a character at a time. */
    private final StringBuilder pendingText = new StringBuilder();

    private void flush() {
        if (pendingText.length() == 0) return;
        String out = pendingText.toString();
        pendingText.setLength(0);
        listener.onText(out);
    }

    private void step(char c) {
        switch (state) {
            case START -> {
                if (c == '{') state = State.KEY_OR_END;
            }
            case KEY_OR_END -> {
                if (c == '"') {
                    key.setLength(0);
                    escape = false;
                    state = State.IN_KEY;
                } else if (c == '}') {
                    state = State.DONE;
                }
            }
            case IN_KEY -> {
                if (escape) {
                    key.append(c);
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    field = key.toString();
                    state = State.COLON;
                } else {
                    key.append(c);
                }
            }
            case COLON -> {
                if (c == ':') state = State.VALUE;
            }
            case VALUE -> {
                if (Character.isWhitespace(c)) return;
                if (c == '"') {
                    value.setLength(0);
                    escape = false;
                    unicodeLeft = -1;
                    pendingHigh = 0;
                    state = State.IN_STRING;
                } else if (c == '{' || c == '[') {
                    otherDepth = 1;
                    otherInString = false;
                    otherEscape = false;
                    state = State.IN_OTHER;
                } else if (c == '}') {
                    state = State.DONE;
                } else {
                    // A number or a literal: skipped up to the separator.
                    otherDepth = 0;
                    state = State.IN_OTHER;
                }
            }
            case IN_STRING -> stringChar(c);
            case IN_OTHER -> otherChar(c);
            case AFTER_VALUE -> {
                if (c == ',') state = State.KEY_OR_END;
                else if (c == '}') state = State.DONE;
            }
            case DONE -> { }
        }
    }

    private void stringChar(char c) {
        if (unicodeLeft > 0) {
            int digit = Character.digit(c, 16);
            unicode = unicode * 16 + Math.max(0, digit);
            if (--unicodeLeft == 0) {
                unicodeLeft = -1;
                emit((char) unicode);
            }
            return;
        }
        if (escape) {
            escape = false;
            switch (c) {
                // A line is one bubble; a newline inside it would read as the start of the next.
                case 'n' -> emit(' ');
                case 't' -> emit('\t');
                case 'r' -> { }
                case 'b', 'f' -> { }
                case 'u' -> {
                    unicodeLeft = 4;
                    unicode = 0;
                }
                default -> emit(c);
            }
            return;
        }
        if (c == '\\') {
            escape = true;
        } else if (c == '"') {
            if (pendingHigh != 0) {
                pendingHigh = 0;
            }
            if ("expression".equals(field)) {
                flush();
                listener.onExpression(value.toString());
            }
            state = State.AFTER_VALUE;
        } else {
            emit(c);
        }
    }

    private void emit(char c) {
        String out;
        if (Character.isHighSurrogate(c)) {
            pendingHigh = c;
            return;
        }
        if (Character.isLowSurrogate(c) && pendingHigh != 0) {
            out = new String(new char[]{pendingHigh, c});
        } else {
            out = String.valueOf(c);
        }
        pendingHigh = 0;
        if ("text".equals(field)) pendingText.append(out);
        else if ("expression".equals(field)) value.append(out);
    }

    private void otherChar(char c) {
        if (otherDepth == 0) {
            // A bare literal ends at the separator, which also belongs to the object.
            if (c == ',') state = State.KEY_OR_END;
            else if (c == '}') state = State.DONE;
            return;
        }
        if (otherInString) {
            if (otherEscape) otherEscape = false;
            else if (c == '\\') otherEscape = true;
            else if (c == '"') otherInString = false;
            return;
        }
        if (c == '"') otherInString = true;
        else if (c == '{' || c == '[') otherDepth++;
        else if (c == '}' || c == ']') {
            if (--otherDepth == 0) state = State.AFTER_VALUE;
        }
    }
}
