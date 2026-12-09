package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolCompatibilityAndUrlTest {

    private static ProviderSpec spec(String protocol, String baseUrl, String model) {
        return new ProviderSpec("custom", "test-key", baseUrl, model, 0.7, 4096, "", protocol);
    }

    private static ProviderSpec spec(String protocol, String baseUrl, String model, String reasoningEffort) {
        return new ProviderSpec("custom", "test-key", baseUrl, model, 0.7, 4096, "", protocol, reasoningEffort);
    }

    private static JsonObject sys(String text) {
        JsonObject o = new JsonObject();
        o.addProperty("role", "system");
        o.addProperty("content", text);
        return o;
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static ByteArrayInputStream sseRaw(String raw) {
        return new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8));
    }

    // ---- 1. EndpointUrls & Protocol URL Normalization ----------------------

    @Test
    void stripsPastedTailsAndAddsV1ForRelaysWhilePreservingDeepSeek() {
        OpenAiChatProtocol chat = new OpenAiChatProtocol();
        OpenAiResponsesProtocol responses = new OpenAiResponsesProtocol();
        AnthropicMessagesProtocol anthropic = new AnthropicMessagesProtocol();

        // Pasted /v1/messages on openai_chat
        assertEquals("https://api.robinsonai.shop/v1/chat/completions",
                chat.chatEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://api.robinsonai.shop/v1/messages", "gpt-4o")));
        assertEquals("https://api.robinsonai.shop/v1/models",
                chat.modelsEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://api.robinsonai.shop/v1/chat/completions", "gpt-4o")));

        // Bare domain on relay -> /v1 appended
        assertEquals("https://api.robinsonai.shop/v1/chat/completions",
                chat.chatEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://api.robinsonai.shop", "gpt-4o")));
        assertEquals("https://api.robinsonai.shop/v1/responses",
                responses.chatEndpoint(spec(ChatProtocol.OPENAI_RESPONSES, "https://api.robinsonai.shop", "gpt-4o")));
        assertEquals("https://api.robinsonai.shop/v1/messages",
                anthropic.chatEndpoint(spec(ChatProtocol.ANTHROPIC_MESSAGES, "https://api.robinsonai.shop", "claude-sonnet-4-5")));
        assertEquals("http://127.0.0.1:3000/v1/models",
                chat.modelsEndpoint(spec(ChatProtocol.OPENAI_CHAT, "http://127.0.0.1:3000", "m")));

        // DeepSeek bare domain preserved
        assertEquals("https://api.deepseek.com/chat/completions",
                chat.chatEndpoint(ProviderSpec.defaults("deepseek")));
        assertEquals("https://api.deepseek.com/models",
                chat.modelsEndpoint(ProviderSpec.defaults("deepseek")));

        // Existing versioned paths preserved
        assertEquals("https://openrouter.ai/api/v1/chat/completions",
                chat.chatEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://openrouter.ai/api/v1", "m")));
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                chat.chatEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://generativelanguage.googleapis.com/v1beta/openai", "m")));

        // Trailing /v1beta (non-openai) replaced with /v1 for non-Gemini protocols
        assertEquals("https://api.robinsonai.shop/v1/chat/completions",
                chat.chatEndpoint(spec(ChatProtocol.OPENAI_CHAT, "https://api.robinsonai.shop/v1beta", "gpt-4o")));
    }

    @Test
    void literalHashEscapeHatchUsesExactChatEndpointAndDerivesModels() {
        OpenAiChatProtocol chat = new OpenAiChatProtocol();
        GeminiProtocol gemini = new GeminiProtocol();

        ProviderSpec exact = spec(ChatProtocol.OPENAI_CHAT, "https://proxy.example.com/custom/v2/chat/completions#", "m");
        assertEquals("https://proxy.example.com/custom/v2/chat/completions", chat.chatEndpoint(exact));
        assertEquals("https://proxy.example.com/custom/v2/models", chat.modelsEndpoint(exact));

        ProviderSpec exactSlash = spec(ChatProtocol.OPENAI_CHAT, "https://proxy.example.com/v9/invoke#", "m");
        assertEquals("https://proxy.example.com/v9/invoke", chat.chatEndpoint(exactSlash));
        assertEquals("https://proxy.example.com/v9/invoke/models", chat.modelsEndpoint(exactSlash));

        ProviderSpec geminiExact = spec(ChatProtocol.GEMINI,
                "https://proxy.example.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse#",
                "gemini-2.5-flash");
        assertEquals("https://proxy.example.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
                gemini.chatEndpoint(geminiExact));
        assertEquals("https://proxy.example.com/v1beta/models", gemini.modelsEndpoint(geminiExact));
    }

    @Test
    void geminiV1Returns404FallsBackToV1BetaAndCachesInClientAndCatalog() throws Exception {
        AtomicInteger v1ChatHits = new AtomicInteger();
        AtomicInteger v1BetaChatHits = new AtomicInteger();
        AtomicInteger v1CatalogHits = new AtomicInteger();
        AtomicInteger v1BetaCatalogHits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.contains(":streamGenerateContent")) v1ChatHits.incrementAndGet();
            else v1CatalogHits.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.createContext("/v1beta/models", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.contains(":streamGenerateContent")) {
                v1BetaChatHits.incrementAndGet();
                byte[] sse = ("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, sse.length);
                exchange.getResponseBody().write(sse);
            } else {
                v1BetaCatalogHits.incrementAndGet();
                byte[] json = ("{\"models\":[{\"name\":\"models/gemini-2.5-flash\",\"supportedGenerationMethods\":[\"generateContent\"]}]}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, json.length);
                exchange.getResponseBody().write(json);
            }
            exchange.close();
        });
        server.start();
        try {
            String v1Base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            ProviderSpec s = spec(ChatProtocol.GEMINI, v1Base, "gemini-2.5-flash");

            LlmClient client = new LlmClient();
            LlmClient.ChatResult res = client.chat(s, List.of(LlmClient.userMsg("hi")), List.of(), null);
            assertEquals("ok", res.content());
            assertEquals(1, v1ChatHits.get());
            assertEquals(1, v1BetaChatHits.get());

            // Second chat call goes straight to /v1beta without hitting /v1
            LlmClient.ChatResult res2 = client.chat(s, List.of(LlmClient.userMsg("hi2")), List.of(), null);
            assertEquals("ok", res2.content());
            assertEquals(1, v1ChatHits.get(), "cached /v1beta fallback should skip /v1");
            assertEquals(2, v1BetaChatHits.get());

            // ModelCatalog also uses /v1beta directly (or falls back on 404)
            ModelCatalog.FetchResult cat = ModelCatalog.fetch(s);
            assertTrue(cat.isOk(), cat.message());
            assertEquals("gemini-2.5-flash", cat.models().get(0).id);
            assertEquals(1, v1BetaCatalogHits.get());
        } finally {
            server.stop(0);
        }
    }

    // ---- 2. TurnSequence Normalization -------------------------------------

    @Test
    void turnSequenceNormalizesLeadingAssistantAndConsecutiveAssistantToolCallsWithoutMutation() {
        JsonObject leadCall = LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("c1", "speak", "{\"text\":\"hi\"}")));
        JsonObject toolRes = LlmClient.toolMsg("c1", "spoken");
        List<JsonObject> original = List.of(sys("be nice"), leadCall, toolRes);

        List<JsonObject> normalized = TurnSequence.normalizeForWire(original);
        assertEquals(3, original.size(), "caller list must not be mutated");
        assertEquals(4, normalized.size());
        assertEquals("system", normalized.get(0).get("role").getAsString());
        assertEquals("user", normalized.get(1).get("role").getAsString());
        assertEquals("（系统连接已建立）", normalized.get(1).get("content").getAsString());
        assertEquals("assistant", normalized.get(2).get("role").getAsString());
        assertEquals("tool", normalized.get(3).get("role").getAsString());

        // Consecutive assistant -> assistant(tool_calls)
        List<JsonObject> consecutive = List.of(
                sys("sys"),
                LlmClient.userMsg("hello"),
                LlmClient.assistantMsg("thinking aloud"),
                LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("c2", "speak", "{}"))),
                LlmClient.toolMsg("c2", "ok")
        );
        List<JsonObject> norm2 = TurnSequence.normalizeForWire(consecutive);
        assertEquals(6, norm2.size());
        assertEquals("user", norm2.get(3).get("role").getAsString());
        assertEquals("（继续）", norm2.get(3).get("content").getAsString());
        assertEquals("assistant", norm2.get(4).get("role").getAsString());

        // Verify GeminiProtocol.buildBody succeeds on leading unprompted assistant(tool_calls)
        JsonObject geminiBody = new GeminiProtocol().buildBody(
                spec(ChatProtocol.GEMINI, "https://example.invalid", "gemini-2.5-flash"), original, List.of());
        JsonArray contents = geminiBody.getAsJsonArray("contents");
        assertEquals("user", contents.get(0).getAsJsonObject().get("role").getAsString());
    }

    // ---- 3. OpenAI Chat & Responses Compliance + Self-Healing --------------

    @Test
    void openAiChatUsesMaxCompletionTokensOmitsTempAndIncludesStreamOptions() {
        OpenAiChatProtocol chat = new OpenAiChatProtocol();
        JsonObject gpt5 = chat.buildBody(
                spec(ChatProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "gpt-5.2"),
                List.of(LlmClient.userMsg("hi")), List.of());
        assertTrue(gpt5.has("max_completion_tokens"));
        assertFalse(gpt5.has("max_tokens"));
        assertFalse(gpt5.has("temperature"));
        assertTrue(gpt5.getAsJsonObject("stream_options").get("include_usage").getAsBoolean());

        JsonObject o3Off = chat.buildBody(
                spec(ChatProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "openai/o3-mini", ProviderSpec.REASONING_OFF),
                List.of(LlmClient.userMsg("hi")), List.of());
        assertTrue(o3Off.has("max_completion_tokens"));
        assertTrue(o3Off.has("temperature"), "REASONING_OFF keeps temperature");
    }

    @Test
    void openAiChatAndResponsesStreamErrorsThrowResponseException() {
        OpenAiChatProtocol chat = new OpenAiChatProtocol();
        assertThrows(LlmClient.ResponseException.class, () -> chat.parseStream(
                sseRaw("data: {\"error\":{\"message\":\"upstream overloaded\"}}\n\n"), null));

        OpenAiResponsesProtocol responses = new OpenAiResponsesProtocol();
        assertThrows(LlmClient.ResponseException.class, () -> responses.parseStream(
                sseRaw("data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"message\":\"rate limit\"}}}\n\n"), null));
        assertThrows(LlmClient.ResponseException.class, () -> responses.parseStream(
                sseRaw("data: {\"type\":\"error\",\"error\":{\"message\":\"bad request\"}}\n\n"), null));
    }

    @Test
    void openAiResponsesHandlesOutputItemDoneAndReasoningDeltas() throws Exception {
        OpenAiResponsesProtocol responses = new OpenAiResponsesProtocol();
        String sse = "data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"step 1 \"}\n\n"
                + "data: {\"type\":\"response.reasoning_text.delta\",\"delta\":\"step 2\"}\n\n"
                + "data: {\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"final answer\"}]}}\n\n"
                + "data: {\"type\":\"response.output_item.done\",\"output_index\":1,\"item\":{\"type\":\"function_call\",\"call_id\":\"call_99\",\"name\":\"speak\",\"arguments\":\"{\\\"text\\\":\\\"hi\\\"}\"}}\n\n"
                + "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}}\n\n";
        List<String> chunks = new ArrayList<>();
        LlmClient.ChatResult res = responses.parseStream(sseRaw(sse), chunks::add);
        assertEquals("final answer", res.content());
        assertEquals(List.of("final answer"), chunks);
        assertEquals("step 1 step 2", res.reasoning());
        assertEquals(1, res.toolCalls().size());
        assertEquals("call_99", res.toolCalls().get(0).id());
        assertEquals("speak", res.toolCalls().get(0).name());
        assertEquals("{\"text\":\"hi\"}", res.toolCalls().get(0).arguments());
    }

    // ---- 4. Anthropic Messages Compliance & Relay 401 Fallback -------------

    @Test
    void anthropicMergesConsecutiveUserToolResultsFirstAndPassesThinkingSignature() throws Exception {
        AnthropicMessagesProtocol anthropic = new AnthropicMessagesProtocol();

        // Parse stream with thinking + signature + tool_use
        String sse = "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10}}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"let me think\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig_xyz\"}}\n\n"
                + "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"speak\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"text\\\":\\\"yo\\\"}\"}}\n\n"
                + "data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":12}}\n\n";
        LlmClient.ChatResult parsed = anthropic.parseStream(sseRaw(sse), null);
        assertEquals("let me think", parsed.reasoning());
        assertEquals(1, parsed.toolCalls().size());

        // SSE error throws ResponseException
        assertThrows(LlmClient.ResponseException.class, () -> anthropic.parseStream(
                sseRaw("data: {\"type\":\"error\",\"error\":{\"message\":\"overloaded_error\"}}\n\n"), null));

        // Build next turn with thinking + tool_use + tool_result + user text
        List<JsonObject> msgs = List.of(
                LlmClient.userMsg("first"),
                LlmClient.assistantMsgWithTools("", parsed.toolCalls()),
                LlmClient.toolMsg("tu_1", "done"),
                LlmClient.userMsg("second")
        );
        ProviderSpec thinkingSpec = spec(ChatProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1",
                "claude-sonnet-4-5", ProviderSpec.REASONING_LOW);
        JsonObject body = anthropic.buildBody(thinkingSpec, msgs, List.of());
        assertFalse(body.has("temperature"), "thinking mode must omit temperature");

        JsonArray outMsgs = body.getAsJsonArray("messages");
        assertEquals(3, outMsgs.size(), "consecutive tool_result and user must merge into one user message");
        JsonObject assistant = outMsgs.get(1).getAsJsonObject();
        JsonArray aBlocks = assistant.getAsJsonArray("content");
        assertEquals("thinking", aBlocks.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("let me think", aBlocks.get(0).getAsJsonObject().get("thinking").getAsString());
        assertEquals("sig_xyz", aBlocks.get(0).getAsJsonObject().get("signature").getAsString());
        assertEquals("tool_use", aBlocks.get(1).getAsJsonObject().get("type").getAsString());

        JsonObject mergedUser = outMsgs.get(2).getAsJsonObject();
        assertEquals("user", mergedUser.get("role").getAsString());
        JsonArray uBlocks = mergedUser.getAsJsonArray("content");
        assertEquals(2, uBlocks.size());
        assertEquals("tool_result", uBlocks.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("text", uBlocks.get(1).getAsJsonObject().get("type").getAsString());
    }

    @Test
    void anthropicRelay401FallsBackToBearerAuth() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            hits.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if ("Bearer relay-key".equals(auth)) {
                byte[] sse = "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"relay-ok\"}}\n\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}\n\n"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, sse.length);
                exchange.getResponseBody().write(sse);
            } else {
                exchange.sendResponseHeaders(401, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            ProviderSpec s = new ProviderSpec("custom", "relay-key",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "claude-sonnet-4-5", 0.7, 4096, "", ChatProtocol.ANTHROPIC_MESSAGES);
            LlmClient client = new LlmClient();
            LlmClient.ChatResult res = client.chat(s, List.of(LlmClient.userMsg("hi")), List.of(), null);
            assertEquals("relay-ok", res.content());
            assertEquals(2, hits.get());
        } finally {
            server.stop(0);
        }
    }

    // ---- 5. Gemini Foreign Unsigned History & Gemini-4 Thinking ----------

    @Test
    void geminiDegradesUnsignedForeignToolCallsAndSupportsGemini4Thinking() {
        GeminiProtocol gemini = new GeminiProtocol();
        List<JsonObject> history = List.of(
                LlmClient.userMsg("hi"),
                LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("foreign-1", "speak", "{\"text\":\"yo\"}"))),
                LlmClient.toolMsg("foreign-1", "spoken"),
                LlmClient.userMsg("next")
        );
        ProviderSpec g4 = spec(ChatProtocol.GEMINI, "https://example.invalid", "gemini-4-flash", ProviderSpec.REASONING_MEDIUM);
        JsonObject body = gemini.buildBody(g4, history, List.of());
        assertEquals("MEDIUM", body.getAsJsonObject("generationConfig")
                .getAsJsonObject("thinkingConfig").get("thinkingLevel").getAsString());
        String serialized = body.getAsJsonArray("contents").toString();
        assertFalse(serialized.contains("functionCall"), "unsigned foreign tool calls must degrade to text parts");
        assertFalse(serialized.contains("functionResponse"), "unsigned foreign tool results must degrade to text parts");
    }

    // ---- 6. LlmClient HTTP 400 Self-Healing --------------------------------

    @Test
    void llmClientSelfHealsHttp400TemperatureMaxCompletionTokensAndStreamOptions() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<JsonObject> lastBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int n = attempts.incrementAndGet();
            String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = parse(raw);
            lastBody.set(req);
            if (req.has("temperature")) {
                byte[] err = "{\"error\":{\"message\":\"claude-sonnet-5-5 does not support non-default temperature\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, err.length);
                exchange.getResponseBody().write(err);
            } else if (req.has("max_tokens")) {
                byte[] err = "{\"error\":{\"message\":\"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, err.length);
                exchange.getResponseBody().write(err);
            } else if (req.has("stream_options")) {
                byte[] err = "{\"error\":{\"message\":\"Unknown parameter: stream_options\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, err.length);
                exchange.getResponseBody().write(err);
            } else {
                byte[] ok = "data: {\"choices\":[{\"delta\":{\"content\":\"healed\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
            }
            exchange.close();
        });
        server.start();
        try {
            ProviderSpec s = spec(ChatProtocol.OPENAI_CHAT,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "self-heal-model");
            LlmClient client = new LlmClient();
            LlmClient.ChatResult res = client.chat(s, List.of(LlmClient.userMsg("hi")), List.of(), null);
            assertEquals("healed", res.content());
            assertEquals(4, attempts.get());
            assertFalse(lastBody.get().has("temperature"));
            assertFalse(lastBody.get().has("max_tokens"));
            assertTrue(lastBody.get().has("max_completion_tokens"));
            assertFalse(lastBody.get().has("stream_options"));

            // Second call uses cached healing flags immediately (1 attempt)
            LlmClient.ChatResult res2 = client.chat(s, List.of(LlmClient.userMsg("hi2")), List.of(), null);
            assertEquals("healed", res2.content());
            assertEquals(5, attempts.get());
        } finally {
            server.stop(0);
        }
    }
}
