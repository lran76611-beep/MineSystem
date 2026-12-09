package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Native generateContent wire format; stored sources using OpenAI compatibility remain unchanged. */
public final class GeminiProtocol implements ChatProtocol {
    static final String PART_METADATA = "aisys_gemini_part";

    @Override public String id() { return GEMINI; }

    @Override public String chatEndpoint(ProviderSpec spec) {
        return EndpointUrls.chatEndpoint(spec, id());
    }

    @Override public String modelsEndpoint(ProviderSpec spec) { return EndpointUrls.modelsEndpoint(spec, id()); }

    @Override public void applyAuth(HttpRequest.Builder builder, ProviderSpec spec) {
        if (spec.apiKey() != null && !spec.apiKey().isBlank()) {
            // Keep credentials out of URLs, which are shown in connection errors and access logs.
            builder.header("x-goog-api-key", spec.apiKey().trim());
        }
    }

    private record UnsignedCall(String name, JsonObject args) { }

    @Override public JsonObject buildBody(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools) {
        JsonObject body = new JsonObject();
        JsonArray contents = new JsonArray();
        JsonArray system = new JsonArray();
        Map<String, String> callNames = new LinkedHashMap<>();
        Map<String, String> nativeIds = new LinkedHashMap<>();
        java.util.Set<String> unsignedSpeakIds = new java.util.HashSet<>();
        Map<String, UnsignedCall> unsignedNonSpeakCalls = new LinkedHashMap<>();
        for (JsonObject message : TurnSequence.normalizeForWire(messages)) {
            if (message == null) continue;
            String role = ChatProtocol.str(message, "role");
            String text = ChatProtocol.str(message, "content");
            if ("system".equals(role) || "developer".equals(role)) {
                if (!text.isBlank()) system.add(textPart(text));
                continue;
            }
            JsonArray parts = new JsonArray();
            if ("assistant".equals(role)) {
                if (!text.isEmpty()) parts.add(textPart(text));
                JsonArray calls = array(message, "tool_calls");
                if (calls != null) for (JsonElement element : calls) {
                    if (!element.isJsonObject()) continue;
                    JsonObject call = element.getAsJsonObject();
                    JsonObject function = object(call, "function");
                    String name = ChatProtocol.str(function, "name");
                    if (name.isBlank()) continue;
                    String id = ChatProtocol.str(call, "id");
                    callNames.put(id, name);
                    JsonObject parsedArgs = arguments(ChatProtocol.str(function, "arguments"));
                    JsonObject saved = object(call, PART_METADATA);
                    if (saved == null) {
                        // Unsigned foreign/legacy tool calls must never emit imitable "[调用工具 ...]" in model turns.
                        if ("speak".equals(name)) {
                            unsignedSpeakIds.add(id);
                            String spoken = ChatProtocol.str(parsedArgs, "text").strip();
                            if (!spoken.isEmpty() && !spoken.equals(text.strip())) {
                                parts.add(textPart(spoken));
                            }
                        } else {
                            unsignedNonSpeakCalls.put(id, new UnsignedCall(name, parsedArgs));
                        }
                        continue;
                    }
                    JsonObject functionCall = new JsonObject();
                    functionCall.addProperty("name", name);
                    functionCall.add("args", parsedArgs);
                    JsonObject part = new JsonObject();
                    String signature = ChatProtocol.str(saved, "thoughtSignature");
                    if (!signature.isEmpty()) part.addProperty("thoughtSignature", signature);
                    JsonObject original = object(saved, "functionCall");
                    String nativeId = ChatProtocol.str(original, "id");
                    if (!nativeId.isEmpty()) {
                        functionCall.addProperty("id", nativeId);
                        nativeIds.put(id, nativeId);
                    }
                    part.add("functionCall", functionCall);
                    parts.add(part);
                }
                append(contents, "model", parts);
            } else if ("tool".equals(role)) {
                String id = ChatProtocol.str(message, "tool_call_id");
                String name = callNames.get(id);
                if (name == null) {
                    throw new IllegalArgumentException("Gemini tool result has no matching function call");
                }
                if (unsignedSpeakIds.contains(id)) {
                    // Redundant speak receipt is omitted once the unsigned speak call is converted to model dialogue.
                    continue;
                }
                UnsignedCall unsigned = unsignedNonSpeakCalls.get(id);
                if (unsigned != null) {
                    String argsNote = unsigned.args() == null || unsigned.args().size() == 0
                            ? "" : "（参数：" + unsigned.args() + "）";
                    parts.add(textPart("(历史工具记录：已调用 " + unsigned.name() + argsNote + "，结果：" + text + ")"));
                    append(contents, "user", parts);
                    continue;
                }
                JsonObject response = new JsonObject();
                response.addProperty("name", name);
                if (nativeIds.containsKey(id)) response.addProperty("id", nativeIds.get(id));
                JsonObject result = new JsonObject();
                result.addProperty("result", text);
                response.add("response", result);
                JsonObject part = new JsonObject();
                part.add("functionResponse", response);
                parts.add(part);
                append(contents, "user", parts);
            } else if ("user".equals(role)) {
                if (!text.isEmpty()) parts.add(textPart(text));
                append(contents, "user", parts);
            }
        }
        body.add("contents", contents);
        if (!system.isEmpty()) {
            JsonObject instruction = new JsonObject();
            instruction.add("parts", system);
            body.add("systemInstruction", instruction);
        }
        JsonObject config = new JsonObject();
        config.addProperty("temperature", spec.temperature());
        config.addProperty("maxOutputTokens", spec.maxTokens());
        applyThinking(config, spec);
        body.add("generationConfig", config);
        if (tools != null && !tools.isEmpty()) {
            JsonArray declarations = new JsonArray();
            for (JsonObject tool : tools) {
                if (tool == null) continue;
                JsonObject function = object(tool, "function");
                if (function == null) function = tool;
                String name = ChatProtocol.str(function, "name");
                if (name.isBlank()) continue;
                JsonObject declaration = new JsonObject();
                declaration.addProperty("name", name);
                declaration.addProperty("description", ChatProtocol.str(function, "description"));
                JsonObject schema = object(function, "parameters");
                if (schema != null) declaration.add("parametersJsonSchema", schema.deepCopy());
                declarations.add(declaration);
            }
            if (!declarations.isEmpty()) {
                JsonObject group = new JsonObject();
                group.add("functionDeclarations", declarations);
                JsonArray groups = new JsonArray();
                groups.add(group);
                body.add("tools", groups);
            }
        }
        return body;
    }

