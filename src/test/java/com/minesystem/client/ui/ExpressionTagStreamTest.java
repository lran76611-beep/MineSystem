package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Leading expression tag parsing.
 *
 * <p>The cases that matter are the streaming ones. The tag may be split across
 * chunks at any point, and while it is incomplete the reply must not be shown —
 * otherwise "[e:sm" appears in the bubble. But withholding must also end: a reply
 * that merely opens with a bracket has to appear, not hang.
 */
class ExpressionTagStreamTest {

    /** Feeds a reply one character at a time, as a stream would. */
    private static String streamCharByChar(ExpressionTagStream stream, String full) {
        String shown = "";
        for (int i = 1; i <= full.length(); i++) {
            stream.accept(full.substring(0, i));
            shown = stream.displayText(full.substring(0, i));
        }
        return shown;
    }

    @Test
    void tagIsRemovedAndReported() {
        ExpressionTagStream stream = new ExpressionTagStream();
        assertEquals("smile", stream.accept("[e:smile] 我看过了。"));
        assertEquals("我看过了。", stream.displayText("[e:smile] 我看过了。"));
    }

    @Test
    void aReplyWithoutATagIsShownUnchanged() {
        ExpressionTagStream stream = new ExpressionTagStream();
        assertNull(stream.accept("我看过了。"));
        assertEquals("我看过了。", stream.displayText("我看过了。"));
    }

    @Test
    void aTagSplitAcrossChunksNeverLeaksIntoTheText() {
        String full = "[e:downcast] 那边还没去过。";
        ExpressionTagStream stream = new ExpressionTagStream();
        String shown = streamCharByChar(stream, full);

        assertEquals("downcast", stream.expression());
        assertEquals("那边还没去过。", shown);
        // The decisive check: no partial tag was ever displayed.
        assertFalse(shown.contains("["), "a partial tag must never reach the bubble");
        assertFalse(shown.contains("e:"), "a partial tag must never reach the bubble");
    }

    @Test
    void textIsWithheldWhileATagCouldStillBeForming() {
        ExpressionTagStream stream = new ExpressionTagStream();
        // Resolving "[e:smile]" requires seeing the closing bracket.
        stream.accept("[e:sm");
        assertTrue(stream.isHoldingBack("[e:sm"), "an unfinished tag must hold the text back");
        assertEquals("", stream.displayText("[e:sm"));

        stream.accept("[e:smile]");
        assertTrue(stream.isResolved());
        assertFalse(stream.isHoldingBack("[e:smile]"));
    }

    @Test
    void ordinaryBracketTextIsNotSwallowed() {
        // Some models write brackets; only a recognised tag may be removed.
        ExpressionTagStream stream = new ExpressionTagStream();
        assertNull(stream.accept("[重要] 这里很危险。"));
        assertEquals("[重要] 这里很危险。", stream.displayText("[重要] 这里很危险。"));
    }

    @Test
    void anUnfinishedBracketThatGrowsTooLongIsReleased() {
        // Guards against a reply starting with an unclosed "[" hanging forever.
        ExpressionTagStream stream = new ExpressionTagStream();
        String text = "[" + "x".repeat(80);
        stream.accept(text);
        assertTrue(stream.isResolved(), "an over-long bracket run must resolve to plain text");
        assertEquals(text, stream.displayText(text));
    }

    @Test
    void theTagIsOnlyRecognisedAtTheStart() {
        // Mid-sentence tags are not part of the convention and must be left alone,
        // or the portrait would flicker as the sentence streams in.
        String text = "我先想想。[e:smile] 好了。";
        ExpressionTagStream stream = new ExpressionTagStream();
        assertNull(stream.accept(text));
        assertEquals(text, stream.displayText(text));
    }

    @Test
    void acceptIsIdempotentSoTheCallerCanFlushEveryFrame() {
        ExpressionTagStream stream = new ExpressionTagStream();
        assertEquals("smile", stream.accept("[e:smile] 嗯。"));
        // The caller flushes on every rendered frame; the switch must be reported once.
        assertNull(stream.accept("[e:smile] 嗯。"));
        assertNull(stream.accept("[e:smile] 嗯。"));
        assertEquals("嗯。", stream.displayText("[e:smile] 嗯。"));
    }

    @Test
    void leadingWhitespaceBeforeTheTagIsTolerated() {
        ExpressionTagStream stream = new ExpressionTagStream();
        assertEquals("smile", stream.accept("  \n[e:smile] 嗯。"));
        assertEquals("嗯。", stream.displayText("  \n[e:smile] 嗯。"));
    }

    @Test
    void staticHelpersForReplayHandleBothShapes() {
        assertEquals("smile", ExpressionTagStream.expressionOf("[e:smile] 好。"));
        assertEquals("好。", ExpressionTagStream.stripLeadingTag("[e:smile] 好。"));
        assertNull(ExpressionTagStream.expressionOf("没有标签。"));
        assertEquals("没有标签。", ExpressionTagStream.stripLeadingTag("没有标签。"));
        assertEquals("", ExpressionTagStream.stripLeadingTag(null));
    }

    @Test
    void anEmptyTagNameIsNotATag() {
        ExpressionTagStream stream = new ExpressionTagStream();
        assertNull(stream.accept("[e:] 嗯。"));
        assertEquals("[e:] 嗯。", stream.displayText("[e:] 嗯。"));
    }
}
