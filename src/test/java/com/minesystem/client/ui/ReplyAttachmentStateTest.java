package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lifecycle contract for a chat page that opens after another surface started the reply.
 *
 * <p>The page polls the loop's accumulated text rather than receiving the original callback.
 * The first poll may be empty, a tag may be split across polls, and later polls must not
 * repaint unchanged text. These are the states that make reopening the page reliable.
 */
class ReplyAttachmentStateTest {

    @Test
    void anEmptyAttachShowsNoTextButTheLaterReplyAppears() {
        ReplyAttachmentState state = new ReplyAttachmentState();

        ReplyAttachmentState.Frame attached = state.begin("");
        assertEquals("", attached.visible());
        assertFalse(attached.changed());

        ReplyAttachmentState.Frame update = state.update("外部触发的回复");
        assertEquals("外部触发的回复", update.visible());
        assertTrue(update.changed());
        assertEquals("外部触发的回复", state.shown());
    }

    @Test
    void aSplitExpressionTagDoesNotLeakAndIsReportedOnceResolved() {
        ReplyAttachmentState state = new ReplyAttachmentState();

        ReplyAttachmentState.Frame first = state.begin("[e:sm");
        assertNull(first.expression());
        assertEquals("", first.visible(), "an incomplete tag keeps the thinking row visible");

        ReplyAttachmentState.Frame resolved = state.update("[e:smile]");
        assertEquals("smile", resolved.expression());
        assertEquals("", resolved.visible(), "a tag-only snapshot has no reply body yet");
        assertFalse(resolved.changed());

        ReplyAttachmentState.Frame body = state.update("[e:smile] 你好");
        assertEquals("你好", body.visible());
        assertTrue(body.changed());
        assertEquals("你好", state.shown());

        ReplyAttachmentState.Frame repeated = state.update("[e:smile] 你好");
        assertFalse(repeated.changed(), "the render poll must not rewrite unchanged text");
    }

    @Test
    void beginningAnotherReplyResetsTheParserAndVisibleText() {
        ReplyAttachmentState state = new ReplyAttachmentState();
        assertEquals("smile", state.begin("[e:smile] 先前").expression());
        assertEquals("先前", state.shown());

        ReplyAttachmentState.Frame next = state.begin("[e:idle] 后一个");
        assertEquals("idle", next.expression(), "a reopened/newly attached reply gets a fresh parser");
        assertEquals("后一个", next.visible());
        assertEquals("后一个", state.shown());
    }
}
