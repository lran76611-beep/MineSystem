package com.minesystem.proactive;

import com.minesystem.state.CompanionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class GameplayObservationsTest {
    @Test void deathIsObservedOnceUntilRespawn() {
        GameplayObservations events = new GameplayObservations();
        events.observe("connection", false, "overworld 1 2 3", 0);
        assertNull(events.take(1));
        events.observe("connection", true, "overworld 1 2 3", 2);
        assertTrue(events.take(3).contains("overworld 1 2 3"));
        events.observe("connection", true, "overworld 1 2 3", 4);
        assertNull(events.take(5));
        events.observe("connection", false, "overworld 1 2 3", 6);
        events.observe("connection", true, "overworld 1 2 3", 7);
        assertNotNull(events.take(8));
    }

    @Test void expiredAndOldConnectionEventsAreDiscarded() {
        GameplayObservations events = new GameplayObservations();
        events.observe("a", true, "old world", 0);
        assertNull(events.take(GameplayObservations.TTL_MS + 1));
        events.reset();
        events.observe("a", true, "old world", 0);
        events.observe("b", false, "new world", 1);
        assertNull(events.take(2));
        events.observe("b", true, "new world", 3);
        events.reset();
        assertNull(events.take(4));
    }

    @Test void invitationIsRememberedAcrossReloads(@TempDir Path dir) {
        CompanionState state = CompanionState.load(dir.toFile());
        assertFalse(state.goalInvitationOffered());
        state.markGoalInvitationOffered();
        assertTrue(CompanionState.load(dir.toFile()).goalInvitationOffered());
    }

    @Test void invitationLeavesTheGoalLineToThePlayerAndExplainsAutomaticPlanning() {
        // The invitation only fires while no goal line is chosen. Picking the line is the
        // player's; once it is picked, the planner chooses the current goal and issues tasks.
        String prompt = ProactiveController.instructionFor(null, "", "goalInvitation");
        assertTrue(prompt.contains("目标面板"));
        assertTrue(prompt.contains("不替用户选"));
        assertTrue(prompt.contains("自动安排当前目标并发布任务"));
        assertTrue(prompt.contains("不再重复邀请"));
        assertFalse(prompt.contains("必须等玩家明确确认"), "goals inside the line are no longer waited on");
    }
}
