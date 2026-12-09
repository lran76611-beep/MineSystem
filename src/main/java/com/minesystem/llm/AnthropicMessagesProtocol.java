package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Anthropic {@code /v1/messages} dialect. Three shape differences from OpenAI:
 * the system prompt is a top-level field, tools declare {@code input_schema},
 * and tool results travel back as {@code tool_result} blocks inside a *user*
 * message rather than as a dedicated "tool" role.
 */
public class AnthropicMessagesProtocol implements ChatProtocol {

    public static final String API_VERSION = "2023-06-01";
    static final String THINKING_METADATA = "aisys_anthropic_thinking";

    @Override public String id() { return ANTHROPIC_MESSAGES; }

    @Override public String chatEndpoint(ProviderSpec spec) {
        return EndpointUrls.chatEndpoint(spec, id());
    }

    @Override public String modelsEndpoint(ProviderSpec spec) {
        return EndpointUrls.modelsEndpoint(spec, id());
    }

    @Override public void applyAuth(HttpRequest.Builder builder, ProviderSpec spec) {
        if (spec.apiKey() != null && !spec.apiKey().isBlank()) {
            builder.header("x-api-key", spec.apiKey().trim());
        }
        builder.header("anthropic-version", API_VERSION);
    }

    @Override public JsonObject buildBody(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools) {
        JsonObject body = new JsonObject();
        body.addProperty("model", spec.model());
        int budget = thinkingBudget(spec);
        int maxTokens = spec.maxTokens();
        if (budget > 0) {
            // Anthropic requires max_tokens to exceed the thinking budget, and
            // rejects a custom temperature while extended thinking is on.
            maxTokens = Math.max(maxTokens, budget + 1024);
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", "enabled");
            thinking.addProperty("budget_tokens", budget);
            body.add("thinking", thinking);
        }
        body.addProperty("max_tokens", maxTokens);
        body.addProperty("stream", true);
        if (budget <= 0) {
            body.addProperty("temperature", spec.temperature());
        }

        StringBuilder system = new StringBuilder();
        JsonArray out = new JsonArray();

        for (JsonObject message : TurnSequence.normalizeForWire(messages)) {
            String role = ChatProtocol.str(message, "role");
            switch (role) {
                case "system", "developer" -> appendLine(system, ChatProtocol.str(message, "content"));
                case "user" -> {
                    String text = ChatProtocol.str(message, "content");
                    if (!text.isBlank()) {
                        JsonObject block = new JsonObject();
                        block.addProperty("type", "text");
                        block.addProperty("text", text);
                        appendUserBlock(out, block, false);
                    }
                }
                case "assistant" -> {
                    JsonArray blocks = new JsonArray();
                    if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
                        java.util.Set<String> seenThinking = new java.util.HashSet<>();
                        for (JsonElement element : message.getAsJsonArray("tool_calls")) {
                            if (!element.isJsonObject()) continue;
                            JsonObject call = element.getAsJsonObject();
                            if (call.has(THINKING_METADATA) && call.get(THINKING_METADATA).isJsonObject()) {
                                JsonObject tm = call.getAsJsonObject(THINKING_METADATA);
                                String thinkingText = ChatProtocol.str(tm, "thinking");
                                String sig = ChatProtocol.str(tm, "signature");
                                if (!thinkingText.isEmpty() && !sig.isEmpty()
                                        && seenThinking.add(sig + "|" + thinkingText)) {
                                    JsonObject tb = new JsonObject();
                                    tb.addProperty("type", "thinking");
                                    tb.addProperty("thinking", thinkingText);
                                    tb.addProperty("signature", sig);
                                    blocks.add(tb);
                                }
                            }
                        }
                    }
                    String text = ChatProtocol.str(message, "content");
                    if (!text.isBlank()) {
                        JsonObject block = new JsonObject();
                        block.addProperty("type", "text");
                        block.addProperty("text", text);
                        blocks.add(block);
                    }
                    if (message.has("tool_calls") && message.get("tool_calls").isJsonArray()) {
                        for (JsonElement element : message.getAsJsonArray("tool_calls")) {
                            if (!element.isJsonObject()) continue;
                            JsonObject call = element.getAsJsonObject();
                            JsonObject function = call.getAsJsonObject("function");
                            JsonObject block = new JsonObject();
                            block.addProperty("type", "tool_use");
                            block.addProperty("id", ChatProtocol.str(call, "id"));
                            block.addProperty("name", ChatProtocol.str(function, "name"));
                            block.add("input", parseArguments(ChatProtocol.str(function, "arguments")));
                            blocks.add(block);
                        }
                    }
                    if (blocks.size() > 0) {
                        appendAssistantBlocks(out, blocks);
                    }
                }
                case "tool" -> {
                    JsonObject block = new JsonObject();
                    block.addProperty("type", "tool_result");
                    block.addProperty("tool_use_id", ChatProtocol.str(message, "tool_call_id"));
                    block.addProperty("content", ChatProtocol.str(message, "content"));
                    appendUserBlock(out, block, true);
                }
                default -> { /* unknown roles are dropped */ }
            }
        }