    private static void applyThinking(JsonObject config, ProviderSpec spec) {
        if (!spec.reasoningEnabled()) return;
        String model = spec.model() == null ? "" : spec.model();
        JsonObject thinking = new JsonObject();
        if (model.contains("gemini-3") || model.contains("gemini-4")) {
            if (ProviderSpec.REASONING_OFF.equals(spec.reasoningEffort())) {
                throw new IllegalArgumentException("Gemini 3/4 does not support disabling thinking; use default or low");
            }
            String level = ProviderSpec.REASONING_LOW.equals(spec.reasoningEffort()) ? "LOW" : "HIGH";
            if (ProviderSpec.REASONING_MEDIUM.equals(spec.reasoningEffort()) && model.contains("flash")) level = "MEDIUM";
            thinking.addProperty("thinkingLevel", level);
        } else {
            int budget = switch (spec.reasoningEffort()) {
                case ProviderSpec.REASONING_OFF -> 0;
                case ProviderSpec.REASONING_LOW -> 1024;
                case ProviderSpec.REASONING_MEDIUM -> 4096;
                default -> 16384;
            };
            thinking.addProperty("thinkingBudget", budget);
        }
        config.add("thinkingConfig", thinking);
    }

    @Override public void forceTool(JsonObject body, String toolName) {
        JsonObject config = new JsonObject();
        config.addProperty("mode", "ANY");
        com.google.gson.JsonArray allowed = new com.google.gson.JsonArray();
        allowed.add(toolName);
        config.add("allowedFunctionNames", allowed);
        JsonObject toolConfig = new JsonObject();
        toolConfig.add("functionCallingConfig", config);
        body.add("toolConfig", toolConfig);
    }

