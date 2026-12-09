package com.minesystem.proactive;

import com.minesystem.state.CompanionState;
import com.minesystem.journal.JournalEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ProactiveJournalExpiryTest {
    private static JournalEntry newest(ProactiveController controller, CompanionState state) throws Exception {
        var method = ProactiveController.class.getDeclaredMethod("newestJournalEvent", CompanionState.class);
        method.setAccessible(true);
        return (JournalEntry) method.invoke(controller, state);
    }

    private static void candidate(ProactiveController controller, long at, Long ttl) throws Exception {
        Class<?> type = Class.forName(ProactiveController.class.getName() + "$Candidate");
        var constructor = type.getDeclaredConstructor(String.class, String.class, Long.class, long.class);
        constructor.setAccessible(true);
        var field = ProactiveController.class.getDeclaredField("pending"); field.setAccessible(true);
        field.set(controller, constructor.newInstance("journalEvent", "event", ttl, at));
    }

    @Test void expiredJournalIsSkippedUntilSessionResetWhileNewEventsStillQualify(@TempDir Path root) throws Exception {
        var controller = new ProactiveController(ProactiveSettings.load(root.toFile()));
        var state = CompanionState.load(root.resolve("slot").toFile());
        state.journal().record("quest_completed", "old", "");
        JournalEntry old = newest(controller, state);
        assertNotNull(old);
        candidate(controller, old.at, 60_000L);
        assertFalse(controller.discardExpiredCandidate(System.currentTimeMillis()));
        assertTrue(controller.discardExpiredCandidate(System.currentTimeMillis() + 60_001L));
        assertFalse(controller.hasCandidate());
        assertNull(newest(controller, state));
        assertEquals(0L, state.lastProactiveJournalAt(), "expiry must not claim the event was spoken");
        state.journal().record("quest_completed", "new", "");
        JournalEntry fresh = state.journal().recent(1).get(0);
        fresh.at = old.at + 1;
        assertSame(fresh, newest(controller, state));
        candidate(controller, fresh.at, 60_000L);
        assertTrue(controller.discardExpiredCandidate(System.currentTimeMillis() + 60_001L));
        assertNull(newest(controller, state));
        controller.resetSession();
        assertSame(fresh, newest(controller, state));
    }

    @Test void nonExpiringCandidatesStayPending() throws Exception {
        var controller = new ProactiveController(null);
        candidate(controller, 0, null);
        assertFalse(controller.discardExpiredCandidate(Long.MAX_VALUE));
        assertTrue(controller.hasCandidate());
    }
}