        if (system.length() > 0) {
            JsonArray systemBlocks = new JsonArray();
            JsonObject systemBlock = new JsonObject();
            systemBlock.addProperty("type", "text");
            systemBlock.addProperty("text", system.toString());
            markEphemeralCache(systemBlock);
            systemBlocks.add(systemBlock);
            body.add("system", systemBlocks);
        }
        applyMessageCacheBreakpoints(out);
        body.add("messages", out);
        if (tools != null && !tools.isEmpty()) {
            JsonArray converted = convertTools(tools);
            if (!converted.isEmpty()) {
                markEphemeralCache(converted.get(converted.size() - 1).getAsJsonObject());
            }
            body.add("tools", converted);
        }
        return body;
    }

    private static void markEphemeralCache(JsonObject target) {
        if (target == null) return;
        JsonObject cacheControl = new JsonObject();
        cacheControl.addProperty("type", "ephemeral");
        target.add("cache_control", cacheControl);
    }

    /**
     * Marks up to two cache breakpoints on the message list (previous turn's end for cross-turn hits,
     * and the current turn's end for multi-round tool loops), staying within Anthropic's 4-breakpoint limit
     * alongside tools + system. Never marks a thinking block (Anthropic forbids cache_control on thinking).
     */
    private static void applyMessageCacheBreakpoints(JsonArray messages) {
        if (messages == null || messages.isEmpty()) return;
        if (messages.size() >= 2) {
            markLastCacheableBlock(messages.get(messages.size() - 2).getAsJsonObject());
        }
        markLastCacheableBlock(messages.get(messages.size() - 1).getAsJsonObject());
    }

    private static void markLastCacheableBlock(JsonObject message) {
        if (message == null || !message.has("content") || !message.get("content").isJsonArray()) return;
        JsonArray blocks = message.getAsJsonArray("content");
        for (int i = blocks.size() - 1; i >= 0; i--) {
            JsonElement el = blocks.get(i);
            if (!el.isJsonObject()) continue;
            JsonObject block = el.getAsJsonObject();
            String type = ChatProtocol.str(block, "type");
            if ("thinking".equals(type) || "redacted_thinking".equals(type)) continue;
            markEphemeralCache(block);
            return;
        }
    }

    /** Removes all cache_control markers and flattens block-array system to plain string for relays that reject caching. */
    static boolean stripCacheControl(JsonObject body) {
        if (body == null) return false;
        boolean changed = false;
        if (body.has("system") && body.get("system").isJsonArray()) {
            StringBuilder flat = new StringBuilder();
            for (JsonElement el : body.getAsJsonArray("system")) {
                if (!el.isJsonObject()) continue;
                JsonObject block = el.getAsJsonObject();
                if (block.remove("cache_control") != null) changed = true;
                String text = ChatProtocol.str(block, "text");
                if (!text.isEmpty()) {
                    if (flat.length() > 0) flat.append('\n');
                    flat.append(text);
                }
            }
            body.addProperty("system", flat.toString());
            changed = true;
        }
        if (body.has("tools") && body.get("tools").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("tools")) {
                if (el.isJsonObject() && el.getAsJsonObject().remove("cache_control") != null) changed = true;
            }
        }
        if (body.has("messages") && body.get("messages").isJsonArray()) {
            for (JsonElement msgEl : body.getAsJsonArray("messages")) {
                if (!msgEl.isJsonObject()) continue;
                JsonObject msg = msgEl.getAsJsonObject();
                if (!msg.has("content") || !msg.get("content").isJsonArray()) continue;
                for (JsonElement blockEl : msg.getAsJsonArray("content")) {
                    if (blockEl.isJsonObject() && blockEl.getAsJsonObject().remove("cache_control") != null) changed = true;
                }
            }
        }
        return changed;
    }

    /** Thinking budget in tokens; 0 means "do not send thinking". */
    static int thinkingBudget(ProviderSpec spec) {
        if (spec == null) return 0;
        return switch (spec.reasoningEffort() == null ? ProviderSpec.REASONING_DEFAULT : spec.reasoningEffort()) {
            case ProviderSpec.REASONING_LOW -> 1024;
            case ProviderSpec.REASONING_MEDIUM -> 4096;
            case ProviderSpec.REASONING_HIGH -> 16384;
            default -> 0;
        };
    }

    /** Anthropic wants input_schema, not parameters. */
    static JsonArray convertTools(List<JsonObject> tools) {
        JsonArray arr = new JsonArray();
        for (JsonObject tool : tools) {
            JsonObject fn = tool.has("function") ? tool.getAsJsonObject("function") : tool;
            JsonObject converted = new JsonObject();
            converted.addProperty("name", ChatProtocol.str(fn, "name"));
            converted.addProperty("description", ChatProtocol.str(fn, "description"));
            if (fn.has("parameters")) {
                converted.add("input_schema", fn.get("parameters"));
            } else {
                JsonObject empty = new JsonObject();
                empty.addProperty("type", "object");
                converted.add("input_schema", empty);
            }
            arr.add(converted);
        }
        return arr;
    }

    private static JsonObject parseArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) return new JsonObject();
        try {
            JsonElement parsed = JsonParser.parseString(arguments);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    private static void appendUserBlock(JsonArray out, JsonObject block, boolean isToolResult) {
        if (!out.isEmpty()) {
            JsonObject last = out.get(out.size() - 1).getAsJsonObject();
            if ("user".equals(ChatProtocol.str(last, "role")) && last.has("content") && last.get("content").isJsonArray()) {
                JsonArray content = last.getAsJsonArray("content");
                if (!isToolResult) {
                    content.add(block);
                    return;
                }
                // Anthropic requires tool_result blocks to precede text blocks in a user message.
                JsonArray reordered = new JsonArray();
                boolean inserted = false;
                for (JsonElement el : content) {
                    boolean elIsToolResult = el.isJsonObject()
                            && "tool_result".equals(ChatProtocol.str(el.getAsJsonObject(), "type"));
                    if (!elIsToolResult && !inserted) {
                        reordered.add(block);
                        inserted = true;
                    }
                    reordered.add(el);
                }
                if (!inserted) reordered.add(block);
                last.add("content", reordered);
                return;
            }
        }
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "user");
        JsonArray content = new JsonArray();
        content.add(block);
        msg.add("content", content);
        out.add(msg);
    }

    private static void appendAssistantBlocks(JsonArray out, JsonArray blocks) {
        if (!out.isEmpty()) {
            JsonObject last = out.get(out.size() - 1).getAsJsonObject();
            if ("assistant".equals(ChatProtocol.str(last, "role")) && last.has("content") && last.get("content").isJsonArray()) {
                JsonArray content = last.getAsJsonArray("content");
                for (JsonElement el : blocks) content.add(el);
                return;
            }
        }
        JsonObject msg = new JsonObject();
        msg.addProperty("role", "assistant");
        msg.add("content", blocks);
        out.add(msg);
    }

    private static void appendLine(StringBuilder sb, String line) {
        if (line == null || line.isBlank()) return;
        if (sb.length() > 0) sb.append("\n");
        sb.append(line);
    }

    /** Not allowed together with extended thinking; the provider's refusal is the caller's cue. */
    @Override public void forceTool(JsonObject body, String toolName) {
        JsonObject choice = new JsonObject();
        choice.addProperty("type", "tool");
        choice.addProperty("name", toolName);
        body.add("tool_choice", choice);
    }

    @Override public LlmClient.ChatResult parseStream(InputStream body, LlmClient.StreamCallback onChunk) throws Exception {
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        // content_block index -> partial tool_use block
        Map<Integer, PartialBlock> blocks = new LinkedHashMap<>();
        Map<Integer, PartialThinking> thinkingBlocks = new LinkedHashMap<>();
        // max_tokens signals an incomplete answer; other stop reasons retain their own meaning.
        boolean[] truncated = {false};
        ResponseDiagnostics.StopReason[] stopReason = {ResponseDiagnostics.StopReason.UNREPORTED};
        // Anthropic splits the accounting in two: the prompt arrives with message_start, the answer
        // with message_delta. Both are captured and merged.
        JsonObject[] captured = {null};
        String[] error = {null};

        ChatProtocol.forEachSseData(body, event -> {
            String type = ChatProtocol.str(event, "type");
            switch (type) {
                case "error" -> {
                    JsonObject err = event.getAsJsonObject("error");
                    String msg = ChatProtocol.str(err, "message");
                    error[0] = msg.isBlank() ? "Anthropic stream error" : msg;
                }
                case "message_start" -> {
                    JsonObject message = event.getAsJsonObject("message");
                    JsonObject usage = message == null ? null : message.getAsJsonObject("usage");
                    if (usage != null) captured[0] = usage.deepCopy();
                }
                case "message_delta" -> {
                    JsonObject usage = event.getAsJsonObject("usage");
                    if (usage != null) {
                        if (captured[0] == null) captured[0] = usage.deepCopy();
                        else if (usage.has("output_tokens")) captured[0].add("output_tokens", usage.get("output_tokens"));
                    }
                    JsonObject delta = event.getAsJsonObject("delta");
                    if (delta != null && delta.has("stop_reason")) {
                        stopReason[0] = ResponseDiagnostics.stopReason(delta.get("stop_reason"));
                        if ("max_tokens".equals(ChatProtocol.str(delta, "stop_reason"))) truncated[0] = true;
                    }
                }
                case "content_block_start" -> {
                    JsonObject block = event.getAsJsonObject("content_block");
                    if (block == null) return;
                    String blockType = ChatProtocol.str(block, "type");
                    int index = intOf(event, "index", blocks.size() + thinkingBlocks.size());
                    if ("tool_use".equals(blockType)) {
                        PartialBlock partial = blocks.computeIfAbsent(index, k -> new PartialBlock());
                        partial.id = ChatProtocol.str(block, "id");
                        partial.name = ChatProtocol.str(block, "name");
                    } else if ("thinking".equals(blockType)) {
                        thinkingBlocks.computeIfAbsent(index, k -> new PartialThinking());
                    }
                }
                case "content_block_delta" -> {
                    JsonObject delta = event.getAsJsonObject("delta");
                    if (delta == null) return;
                    String deltaType = ChatProtocol.str(delta, "type");
                    if ("text_delta".equals(deltaType)) {
                        String text = ChatProtocol.str(delta, "text");
                        if (!text.isEmpty()) {
                            content.append(text);
                            if (onChunk != null) onChunk.onChunk(text);
                        }
                    } else if ("input_json_delta".equals(deltaType)) {
                        int index = intOf(event, "index", 0);
                        PartialBlock partial = blocks.computeIfAbsent(index, k -> new PartialBlock());
                        String piece = ChatProtocol.str(delta, "partial_json");
                        partial.arguments.append(piece);
                        if (onChunk != null && !piece.isEmpty())
                            onChunk.onToolDelta(String.valueOf(index), partial.name == null ? "" : partial.name, piece);
                    } else if ("thinking_delta".equals(deltaType)) {
                        int index = intOf(event, "index", 0);
                        String piece = ChatProtocol.str(delta, "thinking");
                        if (!piece.isEmpty()) {
                            thinkingBlocks.computeIfAbsent(index, k -> new PartialThinking()).thinking.append(piece);
                            reasoning.append(piece);
                        }
                    } else if ("signature_delta".equals(deltaType)) {
                        int index = intOf(event, "index", 0);
                        String sig = ChatProtocol.str(delta, "signature");
                        if (!sig.isEmpty()) {
                            thinkingBlocks.computeIfAbsent(index, k -> new PartialThinking()).signature.append(sig);
                        }
                    }
                }
                default -> { /* message_start/stop, ping, etc. need no handling */ }
            }
        });

        JsonObject thinkingMeta = null;
        for (PartialThinking pt : thinkingBlocks.values()) {
            if (pt.thinking.length() > 0 && pt.signature.length() > 0) {
                thinkingMeta = new JsonObject();
                thinkingMeta.addProperty("type", "thinking");
                thinkingMeta.addProperty("thinking", pt.thinking.toString());
                thinkingMeta.addProperty("signature", pt.signature.toString());
                break;
            }
        }

        List<LlmClient.ToolCall> calls = new ArrayList<>();
        for (PartialBlock block : blocks.values()) {
            if (block.id == null || block.id.isEmpty()) continue;
            calls.add(new LlmClient.ToolCall(block.id, block.name == null ? "" : block.name,
                    block.arguments.toString(), null, thinkingMeta));
        }
        ResponseDiagnostics diagnostics = new ResponseDiagnostics(stopReason[0],
                ResponseDiagnostics.anthropicInputTokens(captured[0]),
                ResponseDiagnostics.count(captured[0], "output_tokens"), -1);
        if (error[0] != null) throw new LlmClient.ResponseException(error[0], diagnostics);
        return new LlmClient.ChatResult(content.toString(), calls, truncated[0],
                ChatProtocol.parseUsage(captured[0]), diagnostics, reasoning.toString());
    }

    private static int intOf(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static class PartialBlock {
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }

    private static class PartialThinking {
        final StringBuilder thinking = new StringBuilder();
        final StringBuilder signature = new StringBuilder();
    }
}
