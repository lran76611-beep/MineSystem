package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Non-blocking balance checker for DeepSeek's official {@code GET /user/balance} endpoint.
 *
 * <p>DeepSeek returns exact account balance down to 0.01 (fiat cents) rather than per-request
 * sub-cent charges. Querying once at session start and debounced after activity settles provides
 * a real account-level spend delta ({@code start - now}) alongside per-call token cost estimates,
 * without adding any latency to streaming chat or tool rounds.
 */
public final class DeepSeekBalanceClient {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long POST_CALL_DEBOUNCE_MS = 2_500L;
    private static final long MIN_POST_CALL_GAP_MS = 10_000L;
    private static final long ERROR_BACKOFF_MS = 60_000L;

    public record BalanceSnapshot(boolean available, String currency, BigDecimal total,
                                  BigDecimal granted, BigDecimal toppedUp, long capturedAtMs) {
    }

    public record BalanceDelta(String currency, BigDecimal startTotal, BigDecimal currentTotal,
                               BigDecimal spent, BigDecimal toppedUpDuringSession,
                               BigDecimal granted, BigDecimal toppedUp) {
        public BalanceDelta(String currency, BigDecimal startTotal, BigDecimal currentTotal,
                            BigDecimal spent, BigDecimal granted, BigDecimal toppedUp) {
            this(currency, startTotal, currentTotal, spent, BigDecimal.ZERO, granted, toppedUp);
        }
    }

    private static final class AccountState {
        volatile BalanceSnapshot initial;
        volatile BalanceSnapshot latest;
        volatile BigDecimal sessionTopUps = BigDecimal.ZERO;
        volatile boolean disabled;
        volatile boolean initialRequested;
        volatile long lastPostQueryAtMs;
        volatile long backoffUntilMs;
        volatile boolean transientWarned;
        ScheduledFuture<?> pendingPostCheck;
    }

    private static final DeepSeekBalanceClient SHARED = new DeepSeekBalanceClient(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
            EndpointUrls::deepSeekBalanceEndpoint,
            true);

    public static DeepSeekBalanceClient shared() {
        return SHARED;
    }

