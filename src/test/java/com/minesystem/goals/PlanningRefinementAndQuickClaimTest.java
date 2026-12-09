package com.minesystem.goals;

import com.minesystem.compat.ftb.FtbCompletionAccess;
import com.minesystem.compat.ftb.FtbStepBinding;
import com.minesystem.knowledge.ReceiptText;
import com.minesystem.state.CompanionState;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.Reward;
import com.minesystem.tasks.Step;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PlanningRefinementAndQuickClaimTest {
    @TempDir Path temp;

    @AfterEach
    void cleanup() {
        GoalRegistry.clearInjected();
    }

    private static BaseGoal ftbCheckmarkGoal(GoalSet set, String id, String title, String chapter,
                                             String ftbQuestId, String taskId, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = title;
        goal.chapter = chapter;
        goal.ftbQuestId = ftbQuestId;
        goal.requires = new ArrayList<>(List.of(requires));
        BaseGoal.Completion c = new BaseGoal.Completion();
        c.type = Step.FTB_TASK;
        c.target = taskId;
        c.amount = 1;
        c.originalType = "checkmark";
        goal.completions = new ArrayList<>(List.of(c));
        set.nodes.add(goal);
        return goal;
    }

    private static BaseGoal itemGoal(GoalSet set, String id, String title, String chapter,
                                     String itemId, int amount, String... requires) {
        BaseGoal goal = new BaseGoal();
        goal.id = id;
        goal.title = title;
        goal.chapter = chapter;
        goal.requires = new ArrayList<>(List.of(requires));
        BaseGoal.Completion c = new BaseGoal.Completion();
        c.type = Step.COLLECT;
        c.target = itemId;
        c.amount = amount;
        goal.completions = new ArrayList<>(List.of(c));
        set.nodes.add(goal);
        return goal;
    }

    @Test
    void crossNodeFtbBindingsValidateAndReconcileIndependentlyPerNativeQuest() {
        GoalSet set = new GoalSet();
        set.id = "ctnh-multi";
        set.chapters.add(new GoalSet.Chapter("ch1", "原始人，起洞！！", 0));
        BaseGoal welcome = ftbCheckmarkGoal(set, "g_welcome", "欢迎来到CTNH!", "ch1", "A1", "B1");
        BaseGoal start = ftbCheckmarkGoal(set, "g_start", "从此开始你的CTNH之旅", "ch1", "A2", "B2", "g_welcome");
        BaseGoal backpack = ftbCheckmarkGoal(set, "g_backpack", "背起行囊", "ch1", "A3", "B3");
        backpack.rewards.add(new Reward("r1", Reward.ITEM, "sophisticatedbackpacks:gold_backpack", 1, ""));

        GoalRegistry.inject(Map.of(set.id, new com.google.gson.Gson().toJson(set)));

        Quest quest = new Quest("q-merged", "开局起步并领取背包", "", "ai", "");
        quest.goalSetId = set.id;
        quest.goalId = welcome.id;
        Step s1 = new Step("s1", Step.FTB_TASK, "b1", 1, "勾选欢迎");
        Step s2 = new Step("s2", Step.FTB_TASK, "B2", 1, "勾选启程");
        Step s3 = new Step("s3", Step.FTB_TASK, "000B3", 1, "勾领金背包");
        Step s4 = new Step("s4", Step.FTB_QUEST, "a2", 1, "完成启程节点");
        quest.steps.addAll(List.of(s1, s2, s3, s4));

        assertNull(FtbStepBinding.validationRefusal(quest),
                "merged stage quest may bind exact imported ftb_task/ftb_quest ids across goals in the same GoalSet");

        var b1 = FtbStepBinding.binding(quest, s1, set);
        var b2 = FtbStepBinding.binding(quest, s2, set);
        var b3 = FtbStepBinding.binding(quest, s3, set);
        var b4 = FtbStepBinding.binding(quest, s4, set);
        assertEquals("A1", b1.questId());
        assertEquals("A2", b2.questId());
        assertEquals("A3", b3.questId());
        assertEquals("A2", b4.questId());
        assertSame(welcome, FtbStepBinding.resolveGoalForBinding(set, b1));
        assertSame(start, FtbStepBinding.resolveGoalForBinding(set, b2));
        assertSame(backpack, FtbStepBinding.resolveGoalForBinding(set, b3));

        // Reconciling A1 (completed=true, B1=true) must ONLY satisfy s1 — never s4 (ftb_quest A2) or s2/s3.
        var snapA1 = new FtbCompletionAccess.Snapshot(true, true, Map.of("B1", true));
        assertEquals(List.of(s1), FtbCompletionAccess.completedSteps(quest, set, "A1", snapA1));

        // Reconciling A2 (completed=true, B2=true) satisfies s2 and s4, leaving s3 untouched.
        var snapA2 = new FtbCompletionAccess.Snapshot(true, true, Map.of("B2", true));
        assertEquals(List.of(s2, s4), FtbCompletionAccess.completedSteps(quest, set, "A2", snapA2));

        // Reconciling A3 (completed=false, B3=true) satisfies s3 only.
        var snapA3 = new FtbCompletionAccess.Snapshot(false, true, Map.of("B3", true));
        assertEquals(List.of(s3), FtbCompletionAccess.completedSteps(quest, set, "A3", snapA3));

        // Forged ids and wrong sets are still strictly refused.
        quest.steps.add(new Step("forged", Step.FTB_TASK, "DEAD", 1, "forged"));
        assertNotNull(FtbStepBinding.validationRefusal(quest));
    }

    @Test
    void planningModeAllowsReadOnlyLockedGoalDetailsWithPrereqsRewardsAndBindings() {
        GoalSet set = new GoalSet();
        set.id = "ctnh-locked";
        set.chapters.add(new GoalSet.Chapter("ch1", "原始人，起洞！！", 0));
        ftbCheckmarkGoal(set, "g_start", "从此开始", "ch1", "A1", "B1");
        BaseGoal mining = ftbCheckmarkGoal(set, "g_mining", "挖矿", "ch1", "A2", "B2", "g_start");
        mining.desc = "连锁挖矿快捷键提示";
        mining.rewards.add(new Reward("r_prospector", Reward.ITEM, "gtceu:prospector.lv", 1, ""));

        GoalProgress progress = new GoalProgress(set.id);
        progress.ftbUnlocked.put("g_start", true);
        progress.ftbUnlocked.put("g_mining", false);

        // Ordinary mode still blocks locked goal details.
        String ordinary = GoalTools.Query.detail(null, set, progress, "g_mining");
        assertTrue(ordinary.contains("尚未解锁") || ordinary.contains("not unlocked"), ordinary);
        assertFalse(ordinary.contains("B2"), ordinary);

        // Planning read-only mode returns full conditions, prerequisites, ftb_task binding, and rewards.
        String planning = GoalTools.withPlanningReadOnly(() ->
                GoalTools.Query.detail(null, set, progress, "g_mining"));
        assertTrue(planning.contains("仅限规划参考") || planning.contains("planning reference"), planning);
        assertTrue(planning.contains("从此开始[g_start]"), planning);
        assertTrue(planning.contains("\"type\":\"ftb_task\",\"target\":\"B2\""), planning);
        assertTrue(planning.contains("prospector") || planning.contains("探矿"), planning);

        // PlanningWindowFacts ignores legacy locked-refusal receipts so they never poison dedup.
        PlanningWindowFacts facts = PlanningWindowFacts.empty();
        JsonObject args = new JsonObject();
        args.addProperty("goal_id", "g_mining");
        facts.recordCall("query_goals", args, ordinary);
        assertFalse(facts.hasGoalDetails("g_mining"));
        facts.recordCall("query_goals", args, planning);
        assertTrue(facts.hasGoalDetails("g_mining"));
    }

    @Test
    void planningBriefSurfacesRewardsQuickClaimCheckmarksAndDeprioritizesZeroRewardWelcomeLeaves() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "ctnh-brief";
        set.chapters.add(new GoalSet.Chapter("ch1", "原始人，起洞！！", 0));
        set.chapters.add(new GoalSet.Chapter("market", "小市场", 1));

        // 4 zero-reward dead-end intro leaves placed FIRST in declaration order.
        for (int i = 1; i <= 4; i++) {
            ftbCheckmarkGoal(set, "intro_" + i, "说明页" + i, "ch1", "100" + i, "200" + i);
        }
        // Main progression root + downstream item goal.
        ftbCheckmarkGoal(set, "main_root", "欢迎来到CTNH!", "ch1", "A100", "B100");
        itemGoal(set, "main_craft", "石镐起步", "ch1", "minecraft:stone_pickaxe", 1, "main_root");

        // Unlocked high-value quick-claim checkmark in active chapter.
        BaseGoal backpack = ftbCheckmarkGoal(set, "g_backpack", "背起行囊", "ch1", "A200", "B200");
        backpack.rewards.add(new Reward("r_bp", Reward.ITEM, "sophisticatedbackpacks:gold_backpack", 1, ""));

        // 1-hop upcoming high-value checkmark in active chapter (depends on main_root).
        BaseGoal mining = ftbCheckmarkGoal(set, "g_mining", "挖矿", "ch1", "A300", "B300", "main_root");
        mining.rewards.add(new Reward("r_pr", Reward.ITEM, "gtceu:prospector.lv", 1, ""));

        // 5 unlocked item checkmarks in another chapter ("小市场") -> capped to MAX_QUICK_CLAIM_PER_OTHER_CHAPTER (3).
        for (int i = 1; i <= 5; i++) {
            BaseGoal m = ftbCheckmarkGoal(set, "mkt_" + i, "商店赠品" + i, "market", "C10" + i, "D10" + i);
            m.rewards.add(new Reward("rm" + i, Reward.ITEM, "minecraft:bread", 4, ""));
        }

        GoalProgress progress = new GoalProgress(set.id);
        for (BaseGoal g : set.nodes) {
            progress.ftbUnlocked.put(g.id, g.requires == null || g.requires.isEmpty());
        }

        // 1. candidateChain prioritizes progression chain (main_root -> main_craft) over 0-reward welcome leaves.
        List<BaseGoal> chain = PlanningBrief.candidateChain(set, progress, "ch1");
        List<String> chainIds = chain.stream().map(g -> g.id).toList();
        assertTrue(chainIds.contains("main_root"), "progression root must not be crowded out by 0-reward leaves: " + chainIds);
        assertTrue(chainIds.contains("main_craft"), "downstream main task must appear in candidateChain: " + chainIds);
        assertTrue(chainIds.contains("g_backpack"), "reward checkmark beats 0-reward leaves: " + chainIds);

        // 2. bearings() prints reward summaries on incomplete nodes.
        PlanningBrief.Bearings bearings = PlanningBrief.bearings(set, progress, null);
        assertTrue(bearings.nodes().contains("背起行囊 [g_backpack]｜任务书勾选｜奖励："), bearings.nodes());
        assertTrue(bearings.nodes().contains("挖矿 [g_mining]｜任务书勾选｜奖励："), bearings.nodes());

        // 3. Full brief and continuation brief both include dedicated quick-claim section with exact ftb_task bindings.
        GoalRegistry.inject(Map.of(set.id, new com.google.gson.Gson().toJson(set)));
        CompanionState state = CompanionState.load(temp.resolve("brief-world").toFile());
        state.setGoals(progress);
        state.saveWorld();

        String brief = PlanningBrief.build(state, set, List.of(), List.of(), List.of(), (n, a) -> "");
        assertTrue(brief.contains("## 可顺手勾选领奖的节点"), brief);
        assertTrue(brief.contains("[可立即领] 「原始人，起洞！！」背起行囊 [g_backpack]"), brief);
        assertTrue(brief.contains("\"type\":\"ftb_task\",\"target\":\"B200\""), brief);
        assertTrue(brief.contains("[随本段解锁｜前置：欢迎来到CTNH!] 「原始人，起洞！！」挖矿 [g_mining]"), brief);
        assertTrue(brief.contains("\"type\":\"ftb_task\",\"target\":\"B300\""), brief);
        assertFalse(brief.substring(brief.indexOf("## 可顺手勾选领奖的节点")).contains("intro_1"),
                "0-reward welcome leaves must not appear in quick-claim section");
        long marketRows = brief.lines().filter(l -> l.contains("「小市场」商店赠品")).count();
        assertEquals(PlanningBrief.MAX_QUICK_CLAIM_PER_OTHER_CHAPTER, marketRows,
                "other unlocked chapters are capped so they cannot flood the quick-claim list");

        // Continuation brief also includes quick-claim section.
        progress.routeGoalId = "main_root";
        progress.routeSummary = "先完成欢迎页，再做石镐起步。";
        progress.completeIfFirst("main_root");
        String cont = PlanningBrief.buildContinuation(state, set, List.of(), List.of(), List.of(), (n, a) -> "");
        assertTrue(cont.contains("## 可顺手勾选领奖的节点"), cont);
        assertTrue(cont.contains("背起行囊 [g_backpack]"), cont);
    }

    @Test
    void nextGoalsRejectsInvertedPrerequisiteOrderWithoutMutatingQueue() throws Exception {
        GoalSet set = new GoalSet();
        set.id = "order-pack";
        set.chapters.add(new GoalSet.Chapter("ch1", "机械起步", 0));
        itemGoal(set, "g_alloy", "安山合金", "ch1", "create:andesite_alloy", 8);
        itemGoal(set, "g_press", "动力冲压机", "ch1", "create:mechanical_press", 1, "g_alloy");
        itemGoal(set, "g_plate", "安山合金板", "ch1", "gtceu:andesite_alloy_plate", 4, "g_press");

        GoalRegistry.inject(Map.of(set.id, new com.google.gson.Gson().toJson(set)));
        CompanionState state = CompanionState.load(temp.resolve("order-world").toFile());
        state.setGoals(new GoalProgress(set.id));
        state.saveWorld();

        JsonArray inverted = new JsonArray();
        inverted.add(nextGoalEntry("g_plate", "压安山合金板", "安山合金板", "create:andesite_alloy", 4));
        inverted.add(nextGoalEntry("g_press", "做冲压机", "动力冲压机", "create:mechanical_press", 1));

        JsonObject badSave = new JsonObject();
        badSave.addProperty("action", "save");
        badSave.addProperty("goal_id", "g_alloy");
        badSave.addProperty("route_summary", "先做安山合金。");
        badSave.add("next_goals", inverted);

        String err = GoalGuidanceSkill.save(state, badSave);
        assertTrue(err.startsWith("Error: next_goals 顺序倒挂"), err);
        assertTrue(state.goals().plannedQueueSnapshot().isEmpty(), "rejected queue must not persist");

        // Correct topological order succeeds.
        JsonArray ordered = new JsonArray();
        ordered.add(nextGoalEntry("g_press", "做冲压机", "动力冲压机", "create:mechanical_press", 1));
        ordered.add(nextGoalEntry("g_plate", "压安山合金板", "安山合金板", "create:andesite_alloy", 4));
        badSave.add("next_goals", ordered);
        String ok = GoalGuidanceSkill.save(state, badSave);
        assertTrue(ok.startsWith("路线摘要已保存。"), ok);
        assertEquals(2, state.goals().plannedQueueSnapshot().size());
    }

    @Test
    void optionCQuickClaimNoteFlowsIntoPlanningOutcomeAndRulesStayClean() throws Exception {
        JsonObject saveArgs = new JsonObject();
        saveArgs.addProperty("action", "save");
        saveArgs.addProperty("goal_id", "g1");
        saveArgs.addProperty("route_summary", "制作动力冲压机并压出首批铁板。");
        saveArgs.addProperty("quick_claim_note", "任务书「原始人，起洞！！」里「连锁挖矿」可勾领经验等级。");

        JsonObject createArgs = new JsonObject();
        createArgs.addProperty("goal_id", "g1");
        createArgs.addProperty("title", "冲压压板起步");

        PlanningOutcome outcome = PlanningOutcome.from(List.of(
                new PlanningOutcome.Call("goal_guidance", saveArgs, "路线摘要已保存。"),
                new PlanningOutcome.Call("create_quest", createArgs,
                        ReceiptText.t("minesystem.receipt.quest.created") + "\n冲压压板起步 (id=q1)\ntracked_created=q1")
        ), id -> "动力冲压机");

        assertEquals("任务书「原始人，起洞！！」里「连锁挖矿」可勾领经验等级。", outcome.quickClaimNote());
        assertTrue(outcome.observation("").contains("顺手可领的勾选奖励提醒：任务书「原始人，起洞！！」里「连锁挖矿」可勾领经验等级。"),
                outcome.observation(""));
        assertTrue(outcome.receiptText().contains("顺手领奖提醒：任务书「原始人，起洞！！」里「连锁挖矿」可勾领经验等级。"),
                outcome.receiptText());

        String rules = PackPlanningController.PLANNING_RULES;
        assertFalse(rules.contains("玩家"), "planning rules must never say 玩家");
        assertTrue(rules.contains("阶段能力里程碑"), rules);
        assertTrue(rules.contains("可顺手勾选领奖的节点"), rules);
        assertTrue(rules.contains("quick_claim_note"), rules);
        assertTrue(rules.contains("先在 EMI 看"), rules);
        assertTrue(rules.contains("多方块"), rules);
        assertTrue(PackPlanningController.ANNOUNCE_INSTRUCTION.contains("顺手可领的勾选奖励提醒"));
    }

    private static JsonObject nextGoalEntry(String goalId, String summary, String title, String item, int amount) {
        JsonObject step = new JsonObject();
        step.addProperty("type", "collect");
        step.addProperty("target", item);
        step.addProperty("amount", amount);
        step.addProperty("consume", false);
        JsonArray steps = new JsonArray();
        steps.add(step);
        JsonObject entry = new JsonObject();
        entry.addProperty("goal_id", goalId);
        entry.addProperty("route_summary", summary);
        entry.addProperty("title", title);
        entry.add("steps", steps);
        return entry;
    }
}
