package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GeminiProtocolTest {
    private final GeminiProtocol protocol = new GeminiProtocol();

    private static ProviderSpec spec(String base, String model) {
        return new ProviderSpec("gemini_native", "fixture-key", base, model, 0.7, 4096, "", ChatProtocol.GEMINI);
    }

    private static JsonObject json(String text) { return JsonParser.parseString(text).getAsJsonObject(); }

    private static ByteArrayInputStream sse(String... events) {
        List<String> lines = java.util.Arrays.stream(events).map(event -> event.replace('\r', ' ').replace('\n', ' ')).toList();
        return new ByteArrayInputStream(("data: " + String.join("\n\ndata: ", lines) + "\n\n").getBytes(StandardCharsets.UTF_8));
    }

    @Test void nativeSelectionDoesNotRewriteCompatibilityPresets() {
        assertInstanceOf(GeminiProtocol.class, ChatProtocol.of(ChatProtocol.GEMINI));
        assertTrue(ChatProtocol.allIds().contains(ChatProtocol.GEMINI));
        assertEquals(ChatProtocol.OPENAI_CHAT, SourcePresets.GEMINI.protocol());
        assertTrue(SourcePresets.GEMINI.baseUrl().endsWith("/openai"));
        assertEquals(ChatProtocol.GEMINI, SourcePresets.GEMINI_NATIVE.protocol());
        assertTrue(SourcePresets.ALL.contains(SourcePresets.GEMINI_NATIVE));
    }

    @Test void normalizesNativeVersionsAndKeepsKeyOutOfUrl() {
        ProviderSpec source = spec("https://example.invalid/", "models/gemini-2.5-flash");
        assertEquals("https://example.invalid/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", protocol.chatEndpoint(source));
        assertEquals("https://example.invalid/v1/models", protocol.modelsEndpoint(spec("https://example.invalid/v1/", "m")));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(protocol.modelsEndpoint(source)));
        protocol.applyAuth(builder, source);
        HttpRequest request = builder.build();
        assertEquals("fixture-key", request.headers().firstValue("x-goog-api-key").orElseThrow());
        assertFalse(request.uri().toString().contains("fixture-key"));
        assertThrows(IllegalArgumentException.class, () -> protocol.chatEndpoint(spec("https://example.invalid/v1beta/openai", "m")));
        assertThrows(IllegalArgumentException.class, () -> protocol.chatEndpoint(spec("https://example.invalid", "../../x?key=y")));
    }

    @Test void convertsSystemToolsAndParallelResultsWithoutLosingSignedParts() throws Exception {
        LlmClient.ChatResult result = protocol.parseStream(sse("""
                {"candidates":[{"content":{"parts":[
                {"functionCall":{"name":"one","args":{"n":1},"id":"native-a"},"thoughtSignature":"signed-a"},
                {"functionCall":{"name":"two","args":{}},"thoughtSignature":"signed-b"}]},"finishReason":"STOP"}]}
                """), null);
        assertEquals(2, result.toolCalls().size());
        JsonObject assistant = LlmClient.assistantMsgWithTools("", result.toolCalls());
        List<JsonObject> messages = List.of(json("{\"role\":\"system\",\"content\":\"system\"}"), LlmClient.userMsg("question"), assistant,
                LlmClient.toolMsg(result.toolCalls().get(0).id(), "first"), LlmClient.toolMsg(result.toolCalls().get(1).id(), "second"));
        JsonObject tool = json("{\"type\":\"function\",\"function\":{\"name\":\"one\",\"description\":\"test\",\"parameters\":{\"type\":\"object\",\"properties\":{}}}}");
        JsonObject body = protocol.buildBody(spec("https://example.invalid", "gemini-2.5-flash"), messages, List.of(tool));
        assertEquals("system", body.getAsJsonObject("systemInstruction").getAsJsonArray("parts").get(0).getAsJsonObject().get("text").getAsString());
        JsonArray contents = body.getAsJsonArray("contents");
        assertEquals(3, contents.size());
        JsonArray calls = contents.get(1).getAsJsonObject().getAsJsonArray("parts");
        assertEquals("signed-a", calls.get(0).getAsJsonObject().get("thoughtSignature").getAsString());
        assertEquals("native-a", calls.get(0).getAsJsonObject().getAsJsonObject("functionCall").get("id").getAsString());
        JsonArray responses = contents.get(2).getAsJsonObject().getAsJsonArray("parts");
        assertEquals(2, responses.size());
        assertEquals("two", responses.get(1).getAsJsonObject().getAsJsonObject("functionResponse").get("name").getAsString());
        assertFalse(responses.get(1).getAsJsonObject().getAsJsonObject("functionResponse").has("id"));
        assertTrue(body.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonArray("functionDeclarations").get(0).getAsJsonObject().has("parametersJsonSchema"));
        assertFalse(body.has("messages"));
        assertFalse(body.has("stream"));
        assertEquals(4096, body.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());
        JsonObject oldProtocol = new OpenAiChatProtocol().buildBody(spec("https://example.invalid", "m"), messages, List.of());
        assertFalse(oldProtocol.toString().contains(GeminiProtocol.PART_METADATA));
        assertTrue(assistant.toString().contains("signed-a"), "wire conversion must not mutate persisted history");
        JsonObject copy = result.toolCalls().get(0).geminiPart();
        copy.remove("thoughtSignature");
        assertTrue(result.toolCalls().get(0).geminiPart().has("thoughtSignature"));
    }

    @Test void requiresMatchingToolResultAndValidArguments() {
        assertThrows(IllegalArgumentException.class, () -> protocol.buildBody(spec("https://example.invalid", "m"),
                List.of(LlmClient.toolMsg("missing", "result")), List.of()));
        JsonObject call = LlmClient.assistantMsgWithTools("", List.of(new LlmClient.ToolCall("id", "tool", "[]")));
        assertThrows(IllegalArgumentException.class, () -> protocol.buildBody(spec("https://example.invalid", "m"), List.of(call), List.of()));
    }

    @Test void streamsOnlyDialogueAndIncludesThinkingInMeasuredUsage() throws Exception {
        List<String> chunks = new ArrayList<>();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"summary\"},{\"text\":\"hello \"}]}}]}",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"world\"}]},\"finishReason\":\"MAX_TOKENS\"}],\"usageMetadata\":{\"promptTokenCount\":100,\"candidatesTokenCount\":8,\"thoughtsTokenCount\":12,\"cachedContentTokenCount\":30}}"), chunks::add);
        assertEquals(List.of("hello ", "world"), chunks);
        assertEquals("hello world", result.content());
        assertTrue(result.truncated());
        assertEquals(new LlmClient.Usage(100, 20, 30, 70), result.usage());
        assertEquals(-1, GeminiProtocol.parseUsage(json("{\"promptTokenCount\":100}")).cached());
    }

    @Test void streamErrorsAndSafetyStopsAreNotSuccessfulEmptyReplies() {
        assertThrows(IOException.class, () -> protocol.parseStream(sse("{\"error\":{\"code\":429}}"), null));
        assertThrows(IOException.class, () -> protocol.parseStream(sse("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"), null));
        assertThrows(IOException.class, () -> protocol.parseStream(sse("{\"candidates\":[{\"finishReason\":\"SAFETY\"}]}"), null));
        assertThrows(IOException.class, () -> protocol.parseStream(sse("{\"usageMetadata\":{}}"), null));
    }

    @Test void catalogFiltersEmbeddingsAndParsesRealLimits() {
        List<ModelInfo> models = ModelCatalog.parseCatalog("""
                {"models":[{"name":"models/gemini-2.5-flash","displayName":"Flash","inputTokenLimit":1048576,"outputTokenLimit":65536,"supportedGenerationMethods":["generateContent","countTokens"]},
                {"name":"models/embedding","supportedGenerationMethods":["embedContent"]}]}
                """, false, true);
        assertEquals(1, models.size());
        assertEquals("gemini-2.5-flash", models.get(0).id);
        assertEquals("Flash", models.get(0).name);
        assertEquals(1048576, models.get(0).contextLength);
        assertEquals(65536, models.get(0).maxTokens);
        assertNull(models.get(0).supportsTools, "generation support is not an advertised tool capability");
    }

    @Test void fetchesAllNativePages() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models", exchange -> {
            int number = requests.incrementAndGet();
            String query = exchange.getRequestURI().getRawQuery();
            String response = number == 1 ? "{\"models\":[{\"name\":\"models/one\",\"supportedGenerationMethods\":[\"generateContent\"]}],\"nextPageToken\":\"second+page\"}"
                    : "{\"models\":[{\"name\":\"models/two\",\"supportedGenerationMethods\":[\"generateContent\"]}]}";
            if (!"fixture-key".equals(exchange.getRequestHeaders().getFirst("x-goog-api-key"))
                    || (number == 2 && !query.contains("pageToken=second%2Bpage"))) {
                exchange.sendResponseHeaders(400, -1);
            } else {
                byte[] data = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
            exchange.close();
        });
        server.start();
        try {
            ModelCatalog.FetchResult result = ModelCatalog.fetch(spec("http://127.0.0.1:" + server.getAddress().getPort(), "m"));
            assertTrue(result.isOk(), result.message());
            assertEquals(List.of("one", "two"), result.models().stream().map(m -> m.id).toList());
            assertEquals(2, requests.get());
        } finally { server.stop(0); }
    }
    @Test void rejectsRepeatedNativePageTokensWithoutReturningPartialSuccess() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models", exchange -> {
            requests.incrementAndGet();
            byte[] data = ("{\"models\":[{\"name\":\"models/one\","
                    + "\"supportedGenerationMethods\":[\"generateContent\"]}],"
                    + "\"nextPageToken\":\"same\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
            exchange.close();
        });
        server.start();
        try {
            ModelCatalog.FetchResult result = ModelCatalog.fetch(
                    spec("http://127.0.0.1:" + server.getAddress().getPort(), "m"));
            assertFalse(result.isOk());
            assertEquals(ModelCatalog.ErrorKind.PARSE, result.error());
            assertTrue(result.models().isEmpty(), "partial data must not masquerade as a complete fetch");
            assertEquals(2, requests.get(), "stop as soon as the provider repeats a token");
        } finally { server.stop(0); }
    }

    @Test void unsignedCrossProviderToolCallsNeverEmitImitableBracketSyntaxInModelTurns() throws Exception {
        List<JsonObject> messages = List.of(
                LlmClient.userMsg("帮我看看状态，顺便做个熔炉"),
                LlmClient.assistantMsgWithTools("", List.of(
                        new LlmClient.ToolCall("claude-1", "player_status", "{}"))),
                LlmClient.toolMsg("claude-1", "生命 20/20，背包有原木 12"),
                LlmClient.assistantMsgWithTools("", List.of(
                        new LlmClient.ToolCall("claude-2", "create_quest", "{\"title\":\"做熔炉\"}"),
                        new LlmClient.ToolCall("claude-3", "speak",
                                "{\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"}"))),
                LlmClient.toolMsg("claude-2", "已创建任务：做熔炉"),
                LlmClient.toolMsg("claude-3", "已说出口（第 1 句，最多 5 句）。")
        );

        JsonObject body = protocol.buildBody(spec("https://example.invalid", "gemini-2.5-flash"), messages, List.of());
        String serialized = body.toString();
        assertFalse(serialized.contains("[调用工具"), "must never emit imitable [调用工具 ...] in Gemini body: " + serialized);
        assertFalse(serialized.contains("已说出口"), "redundant speak tool receipt must be omitted: " + serialized);

        JsonArray contents = body.getAsJsonArray("contents");
        assertTrue(contents.size() >= 2);
        String previousRole = "";
        boolean sawSpokenModelText = false;
        boolean sawPlayerStatusInUser = false;
        boolean sawCreateQuestInUser = false;
        for (int i = 0; i < contents.size(); i++) {
            JsonObject turn = contents.get(i).getAsJsonObject();
            String role = turn.get("role").getAsString();
            if (i == 0) assertEquals("user", role, "Gemini contents must start with user");
            assertNotEquals(previousRole, role, "Gemini contents must strictly alternate user/model");
            previousRole = role;
            JsonArray parts = turn.getAsJsonArray("parts");
            assertFalse(parts.isEmpty(), "every turn must have non-empty parts");
            String turnText = parts.toString();
            if ("model".equals(role)) {
                assertFalse(turnText.contains("player_status"));
                assertFalse(turnText.contains("create_quest"));
                assertFalse(turnText.contains("\"expression\""));
                if (turnText.contains("熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。")) {
                    sawSpokenModelText = true;
                }
            } else if ("user".equals(role)) {
                if (turnText.contains("player_status")) sawPlayerStatusInUser = true;
                if (turnText.contains("create_quest")) sawCreateQuestInUser = true;
            }
        }
        assertTrue(sawSpokenModelText, "unsigned speak must become plain model dialogue: " + contents);
        assertTrue(sawPlayerStatusInUser && sawCreateQuestInUser,
                "unsigned non-speak tool context must be folded into user turns: " + contents);
    }
}
