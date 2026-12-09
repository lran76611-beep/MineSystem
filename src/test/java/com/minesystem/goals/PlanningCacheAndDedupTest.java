package com.minesystem.goals;

import com.minesystem.agent.PlanningWindow;
import com.minesystem.llm.LlmClient;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Step;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies unified planning-context deduplication across {@link PlanningWindowFacts},
 * {@link PlanningBrief}, and compact writeback constraints in {@link PackPlanningController}.
 */
class PlanningCacheAndDedupTest {

    @Test
    void scansVerbatimFactsAndIgnoresTruncatedOrErrorEntries() {
        List<JsonObject> history = new ArrayList<>();
        // 1. Verbatim prior brief with a candidate goal and a complete recipe (plus a clipped recipe that must NOT be cached).
        history.add(PlanningWindow.briefMsg(PlanningBrief.HEADER + "\n\n"
                + "## 候选链节点详情（已含完成条件与 ftb_task ID，已列出的无需再调 query_goals）\n"
                + "- [可做] 焦炉砖块 [g_coke_bricks]\n"
                + "  条件：收集 焦炉砖块 ×25\n"
                + "- [待前置完成后解锁] 钢锭 [g_steel]（条件/绑定/说明见前文，无需重查）\n\n"
                + "## 配方：gtceu:coke_oven_bricks\n"
                + "工作台：焦炉砖×8 + 水泥桶 → 焦炉砖块×2\n\n"
                + "## 配方：gtceu:clipped_item\n"
                + "工作台：A + B → C\n……（已截断，需要时再用工具查）\n"));

        // 2. Assistant calls + tool results: one verbatim recipe, one truncated recipe, one error, one goal_guidance.
        JsonObject r1 = new JsonObject();
        r1.addProperty("output", "gtceu:cement_bucket");
        JsonObject r2 = new JsonObject();
        r2.addProperty("output", "gtceu:truncated_item");
        JsonObject r3 = new JsonObject();
        r3.addProperty("item", "minecraft:iron_ingot");
        JsonArray keys = new JsonArray();
        keys.add("shift");
        r3.add("keys", keys);
        JsonObject gSave = new JsonObject();
        gSave.addProperty("action", "save");
        gSave.addProperty("goal_id", "g_prev");
        gSave.addProperty("route_summary", "先做水泥桶再压焦炉砖块，完成后接木炭与焦煤。");

        history.add(LlmClient.assistantMsgWithTools("", List.of(
                new LlmClient.ToolCall("c1", "find_recipes", r1.toString()),
                new LlmClient.ToolCall("c2", "find_recipes", r2.toString()),
                new LlmClient.ToolCall("c3", "item_info", r3.toString()),
                new LlmClient.ToolCall("c4", "goal_guidance", gSave.toString()))));
        history.add(LlmClient.toolMsg("c1", "工作台：小撮铁粉×2 + 铁桶 + 黏土粉 + 水桶 → 水泥桶"));
        history.add(LlmClient.toolMsg("c2", "工作台：A → B" + PlanningWindow.RESULT_CUT));
        history.add(LlmClient.toolMsg("c3", "铁锭：用于合成各种工具和铁板。"));
        history.add(LlmClient.toolMsg("c4", "路线摘要已保存。"));

        PlanningWindowFacts facts = PlanningWindowFacts.scan(history);
        assertTrue(facts.hasPriorWindow());
        assertTrue(facts.hasVerbatimPriorRuns());
        assertTrue(facts.hasGoalDetails("g_coke_bricks"));
        assertFalse(facts.hasGoalDetails("g_steel"), "pointer line must not be treated as full details");
        assertTrue(facts.hasRecipeOutput("gtceu:coke_oven_bricks"));
        assertTrue(facts.hasRecipeOutput("gtceu:cement_bucket"));
        assertFalse(facts.hasRecipeOutput("gtceu:clipped_item"), "clipped brief recipe must stay queryable");
        assertFalse(facts.hasRecipeOutput("gtceu:truncated_item"), "RESULT_CUT recipe must stay queryable");
        assertTrue(facts.hasPlan("先做水泥桶再压焦炉砖块，完成后接木炭与焦煤。"));

        // Exact repeat of verbatim find_recipes -> deduplicated; drill-down with category -> allowed.
        JsonObject repeatCement = new JsonObject();
        repeatCement.addProperty("output", "GTCEU:CEMENT_BUCKET");
        repeatCement.addProperty("mode", "auto");
        repeatCement.addProperty("page", 1);
        String dedup = facts.checkDuplicate("find_recipes", repeatCement, null);
        assertNotNull(dedup);
        assertTrue(dedup.startsWith(PlanningWindowFacts.DEDUP_PREFIX), dedup);

        JsonObject drillDown = new JsonObject();
        drillDown.addProperty("output", "gtceu:cement_bucket");
        drillDown.addProperty("category", "create:mixing");
        assertNull(facts.checkDuplicate("find_recipes", drillDown, null));

        // item_info dedup ignores case; different keys allowed.
        JsonObject repeatItem = new JsonObject();
        repeatItem.addProperty("item", "MINECRAFT:IRON_INGOT");
        JsonArray keysUpper = new JsonArray();
        keysUpper.add("SHIFT");
        repeatItem.add("keys", keysUpper);
        assertNotNull(facts.checkDuplicate("item_info", repeatItem, null));
        JsonObject bareItem = new JsonObject();
        bareItem.addProperty("item", "minecraft:iron_ingot");
        assertNull(facts.checkDuplicate("item_info", bareItem, null));

        // query_goals(goal_id=...) deduped while incomplete, allowed once completed.
        JsonObject repeatGoal = new JsonObject();
        repeatGoal.addProperty("goal_id", "g_coke_bricks");
        GoalProgress progress = new GoalProgress();
        assertNotNull(facts.checkDuplicate("query_goals", repeatGoal, progress));
        progress.complete("g_coke_bricks");
        assertNull(facts.checkDuplicate("query_goals", repeatGoal, progress));
    }

