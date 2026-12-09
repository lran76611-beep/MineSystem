package com.minesystem.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.conditions.ConditionEngine;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/**
 * Rewards: what a spec turns into, what can be handed over, and what happens when it cannot.
 *
 * <p>The awkward fact this pins is that the mod is client-side and giving a player an item is
 * the server's job. The only honest route is the {@code /give} and {@code /xp} commands, which
 * need permission - so a reward is either granted or left waiting with a reason. Nothing here
 * fakes a grant, because items conjured into the client's copy of the inventory would vanish
 * at the next server sync.
 */
class RewardTest {

    private static final Gson GSON = new Gson();

    @Test
    void aSpecBecomesTheRightKindOfReward() {
        Reward item = QuestTools.parseReward("r1", "item minecraft:iron_ingot 16");
        assertNotNull(item);
        assertEquals(Reward.ITEM, item.type);
        assertEquals("minecraft:iron_ingot", item.target);
        assertEquals(16, item.amount);

        Reward xp = QuestTools.parseReward("r2", "xp 30");
        assertNotNull(xp);
        assertEquals(Reward.XP, xp.type);
        assertEquals(30, xp.amount);

        Reward note = QuestTools.parseReward("r3", "text 今天到此为止，明天再继续");
        assertNotNull(note);
        assertEquals(Reward.TEXT, note.type);
        assertTrue(note.note.contains("明天"));
    }

    @Test
    void aSpecWrittenLooselyStillBecomesSomethingUseful() {
        // Models write "give 16 iron_ingot" and mean the same thing. A malformed reward that
        // turns into a note is better than one that turns into nothing at all.
        Reward item = QuestTools.parseReward("r1", "give 16 minecraft:iron_ingot");
        assertNotNull(item);
        assertEquals(Reward.ITEM, item.type);
        assertEquals("minecraft:iron_ingot", item.target);
        assertEquals(16, item.amount);

        Reward unnamed = QuestTools.parseReward("r2", "一套铁装备");
        assertNotNull(unnamed);
        assertEquals(Reward.TEXT, unnamed.type);
        assertTrue(unnamed.note.contains("铁装备"));

        assertNull(QuestTools.parseReward("r3", "   "));
        assertNull(QuestTools.parseReward("r4", "item"));
    }

    @Test
    void anItemRewardNeedsPermissionAndARealItem() {
        Reward item = new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, "");
        // The item registry is a running game's; the rule is given the answer instead.
        java.util.function.Predicate<String> known = id -> id.startsWith("minecraft:");

        // Without permission there is nothing to do but wait - and say why.
        RewardGrant.Plan blocked = RewardGrant.plan(item, false, known);
        assertEquals(RewardGrant.Outcome.NO_PERMISSION, blocked.outcome());
        assertNull(blocked.command());

        // With it, the command is exactly what a player would type.
        RewardGrant.Plan ready = RewardGrant.plan(item, true, known);
        assertEquals(RewardGrant.Outcome.PENDING, ready.outcome());
        assertEquals("give @s minecraft:iron_ingot 4", ready.command());

