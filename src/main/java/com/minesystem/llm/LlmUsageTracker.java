package com.minesystem.llm;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Centralized per-request LLM token, cache-hit, and cost logger across every call path
 * ({@code chat}, {@code proactive}, {@code planning}, {@code pack_analysis}, {@code compaction},
 * {@code affinity_review}, {@code first_link}, etc.).
 *
 * <p>Emits one machine-parseable {@code [minesystem] llm-usage ...} line per completed request
 * plus a per-scene {@code [minesystem] llm-usage-summary ...} breakdown on session shutdown,
 * making post-run cost and cache-efficiency analysis a single grep over {@code latest.log}.
 */
public final class LlmUsageTracker {

    private static final Logger LOGGER = LogUtils.getLogger();

    private record CallContext(String scene, int round) {
    }

    /** Scoped caller tag; restores the outer scene cleanly when nested (e.g. compaction inside chat). */
    public static final class Scope implements AutoCloseable {
        private final CallContext previous;
        private boolean closed;

        private Scope(CallContext previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) CONTEXT.remove();
            else CONTEXT.set(previous);
        }
    }

    private static final ThreadLocal<CallContext> CONTEXT = new ThreadLocal<>();

    private static final class Totals {
        long calls;
        long reportedCalls;
        long prompt;
        long cached;
        long miss;
        long cacheCalls;
        long completion;
        long reasoning;
        long reasoningCalls;
        long costCalls;
        final Map<String, BigDecimal> costByCurrency = new LinkedHashMap<>();

        void fold(LlmClient.Usage usage, int reasoningTokens, LlmCostPricing.CostBreakdown cost) {
            calls++;
            if (usage != null && usage.reported()) {
                reportedCalls++;
                prompt += usage.prompt();
                completion += usage.completion();
                if (usage.cacheReported()) {
                    cacheCalls++;
                    cached += usage.cached();
                    miss += usage.miss();
                }
            }
            if (reasoningTokens >= 0) {
                reasoningCalls++;
                reasoning += reasoningTokens;
            }
            if (cost != null && cost.total() != null) {
                String curr = cost.currency() == null || cost.currency().isBlank()
                        ? "USD" : cost.currency().trim().toUpperCase(Locale.ROOT);
                costByCurrency.merge(curr, cost.total(), BigDecimal::add);
                costCalls++;
            }
        }

        double hitRate() {
            if (cacheCalls == 0) return -1.0;
            long denom = cached + miss;
            return denom <= 0 ? 0.0 : (double) cached / denom;
        }

        String primaryCurrency() {
            if (costByCurrency.isEmpty()) return null;
            return costByCurrency.keySet().iterator().next();
        }

        BigDecimal primaryCost() {
            if (costByCurrency.size() != 1) return null;
            return costByCurrency.values().iterator().next();
        }

        String formatCostTotals() {
            if (costByCurrency.isEmpty()) return "n/a";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, BigDecimal> entry : costByCurrency.entrySet()) {
                if (!sb.isEmpty()) sb.append('+');
                sb.append(LlmCostPricing.formatAmount(entry.getKey(), entry.getValue()));
            }
            return sb.toString();
        }

        Totals copy() {
            Totals c = new Totals();
            c.calls = calls;
            c.reportedCalls = reportedCalls;
            c.prompt = prompt;
            c.cached = cached;
            c.miss = miss;
            c.cacheCalls = cacheCalls;
            c.completion = completion;
            c.reasoning = reasoning;
            c.reasoningCalls = reasoningCalls;
            c.costCalls = costCalls;
            c.costByCurrency.putAll(costByCurrency);
            return c;
        }
    }

    private static final LlmUsageTracker SHARED = new LlmUsageTracker(DeepSeekBalanceClient.shared());
    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(
                    () -> SHARED.logSummary("jvm-shutdown"), "Aisys-UsageSummary"));
        } catch (IllegalStateException | SecurityException ignored) {}
    }

    public static LlmUsageTracker shared() {
        return SHARED;
    }

    /** Tags LLM calls made on the current thread with a scene name and 1-based round/step number. */
    public static Scope scope(String scene, int round) {
        CallContext prev = CONTEXT.get();
        String normalized = scene == null || scene.isBlank() ? "other" : scene.trim();
        CONTEXT.set(new CallContext(normalized, Math.max(0, round)));
        return new Scope(prev);
    }

    /** Tags LLM calls made on the current thread with a scene name and no round number. */
    public static Scope scope(String scene) {
        return scope(scene, 0);
    }

    private final DeepSeekBalanceClient balanceClient;
    private final Totals session = new Totals();
    private final Map<String, Totals> byScene = new LinkedHashMap<>();
    private volatile ProviderSpec lastSpec;
    private long summarizedAtCalls;

    LlmUsageTracker(DeepSeekBalanceClient balanceClient) {
        this.balanceClient = balanceClient;
    }

    /** Records one completed LLM request, emits the structured log line, and triggers trailing balance check. */
    public String record(ProviderSpec spec, LlmClient.Usage usage, ResponseDiagnostics diagnostics,
                         BigDecimal reportedCost, long tookMs, boolean forced) {
        return recordAt(spec, usage, diagnostics, reportedCost, tookMs, forced, Instant.now());
    }

    String recordAt(ProviderSpec spec, LlmClient.Usage usage, ResponseDiagnostics diagnostics,
                    BigDecimal reportedCost, long tookMs, boolean forced, Instant at) {
        CallContext ctx = CONTEXT.get();
        String scene = ctx == null ? "other" : ctx.scene();
        int round = ctx == null ? 0 : ctx.round();
        String model = spec == null || spec.model() == null || spec.model().isBlank() ? "unknown" : spec.model().trim();
        int reasoningTokens = diagnostics == null ? -1 : diagnostics.reasoningTokens();

        String preferredCurrency = balanceClient == null ? null : balanceClient.knownCurrency(spec);
        if (preferredCurrency == null && reportedCost == null && spec != null
                && EndpointUrls.isOfficialDeepSeekUrl(spec.baseUrl())) {
            preferredCurrency = "CNY";
        }
        LlmCostPricing.CostBreakdown cost = LlmCostPricing.estimate(model, usage, reportedCost, preferredCurrency, at);

        Totals sessionSnap;
        Totals sceneSnap;
        synchronized (this) {
            lastSpec = spec;
            session.fold(usage, reasoningTokens, cost);
            Totals bucket = byScene.computeIfAbsent(scene, k -> new Totals());
            bucket.fold(usage, reasoningTokens, cost);
            sessionSnap = session.copy();
            sceneSnap = bucket.copy();
        }

        String line = formatRecordLine(scene, round, model, forced, usage, reasoningTokens,
                cost, Math.max(0L, tookMs), sessionSnap, sceneSnap);
        LOGGER.info("[minesystem] {}", line);

        if (balanceClient != null && spec != null) {
            balanceClient.onRequestCompleted(spec, sessionSnap.calls,
                    sessionSnap.primaryCurrency(),
                    sessionSnap.primaryCost());
        }
        return line;
    }

    /** Logs a compact multi-scene summary line (e.g. on logout/shutdown), skipping duplicate logs with no new calls. */
    public String logSummary(String trigger) {
        Totals sessionSnap;
        Map<String, Totals> sceneSnaps = new LinkedHashMap<>();
        ProviderSpec specSnap;
        synchronized (this) {
            if (session.calls == 0 || session.calls == summarizedAtCalls) return null;
            summarizedAtCalls = session.calls;
            sessionSnap = session.copy();
            for (Map.Entry<String, Totals> entry : byScene.entrySet()) {
                sceneSnaps.put(entry.getKey(), entry.getValue().copy());
            }
            specSnap = lastSpec;
        }
        DeepSeekBalanceClient.BalanceDelta delta = balanceClient == null || specSnap == null
                ? null : balanceClient.latestDelta(specSnap);
        String line = formatSummaryLine(trigger, sessionSnap, sceneSnaps, delta);
        LOGGER.info("[minesystem] {}", line);
        return line;
    }

    /** Clears accumulated session counters (used by tests). */
    synchronized void reset() {
        session.calls = 0;
        session.reportedCalls = 0;
        session.prompt = 0;
        session.cached = 0;
        session.miss = 0;
        session.cacheCalls = 0;
        session.completion = 0;
        session.reasoning = 0;
        session.reasoningCalls = 0;
        session.costCalls = 0;
        session.costByCurrency.clear();
        byScene.clear();
        lastSpec = null;
        summarizedAtCalls = 0;
    }

    static String formatRecordLine(String scene, int round, String model, boolean forced,
                                   LlmClient.Usage usage, int reasoningTokens,
                                   LlmCostPricing.CostBreakdown cost, long tookMs,
                                   Totals sessionSnap, Totals sceneSnap) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("llm-usage scene=").append(scene);
        if (round > 0) sb.append(" round=").append(round);
        sb.append(" model=").append(model)
                .append(" forced=").append(forced);

        if (usage != null && usage.reported()) {
            long totalTokens = (long) usage.prompt() + usage.completion();
            sb.append(" in=").append(usage.prompt());
            if (usage.cacheReported()) {
                sb.append(" hit=").append(usage.cached())
                        .append(" miss=").append(usage.miss())
                        .append(" hit_rate=").append(formatPct(usage.hitRate()));
            } else {
                sb.append(" hit=n/a miss=n/a hit_rate=n/a");
            }
            sb.append(" out=").append(usage.completion())
                    .append(" reasoning=").append(reasoningTokens >= 0 ? reasoningTokens : "n/a")
                    .append(" total=").append(totalTokens);
        } else {
            sb.append(" usage=unreported");
        }

        if (cost != null) {
            sb.append(" cost=").append(LlmCostPricing.formatAmount(cost.currency(), cost.total()));
            if (cost.hitCost() != null) {
                sb.append(" (hit=").append(LlmCostPricing.formatNumber(cost.hitCost()))
                        .append(" miss=").append(LlmCostPricing.formatNumber(cost.missCost()))
                        .append(" out=").append(LlmCostPricing.formatNumber(cost.outCost()))
                        .append(" rate=").append(cost.window()).append('/').append(cost.source());
                if (cost.cacheAssumedMiss()) sb.append(" cache_assumed_miss");
                sb.append(')');
            } else {
                sb.append(" (source=").append(cost.source()).append(')');
            }
        } else {
            sb.append(" cost=n/a");
        }
        sb.append(" took_ms=").append(tookMs);

        sb.append(" | session calls=").append(sessionSnap.calls)
                .append(" in=").append(sessionSnap.prompt);
        if (sessionSnap.cacheCalls > 0) {
            sb.append(" hit=").append(sessionSnap.cached)
                    .append(" miss=").append(sessionSnap.miss)
                    .append(" (").append(formatPct(sessionSnap.hitRate())).append(')');
        }
        sb.append(" out=").append(sessionSnap.completion);
        if (sessionSnap.reasoningCalls > 0) {
            sb.append(" reasoning=").append(sessionSnap.reasoning);
        }
        if (sessionSnap.costCalls > 0) {
            sb.append(" est_total=").append(sessionSnap.formatCostTotals());
        }

        sb.append(" | scene(").append(scene).append(") calls=").append(sceneSnap.calls)
                .append(" in=").append(sceneSnap.prompt)
                .append(" out=").append(sceneSnap.completion);
        if (sceneSnap.cacheCalls > 0) {
            sb.append(" hit_rate=").append(formatPct(sceneSnap.hitRate()));
        }
        if (sceneSnap.costCalls > 0) {
            sb.append(" est=").append(sceneSnap.formatCostTotals());
        }
        return sb.toString();
    }

    static String formatSummaryLine(String trigger, Totals sessionSnap, Map<String, Totals> sceneSnaps,
                                    DeepSeekBalanceClient.BalanceDelta delta) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("llm-usage-summary trigger=").append(trigger == null ? "manual" : trigger)
                .append(" calls=").append(sessionSnap.calls)
                .append(" in=").append(sessionSnap.prompt);
        if (sessionSnap.cacheCalls > 0) {
            sb.append(" hit=").append(sessionSnap.cached)
                    .append(" miss=").append(sessionSnap.miss)
                    .append(" (").append(formatPct(sessionSnap.hitRate())).append(')');
        }
        sb.append(" out=").append(sessionSnap.completion);
        if (sessionSnap.reasoningCalls > 0) {
            sb.append(" reasoning=").append(sessionSnap.reasoning);
        }
        if (sessionSnap.costCalls > 0) {
            sb.append(" est_total=").append(sessionSnap.formatCostTotals());
        }
        if (delta != null) {
            sb.append(" | balance currency=").append(delta.currency())
                    .append(" start=").append(delta.startTotal().toPlainString());
            if (delta.toppedUpDuringSession() != null
                    && delta.toppedUpDuringSession().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(" top_up=+").append(delta.toppedUpDuringSession().toPlainString());
            }
            sb.append(" now=").append(delta.currentTotal().toPlainString())
                    .append(" delta=").append(delta.spent().toPlainString());
        }
        if (sceneSnaps != null && !sceneSnaps.isEmpty()) {
            sb.append(" | by_scene:");
            boolean first = true;
            for (Map.Entry<String, Totals> entry : sceneSnaps.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                Totals t = entry.getValue();
                sb.append(' ').append(entry.getKey())
                        .append("(calls=").append(t.calls)
                        .append(" in=").append(t.prompt);
                if (t.cacheCalls > 0) sb.append(" hit=").append(formatPct(t.hitRate()));
                sb.append(" out=").append(t.completion);
                if (t.costCalls > 0) sb.append(" est=").append(t.formatCostTotals());
                sb.append(')');
            }
        }
        return sb.toString();
    }

    private static String formatPct(double rate) {
        if (rate < 0.0 || !Double.isFinite(rate)) return "n/a";
        return String.format(Locale.ROOT, "%.1f%%", rate * 100.0);
    }
}