    @Test
    void continuationBriefDeduplicatesKnownGoalsRecipesPlanAndReceipts(@TempDir Path dir) {
        GoalSet set = new GoalSet();
        set.id = "pack";
        GoalSet.Chapter ch = new GoalSet.Chapter();
        ch.id = "ch1";
        ch.title = "蒸汽时代";
        set.chapters.add(ch);

        BaseGoal prev = new BaseGoal();
        prev.id = "g0";
        prev.chapter = "ch1";
        prev.title = "安山合金板";

        BaseGoal gKnown = new BaseGoal();
        gKnown.id = "g1";
        gKnown.chapter = "ch1";
        gKnown.title = "焦炉砖块";
        gKnown.desc = "用黏土和水泥压出 25 块焦炉砖块并搭好焦炉。";
        gKnown.requires.add("g0");
        BaseGoal.Completion c1 = new BaseGoal.Completion();
        c1.type = Step.COLLECT; c1.target = "gtceu:coke_oven_bricks"; c1.amount = 25;
        gKnown.completions = new ArrayList<>(List.of(c1));

        BaseGoal gNew = new BaseGoal();
        gNew.id = "g2";
        gNew.chapter = "ch1";
        gNew.title = "焦煤";
        gNew.desc = "把煤炭塞进焦炉烧出焦煤和杂酚油。";
        gNew.requires.add("g1");
        BaseGoal.Completion c2 = new BaseGoal.Completion();
        c2.type = Step.COLLECT; c2.target = "gtceu:coke_gem"; c2.amount = 4;
        gNew.completions = new ArrayList<>(List.of(c2));

        set.nodes.add(prev);
        set.nodes.add(gKnown);
        set.nodes.add(gNew);

        CompanionState state = CompanionState.load(dir.toFile());
        state.goals().goalSetId = "pack";
        state.goals().complete("g0");
        state.goals().routeGoalId = "g0";
        String savedPlan = "先做安山合金板，完成后接着做焦炉砖块。";
        state.goals().routeSummary = savedPlan;

        List<JsonObject> priorWindow = new ArrayList<>();
        priorWindow.add(PlanningWindow.briefMsg(PlanningBrief.HEADER + "\n\n"
                + "## 候选链节点详情（已含完成条件与 ftb_task ID，已列出的无需再调 query_goals）\n"
                + "- [可做] 焦炉砖块 [g1]\n"
                + "  条件：收集 焦炉砖块 ×25\n\n"
                + "## 配方：gtceu:coke_oven_bricks\n"
                + "工作台：焦炉砖×8 + 水泥桶 → 焦炉砖块×2\n"));
        JsonObject saveArgs = new JsonObject();
        saveArgs.addProperty("action", "save");
        saveArgs.addProperty("goal_id", "g0");
        saveArgs.addProperty("route_summary", savedPlan);
        priorWindow.add(LlmClient.assistantMsgWithTools("", List.of(
                new LlmClient.ToolCall("s1", "goal_guidance", saveArgs.toString()))));
        priorWindow.add(LlmClient.toolMsg("s1", "路线摘要已保存。"));

        PlanningWindowFacts facts = PlanningWindowFacts.scan(priorWindow);
        AtomicInteger recipeReads = new AtomicInteger();
        List<String> recipeItemsRead = new ArrayList<>();
        PlanningBrief.Reader reader = (name, args) -> {
            if ("find_recipes".equals(name)) {
                recipeReads.incrementAndGet();
                recipeItemsRead.add(args.get("output").getAsString());
                return "焦炉：煤炭 → " + args.get("output").getAsString();
            }
            return "ok";
        };

        String brief = PlanningBrief.buildContinuation(state, set, List.of(), List.of(),
                List.of("【2026-11-28】旧规划回执：已发布安山合金板"), facts, reader);

        assertFalse(brief.contains("## 首轮路线导航"), "continuation with prior window omits duplicate route excerpt");
        assertFalse(brief.contains("## 以往的规划回执"), "verbatim prior window omits duplicate receipts");
        assertTrue(brief.contains("见前文 goal_guidance 保存的执行计划"), brief);
        assertTrue(brief.contains("[g1]（条件/绑定/说明见前文，无需重查）"), brief);
        assertTrue(brief.contains("把煤炭塞进焦炉烧出焦煤和杂酚油"), "new goal g2 stays expanded in full");
        assertEquals(List.of("gtceu:coke_gem"), recipeItemsRead,
                "known recipe gtceu:coke_oven_bricks must not be re-queried; new item gtceu:coke_gem still pre-read");
        assertTrue(brief.contains("已核实配方（前文已有，无需再调 find_recipes）"), brief);
        assertTrue(brief.contains("gtceu:coke_oven_bricks"), brief);
    }

    @Test
    void writebackRulesKeepHardCapAndAddConciseBudgets() {
        String rules = PackPlanningController.PLANNING_RULES;
        assertTrue(rules.contains("220 字以内") && rules.contains("600 字以内"), rules);
        assertTrue(rules.contains("100～150 字以内"), rules);
        assertTrue(rules.contains("≤ 40 字") && rules.contains("≤ 25 字"), rules);
        assertTrue(rules.contains("前文统一规划记录里保留了以往查过的完整配方"), rules);
    }
}
