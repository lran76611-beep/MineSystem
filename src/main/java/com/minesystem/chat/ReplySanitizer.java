package com.minesystem.chat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes a model's leaked planning from a reply.
 *
 * <p>Some models - the reasoning-flavoured variants reachable through compatible
 * gateways - emit their planning as ordinary reply text instead of keeping it out
 * of the answer. What arrives is then a planning paragraph followed by the line
 * they actually meant to say, most often separated by a blank line and carrying a
 * second expression tag:
 *
 * <pre>
 * [e:smile] 恭喜你，看来你成功了，真厉害！我观察到你达到了目标，做得很好。
 *
 * [e:smile] 弄得挺像那么回事。有了能遮风避雨的地方，今晚你总算不用露宿荒野了。
 * </pre>
 *
 * <p>The repair is anchored on the persona's own contract rather than on guessing
 * from the wording: a reply begins with exactly one expression tag. Two tags - or
 * one that is not at the start - therefore cannot be a well-formed reply, and
 * everything before the last tag is not part of what the character said. A
 * reply that already satisfies the contract is returned untouched, so this can be
 * applied to every reply without changing the normal case.
 *
 * <p>It cannot help when a reply contains no tag at all (a model that ignored the
 * tag instruction while leaking) or when the leaked paragraph carries the only
 * tag; those are reported by the caller's own checks rather than silently
 * half-repaired here. Choosing a model that does not leak is the real fix.
 */
public final class ReplySanitizer {

    /** The persona's expression tag, e.g. {@code [e:idle]}. */
    private static final Pattern TAG = Pattern.compile("\\[\\s*[eE]\\s*:[^\\]]*\\]");
    /** A blank line: the persona contract forbids them, so one means the model split. */
    private static final Pattern BLANK_LINE = Pattern.compile("\\n\\s*\\n");

    private ReplySanitizer() {
    }

    /**
     * @return the part of {@code text} the character actually said, or the text
     *         unchanged when it is already well formed
     */
    public static String clean(String text) {
        if (text == null) return "";
        String result = text;

        Matcher tags = TAG.matcher(result);
        int lastTagStart = -1;
        String lastTag = null;
        while (tags.find()) {
            lastTagStart = tags.start();
            lastTag = tags.group();
        }

        // A tag that is not at the very beginning means something came first, and the
        // contract says nothing should.
        if (lastTagStart > 0) {
            result = result.substring(lastTagStart);
        }

        // Two blocks means the model wrote a paragraph and then the line; the reply is
        // the line. A tag is re-attached when the surviving block lost it.
        String[] blocks = BLANK_LINE.split(result);
        if (blocks.length > 1) {
            String last = blocks[blocks.length - 1].strip();
            if (!last.isEmpty()) {
                if (lastTag != null && !TAG.matcher(last).find()) {
                    last = lastTag + " " + last;
                }
                result = last;
            }
        }

        return result.strip();
    }

    /**
     * Normalizes first-meeting formatting without treating paragraph breaks as planning.
     * The caller checks both the raw and normalized text before publishing anything;
     * deleting a prefix here would silently turn a complete introduction into its closing.
     */
    public static String cleanFirstMeeting(String text) {
        if (text == null) return "";
        Matcher tags = TAG.matcher(text.strip());
        StringBuilder result = new StringBuilder();
        boolean first = true;
        while (tags.find()) {
            tags.appendReplacement(result, first ? Matcher.quoteReplacement(tags.group()) : "");
            first = false;
        }
        tags.appendTail(result);
        // Keep every spoken paragraph and the first expression, not only the last block/tag.
        return result.toString().replaceAll("\\s*[\\r\\n]+\\s*", " ").strip();
    }

    /** True when {@link #clean} would change the text, for logging. */
    public static boolean looksLeaked(String text) {
        if (text == null) return false;
        return !clean(text).equals(text.strip());
    }
}
