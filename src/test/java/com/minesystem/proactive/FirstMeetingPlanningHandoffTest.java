package com.minesystem.proactive;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FirstMeetingPlanningHandoffTest {
    @Test void existingPresentationGateHandsOffInsteadOfSubmittingAnotherGenericSituationTurn() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        int handoff = source.indexOf("PackPlanningController.greetingCompleted(state)");
        int gate = source.indexOf("if (situation && !firstMeetingFollowup.beginSituation(ticket))");
        assertTrue(gate >= 0 && handoff > gate);
        String bridge = source.substring(gate, source.indexOf("long previousJournalAt", gate));
        assertTrue(bridge.contains("firstMeetingFollowup.finish(ticket)"));
        assertTrue(bridge.contains("completedGreeting = null")); assertTrue(bridge.contains("return;"));
        assertFalse(bridge.contains("sendProactive")); assertFalse(bridge.contains("sendFirstMeetingSituation"));
        assertTrue(source.indexOf("PackPlanningController.greetingStarted(state)") < source.indexOf("if (\"firstMeeting\".equals(candidate.trigger)) state.markFirstMeetingDone()"));
        assertTrue(source.contains("canAdvanceAfterReply(completedGreeting)"));
        assertTrue(source.contains("callbackIsCurrent(state, personaId, session)"));
    }
    @Test void routeAnalysisIsReleasedWhenTheGreetingIsGeneratedNotAfterItsSubtitle() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        int generated = source.indexOf("first-meeting greeting generated; waiting for presentation");
        assertTrue(generated > 0);
        int branch = source.lastIndexOf("if (greeting) onClientThread(", generated);
        assertTrue(branch > 0);
        assertTrue(source.substring(branch, generated).contains("PackPlanningController.greetingCompleted(state)"));
    }
    @Test void completedGreetingTicketCannotBeReusedAfterItsPlanningHandoffOrOwnerChange() {
        var followup = new FirstMeetingFollowup(); Object owner = new Object();
        long ticket = followup.start(owner, "synthetic"); followup.greetingCompleted(ticket);
        assertTrue(followup.beginSituation(ticket)); followup.finish(ticket);
        assertFalse(followup.pending(owner, "synthetic")); assertFalse(followup.beginSituation(ticket));
        long old = followup.start(owner, "synthetic"); followup.greetingCompleted(old);
        assertFalse(followup.pending(new Object(), "synthetic")); assertFalse(followup.beginSituation(old));
    }
}
