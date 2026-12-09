package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies per-request token/cache/cost logging, DeepSeek official peak/off-peak pricing,
 * nested usage schema parsing, and non-blocking {@code /user/balance} reconciliation.
 */
class LlmUsageAndBillingTest {

    @Test
    void deepSeekPeakWindowMatchesBeijingWeekdaySchedule() {
        // Mon 10:30 Asia/Shanghai -> peak
        Instant monMorning = ZonedDateTime.parse("2026-11-23T10:30:00+08:00").toInstant();
        assertTrue(LlmCostPricing.isDeepSeekPeak(monMorning));
        // Mon 12:30 Asia/Shanghai -> lunch off-peak
        Instant monLunch = ZonedDateTime.parse("2026-11-23T12:30:00+08:00").toInstant();
        assertFalse(LlmCostPricing.isDeepSeekPeak(monLunch));
        // Mon 15:00 Asia/Shanghai -> afternoon peak
        Instant monAfternoon = ZonedDateTime.parse("2026-11-23T15:00:00+08:00").toInstant();
        assertTrue(LlmCostPricing.isDeepSeekPeak(monAfternoon));
        // Mon 22:00 Asia/Shanghai -> night off-peak
        Instant monNight = ZonedDateTime.parse("2026-11-23T22:00:00+08:00").toInstant();
        assertFalse(LlmCostPricing.isDeepSeekPeak(monNight));
        // Sat 10:30 Asia/Shanghai -> weekend off-peak
        Instant satMorning = ZonedDateTime.parse("2026-11-28T10:30:00+08:00").toInstant();
        assertFalse(LlmCostPricing.isDeepSeekPeak(satMorning));
    }

    @Test
    void computesExactPerRequestCostsForDeepSeekModelsAndHonorsProviderCost() {
        Instant offPeak = ZonedDateTime.parse("2026-11-23T22:00:00+08:00").toInstant();
        Instant peak = ZonedDateTime.parse("2026-11-23T10:00:00+08:00").toInstant();
        LlmClient.Usage usage = new LlmClient.Usage(20_000, 500, 18_000, 2_000);

        // deepseek-flash CNY off-peak: 18k*0.02/1M + 2k*1.00/1M + 500*4.00/1M = 0.000360 + 0.002000 + 0.002000 = 0.004360
        LlmCostPricing.CostBreakdown flashOffCny = LlmCostPricing.estimate("deepseek-flash", usage, null, "CNY", offPeak);
        assertNotNull(flashOffCny);
        assertEquals("CNY", flashOffCny.currency());
        assertEquals("off-peak", flashOffCny.window());
        assertEquals(0, new BigDecimal("0.004360").compareTo(flashOffCny.total()));

        // deepseek-flash CNY peak: exactly 2x off-peak = 0.008720
        LlmCostPricing.CostBreakdown flashPeakCny = LlmCostPricing.estimate("deepseek-flash", usage, null, "CNY", peak);
        assertNotNull(flashPeakCny);
        assertEquals("peak", flashPeakCny.window());
        assertEquals(0, new BigDecimal("0.008720").compareTo(flashPeakCny.total()));

        // deepseek-v4-pro USD off-peak: 18k*0.022/1M + 2k*0.66/1M + 500*1.98/1M = 0.000396 + 0.001320 + 0.000990 = 0.002706
        LlmCostPricing.CostBreakdown proOffUsd = LlmCostPricing.estimate("deepseek/deepseek-v4-pro", usage, null, "USD", offPeak);
        assertNotNull(proOffUsd);
        assertEquals("USD", proOffUsd.currency());
        assertEquals(0, new BigDecimal("0.002706").compareTo(proOffUsd.total()));

        // Legacy deepseek-chat V3.2 flat CNY: 18k*0.20/1M + 2k*2.00/1M + 500*3.00/1M = 0.003600 + 0.004000 + 0.001500 = 0.009100
        LlmCostPricing.CostBreakdown v3Flat = LlmCostPricing.estimate("deepseek-chat", usage, null, "CNY", peak);
        assertNotNull(v3Flat);
        assertEquals("flat", v3Flat.window());
        assertEquals(0, new BigDecimal("0.009100").compareTo(v3Flat.total()));

        // Direct provider-reported usage.cost wins over table estimation.
        LlmCostPricing.CostBreakdown reported = LlmCostPricing.estimate("deepseek-flash", usage,
                new BigDecimal("0.003210"), "USD", peak);
        assertNotNull(reported);
        assertEquals("provider", reported.source());
        assertEquals(0, new BigDecimal("0.003210").compareTo(reported.total()));

        // Unrecognized non-DeepSeek model returns null cost instead of inventing a price.
        assertNull(LlmCostPricing.estimate("gpt-unknown-custom", usage, null, "USD", peak));
    }

