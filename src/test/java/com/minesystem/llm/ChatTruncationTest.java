package com.minesystem.llm;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Truncation detection in the streaming parsers.
 *
 * <p>Each provider spells "the reply was cut off" differently — OpenAI chat puts
 * {@code finish_reason: "length"} on the choice, the Responses API emits a
 * {@code response.incomplete} event, and Anthropic reports
 * {@code stop_reason: "max_tokens"}. Missing any one of them means a half-sentence
 * is presented to the player as a finished answer, which is exactly the failure
 * this signal exists to prevent.
 */
class ChatTruncationTest {

    private static InputStream sse(String... events) {
        StringBuilder sb = new StringBuilder();
        for (String event : events) sb.append("data: ").append(event).append("\n\n");
        sb.append("data: [DONE]\n\n");
        return new ByteArrayInputStream(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void openAiChatReportsLengthFinishReason() throws Exception {
        OpenAiChatProtocol protocol = new OpenAiChatProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"choices\":[{\"delta\":{\"content\":\"他说到一半\"}}]}",
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}"
        ), null);

        assertTrue(result.truncated(), "finish_reason=length means the reply was cut off");
        assertTrue(result.content().contains("他说到一半"));
    }

    @Test
    void openAiChatReportsANormalFinishAsComplete() throws Exception {
        OpenAiChatProtocol protocol = new OpenAiChatProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"choices\":[{\"delta\":{\"content\":\"说完了。\"}}]}",
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}"
        ), null);

        assertFalse(result.truncated(), "a normal stop is not a truncation");
    }

    @Test
    void responsesReportsIncomplete() throws Exception {
        OpenAiResponsesProtocol protocol = new OpenAiResponsesProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"type\":\"response.output_text.delta\",\"delta\":\"一半\"}",
                "{\"type\":\"response.incomplete\"}"
        ), null);

        assertTrue(result.truncated());
    }

    @Test
    void anthropicReportsMaxTokens() throws Exception {
        AnthropicMessagesProtocol protocol = new AnthropicMessagesProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"一半\"}}",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"}}"
        ), null);

        assertTrue(result.truncated());
    }

    @Test
    void anthropicNormalStopIsComplete() throws Exception {
        AnthropicMessagesProtocol protocol = new AnthropicMessagesProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"完\"}}",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}"
        ), null);

        assertFalse(result.truncated());
    }

    @Test
    void anOrdinaryReplyWithNoFinishSignalIsTreatedAsComplete() throws Exception {
        // A provider or relay that omits the field must not make every reply look
        // truncated, which would mark all of them as interrupted.
        OpenAiChatProtocol protocol = new OpenAiChatProtocol();
        LlmClient.ChatResult result = protocol.parseStream(sse(
                "{\"choices\":[{\"delta\":{\"content\":\"你好。\"}}]}"
        ), null);

        assertFalse(result.truncated());
        assertTrue(result.content().contains("你好。"));
    }
}
