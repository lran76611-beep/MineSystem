package com.minesystem.client;

import com.minesystem.chat.ChatStore;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AffinityReviewControllerTest {

    @Test
    void onlyAnUnclaimedDayWithEvidenceCanRun() {
        assertTrue(AffinityReviewController.shouldRun(
                8, 7, Long.MIN_VALUE, true, false, 100L, 0L));
        assertFalse(AffinityReviewController.shouldRun(
                8, 8, Long.MIN_VALUE, true, false, 100L, 0L));
        assertFalse(AffinityReviewController.shouldRun(
                8, 7, 8, true, false, 100L, 0L));
        assertFalse(AffinityReviewController.shouldRun(
                8, 7, Long.MIN_VALUE, false, false, 100L, 0L));
        assertFalse(AffinityReviewController.shouldRun(
                8, 7, Long.MIN_VALUE, true, true, 100L, 0L));
    }

    @Test
    void aFailedAttemptWaitsForRetryButDoesNotNeedANewDay() {
        long retryAt = 500L;
        assertFalse(AffinityReviewController.shouldRun(
                12, 11, Long.MIN_VALUE, true, false, 499L, retryAt));
        assertTrue(AffinityReviewController.shouldRun(
                12, 11, Long.MIN_VALUE, true, false, retryAt, retryAt));
    }

    @Test
    void situationAndToolRowsAreNotDialogueEvidence() {
        JsonObject situation = ChatStore.situationMsg("天气和任务状态");
        JsonObject tool = new JsonObject();
        tool.addProperty("role", "tool");
        tool.addProperty("content", "查询结果");
        JsonObject assistantTool = new JsonObject();
        assistantTool.addProperty("role", "assistant");
        com.google.gson.JsonArray calls = new com.google.gson.JsonArray();
        calls.add(new JsonObject());
        assistantTool.add("tool_calls", calls);

        assertFalse(AffinityReviewController.hasDialogue(List.of(situation, tool, assistantTool)));
        assertTrue(AffinityReviewController.hasDialogue(List.of(
                situation, com.minesystem.llm.LlmClient.userMsg("我今天想聊聊"))));
    }
}
