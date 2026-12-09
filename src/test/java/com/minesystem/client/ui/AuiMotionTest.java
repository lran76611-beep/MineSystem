package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuiMotionTest {
    private static final long MS = 1_000_000L;

    @Test
    void pageOpenCurveProgressesSmoothlyAndSettlesAtRest() {
        long start = 10_000L * MS;
        AuiMotion motion = new AuiMotion(AuiMotion.Profile.PAGE);
        motion.startOpen(start);

        AuiMotion.Frame atZero = motion.sample(start, false);
        assertTrue(atZero.active());
        assertFalse(atZero.closeFinished());
        assertEquals(0.985f, atZero.scale(), 1e-4f);
        assertEquals(8.0f, atZero.translateY(), 1e-3f);
        assertEquals(0.0f, atZero.backdropFactor(), 1e-4f);

        AuiMotion.Frame atMid = motion.sample(start + 125L * MS, false);
        assertTrue(atMid.active());
        assertTrue(atMid.scale() > 0.985f && atMid.scale() < 1.0f);
        assertTrue(atMid.translateY() > 0.0f && atMid.translateY() < 8.0f);
        assertTrue(atMid.backdropFactor() > 0.5f && atMid.backdropFactor() < 1.0f,
                "ease-gentle should be front-loaded past 0.5 at half duration");

        AuiMotion.Frame atEnd = motion.sample(start + 250L * MS, false);
        assertFalse(atEnd.active());
        assertFalse(atEnd.closeFinished());
        assertEquals(1.0f, atEnd.scale(), 1e-5f);
        assertEquals(0.0f, atEnd.translateY(), 1e-5f);
        assertEquals(1.0f, atEnd.backdropFactor(), 1e-5f);
        assertEquals(AuiMotion.Phase.OPEN, motion.phase());
    }

    @Test
    void delayedCloseProgressesAndCompletesAt190ms() {
        long start = 20_000L * MS;
        AuiMotion motion = new AuiMotion(AuiMotion.Profile.PAGE);
        motion.startOpen(start);
        motion.sample(start + 300L * MS, false);

        long closeAt = start + 500L * MS;
        assertTrue(motion.startClose(closeAt));
        assertFalse(motion.startClose(closeAt + 20L * MS), "duplicate close must be ignored");

        AuiMotion.Frame midClose = motion.sample(closeAt + 95L * MS, false);
        assertTrue(midClose.active());
        assertFalse(midClose.closeFinished());
        assertTrue(midClose.scale() < 1.0f && midClose.scale() > 0.98f);
        assertTrue(midClose.translateY() > 0.0f && midClose.translateY() < 6.0f);
        assertTrue(midClose.backdropFactor() > 0.0f && midClose.backdropFactor() < 1.0f);

        AuiMotion.Frame endClose = motion.sample(closeAt + 190L * MS, false);
        assertFalse(endClose.active());
        assertTrue(endClose.closeFinished());
        assertEquals(0.98f, endClose.scale(), 1e-4f);
        assertEquals(6.0f, endClose.translateY(), 1e-3f);
        assertEquals(0.0f, endClose.backdropFactor(), 1e-4f);
        assertEquals(AuiMotion.Phase.CLOSED, motion.phase());
    }

    @Test
    void reducedMotionAndHeadlessBypassOpenAndCloseImmediately() {
        long start = 30_000L * MS;
        AuiMotion motion = new AuiMotion(AuiMotion.Profile.PAGE);
        motion.startOpen(start);

        AuiMotion.Frame reducedOpen = motion.sample(start, true);
        assertFalse(reducedOpen.active());
        assertFalse(reducedOpen.closeFinished());
        assertEquals(1.0f, reducedOpen.scale(), 1e-5f);
        assertEquals(0.0f, reducedOpen.translateY(), 1e-5f);
        assertEquals(1.0f, reducedOpen.backdropFactor(), 1e-5f);

        assertTrue(motion.startClose(start + 10L * MS));
        AuiMotion.Frame reducedClose = motion.sample(start + 10L * MS, true);
        assertFalse(reducedClose.active());
        assertTrue(reducedClose.closeFinished());
        assertEquals(0.0f, reducedClose.backdropFactor(), 1e-5f);
        assertEquals(AuiMotion.Phase.CLOSED, motion.phase());

        String path = "test/motion-reduced.html";
        HTML.putTemple(path, "<!DOCTYPE html><html class=\"motion-reduced\"><body></body></html>");
        Document doc = new Document(path, false);
        var parsed = HTML.create(doc, path);
        assertNotNull(parsed);
        doc.documentElement = parsed.documentElement();
        doc.documentElement.setAttribute("class", "theme-dark motion-reduced");
        assertTrue(AuiMotion.isReduced(doc));

        AuiMotion headless = new AuiMotion(AuiMotion.Profile.OVERLAY);
        AuiMotion.Frame frame = headless.sample(doc, true);
        assertFalse(frame.active());
        assertEquals(1.0f, frame.scale(), 1e-5f);
    }
}
