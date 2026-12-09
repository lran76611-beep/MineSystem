package com.minesystem.shop;

import com.minesystem.tasks.Reward;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * The shop's decisions as pure functions: what a purchase may do, how a limit counts, and what a
 * points reward on an agent-written quest is worth.
 *
 * <p>Split from the server code for the same reason {@code QuestAuthority.rewardRefusal} is: these
 * are the rules that decide whether points or items appear out of nothing, and a rule that can only
 * be exercised in a running game is a rule nobody exercises.
 */
public final class ShopRules {

    private ShopRules() {
    }

    /** One purchase of an entry: when, on which game day, and how many. */
    public record Purchase(long at, long gameDay, int quantity) {
    }

    /** Refusal keys; the client words them in the player's language. */
    public static final String MISSING = "minesystem.shop.result.missing";
    public static final String LOCKED = "minesystem.shop.result.locked";
    public static final String QUANTITY = "minesystem.shop.result.quantity";
    public static final String LIMIT = "minesystem.shop.result.limit";
    public static final String BALANCE = "minesystem.shop.result.balance";

    public static int boughtInWindow(List<Purchase> purchases, String per, long now, long gameDay, ZoneId zone) {
        if (purchases == null) return 0;
        String period = per == null ? "forever" : per;
        LocalDate today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone);
        long total = 0;
        for (Purchase purchase : purchases) {
            boolean counts = switch (period) {
                case "day" -> purchase.gameDay() == gameDay;
                case "realday" -> LocalDate.ofInstant(Instant.ofEpochMilli(purchase.at()), zone).equals(today);
                default -> true;
            };
            if (counts) total = Math.min(Integer.MAX_VALUE, total + Math.max(0, purchase.quantity()));
        }
        return (int) total;
    }

    /** The total price, or -1 when it would overflow. */
    public static long total(ShopCatalog.Entry entry, int quantity) {
        if (entry == null || quantity < 1) return -1;
        long total = (long) entry.price * quantity;
        return total < 0 ? -1 : total;
    }

    /**
     * Why a purchase may not go ahead, as a refusal key, or null when it may.
     *
     * @param bought   already bought in the entry's current limit window
     */
    public static String refusal(ShopCatalog.Entry entry, boolean locked, int bought, int quantity, long balance) {
        if (entry == null || entry.hidden) return MISSING;
        if (locked) return LOCKED;
        if (quantity < 1 || quantity > ShopCatalog.MAX_QUANTITY) return QUANTITY;
        if (entry.limit != null && (long) bought + quantity > entry.limit.count) return LIMIT;
        long total = total(entry, quantity);
        if (total < 0 || total > balance) return BALANCE;
        return null;
    }

    /** The most of an entry the player may still buy now, or -1 when there is no limit. */
    public static int remaining(ShopCatalog.Entry entry, int bought) {
        if (entry == null || entry.limit == null) return -1;
        return Math.max(0, entry.limit.count - bought);
    }

    /**
     * Settles the points rewards of a quest the agent wrote, against the server's own tier table.
     *
     * <p>The client says only which tier; the number is the server's. A reward the server already
     * resolved for this quest keeps its amount, so an author changing a tier later does not alter a
     * quest already handed out, and a client re-sending the quest cannot raise it. An unknown tier
     * is dropped rather than guessed at. When the pack does not let the agent hand out items, item,
     * xp and command rewards the server had not already accepted are dropped too.
     *
     * @param previous the rewards the server stored for this quest before, or an empty list
     * @return problems worth reporting back, possibly empty
     */
    public static List<String> settleAgentRewards(List<Reward> incoming, List<Reward> previous,
                                                  ShopCatalog.Tiers tiers) {
        List<String> problems = new ArrayList<>();
        if (incoming == null) return problems;
        List<Reward> kept = new ArrayList<>();
        for (Reward reward : incoming) {
            if (reward == null) continue;
            Reward before = find(previous, reward.id);
            if (Reward.POINTS.equals(reward.type)) {
                if (before != null && Reward.POINTS.equals(before.type)) {
                    reward.amount = before.amount;
                    reward.target = before.target;
                    reward.note = before.note;
                    kept.add(reward);
                    continue;
                }
                ShopCatalog.Tier tier = tiers == null ? null : tiers.find(reward.target);
                if (tier == null) {
                    problems.add("unknown tier: " + reward.target);
                    continue;
                }
                reward.target = tier.id;
                reward.amount = tier.points;
                reward.note = tier.label == null ? "" : tier.label;
                kept.add(reward);
                continue;
            }
            boolean grantsSomething = Reward.ITEM.equals(reward.type) || Reward.XP.equals(reward.type)
                    || Reward.XP_LEVELS.equals(reward.type) || Reward.COMMAND.equals(reward.type);
            boolean allowed = tiers != null && tiers.ai != null && tiers.ai.allowItemRewards;
            if (grantsSomething && !allowed && !sameGrant(before, reward)) {
                problems.add("item rewards are priced by the shop: " + reward.type);
                continue;
            }
            kept.add(reward);
        }
        incoming.clear();
        incoming.addAll(kept);
        return problems;
    }

    private static Reward find(List<Reward> rewards, String id) {
        if (rewards == null || id == null) return null;
        for (Reward reward : rewards) if (reward != null && id.equals(reward.id)) return reward;
        return null;
    }

    private static boolean sameGrant(Reward a, Reward b) {
        return a != null && b != null && a.type.equals(b.type) && a.amount == b.amount
                && String.valueOf(a.target).equals(String.valueOf(b.target));
    }

    /** Applies a balance change without wrapping and never allows a negative balance. */
    public static long balanceAfter(long balance, long delta) {
        long sum;
        if (delta > 0 && balance > Long.MAX_VALUE - delta) sum = Long.MAX_VALUE;
        else if (delta < 0 && balance < Long.MIN_VALUE - delta) sum = Long.MIN_VALUE;
        else sum = balance + delta;
        return Math.max(0, sum);
    }
}
