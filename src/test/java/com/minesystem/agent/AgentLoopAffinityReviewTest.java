package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmClient;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentLoopAffinityReviewTest {

    @Test
    void eventIdIsStableForTheSameMinecraftDayAndDimension() {
        assertEquals("daily-review:42:trust", AgentLoop.affinityReviewEventId(42, " trust "));
        assertEquals(AgentLoop.affinityReviewEventId(42, "trust"),
                AgentLoop.affinityReviewEventId(42, "trust"));
        assertFalse(AgentLoop.affinityReviewEventId(42, "trust")
                .equals(AgentLoop.affinityReviewEventId(43, "trust")));
        assertTrue(AgentLoop.affinityReviewPrompt(42).contains("daily-review:42:<dimension>"));
    }

    @Test
    void reviewEvidenceKeepsOnlyRecentSpokenDialogue() {
        List<JsonObject> history = new ArrayList<>();
        history.add(ChatStore.situationMsg("世界状态，不是玩家说的话"));
        history.add(LlmClient.userMsg("我今天终于完成了它"));
        history.add(LlmClient.assistantMsg("这确实值得记住"));
        JsonObject tool = new JsonObject();
        tool.addProperty("role", "tool");
        tool.addProperty("content", "工具查询结果");
        history.add(tool);

        String evidence = AgentLoop.recentDialogueForReview(history);

        assertTrue(evidence.contains("用户：我今天终于完成了它"));
        assertTrue(evidence.contains("你：这确实值得记住"));
        assertFalse(evidence.contains("世界状态，不是玩家说的话"));
        assertFalse(evidence.contains("工具查询结果"));
    }

    @Test
    void evidenceFingerprintChangesOnlyWhenTheReviewEvidenceChanges() {
        String first = AgentLoop.recentDialogueForReview(List.of(LlmClient.userMsg("同一段对话")));
        String same = AgentLoop.recentDialogueForReview(List.of(LlmClient.userMsg("同一段对话")));
        String later = AgentLoop.recentDialogueForReview(List.of(LlmClient.userMsg("同一段对话"),
                LlmClient.assistantMsg("新增回应")));

        assertEquals(AgentLoop.reviewEvidenceFingerprint(first),
                AgentLoop.reviewEvidenceFingerprint(same));
        assertNotEquals(AgentLoop.reviewEvidenceFingerprint(first),
                AgentLoop.reviewEvidenceFingerprint(later));
    }
    @Test
    void proactiveTurnsKeepTheStableToolListButNeverExecuteCalls() {
        assertTrue(AgentLoop.mayExecuteTools(true));
        assertFalse(AgentLoop.mayExecuteTools(false));
    }
    @Test
    void compactionLabelsSituationAsAnInternalRecord() {
        String rendered = AgentLoop.renderForSummary(
                List.of(ChatStore.situationMsg("目标进度和已解锁故事，不是用户原话"),
                        LlmClient.userMsg("我想继续往北走")), "");

        assertTrue(rendered.contains("系统记录"));
        assertFalse(rendered.contains("用户：目标进度和已解锁故事"));
        assertTrue(rendered.contains("用户：我想继续往北走"));
    }

    @Test
    void gameplayFactsForReviewIncludeLastDayEntriesWithoutTouchingDialogueFilter(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        com.minesystem.state.CompanionState state = com.minesystem.state.CompanionState.load(root.toFile());
        long now = System.currentTimeMillis();
        assertEquals("", AgentLoop.recentGameplayFactsForReview(state, now));

        state.journal().record(com.minesystem.journal.JournalEntry.FIRST_CRAFT, "minecraft:iron_pickaxe", "铁镐");
        state.journal().record(com.minesystem.journal.JournalEntry.FIRST_DIMENSION, "minecraft:the_nether", "下界");

        String facts = AgentLoop.recentGameplayFactsForReview(state, now + 5_000L);
        assertTrue(facts.contains("近 24 小时客观游戏记录"), facts);
        assertTrue(facts.contains("铁镐"), facts);
        assertTrue(facts.contains("下界"), facts);

        // Entries older than 24h are excluded cleanly
        String expired = AgentLoop.recentGameplayFactsForReview(
                state, now + com.minesystem.affinity.AffinityPolicy.AI_DAY_MILLIS + 60_000L);
        assertEquals("", expired);
    }
}
