package com.minesystem.client;

import com.minesystem.agent.AgentLoop;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class TurnEndNoticeTest {
    @Test void onlyInterruptedOrFailedTurnsProduceMachineNotices() {
        assertNull(ReplyNotifier.failureNotice(null));
        for (AgentLoop.TurnStatus status : AgentLoop.TurnStatus.values()) {
            String notice = ReplyNotifier.failureNotice(new AgentLoop.TurnOutcome(status, "", "reason"));
            if (status == AgentLoop.TurnStatus.COMPLETE || status == AgentLoop.TurnStatus.RUNNING) {
                assertNull(notice);
            } else {
                assertNotNull(notice);
                assertFalse(notice.isBlank());
                assertEquals(status == AgentLoop.TurnStatus.ERROR
                        ? com.minesystem.client.ui.AisysChatUi.formatError("reason") : "reason", notice);
            }
        }
    }

    @Test void pollingIsIndependentOfHudAndDoesNotWriteMachineTextToTheTranscript() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/ReplyNotifier.java"));
        String tick = source.substring(source.indexOf("public void tick()"), source.indexOf("static String failureNotice"));
        assertTrue(tick.contains("outcome == observedOutcome"));
        assertTrue(tick.contains("boundStore.isBeingRead()"));
        assertTrue(tick.contains("ModTag.prefix()"));
        assertFalse(tick.contains("chatStore.add("));
        assertFalse(tick.contains("HUD_ENABLED"));
        assertTrue(Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java")).contains("notifier.tick()"));
    }

    @Test void displayHistoryAndTokenWindowStaySeparate() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysChatScreen.java"));
        assertTrue(source.contains("store.openLatestDisplayPage()"));
        assertTrue(source.contains("TranscriptPlan.of(store.displayHistory())"));
        assertFalse(source.contains("store.transcriptHistory()"));
        assertTrue(source.contains("TokenEstimator.estimate(store.history())"));
        assertFalse(source.contains("lastStoredReply()"));
        assertTrue(source.contains("snapshot.outcome()"));
        assertFalse(source.contains("loop.turnOutcome()"), "an attached bubble must retain its own terminal outcome");
    }
}
