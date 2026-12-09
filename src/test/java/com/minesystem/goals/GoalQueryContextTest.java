package com.minesystem.goals;

import com.minesystem.agent.PromptBuilder;
import com.minesystem.tasks.Reward;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoalQueryContextTest {
    private static BaseGoal goal(int index) {
        BaseGoal goal = new BaseGoal();
        goal.id = "goal_" + index;
        goal.title = "目标 " + index;
        goal.desc = "特别长的详情".repeat(40);
        goal.taskHints = "只在按需查询时显示的任务建议";
        return goal;
    }

    private static GoalSet largeSet() {
        GoalSet set = new GoalSet();
        set.id = "test";
        set.title = "测试目标";
        for (int i = 0; i < 100; i++) set.nodes.add(goal(i));
        BaseGoal locked = goal(100);
        locked.requires.add("goal_0");
        locked.desc = "未解锁的保密条件";
        set.nodes.add(locked);
        return set;
    }

    @Test void situationIsBoundedAndPointsToOnDemandDetails() {
        GoalSet set = largeSet();
        String situation = PromptBuilder.situation(set, new GoalProgress("test"), List.of(), null);
        assertTrue(situation.contains("已解锁、可据以发布任务的节点：100 个"), situation);
        assertTrue(situation.contains("goal_0"));
        assertTrue(situation.contains("goal_7"));
        assertFalse(situation.contains("goal_8："));
        assertFalse(situation.contains("goal_100"));
        assertFalse(situation.contains("特别长的详情"));
        assertFalse(situation.contains("只在按需查询时显示的任务建议"));
        assertTrue(situation.contains("query_goals(goal_id)"));
        assertTrue(situation.length() < 1100, "100 goals should not make a huge situation: " + situation.length());
    }

    @Test void queryListsOnlyUnlockedGoalsWithSearchAndSafePagination() {
        GoalSet set = largeSet();
        GoalProgress progress = new GoalProgress("test");
        String first = GoalTools.Query.page(set, progress, new JsonObject());
        assertTrue(first.contains("100 match"));
        assertTrue(first.contains("goal_7:"));
        assertFalse(first.contains("goal_8:"));
        assertFalse(first.contains("goal_100"));
        assertFalse(first.contains("特别长的详情"));
        assertTrue(first.contains("next page offset=8"));

        JsonObject args = new JsonObject();
        args.addProperty("search", "目标 9");
        args.addProperty("offset", 1);
        args.addProperty("limit", 2);
        String second = GoalTools.Query.page(set, progress, args);
        assertTrue(second.contains("11 match"), second);
        assertFalse(second.contains("goal_9:"));
        assertTrue(second.contains("goal_90:"));
        assertTrue(second.contains("goal_91:"));
        assertFalse(second.contains("goal_92:"));
        assertTrue(second.contains("next page offset=3"));

        args.addProperty("search", "");
        args.addProperty("offset", Integer.MAX_VALUE);
        assertTrue(GoalTools.Query.page(set, progress, args).contains("past the end"));
        args.addProperty("offset", -1);
        assertTrue(GoalTools.Query.page(set, progress, args).startsWith("Error:"));
        args.addProperty("offset", 0);
        args.addProperty("limit", 999);
        String capped = GoalTools.Query.page(set, progress, args);
        assertTrue(capped.contains("goal_19:"));
        assertFalse(capped.contains("goal_20:"));
        assertTrue(capped.contains("next page offset=20"));
    }

    @Test void singleGoalReturnsEveryConditionAndBlocksLockedDetails() {
        GoalSet set = largeSet();
        GoalProgress progress = new GoalProgress("test");
        BaseGoal open = set.node("goal_0");
        open.completions.add(condition("collect", "minecraft:stone", 8));
        open.completions.add(condition("craft", "minecraft:torch", 4));
        open.rewards.add(new Reward("reward", Reward.TEXT, "", 1, "一份奖励"));
        String detail = GoalTools.Query.detail(null, set, progress, "goal_0");
        assertTrue(detail.contains("collect minecraft:stone x8"), detail);
        assertTrue(detail.contains("craft minecraft:torch x4"), detail);
        assertTrue(detail.contains("Task hints"), detail);
        assertTrue(detail.contains("Rewards:"), detail);
        String locked = GoalTools.Query.detail(null, set, progress, "goal_100");
        assertTrue(locked.contains("not unlocked yet"), locked);
        assertFalse(locked.contains("未解锁的保密条件"));
        assertFalse(locked.contains("Conditions"));
        progress.complete("goal_0");
        assertTrue(GoalTools.Query.detail(null, set, progress, "goal_100").contains("(unlocked)"));
        assertTrue(GoalTools.Query.detail(null, set, progress, "goal_0").contains("(completed)"));
    }

    @Test void filtersConditionTypeAndStateTogether() {
        GoalSet set = largeSet();
        GoalProgress progress = new GoalProgress("test");
        set.node("goal_100").completions.add(condition("craft", "minecraft:torch", 4));
        JsonObject args = new JsonObject();
        args.addProperty("state", "locked");
        args.addProperty("completion_type", "craft");
        String locked = GoalTools.Query.page(set, progress, args);
        assertTrue(locked.contains("1 match"), locked);
        assertTrue(locked.contains("goal_100:"));
        args.addProperty("completion_type", "kill");
        assertTrue(GoalTools.Query.page(set, progress, args).contains("0 match"));
        progress.complete("goal_0");
        args.addProperty("completion_type", "");
        args.addProperty("state", "completed");
        assertTrue(GoalTools.Query.page(set, progress, args).contains("goal_0:"));
        args.addProperty("state", "invalid");
        assertTrue(GoalTools.Query.page(set, progress, args).startsWith("Error:"));
    }

    @Test void ftbOriginalTypesUseAuthoritativeUnlockState() {
        GoalSet set = new GoalSet();
        BaseGoal ftb = goal(1);
        ftb.ftbQuestId = "A1";
        ftb.originalConditionTypes.add("ftbquests:checkmark");
        set.nodes.add(ftb);
        GoalProgress progress = new GoalProgress();
        JsonObject args = new JsonObject();
        args.addProperty("completion_type", "checkmark");
        args.addProperty("state", "locked");
        assertTrue(GoalTools.Query.page(set, progress, args).contains("0 match"));
        progress.ftbUnlocked.put(ftb.id, false);
        assertTrue(GoalTools.Query.page(set, progress, args).contains("1 match"));
        progress.ftbUnlocked.put(ftb.id, true);
        args.addProperty("state", "unlocked");
        assertTrue(GoalTools.Query.page(set, progress, args).contains("1 match"));
        args.addProperty("completion_type", "ftbquests:checkmark");
        assertTrue(GoalTools.Query.page(set, progress, args).contains("1 match"));
        assertTrue(GoalProgress.fromJson(progress.toJson()).ftbUnlocked.isEmpty());
    }

    @Test void goalDetailsExposeOriginalFtbIdsInStructuredBindings() {
        GoalSet set = new GoalSet();
        set.id = "ftb";
        BaseGoal goal = goal(900);
        goal.ftbQuestId = "00000000000000a1";
        BaseGoal.Completion checkmark = condition(com.minesystem.tasks.Step.FTB_TASK, "000B2", 1);
        checkmark.originalType = "checkmark";
        goal.completions.add(checkmark);
        set.nodes.add(goal);
        GoalProgress progress = new GoalProgress("ftb");
        progress.ftbUnlocked.put(goal.id, true);

        String detail = GoalTools.Query.detail(null, set, progress, goal.id);
        assertTrue(detail.contains("000B2"), detail);
        assertTrue(detail.contains("\"type\":\"ftb_task\""), detail);
        assertTrue(detail.contains("\"type\":\"ftb_quest\",\"target\":\"00000000000000a1\""), detail);
        assertTrue(detail.contains("\"amount\":1,\"consume\":false"), detail);
    }

    @Test void detailOfSixItemTasksListsAllAndSaysAllAreRequired() {
        GoalSet set = largeSet();
        BaseGoal open = set.node("goal_0");
        String[] ores = {"gtceu:raw_pyrite", "gtceu:raw_chalcopyrite", "gtceu:raw_cassiterite",
                "minecraft:raw_iron", "gtceu:raw_malachite", "gtceu:raw_magnetite"};
        for (String ore : ores) open.completions.add(condition("collect", ore, 16));
        String detail = GoalTools.Query.detail(null, set, new GoalProgress("test"), "goal_0");
        for (String ore : ores) assertTrue(detail.contains(ore + " x16"), detail);
        assertTrue(detail.contains("all 6 conditions above are required"), detail);
        assertTrue(detail.contains("not that fewer kinds are enough"), detail);

        BaseGoal single = set.node("goal_1");
        single.completions.add(condition("collect", "minecraft:stone", 8));
        assertFalse(GoalTools.Query.detail(null, set, new GoalProgress("test"), "goal_1")
                .contains("conditions above are required"));
    }

    @Test void itemFilterMatchesRequirementsOrRewardsIncludingTagsButNotUnrelatedText() {
        GoalSet set = new GoalSet();
        BaseGoal requirement = goal(201);
        requirement.requirementItems.add("minecraft:oak_log");
        BaseGoal reward = goal(202);
        reward.rewardItems.add("minecraft:bread");
        reward.rewards.add(new Reward("bread", Reward.ITEM, "minecraft:bread", 1, ""));
        BaseGoal tag = goal(203);
        tag.requirementItems.add("#forge:ores/copper");
        BaseGoal unrelated = goal(204);
        unrelated.completions.add(condition("kill", "minecraft:oak_log", 1));
        set.nodes.addAll(List.of(requirement, reward, tag, unrelated));

        JsonObject args = new JsonObject();
        args.addProperty("item", "MINECRAFT:OAK_LOG");
        String requirementMatch = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(requirementMatch.contains("1 match"), requirementMatch);
        assertTrue(requirementMatch.contains("goal_201:"), requirementMatch);
        assertFalse(requirementMatch.contains("goal_204:"), "non-item targets cannot create item hits");

        args.addProperty("item", "Oak Log");
        String readableMatch = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(readableMatch.contains("goal_201:"), readableMatch);

        args.addProperty("item", "minecraft:bread");
        String rewardMatch = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(rewardMatch.contains("1 match"), rewardMatch);
        assertTrue(rewardMatch.contains("goal_202:"), rewardMatch);

        args.addProperty("item", "#FORGE:ORES/COPPER");
        String tagMatch = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(tagMatch.contains("1 match"), tagMatch);
        assertTrue(tagMatch.contains("goal_203:"), tagMatch);
    }

    @Test void informationFilterSearchesRetainedFieldsBeyondTitleAndDescription() {
        GoalSet set = new GoalSet();
        GoalSet.Chapter chapter = new GoalSet.Chapter("deep_chapter", "Deep Chapter", 0);
        chapter.desc = "Buried constellation passage";
        set.chapters.add(chapter);
        BaseGoal goal = goal(301);
        goal.desc = "ordinary description";
        goal.chapter = chapter.id;
        goal.completions.add(condition("kill", "minecraft:warden", 1));
        goal.completions.get(0).originalType = "ftbquests:warden_trial";
        goal.taskHints = "visit sunken observatory";
        goal.requires.add("dependency_needle");
        goal.rewards.add(new Reward("note", Reward.TEXT, "", 1, "ancient compass reward note"));
        goal.rewards.add(new Reward("relic", Reward.ITEM, "minecraft:relic", 1, ""));
        set.nodes.add(goal);
        GoalProgress progress = new GoalProgress("test");

        for (String needle : List.of("buried constellation", "warden_trial", "minecraft:warden",
                "sunken observatory", "dependency_needle", "ancient compass", "minecraft:relic", "item")) {
            JsonObject args = new JsonObject();
            args.addProperty("information", needle.toUpperCase(java.util.Locale.ROOT));
            args.addProperty("state", "all");
            String result = GoalTools.Query.page(set, progress, args);
            assertTrue(result.contains("1 match"), needle + ": " + result);
            assertTrue(result.contains("goal_301:"), needle + ": " + result);
        }
    }

    @Test void itemInformationAndExistingFiltersCombineWithPagingAndRejectBadTypes() {
        GoalSet set = new GoalSet();
        set.chapters.add(new GoalSet.Chapter("woodlands", "Woodlands", 0));
        for (int i = 0; i < 3; i++) {
            BaseGoal candidate = goal(401 + i);
            candidate.desc = "short";
            candidate.chapter = "woodlands";
            candidate.requirementItems.add("minecraft:iron_ore");
            candidate.originalConditionTypes.add("ftbquests:item");
            candidate.completions.add(condition("collect", "minecraft:iron_ore", 1));
            candidate.information = i < 2 ? "shared excavation note" : "different note";
            set.nodes.add(candidate);
        }
        JsonObject args = new JsonObject();
        args.addProperty("item", "IRON_ORE");
        args.addProperty("information", "EXCAVATION");
        args.addProperty("search", "shared");
        args.addProperty("chapter", "wood");
        args.addProperty("completion_type", "item");
        args.addProperty("state", "all");
        args.addProperty("limit", 1);
        String first = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(first.contains("2 match"), first);
        assertTrue(first.contains("goal_401:"), first);
        assertTrue(first.contains("next page offset=1"), first);
        assertTrue(new GoalTools.Query().parametersSchema().getAsJsonObject("properties").has("completion_type"));

        args.addProperty("offset", 1);
        String second = GoalTools.Query.page(set, new GoalProgress("test"), args);
        assertTrue(second.contains("goal_402:"), second);
        assertFalse(second.contains("goal_403:"));

        args.add("item", new com.google.gson.JsonArray());
        assertTrue(GoalTools.Query.page(set, new GoalProgress("test"), args).startsWith("Error:"));
        args.addProperty("item", "ore");
        args.addProperty("information", 7);
        assertTrue(GoalTools.Query.page(set, new GoalProgress("test"), args).startsWith("Error:"));
        args.addProperty("information", "note");
        args.addProperty("completion_type", true);
        assertTrue(GoalTools.Query.page(set, new GoalProgress("test"), args).startsWith("Error:"));
    }

    @Test void legacyGoalJsonGetsSafeDefaultsForNewMetadata() {
        BaseGoal legacy = new com.google.gson.Gson().fromJson("{\"id\":\"legacy\"}", BaseGoal.class);
        assertEquals("", legacy.information);
        assertNotNull(legacy.requirementItems);
        assertTrue(legacy.requirementItems.isEmpty());
        assertNotNull(legacy.rewardItems);
        assertTrue(legacy.rewardItems.isEmpty());
    }

    private static BaseGoal.Completion condition(String kind, String target, int count) {
        BaseGoal.Completion completion = new BaseGoal.Completion();
        completion.type = kind;
        completion.target = target;
        completion.amount = count;
        return completion;
    }
}
