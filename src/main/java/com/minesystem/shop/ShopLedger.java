package com.minesystem.shop;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Every player's shop points, what they bought and a short history, kept in the world save.
 *
 * <p>Its own file beside the quest ledger rather than more fields on it: points are spent as well
 * as earned, and keeping the balance separate keeps the quest ledger's "paid once" bookkeeping
 * exactly as it was. Like the quest ledger it is per player - two players on a server do not share
 * a purse.
 */
public class ShopLedger extends SavedData {

    public static final String DATA_NAME = "minesystem_shop";
    /** How many history lines a player keeps. */
    public static final int LOG_SIZE = 50;
    /** How many purchase records an entry keeps; older ones cannot matter to any limit window. */
    static final int PURCHASES_KEPT = 256;

    /** One history line: when, how much, and why. {@code kind} is quest, goal, buy, refund or admin. */
    public record Line(long at, long delta, String kind, String label) {
    }

    public static final class Account {
        public long points;
        public final Map<String, List<ShopRules.Purchase>> purchases = new LinkedHashMap<>();
        /** Lifetime totals survive the bounded detail history, so forever limits cannot reset. */
        public final Map<String, Integer> purchaseTotals = new LinkedHashMap<>();
        /** Per-window purchase totals also survive bounded record pruning. */
        public final Map<String, Integer> purchaseWindows = new LinkedHashMap<>();
        public final Deque<Line> log = new ArrayDeque<>();

        public void addLine(Line line) {
            log.addFirst(line);
            while (log.size() > LOG_SIZE) log.removeLast();
        }

        public void addPurchase(String entryId, ShopRules.Purchase purchase) {
            List<ShopRules.Purchase> list = purchases.computeIfAbsent(entryId, id -> new ArrayList<>());
            list.add(purchase);
            while (list.size() > PURCHASES_KEPT) list.remove(0);
            purchaseTotals.merge(entryId, Math.max(0, purchase.quantity()), (a, b) ->
                    (int) Math.min(Integer.MAX_VALUE, (long) a + b));
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            pruneWindow("day", Long.toString(purchase.gameDay()));
            pruneWindow("realday", java.time.LocalDate.ofInstant(
                    java.time.Instant.ofEpochMilli(purchase.at()), zone).toString());
            incrementWindow(entryId, "day", Long.toString(purchase.gameDay()), purchase.quantity());
            incrementWindow(entryId, "realday", java.time.LocalDate.ofInstant(
                    java.time.Instant.ofEpochMilli(purchase.at()), zone).toString(), purchase.quantity());
        }

        public int totalPurchased(String entryId) {
            return purchaseTotals.getOrDefault(entryId, 0);
        }

        public int purchasedInWindow(String entryId, String per, long now, long gameDay,
                                    java.time.ZoneId zone) {
            String bucket = "day".equals(per) ? Long.toString(gameDay)
                    : java.time.LocalDate.ofInstant(java.time.Instant.ofEpochMilli(now), zone).toString();
            if ("day".equals(per) || "realday".equals(per)) pruneWindow(per, bucket);
            return purchaseWindows.getOrDefault(windowKey(entryId, per, bucket), 0);
        }

        private void pruneWindow(String per, String currentBucket) {
            String marker = "\u0001" + per + "\u0001";
            purchaseWindows.keySet().removeIf(key -> key.contains(marker)
                    && !key.substring(key.lastIndexOf('\u0001') + 1).equals(currentBucket));
        }