    @Test
    void parsesNestedDeepSeekUsageAndOpenAiReportedCost() throws Exception {
        JsonObject nested = JsonParser.parseString("""
                {
                  "prompt_tokens": 1200,
                  "prompt_tokens_details": {
                    "prompt_cache_hit_tokens": 1000,
                    "prompt_cache_miss_tokens": 200
                  },
                  "completion_tokens": 350,
                  "cost": 0.00125
                }
                """).getAsJsonObject();
        LlmClient.Usage u = ChatProtocol.parseUsage(nested);
        assertEquals(1200, u.prompt());
        assertEquals(350, u.completion());
        assertEquals(1000, u.cached());
        assertEquals(200, u.miss());
        assertEquals(0, new BigDecimal("0.00125").compareTo(ChatProtocol.parseReportedCost(nested)));

        String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":16931,\"prompt_cache_hit_tokens\":16256,"
                + "\"prompt_cache_miss_tokens\":675,\"completion_tokens\":312,"
                + "\"completion_tokens_details\":{\"reasoning_tokens\":180},\"cost\":0.00291}}\n\n"
                + "data: [DONE]\n\n";
        LlmClient.ChatResult res = new OpenAiChatProtocol().parseStream(
                new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), delta -> { });
        assertEquals(16931, res.usage().prompt());
        assertEquals(16256, res.usage().cached());
        assertEquals(675, res.usage().miss());
        assertEquals(312, res.usage().completion());
        assertEquals(180, res.diagnostics().reasoningTokens());
        assertEquals(0, new BigDecimal("0.00291").compareTo(res.reportedCost()));
    }

    @Test
    void officialDeepSeekHostDetectionAndBalanceReconciliation() throws Exception {
        assertTrue(EndpointUrls.isOfficialDeepSeekUrl("https://api.deepseek.com"));
        assertTrue(EndpointUrls.isOfficialDeepSeekUrl("https://api.deepseek.com/v1"));
        assertTrue(EndpointUrls.isOfficialDeepSeekUrl("https://api.deepseek.com/chat/completions#"));
        assertFalse(EndpointUrls.isOfficialDeepSeekUrl("https://relay.example.com/v1"));
        assertFalse(EndpointUrls.isOfficialDeepSeekUrl("https://api.openai.com/v1"));

        // Multi-currency parse picks active non-zero balance.
        DeepSeekBalanceClient.BalanceSnapshot usdSnap = DeepSeekBalanceClient.parseBalanceJson("""
                {
                  "is_available": true,
                  "balance_infos": [
                    {"currency": "CNY", "total_balance": "0.00", "granted_balance": "0.00", "topped_up_balance": "0.00"},
                    {"currency": "USD", "total_balance": "14.50", "granted_balance": "2.00", "topped_up_balance": "12.50"}
                  ]
                }
                """, 1000L);
        assertNotNull(usdSnap);
        assertEquals("USD", usdSnap.currency());
        assertEquals(0, new BigDecimal("14.50").compareTo(usdSnap.total()));

        // Real local HTTP test for baseline -> post-call delta and 401 auto-disable.
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> seenAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/user/balance", ex -> {
                seenAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
                int n = calls.incrementAndGet();
                String body = n == 1
                        ? "{\"is_available\":true,\"balance_infos\":[{\"currency\":\"CNY\",\"total_balance\":\"100.00\",\"granted_balance\":\"0.00\",\"topped_up_balance\":\"100.00\"}]}"
                        : "{\"is_available\":true,\"balance_infos\":[{\"currency\":\"CNY\",\"total_balance\":\"99.82\",\"granted_balance\":\"0.00\",\"topped_up_balance\":\"99.82\"}]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, bytes.length);
                ex.getResponseBody().write(bytes);
                ex.close();
            });
            server.start();

            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/user/balance";
            DeepSeekBalanceClient client = new DeepSeekBalanceClient(HttpClient.newHttpClient(), s -> url, false);
            ProviderSpec spec = new ProviderSpec("deepseek", "sk-test-secret", "https://api.deepseek.com",
                    "deepseek-flash", 0.7, 4096, "", ChatProtocol.OPENAI_CHAT);

            DeepSeekBalanceClient.BalanceSnapshot first = client.fetchNow(spec, "session-start", 0, null, null);
            assertNotNull(first);
            assertEquals("Bearer sk-test-secret", seenAuth.get());
            assertEquals("CNY", client.knownCurrency(spec));

            DeepSeekBalanceClient.BalanceSnapshot second = client.fetchNow(spec, "post-call", 5, "CNY", new BigDecimal("0.175"));
            assertNotNull(second);
            DeepSeekBalanceClient.BalanceDelta delta = client.latestDelta(spec);
            assertNotNull(delta);
            assertEquals(0, new BigDecimal("100.00").compareTo(delta.startTotal()));
            assertEquals(0, new BigDecimal("99.82").compareTo(delta.currentTotal()));
            assertEquals(0, new BigDecimal("0.18").compareTo(delta.spent()));

            // Tracker integrates discovered currency, nested scopes, per-scene totals, and balance delta.
            LlmUsageTracker tracker = new LlmUsageTracker(client);
            Instant offPeak = ZonedDateTime.parse("2026-11-23T22:00:00+08:00").toInstant();
            String chatLine;
            String compactLine;
            String resumedChatLine;
            try (var outer = LlmUsageTracker.scope("chat", 2)) {
                chatLine = tracker.recordAt(spec, new LlmClient.Usage(20_000, 500, 18_000, 2_000),
                        new ResponseDiagnostics(ResponseDiagnostics.StopReason.STOP, 20_000, 500, 180),
                        null, 1420L, false, offPeak);
                try (var inner = LlmUsageTracker.scope("compaction", 1)) {
                    compactLine = tracker.recordAt(spec, new LlmClient.Usage(4_000, 300, -1, -1),
                            ResponseDiagnostics.UNKNOWN, null, 800L, false, offPeak);
                }
                resumedChatLine = tracker.recordAt(spec, new LlmClient.Usage(10_000, 200, 9_000, 1_000),
                        new ResponseDiagnostics(ResponseDiagnostics.StopReason.STOP, 10_000, 200, 90),
                        null, 900L, true, offPeak);
            }

            assertTrue(chatLine.contains("scene=chat round=2 model=deepseek-flash forced=false"));
            assertTrue(chatLine.contains("in=20000 hit=18000 miss=2000 hit_rate=90.0% out=500 reasoning=180 total=20500"));
            assertTrue(chatLine.contains("cost=CNY 0.004360"));
            assertTrue(compactLine.contains("scene=compaction round=1"));
            assertTrue(compactLine.contains("hit=n/a miss=n/a hit_rate=n/a"));
            assertTrue(compactLine.contains("cache_assumed_miss"));
            assertTrue(resumedChatLine.contains("scene=chat round=2"));
            assertTrue(resumedChatLine.contains("forced=true"));

            String summary = tracker.logSummary("world-logout");
            assertNotNull(summary);
            assertTrue(summary.contains("llm-usage-summary trigger=world-logout calls=3"));
            assertTrue(summary.contains("in=34000"));
            assertTrue(summary.contains("out=1000 reasoning=270"));
            assertTrue(summary.contains("balance currency=CNY start=100.00 now=99.82 delta=0.18"));
            assertTrue(summary.contains("by_scene: chat(calls=2"));
            assertTrue(summary.contains("compaction(calls=1"));
            // Second summary with no new calls is deduplicated.
            assertNull(tracker.logSummary("jvm-shutdown"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void midSessionTopUpTracksNetSpendAccuratelyInsteadOfNegativeDelta() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/user/balance", ex -> {
                int n = calls.incrementAndGet();
                String total = switch (n) {
                    case 1 -> "1.80";
                    case 2 -> "11.80"; // +10.00 mid-session top-up
                    default -> "11.19"; // 0.61 net spent
                };
                String body = "{\"is_available\":true,\"balance_infos\":[{\"currency\":\"CNY\",\"total_balance\":\""
                        + total + "\",\"granted_balance\":\"0.00\",\"topped_up_balance\":\"" + total + "\"}]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, bytes.length);
                ex.getResponseBody().write(bytes);
                ex.close();
            });
            server.start();

            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/user/balance";
            DeepSeekBalanceClient client = new DeepSeekBalanceClient(HttpClient.newHttpClient(), s -> url, false);
            ProviderSpec spec = new ProviderSpec("deepseek", "sk-topup-secret", "https://api.deepseek.com",
                    "deepseek-flash", 0.7, 4096, "", ChatProtocol.OPENAI_CHAT);

            assertNotNull(client.fetchNow(spec, "session-start", 0, null, null));
            assertNotNull(client.fetchNow(spec, "post-call", 10, "CNY", new BigDecimal("0.17")));
            assertNotNull(client.fetchNow(spec, "post-call", 90, "CNY", new BigDecimal("0.677")));

            DeepSeekBalanceClient.BalanceDelta delta = client.latestDelta(spec);
            assertNotNull(delta);
            assertEquals(0, new BigDecimal("1.80").compareTo(delta.startTotal()));
            assertEquals(0, new BigDecimal("10.00").compareTo(delta.toppedUpDuringSession()));
            assertEquals(0, new BigDecimal("11.19").compareTo(delta.currentTotal()));
            assertEquals(0, new BigDecimal("0.61").compareTo(delta.spent()));

            LlmUsageTracker tracker = new LlmUsageTracker(client);
            tracker.recordAt(spec, new LlmClient.Usage(10_000, 200, 9_000, 1_000),
                    ResponseDiagnostics.UNKNOWN, null, 500L, false,
                    ZonedDateTime.parse("2026-11-23T22:00:00+08:00").toInstant());
            String summary = tracker.logSummary("world-logout");
            assertNotNull(summary);
            assertTrue(summary.contains("start=1.80 top_up=+10.00 now=11.19 delta=0.61"), summary);
        } finally {
            server.stop(0);
        }
    }
}
