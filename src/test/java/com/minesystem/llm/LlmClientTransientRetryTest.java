package com.minesystem.llm;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LlmClientTransientRetryTest {

    private static final String OPENAI_OK_SSE =
            "data: {\"choices\":[{\"delta\":{\"content\":\"recovered\"},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n";

    private static final String GEMINI_OK_SSE =
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"gemini ok\"}]},\"finishReason\":\"STOP\"}]}\n\n";

    private static LlmClient fastRetryClient(long... delaysMs) {
        return new LlmClient() {
            @Override
            long[] transientRetryDelaysMs() {
                return delaysMs;
            }
        };
    }

    private static ProviderSpec openAiSpec(int port) {
        return new ProviderSpec("custom", "test-key", "http://127.0.0.1:" + port + "/v1",
                "gpt-4o", 0.7, 256, "", ChatProtocol.OPENAI_CHAT);
    }

    private static ProviderSpec geminiSpec(int port) {
        return new ProviderSpec("custom", "test-key", "http://127.0.0.1:" + port + "/v1beta",
                "gemini-2.5-flash", 0.7, 256, "", ChatProtocol.GEMINI);
    }

    @Test
    void defaultScheduleOnlyRetries502And503And504() {
        assertArrayEquals(new long[]{1000L, 2500L}, LlmClient.TRANSIENT_RETRY_DELAYS_MS);
        assertTrue(LlmClient.isTransientGatewayStatus(502));
        assertTrue(LlmClient.isTransientGatewayStatus(503));
        assertTrue(LlmClient.isTransientGatewayStatus(504));
        assertFalse(LlmClient.isTransientGatewayStatus(200));
        assertFalse(LlmClient.isTransientGatewayStatus(400));
        assertFalse(LlmClient.isTransientGatewayStatus(401));
        assertFalse(LlmClient.isTransientGatewayStatus(429));
        assertFalse(LlmClient.isTransientGatewayStatus(500));
    }

    @Test
    void recoversFromTransient502And503OnOpenAiAnd504OnGemini() throws Exception {
        AtomicInteger openAiHits = new AtomicInteger();
        AtomicInteger geminiHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int attempt = openAiHits.incrementAndGet();
            if (attempt == 1) {
                byte[] err = "{\"error\":{\"message\":\"Model service temporarily unavailable\",\"type\":\"upstream_error\"}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(502, err.length);
                exchange.getResponseBody().write(err);
            } else if (attempt == 2) {
                byte[] err = "{\"error\":{\"message\":\"overloaded\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, err.length);
                exchange.getResponseBody().write(err);
            } else {
                byte[] ok = OPENAI_OK_SSE.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.createContext("/v1beta/models/", exchange -> {
            int attempt = geminiHits.incrementAndGet();
            if (attempt == 1) {
                byte[] err = "{\"error\":{\"code\":504,\"message\":\"gateway timeout\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(504, err.length);
                exchange.getResponseBody().write(err);
            } else {
                byte[] ok = GEMINI_OK_SSE.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            LlmClient client = fastRetryClient(10L, 15L);

            StringBuilder openAiStreamed = new StringBuilder();
            LlmClient.ChatResult openAiResult = client.chat(
                    openAiSpec(port), List.of(LlmClient.userMsg("hi")), List.of(), openAiStreamed::append);
            assertEquals("recovered", openAiResult.content());
            assertEquals("recovered", openAiStreamed.toString());
            assertEquals(3, openAiHits.get(), "502 + 503 + 200 takes 3 total attempts");

            StringBuilder geminiStreamed = new StringBuilder();
            LlmClient.ChatResult geminiResult = client.chat(
                    geminiSpec(port), List.of(LlmClient.userMsg("hi")), List.of(), geminiStreamed::append);
            assertEquals("gemini ok", geminiResult.content());
            assertEquals("gemini ok", geminiStreamed.toString());
            assertEquals(2, geminiHits.get(), "504 + 200 takes 2 total attempts");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void exhaustsRetriesAndSurfacesOriginal502Error() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            byte[] err = "{\"error\":{\"message\":\"Model service temporarily unavailable\",\"type\":\"upstream_error\"}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(502, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
        });
        server.start();
        try {
            LlmClient client = fastRetryClient(5L, 10L);
            IOException ex = assertThrows(IOException.class, () ->
                    client.chat(openAiSpec(server.getAddress().getPort()),
                            List.of(LlmClient.userMsg("hi")), List.of(), chunk -> { }));
            assertTrue(ex.getMessage().startsWith("HTTP 502 from LLM"), ex.getMessage());
            assertTrue(ex.getMessage().contains("upstream_error"), ex.getMessage());
            assertEquals(3, hits.get(), "initial request plus 2 retries = 3 attempts");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotRetryNonTransient401Or429Or500() throws Exception {
        for (int status : new int[]{401, 429, 500}) {
            AtomicInteger hits = new AtomicInteger();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                hits.incrementAndGet();
                byte[] err = ("{\"error\":\"status-" + status + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, err.length);
                exchange.getResponseBody().write(err);
                exchange.close();
            });
            server.start();
            try {
                LlmClient client = fastRetryClient(5L, 10L);
                IOException ex = assertThrows(IOException.class, () ->
                        client.chat(openAiSpec(server.getAddress().getPort()),
                                List.of(LlmClient.userMsg("hi")), List.of(), chunk -> { }));
                assertTrue(ex.getMessage().startsWith("HTTP " + status + " from LLM"), ex.getMessage());
                assertEquals(1, hits.get(), "HTTP " + status + " must not be retried");
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    void cancelDuringRetryBackoffAbortsImmediatelyWithoutSecondAttempt() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        CountDownLatch firstHit = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            byte[] err = "{\"error\":\"upstream_error\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(502, err.length);
            exchange.getResponseBody().write(err);
            exchange.close();
            firstHit.countDown();
        });
        server.start();
        try {
            LlmClient client = fastRetryClient(5000L, 5000L);
            Thread canceller = new Thread(() -> {
                try {
                    if (firstHit.await(3, TimeUnit.SECONDS)) {
                        Thread.sleep(50L);
                        client.cancel();
                    }
                } catch (InterruptedException ignored) {
                }
            });
            canceller.start();
            long start = System.nanoTime();
            assertThrows(LlmClient.CancelledException.class, () ->
                    client.chat(openAiSpec(server.getAddress().getPort()),
                            List.of(LlmClient.userMsg("hi")), List.of(), chunk -> { }));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            canceller.join(2000L);
            assertEquals(1, hits.get(), "cancelled backoff must not issue a second request");
            assertTrue(elapsedMs < 1500L, "cancel should wake retry backoff promptly, took " + elapsedMs + "ms");
        } finally {
            server.stop(0);
        }
    }
}
