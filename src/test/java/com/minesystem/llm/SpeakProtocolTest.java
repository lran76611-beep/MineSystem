package com.minesystem.llm;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Tool arguments stream to the caller, and each dialect writes its own "call this tool". */
class SpeakProtocolTest {

    private static List<String> deltas(ChatProtocol protocol, String sse) throws Exception {
        List<String> seen = new ArrayList<>();
        protocol.parseStream(new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), new LlmClient.StreamCallback() {
            @Override public void onChunk(String chunk) { }
            @Override public void onToolDelta(String key, String name, String delta) { seen.add(key + "|" + name + "|" + delta); }
        });
        return seen;
    }

    @Test void openAiChatStreamsArgumentPieces() throws Exception {
        String sse = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c1\",\"function\":{\"name\":\"speak\",\"arguments\":\"{\\\"te\"}}]}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"xt\\\":\\\"hi\\\"}\"}}]}}]}\n\n"
                + "data: [DONE]\n";
        assertEquals(List.of("0|speak|{\"te", "0|speak|xt\":\"hi\"}"), deltas(new OpenAiChatProtocol(), sse));
    }

    @Test void anthropicStreamsArgumentPieces() throws Exception {
        String sse = "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"t1\",\"name\":\"speak\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"text\\\":\"}}\n\n"
                + "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"hi\\\"}\"}}\n\n";
        assertEquals(List.of("1|speak|{\"text\":", "1|speak|\"hi\"}"), deltas(new AnthropicMessagesProtocol(), sse));
    }

    @Test void eachDialectNamesTheForcedToolItsOwnWay() {
        JsonObject chat = new JsonObject();
        new OpenAiChatProtocol().forceTool(chat, "speak");
        assertEquals("{\"type\":\"function\",\"function\":{\"name\":\"speak\"}}", chat.get("tool_choice").toString());
        JsonObject responses = new JsonObject();
        new OpenAiResponsesProtocol().forceTool(responses, "speak");
        assertEquals("{\"type\":\"function\",\"name\":\"speak\"}", responses.get("tool_choice").toString());
        JsonObject anthropic = new JsonObject();
        new AnthropicMessagesProtocol().forceTool(anthropic, "speak");
        assertEquals("{\"type\":\"tool\",\"name\":\"speak\"}", anthropic.get("tool_choice").toString());
        JsonObject gemini = new JsonObject();
        new GeminiProtocol().forceTool(gemini, "speak");
        assertEquals("{\"functionCallingConfig\":{\"mode\":\"ANY\",\"allowedFunctionNames\":[\"speak\"]}}",
                gemini.get("toolConfig").toString());
    }
}
