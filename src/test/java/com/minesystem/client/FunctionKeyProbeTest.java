package com.minesystem.client;

import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic bookkeeping tests for the observation-only F1/F2/F3 probe. */
class FunctionKeyProbeTest {
    @Test void missedPressReportedOnceAndDeliveredPressIsNotReported() {
        var probe = new FunctionKeyDiagnostics.FunctionKeyProbe();
        assertTrue(FunctionKeyDiagnostics.FunctionKeyProbe.watched(GLFW.GLFW_KEY_F3));
        assertFalse(FunctionKeyDiagnostics.FunctionKeyProbe.watched(GLFW.GLFW_KEY_ESCAPE));
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_F3, true));
        assertEquals(GLFW.GLFW_KEY_F3, probe.poll(GLFW.GLFW_KEY_F3, false));
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_F3, true));
        probe.event(GLFW.GLFW_KEY_F3, GLFW.GLFW_PRESS);
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_F3, false));
    }

    @Test void quickPressAndReleaseBetweenPollsDoesNotSuppressLaterMissedPress() {
        var probe = new FunctionKeyDiagnostics.FunctionKeyProbe();
        probe.event(GLFW.GLFW_KEY_F2, GLFW.GLFW_PRESS);
        probe.event(GLFW.GLFW_KEY_F2, GLFW.GLFW_RELEASE);
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_F2, true));
        assertEquals(GLFW.GLFW_KEY_F2, probe.poll(GLFW.GLFW_KEY_F2, false), "stale event must not mask later press");
    }

    @Test void repeatAndReleaseEventsDuringHeldPollSuppressMiss() {
        var repeated = new FunctionKeyDiagnostics.FunctionKeyProbe();
        repeated.poll(GLFW.GLFW_KEY_F1, true);
        repeated.event(GLFW.GLFW_KEY_F1, GLFW.GLFW_REPEAT);
        assertEquals(0, repeated.poll(GLFW.GLFW_KEY_F1, false));

        var released = new FunctionKeyDiagnostics.FunctionKeyProbe();
        released.poll(GLFW.GLFW_KEY_F1, true);
        released.event(GLFW.GLFW_KEY_F1, GLFW.GLFW_RELEASE);
        assertEquals(0, released.poll(GLFW.GLFW_KEY_F1, false));
    }

    @Test void unknownKeysDoNotChangeBookkeeping() {
        var probe = new FunctionKeyDiagnostics.FunctionKeyProbe();
        probe.event(GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_PRESS);
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_ESCAPE, true));
        assertEquals(0, probe.poll(GLFW.GLFW_KEY_F3, true));
        assertEquals(GLFW.GLFW_KEY_F3, probe.poll(GLFW.GLFW_KEY_F3, false));
    }

    @Test void logBudgetStopsFurtherEventsAndNativePolling() {
        var probe = new FunctionKeyDiagnostics.FunctionKeyProbe();
        for (int i = 0; i < FunctionKeyDiagnostics.FunctionKeyProbe.LIMIT; i++) assertTrue(probe.allow());
        assertFalse(probe.allow(), "the log budget is bounded");
        assertFalse(probe.pollingEnabled(), "native polling stops when the budget is exhausted");
    }
}
