package com.minesystem.shop;

import com.minesystem.tasks.Reward;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShopRulesTest {
    private static final ZoneId UTC = ZoneOffset.UTC;

    private static ShopCatalog.Entry entry(int price, Integer limit, String per) {
        ShopCatalog.Entry entry = new ShopCatalog.Entry();
        entry.id = "e";
        entry.price = price;
        if (limit != null) {
            entry.limit = new ShopCatalog.Limit();
            entry.limit.count = limit;
            entry.limit.per = per;
        }
        return entry;
    }

    private static long at(int day, int hour) {
        return LocalDateTime.of(2026, 11, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    @Test void limitWindowsCountWhatTheyShould() {
        List<ShopRules.Purchase> bought = List.of(
                new ShopRules.Purchase(at(1, 23), 4, 1),
                new ShopRules.Purchase(at(2, 1), 5, 2),
                new ShopRules.Purchase(at(2, 9), 5, 1));
        long now = at(2, 12);
        assertEquals(4, ShopRules.boughtInWindow(bought, "forever", now, 6, UTC));
        assertEquals(3, ShopRules.boughtInWindow(bought, "day", now, 5, UTC), "game day 5 only");
        assertEquals(0, ShopRules.boughtInWindow(bought, "day", now, 6, UTC), "a new game day starts over");
        assertEquals(3, ShopRules.boughtInWindow(bought, "realday", now, 6, UTC), "the calendar day of the server");
        assertEquals(0, ShopRules.boughtInWindow(null, "forever", now, 6, UTC));
    }

    @Test void refusalsInTheOrderAPlayerWouldNeedThem() {
        assertEquals(ShopRules.MISSING, ShopRules.refusal(null, false, 0, 1, 100));
        ShopCatalog.Entry hidden = entry(5, null, null);
        hidden.hidden = true;
        assertEquals(ShopRules.MISSING, ShopRules.refusal(hidden, false, 0, 1, 100));
        assertEquals(ShopRules.LOCKED, ShopRules.refusal(entry(5, null, null), true, 0, 1, 100));
        assertEquals(ShopRules.QUANTITY, ShopRules.refusal(entry(5, null, null), false, 0, 0, 100));
        assertEquals(ShopRules.QUANTITY, ShopRules.refusal(entry(5, null, null), false, 0, 65, 1000));
        assertEquals(ShopRules.LIMIT, ShopRules.refusal(entry(5, 2, "forever"), false, 1, 2, 100));
        assertEquals(ShopRules.BALANCE, ShopRules.refusal(entry(30, null, null), false, 0, 2, 59));
        assertNull(ShopRules.refusal(entry(30, null, null), false, 0, 2, 60));
        assertEquals(ShopRules.BALANCE, ShopRules.refusal(entry(Integer.MAX_VALUE, null, null), false, 0, 64, 100_000_000_000L),
                "a huge total is computed in long and never wraps into an affordable one");
        assertEquals(1, ShopRules.remaining(entry(5, 3, "day"), 2));
        assertEquals(-1, ShopRules.remaining(entry(5, null, null), 2));
    }

    private static ShopCatalog.Tiers tiers(boolean allowItems) {
        ShopCatalog.Tiers tiers = ShopCatalog.defaultTiers();
        tiers.ai.allowItemRewards = allowItems;
        return tiers;
    }

    @Test void theServerPricesAPointsRewardFromItsOwnTable() {
        List<Reward> rewards = new ArrayList<>(List.of(new Reward("p1", Reward.POINTS, "MEDIUM", 999_999, "fake")));
        List<String> problems = ShopRules.settleAgentRewards(rewards, List.of(), tiers(false));
        assertTrue(problems.isEmpty());
        assertEquals(60, rewards.get(0).amount, "the client's number is ignored");
        assertEquals("medium", rewards.get(0).target);
        assertEquals("中任务", rewards.get(0).note);
    }

    @Test void anIssuedQuestKeepsItsAmountWhenTheTableChangesOrTheClientResends() {
        List<Reward> previous = List.of(new Reward("p1", Reward.POINTS, "medium", 60, "中任务"));
        ShopCatalog.Tiers changed = tiers(false);
        changed.find("medium").points = 500;
        List<Reward> resent = new ArrayList<>(List.of(new Reward("p1", Reward.POINTS, "milestone", 1, "")));
        ShopRules.settleAgentRewards(resent, previous, changed);
        assertEquals(60, resent.get(0).amount);
        assertEquals("medium", resent.get(0).target);
    }

    @Test void unknownTiersAndUnpricedItemsAreDropped() {
        List<Reward> rewards = new ArrayList<>(List.of(
                new Reward("p1", Reward.POINTS, "huge", 1, ""),
                new Reward("r1", Reward.ITEM, "minecraft:diamond", 64, ""),
                new Reward("r2", Reward.TEXT, "", 1, "干得好")));
        List<String> problems = ShopRules.settleAgentRewards(rewards, List.of(), tiers(false));
        assertEquals(List.of("r2"), rewards.stream().map(r -> r.id).toList());
        assertEquals(2, problems.size());

        List<Reward> allowed = new ArrayList<>(List.of(new Reward("r1", Reward.ITEM, "minecraft:diamond", 1, "")));
        ShopRules.settleAgentRewards(allowed, List.of(), tiers(true));
        assertEquals(1, allowed.size(), "a pack that allows item rewards keeps them");

        List<Reward> older = new ArrayList<>(List.of(new Reward("r1", Reward.ITEM, "minecraft:bread", 3, "")));
        ShopRules.settleAgentRewards(older, List.of(new Reward("r1", Reward.ITEM, "minecraft:bread", 3, "")), tiers(false));
        assertEquals(1, older.size(), "a reward the server already accepted survives an edit of its quest");
    }

    @Test void balanceChangesSaturateAndNeverUnderflow() {
        assertEquals(Long.MAX_VALUE, ShopRules.balanceAfter(Long.MAX_VALUE, 1));
        assertEquals(0L, ShopRules.balanceAfter(5L, -Long.MAX_VALUE));
        assertEquals(35L, ShopRules.balanceAfter(20L, 15L));
    }
}
