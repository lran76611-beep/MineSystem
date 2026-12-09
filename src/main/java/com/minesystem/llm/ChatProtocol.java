package com.minesystem.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.function.Consumer;

/**
 * Wire dialect for one LLM endpoint. The mod's internal conversation format is
 * always OpenAI chat messages (what {@code ChatStore} stores); a protocol only
 * translates that to/from its own wire shape, in request construction and
 * stream parsing. Adding an endpoint style means adding one implementation.
 */
public interface ChatProtocol {

    String OPENAI_CHAT = "openai_chat";
    String OPENAI_RESPONSES = "openai_responses";
    String ANTHROPIC_MESSAGES = "anthropic_messages";
    String GEMINI = "gemini";

    String id();

    /** Full URL for a streaming chat request. */
    String chatEndpoint(ProviderSpec spec);

    /** Full URL for the model catalog. */
    String modelsEndpoint(ProviderSpec spec);

    /** Adds this protocol's auth/version headers. */
    void applyAuth(HttpRequest.Builder builder, ProviderSpec spec);

    /** Builds the request body from internal (OpenAI chat) messages. */
    JsonObject buildBody(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools);

    /**
     * Parses the SSE response body, emitting text deltas through {@code onChunk},
     * and returns the assembled content plus any tool calls.
     */
    LlmClient.ChatResult parseStream(InputStream body, LlmClient.StreamCallback onChunk) throws Exception;

    /**
     * Requires the model to answer with a call to {@code toolName} and nothing else.
     *
     * <p>Applied to a body {@link #buildBody} already built that declares the tool. Relays do not
     * all honour it; the caller treats a refusal, or an answer without the call, as unsupported.
     */
    void forceTool(JsonObject body, String toolName);

    static ChatProtocol of(String id) {
        if (id == null) return new OpenAiChatProtocol();
        return switch (id) {
            case OPENAI_RESPONSES -> new OpenAiResponsesProtocol();
            case ANTHROPIC_MESSAGES -> new AnthropicMessagesProtocol();
            case GEMINI -> new GeminiProtocol();
            default -> new OpenAiChatProtocol();
        };
    }

    /** Human-facing protocol names, for the settings dropdown. */
    static List<String> allIds() {
        return List.of(OPENAI_CHAT, OPENAI_RESPONSES, ANTHROPIC_MESSAGES, GEMINI);
    }

