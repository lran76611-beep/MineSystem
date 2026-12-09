package com.minesystem.client;

import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuiKeyDiagnosticsTest {
    @Test
    void ignoresOtherKeysWithoutSpendingBudget() {
        var probe = new AuiKeyDiagnostics.Probe();
        for (int key = 0; key < 344; key++) assertEquals(0, probe.begin(key));
        assertEquals(0, probe.finish());
        assertEquals(1, probe.begin(344));
    }

    @Test
    void observesUnknownKeyAndRetainsActualKeyAcrossTick() {
        var probe = new AuiKeyDiagnostics.Probe();
        assertEquals(1, probe.begin(-1));
        assertEquals(0, probe.begin(344));
        assertEquals(-1, probe.key());
        assertEquals(1, probe.finish());
        assertEquals(-1, probe.key());
        assertEquals(2, probe.begin(344));
        assertEquals(2, probe.finish());
        assertEquals(344, probe.key());
    }

    @Test
    void preservesPendingSampleAndFinishesOnlyOnce() {
        var probe = new AuiKeyDiagnostics.Probe();
        assertEquals(1, probe.begin(344));
        assertEquals(0, probe.begin(344));
        assertEquals(0, probe.begin(65));
        assertEquals(1, probe.current());
        assertEquals(1, probe.finish());
        assertEquals(0, probe.finish());
        assertEquals(2, probe.begin(344));
    }

    @Test
    void stopsAfterTwelveSamples() {
        var probe = new AuiKeyDiagnostics.Probe();
        for (int id = 1; id <= 12; id++) {
            assertEquals(id, probe.begin(344));
            assertEquals(id, probe.finish());
        }
        assertEquals(0, probe.begin(344));
        assertEquals(0, probe.finish());
    }

    @Test
    void observesCanceledPreAtBothPriorities() throws Exception {
        var before = AuiKeyDiagnostics.class.getMethod("before", ScreenEvent.KeyPressed.Pre.class)
                .getAnnotation(SubscribeEvent.class);
        var after = AuiKeyDiagnostics.class.getMethod("after", ScreenEvent.KeyPressed.Pre.class)
                .getAnnotation(SubscribeEvent.class);
        assertEquals(EventPriority.HIGHEST, before.priority());
        assertEquals(EventPriority.LOWEST, after.priority());
        assertTrue(before.receiveCanceled());
        assertTrue(after.receiveCanceled());
    }
    @Test
    void creationTraceOnlyMatchesDevToolsCreation() {
        String logger = "com.sighs.apricityui.ApricityUI";
        assertTrue(AuiKeyDiagnostics.CreationTrace.matches(logger,
                "[AUI Document] create timing path=devtools/devtools.html total=67ms"));
        assertFalse(AuiKeyDiagnostics.CreationTrace.matches(logger,
                "[AUI Document] create timing path=devtools/toast.html total=67ms"));
        assertFalse(AuiKeyDiagnostics.CreationTrace.matches(logger,
                "[AUI Document] refresh timing path=devtools/devtools.html total=67ms"));
        assertFalse(AuiKeyDiagnostics.CreationTrace.matches("other", 
                "[AUI Document] create timing path=devtools/devtools.html total=67ms"));
        assertFalse(AuiKeyDiagnostics.CreationTrace.matches(logger, null));
    }

    @Test
    void creationTracePreservesCallerAndBoundsSamples() {
        var appender = new AuiKeyDiagnostics.CreationTrace();
        var event = org.apache.logging.log4j.core.impl.Log4jLogEvent.newBuilder()
                .setLoggerName("com.sighs.apricityui.ApricityUI")
                .setMessage(new org.apache.logging.log4j.message.SimpleMessage(
                        "[AUI Document] create timing path=devtools/devtools.html total=67ms"))
                .build();
        for (int i = 0; i < 4; i++) {
            appender.append(event);
            var first = appender.pending.get();
            assertNotNull(first);
            appender.append(event);
            assertSame(first, appender.pending.getAndSet(null));
            assertTrue(java.util.Arrays.stream(first.getStackTrace()).anyMatch(frame ->
                    frame.getMethodName().equals("creationTracePreservesCallerAndBoundsSamples")));
        }
        appender.append(event);
        assertNull(appender.pending.get());
    }
}
