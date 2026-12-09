package com.minesystem.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.conditions.Checks;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Quest lines: the format a pack authors, and the one the FTB importer writes into.
 *
 * <p>This is what makes the quest system stand without FTB Quests: a line file is read as written,
 * its quests are namespaced so two packs cannot collide, and the progress a player has already
 * made survives a line being re-read. Everything here is checked without a client, which is the
 * point of keeping the format a plain data shape.
 */
class QuestLineTest {

    private static final Gson GSON = new Gson();

    private static QuestLine line(String id, Quest... quests) {
        QuestLine line = new QuestLine();
        line.id = id;
        line.title = id;
        for (Quest quest : quests) line.quests.add(quest);
        return line;
    }

    private static Step step(String id, String type, String target, int amount) {
        return new Step(id, type, target, amount, "");
    }

    private static Quest quest(String id, Step... steps) {
        Quest quest = new Quest(id, "任务 " + id, "", QuestLine.SOURCE, "");
        for (Step step : steps) quest.steps.add(step);
        return quest;
    }

    @Test
    void aLineNamespacesItsOwnIds() {
        QuestLine line = line("pack", quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1)));
        List<Quest> quests = line.namespaced();

        assertEquals(1, quests.size());
        assertEquals("pack:q1", quests.get(0).id, "two packs both shipping 'q1' must not collide");
        assertEquals(QuestLine.SOURCE, quests.get(0).source, "the quest is marked as the pack's");
        assertTrue(QuestLine.isFromLine(quests.get(0)));
    }

    @Test
    void aChainInsideALineIsRewrittenToMatch() {
        Quest second = quest("q2", step("s1", Checks.VISIT, "minecraft:the_nether", 1));
        second.requires.add("q1");
        QuestLine line = line("pack", quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1)), second);

        List<Quest> quests = line.namespaced();
        assertEquals(List.of("pack:q1"), quests.get(1).requires);
        assertTrue(quests.get(1).unlockedBy(quests) == false, "the chain still gates");
        quests.get(0).steps.get(0).status = Step.DONE;
        assertTrue(quests.get(1).unlockedBy(quests));
    }

    @Test
    void authoringProblemsAreReportedRatherThanFatal() {
        Quest noSteps = quest("q1");
        Quest dangling = quest("q2", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        dangling.requires.add("q_missing");
        QuestLine line = line("pack", noSteps, dangling);

        List<String> problems = line.validate();
        assertTrue(problems.stream().anyMatch(p -> p.contains("no steps")), problems.toString());
        // A chain pointing outside the line can never be satisfied, so it is named rather than
        // silently leaving the quest unreachable.
        assertTrue(problems.stream().anyMatch(p -> p.contains("q_missing")), problems.toString());

        // The line still loads, and the good quest is still playable.
        assertEquals(2, line.namespaced().size());
    }

    @Test
    void aLineSurvivesAJsonRoundTrip() {
        QuestLine line = line("pack", quest("q1", step("s1", Checks.KILL, "minecraft:zombie", 5)));
        line.desc = "示例";
        line.requiresMod.add("ftbquests");
        line.quests.get(0).rewards.add(new Reward("r1", Reward.ITEM, "minecraft:bread", 3, ""));

        QuestLine restored = GSON.fromJson(GSON.toJson(line), QuestLine.class);
        assertEquals("pack", restored.id);
        assertEquals("示例", restored.desc);
        assertEquals(List.of("ftbquests"), restored.requiresMod);
        assertEquals(1, restored.quests.size());
        assertEquals("minecraft:bread", restored.quests.get(0).rewards.get(0).target);
        assertEquals(5, restored.quests.get(0).steps.get(0).amount);
    }

    @Test
    void progressIsCarriedWhenALineIsReRead() {
        // The pack fixed a typo, so the quest arrives again - and the player must not be asked to
        // do the work again. Everything earned is carried across by id.
        Quest old = quest("q1",
                step("s1", Checks.COLLECT, "minecraft:oak_log", 8),
                step("s2", Checks.KILL, "minecraft:zombie", 3));
        old.id = "pack:q1";
        old.steps.get(0).status = Step.DONE;
        old.steps.get(0).progress = 8;
        old.steps.get(1).progress = 2;
        old.doneAt = 111L;
        old.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:bread", 1, ""));
        old.rewards.get(0).claimedAt = 222L;

        Quest fresh = quest("q1",
                step("s1", Checks.COLLECT, "minecraft:oak_log", 9),
                step("s2", Checks.KILL, "minecraft:zombie", 3));
        fresh.id = "pack:q1";
        fresh.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:bread", 1, ""));

        fresh.carryProgressFrom(old);

        assertEquals(Step.DONE, fresh.steps.get(0).status, "a finished step stays finished");
        assertEquals(2, fresh.steps.get(1).progress, "a part-done count is kept");
        assertEquals(9, fresh.steps.get(0).amount, "the pack's new amount still applies");
        assertEquals(222L, fresh.rewards.get(0).claimedAt, "an already-paid reward is not paid again");
        assertEquals(111L, fresh.doneAt);
    }

    @Test
    void aStepTheLineDroppedIsLeftBehind(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        // Removed from the file means removed from the quest: carrying it over would keep asking
        // for something the pack no longer wants.
        Quest old = quest("q1",
                step("s1", Checks.COLLECT, "minecraft:oak_log", 1),
                step("s2", Step.CUSTOM, "旧要求", 1));
        old.id = "pack:q1";
        old.steps.get(1).status = Step.DONE;

        Quest fresh = quest("q1", step("s1", Checks.COLLECT, "minecraft:oak_log", 1));
        fresh.id = "pack:q1";
        fresh.carryProgressFrom(old);

        assertEquals(1, fresh.steps.size());
        assertEquals(Step.PENDING, fresh.steps.get(0).status);
    }

    @Test
    void anyOneOfTheseGatesAQuestChain() {
        // Imported packs use FTB's one_completed often enough that a chain has to express it too.
        Quest joined = quest("q3", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        joined.requires.addAll(List.of("q1", "q2"));
        joined.minRequired = 1;
        Quest first = quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1));
        Quest second = quest("q2", step("s1", Checks.COLLECT, "minecraft:dirt", 1));
        List<Quest> all = List.of(first, second, joined);

        assertFalse(joined.unlockedBy(all));
        first.steps.get(0).status = Step.DONE;
        assertTrue(joined.unlockedBy(all), "one of the two routes is enough");
    }

    @Test
    void aLineIsOnlyUsableWhenItsModsArePresent() {
        QuestLine line = line("pack", quest("q1", step("s1", Checks.COLLECT, "minecraft:stone", 1)));
        line.requiresMod.add("a_mod_that_is_not_installed");
        // ModList is not available headless, so what is pinned here is the shape: an empty list
        // means "always", and a line declares its requirements rather than assuming them.
        assertTrue(new QuestLine().requiresMod.isEmpty());
        assertFalse(line.requiresMod.isEmpty());
        assertNotNull(line.namespaced());
    }
}