        private void incrementWindow(String entryId, String per, String bucket, int quantity) {
            String key = windowKey(entryId, per, bucket);
            purchaseWindows.merge(key, Math.max(0, quantity), (a, b) ->
                    (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        }
        private void decrementWindow(String entryId, String per, String bucket, int quantity) {
            String key = windowKey(entryId, per, bucket);
            purchaseWindows.computeIfPresent(key, (ignored, total) -> {
                int remaining = Math.max(0, total - Math.max(0, quantity));
                return remaining == 0 ? null : remaining;
            });
        }


        private static String windowKey(String entryId, String per, String bucket) {
            return entryId + "\u0001" + per + "\u0001" + bucket;
        }

        public void undoPurchase(String entryId, ShopRules.Purchase purchase) {
            List<ShopRules.Purchase> list = purchases.get(entryId);
            if (list != null && list.remove(purchase)) {
                if (list.isEmpty()) purchases.remove(entryId);
                purchaseTotals.computeIfPresent(entryId, (id, total) ->
                        Math.max(0, total - Math.max(0, purchase.quantity())));
                decrementWindow(entryId, "day", Long.toString(purchase.gameDay()), purchase.quantity());
                decrementWindow(entryId, "realday", java.time.LocalDate.ofInstant(
                        java.time.Instant.ofEpochMilli(purchase.at()), java.time.ZoneId.systemDefault()).toString(),
                        purchase.quantity());
            }
        }

        boolean isEmpty() {
            return points == 0 && purchases.isEmpty() && log.isEmpty();
        }
    }

    private final Map<UUID, Account> accounts = new LinkedHashMap<>();

    public Account account(UUID player) {
        return accounts.computeIfAbsent(player, id -> new Account());
    }

    public Account peek(UUID player) {
        return accounts.get(player);
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Map.Entry<UUID, Account> entry : accounts.entrySet()) {
            Account account = entry.getValue();
            if (account.isEmpty()) continue;
            CompoundTag playerTag = new CompoundTag();
            playerTag.putString("uuid", entry.getKey().toString());
            playerTag.putLong("points", account.points);
            CompoundTag purchases = new CompoundTag();
            for (Map.Entry<String, List<ShopRules.Purchase>> bought : account.purchases.entrySet()) {
                ListTag records = new ListTag();
                for (ShopRules.Purchase purchase : bought.getValue()) {
                    CompoundTag record = new CompoundTag();
                    record.putLong("at", purchase.at());
                    record.putLong("day", purchase.gameDay());
                    record.putInt("n", purchase.quantity());
                    records.add(record);
                }
                purchases.put(bought.getKey(), records);
            }
            playerTag.put("purchases", purchases);
            CompoundTag totals = new CompoundTag();
            for (Map.Entry<String, Integer> total : account.purchaseTotals.entrySet())
                totals.putInt(total.getKey(), total.getValue());
            playerTag.put("purchaseTotals", totals);
            CompoundTag windows = new CompoundTag();
            for (Map.Entry<String, Integer> window : account.purchaseWindows.entrySet())
                windows.putInt(window.getKey(), window.getValue());
            playerTag.put("purchaseWindows", windows);
            ListTag log = new ListTag();
            for (Line line : account.log) {
                CompoundTag record = new CompoundTag();
                record.putLong("at", line.at());
                record.putLong("delta", line.delta());
                record.putString("kind", line.kind());
                record.putString("label", line.label());
                log.add(record);
            }
            playerTag.put("log", log);
            list.add(playerTag);
        }
        tag.put("players", list);
        return tag;
    }

    public static ShopLedger load(CompoundTag tag) {
        ShopLedger ledger = new ShopLedger();
        ListTag list = tag.getList("players", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag playerTag = list.getCompound(i);
            UUID id;
            try {
                id = UUID.fromString(playerTag.getString("uuid"));
            } catch (IllegalArgumentException corrupt) {
                continue;
            }
            Account account = new Account();
            account.points = Math.max(0, playerTag.getLong("points"));
            CompoundTag purchases = playerTag.getCompound("purchases");
            for (String entryId : purchases.getAllKeys()) {
                ListTag records = purchases.getList(entryId, Tag.TAG_COMPOUND);
                for (int j = 0; j < records.size(); j++) {
                    CompoundTag record = records.getCompound(j);
                    account.addPurchase(entryId, new ShopRules.Purchase(record.getLong("at"),
                            record.getLong("day"), Math.max(1, record.getInt("n"))));
                }
            }
            CompoundTag totals = playerTag.getCompound("purchaseTotals");
            for (String entryId : totals.getAllKeys())
                account.purchaseTotals.put(entryId, Math.max(account.totalPurchased(entryId), totals.getInt(entryId)));
            CompoundTag windows = playerTag.getCompound("purchaseWindows");
            for (String key : windows.getAllKeys())
                account.purchaseWindows.put(key, Math.max(account.purchaseWindows.getOrDefault(key, 0), windows.getInt(key)));
            ListTag log = playerTag.getList("log", Tag.TAG_COMPOUND);
            // Stored newest first; appended in reverse so addLine keeps that order.
            for (int j = log.size() - 1; j >= 0; j--) {
                CompoundTag record = log.getCompound(j);
                account.addLine(new Line(record.getLong("at"), record.getLong("delta"),
                        record.getString("kind"), record.getString("label")));
            }
            ledger.accounts.put(id, account);
        }
        return ledger;
    }

    public static ShopLedger of(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(ShopLedger::load, ShopLedger::new, DATA_NAME);
    }
}
