package com.minesystem.affinity;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConversationAffinityEvidenceTest {
    private static final LocalDate DAY = LocalDate.of(2025, 4, 3);

    @Test
    void onlyCompletedUserTurnsReachTenthRoundAndReloadKeepsDailyCount() {
        ConversationAffinityEvidence evidence = new ConversationAffinityEvidence();
        evidence.bind("slot/persona", "session-1");
        // Failed, cancelled, truncated, tool-continuation, and retry attempts have no completion call.
        for (int i = 0; i < 9; i++) assertTrue(evidence.completedUserTurn(1_000L + i, DAY).isEmpty());
        JsonText.assertNoPrivateText(evidence.toJson().toString());
        ConversationAffinityEvidence reloaded = ConversationAffinityEvidence.fromJson(evidence.toJson());
        reloaded.bind("slot/persona", "session-1");
        List<ConversationAffinityEvidence.Award> tenth = reloaded.completedUserTurn(2_000L, DAY);
        assertEquals(1, tenth.size());
        assertTrue(reloaded.completedUserTurn(2_001L, DAY).isEmpty());
        assertTrue(reloaded.completedUserTurn(2_002L, DAY.plusDays(1)).isEmpty());
    }

    @Test
    void publishedProactiveQuestionAwardWindowsAndConsumptionAreBounded() {
        ConversationAffinityEvidence evidence = new ConversationAffinityEvidence();
        evidence.bind("slot/persona", "session-1");
        evidence.publishedOpening("Do you like exploring?", 100_000L);
        List<ConversationAffinityEvidence.Award> answer = evidence.completedUserTurn(400_000L, DAY);
        assertTrue(answer.stream().anyMatch(a -> a.dimension().equals(Affinity.CLOSENESS)));
        assertTrue(answer.stream().anyMatch(a -> a.dimension().equals(Affinity.CURIOSITY)));
        assertTrue(evidence.completedUserTurn(401_000L, DAY).isEmpty());

        evidence.publishedOpening("你接下来想做什么？", 500_000L);
        List<ConversationAffinityEvidence.Award> atLimit = evidence.completedUserTurn(1_100_000L, DAY);
        assertTrue(atLimit.stream().anyMatch(a -> a.dimension().equals(Affinity.CURIOSITY)));
        assertFalse(atLimit.stream().anyMatch(a -> a.dimension().equals(Affinity.CLOSENESS)));
        evidence.publishedOpening("Ready?", 1_200_000L);
        List<ConversationAffinityEvidence.Award> secondDailyAward = evidence.completedUserTurn(1_300_000L, DAY);
        assertTrue(secondDailyAward.stream().anyMatch(a -> a.dimension().equals(Affinity.CLOSENESS)));
        evidence.publishedOpening("Again?", 1_400_000L);
        List<ConversationAffinityEvidence.Award> afterDailyLimit = evidence.completedUserTurn(1_500_000L, DAY);
        assertFalse(afterDailyLimit.stream().anyMatch(a -> a.dimension().equals(Affinity.CLOSENESS)));

    }
    @Test
    void noSyntheticOpeningAndOwnerOrSessionChangeCannotCarryPendingEvidence() {
        ConversationAffinityEvidence evidence = new ConversationAffinityEvidence();
        evidence.bind("slot/persona", "session-1");
        // Merely being a non-user/synthetic turn does not create evidence; only explicit publishedOpening does.
        assertTrue(evidence.completedUserTurn(10_000L, DAY).isEmpty());
        evidence.publishedOpening("Would you like to go?", 10_000L);
        evidence.bind("slot/persona", "session-2");
        assertTrue(evidence.completedUserTurn(11_000L, DAY).isEmpty());
        evidence.publishedOpening("Want to continue?", 20_000L);
        evidence.bind("other-slot/persona", "session-2");
        assertTrue(evidence.completedUserTurn(21_000L, DAY).isEmpty());
        assertEquals(1, evidence.toJson().get("successfulRounds").getAsInt());
    }

    private static final class JsonText {
        static void assertNoPrivateText(String json) {
            assertFalse(json.contains("like exploring"));
            assertFalse(json.contains("Do you"));
        }
    }
}