    /** Null-safe string read from a JSON object. */
    static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Reads the provider's token accounting out of a {@code usage} object.
     *
     * <p>Three dialects say the same thing: DeepSeek reports {@code prompt_cache_hit_tokens} and
     * {@code prompt_cache_miss_tokens} at the top level, the OpenAI family nests
     * {@code cached_tokens} inside {@code prompt_tokens_details}, and Anthropic calls the hit
     * Cache counters are kept at -1 when the endpoint does not report caching rather than becoming
     * zero, because an endpoint that reports no cache at all is different from one that reports a
     * miss - reading the first as "0% cached" would make a working cache look broken. Prompt and
     * completion counts use zero for a missing field because they are ordinary usage defaults.
     *
     * <p>Anthropic's {@code input_tokens} counts only the tokens its cache neither served nor
     * accepted, so the prompt size is {@code input_tokens + cache_read_input_tokens +
     * cache_creation_input_tokens}. On the OpenAI side {@code prompt_tokens} already includes the
     * cached part, so it wins wherever it is present and is never summed with the counters above.
     * Anthropic reporting a cache write with no read is a measured zero, not an unreported cache.
     */
    static LlmClient.Usage parseUsage(JsonObject usage) {
        if (usage == null) return LlmClient.Usage.NONE;

        int read = nonNegative(usage, "cache_read_input_tokens");
        int creation = nonNegative(usage, "cache_creation_input_tokens");

        // Prompt size. The OpenAI family's prompt_tokens is the whole prompt; Anthropic's
        // input_tokens is only the part of it that no cache counter accounts for.
        int prompt;
        if (hasValue(usage, "prompt_tokens")) {
            prompt = nonNegative(usage, "prompt_tokens");
        } else {
            prompt = nonNegative(usage, "input_tokens") + read + creation;
        }

        int completion = hasValue(usage, "completion_tokens")
                ? nonNegative(usage, "completion_tokens")
                : nonNegative(usage, "output_tokens");

        // Cached tokens, in the spellings that exist. A field that is present but negative is a
        // count of zero rather than an absent one: the endpoint did report caching.
        int cached = -1;
        JsonObject chatDetails = child(usage, "prompt_tokens_details");
        if (hasValue(usage, "prompt_cache_hit_tokens")) {
            cached = nonNegative(usage, "prompt_cache_hit_tokens");
        } else if (hasValue(usage, "cache_read_input_tokens")) {
            cached = read;
        } else if (chatDetails != null && hasValue(chatDetails, "cached_tokens")) {
            cached = nonNegative(chatDetails, "cached_tokens");
        } else if (chatDetails != null && hasValue(chatDetails, "prompt_cache_hit_tokens")) {
            cached = nonNegative(chatDetails, "prompt_cache_hit_tokens");
        }
        if (cached < 0) {
            JsonObject responsesDetails = child(usage, "input_tokens_details");
            if (responsesDetails != null && hasValue(responsesDetails, "cached_tokens")) {
                cached = nonNegative(responsesDetails, "cached_tokens");
            }
        }
        // A write with no read is Anthropic saying the prompt went into the cache rather than came
        // out of it - zero hits measured, not a cache that was never reported.
        if (cached < 0 && hasValue(usage, "cache_creation_input_tokens")) cached = 0;

        // Only DeepSeek reports the miss explicitly (at top level or inside prompt_tokens_details);
        // elsewhere it is what the prompt did not serve from cache.
        int miss = -1;
        if (hasValue(usage, "prompt_cache_miss_tokens")) {
            miss = nonNegative(usage, "prompt_cache_miss_tokens");
        } else if (chatDetails != null && hasValue(chatDetails, "prompt_cache_miss_tokens")) {
            miss = nonNegative(chatDetails, "prompt_cache_miss_tokens");
        }
        if (miss < 0 && cached >= 0) miss = Math.max(0, prompt - cached);

        return new LlmClient.Usage(prompt, completion, cached, miss);
    }

    /**
     * Reads an optional provider-reported monetary cost from {@code usage} (e.g. OpenRouter's
     * {@code usage.cost} or relay {@code usage.total_cost}), or {@code null} when absent.
     */
    static BigDecimal parseReportedCost(JsonObject usage) {
        if (usage == null) return null;
        for (String key : new String[]{"cost", "total_cost"}) {
            if (!hasValue(usage, key)) continue;
            try {
                BigDecimal val = new BigDecimal(usage.get(key).getAsString().trim());
                if (val.compareTo(BigDecimal.ZERO) >= 0) return val;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Null-safe int read, with a fallback for a field that is missing or not a number. */
    static int intOr(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    /** True when the object carries this field with a real value: present and not JSON null. */
    private static boolean hasValue(JsonObject obj, String key) {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull();
    }

    /** Read of a field that is already known to be present, clamped at zero. */
    private static int nonNegative(JsonObject obj, String key) {
        return Math.max(0, intOr(obj, key, 0));
    }

    /** The member as a JSON object, or null when it is absent or another kind of value. */
    private static JsonObject child(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) return null;
        return obj.getAsJsonObject(key);
    }

    /**
     * Feeds each SSE {@code data:} payload to the handler as parsed JSON.
     * Comment lines and the OpenAI {@code [DONE]} sentinel are skipped.
     */
    static void forEachSseData(InputStream stream, Consumer<JsonObject> handler) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith(":") || trimmed.startsWith("event:")) continue;
                if (!trimmed.startsWith("data:")) continue;
                String data = trimmed.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                try {
                    JsonObject obj = JsonParser.parseString(data).getAsJsonObject();
                    handler.accept(obj);
                } catch (Exception ignored) {
                    // A malformed event should not abort the whole stream.
                }
            }
        }
    }
}
