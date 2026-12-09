package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.InputStream;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Standard OpenAI {@code /chat/completions} dialect (also used by DeepSeek, ARK, Gemini compat, Ollama). */
public class OpenAiChatProtocol implements ChatProtocol {

    @Override public String id() { return OPENAI_CHAT; }

    @Override public String chatEndpoint(ProviderSpec spec) {
        return EndpointUrls.chatEndpoint(spec, id());
    }

    @Override public String modelsEndpoint(ProviderSpec spec) {
        return EndpointUrls.modelsEndpoint(spec, id());
    }

    @Override public void applyAuth(HttpRequest.Builder builder, ProviderSpec spec) {
        if (spec.apiKey() != null && !spec.apiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + spec.apiKey().trim());
        }
    }

    @Override public JsonObject buildBody(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools) {
        JsonObject body = new JsonObject();
        body.addProperty("model", spec.model());
        boolean modernReasoning = EndpointUrls.isOpenAiReasoningModel(spec.model());
        if (!modernReasoning || ProviderSpec.REASONING_OFF.equals(spec.reasoningEffort())) {
            body.addProperty("temperature", spec.temperature());
        }
        if (modernReasoning) {
            body.addProperty("max_completion_tokens", spec.maxTokens());
        } else {
            body.addProperty("max_tokens", spec.maxTokens());
        }
        body.addProperty("stream", true);
        JsonObject streamOptions = new JsonObject();
        streamOptions.addProperty("include_usage", true);
        body.add("stream_options", streamOptions);
        applyReasoning(body, spec);

        JsonArray msgs = new JsonArray();
        for (JsonObject wire : TurnSequence.normalizeForWire(messages)) {
            if (wire.has("tool_calls") && wire.get("tool_calls").isJsonArray()) {
                for (JsonElement call : wire.getAsJsonArray("tool_calls")) {
                    if (call.isJsonObject()) {
                        JsonObject callObj = call.getAsJsonObject();
                        callObj.remove(GeminiProtocol.PART_METADATA);
                        callObj.remove(AnthropicMessagesProtocol.THINKING_METADATA);
                    }
                }
            }
            msgs.add(wire);
        }
        body.add("messages", msgs);

        if (tools != null && !tools.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (JsonObject t : tools) arr.add(t);
            body.add("tools", arr);
            body.addProperty("tool_choice", "auto");
        }
        return body;
    }

    @Override public void forceTool(JsonObject body, String toolName) {
        JsonObject function = new JsonObject();
        function.addProperty("name", toolName);
        JsonObject choice = new JsonObject();
        choice.addProperty("type", "function");
        choice.add("function", function);
        body.add("tool_choice", choice);
    }

    /** OpenAI-compatible reasoning: an effort level, or an explicit disable. */
    static void applyReasoning(JsonObject body, ProviderSpec spec) {
        if (spec == null || !spec.reasoningEnabled()) return;
        if (ProviderSpec.REASONING_OFF.equals(spec.reasoningEffort())) {
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", "disabled");
            body.add("thinking", thinking);
            return;
        }
        body.addProperty("reasoning_effort", spec.reasoningEffort());
    }

    @Override public LlmClient.ChatResult parseStream(InputStream body, LlmClient.StreamCallback onChunk) throws Exception {
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        Map<Integer, PartialToolCall> partials = new LinkedHashMap<>();
        // "length" marks an incomplete reply, but can reflect output or context exhaustion.
        boolean[] truncated = {false};
        ResponseDiagnostics.StopReason[] stopReason = {ResponseDiagnostics.StopReason.UNREPORTED};

        // The chunk carrying the accounting arrives with an EMPTY choices array - the exact shape
        // this loop used to skip, which is how the numbers were being received and thrown away.
        JsonObject[] usage = {null};
        String[] error = {null};
        ChatProtocol.forEachSseData(body, obj -> {
            if (obj.has("error") && obj.get("error").isJsonObject()) {
                JsonObject errObj = obj.getAsJsonObject("error");
                String msg = ChatProtocol.str(errObj, "message");
                error[0] = msg.isBlank() ? errObj.toString() : msg;
                return;
            }
            if (obj.has("usage") && obj.get("usage").isJsonObject()) usage[0] = obj.getAsJsonObject("usage");

            JsonArray choices = obj.getAsJsonArray("choices");
            if (choices == null || choices.isEmpty()) return;
            JsonElement first = choices.get(0);
            if (!first.isJsonObject()) return;
            JsonObject choice = first.getAsJsonObject();

            if (choice.has("finish_reason")) {
                JsonElement finishReason = choice.get("finish_reason");
                stopReason[0] = ResponseDiagnostics.stopReason(finishReason);
                if (finishReason.isJsonPrimitive() && finishReason.getAsJsonPrimitive().isString()
                        && "length".equals(finishReason.getAsString())) truncated[0] = true;
            }

            JsonObject delta = choice.getAsJsonObject("delta");
            if (delta == null) return;

            // A thinking model's reasoning arrives beside the answer. It was dropped, so every later request
            // of a tool loop started its thinking over without what had been worked out (docs/HANDOFF_REASONING_PASSBACK.md).
            if (delta.has(LlmClient.REASONING_FIELD) && delta.get(LlmClient.REASONING_FIELD).isJsonPrimitive())
                reasoning.append(delta.get(LlmClient.REASONING_FIELD).getAsString());

            if (delta.has("content") && !delta.get("content").isJsonNull()) {
                String chunk = delta.get("content").getAsString();
                content.append(chunk);
                if (onChunk != null) onChunk.onChunk(chunk);
            }

            if (delta.has("tool_calls")) {
                for (JsonElement tce : delta.getAsJsonArray("tool_calls")) {
                    if (!tce.isJsonObject()) continue;
                    JsonObject tc = tce.getAsJsonObject();
                    int idx = tc.has("index") ? tc.get("index").getAsInt() : 0;
                    PartialToolCall ptc = partials.computeIfAbsent(idx, k -> new PartialToolCall());
                    if (tc.has("id")) ptc.id.append(tc.get("id").getAsString());
                    if (tc.has("function")) {
                        JsonObject fn = tc.getAsJsonObject("function");
                        if (fn.has("name")) ptc.name.append(fn.get("name").getAsString());
                        if (fn.has("arguments")) {
                            String piece = fn.get("arguments").getAsString();
                            ptc.arguments.append(piece);
                            if (onChunk != null && !piece.isEmpty())
                                onChunk.onToolDelta(String.valueOf(idx), ptc.name.toString(), piece);
                        }
                    }
                }
            }
        });

        List<LlmClient.ToolCall> calls = new ArrayList<>();
        for (PartialToolCall p : partials.values()) {
            calls.add(new LlmClient.ToolCall(p.id.toString(), p.name.toString(), p.arguments.toString()));
        }
        JsonObject details = ResponseDiagnostics.object(usage[0], "completion_tokens_details");
        ResponseDiagnostics diagnostics = new ResponseDiagnostics(stopReason[0],
                ResponseDiagnostics.count(usage[0], "prompt_tokens"),
                ResponseDiagnostics.count(usage[0], "completion_tokens"),
                ResponseDiagnostics.count(details, "reasoning_tokens"));
        if (error[0] != null) throw new LlmClient.ResponseException(error[0], diagnostics);
        return new LlmClient.ChatResult(content.toString(), calls, truncated[0],
                ChatProtocol.parseUsage(usage[0]), diagnostics, reasoning.toString(),
                ChatProtocol.parseReportedCost(usage[0]));
    }

    private static class PartialToolCall {
        final StringBuilder id = new StringBuilder();
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }
}
