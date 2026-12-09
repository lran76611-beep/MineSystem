package com.minesystem.llm;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * Computes per-request cost estimates from provider-reported token usage.
 *
 * <p>DeepSeek's {@code /chat/completions} response reports exact {@code prompt_cache_hit_tokens},
 * {@code prompt_cache_miss_tokens}, and {@code completion_tokens} (including reasoning tokens),
 * without a per-request currency charge field. This class pairs those measured token counts with
 * DeepSeek's published per-1M-token rates (including Beijing-time peak vs. off-peak windows for
 * V4 models) using exact {@link BigDecimal} arithmetic, while still honoring any upstream
 * provider-reported {@code usage.cost} field when present.
 */
public final class LlmCostPricing {

    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    /** Per-1M-token rate tuple: (input cache hit, input cache miss, output). */
    public record RateCard(BigDecimal hitPerM, BigDecimal missPerM, BigDecimal outPerM,
                           String currency, String window) {
    }

    /** Per-request cost estimate broken down by cache hit, cache miss, and output tokens. */
    public record CostBreakdown(BigDecimal total, BigDecimal hitCost, BigDecimal missCost, BigDecimal outCost,
                                String currency, String window, String source, boolean cacheAssumedMiss) {
    }

    // Official DeepSeek API pricing (api-docs.deepseek.com/quick_start/pricing, per 1M tokens).
    // deepseek-flash (DeepSeek-V4.1-Flash): Peak Mon-Fri 09:00-12:00 & 14:00-18:00 Asia/Shanghai; Off-Peak 50% off.
    private static final RateCard FLASH_CNY_OFF_PEAK = rate("0.02", "1.00", "4.00", "CNY", "off-peak");
    private static final RateCard FLASH_CNY_PEAK = rate("0.04", "2.00", "8.00", "CNY", "peak");
    private static final RateCard FLASH_USD_OFF_PEAK = rate("0.003", "0.15", "0.60", "USD", "off-peak");
    private static final RateCard FLASH_USD_PEAK = rate("0.006", "0.30", "1.20", "USD", "peak");

    // deepseek-v4-pro (DeepSeek-V4-Pro)
    private static final RateCard PRO_CNY_OFF_PEAK = rate("0.15", "4.50", "13.50", "CNY", "off-peak");
    private static final RateCard PRO_CNY_PEAK = rate("0.30", "9.00", "27.00", "CNY", "peak");
    private static final RateCard PRO_USD_OFF_PEAK = rate("0.022", "0.66", "1.98", "USD", "off-peak");
    private static final RateCard PRO_USD_PEAK = rate("0.044", "1.32", "3.96", "USD", "peak");

    // Legacy DeepSeek-V3.2 flat rates (deepseek-chat / deepseek-reasoner)
    private static final RateCard V3_CNY_FLAT = rate("0.20", "2.00", "3.00", "CNY", "flat");
    private static final RateCard V3_USD_FLAT = rate("0.028", "0.28", "0.42", "USD", "flat");

    private LlmCostPricing() {
    }

    private static RateCard rate(String hit, String miss, String out, String currency, String window) {
        return new RateCard(new BigDecimal(hit), new BigDecimal(miss), new BigDecimal(out), currency, window);
    }

    /**
     * DeepSeek peak billing window in Asia/Shanghai time:
     * Monday-Friday 09:00-12:00 and 14:00-18:00 (excluding Chinese statutory holidays, which are
     * billed off-peak by DeepSeek and cross-checked against {@code /user/balance}).
     */
    public static boolean isDeepSeekPeak(Instant at) {
        ZonedDateTime bj = (at == null ? Instant.now() : at).atZone(BEIJING);
        DayOfWeek day = bj.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return false;
        int hour = bj.getHour();
        return (hour >= 9 && hour < 12) || (hour >= 14 && hour < 18);
    }