    @Override public LlmClient.ChatResult parseStream(InputStream body, LlmClient.StreamCallback onChunk) throws Exception {
        StringBuilder content = new StringBuilder();
        List<LlmClient.ToolCall> calls = new ArrayList<>();
        JsonObject[] usage = {null};
        boolean[] truncated = {false};
        ResponseDiagnostics.StopReason[] stopReason = {ResponseDiagnostics.StopReason.UNREPORTED};
        boolean[] candidateSeen = {false};
        String[] error = {null};
        ChatProtocol.forEachSseData(body, event -> {
            JsonObject failure = object(event, "error");
            if (failure != null) {
                String msg = ChatProtocol.str(failure, "message");
                error[0] = "Gemini stream error (code " + ChatProtocol.intOr(failure, "code", 0) + ")"
                        + (msg.isBlank() ? "" : ": " + msg);
                return;
            }
            JsonObject feedback = object(event, "promptFeedback");
            String blocked = ChatProtocol.str(feedback, "blockReason");
            if (!blocked.isBlank()) {
                error[0] = "Gemini prompt blocked: " + blocked;
                stopReason[0] = ResponseDiagnostics.stopReason(feedback.get("blockReason"));
            }
            JsonObject accounting = object(event, "usageMetadata");
            if (accounting != null) usage[0] = accounting.deepCopy();
            JsonArray candidates = array(event, "candidates");
            if (candidates == null || candidates.isEmpty() || !candidates.get(0).isJsonObject()) return;
            JsonObject candidate = candidates.get(0).getAsJsonObject();
            candidateSeen[0] = true;
            String finish = ChatProtocol.str(candidate, "finishReason");
            if (candidate.has("finishReason")) {
                stopReason[0] = ResponseDiagnostics.stopReason(candidate.get("finishReason"));
            }
            if ("MAX_TOKENS".equals(finish)) truncated[0] = true;
            else if (!finish.isEmpty() && !"STOP".equals(finish) && !"FINISH_REASON_UNSPECIFIED".equals(finish)) {
                error[0] = "Gemini response stopped: " + finish;
            }
            JsonArray parts = array(object(candidate, "content"), "parts");
            if (parts == null) return;
            for (JsonElement element : parts) {
                if (!element.isJsonObject()) continue;
                JsonObject part = element.getAsJsonObject();
                // Thought summaries are not ordinary dialogue and must not leak into spoken replies.
                if (part.has("thought") && part.get("thought").isJsonPrimitive()
                        && part.get("thought").getAsBoolean()) continue;
                String text = ChatProtocol.str(part, "text");
                if (!text.isEmpty()) {
                    content.append(text);
                    if (onChunk != null) onChunk.onChunk(text);
                }
                JsonObject call = object(part, "functionCall");
                if (call == null) continue;
                String name = ChatProtocol.str(call, "name");
                if (name.isEmpty()) continue;
                JsonObject args = object(call, "args");
                String nativeId = ChatProtocol.str(call, "id");
                String id = nativeId.isEmpty() ? "gemini-" + UUID.randomUUID() : nativeId;
                String arguments = args == null ? "{}" : args.toString();
                // Gemini sends a call whole, so its one piece is all of it.
                if (onChunk != null) onChunk.onToolDelta(id, name, arguments);
                calls.add(new LlmClient.ToolCall(id, name, arguments, part));
            }
        });
        ResponseDiagnostics diagnostics = new ResponseDiagnostics(stopReason[0],
                ResponseDiagnostics.count(usage[0], "promptTokenCount"),
                ResponseDiagnostics.count(usage[0], "candidatesTokenCount"),
                ResponseDiagnostics.count(usage[0], "thoughtsTokenCount"));
        if (error[0] != null) throw new LlmClient.ResponseException(error[0], diagnostics);
        if (!candidateSeen[0]) throw new LlmClient.ResponseException("Gemini stream contained no response candidate", diagnostics);
        return new LlmClient.ChatResult(content.toString(), List.copyOf(calls), truncated[0],
                parseUsage(usage[0]), diagnostics);
    }

    static LlmClient.Usage parseUsage(JsonObject usage) {
        if (usage == null) return LlmClient.Usage.NONE;
        int prompt = Math.max(0, ChatProtocol.intOr(usage, "promptTokenCount", 0));
        int completion = Math.max(0, ChatProtocol.intOr(usage, "candidatesTokenCount", 0));
        completion += Math.max(0, ChatProtocol.intOr(usage, "thoughtsTokenCount", 0));
        int cached = usage.has("cachedContentTokenCount")
                ? Math.max(0, ChatProtocol.intOr(usage, "cachedContentTokenCount", 0)) : -1;
        return new LlmClient.Usage(prompt, completion, cached, cached < 0 ? -1 : Math.max(0, prompt - cached));
    }

    private static JsonObject arguments(String text) {
        if (text.isBlank()) return new JsonObject();
        JsonElement parsed = JsonParser.parseString(text);
        if (!parsed.isJsonObject()) throw new IllegalArgumentException("Gemini function arguments must be one JSON object");
        return parsed.getAsJsonObject();
    }

    private static JsonObject textPart(String text) {
        JsonObject part = new JsonObject();
        part.addProperty("text", text);
        return part;
    }

    private static void append(JsonArray contents, String role, JsonArray parts) {
        if (parts.isEmpty()) return;
        if (!contents.isEmpty()) {
            JsonObject previous = contents.get(contents.size() - 1).getAsJsonObject();
            if (role.equals(ChatProtocol.str(previous, "role"))) {
                for (JsonElement part : parts) previous.getAsJsonArray("parts").add(part);
                return;
            }
        }
        JsonObject content = new JsonObject();
        content.addProperty("role", role);
        content.add("parts", parts);
        contents.add(content);
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static JsonArray array(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonArray() ? parent.getAsJsonArray(key) : null;
    }
}
