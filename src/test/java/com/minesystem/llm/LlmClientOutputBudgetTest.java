package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LlmClientOutputBudgetTest {
    private static final int FLOOR = 16_384;

    private static ProviderSpec spec(String protocol, String extraJson) {
        return new ProviderSpec("fixture", "", "http://127.0.0.1:1/v1", "fixture-model", 0.7, 4096,
                extraJson, protocol);
    }


    private static JsonObject body(LlmClient client, ProviderSpec spec) {
        return client.buildRequestBody(spec, List.of(), List.of());
    }

    private static int outputLimit(String protocol, JsonObject body) {
        return switch (protocol) {
            case ChatProtocol.OPENAI_CHAT -> body.get(body.has("max_completion_tokens")
                    ? "max_completion_tokens" : "max_tokens").getAsInt();
            case ChatProtocol.OPENAI_RESPONSES -> body.get("max_output_tokens").getAsInt();
            case ChatProtocol.ANTHROPIC_MESSAGES -> body.get("max_tokens").getAsInt();
            case ChatProtocol.GEMINI -> body.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt();
            default -> throw new IllegalArgumentException("unknown fixture protocol");
        };
    }

    @Test
    void disabledFloorPreservesExtraOverridesDualFieldsAndMalformedValues() {
        LlmClient client = new LlmClient();
        JsonObject overridden = body(client, spec(ChatProtocol.OPENAI_CHAT, "{\"max_tokens\":7}"));
        assertEquals(7, overridden.get("max_tokens").getAsInt());

        JsonObject dual = body(client, spec(ChatProtocol.OPENAI_CHAT,
                "{\"max_tokens\":7,\"max_completion_tokens\":8}"));
        assertEquals(7, dual.get("max_tokens").getAsInt());
        assertEquals(8, dual.get("max_completion_tokens").getAsInt());

        JsonObject malformed = body(client, spec(ChatProtocol.OPENAI_CHAT,
                "{\"max_tokens\":\"bad\",\"max_completion_tokens\":null}"));
        assertEquals("bad", malformed.get("max_tokens").getAsString());
        assertTrue(malformed.get("max_completion_tokens").isJsonNull());
    }

    @Test
    void raisesDefaultAndExtraOverriddenLimitsOnAllFourProtocols() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);
        List<String> protocols = List.of(ChatProtocol.OPENAI_CHAT, ChatProtocol.OPENAI_RESPONSES,
                ChatProtocol.ANTHROPIC_MESSAGES, ChatProtocol.GEMINI);
        List<String> lowOverrides = List.of(
                "{\"max_tokens\":3}",
                "{\"max_output_tokens\":3}",
                "{\"max_tokens\":3}",
                "{\"generationConfig\":{\"maxOutputTokens\":3}}");

        for (int i = 0; i < protocols.size(); i++) {
            String protocol = protocols.get(i);
            assertEquals(FLOOR, outputLimit(protocol, body(client, spec(protocol, ""))), protocol + " default");
            assertEquals(FLOOR, outputLimit(protocol, body(client, spec(protocol, lowOverrides.get(i)))),
                    protocol + " extraJson override");
        }
    }

    @Test
    void retainsLargerValidLimitsFromEveryProtocolAndExtraJson() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);
        List<String> protocols = List.of(ChatProtocol.OPENAI_CHAT, ChatProtocol.OPENAI_RESPONSES,
                ChatProtocol.ANTHROPIC_MESSAGES, ChatProtocol.GEMINI);
        List<String> extras = List.of(
                "{\"max_tokens\":20000}",
                "{\"max_output_tokens\":20000}",
                "{\"max_tokens\":20000}",
                "{\"generationConfig\":{\"maxOutputTokens\":20000}}");
        for (int i = 0; i < protocols.size(); i++) {
            assertEquals(20000, outputLimit(protocols.get(i), body(client, spec(protocols.get(i), extras.get(i)))),
                    protocols.get(i));
        }
    }

    @Test
    void malformedNullFractionalNonpositiveAndOverflowLimitsCannotDefeatFloor() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);
        assertEquals(FLOOR, outputLimit(ChatProtocol.OPENAI_CHAT,
                body(client, spec(ChatProtocol.OPENAI_CHAT, "{\"max_tokens\":\"bad\"}"))));
        assertEquals(FLOOR, outputLimit(ChatProtocol.OPENAI_CHAT,
                body(client, spec(ChatProtocol.OPENAI_CHAT,
                        "{\"max_tokens\":0,\"max_completion_tokens\":-1}"))));
        assertEquals(FLOOR, outputLimit(ChatProtocol.OPENAI_RESPONSES,
                body(client, spec(ChatProtocol.OPENAI_RESPONSES, "{\"max_output_tokens\":null}"))));
        assertEquals(FLOOR, outputLimit(ChatProtocol.ANTHROPIC_MESSAGES,
                body(client, spec(ChatProtocol.ANTHROPIC_MESSAGES, "{\"max_tokens\":1.5}"))));
        assertEquals(FLOOR, outputLimit(ChatProtocol.GEMINI,
                body(client, spec(ChatProtocol.GEMINI,
                        "{\"generationConfig\":{\"maxOutputTokens\":2147483648}}"))));
    }

    @Test
    void chatNormalizesModernAndDualLimitsOnlyWhenFloorIsEnabled() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);

        JsonObject modern = body(client, spec(ChatProtocol.OPENAI_CHAT,
                "{\"max_completion_tokens\":17000}"));
        assertEquals(17000, modern.get("max_completion_tokens").getAsInt());
        assertFalse(modern.has("max_tokens"));

        JsonObject dual = body(client, spec(ChatProtocol.OPENAI_CHAT,
                "{\"max_tokens\":19000,\"max_completion_tokens\":18000}"));
        assertEquals(19000, dual.get("max_completion_tokens").getAsInt());
        assertFalse(dual.has("max_tokens"));

        JsonObject invalidModern = body(client, spec(ChatProtocol.OPENAI_CHAT,
                "{\"max_tokens\":20000,\"max_completion_tokens\":\"bad\"}"));
        assertEquals(20000, invalidModern.get("max_completion_tokens").getAsInt());
        assertFalse(invalidModern.has("max_tokens"));
    }

    @Test
    void geminiPreservesOtherGenerationConfigFieldsAndRecreatesNonObjects() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);
        JsonObject config = body(client, spec(ChatProtocol.GEMINI,
                "{\"generationConfig\":{\"maxOutputTokens\":4,\"topP\":0.25,\"stopSequences\":[\"STOP\"]}}"))
                .getAsJsonObject("generationConfig");
        assertEquals(FLOOR, config.get("maxOutputTokens").getAsInt());
        assertEquals(0.25, config.get("topP").getAsDouble(), 0.000001);
        assertEquals("STOP", config.getAsJsonArray("stopSequences").get(0).getAsString());

        for (String malformedConfig : List.of("null", "7", "\"bad\"", "{}")) {
            JsonObject repaired = body(client, spec(ChatProtocol.GEMINI,
                    "{\"generationConfig\":" + malformedConfig + "}"));
            JsonObject repairedConfig = repaired.getAsJsonObject("generationConfig");
            assertEquals(FLOOR, repairedConfig.get("maxOutputTokens").getAsInt());
            assertEquals(1, repairedConfig.size());
        }
    }

    @Test
    void anthropicFloorRetainsLargerProtocolBudgetAndThinkingConstraint() {
        LlmClient client = new LlmClient();
        client.requireMinimumOutputTokens(FLOOR);
        ProviderSpec highThinking = new ProviderSpec("fixture", "", "http://127.0.0.1:1/v1", "claude-fixture",
                0.7, 4096, "", ChatProtocol.ANTHROPIC_MESSAGES, ProviderSpec.REASONING_HIGH);
        JsonObject protocolAdjusted = body(client, highThinking);
        assertEquals(17408, protocolAdjusted.get("max_tokens").getAsInt());
        assertEquals(16384, protocolAdjusted.getAsJsonObject("thinking").get("budget_tokens").getAsInt());

        ProviderSpec overriddenThinking = new ProviderSpec("fixture", "", "http://127.0.0.1:1/v1", "claude-fixture",
                0.7, 4096, "{\"max_tokens\":17000,\"thinking\":{\"budget_tokens\":19000}}",
                ChatProtocol.ANTHROPIC_MESSAGES, ProviderSpec.REASONING_HIGH);
        JsonObject constrained = body(client, overriddenThinking);
        assertEquals(19001, constrained.get("max_tokens").getAsInt());
        assertEquals(19000, constrained.getAsJsonObject("thinking").get("budget_tokens").getAsInt());
    }

    @Test
    void floorIsMonotonicPerClientAndDoesNotMutateProviderSpecOrExtraJson() {
        String extra = "{\"max_tokens\":100}";
        ProviderSpec provider = spec(ChatProtocol.OPENAI_CHAT, extra);
        LlmClient analysisClient = new LlmClient();
        LlmClient chatClient = new LlmClient();
        analysisClient.requireMinimumOutputTokens(FLOOR);
        analysisClient.requireMinimumOutputTokens(1024);
        assertEquals(FLOOR, outputLimit(ChatProtocol.OPENAI_CHAT, body(analysisClient, provider)));
        analysisClient.requireMinimumOutputTokens(20000);
        assertEquals(20000, outputLimit(ChatProtocol.OPENAI_CHAT, body(analysisClient, provider)));
        chatClient.requireMinimumOutputTokens(1024);
        assertEquals(1024, outputLimit(ChatProtocol.OPENAI_CHAT, body(chatClient, provider)));

        assertEquals(4096, provider.maxTokens());
        assertEquals(extra, provider.extraJson());
        assertThrows(IllegalArgumentException.class, () -> chatClient.requireMinimumOutputTokens(0));
        assertThrows(IllegalArgumentException.class, () -> chatClient.requireMinimumOutputTokens(-1));
    }

    @Test
    void productionChatSendsFloorAndReportsFinalWireLimitOnLoopback() throws Exception {
        AtomicReference<JsonObject> requestBody = new AtomicReference<>();
        AtomicReference<String> responseData = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestBody.set(JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject());
            byte[] response = ("data: " + responseData.get() + "\n\ndata: [DONE]\n\n")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            List<String> protocols = List.of(ChatProtocol.OPENAI_CHAT, ChatProtocol.OPENAI_RESPONSES,
                    ChatProtocol.ANTHROPIC_MESSAGES, ChatProtocol.GEMINI);
            List<String> extras = List.of("{\"max_completion_tokens\":17}", "{\"max_output_tokens\":17}",
                    "{\"max_tokens\":17}", "{\"generationConfig\":{\"maxOutputTokens\":17}}");
            for (int i = 0; i < protocols.size(); i++) {
                String protocol = protocols.get(i);
                responseData.set(switch (protocol) {
                    case ChatProtocol.OPENAI_CHAT -> "{\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}";
                    case ChatProtocol.OPENAI_RESPONSES -> "{\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[]}}";
                    case ChatProtocol.ANTHROPIC_MESSAGES -> "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}";
                    case ChatProtocol.GEMINI -> "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}]}";
                    default -> throw new IllegalArgumentException("unknown fixture protocol");
                });
                ProviderSpec local = new ProviderSpec("fixture", "", baseUrl,
                        "fixture-model", 0.7, 4096, extras.get(i), protocol);
                LlmClient client = new LlmClient();
                client.requireMinimumOutputTokens(FLOOR);
                LlmClient.ChatResult result = client.chat(local, List.of(LlmClient.userMsg("hello")), List.of(), null);
                assertEquals(FLOOR, outputLimit(protocol, requestBody.get()), protocol);
                assertEquals(FLOOR, result.diagnostics().requestedMaxOutputTokens(), protocol);
                assertFalse(result.truncated(), protocol);
                if (ChatProtocol.OPENAI_CHAT.equals(protocol)) assertFalse(requestBody.get().has("max_tokens"));
            }
            responseData.set("{\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}");
            ProviderSpec ordinary = new ProviderSpec("fixture", "", baseUrl,
                    "fixture-model", 0.7, 4096, "{\"max_tokens\":17}", ChatProtocol.OPENAI_CHAT);
            LlmClient.ChatResult ordinaryResult = new LlmClient().chat(ordinary,
                    List.of(LlmClient.userMsg("ordinary")), List.of(), null);
            assertEquals(17, outputLimit(ChatProtocol.OPENAI_CHAT, requestBody.get()));
            assertEquals(17, ordinaryResult.diagnostics().requestedMaxOutputTokens());
        } finally {
            server.stop(0);
        }
    }
}
