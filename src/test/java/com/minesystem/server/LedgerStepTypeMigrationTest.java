package com.minesystem.server;

import com.minesystem.conditions.ConditionEngine;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 0.15.164: the server ledger keeps the definitions of the quests the companion wrote, and
 * progress is checked against those. A quest saved before 0.15.163 with smelt/craft steps must
 * come out of the ledger as collect, or the server refuses the client's collect progress
 * ("该进度由服务端游戏事件记录") and syncs the smelt definition back over the migrated copy.
 */
class LedgerStepTypeMigrationTest {

    private static String storedQuest() {
        Quest quest = new Quest("q_ingots", "熔炉烧粗矿", "", "ai", "");
        quest.steps.add(new Step("s1", Step.SMELT, "minecraft:copper_ingot", 16, "烧铜锭"));
        quest.steps.add(new Step("s2", Step.CRAFT, "minecraft:iron_ingot", 16, "铁锭"));
        Step ftb = new Step("s3", "ftb_quest", "5BA86B01337A91D5", 1, "任务书确认");
        ftb.status = Step.DONE;
        ftb.progress = 1;
        quest.steps.add(ftb);
        return quest.toJson().toString();
    }

    @Test
    void ledgerCustomQuestStepsDecodeAsCollect() {
        Quest quest = QuestAuthority.readQuest(storedQuest());
        assertNotNull(quest);
        assertEquals(Step.COLLECT, quest.step("s1").type);
        assertEquals(Step.COLLECT, quest.step("s2").type);
        assertEquals("ftb_quest", quest.step("s3").type);
        assertEquals("minecraft:copper_ingot", quest.step("s1").target);
        assertEquals(16, quest.step("s1").amount);
    }

    @Test
    void migratedLedgerStepsAcceptPolledProgress() {
        Quest quest = QuestAuthority.readQuest(storedQuest());
        assertNotNull(quest);
        assertFalse(ConditionEngine.wantsEvent(quest.step("s1").type),
                "server must not refuse polled progress as event-owned");
        assertFalse(ConditionEngine.wantsEvent(quest.step("s2").type));
    }
}