    private final HttpClient http;
    private final Function<ProviderSpec, String> endpointResolver;
    private final boolean officialHostOnly;
    private final Map<String, AccountState> accounts = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Aisys-DeepSeekBalance");
        t.setDaemon(true);
        return t;
    });

    DeepSeekBalanceClient(HttpClient http, Function<ProviderSpec, String> endpointResolver, boolean officialHostOnly) {
        this.http = http;
        this.endpointResolver = endpointResolver;
        this.officialHostOnly = officialHostOnly;
    }

    /** Kicks off a one-time baseline balance snapshot when the first official DeepSeek call begins. */
    public void onRequestStarting(ProviderSpec spec) {
        if (!eligible(spec)) return;
        String fp = keyFingerprint(spec.apiKey());
        AccountState state = accounts.computeIfAbsent(fp, k -> new AccountState());
        synchronized (state) {
            if (state.disabled || state.initial != null || state.initialRequested) return;
            if (System.currentTimeMillis() < state.backoffUntilMs) return;
            state.initialRequested = true;
        }
        scheduler.execute(() -> fetchAndLog(spec, state, "session-start", 0L, null, null));
    }

    /** Schedules a coalesced trailing balance check so rapid multi-round tool loops only query once. */
    public void onRequestCompleted(ProviderSpec spec, long sessionCalls, String estCurrency, BigDecimal estTotal) {
        if (!eligible(spec)) return;
        String fp = keyFingerprint(spec.apiKey());
        AccountState state = accounts.computeIfAbsent(fp, k -> new AccountState());
        long now = System.currentTimeMillis();
        long delayMs;
        synchronized (state) {
            if (state.disabled || now < state.backoffUntilMs) return;
            if (state.pendingPostCheck != null) {
                state.pendingPostCheck.cancel(false);
                state.pendingPostCheck = null;
            }
            long sinceLast = state.lastPostQueryAtMs == 0L ? Long.MAX_VALUE : now - state.lastPostQueryAtMs;
            delayMs = sinceLast >= MIN_POST_CALL_GAP_MS
                    ? POST_CALL_DEBOUNCE_MS
                    : Math.max(POST_CALL_DEBOUNCE_MS, MIN_POST_CALL_GAP_MS - sinceLast);
            state.pendingPostCheck = scheduler.schedule(
                    () -> fetchAndLog(spec, state, "post-call", sessionCalls, estCurrency, estTotal),
                    delayMs, TimeUnit.MILLISECONDS);
        }
    }

    /** Returns the discovered account currency ({@code CNY}/{@code USD}) for {@code spec}, or {@code null}. */
    public String knownCurrency(ProviderSpec spec) {
        if (!eligible(spec)) return null;
        AccountState state = accounts.get(keyFingerprint(spec.apiKey()));
        if (state == null) return null;
        BalanceSnapshot snap = state.latest != null ? state.latest : state.initial;
        return snap == null ? null : snap.currency();
    }

    /** Returns the latest real balance delta for {@code spec}, adjusting for any mid-session top-ups. */
    public BalanceDelta latestDelta(ProviderSpec spec) {
        if (!eligible(spec)) return null;
        AccountState state = accounts.get(keyFingerprint(spec.apiKey()));
        if (state == null || state.initial == null) return null;
        BalanceSnapshot start;
        BalanceSnapshot current;
        BigDecimal topUps;
        synchronized (state) {
            start = state.initial;
            current = state.latest != null ? state.latest : start;
            topUps = state.sessionTopUps == null ? BigDecimal.ZERO : state.sessionTopUps;
        }
        BigDecimal spent = computeNetSpent(start.total(), topUps, current.total());
        return new BalanceDelta(current.currency(), start.total(), current.total(), spent, topUps,
                current.granted(), current.toppedUp());
    }

    /** Synchronous balance fetch for tests or explicit verification; never logs the API key. */
    BalanceSnapshot fetchNow(ProviderSpec spec, String trigger, long sessionCalls,
                             String estCurrency, BigDecimal estTotal) {
        if (!eligible(spec)) return null;
        AccountState state = accounts.computeIfAbsent(keyFingerprint(spec.apiKey()), k -> new AccountState());
        return fetchAndLog(spec, state, trigger, sessionCalls, estCurrency, estTotal);
    }

    private boolean eligible(ProviderSpec spec) {
        if (spec == null || spec.apiKey() == null || spec.apiKey().isBlank()) return false;
        if (officialHostOnly && !EndpointUrls.isOfficialDeepSeekUrl(spec.baseUrl())) return false;
        String url = endpointResolver.apply(spec);
        return url != null && !url.isBlank();
    }

    private BalanceSnapshot fetchAndLog(ProviderSpec spec, AccountState state, String trigger,
                                        long sessionCalls, String estCurrency, BigDecimal estTotal) {
        String url = endpointResolver.apply(spec);
        if (url == null || url.isBlank()) return null;
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Authorization", "Bearer " + spec.apiKey().trim())
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status == 401 || status == 403 || status == 404) {
                state.disabled = true;
                LOGGER.warn("[minesystem] llm-balance disabled for DeepSeek endpoint (HTTP {})", status);
                return null;
            }
            if (status < 200 || status >= 300) {
                noteTransientFailure(state, "HTTP " + status);
                return null;
            }
            long now = System.currentTimeMillis();
            BalanceSnapshot snap = parseBalanceJson(response.body(), now);
            if (snap == null) {
                noteTransientFailure(state, "unparseable balance JSON");
                return null;
            }
            BalanceSnapshot start;
            BigDecimal topUps;
            synchronized (state) {
                if (state.initial == null) {
                    state.initial = snap;
                } else if (state.latest != null
                        && snap.currency().equalsIgnoreCase(state.latest.currency())
                        && snap.total().compareTo(state.latest.total()) > 0) {
                    // Mid-session top-up or promotional grant: track positive jump so net spend stays accurate.
                    state.sessionTopUps = state.sessionTopUps.add(snap.total().subtract(state.latest.total()));
                }
                state.latest = snap;
                start = state.initial;
                topUps = state.sessionTopUps;
                if (!"session-start".equals(trigger)) state.lastPostQueryAtMs = now;
                state.backoffUntilMs = 0L;
            }
            BigDecimal netSpent = computeNetSpent(start.total(), topUps, snap.total());
            LOGGER.info("[minesystem] {}", formatBalanceLine(trigger, snap, start, topUps, netSpent,
                    sessionCalls, estCurrency, estTotal));
            return snap;
        } catch (Exception e) {
            if ("session-start".equals(trigger)) state.initialRequested = false;
            noteTransientFailure(state, e.getClass().getSimpleName());
            return null;
        }
    }

    private static void noteTransientFailure(AccountState state, String reason) {
        state.backoffUntilMs = System.currentTimeMillis() + ERROR_BACKOFF_MS;
        if (!state.transientWarned) {
            state.transientWarned = true;
            LOGGER.warn("[minesystem] llm-balance query failed ({}); will retry after {}s",
                    reason, ERROR_BACKOFF_MS / 1000L);
        }
    }

    static BigDecimal computeNetSpent(BigDecimal startTotal, BigDecimal sessionTopUps, BigDecimal currentTotal) {
        BigDecimal topUps = sessionTopUps == null ? BigDecimal.ZERO : sessionTopUps;
        BigDecimal net = startTotal.add(topUps).subtract(currentTotal);
        return net.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO.setScale(2) : net;
    }

    public static String formatBalanceLine(String trigger, BalanceSnapshot snap, BalanceSnapshot start,
                                           BigDecimal delta, long sessionCalls,
                                           String estCurrency, BigDecimal estTotal) {
        return formatBalanceLine(trigger, snap, start, BigDecimal.ZERO, delta, sessionCalls, estCurrency, estTotal);
    }

    public static String formatBalanceLine(String trigger, BalanceSnapshot snap, BalanceSnapshot start,
                                           BigDecimal topUps, BigDecimal netSpent, long sessionCalls,
                                           String estCurrency, BigDecimal estTotal) {
        StringBuilder sb = new StringBuilder(180);
        sb.append("llm-balance trigger=").append(trigger)
                .append(" provider=deepseek available=").append(snap.available())
                .append(" currency=").append(snap.currency())
                .append(" total=").append(snap.total().toPlainString())
                .append(" granted=").append(snap.granted().toPlainString())
                .append(" topped_up=").append(snap.toppedUp().toPlainString())
                .append(" start=").append(start.total().toPlainString());
        if (topUps != null && topUps.compareTo(BigDecimal.ZERO) > 0) {
            sb.append(" top_up=+").append(topUps.toPlainString());
        }
        sb.append(" balance_delta=").append(netSpent.toPlainString());
        if (sessionCalls > 0) {
            sb.append(" calls=").append(sessionCalls);
            if (estTotal != null) {
                sb.append(" est_total=").append(LlmCostPricing.formatAmount(estCurrency, estTotal));
            }
        }
        return sb.toString();
    }

    /** Parses DeepSeek's {@code GET /user/balance} payload, selecting the active currency entry. */
    public static BalanceSnapshot parseBalanceJson(String body, long nowMs) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) return null;
            JsonObject root = parsed.getAsJsonObject();
            boolean available = root.has("is_available") && root.get("is_available").isJsonPrimitive()
                    && root.get("is_available").getAsBoolean();
            JsonArray infos = root.has("balance_infos") && root.get("balance_infos").isJsonArray()
                    ? root.getAsJsonArray("balance_infos") : null;
            if (infos == null || infos.isEmpty()) return null;

            BalanceSnapshot first = null;
            BalanceSnapshot cny = null;
            for (JsonElement el : infos) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                String currency = stringOr(item, "currency", "CNY").toUpperCase(Locale.ROOT);
                BigDecimal total = decimalOrZero(item, "total_balance");
                BigDecimal granted = decimalOrZero(item, "granted_balance");
                BigDecimal toppedUp = decimalOrZero(item, "topped_up_balance");
                BalanceSnapshot snap = new BalanceSnapshot(available, currency, total, granted, toppedUp, nowMs);
                if (total.compareTo(BigDecimal.ZERO) > 0) return snap;
                if (first == null) first = snap;
                if (cny == null && "CNY".equals(currency)) cny = snap;
            }
            return cny != null ? cny : first;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static String stringOr(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        String value = obj.get(key).getAsString().trim();
        return value.isEmpty() ? fallback : value;
    }

    private static BigDecimal decimalOrZero(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(obj.get(key).getAsString().trim());
        } catch (NumberFormatException ignored) {
            return BigDecimal.ZERO;
        }
    }

    /** Short non-reversible fingerprint of an API key so raw secrets are never kept in maps or logs. */
    static String keyFingerprint(String apiKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(apiKey.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            }
            return hex.toString();
        } catch (Exception ignored) {
            return Integer.toHexString(apiKey.trim().hashCode());
        }
    }
}
