package com.minesystem.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetches source catalogs in their selected dialect, including native Gemini pagination.
 * Existing OpenAI-compatible sources keep their endpoints and metadata contract.
 *
 * <p>Metadata is parsed opportunistically: aggregators such as OpenRouter report
 * context length, pricing and supported parameters; native provider endpoints
 * return ids only, and those entries simply carry less metadata.
 */
public final class ModelCatalog {

    /** OpenAI-compatible field names worth carrying over when present. */
    private static final String[] CONTEXT_FIELDS = {
            "context_length", "context_window", "max_context_length", "max_input_tokens", "input_token_limit", "inputTokenLimit"};

    private ModelCatalog() {
    }

    // ---- result and errors ------------------------------------------------

    public enum ErrorKind {
        NONE,
        AUTH,
        NOT_FOUND,
        CONNECT,
        TIMEOUT,
        HTTP,
        PARSE
    }

    public static final class FetchResult {
        private final List<ModelInfo> models;
        private final ErrorKind error;
        private final String message;

        private FetchResult(List<ModelInfo> models, ErrorKind error, String message) {
            this.models = models;
            this.error = error;
            this.message = message;
        }

        static FetchResult ok(List<ModelInfo> models) {
            return new FetchResult(models, ErrorKind.NONE, "");
        }

        static FetchResult fail(ErrorKind kind, String message) {
            return new FetchResult(List.of(), kind, message == null ? "" : message);
        }

        public List<ModelInfo> models() { return models; }
        public ErrorKind error() { return error; }
        public String message() { return message; }
        public boolean isOk() { return error == ErrorKind.NONE; }
        /** True when the failure was purely a missing/invalid credential. */
        public boolean isAuthFailure() { return error == ErrorKind.AUTH; }
    }

    // ---- fetch ------------------------------------------------------------

