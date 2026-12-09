package com.minesystem.llm;

import com.google.gson.*;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class LlmClient {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();
    /** Short backoff schedule for transient upstream gateway failures (502/503/504) before any tokens stream. */
    static final long[] TRANSIENT_RETRY_DELAYS_MS = {1000L, 2500L};
    private final HttpClient client;
    private final AtomicInteger minimumOutputTokens = new AtomicInteger();

    public LlmClient() {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public interface StreamCallback {
        void onChunk(String chunk);

        /**
         * A piece of a tool call's arguments as it streams.
         *
         * @param key   identifies the call within this response; stable across its pieces
         * @param name  the tool's name as far as it is known, possibly empty for the first piece
         * @param delta the next piece of the arguments JSON
         */
        default void onToolDelta(String key, String name, String delta) {
        }
    }

    /** The tool the next request must call, or null; set only for the span of {@link #chatForcing}. */
    private volatile String forcedTool;

    /**
     * One request that must answer by calling {@code toolName}.
     *
     * <p>Goes through {@link #chat} so a client substituted in tests sees an ordinary request; the
     * real client adds the protocol's own tool-choice field while building the body.
     */
    public ChatResult chatForcing(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools,
                                  String toolName, StreamCallback onChunk) throws Exception {
        forcedTool = toolName;
        String key = forcingKey(spec);
        forcingWithoutThinking = FORCING_WITHOUT_THINKING.contains(key);
        try {
            try {
                return chat(spec, messages, tools, onChunk);
            } catch (IOException refused) {
                // DeepSeek refuses a forced tool call while thinking is on (its default): HTTP 400 "Thinking mode
                // does not support this tool_choice". The key works. The request goes again with the tool offered
                // but not forced, thinking kept: turning thinking off instead made the route analysis worse. A caller
                // that needs the call already asks again when a reply comes back without it.
                if (forcingWithoutThinking || !isThinkingToolChoiceRefusal(refused)) throw refused;
                FORCING_WITHOUT_THINKING.add(key);
                forcingWithoutThinking = true;
                return chat(spec, messages, tools, onChunk);
            }
        } finally {
            forcedTool = null;
            forcingWithoutThinking = false;
        }
    }

    /** Providers that refused a forced tool call while thinking; their later "forced" requests only offer the tool. */
    private static final Set<String> FORCING_WITHOUT_THINKING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> OMIT_TEMPERATURE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> USE_MAX_COMPLETION_TOKENS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> OMIT_STREAM_OPTIONS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> OMIT_REASONING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> OMIT_CACHE_CONTROL = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Set only for the span of {@link #chatForcing}: the tool is offered, not forced, and thinking stays as configured. */
    private volatile boolean forcingWithoutThinking;

    static String forcingKey(ProviderSpec spec) {
        if (spec == null) return "";
        String protocol;
        try { protocol = spec.dialect().id(); } catch (RuntimeException unknown) { protocol = ""; }
        return protocol + "|" + spec.baseUrl() + "|" + spec.model();
    }

    /** Provider refusal of a forced tool choice (e.g. thinking mode or functionCallingConfig). */
    static boolean isThinkingToolChoiceRefusal(Exception failure) {
        String message = failure == null ? null : failure.getMessage();
        if (message == null || !message.regionMatches(true, 0, "HTTP 400 ", 0, 9)) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("functioncallingconfig")) return true;
        return lower.contains("tool_choice") && (lower.contains("thinking")
                || lower.contains("thought")
                || lower.contains("not support")
                || lower.contains("unsupported")
                || lower.contains("not allowed")
                || lower.contains("may not be enabled")
                || lower.contains("force"));
    }



    /**
     * One tool call the model asked for.
     *
     * @param id        the provider's call id; a tool result is matched to its call by this
     * @param name      the tool
     * @param arguments the arguments as the model sent them, which may be a concatenation of several
     *                  objects - see {@link ToolArguments}
     */
    public record ToolCall(String id, String name, String arguments, JsonObject geminiPart, JsonObject anthropicThinking) {

        public ToolCall {
            geminiPart = geminiPart == null ? null : geminiPart.deepCopy();
            anthropicThinking = anthropicThinking == null ? null : anthropicThinking.deepCopy();
        }

        public ToolCall(String id, String name, String arguments, JsonObject geminiPart) {
            this(id, name, arguments, geminiPart, null);
        }

        public ToolCall(String id, String name, String arguments) {
            this(id, name, arguments, null, null);
        }

        /** Signed native parts survive history without sharing mutable provider JSON. */
        @Override public JsonObject geminiPart() {
            return geminiPart == null ? null : geminiPart.deepCopy();
        }

        /** Signed Anthropic thinking block survives history without sharing mutable provider JSON. */
        @Override public JsonObject anthropicThinking() {
            return anthropicThinking == null ? null : anthropicThinking.deepCopy();
        }

        /**
         * The id for one result of this call.
         *
         * <p>A call whose arguments held several objects is run once per object, and two results under
         * one id would collide - the transcript pairs them by id. The suffix keeps them distinct while
         * still naming the call they came from.
         */
        public String resultId(int index, int total) {
            return total <= 1 ? id : id + "-" + index;
        }
    }
    /**
     * What the provider said this request cost.
     *
     * <p>{@code cached} and {@code miss} are -1 when the endpoint does not report caching at all.
     * That is deliberately different from reporting zero: the relay serving one of the sources this
     * was measured against returns a usage object with no cache fields in it, and reading that as
     * "0% cached" would make a working cache look broken. Unknown is not zero.
     *
     * @param prompt     tokens sent
     * @param completion tokens answered
     * @param cached     tokens served from the provider's cache, or -1 when not reported
     * @param miss       tokens charged at full price, or -1 when not reported
     */
    public record Usage(int prompt, int completion, int cached, int miss) {

        /** No accounting: a protocol that does not report it, or an endpoint that said nothing. */
        public static final Usage NONE = new Usage(0, 0, -1, -1);

        /** True when the provider reported anything at all. */
        public boolean reported() {
            return prompt > 0 || completion > 0;
        }

        /** True when this endpoint reports cache hits, which not all of them do. */
        public boolean cacheReported() {
            return cached >= 0 && miss >= 0;
        }

        /**
         * The share of the prompt that came from cache, or -1 when it cannot be computed.
         *
         * <p>The denominator is the provider's own two numbers rather than {@code prompt}, because
         * those are what it billed against - and because they are the pair that adds up.
         */
        public double hitRate() {
            if (!cacheReported()) return -1;
            if (cached + miss == 0) return 0.0;
            return (double) cached / (cached + miss);
        }
    }

    /**
     * One assistant turn.
     *
     * @param truncated true when the provider reports an incomplete response; it is not proof that
     *                  an output limit was exhausted. OpenAI Chat's {@code length} can also
     *                  reflect context exhaustion; Responses reports distinct incomplete reasons.
     * @param usage what the provider said the request cost
     * @param diagnostics bounded, provider-neutral response metadata, never null
     */
    public record ChatResult(String content, List<ToolCall> toolCalls, boolean truncated,
                             Usage usage, ResponseDiagnostics diagnostics, String reasoning,
                             BigDecimal reportedCost) {

        public ChatResult {
            diagnostics = diagnostics == null ? ResponseDiagnostics.UNKNOWN : diagnostics;
            reasoning = reasoning == null ? "" : reasoning;
        }

        /** Without provider-reported cost: the common protocol result shape. */
        public ChatResult(String content, List<ToolCall> toolCalls, boolean truncated,
                          Usage usage, ResponseDiagnostics diagnostics, String reasoning) {
            this(content, toolCalls, truncated, usage, diagnostics, reasoning, null);
        }

        /** Without reasoning: the protocols that do not return it separately. */
        public ChatResult(String content, List<ToolCall> toolCalls, boolean truncated,
                          Usage usage, ResponseDiagnostics diagnostics) {
            this(content, toolCalls, truncated, usage, diagnostics, "", null);
        }

        /** Compatibility constructor for callers that supply accounting but no diagnostics. */
        public ChatResult(String content, List<ToolCall> toolCalls, boolean truncated, Usage usage) {
            this(content, toolCalls, truncated, usage, ResponseDiagnostics.UNKNOWN);
        }

        /** Convenience for the common case of a reply that finished normally. */
        public ChatResult(String content, List<ToolCall> toolCalls) {
            this(content, toolCalls, false, Usage.NONE, ResponseDiagnostics.UNKNOWN);
        }

        /** Convenience for a protocol that has the shape but no accounting. */
        public ChatResult(String content, List<ToolCall> toolCalls, boolean truncated) {
            this(content, toolCalls, truncated, Usage.NONE, ResponseDiagnostics.UNKNOWN);
        }
    }

    /** Preserves an existing protocol failure while carrying only bounded diagnostic facts. */
    public static final class ResponseException extends IOException {
        private ResponseDiagnostics diagnostics;

        public ResponseException(String message, ResponseDiagnostics diagnostics) {
            super(message);
            this.diagnostics = diagnostics == null ? ResponseDiagnostics.UNKNOWN : diagnostics;
        }

        public ResponseDiagnostics diagnostics() { return diagnostics; }

        void observeRequest(ChatProtocol protocol, JsonObject body) {
            try { diagnostics = diagnostics.withRequestedMaxOutputTokens(requestedMaxOutputTokens(protocol, body)); }
            catch (RuntimeException | LinkageError ignored) {
                // The original protocol failure, not the observation, remains authoritative.
            }
        }
    }

    /** Thrown when a stream is cancelled by the user rather than failing. */
    public static class CancelledException extends Exception {
        public CancelledException(String message) {
            super(message);
        }
    }

    /** Response body of the in-flight request, so a user can abort it. */
    private volatile java.io.InputStream activeStream;
    private volatile boolean cancelled;
    private final Object cancelLock = new Object();

    /** Aborts the in-flight request; the reading loop or retry backoff will throw. */
    public void cancel() {
        cancelled = true;
        synchronized (cancelLock) {
            cancelLock.notifyAll();
        }
        java.io.InputStream stream = activeStream;
        if (stream != null) {
            try {
                stream.close();
            } catch (Exception ignored) {
                // Closing is best-effort; the read loop reports the failure.
            }
        }
    }

    /** Clears the cancel flag before starting a new request. */
    public void resetCancel() {
        cancelled = false;
        activeStream = null;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    static boolean isTransientGatewayStatus(int status) {
        return status == 502 || status == 503 || status == 504;
    }

    /** Overridable retry schedule for tests; production uses {@link #TRANSIENT_RETRY_DELAYS_MS}. */
    long[] transientRetryDelaysMs() {
        return TRANSIENT_RETRY_DELAYS_MS;
    }

    void awaitRetryDelay(long delayMs) throws CancelledException {
        if (delayMs <= 0L) {
            if (cancelled) throw new CancelledException("cancelled during retry backoff");
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
        synchronized (cancelLock) {
            while (!cancelled) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0L) break;
                long millis = remainingNanos / 1_000_000L;
                int nanos = (int) (remainingNanos % 1_000_000L);
                try {
                    cancelLock.wait(millis, nanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CancelledException("interrupted during retry backoff");
                }
            }
            if (cancelled) throw new CancelledException("cancelled during retry backoff");
        }
    }

    public ChatResult chat(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools, StreamCallback onChunk) throws Exception {
        long startedAt = System.currentTimeMillis();
        boolean forcedRequest = forcedTool != null;
        try { DeepSeekBalanceClient.shared().onRequestStarting(spec); }
        catch (RuntimeException | LinkageError ignored) {}
        ChatProtocol protocol = spec.dialect();
        String url = protocol.chatEndpoint(spec);
        JsonObject body = buildRequestBody(spec, messages, tools);
        String key = forcingKey(spec);
        applyLearnedCompat(protocol, key, body);

        boolean retriedGeminiV1Beta = false;
        boolean retriedAnthropicBearer = false;
        int compatRetries = 0;
        int transientRetries = 0;

        HttpResponse<java.io.InputStream> response;
        while (true) {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(180)) // thinking 模型流式响应可能很久
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8));

            protocol.applyAuth(reqBuilder, spec);
            if (ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())
                    && (retriedAnthropicBearer || EndpointUrls.prefersAnthropicBearer(spec))
                    && !EndpointUrls.isOfficialAnthropicUrl(url)
                    && spec.apiKey() != null && !spec.apiKey().isBlank()) {
                reqBuilder.setHeader("Authorization", "Bearer " + spec.apiKey().trim());
            }

            if (cancelled) throw new CancelledException("cancelled before send");

            response = client.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status >= 200 && status < 300) break;

            String errBody;
            try (var is = response.body()) {
                errBody = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }

            if (status == 404 && !retriedGeminiV1Beta && ChatProtocol.GEMINI.equals(protocol.id())
                    && url.contains("/v1/models")) {
                EndpointUrls.recordGeminiV1BetaFallback(spec);
                url = url.replace("/v1/models", "/v1beta/models");
                retriedGeminiV1Beta = true;
                continue;
            }
            if (status == 401 && !retriedAnthropicBearer
                    && ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())
                    && !EndpointUrls.isOfficialAnthropicUrl(url)
                    && spec.apiKey() != null && !spec.apiKey().isBlank()) {
                EndpointUrls.recordAnthropicBearerFallback(spec);
                retriedAnthropicBearer = true;
                continue;
            }
            if (status == 400 && compatRetries < 4 && learnAndApply400Compat(protocol, key, body, errBody)) {
                compatRetries++;
                continue;
            }
            long[] retryDelays = transientRetryDelaysMs();
            if (isTransientGatewayStatus(status) && retryDelays != null && transientRetries < retryDelays.length) {
                long delayMs = retryDelays[transientRetries++];
                LOGGER.warn("[minesystem] transient HTTP {} from LLM ({}); retrying {}/{} in {}ms",
                        status, url, transientRetries, retryDelays.length, delayMs);
                awaitRetryDelay(delayMs);
                continue;
            }

            if (errBody.length() > 300) errBody = errBody.substring(0, 300) + "...";
            throw new IOException("HTTP " + status + " from LLM (" + url + "): " + errBody);
        }

        activeStream = response.body();
        try {
            ChatResult result = protocol.parseStream(activeStream, onChunk);
            if (cancelled) throw new CancelledException("cancelled");
            try {
                ResponseDiagnostics diagnostics = result.diagnostics().withRequestedMaxOutputTokens(
                        requestedMaxOutputTokens(protocol, body));
                ChatResult enriched = new ChatResult(result.content(), result.toolCalls(), result.truncated(),
                        result.usage(), diagnostics, result.reasoning(), result.reportedCost());
                try {
                    LlmUsageTracker.shared().record(spec, enriched.usage(), diagnostics,
                            enriched.reportedCost(), System.currentTimeMillis() - startedAt, forcedRequest);
                } catch (RuntimeException | LinkageError ignored) {}
                return enriched;
            } catch (RuntimeException | LinkageError ignored) {
                // A diagnostic observation must never discard a successfully parsed response.
                try {
                    LlmUsageTracker.shared().record(spec, result.usage(), result.diagnostics(),
                            result.reportedCost(), System.currentTimeMillis() - startedAt, forcedRequest);
                } catch (RuntimeException | LinkageError ignoredInner) {}
                return result;
            }

        } catch (CancelledException e) {
            throw e;
        } catch (Exception e) {
            // Closing the stream to cancel surfaces as an IOException here.
            if (cancelled) throw new CancelledException("cancelled");
            if (e instanceof ResponseException failure) failure.observeRequest(protocol, body);
            throw e;
        } finally {
            activeStream = null;
        }
    }

    /** Builds and merges a request body before applying this client's optional output-token floor. */
    protected final JsonObject buildRequestBody(ProviderSpec spec, List<JsonObject> messages, List<JsonObject> tools) {
        ChatProtocol protocol = spec.dialect();
        JsonObject body = protocol.buildBody(spec, messages, tools);
        String forced = forcedTool;
        // A provider that refused forcing in thinking mode gets the protocol's ordinary choice (auto).
        boolean forcing = forced != null && tools != null && !tools.isEmpty() && !forcingWithoutThinking;
        if (forcing) protocol.forceTool(body, forced);
        if (spec.extraJson() != null && !spec.extraJson().isBlank()) {
            try {
                JsonObject extra = JsonParser.parseString(spec.extraJson()).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : extra.entrySet()) {
                    body.add(entry.getKey(), entry.getValue());
                }
            } catch (Exception ignored) {}
        }

        int minimum = minimumOutputTokens.get();
        if (minimum > 0) applyOutputTokenFloor(protocol, body, minimum);
        return body;
    }

    private static void applyLearnedCompat(ChatProtocol protocol, String key, JsonObject body) {
        if (OMIT_TEMPERATURE.contains(key)) body.remove("temperature");
        if (USE_MAX_COMPLETION_TOKENS.contains(key) && ChatProtocol.OPENAI_CHAT.equals(protocol.id())
                && body.has("max_tokens")) {
            if (!body.has("max_completion_tokens")) body.add("max_completion_tokens", body.get("max_tokens"));
            body.remove("max_tokens");
        }
        if (OMIT_STREAM_OPTIONS.contains(key)) body.remove("stream_options");
        if (OMIT_REASONING.contains(key)) stripReasoningFields(body);
        if (OMIT_CACHE_CONTROL.contains(key) && ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())) {
            AnthropicMessagesProtocol.stripCacheControl(body);
        }
    }

    private static boolean learnAndApply400Compat(ChatProtocol protocol, String key, JsonObject body, String errBody) {
        if (errBody == null || errBody.isBlank()) return false;
        String lower = errBody.toLowerCase(Locale.ROOT);
        boolean changed = false;
        if (ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())
                && (lower.contains("cache_control")
                || (lower.contains("system") && (lower.contains("string") || lower.contains("array"))))) {
            if (AnthropicMessagesProtocol.stripCacheControl(body)) {
                OMIT_CACHE_CONTROL.add(key);
                changed = true;
            }
        }
        if (lower.contains("temperature") && body.has("temperature")) {
            OMIT_TEMPERATURE.add(key);
            body.remove("temperature");
            changed = true;
        }
        if (ChatProtocol.OPENAI_CHAT.equals(protocol.id())
                && (lower.contains("max_completion_tokens") || (lower.contains("max_tokens") && lower.contains("unsupported")))
                && body.has("max_tokens")) {
            USE_MAX_COMPLETION_TOKENS.add(key);
            if (!body.has("max_completion_tokens")) body.add("max_completion_tokens", body.get("max_tokens"));
            body.remove("max_tokens");
            changed = true;
        }
        if (lower.contains("stream_options") && body.has("stream_options")) {
            OMIT_STREAM_OPTIONS.add(key);
            body.remove("stream_options");
            changed = true;
        }
        boolean mentionsReasoningField = lower.contains("reasoning_effort")
                || lower.contains("thinkingconfig")
                || lower.contains("thinking");
        boolean mentionsUnsupported = lower.contains("unsupported")
                || lower.contains("not support")
                || lower.contains("unknown");
        if (mentionsReasoningField && mentionsUnsupported) {
            boolean hadField = body.has("reasoning_effort") || body.has("thinking") || body.has("reasoning");
            JsonObject genCfg = object(body.get("generationConfig"));
            if (genCfg != null && genCfg.has("thinkingConfig")) hadField = true;
            if (hadField) {
                OMIT_REASONING.add(key);
                stripReasoningFields(body);
                changed = true;
            }
        }
        return changed;
    }

    private static void stripReasoningFields(JsonObject body) {
        body.remove("reasoning_effort");
        body.remove("thinking");
        body.remove("reasoning");
        JsonObject genCfg = object(body.get("generationConfig"));
        if (genCfg != null) genCfg.remove("thinkingConfig");
    }

    /** Sets a monotonic, per-client minimum for outbound generation limits. */
    public final void requireMinimumOutputTokens(int minimum) {
        if (minimum <= 0) throw new IllegalArgumentException("minimum output tokens must be positive");
        minimumOutputTokens.accumulateAndGet(minimum, Math::max);
    }

    private static void applyOutputTokenFloor(ChatProtocol protocol, JsonObject body, int minimum) {
        switch (protocol.id()) {
            case ChatProtocol.OPENAI_CHAT -> {
                if (body.has("max_completion_tokens")) {
                    int limit = Math.max(minimum, Math.max(validPositiveInteger(body.get("max_completion_tokens")),
                            validPositiveInteger(body.get("max_tokens"))));
                    body.remove("max_tokens");
                    body.addProperty("max_completion_tokens", limit);
                } else {
                    int limit = Math.max(minimum, validPositiveInteger(body.get("max_tokens")));
                    body.addProperty("max_tokens", limit);
                }
            }
            case ChatProtocol.OPENAI_RESPONSES -> body.addProperty("max_output_tokens",
                    Math.max(minimum, validPositiveInteger(body.get("max_output_tokens"))));
            case ChatProtocol.ANTHROPIC_MESSAGES -> {
                long limit = Math.max(minimum, validPositiveInteger(body.get("max_tokens")));
                JsonObject thinking = object(body.get("thinking"));
                int budget = thinking == null ? 0 : validPositiveInteger(thinking.get("budget_tokens"));
                if (budget > 0) limit = Math.max(limit, (long) budget + 1);
                body.addProperty("max_tokens", limit);
            }
            case ChatProtocol.GEMINI -> {
                JsonObject generationConfig = object(body.get("generationConfig"));
                if (generationConfig == null) {
                    generationConfig = new JsonObject();
                    body.add("generationConfig", generationConfig);
                }
                generationConfig.addProperty("maxOutputTokens",
                        Math.max(minimum, validPositiveInteger(generationConfig.get("maxOutputTokens"))));
            }
            default -> { /* Unknown protocols have no recognized output-limit field. */ }
        }
    }

    private static JsonObject object(JsonElement element) {
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    /** Returns zero for missing, malformed, non-positive, fractional, or overflowing values. */
    private static int validPositiveInteger(JsonElement element) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) return 0;
        try {
            int value = element.getAsBigDecimal().intValueExact();
            return value > 0 ? value : 0;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return 0;
        }
    }

    /** Reads the output budget from the merged request body without inferring provider precedence. */
    static int requestedMaxOutputTokens(ChatProtocol protocol, JsonObject body) {
        return requestedMaxOutputTokens(protocol == null ? null : protocol.id(), body);
    }

    static int requestedMaxOutputTokens(String protocolId, JsonObject body) {
        if (protocolId == null || body == null) return -1;
        return switch (protocolId) {
            case ChatProtocol.OPENAI_CHAT -> {
                boolean maxTokens = body.has("max_tokens");
                boolean maxCompletionTokens = body.has("max_completion_tokens");
                if (maxTokens == maxCompletionTokens) yield -1;
                yield ResponseDiagnostics.count(body.get(maxTokens ? "max_tokens" : "max_completion_tokens"));
            }
            case ChatProtocol.OPENAI_RESPONSES -> ResponseDiagnostics.count(body.get("max_output_tokens"));
            case ChatProtocol.ANTHROPIC_MESSAGES -> ResponseDiagnostics.count(body.get("max_tokens"));
            case ChatProtocol.GEMINI -> {
                JsonObject generationConfig = ResponseDiagnostics.object(body, "generationConfig");
                yield ResponseDiagnostics.count(generationConfig == null ? null : generationConfig.get("maxOutputTokens"));
            }
            default -> -1;
        };
    }

    public static JsonObject userMsg(String content) {
        JsonObject obj = new JsonObject();
        obj.addProperty("role", "user");
        obj.addProperty("content", content);
        return obj;
    }

    public static JsonObject assistantMsg(String content) {
        JsonObject obj = new JsonObject();
        obj.addProperty("role", "assistant");
        obj.addProperty("content", content);
        return obj;
    }

    public static JsonObject assistantMsgWithTools(String content, List<ToolCall> toolCalls) {
        JsonObject obj = new JsonObject();
        obj.addProperty("role", "assistant");
        if (content != null && !content.isEmpty()) {
            obj.addProperty("content", content);
        } else {
            obj.add("content", JsonNull.INSTANCE);
        }
        JsonArray tcArr = new JsonArray();
        for (ToolCall tc : toolCalls) {
            JsonObject tcObj = new JsonObject();
            tcObj.addProperty("id", tc.id());
            tcObj.addProperty("type", "function");
            JsonObject fn = new JsonObject();
            fn.addProperty("name", tc.name());
            fn.addProperty("arguments", tc.arguments());
            tcObj.add("function", fn);
            JsonObject nativePart = tc.geminiPart();
            if (nativePart != null) tcObj.add(GeminiProtocol.PART_METADATA, nativePart);
            JsonObject thinkingPart = tc.anthropicThinking();
            if (thinkingPart != null) tcObj.add(AnthropicMessagesProtocol.THINKING_METADATA, thinkingPart);
            tcArr.add(tcObj);
        }
        obj.add("tool_calls", tcArr);
        return obj;
    }

    /** Field a thinking model's reasoning travels in (DeepSeek and other OpenAI-compatible providers). */
    public static final String REASONING_FIELD = "reasoning_content";

    /**
     * The request messages with each tool-calling assistant message of this turn carrying the reasoning that
     * produced it. A copy: the stored messages are not touched, so the reasoning is never saved.
     *
     * @param reasoningByCall the first call id of each tool-calling message to the reasoning behind it
     */
    public static List<JsonObject> withReasoning(List<JsonObject> messages, java.util.Map<String, String> reasoningByCall) {
        if (messages == null || reasoningByCall == null || reasoningByCall.isEmpty()) return messages;
        List<JsonObject> out = new java.util.ArrayList<>(messages.size());
        for (JsonObject message : messages) {
            String reasoning = reasoningFor(message, reasoningByCall);
            if (reasoning == null) { out.add(message); continue; }
            JsonObject copy = message.deepCopy();
            copy.addProperty(REASONING_FIELD, reasoning);
            out.add(copy);
        }
        return out;
    }

    private static String reasoningFor(JsonObject message, java.util.Map<String, String> reasoningByCall) {
        if (message == null || !"assistant".equals(message.has("role") ? message.get("role").getAsString() : "")
                || !message.has("tool_calls") || !message.get("tool_calls").isJsonArray()) return null;
        for (var call : message.getAsJsonArray("tool_calls")) {
            if (!call.isJsonObject() || !call.getAsJsonObject().has("id")) continue;
            String found = reasoningByCall.get(call.getAsJsonObject().get("id").getAsString());
            if (found != null && !found.isBlank()) return found;
        }
        return null;
    }

    public static JsonObject toolMsg(String toolCallId, String content) {
        JsonObject obj = new JsonObject();
        obj.addProperty("role", "tool");
        obj.addProperty("tool_call_id", toolCallId);
        obj.addProperty("content", content);
        return obj;
    }
}