        // An id that is not an item is a broken pack line, not a delivery to attempt.
        Reward broken = new Reward("r2", Reward.ITEM, "not_a_mod:not_an_item", 1, "");
        assertEquals(RewardGrant.Outcome.UNKNOWN_TARGET, RewardGrant.plan(broken, true, known).outcome());
        assertEquals(RewardGrant.Outcome.UNKNOWN_TARGET,
                RewardGrant.plan(new Reward("r3", Reward.ITEM, "", 1, ""), true, known).outcome());
    }

    @Test
    void xpAndTextRewardsAreSettledDifferently() {
        Reward xp = new Reward("r1", Reward.XP, "", 30, "");
        assertEquals("xp add @s 30", RewardGrant.plan(xp, true, id -> true).command());
        assertEquals(RewardGrant.Outcome.NO_PERMISSION, RewardGrant.plan(xp, false, id -> true).outcome());

        // A text reward asks nothing of anyone, so it is settled however the world is.
        Reward note = new Reward("r2", Reward.TEXT, "", 1, "读完就好");
        assertEquals(RewardGrant.Outcome.SETTLED, RewardGrant.plan(note, true, id -> true).outcome());
        assertEquals(RewardGrant.Outcome.SETTLED, RewardGrant.plan(note, false, id -> true).outcome());
        assertFalse(note.isClaimed(), "a text reward is not something that gets handed over");
    }

    @Test
    void anAlreadyGrantedRewardIsNotGrantedAgain() {
        Reward item = new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, "");
        item.claimedAt = System.currentTimeMillis();
        assertEquals(RewardGrant.Outcome.SETTLED, RewardGrant.plan(item, true, id -> true).outcome());
        assertNull(RewardGrant.plan(item, true, id -> true).command());
    }

    @Test
    void anUnknownRewardKindWaitsRatherThanDisappearing() {
        // A kind this build does not know about must not silently become nothing: the player
        // would never learn they were owed something.
        Reward odd = new Reward("r1", "loot_table", "minecraft:chests/simple_dungeon", 1, "");
        RewardGrant.Plan plan = RewardGrant.plan(odd, true, id -> true);
        assertEquals(RewardGrant.Outcome.PENDING, plan.outcome());
        assertNull(plan.command());
    }

    @Test
    void aQuestReportsWhatIsStillOwed() {
        Quest quest = new Quest("q1", "打一批木头", "", "ai", "");
        quest.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, ""));
        quest.rewards.add(new Reward("r2", Reward.TEXT, "", 1, "读一读"));
        quest.rewards.add(new Reward("r3", Reward.XP, "", 20, ""));

        List<Reward> pending = quest.pendingRewards();
        assertEquals(2, pending.size(), "text is not handed over, so it is not pending");
        assertEquals("r1", pending.get(0).id);

        quest.rewards.get(0).claimedAt = 1L;
        assertEquals(List.of("r3"), quest.pendingRewards().stream().map(r -> r.id).toList());
        assertEquals("r2", quest.rewardById("r2").id);
        assertNull(quest.rewardById("nope"));
    }

    @Test
    void rewardsSurviveAJsonRoundTrip() {
        Quest quest = new Quest("q1", "打一批木头", "", "ai", "老式奖励文字");
        quest.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, ""));
        quest.rewards.get(0).claimedAt = 1234L;
        quest.rewards.add(new Reward("r2", Reward.TEXT, "", 1, "读一读"));

        Quest restored = GSON.fromJson(GSON.toJson(quest), Quest.class);
        assertEquals(2, restored.rewards.size());
        assertEquals(1234L, restored.rewards.get(0).claimedAt,
                "a granted reward must stay granted across a reload");
        assertEquals("minecraft:iron_ingot", restored.rewards.get(0).target);
        assertEquals("读一读", restored.rewards.get(1).note);
        assertEquals("老式奖励文字", restored.reward, "the old free-text field still loads");
    }

    @Test
    void observationsAndServerSettlementRoundTripWithoutPayingLocally(@TempDir Path dir) {
        // Observations may reach their targets, but only a server snapshot settles them.
        // The cache preserves that verdict without inventing an inventory payment.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = new Quest("q1", "备好过夜的东西", "", "ai", "");
        quest.steps.add(new Step("s1", Step.COLLECT, "minecraft:oak_log", 8, "凑齐木头"));
        quest.steps.add(new Step("s2", Step.PLACE, "minecraft:torch", 1, "插一支火把"));
        quest.rewards.add(QuestTools.parseReward("r1", "item minecraft:bread 3"));
        quest.rewards.add(QuestTools.parseReward("r2", "xp 20"));
        store.put(quest);

        // A state: eight logs seen, then spent again. The step keeps what it reached.
        Step collect = quest.steps.get(0);
        store.setProgress(collect, ConditionEngine.merge(Step.COLLECT, collect.progress, 8, 0));
        store.setProgress(collect, ConditionEngine.merge(Step.COLLECT, collect.progress, 0, 0));
        assertEquals(8, collect.progress, "spending the logs must not undo the step");
        assertTrue(ConditionEngine.satisfied(collect.type, collect.amount, collect.progress));
        store.completeStep(quest, collect, null);
        assertEquals(Quest.ACTIVE, quest.status(), "one step of two");

        // A counter: only its own event moves it, and it moves by what the event is worth.
        Step place = quest.steps.get(1);
        assertEquals(0, ConditionEngine.merge(Step.PLACE, 0, 999, 0), "the world cannot credit a count");
        store.setProgress(place, ConditionEngine.merge(Step.PLACE, place.progress, 0, 1));
        assertTrue(ConditionEngine.satisfied(place.type, place.amount, place.progress));
        store.completeStep(quest, place, null);

        assertEquals(Quest.ACTIVE, quest.status(), "local requests cannot settle full progress");
        assertEquals(0L, quest.doneAt);
        quest.steps.forEach(step -> step.status = Step.DONE);
        quest.doneAt = 1234L;
        store.replaceFromServer(List.of(quest));
        assertEquals(Quest.DONE, quest.status());
        assertTrue(store.isServerSettled(quest));
        assertEquals(2, quest.pendingRewards().size(),
                "the item and xp rewards are owed; the text one was never something to hand over");

        // Reloaded from disk, the loop still knows where it stood.
        QuestStore reopened = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest stored = reopened.get("q1");
        assertEquals(Quest.DONE, stored.status());
        assertEquals(2, stored.pendingRewards().size(), "an unpaid reward is still owed after a reload");
        assertTrue(stored.doneAt > 0);
    }

    @Test
    void localRequestsWaitAndServerSettlementKeepsUnpaidRewards(@TempDir Path dir) {
        // A missing server cannot confirm a local request or fabricate a payment.
        // An explicit server verdict still keeps unpaid rewards visible afterward.
        QuestStore store = QuestStore.load(new File(dir.toFile(), "slot"));
        Quest quest = new Quest("q1", "打一批木头", "", "ai", "");
        quest.steps.add(new Step("s1", Step.CUSTOM, "打完", 1, ""));
        quest.rewards.add(new Reward("r1", Reward.ITEM, "minecraft:iron_ingot", 4, ""));
        store.put(quest);

        store.completeStep(quest, quest.steps.get(0), null);

        assertEquals(Quest.ACTIVE, quest.status());
        assertEquals(0L, quest.doneAt);
        quest.steps.get(0).status = Step.DONE;
        quest.doneAt = 1234L;
        store.replaceFromServer(List.of(quest));
        assertEquals(Quest.DONE, quest.status());
        assertEquals(RewardGrant.Outcome.NO_SERVER, store.grantRewards(quest).get("r1"));
        assertFalse(quest.rewards.get(0).isClaimed(), "nothing was handed over");
        assertEquals(1, quest.pendingRewards().size(), "and the debt is still visible");
    }
}