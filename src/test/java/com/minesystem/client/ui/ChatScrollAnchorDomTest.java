package com.minesystem.client.ui;

import com.minesystem.chat.TranscriptPlan;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transcript anchor, driven through the real chat page: the shipped CSS, real elements,
 * real layout commits.
 *
 * <p>Scrolling up inserts an older page above the reader, so every row on screen moves down
 * by the height of what was inserted. The screen has to move the offset by the same amount,
 * in the frame that measures the page — AUI lays it out inside its own commit, which runs
 * after the screen's pre-draw pass, so a correction worked out from the previous frame's
 * geometry is one frame late and the frame in between paints the jump.
 *
 * <p>A frame here is what the game does: {@link AisysChatUi#keepScrolledToBottom} (the
 * screen's pre-draw pass), then AUI's commit and paint. Positions are asserted through the
 * <em>painted</em> offset, {@code getScrollTop}, not the requested one, because that is what
 * the frame draws with.
 */
class ChatScrollAnchorDomTest {

    @AfterEach
    void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    /** One frame as the screen drives it: pre-draw maintenance, then AUI's commit and paint. */
    private static void frame(Document document) {
        AisysChatUi.keepScrolledToBottom(document);
        layout(document);
    }

    private static void layout(Document document) {
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
    }

    private static Element messages(Document document) {
        Element messages = document.getElementById(AisysChatUi.MESSAGES_ID);
        assertNotNull(messages, "the chat page must have a transcript");
        return messages;
    }

    /** AUI client rectangles already include the ancestors' painted scroll offsets. */
    private static double visibleOffset(Element messages, Element row) {
        return row.getBoundingClientRect().top - messages.getBoundingClientRect().top;
    }

    /** The offset that shows the newest row. */
    private static double bottom(Element messages) {
        return Math.max(0.0, messages.scrollHeight - Box.of(messages).innerSize().height());
    }

    private static List<TranscriptPlan.Entry> olderPage(int count) {
        List<TranscriptPlan.Entry> page = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            page.add(new TranscriptPlan.Text("user", "older-" + i));
        }
        return page;
    }

    /** A loaded transcript, laid out: the state an open chat page is in. */
    private static Document transcript(int rows) throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 1000);
        for (int i = 0; i < rows; i++) {
            AisysChatUi.appendMessage(document, "user", "record-" + i);
        }
        layout(document);
        return document;
    }

    /** The reader at the top of the transcript: the row a prepend must not move. */
    private static Element readerAtTop(Element messages) {
        messages.setScrollTop(0);
        assertEquals(0.0, messages.getScrollTop(), 0.5, "precondition: the reader is at the top");
        return messages.getChildren().get(0);
    }

    @Test
    void prependingAPageKeepsTheRowTheReaderIsLookingAtInPlace() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        Element reading = readerAtTop(messages);
        double before = visibleOffset(messages, reading);

        AisysChatUi.preserveScrollAnchor(document);
        assertEquals(15, AisysChatUi.prependEntries(document, olderPage(15)));
        frame(document);

        assertEquals(before, visibleOffset(messages, reading), 0.5,
                "the row the reader was looking at must be painted where it was");
        assertEquals(messages.getTargetScrollTop(), messages.getScrollTop(), 0.5,
                "the correction is in the frame, not eased toward over the frames after it");
        assertTrue(messages.getTargetScrollTop() > 100.0,
                "the offset has to follow the inserted page down, not stay at the top");
    }

    @Test
    void laterCommitsAndASecondPageAreCompensatedWithoutRearming() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        Element reading = readerAtTop(messages);
        double before = visibleOffset(messages, reading);

        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(10));
        frame(document);
        assertEquals(before, visibleOffset(messages, reading), 0.5);

        // A second page, and then a row the commit after it measures: the anchor is the
        // reader's row, so both are compensated for as long as the reader has not moved —
        // a single height step could only ever cover the first of them.
        AisysChatUi.prependEntries(document, olderPage(6));
        frame(document);
        assertEquals(before, visibleOffset(messages, reading), 0.5, "after a second page");

        AisysChatUi.appendMessage(document, "user", "measured-later",
                messages.getChildren().get(0));
        frame(document);
        assertEquals(before, visibleOffset(messages, reading), 0.5,
                "after a row that was only measured on a later commit");
    }

    @Test
    void aCollapsedToolGroupMeasuredAboveTheReaderDoesNotMoveTheRow() throws Exception {
        Document document = transcript(30);
        Element messages = messages(document);
        Element reading = readerAtTop(messages);
        double before = visibleOffset(messages, reading);

        List<TranscriptPlan.Entry> page = new ArrayList<>();
        page.add(new TranscriptPlan.Tool("lookup A", "result A"));
        page.add(new TranscriptPlan.Tool("lookup B", "result B"));
        page.add(new TranscriptPlan.Text("user", "older"));
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, page);
        frame(document);
        assertEquals(before, visibleOffset(messages, reading), 0.5);

        Element group = messages.getChildren().get(0);
        assertTrue(group.getAttribute("class").contains("tool-group"),
                "consecutive tools are one collapsed entry");
        assertEquals("none",
                group.querySelector(".tool-group-body").getComputedStyle().get("display"),
                "the group's rows are collapsed, so they measure as nothing");
        group.querySelector(".tool-group-head").click();
        frame(document);

        assertEquals(before, visibleOffset(messages, reading), 0.5,
                "the reader's row must survive the group's rows being measured above it");
    }

    @Test
    void bottomFollowStillPinsANewMessageAfterAnAnchoredPrepend() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(8));
        frame(document);

        // The player is back at the newest message and sends one.
        AisysChatUi.scrollToBottom(document);
        frame(document);
        assertEquals(bottom(messages), messages.getTargetScrollTop(), 1.0,
                "an explicit jump to the bottom pins the newest message again");

        AisysChatUi.appendMessage(document, "user", "sent");
        frame(document);
        frame(document);
        assertEquals(bottom(messages), messages.getTargetScrollTop(), 1.0,
                "a new message still keeps the transcript pinned to its bottom");
    }

    @Test
    void repeatedExhaustedTopWheelsReleaseAnchorSoReaderCanScrollDownAgain() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        readerAtTop(messages);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(8));
        frame(document);

        int[] noMorePages = {0};
        for (int i = 0; i < 3; i++) {
            messages.scrollTop = 0;
            messages.targetScrollTop = 304;
            AisysChatUi.handleHistoryWheel(document, -1, () -> noMorePages[0]++);
        }
        assertEquals(3, noMorePages[0], "the actual top wins over a stale target after exhaustion");

        AisysChatUi.handleHistoryWheel(document, 1, null);
        messages.targetScrollTop = 80;
        frame(document);
        assertEquals(80, messages.getTargetScrollTop(), 1.0,
                "manual downward scroll is not restored to the stale anchor target");
    }

    @Test
    void themeClicksPreserveThePaintedHistoryAnchorAndExpandedToolBody() throws Exception {
        Document document = transcript(40);
        try (var context = Document.withContext(document)) {
            AisysPageTheme.install(document);
            Element tool = AisysChatUi.appendToolStatus(document, "lookup", false, "Error: unavailable", null);
            tool.querySelector(".tool-head").click();
            Element output = tool.querySelector(".tool-body");
            frame(document);
            Element messages = messages(document);
            Element reading = readerAtTop(messages);
            AisysChatUi.preserveScrollAnchor(document);
            AisysChatUi.prependEntries(document, olderPage(8));
            frame(document);
            double before = visibleOffset(messages, reading);
            double actual = messages.getScrollTop(), target = messages.getTargetScrollTop();
            String expandedDisplay = output.getComputedStyle().get("display");
            assertTrue(!"none".equals(expandedDisplay));
            for (int i = 0; i < 2; i++) {
                document.getElementById("themeToggle").click();
                for (int j = 0; j < 3; j++) frame(document);
                assertEquals(before, visibleOffset(messages, reading), 0.5, "painted history anchor");
                assertEquals(actual, messages.getScrollTop(), 0.5, "actual scroll offset");
                assertEquals(target, messages.getTargetScrollTop(), 0.5, "pending scroll target");
                assertEquals(expandedDisplay, output.getComputedStyle().get("display"));
                assertEquals("Error: unavailable", output.getTextContent());
                assertTrue(tool.querySelector(".tool-body") == output, "expanded DOM survives");
                assertFreshGeometry(reading);
            }
        }
    }
    @Test
    void repeatedRenderFramesCannotLeaveAnEmptyGapOrOscillateAfterPrepend() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        Element reading = readerAtTop(messages);
        double before = visibleOffset(messages, reading);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(8));
        for (int i = 0; i < 12; i++) {
            gameScrollFrame(document);
            assertEquals(before, visibleOffset(messages, reading), 0.5, "painted row in frame " + i);
            assertFreshGeometry(reading);
        }
    }

    @Test
    void wheelBackToOldestRowAfterPrependLeavesNoPhantomTopGap() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(8));
        gameScrollFrame(document);
        AisysChatUi.handleHistoryWheel(document, -50, null);
        messages.setScrollTop(0);
        for (int i = 0; i < 240; i++) gameScrollFrame(document);
        assertEquals(0, messages.getScrollTop(), 0.5);
        Element oldest = messages.getChildren().get(0);
        assertEquals(0, visibleOffset(messages, oldest), 1.0, "no blank page above the oldest row");
        assertFreshGeometry(oldest);
        AisysChatUi.handleHistoryWheel(document, 50, null);
        messages.setScrollTop(100);
        for (int i = 0; i < 240; i++) gameScrollFrame(document);
        assertEquals(100, messages.getScrollTop(), 0.5);
        assertEquals(-100, visibleOffset(messages, oldest), 1.0, "downward navigation stays responsive");
    }

    @Test
    void prependDuringEasingPreservesTheVisibleRowRatherThanThePendingDestination() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        messages.setScrollTop(200);
        gameScrollFrame(document);
        Element reading = messages.getChildren().stream()
                .filter(row -> visibleOffset(messages, row) + row.getBoundingClientRect().height > 0.5)
                .findFirst().orElseThrow();
        double before = visibleOffset(messages, reading);
        assertTrue(messages.getTargetScrollTop() > messages.getScrollTop() + 10);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(6));
        for (int i = 0; i < 12; i++) gameScrollFrame(document);
        assertEquals(before, visibleOffset(messages, reading), 0.5);
        assertFreshGeometry(reading);
    }

    @Test
    void pointerDownHandsThePendingAnchorBackBeforeScrollbarMovement() throws Exception {
        Document document = transcript(40);
        Element messages = messages(document);
        try (var context = Document.withContext(document)) {
        AisysChatUi.bindOlderHistory(document, () -> {});
        Element reading = readerAtTop(messages);
        AisysChatUi.preserveScrollAnchor(document);
        AisysChatUi.prependEntries(document, olderPage(8));
        gameScrollFrame(document);
        double beforeTarget = messages.getTargetScrollTop();
        messages.dispatchEvent(new com.sighs.apricityui.event.Event(messages, "mousedown", true));
        AisysChatUi.prependEntries(document, olderPage(2));
        layout(document);
        gameScrollFrame(document);
        assertEquals(beforeTarget, messages.getTargetScrollTop(), 0.5,
                "pointer control must not be repinned while the scrollbar thumb is held still");
        messages.setScrollTop(beforeTarget + 150);
        for (int i = 0; i < 240; i++) gameScrollFrame(document);
        assertTrue(visibleOffset(messages, reading) < 0, "the old row is free to leave the viewport: offset="
                + visibleOffset(messages, reading) + " scroll=" + messages.getScrollTop()
                + " target=" + beforeTarget + " height=" + messages.scrollHeight);
        assertFreshGeometry(reading);
        }
    }

    private static void gameScrollFrame(Document document) {
        AisysChatUi.keepScrolledToBottom(document);
        document.commitRenderState();
        if (document.stepScrollRender()) {
            com.sighs.apricityui.layout.LayoutCommit.commitScrollTranslation(document, document.getScrollShifts());
            document.commitMotionHitTest();
        }
    }

    private static void assertFreshGeometry(Element row) {
        double freshTop = com.sighs.apricityui.layout.Position.forRender(row).y
                + Box.of(row).getMarginTop();
        assertEquals(freshTop, row.getBoundingClientRect().top, 0.5,
                "committed paint/hit-test bounds agree with the actual scroll offset");
    }
}
