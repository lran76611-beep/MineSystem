package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** A forced tool call refused in thinking mode is sent again with the tool offered, not forced, thinking kept. */
class ForcingWithoutThinkingTest {
    private static final String REFUSAL = "HTTP 400 from LLM (https://api.deepseek.com/chat/completions): "
            + "{\"error\":{\"message\":\"Thinking mode does not support this tool_choice (request_id: x)\","
            + "\"type\":\"invalid_request_error\"}}";

    private static ProviderSpec spec(String model) {
        return new ProviderSpec("fixture", "", "http://127.0.0.1:1/v1", model, 0.7, 4096, "", ChatProtocol.OPENAI_CHAT);
    }

    private static List<JsonObject> tools() {
        return List.of(JsonParser.parseString(
                "{\"type\":\"function\",\"function\":{\"name\":\"probe\",\"parameters\":{\"type\":\"object\"}}}")
                .getAsJsonObject());
    }

    /** Records each request body; refuses while thinking is on, like DeepSeek. */
    private static class Refusing extends LlmClient {
        final List<JsonObject> bodies = new ArrayList<>();
        @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                         StreamCallback onChunk) throws Exception {
            JsonObject body = buildRequestBody(spec, messages, tools);
            bodies.add(body);
            if (body.get("tool_choice").isJsonObject()) throw new IOException(REFUSAL);
            return new ChatResult("", List.of(new ToolCall("c1", "probe", "{}")));
        }
    }

    @Test void theRefusedForcedRequestIsRetriedOnceWithTheToolOfferedAndThinkingKept() throws Exception {
        Refusing client = new Refusing();
        LlmClient.ChatResult result = client.chatForcing(spec("retry-model"), List.of(), tools(), "probe", null);
        assertEquals("probe", result.toolCalls().get(0).name());
        assertEquals(2, client.bodies.size());
        JsonObject retried = client.bodies.get(1);
        assertEquals("auto", retried.get("tool_choice").getAsString());
        assertFalse(retried.has("thinking"), "thinking is left as configured");
        assertTrue(retried.has("tools"));

        // The same provider is not forced again; no second refusal.
        client.chatForcing(spec("retry-model"), List.of(), tools(), "probe", null);
        assertEquals(3, client.bodies.size(), "no second refusal");
        assertEquals("auto", client.bodies.get(2).get("tool_choice").getAsString());
    }

    @Test void theUsersThinkingSettingsInExtraJsonSurviveTheRetry() throws Exception {
        Refusing client = new Refusing();
        ProviderSpec spec = new ProviderSpec("fixture", "", "http://127.0.0.1:1/v1", "extra-model", 0.7, 4096,
                "{\"thinking\":{\"type\":\"enabled\"},\"reasoning_effort\":\"high\"}", ChatProtocol.OPENAI_CHAT);
        assertEquals("probe", client.chatForcing(spec, List.of(), tools(), "probe", null).toolCalls().get(0).name());
        JsonObject retried = client.bodies.get(1);
        assertEquals("enabled", retried.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("high", retried.get("reasoning_effort").getAsString());
        assertEquals("auto", retried.get("tool_choice").getAsString());
    }

    @Test void otherFailuresAreNotRetried() {
        LlmClient client = new LlmClient() {
            @Override public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                             StreamCallback onChunk) throws Exception {
                throw new IOException("HTTP 401 from LLM: invalid key");
            }
        };
        assertThrows(IOException.class, () -> client.chatForcing(spec("other-model"), List.of(), tools(), "probe", null));
        assertTrue(LlmClient.isThinkingToolChoiceRefusal(new IOException(REFUSAL)));
        assertFalse(LlmClient.isThinkingToolChoiceRefusal(new IOException("HTTP 400 from LLM: bad tool_choice")));
    }
}
