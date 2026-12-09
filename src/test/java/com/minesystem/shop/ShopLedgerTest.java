package com.minesystem.shop;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShopLedgerTest {
    @Test void balancesPurchasesAndHistorySurviveASave() {
        ShopLedger ledger = new ShopLedger();
        UUID id = UUID.randomUUID();
        ShopLedger.Account account = ledger.account(id);
        account.points = 135;
        account.addPurchase("bread_16", new ShopRules.Purchase(10L, 2L, 3));
        for (int i = 0; i < ShopLedger.LOG_SIZE + 5; i++) account.addLine(new ShopLedger.Line(i, i, "quest", "q" + i));
        ShopLedger read = ShopLedger.load(ledger.save(new CompoundTag()));
        ShopLedger.Account back = read.peek(id);
        assertEquals(135, back.points);
        assertEquals(3, back.purchases.get("bread_16").get(0).quantity());
        assertEquals(ShopLedger.LOG_SIZE, back.log.size(), "history is bounded");
        assertEquals("q" + (ShopLedger.LOG_SIZE + 4), back.log.peekFirst().label(), "newest first, in order");
    }

    @Test void foreverLimitCountSurvivesTheBoundedPurchaseHistoryAndSave() {
        ShopLedger ledger = new ShopLedger();
        UUID id = UUID.randomUUID();
        ShopLedger.Account account = ledger.account(id);
        for (int i = 0; i < ShopLedger.PURCHASES_KEPT + 9; i++)
            account.addPurchase("limited", new ShopRules.Purchase(i, i, 1));
        assertEquals(ShopLedger.PURCHASES_KEPT, account.purchases.get("limited").size());
        assertEquals(ShopLedger.PURCHASES_KEPT + 9, account.totalPurchased("limited"));
        ShopLedger loaded = ShopLedger.load(ledger.save(new CompoundTag()));
        assertEquals(ShopLedger.PURCHASES_KEPT + 9, loaded.peek(id).totalPurchased("limited"));

    }
    @Test void dailyLimitBucketsSurviveTheBoundedHistoryAndSave() {
        ShopLedger ledger = new ShopLedger();
        UUID id = UUID.randomUUID();
        ShopLedger.Account account = ledger.account(id);
        long now = 1_800_000_000_000L;
        for (int i = 0; i < ShopLedger.PURCHASES_KEPT + 9; i++)
            account.addPurchase("daily", new ShopRules.Purchase(now + i, 9L, 1));
        assertEquals(ShopLedger.PURCHASES_KEPT + 9,
                account.purchasedInWindow("daily", "day", now, 9L, java.time.ZoneId.systemDefault()));
        ShopLedger.Account back = ShopLedger.load(ledger.save(new CompoundTag())).peek(id);
        assertEquals(ShopLedger.PURCHASES_KEPT + 9,
                back.purchasedInWindow("daily", "day", now, 9L, java.time.ZoneId.systemDefault()));
    }

    @Test void expiredDayBucketsArePrunedButCurrentLimitsAndLifetimeTotalsPersist() {
        ShopLedger ledger = new ShopLedger();
        UUID id = UUID.randomUUID();
        ShopLedger.Account account = ledger.account(id);
        long dayOne = java.time.LocalDate.of(2025, 1, 1).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        long dayTwo = dayOne + 86_400_000L;
        account.addPurchase("daily", new ShopRules.Purchase(dayOne, 10L, 3));
        account.addPurchase("daily", new ShopRules.Purchase(dayTwo, 11L, 2));

        assertEquals(2, account.purchasedInWindow("daily", "day", dayTwo, 11L,
                java.time.ZoneId.systemDefault()));
        assertEquals(2, account.purchasedInWindow("daily", "realday", dayTwo, 11L,
                java.time.ZoneId.systemDefault()));
        assertEquals(2, account.purchaseWindows.size(), "only current day and real-day buckets remain");
        ShopLedger.Account back = ShopLedger.load(ledger.save(new CompoundTag())).peek(id);
        assertEquals(5, back.totalPurchased("daily"), "lifetime accounting is not pruned");
        assertEquals(2, back.purchasedInWindow("daily", "day", dayTwo, 11L,
                java.time.ZoneId.systemDefault()), "current limit window survives persistence");
    }

    @Test void aRefundRollsBackPurchaseLimitAccounting() {
        ShopLedger.Account account = new ShopLedger.Account();
        ShopRules.Purchase purchase = new ShopRules.Purchase(10L, 2L, 2);
        account.addPurchase("command_entry", purchase);
        account.undoPurchase("command_entry", purchase);
        assertEquals(0, account.totalPurchased("command_entry"));
        assertEquals(0, account.purchaseWindows.size(), "zero-valued day and real-day refund buckets are removed");
    }
}
