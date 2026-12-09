package com.minesystem.proactive;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FirstMeetingFollowupTest {
    @Test void onlyACompletedGreetingMakesTheSecondMessageReady() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        Object slot = new Object();
        long ticket = handoff.start(slot, "observer");
        assertFalse(handoff.pending(slot, "observer"));
        assertFalse(handoff.beginSituation(ticket));
        handoff.greetingCompleted(ticket);
        assertTrue(handoff.pending(slot, "observer"));
    }

    @Test void failureOfTheGreetingDoesNotScheduleAnySituation() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        Object slot = new Object();
        long ticket = handoff.start(slot, "observer");
        handoff.finish(ticket);
        handoff.greetingCompleted(ticket);
        assertFalse(handoff.pending(slot, "observer"));
    }

    @Test void onlyTheSituationRetriesAndOnlyOneCanBeInFlight() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        Object slot = new Object();
        long ticket = handoff.start(slot, "observer");
        handoff.greetingCompleted(ticket);
        assertTrue(handoff.beginSituation(ticket));
        assertFalse(handoff.beginSituation(ticket));
        assertFalse(handoff.pending(slot, "observer"));
        handoff.situationFailed(ticket);
        assertTrue(handoff.pending(slot, "observer"));
        assertTrue(handoff.beginSituation(ticket));
        handoff.finish(ticket);
        assertFalse(handoff.pending(slot, "observer"));
    }

    @Test void slotSwitchInvalidatesEvenAnUnfinishedVoiceCallback() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        Object first = new Object(), second = new Object();
        long old = handoff.start(first, "observer");
        assertFalse(handoff.pending(second, "observer"));
        handoff.greetingCompleted(old);
        assertFalse(handoff.pending(first, "observer"));
    }

    @Test void personaSwitchAndResetCannotReviveAnOldTask() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        Object slot = new Object();
        long old = handoff.start(slot, "observer");
        handoff.greetingCompleted(old);
        assertFalse(handoff.pending(slot, "other"));
        long fresh = handoff.start(slot, "other");
        handoff.greetingCompleted(old);
        handoff.finish(old);
        assertTrue(handoff.isCurrent(fresh));
        assertFalse(handoff.pending(slot, "other"));
        handoff.reset();
        handoff.greetingCompleted(fresh);
        assertFalse(handoff.pending(slot, "other"));
    }

    @Test void controllerKeepsTheFollowupAheadOfChatterWithoutSkippingMechanicalGates() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        assertTrue(source.indexOf("if (followupReady)") < source.indexOf("if (settings.triggers.firstMeeting"));
        assertTrue(source.contains("!situation && !invitation && !death && settings.minIntervalSeconds > 0"));
        assertTrue(source.contains("loop.isBusy()"));
        assertTrue(source.contains("voice.isReplying() || voice.isRecording()"));
        assertTrue(source.contains("canAdvanceAfterReply(completedGreeting)"));
        assertTrue(source.contains("Objects.equals(bindingIdentity(context.state()), bindingIdentity(state))"));
        assertTrue(source.contains("session == sessionGeneration"));
        assertTrue(source.contains("if (situation) {\n            loop.sendFirstMeetingSituation"));
        String failure = source.substring(source.indexOf("private void failCandidate"), source.indexOf("static String instructionFor"));
        assertTrue(failure.contains("\"firstMeeting\".equals(candidate.trigger)"));
        assertFalse(failure.contains("\"firstMeetingSituation\".equals(candidate.trigger)"), "follow-up failure must not clear the greeting flag");
    }

    @Test void equalSlotIdentitySurvivesARecreatedState() {
        FirstMeetingFollowup handoff = new FirstMeetingFollowup();
        long ticket = handoff.start(new String("world/s1"), "observer");
        handoff.greetingCompleted(ticket);
        assertTrue(handoff.pending(new String("world/s1"), "observer"));
        assertFalse(handoff.pending("world/s2", "observer"));
        handoff.greetingCompleted(ticket);
        assertFalse(handoff.pending("world/s1", "observer"));
    }

    @Test void rebindDoesNotUnconditionallyDiscardTheHandoff() throws Exception {
        String mod = Files.readString(Path.of("src/main/java/com/minesystem/AisysMod.java"));
        String binding = mod.substring(mod.indexOf("public static void bindChatStore"));
        assertFalse(binding.contains("proactive.resetSession()"));
        String source = Files.readString(Path.of("src/main/java/com/minesystem/proactive/ProactiveController.java"));
        assertTrue(source.contains("if (!Objects.equals(identity, boundIdentity))"));
        assertTrue(source.contains("first-meeting greeting generated; waiting for presentation"));
    }
}
