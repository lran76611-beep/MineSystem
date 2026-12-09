package com.minesystem.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.compat.ftb.FtbProgress;
import com.minesystem.server.QuestLedger.PlayerRecord;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestLine;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Adopting an established world's history, from the server.
 *
 * <p>The rules here decide what a player is told they have already done, and - the part that
 * matters more - what must not be paid a second time. A quest the pack finished months ago arriving
 * with its rewards outstanding would hand the player a stack of items they were already given, and
 * the mistake would be invisible until it was duplicated.
 *
 * <p>These are checked as a pure function, without a server, because the file reading around them is
 * the part that needs a world and checking it in-game is how a rule like this goes untested.
 */
class ServerFtbBackfillTest {

    private static final String QUEST_HEX = "7942A6A571A4C5EB";
    private static final String TASK_HEX = "1234567890ABCDEF";
    private static final long PACK_TIME = 1700000000000L;

    /** An imported quest, as the importer writes it: {@code ch<chapter>_<hex id>}. */
    private static Quest imported() {
        Quest quest = new Quest("chTEST_" + QUEST_HEX, "先找点木头", "", QuestLine.SOURCE, "");
        Step step = new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "");
        step.sourceId = TASK_HEX;
        quest.steps.add(step);
        quest.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:bread", 3, ""));
        return quest;
    }

    @Test
    void completionDoesNotInventARewardClaim() {
        // The whole point, and the rule that is easiest to get wrong: adopted, NOT awarded.
        Quest quest = imported();
        PlayerRecord record = new PlayerRecord();
        FtbProgress pack = FtbProgress.ofCodes(Map.of(QUEST_HEX, PACK_TIME), Map.of());

        int adopted = ServerFtbBackfill.adopt(List.of(quest), pack, record, System.currentTimeMillis());

        assertEquals(1, adopted);
        assertTrue(record.completed.containsKey(quest.id), "the quest is adopted as finished");
        assertEquals(PACK_TIME, record.completed.get(quest.id), "with the pack's own timestamp");
        assertTrue(record.paidRewards.isEmpty(), "FTB completion does not prove reward receipt");
    }

    @Test
    void adoptingIsIdempotent() {
        // Login runs on every join, so a second pass must not change anything or restamp a time.
        Quest quest = imported();
        PlayerRecord record = new PlayerRecord();
        FtbProgress pack = FtbProgress.ofCodes(Map.of(QUEST_HEX, PACK_TIME), Map.of());

        ServerFtbBackfill.adopt(List.of(quest), pack, record, 1L);
        long stamped = record.completed.get(quest.id);
        int second = ServerFtbBackfill.adopt(List.of(quest), pack, record, 999L);

        assertEquals(0, second, "a quest already adopted is not adopted again");
        assertEquals(stamped, record.completed.get(quest.id), "and its time is not restamped");
        assertEquals(0, record.paidRewards.size(), "repeated backfill must not invent payouts");
    }

    @Test
    void aHalfDoneTaskKeepsItsCount() {
        Quest quest = imported();
        PlayerRecord record = new PlayerRecord();
        FtbProgress pack = FtbProgress.ofCodes(Map.of(), Map.of(TASK_HEX, 5L));

        assertEquals(0, ServerFtbBackfill.adopt(List.of(quest), pack, record, 1L));

        assertFalse(record.completed.containsKey(quest.id), "five of eight is not finished");
        assertEquals(5L, record.stepProgress.get(QuestAuthority.stepKey(quest.id, "s1")));
    }

    @Test
    void aLowerCountFromThePackDoesNotUndoProgress() {
        // This mod may have recorded more than the pack knew about, and adopting a smaller number
        // would take the player's progress away from them.
        Quest quest = imported();
        PlayerRecord record = new PlayerRecord();
        record.stepProgress.put(QuestAuthority.stepKey(quest.id, "s1"), 7L);
        FtbProgress pack = FtbProgress.ofCodes(Map.of(), Map.of(TASK_HEX, 3L));

        ServerFtbBackfill.adopt(List.of(quest), pack, record, 1L);

        assertEquals(7L, record.stepProgress.get(QuestAuthority.stepKey(quest.id, "s1")),
                "a smaller number wins nothing");
    }

    @Test
    void aQuestTheCompanionWroteIsLeftAlone() {
        // It has no FTB id, so there is no pack progress that could belong to it - and adopting
        // something for it would be inventing history.
        Quest own = new Quest("q_mine", "自己写的", "", "ai", "");
        own.steps.add(new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, ""));
        PlayerRecord record = new PlayerRecord();

        ServerFtbBackfill.adopt(List.of(own), FtbProgress.ofCodes(Map.of(), Map.of()), record, 1L);

        assertTrue(record.completed.isEmpty());
        assertTrue(record.stepProgress.isEmpty());
    }

    @Test
    void aQuestThePackDidNotFinishIsLeftOpen() {
        Quest quest = imported();
        PlayerRecord record = new PlayerRecord();
        // Progress belongs to a different quest's task, so nothing here applies.
        FtbProgress pack = FtbProgress.ofCodes(Map.of("AAAAAAAAAAAAAAAA", PACK_TIME), Map.of());

        assertEquals(0, ServerFtbBackfill.adopt(List.of(quest), pack, record, 1L));
        assertTrue(record.completed.isEmpty(), "nothing was adopted from an unrelated id");
    }

    @Test
    void theImportedIdAndThePackIdMeetInTheMiddle() {
        // The id in the line is ch<chapter>_<hex>, and the pack keys its progress by the hex. If the
        // two ever stopped meeting, every adoption would silently do nothing - which is exactly the
        // shape of the defect the hex/radix bug had.
        String hex = FtbProgress.ftbIdOf("chTEST_" + QUEST_HEX);
        assertEquals(QUEST_HEX, hex);
        assertFalse(FtbProgress.ftbIdOf("q_mine") == null, "a non-imported id still yields something");
        // Case is not normalised on the way out, and does not need to be: the pack's map is keyed by
        // the parsed long, so a lower-case id in a file resolves to the same entry.
        assertTrue(FtbProgress.ofCodes(Map.of(QUEST_HEX.toLowerCase(), 1L), Map.of())
                        .isCompleted(QUEST_HEX.toLowerCase()),
                "a lower-case id in the file still resolves");
        assertTrue(FtbProgress.ofCodes(Map.of(QUEST_HEX, 1L), Map.of())
                        .isCompleted(QUEST_HEX), "and so does an upper-case one");
    }
}