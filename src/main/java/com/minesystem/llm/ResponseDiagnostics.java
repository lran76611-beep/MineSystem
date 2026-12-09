package com.minesystem.llm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.util.Locale;

/** Bounded, provider-neutral response facts safe to keep with a completed chat turn. */
public record ResponseDiagnostics(StopReason stopReason, int inputTokens, int outputTokens,
                                  int reasoningTokens, int requestedMaxOutputTokens) {
    public enum StopReason {
        UNREPORTED,
        STOP,
        TOOL_CALLS,
        FUNCTION_CALL,
        LENGTH,
        MAX_OUTPUT_TOKENS,
        MAX_TOKENS,
        CONTENT_FILTER,
        CONTEXT_WINDOW_EXCEEDED,
        END_TURN,
        STOP_SEQUENCE,
        PAUSE_TURN,
        REFUSAL,
        SAFETY,
        RECITATION,
        BLOCKLIST,
        PROHIBITED_CONTENT,
        SPII,
        MALFORMED_FUNCTION_CALL,
        OTHER_INCOMPLETE,
        OTHER
    }

    public static final ResponseDiagnostics UNKNOWN = new ResponseDiagnostics(
            StopReason.UNREPORTED, -1, -1, -1, -1);

    public ResponseDiagnostics {
        stopReason = stopReason == null ? StopReason.UNREPORTED : stopReason;
        inputTokens = knownOrUnknown(inputTokens);
        outputTokens = knownOrUnknown(outputTokens);
        reasoningTokens = knownOrUnknown(reasoningTokens);
        requestedMaxOutputTokens = knownOrUnknown(requestedMaxOutputTokens);
    }

    /** Convenience when the request's output budget is not available. */
    public ResponseDiagnostics(StopReason stopReason, int inputTokens, int outputTokens,
                               int reasoningTokens) {
        this(stopReason, inputTokens, outputTokens, reasoningTokens, -1);
    }

    public ResponseDiagnostics withRequestedMaxOutputTokens(int limit) {
        return new ResponseDiagnostics(stopReason, inputTokens, outputTokens, reasoningTokens, limit);
    }

    static int count(JsonObject object, String key) {
        return object == null || !object.has(key) ? -1 : count(object.get(key));
    }

    /** Reads only non-negative integral JSON numbers; absent, malformed and overflowing values stay unknown. */
    static int count(JsonElement value) {
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) return -1;
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (!primitive.isNumber()) return -1;
        try {
            int count = new BigDecimal(primitive.getAsString()).intValueExact();
            return count < 0 ? -1 : count;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return -1;
        }
    }

    static JsonObject object(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonObject()
                ? parent.getAsJsonObject(key) : null;
    }

    /** Converts only an allowlisted provider code to an enum; unsupported text is never retained. */
    static StopReason stopReason(JsonElement raw) {
        if (raw == null || raw.isJsonNull()) return StopReason.UNREPORTED;
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) return StopReason.OTHER;
        String code;
        try {
            code = raw.getAsString().toUpperCase(Locale.ROOT);
        } catch (RuntimeException ignored) {
            return StopReason.OTHER;
        }
        return switch (code) {
            case "STOP" -> StopReason.STOP;
            case "TOOL_CALLS", "TOOL_USE" -> StopReason.TOOL_CALLS;
            case "FUNCTION_CALL" -> StopReason.FUNCTION_CALL;
            case "LENGTH" -> StopReason.LENGTH;
            case "MAX_OUTPUT_TOKENS" -> StopReason.MAX_OUTPUT_TOKENS;
            case "MAX_TOKENS" -> StopReason.MAX_TOKENS;
            case "CONTENT_FILTER" -> StopReason.CONTENT_FILTER;
            case "CONTEXT_WINDOW_EXCEEDED", "MODEL_CONTEXT_WINDOW_EXCEEDED" -> StopReason.CONTEXT_WINDOW_EXCEEDED;
            case "END_TURN" -> StopReason.END_TURN;
            case "STOP_SEQUENCE" -> StopReason.STOP_SEQUENCE;
            case "PAUSE_TURN" -> StopReason.PAUSE_TURN;
            case "REFUSAL" -> StopReason.REFUSAL;
            case "SAFETY" -> StopReason.SAFETY;
            case "RECITATION" -> StopReason.RECITATION;
            case "BLOCKLIST" -> StopReason.BLOCKLIST;
            case "PROHIBITED_CONTENT" -> StopReason.PROHIBITED_CONTENT;
            case "SPII" -> StopReason.SPII;
            case "MALFORMED_FUNCTION_CALL" -> StopReason.MALFORMED_FUNCTION_CALL;
            case "OTHER_INCOMPLETE" -> StopReason.OTHER_INCOMPLETE;
            case "OTHER" -> StopReason.OTHER;
            case "", "UNREPORTED", "UNSPECIFIED", "FINISH_REASON_UNSPECIFIED" -> StopReason.UNREPORTED;
            default -> StopReason.OTHER;
        };
    }

    static StopReason incompleteReason(JsonElement raw) {
        StopReason reason = stopReason(raw);
        return reason == StopReason.UNREPORTED || reason == StopReason.OTHER
                ? StopReason.OTHER_INCOMPLETE : reason;
    }

    static int anthropicInputTokens(JsonObject usage) {
        if (usage == null) return -1;
        int input = count(usage, "input_tokens");
        if (input < 0) return -1;
        int cacheRead = optionalCount(usage, "cache_read_input_tokens");
        int cacheCreation = optionalCount(usage, "cache_creation_input_tokens");
        if (cacheRead < 0 || cacheCreation < 0) return -1;
        long total = (long) input + cacheRead + cacheCreation;
        return total > Integer.MAX_VALUE ? -1 : (int) total;
    }

    private static int optionalCount(JsonObject object, String key) {
        return object.has(key) ? count(object.get(key)) : 0;
    }

    private static int knownOrUnknown(int value) {
        return value < 0 ? -1 : value;
    }
}
