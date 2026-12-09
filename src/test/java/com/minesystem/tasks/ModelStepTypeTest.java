package com.minesystem.tasks;

import com.minesystem.conditions.ConditionEngine;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A step the model writes as a craft or a smelt is stored as a collect step.
 *
 * <p>Those two kinds are counters fed only by a gameplay event, so "smelt 16 copper ingots" stays at
 * 0/16 for a player who already owns the ingots, or got them from a chest - while the FTB quest the
 * plan mirrors only asks for having them. Collect polls the inventory instead, which is the same
 * question. The kinds themselves stay (a pack's own line may still write them); only what the model
 * produces and what an older save holds is converted.
 */
class ModelStepTypeTest {

    private static JsonArray steps(String... specs) {
        return JsonParser.parseString("[" + String.join(",", specs) + "]").getAsJsonArray();
    }

    @Test
    void aModelSmeltOrCraftStepIsStoredAsACollectStep() {
        Quest quest = new Quest("q_copper", "十六个铜锭", "", "ai", "");
        // create_quest builds its steps exactly this way from args.steps.
        String refusal = QuestTools.addModelSteps(quest, steps(
                "{\"type\":\"smelt\",\"target\":\"minecraft:copper_ingot\",\"amount\":16,\"desc\":\"熔炼 16 个铜锭\"}",
                "{\"type\":\"Craft\",\"target\":\"minecraft:crafting_table\",\"amount\":1,\"desc\":\"做一张工作台\"}",
                "{\"type\":\"kill\",\"target\":\"minecraft:zombie\",\"amount\":5}"));
        assertNull(refusal, "a craft or smelt step is converted, never refused: " + refusal);
        assertEquals(3, quest.steps.size(), "no step is dropped");

        Step smelt = quest.steps.get(0);
        assertEquals(Step.COLLECT, smelt.type, "the pack asks for the ingots, not for the act of smelting them");
        assertEquals("minecraft:copper_ingot", smelt.target, "the target is kept");
        assertEquals(16, smelt.amount, "the amount is kept");
        assertEquals("熔炼 16 个铜锭", smelt.desc, "the description is kept");
        assertEquals("s1", smelt.id);
        assertTrue(ConditionEngine.worthPolling(smelt.type), "a collect step is read from the inventory");

        Step craft = quest.steps.get(1);
        assertEquals(Step.COLLECT, craft.type, "craft is converted the same way, whatever its case");
        assertEquals("minecraft:crafting_table", craft.target);
        assertEquals(1, craft.amount);
        assertEquals("做一张工作台", craft.desc);

        assertEquals(Step.KILL, quest.steps.get(2).type, "every other kind is stored as written");
        assertEquals("s3", quest.steps.get(2).id);
    }

    @Test
    void loadingAnOlderFileConvertsSmeltAndCraftStepsAndKeepsTheirProgress(@TempDir Path dir) throws Exception {
        String legacy = "[{\"id\":\"q_old\",\"title\":\"铜\",\"source\":\"ai\",\"steps\":["
                + "{\"id\":\"s1\",\"type\":\"smelt\",\"target\":\"minecraft:copper_ingot\",\"amount\":16,"
                + "\"desc\":\"熔炼 16 个铜锭\",\"status\":\"pending\",\"progress\":0},"
                + "{\"id\":\"s2\",\"type\":\"craft\",\"target\":\"minecraft:copper_block\",\"amount\":16,"
                + "\"desc\":\"合成 16 个铜块\",\"status\":\"done\",\"progress\":16,"
                + "\"startedAt\":1000,\"completedAt\":1234,\"consume\":true}]}]";
        Files.writeString(dir.resolve("quests.json"), legacy, StandardCharsets.UTF_8);

        QuestStore store = QuestStore.load(dir.toFile());
        List<Quest> quests = store.list();
        assertEquals(1, quests.size());
        Step pending = quests.get(0).steps.get(0);
        Step done = quests.get(0).steps.get(1);

        assertEquals(Step.COLLECT, pending.type, "an unfinished smelt step becomes a collect step");
        assertEquals("minecraft:copper_ingot", pending.target);
        assertEquals(16, pending.amount);
        assertEquals(Step.PENDING, pending.status);
        assertEquals(0L, pending.progress);

        assertEquals(Step.COLLECT, done.type, "an unfinished craft step becomes a collect step too");
        assertEquals("minecraft:copper_block", done.target);
        assertEquals(Step.DONE, done.status, "a step that was done stays done");
        assertEquals(16L, done.progress, "earned progress is not reset");
        assertEquals(1000L, done.startedAt);
        assertEquals(1234L, done.completedAt);
        assertTrue(done.consume, "no other field of the step is touched");

        // The migrated kinds are written straight back, so the file matches what is shown.
        String saved = Files.readString(dir.resolve("quests.json"), StandardCharsets.UTF_8);
        assertFalse(saved.contains("\"type\":\"smelt\"") || saved.contains("\"type\":\"craft\""),
                "the migrated kinds are persisted: " + saved);
        assertTrue(saved.contains("\"type\":\"collect\""), saved);

        QuestStore reloaded = QuestStore.load(dir.toFile());
        assertEquals(Step.COLLECT, reloaded.list().get(0).steps.get(0).type);
        assertEquals(Step.COLLECT, reloaded.list().get(0).steps.get(1).type);
        assertEquals(Step.DONE, reloaded.list().get(0).steps.get(1).status);
    }

    @Test
    void theModelIsNoLongerToldToWriteCraftOrSmeltSteps() {
        JsonObject step = new QuestTools.CreateQuest().parametersSchema()
                .getAsJsonObject("properties").getAsJsonObject("steps")
                .getAsJsonObject("items").getAsJsonObject("properties");
        String kinds = step.getAsJsonObject("type").get("description").getAsString();
        assertTrue(kinds.contains("collect"), kinds);
        assertFalse(kinds.contains("craft"), "create_quest no longer advertises craft: " + kinds);
        assertFalse(kinds.contains("smelt"), "create_quest no longer advertises smelt: " + kinds);
        assertTrue(step.getAsJsonObject("target").get("description").getAsString().contains("ftb_task"),
                "the FTB bindings are still described");

        // "Minecraft"/"minecraft:..." contain the letters of craft, so the rules are read without them.
        String rules = com.minesystem.goals.PackPlanningController.PLANNING_RULES
                .replace("Minecraft", "").replace("minecraft", "");
        assertTrue(rules.contains("collect"), rules);
        assertFalse(rules.contains("craft"), "the planning rules no longer name craft: " + rules);
        assertFalse(rules.contains("smelt"), "the planning rules no longer name smelt: " + rules);
    }
}
