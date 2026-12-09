package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResponseDiagnosticsTest {
    private static InputStream sse(String... events) {
        StringBuilder stream = new StringBuilder();
        for (String event : events) stream.append("data: ").append(event).append("\n\n");
        stream.append("data: [DONE]\n\n");
        return new ByteArrayInputStream(stream.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    @Test
    void openAiChatCapturesNormalToolAndMissingSignals() throws Exception {
        LlmClient.ChatResult normal = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{\"content\":\"done\"},\"finish_reason\":\"stop\"}],"
                        + "\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":0,"
                        + "\"completion_tokens_details\":{\"reasoning_tokens\":0}}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.STOP, normal.diagnostics().stopReason());
        assertEquals(0, normal.diagnostics().inputTokens());
        assertEquals(0, normal.diagnostics().outputTokens());
        assertEquals(0, normal.diagnostics().reasoningTokens());
        assertFalse(normal.truncated());

        LlmClient.ChatResult tool = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call\","
                        + "\"function\":{\"name\":\"lookup\",\"arguments\":\"{}\"}}]},"
                        + "\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":4,"
                        + "\"completion_tokens\":0}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.TOOL_CALLS, tool.diagnostics().stopReason());
        assertEquals(1, tool.toolCalls().size());
        assertEquals(0, tool.diagnostics().outputTokens());
        assertEquals(-1, tool.diagnostics().reasoningTokens());

        LlmClient.ChatResult missing = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{\"content\":\"no usage\"}}]}"), null);
        assertEquals(ResponseDiagnostics.StopReason.UNREPORTED, missing.diagnostics().stopReason());
        assertEquals(-1, missing.diagnostics().inputTokens());
        assertEquals(-1, missing.diagnostics().outputTokens());
        assertEquals(-1, missing.diagnostics().reasoningTokens());
    }

    @Test
    void openAiChatDistinguishesLengthFilteringAndUnknownReasons() throws Exception {
        LlmClient.ChatResult length = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}"), null);
        assertEquals(ResponseDiagnostics.StopReason.LENGTH, length.diagnostics().stopReason());
        assertTrue(length.truncated());
        assertEquals(-1, length.diagnostics().requestedMaxOutputTokens(),
                "a response reason is not the request's output budget");

        LlmClient.ChatResult filtered = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}"), null);
        assertEquals(ResponseDiagnostics.StopReason.CONTENT_FILTER, filtered.diagnostics().stopReason());
        assertFalse(filtered.truncated());

        String marker = "unsupported-provider-reason-secret-marker";
        LlmClient.ChatResult unknown = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"" + marker + "\"}]}"), null);
        assertEquals(ResponseDiagnostics.StopReason.OTHER, unknown.diagnostics().stopReason());
        assertFalse(unknown.diagnostics().toString().contains(marker));
    }

    @Test
    void responsesReportsCompletedAndReasonedIncompleteStreams() throws Exception {
        LlmClient.ChatResult completed = new OpenAiResponsesProtocol().parseStream(sse(
                "{\"type\":\"response.completed\",\"response\":{\"usage\":{"
                        + "\"input_tokens\":100,\"output_tokens\":12,"
                        + "\"output_tokens_details\":{\"reasoning_tokens\":5}}}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.STOP, completed.diagnostics().stopReason());
        assertEquals(100, completed.diagnostics().inputTokens());
        assertEquals(12, completed.diagnostics().outputTokens());
        assertEquals(5, completed.diagnostics().reasoningTokens());
        assertFalse(completed.truncated());

        LlmClient.ChatResult capped = new OpenAiResponsesProtocol().parseStream(sse(
                "{\"type\":\"response.incomplete\",\"response\":{"
                        + "\"incomplete_details\":{\"reason\":\"max_output_tokens\"},"
                        + "\"usage\":{\"input_tokens\":3,\"output_tokens\":8}}}"), null);
        assertTrue(capped.truncated());
        assertEquals(ResponseDiagnostics.StopReason.MAX_OUTPUT_TOKENS, capped.diagnostics().stopReason());
        assertEquals(8, capped.diagnostics().outputTokens());

        LlmClient.ChatResult filtered = new OpenAiResponsesProtocol().parseStream(sse(
                "{\"type\":\"response.incomplete\",\"response\":{"
                        + "\"incomplete_details\":{\"reason\":\"content_filter\"}}}"), null);
        assertTrue(filtered.truncated(), "every response.incomplete remains incomplete");
        assertEquals(ResponseDiagnostics.StopReason.CONTENT_FILTER, filtered.diagnostics().stopReason());
        assertEquals(-1, filtered.diagnostics().inputTokens());

        LlmClient.ChatResult missingReason = new OpenAiResponsesProtocol().parseStream(sse(
                "{\"type\":\"response.incomplete\",\"response\":{}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.OTHER_INCOMPLETE, missingReason.diagnostics().stopReason());
    }

    @Test
    void anthropicMergesUsageAndDoesNotInventReasoningTokens() throws Exception {
        LlmClient.ChatResult merged = new AnthropicMessagesProtocol().parseStream(sse(
                "{\"type\":\"message_start\",\"message\":{\"usage\":{"
                        + "\"input_tokens\":10,\"cache_read_input_tokens\":4,"
                        + "\"cache_creation_input_tokens\":2}}}",
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                        + "\"usage\":{\"output_tokens\":5}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.END_TURN, merged.diagnostics().stopReason());
        assertEquals(16, merged.diagnostics().inputTokens());
        assertEquals(5, merged.diagnostics().outputTokens());
        assertEquals(-1, merged.diagnostics().reasoningTokens());
        assertEquals(16, merged.usage().prompt());

        LlmClient.ChatResult capped = new AnthropicMessagesProtocol().parseStream(sse(
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"},"
                        + "\"usage\":{\"output_tokens\":0}}"), null);
        assertTrue(capped.truncated());
        assertEquals(ResponseDiagnostics.StopReason.MAX_TOKENS, capped.diagnostics().stopReason());
        assertEquals(-1, capped.diagnostics().inputTokens());
        assertEquals(0, capped.diagnostics().outputTokens());
        assertEquals(-1, capped.diagnostics().reasoningTokens());

        LlmClient.ChatResult toolStop = new AnthropicMessagesProtocol().parseStream(sse(
                "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.TOOL_CALLS, toolStop.diagnostics().stopReason());
    }

    @Test
    void geminiSeparatesCandidateAndThoughtAccounting() throws Exception {
        LlmClient.ChatResult normal = new GeminiProtocol().parseStream(sse(
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hello\"}]},"
                        + "\"finishReason\":\"STOP\"}],\"usageMetadata\":{"
                        + "\"promptTokenCount\":0,\"candidatesTokenCount\":0,\"thoughtsTokenCount\":7}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.STOP, normal.diagnostics().stopReason());
        assertEquals(0, normal.diagnostics().outputTokens());
        assertEquals(7, normal.diagnostics().reasoningTokens());
        assertEquals(7, normal.usage().completion(), "existing Usage accounting remains unchanged");

        LlmClient.ChatResult reasoningOnly = new GeminiProtocol().parseStream(sse(
                "{\"candidates\":[{\"content\":{\"parts\":[]},\"finishReason\":\"MAX_TOKENS\"}],"
                        + "\"usageMetadata\":{\"thoughtsTokenCount\":9}}"), null);
        assertEquals(ResponseDiagnostics.StopReason.MAX_TOKENS, reasoningOnly.diagnostics().stopReason());
        assertTrue(reasoningOnly.truncated());
        assertEquals(-1, reasoningOnly.diagnostics().outputTokens());
        assertEquals(9, reasoningOnly.diagnostics().reasoningTokens());

        LlmClient.ChatResult missing = new GeminiProtocol().parseStream(sse(
                "{\"candidates\":[{\"content\":{\"parts\":[]}}]}"), null);
        assertEquals(ResponseDiagnostics.StopReason.UNREPORTED, missing.diagnostics().stopReason());
        assertEquals(-1, missing.diagnostics().inputTokens());
    }

    @Test
    void geminiRejectionsKeepSafeMetadataWithoutBecomingSuccessfulResponses() throws Exception {
        String marker = "SYNTHETIC_PRIVATE_PROVIDER_REASON";
        for (String reason : List.of("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "MALFORMED_FUNCTION_CALL", marker)) {
            var failure = org.junit.jupiter.api.Assertions.assertThrows(LlmClient.ResponseException.class,
                    () -> new GeminiProtocol().parseStream(sse("{\"candidates\":[{\"finishReason\":\"" + reason
                            + "\"}],\"usageMetadata\":{\"promptTokenCount\":7,\"candidatesTokenCount\":0,\"thoughtsTokenCount\":2}}"), null));
            assertTrue(failure instanceof java.io.IOException);
            assertEquals(reason.equals(marker) ? ResponseDiagnostics.StopReason.OTHER : ResponseDiagnostics.StopReason.valueOf(reason),
                    failure.diagnostics().stopReason());
            assertEquals(7, failure.diagnostics().inputTokens());
            assertEquals(0, failure.diagnostics().outputTokens());
            assertEquals(2, failure.diagnostics().reasoningTokens());
            assertFalse(failure.diagnostics().toString().contains(marker));
            JsonObject merged = json("{\"generationConfig\":{\"maxOutputTokens\":19}}");
            String before = merged.toString();
            failure.observeRequest(new GeminiProtocol(), merged);
            assertEquals(19, failure.diagnostics().requestedMaxOutputTokens());
            assertEquals(before, merged.toString());
            assertEquals("Gemini response stopped: " + reason, failure.getMessage(), "existing exception text is unchanged, not a diagnostic payload");
        }
        var blocked = org.junit.jupiter.api.Assertions.assertThrows(LlmClient.ResponseException.class,
                () -> new GeminiProtocol().parseStream(sse("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"},"
                        + "\"usageMetadata\":{\"promptTokenCount\":0}}"), null));
        assertEquals(ResponseDiagnostics.StopReason.SAFETY, blocked.diagnostics().stopReason());
        assertEquals(0, blocked.diagnostics().inputTokens());
        assertEquals(-1, blocked.diagnostics().outputTokens());
        assertEquals(-1, blocked.diagnostics().reasoningTokens());
    }

    @Test
    void malformedAndOverflowCountsRemainUnknownWhileZeroIsKnown() throws Exception {
        LlmClient.ChatResult malformed = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{"
                        + "\"prompt_tokens\":-1,\"completion_tokens\":2147483648,"
                        + "\"completion_tokens_details\":{\"reasoning_tokens\":\"bad\"}}}"), null);
        assertEquals(-1, malformed.diagnostics().inputTokens());
        assertEquals(-1, malformed.diagnostics().outputTokens());
        assertEquals(-1, malformed.diagnostics().reasoningTokens());

        LlmClient.ChatResult zero = new OpenAiChatProtocol().parseStream(sse(
                "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{"
                        + "\"prompt_tokens\":0,\"completion_tokens\":0}}"), null);
        assertEquals(0, zero.diagnostics().inputTokens());
        assertEquals(0, zero.diagnostics().outputTokens());
        assertEquals(-1, zero.diagnostics().reasoningTokens());
        assertEquals(-1, ResponseDiagnostics.count(json("{\"count\":-2}"), "count"));
        assertEquals(-1, ResponseDiagnostics.count(json("{\"count\":2147483648}"), "count"));
        assertEquals(-1, ResponseDiagnostics.count(json("{\"count\":\"bad\"}"), "count"));
        assertEquals(-1, ResponseDiagnostics.count(json("{}"), "count"));
        assertEquals(0, ResponseDiagnostics.count(json("{\"count\":0}"), "count"));
    }

    @Test
    void outputBudgetReadsOnlyRecognizedMergedBodyValues() {
        JsonObject chat = json("{\"max_tokens\":4096}");
        chat.addProperty("max_tokens", 0); // Mirrors an extraJson override on the outgoing body.
        assertEquals(0, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_CHAT, chat));
        chat.addProperty("max_completion_tokens", 12);
        assertEquals(-1, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_CHAT, chat),
                "both OpenAI fields are ambiguous regardless of the supplied values");
        chat.remove("max_tokens");
        assertEquals(12, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_CHAT, chat));
        chat.addProperty("max_completion_tokens", "invalid");
        assertEquals(-1, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_CHAT, chat));

        JsonObject responses = json("{\"max_output_tokens\":22}");
        responses.addProperty("max_output_tokens", 7);
        assertEquals(7, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_RESPONSES, responses));
        assertEquals(-1, LlmClient.requestedMaxOutputTokens(ChatProtocol.OPENAI_RESPONSES,
                json("{\"max_output_tokens\":-1}")));

        ProviderSpec thinking = new ProviderSpec("anthropic", "", "https://example.invalid", "claude",
                0.7, 2048, "", ChatProtocol.ANTHROPIC_MESSAGES, ProviderSpec.REASONING_HIGH);
        JsonObject anthropicBody = new AnthropicMessagesProtocol().buildBody(thinking, List.of(), List.of());
        assertEquals(17408, LlmClient.requestedMaxOutputTokens(ChatProtocol.ANTHROPIC_MESSAGES, anthropicBody),
                "diagnostics use the adjusted max_tokens actually sent with thinking enabled");
        anthropicBody.addProperty("max_tokens", 0);
        assertEquals(0, LlmClient.requestedMaxOutputTokens(ChatProtocol.ANTHROPIC_MESSAGES, anthropicBody));

        JsonObject gemini = json("{\"generationConfig\":{\"maxOutputTokens\":31}}");
        assertEquals(31, LlmClient.requestedMaxOutputTokens(ChatProtocol.GEMINI, gemini));
        assertEquals(-1, LlmClient.requestedMaxOutputTokens(ChatProtocol.GEMINI,
                json("{\"generationConfig\":{\"maxOutputTokens\":1.5}}")));
        assertEquals(-1, LlmClient.requestedMaxOutputTokens("unrecognized", gemini));
    }

    @Test
    void compatibilityConstructorsAlwaysProvideUnknownDiagnostics() {
        LlmClient.ChatResult twoArgs = new LlmClient.ChatResult("text", List.of());
        LlmClient.ChatResult threeArgs = new LlmClient.ChatResult("text", List.of(), true);
        LlmClient.ChatResult fourArgs = new LlmClient.ChatResult("text", List.of(), false, LlmClient.Usage.NONE);
        assertNotNull(twoArgs.diagnostics());
        assertEquals(ResponseDiagnostics.UNKNOWN, twoArgs.diagnostics());
        assertEquals(ResponseDiagnostics.UNKNOWN, threeArgs.diagnostics());
        assertEquals(ResponseDiagnostics.UNKNOWN, fourArgs.diagnostics());
        assertEquals(ResponseDiagnostics.StopReason.UNREPORTED, ResponseDiagnostics.UNKNOWN.stopReason());
        assertEquals(-1, ResponseDiagnostics.UNKNOWN.requestedMaxOutputTokens());
        LlmClient.ChatResult nullMetadata = new LlmClient.ChatResult(
                "text", List.of(), false, LlmClient.Usage.NONE, null);
        assertEquals(ResponseDiagnostics.UNKNOWN, nullMetadata.diagnostics());
        ResponseDiagnostics withLimit = ResponseDiagnostics.UNKNOWN.withRequestedMaxOutputTokens(0);
        assertEquals(0, withLimit.requestedMaxOutputTokens());
        assertEquals(-1, ResponseDiagnostics.UNKNOWN.requestedMaxOutputTokens(), "the original remains unchanged");
        ResponseDiagnostics normalized = new ResponseDiagnostics(ResponseDiagnostics.StopReason.STOP,
                -1, -2, 0, -3);
        assertEquals(-1, normalized.inputTokens());
        assertEquals(-1, normalized.outputTokens());
        assertEquals(0, normalized.reasoningTokens());
        assertEquals(-1, normalized.requestedMaxOutputTokens());
    }
}
