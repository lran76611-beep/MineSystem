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

/**
 * OpenAI {@code /responses} dialect. Differs from chat/completions in the two
 * ways that matter here: tools are flat (no nested "function"), and the
 * conversation is a typed item list rather than role messages.
 */
public class OpenAiResponsesProtocol implements ChatProtocol {

    @Override public String id() { return OPENAI_RESPONSES; }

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
        body.addProperty("stream", true);
        body.addProperty("max_output_tokens", spec.maxTokens());
        boolean reasoningActive = spec.reasoningEnabled() && ProviderSpec.isReasoningLevel(spec.reasoningEffort());
        if (!reasoningActive && !EndpointUrls.isOpenAiReasoningModel(spec.model())) {
            body.addProperty("temperature", spec.temperature());
        }
        if (reasoningActive) {
            JsonObject reasoning = new JsonObject();
            reasoning.addProperty("effort", spec.reasoningEffort());
            body.add("reasoning", reasoning);
        }

        StringBuilder instructions = new StringBuilder();
        JsonArray input = new JsonArray();

        for (JsonObject message : TurnSequence.normalizeForWire(messages)) {
            String role = ChatProtocol.str(message, "role");
            switch (role) {
                case "system" -> appendLine(instructions, ChatProtocol.str(message, "content"));
                case "user" -> input.add(textItem("user", "input_text", ChatProtocol.str(message, "content")));
                case "assistant" -> {
                    String text = ChatProtocol.str(message, "content");
                    if (!text.isBlank()) input.add(textItem("assistant", "output_text", text));
                    if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
                        for (JsonElement element : message.getAsJsonArray("tool_calls")) {
                            if (!element.isJsonObject()) continue;
                            JsonObject call = element.getAsJsonObject();
                            JsonObject function = call.getAsJsonObject("function");
                            JsonObject item = new JsonObject();
                            item.addProperty("type", "function_call");
                            item.addProperty("call_id", ChatProtocol.str(call, "id"));
                            item.addProperty("name", ChatProtocol.str(function, "name"));
                            item.addProperty("arguments", ChatProtocol.str(function, "arguments"));
                            input.add(item);
                        }
                    }
                }
                case "tool" -> {
                    JsonObject item = new JsonObject();
                    item.addProperty("type", "function_call_output");
                    item.addProperty("call_id", ChatProtocol.str(message, "tool_call_id"));
                    item.addProperty("output", ChatProtocol.str(message, "content"));
                    input.add(item);
                }
                default -> { /* unknown roles are dropped */ }
            }
        }

        if (instructions.length() > 0) body.addProperty("instructions", instructions.toString());
        body.add("input", input);
        if (tools != null && !tools.isEmpty()) body.add("tools", flattenTools(tools));
        return body;
    }

    /** chat/completions nests under "function"; responses puts it at the top level. */
    static JsonArray flattenTools(List<JsonObject> tools) {
        JsonArray arr = new JsonArray();
        for (JsonObject tool : tools) {
            JsonObject fn = tool.has("function") ? tool.getAsJsonObject("function") : tool;
            JsonObject flat = new JsonObject();
            flat.addProperty("type", "function");
            flat.addProperty("name", ChatProtocol.str(fn, "name"));
            flat.addProperty("description", ChatProtocol.str(fn, "description"));
            if (fn.has("parameters")) flat.add("parameters", fn.get("parameters"));
            arr.add(flat);
        }
        return arr;
    }

    private static JsonObject textItem(String role, String contentType, String text) {
        JsonObject item = new JsonObject();
        item.addProperty("role", role);
        JsonArray content = new JsonArray();
        JsonObject part = new JsonObject();
        part.addProperty("type", contentType);
        part.addProperty("text", text);
        content.add(part);
        item.add("content", content);
        return item;
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (line == null || line.isBlank()) return;
        if (sb.length() > 0) sb.append("\n");
        sb.append(line);
    }

    @Override public void forceTool(JsonObject body, String toolName) {
        JsonObject choice = new JsonObject();
        choice.addProperty("type", "function");
        choice.addProperty("name", toolName);
        body.add("tool_choice", choice);
    }

    @Override public LlmClient.ChatResult parseStream(InputStream body, LlmClient.StreamCallback onChunk) throws Exception {
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        Map<String, PartialCall> byKey = new LinkedHashMap<>();
        // The Responses API reports incomplete turns separately from completed turns.
        boolean[] truncated = {false};
        ResponseDiagnostics.StopReason[] stopReason = {ResponseDiagnostics.StopReason.UNREPORTED};

        JsonObject[] captured = {null};
        String[] error = {null};
        ChatProtocol.forEachSseData(body, event -> {
            String type = ChatProtocol.str(event, "type");
            switch (type) {
                case "response.failed" -> {
                    JsonObject response = event.getAsJsonObject("response");
                    JsonObject err = response == null ? null : ResponseDiagnostics.object(response, "error");
                    String msg = ChatProtocol.str(err, "message");
                    error[0] = msg.isBlank() ? "Responses stream failed" : msg;
                    JsonObject usage = ResponseDiagnostics.object(response, "usage");
                    if (usage != null) captured[0] = usage;
                }
                case "error" -> {
                    JsonObject err = ResponseDiagnostics.object(event, "error");
                    String msg = ChatProtocol.str(err, "message");
                    if (msg.isBlank()) msg = ChatProtocol.str(event, "message");
                    error[0] = msg.isBlank() ? "Responses stream error" : msg;
                }
                case "response.incomplete" -> {
                    truncated[0] = true;
                    JsonObject response = event.getAsJsonObject("response");
                    JsonObject details = ResponseDiagnostics.object(response, "incomplete_details");
                    stopReason[0] = ResponseDiagnostics.incompleteReason(details == null ? null : details.get("reason"));
                    JsonObject usage = ResponseDiagnostics.object(response, "usage");
                    if (usage != null) captured[0] = usage;
                }
                case "response.completed" -> {
                    stopReason[0] = ResponseDiagnostics.StopReason.STOP;
                    JsonObject response = event.getAsJsonObject("response");
                    JsonObject usage = ResponseDiagnostics.object(response, "usage");
                    if (usage != null) captured[0] = usage;
                }
                case "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                    String delta = ChatProtocol.str(event, "delta");
                    if (!delta.isEmpty()) reasoning.append(delta);
                }
                case "response.output_text.delta" -> {
                    String delta = ChatProtocol.str(event, "delta");
                    if (!delta.isEmpty()) {
                        content.append(delta);
                        if (onChunk != null) onChunk.onChunk(delta);
                    }
                }
                case "response.output_item.added" -> {
                    JsonObject item = event.getAsJsonObject("item");
                    if (item != null && "function_call".equals(ChatProtocol.str(item, "type"))) {
                        String key = keyOf(event, item);
                        PartialCall call = byKey.computeIfAbsent(key, k -> new PartialCall());
                        call.id = ChatProtocol.str(item, "call_id");
                        call.name = ChatProtocol.str(item, "name");
                    }
                }
                case "response.function_call_arguments.delta" -> {
                    String key = keyOf(event, null);
                    PartialCall call = byKey.computeIfAbsent(key, k -> new PartialCall());
                    String piece = ChatProtocol.str(event, "delta");
                    call.arguments.append(piece);
                    if (onChunk != null && !piece.isEmpty())
                        onChunk.onToolDelta(key, call.name == null ? "" : call.name, piece);
                }
                case "response.function_call_arguments.done" -> {
                    String key = keyOf(event, null);
                    PartialCall call = byKey.computeIfAbsent(key, k -> new PartialCall());
                    String full = ChatProtocol.str(event, "arguments");
                    if (!full.isEmpty()) {
                        call.arguments.setLength(0);
                        call.arguments.append(full);
                    }
                }
                case "response.output_item.done" -> {
                    JsonObject item = event.getAsJsonObject("item");
                    if (item == null) break;
                    String itemType = ChatProtocol.str(item, "type");
                    if ("function_call".equals(itemType)) {
                        String key = keyOf(event, item);
                        PartialCall call = byKey.computeIfAbsent(key, k -> new PartialCall());
                        if (call.id.isEmpty()) call.id = ChatProtocol.str(item, "call_id");
                        if (call.name.isEmpty()) call.name = ChatProtocol.str(item, "name");
                        if (call.arguments.length() == 0) call.arguments.append(ChatProtocol.str(item, "arguments"));
                    } else if ("message".equals(itemType) && content.length() == 0
                            && item.has("content") && item.get("content").isJsonArray()) {
                        for (JsonElement partEl : item.getAsJsonArray("content")) {
                            if (!partEl.isJsonObject()) continue;
                            JsonObject part = partEl.getAsJsonObject();
                            if ("output_text".equals(ChatProtocol.str(part, "type"))) {
                                String text = ChatProtocol.str(part, "text");
                                if (!text.isEmpty()) {
                                    content.append(text);
                                    if (onChunk != null) onChunk.onChunk(text);
                                }
                            }
                        }
                    }
                }
                default -> { /* other lifecycle events need no handling */ }
            }
        });

        List<LlmClient.ToolCall> calls = new ArrayList<>();
        for (PartialCall call : byKey.values()) {
            if (call.id == null || call.id.isEmpty()) continue;
            calls.add(new LlmClient.ToolCall(call.id, call.name == null ? "" : call.name, call.arguments.toString()));
        }
        JsonObject details = ResponseDiagnostics.object(captured[0], "output_tokens_details");
        ResponseDiagnostics diagnostics = new ResponseDiagnostics(stopReason[0],
                ResponseDiagnostics.count(captured[0], "input_tokens"),
                ResponseDiagnostics.count(captured[0], "output_tokens"),
                ResponseDiagnostics.count(details, "reasoning_tokens"));
        if (error[0] != null) throw new LlmClient.ResponseException(error[0], diagnostics);
        return new LlmClient.ChatResult(content.toString(), calls, truncated[0],
                ChatProtocol.parseUsage(captured[0]), diagnostics, reasoning.toString(),
                ChatProtocol.parseReportedCost(captured[0]));
    }

    /** Keys an event by output_index when present, else item_id. */
    private static String keyOf(JsonObject event, JsonObject fallbackItem) {
        if (event != null && event.has("output_index") && !event.get("output_index").isJsonNull()) {
            return "i" + event.get("output_index").getAsInt();
        }
        String itemId = ChatProtocol.str(event, "item_id");
        if (itemId.isEmpty() && fallbackItem != null) itemId = ChatProtocol.str(fallbackItem, "id");
        return itemId.isEmpty() ? "0" : itemId;
    }

    private static class PartialCall {
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }
}