    public static FetchResult fetch(ProviderSpec spec) {
        ChatProtocol protocol = spec.dialect();
        String endpoint = protocol.modelsEndpoint(spec);
        boolean gemini = ChatProtocol.GEMINI.equals(protocol.id());
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        java.util.Map<String, ModelInfo> all = new java.util.LinkedHashMap<>();
        java.util.Set<String> visitedTokens = new java.util.HashSet<>();
        String next = "";
        boolean retriedGeminiV1Beta = false;
        boolean retriedAnthropicBearer = false;
        for (int page = 0; page < (gemini ? 20 : 1); page++) {
            String url = endpoint;
            if (gemini) {
                url += "?pageSize=1000";
                if (!next.isEmpty()) url += "&pageToken=" + java.net.URLEncoder.encode(next, StandardCharsets.UTF_8);
            }
            HttpResponse<String> response;
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder()
                        .uri(URI.create(url)).header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(30)).GET();
                protocol.applyAuth(builder, spec);
                if (ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())
                        && (retriedAnthropicBearer || EndpointUrls.prefersAnthropicBearer(spec))
                        && !EndpointUrls.isOfficialAnthropicUrl(url)
                        && spec.apiKey() != null && !spec.apiKey().isBlank()) {
                    builder.setHeader("Authorization", "Bearer " + spec.apiKey().trim());
                }
                response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (java.net.ConnectException e) {
                return FetchResult.fail(ErrorKind.CONNECT, "无法连接模型接口");
            } catch (java.net.http.HttpTimeoutException e) {
                return FetchResult.fail(ErrorKind.TIMEOUT, "模型请求超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return FetchResult.fail(ErrorKind.CONNECT, "模型请求已取消");
            } catch (Exception e) {
                return FetchResult.fail(ErrorKind.CONNECT, "模型请求失败: " + e.getClass().getSimpleName());
            }
            int status = response.statusCode();
            if (status == 404 && gemini && !retriedGeminiV1Beta && endpoint.contains("/v1/models")) {
                EndpointUrls.recordGeminiV1BetaFallback(spec);
                endpoint = endpoint.replace("/v1/models", "/v1beta/models");
                retriedGeminiV1Beta = true;
                page--;
                continue;
            }
            if (status == 401 && !retriedAnthropicBearer
                    && ChatProtocol.ANTHROPIC_MESSAGES.equals(protocol.id())
                    && !EndpointUrls.isOfficialAnthropicUrl(url)
                    && spec.apiKey() != null && !spec.apiKey().isBlank()) {
                EndpointUrls.recordAnthropicBearerFallback(spec);
                retriedAnthropicBearer = true;
                page--;
                continue;
            }
            if (status == 401 || status == 403) return FetchResult.fail(ErrorKind.AUTH, "鉴权失败 (HTTP " + status + ")");
            if (status == 404) return FetchResult.fail(ErrorKind.NOT_FOUND, "模型接口不存在 (HTTP 404)");
            if (status < 200 || status >= 300) return FetchResult.fail(ErrorKind.HTTP, "HTTP " + status);
            try {
                for (ModelInfo model : parseCatalog(response.body(), isOpenRouter(endpoint), gemini)) {
                    all.putIfAbsent(model.id, model);
                }
                next = gemini ? ChatProtocol.str(JsonParser.parseString(response.body()).getAsJsonObject(), "nextPageToken") : "";
                if (next.isEmpty()) {
                    return all.isEmpty() ? FetchResult.fail(ErrorKind.PARSE, "响应里没有解析到对话模型")
                            : FetchResult.ok(new ArrayList<>(all.values()));
                }
                if (!visitedTokens.add(next)) return FetchResult.fail(ErrorKind.PARSE, "模型接口重复返回同一分页");
            } catch (Exception e) {
                return FetchResult.fail(ErrorKind.PARSE, "模型响应格式无效");
            }
        }
        return FetchResult.fail(ErrorKind.PARSE, "模型分页超出安全上限");
    }

    private static boolean isOpenRouter(String url) {
        return url != null && url.contains("openrouter.ai");
    }

    /** Parses an OpenAI-compatible payload. Handles both {@code data[]} and a top-level array. */
    static List<ModelInfo> parseCatalog(String json, boolean richMetadata) {
        return parseCatalog(json, richMetadata, false);
    }

    static List<ModelInfo> parseCatalog(String json, boolean richMetadata, boolean nativeGemini) {
        List<ModelInfo> models = new ArrayList<>();
        JsonElement root = JsonParser.parseString(json);

        JsonArray entries;
        if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            if (obj.has("data") && obj.get("data").isJsonArray()) {
                entries = obj.getAsJsonArray("data");
            } else if (obj.has("models") && obj.get("models").isJsonArray()) {
                entries = obj.getAsJsonArray("models");
            } else {
                return models;
            }
        } else if (root.isJsonArray()) {
            entries = root.getAsJsonArray();
        } else {
            return models;
        }

        long now = System.currentTimeMillis();
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) continue;
            JsonObject entry = element.getAsJsonObject();
            String id = firstNonBlank(
                    ChatProtocol.str(entry, "id"),
                    ChatProtocol.str(entry, "name"),
                    ChatProtocol.str(entry, "model"));
            if (id.isEmpty()) continue;
            if (nativeGemini) {
                JsonArray methods = entry.has("supportedGenerationMethods") && entry.get("supportedGenerationMethods").isJsonArray()
                        ? entry.getAsJsonArray("supportedGenerationMethods") : null;
                boolean chat = false;
                if (methods != null) for (JsonElement method : methods) {
                    if (method.isJsonPrimitive() && "generateContent".equals(method.getAsString())) chat = true;
                }
                if (!chat) continue;
                if (id.startsWith("models/")) id = id.substring(7);
            }

            ModelInfo info = new ModelInfo(id);
            info.fetchedAt = now;
            info.name = firstNonBlank(ChatProtocol.str(entry, "display_name"),
                    ChatProtocol.str(entry, "displayName"),
                    ChatProtocol.str(entry, "name"));
            if (info.name.equals(id)) info.name = "";

            for (String field : CONTEXT_FIELDS) {
                if (entry.has(field) && entry.get(field).isJsonPrimitive()) {
                    try {
                        info.contextLength = entry.get(field).getAsInt();
                        break;
                    } catch (Exception ignored) {
                        // Some providers report a non-numeric string; treat as absent.
                    }
                }
            }
            if (nativeGemini && entry.has("outputTokenLimit") && entry.get("outputTokenLimit").isJsonPrimitive()) {
                try { info.maxTokens = entry.get("outputTokenLimit").getAsInt(); }
                catch (Exception ignored) { /* Unknown metadata stays unknown. */ }
            }

            JsonObject architecture = entry.has("architecture") && entry.get("architecture").isJsonObject()
                    ? entry.getAsJsonObject("architecture") : null;
            if (architecture != null) {
                info.modality = firstNonBlank(
                        ChatProtocol.str(architecture, "modality"),
                        ChatProtocol.str(architecture, "input_modalities"));
            }

            if (entry.has("pricing") && entry.get("pricing").isJsonObject()) {
                JsonObject pricing = entry.getAsJsonObject("pricing");
                info.promptPrice = price(pricing, "prompt");
                info.completionPrice = price(pricing, "completion");
            } else {
                info.promptPrice = price(entry, "prompt_price");
                info.completionPrice = price(entry, "completion_price");
            }

            info.supportsTools = detectTools(entry, architecture);

            // Ollama-style entries expose "model" as the callable name.
            if (richMetadata && entry.has("supported_parameters")
                    && !entry.get("supported_parameters").isJsonArray()) {
                info.supportsTools = null;
            }
            models.add(info);
        }
        return models;
    }

    private static Boolean detectTools(JsonObject entry, JsonObject architecture) {
        if (entry.has("supported_parameters") && entry.get("supported_parameters").isJsonArray()) {
            for (JsonElement param : entry.getAsJsonArray("supported_parameters")) {
                if (param.isJsonPrimitive() && "tools".equalsIgnoreCase(param.getAsString())) return true;
            }
            return false;
        }
        if (entry.has("capabilities") && entry.get("capabilities").isJsonObject()) {
            JsonObject caps = entry.getAsJsonObject("capabilities");
            if (caps.has("tool_calls") && caps.get("tool_calls").isJsonPrimitive()) {
                return caps.get("tool_calls").getAsBoolean();
            }
        }
        if (architecture != null && architecture.has("tool_calls")
                && architecture.get("tool_calls").isJsonPrimitive()) {
            return architecture.get("tool_calls").getAsBoolean();
        }
        return null;
    }

    private static Double price(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return null;
        try {
            String raw = obj.get(key).getAsString();
            if (raw == null || raw.isBlank()) return null;
            return Double.parseDouble(raw.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }

    private static String snippet(String text) {
        if (text == null) return "";
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 200 ? oneLine.substring(0, 200) + "..." : oneLine;
    }

    /** Formats a fetch failure for display in the UI. */
    public static String describeError(FetchResult result) {
        return switch (result.error()) {
            case AUTH -> "鉴权失败：请检查 API Key";
            case NOT_FOUND -> "该来源没有标准的 /models 接口";
            case CONNECT -> "无法连接：" + result.message();
            case TIMEOUT -> "请求超时";
            case HTTP -> "服务端错误：" + result.message();
            case PARSE -> "响应解析失败：" + result.message();
            case NONE -> "";
        };
    }
}
