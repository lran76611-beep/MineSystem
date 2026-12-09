package com.minesystem.avatar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.client.ui.ExpressionTagStream;
import org.junit.jupiter.api.Test;

/**
 * The expression tag must not reach the HUD bubble as text.
 *
 * <p>The bubble takes a reply from two places — the message listener and the tick's unread
 * check — and only the listener stripped the leading {@code [e:name]} tag. So a reply
 * announced by the second path showed the tag literally: "[e:smile] 我笑不笑…". That path is
 * the one used for a reply that arrived while the chat page was open, which is why it went
 * unnoticed at first.
 *
 * <p>The rule now lives at the choke point both paths go through. These tests pin the strip
 * itself and the cap applied after it, which is the order that matters: stripping a
 * preview-cut string could leave the tag visible when the preview is short.
 */
class HudBubbleTextTest {

    private static final int PREVIEW = 40;

    /** Mirrors what HudAvatar.showBubble does to a reply before displaying it. */
    private static String prepare(String raw) {
        String text = ExpressionTagStream.stripLeadingTag(raw).trim();
        if (text.isEmpty()) return "";
        return text.length() > PREVIEW ? text.substring(0, PREVIEW).trim() + "…" : text;
    }

    @Test
    void theTagIsRemovedFromTheDisplayedText() {
        assertEquals("我笑不笑，不取决于程式。", prepare("[e:smile] 我笑不笑，不取决于程式。"));
        assertEquals("在。", prepare("[e:idle] 在。"));
        assertEquals("没有标签。", prepare("没有标签。"));
    }

    @Test
    void noTagSurvivesNoMatterWhichPathDeliveredIt() {
        // The reported symptom, stated directly: whatever route the reply took, the bubble
        // text must not contain the tag.
        for (String raw : new String[]{
                "[e:smile] 我笑不笑",
                "[e:idle] 在。",
                "[e:dejected] 失望，但不说出口。"}) {
            assertFalse(prepare(raw).contains("[e:"), "tag leaked: " + prepare(raw));
            assertFalse(prepare(raw).contains("]"), "tag leaked: " + prepare(raw));
        }
    }

    @Test
    void strippingHappensBeforeThePreviewCutNotAfter() {
        // If the cut ran first, a short preview could chop the tag in half and leave a
        // fragment on screen — "[e:smi…" — which is worse than the whole tag.
        String long_ = "[e:smile] " + "内容".repeat(50);
        String shown = prepare(long_);
        assertFalse(shown.contains("[e"), shown);
        assertTrue(shown.endsWith("…"), shown);
        assertEquals(PREVIEW + 1, shown.length(), shown);
    }

    @Test
    void aTagOnlyReplyShowsNothing() {
        // Nothing to say, so the bubble must not be given a blank line to draw.
        assertEquals("", prepare("[e:smile]"));
        assertEquals("", prepare("[e:smile]   "));
        assertEquals("", prepare(""));
        assertEquals("", prepare(null));
    }

    @Test
    void plainTextIsUnaffected() {
        assertEquals("你好", prepare("你好"));
        assertEquals("1 + 1 = 2", prepare("1 + 1 = 2"));
    }
}