    /** Looks up DeepSeek's published rate card for {@code model}, or {@code null} when unrecognized. */
    public static RateCard deepSeekRateCard(String model, String preferredCurrency, Instant at) {
        if (model == null || model.isBlank()) return null;
        String bare = model.trim().toLowerCase(Locale.ROOT);
        int slash = bare.lastIndexOf('/');
        if (slash >= 0) bare = bare.substring(slash + 1);
        boolean usd = "USD".equalsIgnoreCase(preferredCurrency);
        boolean peak = isDeepSeekPeak(at);

        if (bare.equals("deepseek-flash") || bare.startsWith("deepseek-flash-")
                || bare.startsWith("deepseek-v4-flash") || bare.startsWith("deepseek-v4.1-flash")) {
            if (usd) return peak ? FLASH_USD_PEAK : FLASH_USD_OFF_PEAK;
            return peak ? FLASH_CNY_PEAK : FLASH_CNY_OFF_PEAK;
        }
        if (bare.equals("deepseek-v4-pro") || bare.startsWith("deepseek-v4-pro-")
                || bare.equals("deepseek-pro") || bare.startsWith("deepseek-pro-")) {
            if (usd) return peak ? PRO_USD_PEAK : PRO_USD_OFF_PEAK;
            return peak ? PRO_CNY_PEAK : PRO_CNY_OFF_PEAK;
        }
        if (bare.equals("deepseek-chat") || bare.startsWith("deepseek-chat-")
                || bare.equals("deepseek-reasoner") || bare.startsWith("deepseek-reasoner-")
                || bare.startsWith("deepseek-v3") || bare.startsWith("deepseek-r1")) {
            return usd ? V3_USD_FLAT : V3_CNY_FLAT;
        }
        return null;
    }

    /**
     * Estimates the cost of one request. Prefers a direct provider-reported {@code usage.cost}
     * when available; otherwise applies DeepSeek's published per-1M-token rate table.
     */
    public static CostBreakdown estimate(String model, LlmClient.Usage usage, BigDecimal reportedCost,
                                         String preferredCurrency, Instant at) {
        if (reportedCost != null && reportedCost.compareTo(BigDecimal.ZERO) >= 0) {
            String currency = preferredCurrency == null || preferredCurrency.isBlank()
                    ? "USD" : preferredCurrency.trim().toUpperCase(Locale.ROOT);
            return new CostBreakdown(reportedCost.setScale(8, RoundingMode.HALF_UP),
                    null, null, null, currency, "provider", "provider", false);
        }
        if (usage == null || !usage.reported()) return null;
        String currency = preferredCurrency == null || preferredCurrency.isBlank()
                ? "CNY" : preferredCurrency.trim().toUpperCase(Locale.ROOT);
        RateCard card = deepSeekRateCard(model, currency, at);
        if (card == null) return null;

        boolean cacheAssumedMiss = !usage.cacheReported();
        long hitTokens = cacheAssumedMiss ? 0L : Math.max(0L, usage.cached());
        long missTokens = cacheAssumedMiss ? Math.max(0L, usage.prompt()) : Math.max(0L, usage.miss());
        long outTokens = Math.max(0L, usage.completion());

        BigDecimal hitCost = tokenCost(hitTokens, card.hitPerM());
        BigDecimal missCost = tokenCost(missTokens, card.missPerM());
        BigDecimal outCost = tokenCost(outTokens, card.outPerM());
        BigDecimal total = hitCost.add(missCost).add(outCost);
        return new CostBreakdown(total, hitCost, missCost, outCost, card.currency(), card.window(),
                "deepseek-table", cacheAssumedMiss);
    }

    private static BigDecimal tokenCost(long tokens, BigDecimal perMillion) {
        if (tokens <= 0L) return BigDecimal.ZERO.setScale(8, RoundingMode.HALF_UP);
        return BigDecimal.valueOf(tokens).multiply(perMillion).divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
    }

    /** Formats a monetary value to 6 decimals with an ASCII currency code for clean log parsing. */
    public static String formatAmount(String currency, BigDecimal amount) {
        if (amount == null) return "n/a";
        String code = currency == null || currency.isBlank() ? "" : currency.trim().toUpperCase(Locale.ROOT) + " ";
        return code + amount.setScale(6, RoundingMode.HALF_UP).toPlainString();
    }

    /** Formats a monetary value to 6 decimals without a currency prefix. */
    public static String formatNumber(BigDecimal amount) {
        return amount == null ? "n/a" : amount.setScale(6, RoundingMode.HALF_UP).toPlainString();
    }
}
