package com.minesystem.goals;

import com.minesystem.compat.ftb.FtbRewardAccess;
import com.minesystem.tasks.Reward;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GoalPresentationTest {
    @Test void unfinishedGoalsAreExplicitAndNeverMarkedUnclaimed() {
        assertEquals("Not done", GoalPresentation.label(false, false));
        assertEquals("node available", GoalPresentation.nodeClass(false, false, true));
        assertFalse(GoalPresentation.unclaimed(goal(false), new GoalProgress("set"), reward -> FtbRewardAccess.Status.READY));
    }

    @Test void completedLocalRewardAwaitsClaimBeforeGreenState() {
        BaseGoal goal = goal(false);
        goal.rewards.add(new Reward("item", Reward.ITEM, "minecraft:stone", 1, ""));
        GoalProgress progress = new GoalProgress("set");
        progress.complete(goal.id);
        assertTrue(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        assertEquals("node unclaimed", GoalPresentation.nodeClass(true, true, false));
        assertEquals("Done, reward not collected", GoalPresentation.label(true, true));
        progress.markRewardClaimed(goal.id, "item");
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        assertEquals("node done", GoalPresentation.nodeClass(true, false, false));
    }

    @Test void importedReadyRewardIsYellowUntilFtbClaimsIt() {
        BaseGoal goal = goal(true);
        goal.rewards.add(new Reward("reward", Reward.ITEM, "minecraft:diamond", 1, ""));
        GoalProgress progress = new GoalProgress("set");
        progress.complete(goal.id);
        assertTrue(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.READY));
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.CLAIMED));
        assertEquals("Not done", GoalPresentation.rewardLabel(true, FtbRewardAccess.Status.READY, false, false, false));
        assertEquals("Not collected (collect it in the FTB quest book)",
                GoalPresentation.rewardLabel(true, FtbRewardAccess.Status.READY, true, false, false));
    }

    @Test void textOnlyLocalRewardIsSettledWithCompletion() {
        BaseGoal goal = goal(false);
        goal.rewards.add(new Reward("note", Reward.TEXT, "", 1, "说明"));
        GoalProgress progress = new GoalProgress("set");
        progress.complete(goal.id);
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        assertEquals("Done", GoalPresentation.rewardLabel(false, FtbRewardAccess.Status.UNMAPPED, true, false, true));
    }
    @Test void partialFtbClaimsRemainYellowAndUnknownDoesNotInventAClaim() {
        BaseGoal goal = goal(true);
        goal.rewards.add(new Reward("first", Reward.TEXT, "", 1, "FTB reward"));
        goal.rewards.add(new Reward("second", Reward.TEXT, "", 1, "FTB reward"));
        GoalProgress progress = new GoalProgress("set");
        progress.complete(goal.id);
        assertTrue(GoalPresentation.unclaimed(goal, progress, reward -> reward.id.equals("first")
                ? FtbRewardAccess.Status.CLAIMED : FtbRewardAccess.Status.READY));
        assertTrue(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.BLOCKED));
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNMAPPED));
        progress.completed.clear();
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.READY));
    }

    @Test void rewardlessCompletionNeedsNoClaimAndUnfinishedRewardLabelsAreDirect() {
        BaseGoal goal = goal(true);
        GoalProgress progress = new GoalProgress("set");
        progress.complete(goal.id);
        assertFalse(GoalPresentation.unclaimed(goal, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        for (var status : FtbRewardAccess.Status.values())
            assertEquals("Not done", GoalPresentation.rewardLabel(true, status, false, false, false));
        assertEquals("Collected", GoalPresentation.rewardLabel(true, FtbRewardAccess.Status.CLAIMED, true, false, false));
    }


    @Test void tabsFollowCompletionAndAuthoritativeRewardState() {
        BaseGoal local = goal(false);
        local.rewards.add(new Reward("item", Reward.ITEM, "minecraft:stone", 1, ""));
        GoalProgress progress = new GoalProgress("set");
        assertEquals(GoalPresentation.Tab.INCOMPLETE, GoalPresentation.tabFor(local, progress, null));
        progress.complete(local.id);
        assertEquals(GoalPresentation.Tab.UNCLAIMED, GoalPresentation.tabFor(local, progress, null));
        progress.markRewardClaimed(local.id, "item");
        assertEquals(GoalPresentation.Tab.COMPLETED, GoalPresentation.tabFor(local, progress, null));
        BaseGoal imported = goal(true);
        imported.rewards.add(new Reward("external", Reward.TEXT, "", 1, "FTB"));
        assertEquals(GoalPresentation.Tab.UNCLAIMED, GoalPresentation.tabFor(imported, progress,
                reward -> FtbRewardAccess.Status.READY));
        assertEquals(GoalPresentation.Tab.COMPLETED, GoalPresentation.tabFor(imported, progress,
                reward -> FtbRewardAccess.Status.UNKNOWN));
        assertTrue(GoalPresentation.syncing(imported, progress, reward -> FtbRewardAccess.Status.UNKNOWN));
        assertEquals("Syncing reward state", GoalPresentation.label(true, false, true));
    }

    private static BaseGoal goal(boolean imported) {
        BaseGoal goal = new BaseGoal();
        goal.id = "goal";
        goal.ftbQuestId = imported ? "1" : "";
        return goal;
    }
    @Test
    void playerHintsHideChineseAndEnglishBindingsAcrossLanguageSwitchesWithoutMutation() {
        String ids = "568A61DF7C797555,4DFE829D12E7CDF6";
        String binding = "{\"type\":\"ftb_quest\",\"target\":\"058A83E9EB8D10C7\",\"amount\":1,\"consume\":false}";
        String zh = "FTB checkmark 由服务端按原始任务 ID 读取；对应操作应使用 ftb_task，并仅使用以下精确原始 ID："
                + ids + " ftb_quest_binding=" + binding + "。可选 whole-quest 服务端绑定；完成状态与奖励领取独立。";
        String english = "FTB checkmarks are read by the server by original task ID; use ftb_task for a matching action with one of these exact raw targets: "
                + ids + " ftb_quest_binding=" + binding
                + ". Optional whole-quest server binding; completion is independent of rewards.";
        assertEquals("", GoalPresentation.playerHint(zh));
        assertEquals("", GoalPresentation.playerHint(english));

        String readableEnglish = "The pack also requires (FTB server verifies actual completion; reward claim is separate): gather wood";
        String modelHint = english + " " + readableEnglish;
        assertEquals(readableEnglish, GoalPresentation.playerHint(modelHint));
        GoalPresentation.playerHint(modelHint);
        assertEquals(english + " " + readableEnglish, modelHint, "filtering must not mutate model-facing storage");
        String readableChinese = "整合包还要求（由 FTB 服务端核验实际完成状态；奖励领取状态独立）：收集木头";
        assertEquals(readableChinese, GoalPresentation.playerHint(zh + " " + readableChinese));
        assertEquals("Bring a friend.", GoalPresentation.playerHint("Bring a friend."));
        assertEquals("", GoalPresentation.playerHint(null));
    }


    @Test
    void cachedBindingHintsAreFilteredUnderEitherLoadedLanguage() throws Exception {
        var previous = net.minecraft.locale.Language.getInstance();
        String ids = "568A61DF7C797555";
        String binding = "{\"type\":\"ftb_quest\",\"target\":\"058A83E9EB8D10C7\",\"amount\":1,\"consume\":false}";
        String checkmarkKey = "minesystem.ftb.import.checkmarkTasks";
        String questKey = "minesystem.ftb.import.wholeQuestBinding";
        try {
            net.minecraft.locale.Language.inject(loadHintLanguage("zh_cn"));
            String chinese = com.minesystem.knowledge.ReceiptText.t(checkmarkKey, ids) + " "
                    + com.minesystem.knowledge.ReceiptText.t(questKey, binding) + " 可读说明";
            assertTrue(chinese.contains("原始任务 ID"), chinese);
            assertEquals("可读说明", GoalPresentation.playerHint(chinese));

            net.minecraft.locale.Language.inject(loadHintLanguage("en_us"));
            String english = com.minesystem.knowledge.ReceiptText.t(checkmarkKey, ids) + " "
                    + com.minesystem.knowledge.ReceiptText.t(questKey, binding) + " Readable hint";
            assertTrue(english.contains("original task ID"), english);
            assertEquals("Readable hint", GoalPresentation.playerHint(english));

            assertEquals("可读说明", GoalPresentation.playerHint(chinese),
                    "a cached Chinese hint is filtered while English is currently loaded");
            net.minecraft.locale.Language.inject(loadHintLanguage("zh_cn"));
            assertEquals("Readable hint", GoalPresentation.playerHint(english),
                    "a cached English hint is filtered while Chinese is currently loaded");
            assertTrue(chinese.contains("ftb_quest_binding="), "stored model hint remains unchanged");
            assertTrue(english.contains("ftb_quest_binding="), "stored model hint remains unchanged");
        } finally {
            net.minecraft.locale.Language.inject(previous);
        }
    }

    private static net.minecraft.locale.Language loadHintLanguage(String locale) throws Exception {
        var translations = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/assets/minesystem/lang/" + locale + ".json"),
                java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        return new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                    net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(
                        text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        };
    }

}
