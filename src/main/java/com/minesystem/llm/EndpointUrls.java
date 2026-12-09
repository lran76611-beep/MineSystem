package com.minesystem.llm;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Normalizes LLM endpoint URLs across OpenAI Chat, OpenAI Responses, Anthropic Messages,
 * and native Gemini dialects, including the literal {@code #} escape hatch and runtime
 * fallback caches for relays.
 */
public final class EndpointUrls {

    private static final Pattern PASTED_TAIL = Pattern.compile(
            "(?:/chat/completions|/responses|/messages|/models/[^/?#]+:(?:stream)?[Gg]enerateContent|/models)(?:\\?.*)?$");
    private static final Pattern GEMINI_VERSION = Pattern.compile(".*/v[0-9]+(?:beta[0-9]*|alpha[0-9]*)?$");

    private static final Set<String> GEMINI_PREFER_V1BETA = ConcurrentHashMap.newKeySet();
    private static final Set<String> ANTHROPIC_PREFER_BEARER = ConcurrentHashMap.newKeySet();

    private EndpointUrls() {
    }

    public static void recordGeminiV1BetaFallback(ProviderSpec spec) {
        String key = cacheKey(spec);
        if (!key.isEmpty()) GEMINI_PREFER_V1BETA.add(key);
    }

    public static boolean prefersGeminiV1Beta(ProviderSpec spec) {
        String key = cacheKey(spec);
        return !key.isEmpty() && GEMINI_PREFER_V1BETA.contains(key);
    }

    public static void recordAnthropicBearerFallback(ProviderSpec spec) {
        String key = cacheKey(spec);
        if (!key.isEmpty()) ANTHROPIC_PREFER_BEARER.add(key);
    }

    public static boolean prefersAnthropicBearer(ProviderSpec spec) {
        String key = cacheKey(spec);
        return !key.isEmpty() && ANTHROPIC_PREFER_BEARER.contains(key);
    }

    public static boolean isOfficialAnthropicUrl(String url) {
        if (url == null || url.isBlank()) return false;
        try {
            String host = URI.create(url).getHost();
            if (host != null) {
                String lower = host.toLowerCase(Locale.ROOT);
                return "anthropic.com".equals(lower) || lower.endsWith(".anthropic.com");
            }
        } catch (Exception ignored) {
        }
        return url.toLowerCase(Locale.ROOT).contains("anthropic.com");
    }

    public static boolean isOpenAiReasoningModel(String model) {
        if (model == null) return false;
        String bare = model.trim().toLowerCase(Locale.ROOT);
        int slash = bare.lastIndexOf('/');
        if (slash >= 0) bare = bare.substring(slash + 1);
        return bare.startsWith("o1")
                || bare.startsWith("o3")
                || bare.startsWith("o4")
                || bare.startsWith("gpt-5")
                || bare.startsWith("gpt-6");
    }

    public static String chatEndpoint(ProviderSpec spec, String protocolId) {
        String raw = rawBase(spec);
        if (raw.endsWith("#")) {
            return raw.substring(0, raw.length() - 1).trim();
        }
        if (ChatProtocol.GEMINI.equals(protocolId)) {
            String model = spec.model() == null ? "" : spec.model().trim();
            if (model.startsWith("models/")) model = model.substring(7);
            if (!model.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
                throw new IllegalArgumentException("A native Gemini model ID is required");
            }
            return geminiBase(spec, raw) + "/models/" + model + ":streamGenerateContent?alt=sse";
        }
        String base = openAiOrAnthropicBase(raw);
        return switch (protocolId) {
            case ChatProtocol.OPENAI_RESPONSES -> base + "/responses";
            case ChatProtocol.ANTHROPIC_MESSAGES -> base + "/messages";
            default -> base + "/chat/completions";
        };
    }

    public static String modelsEndpoint(ProviderSpec spec, String protocolId) {
        String raw = rawBase(spec);
        if (raw.endsWith("#")) {
            return deriveModelsFromLiteral(raw.substring(0, raw.length() - 1).trim());
        }
        if (ChatProtocol.GEMINI.equals(protocolId)) {
            return geminiBase(spec, raw) + "/models";
        }
        return openAiOrAnthropicBase(raw) + "/models";
    }

    private static String deriveModelsFromLiteral(String literal) {
        int q = literal.indexOf('?');
        String withoutQuery = q >= 0 ? literal.substring(0, q) : literal;
        String stripped = PASTED_TAIL.matcher(withoutQuery).replaceFirst("");
        if (!stripped.equals(withoutQuery)) {
            return stripped.replaceAll("/+$", "") + "/models";
        }
        return (withoutQuery.endsWith("/") ? withoutQuery : withoutQuery + "/") + "models";
    }

    private static String openAiOrAnthropicBase(String raw) {
        String base = stripPastedTail(raw);
        if (base.endsWith("/v1beta")) {
            return base.substring(0, base.length() - 7) + "/v1";
        }
        if (hasEmptyPath(base) && !isDeepSeekHost(base)) {
            return base + "/v1";
        }
        return base;
    }

    private static String geminiBase(ProviderSpec spec, String raw) {
        String base = stripPastedTail(raw);
        if (base.endsWith("/openai")) {
            throw new IllegalArgumentException("Gemini native protocol needs the native API base, not /openai");
        }
        if (!GEMINI_VERSION.matcher(base).matches()) {
            base += "/v1beta";
        } else if (base.endsWith("/v1") && prefersGeminiV1Beta(spec)) {
            base = base.substring(0, base.length() - 3) + "/v1beta";
        }
        return base;
    }

    private static String stripPastedTail(String raw) {
        String base = raw.replaceAll("/+$", "");
        base = PASTED_TAIL.matcher(base).replaceFirst("");
        return base.replaceAll("/+$", "");
    }

    private static boolean hasEmptyPath(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getPath();
            return path == null || path.isEmpty() || "/".equals(path);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean isOfficialDeepSeekUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String clean = url.trim();
        if (clean.endsWith("#")) clean = clean.substring(0, clean.length() - 1).trim();
        return isDeepSeekHost(clean);
    }

    /** Official DeepSeek account balance endpoint ({@code https://api.deepseek.com/user/balance}), or null for other hosts. */
    public static String deepSeekBalanceEndpoint(ProviderSpec spec) {
        String raw = rawBase(spec);
        if (!isOfficialDeepSeekUrl(raw)) return null;
        return "https://api.deepseek.com/user/balance";
    }

    private static boolean isDeepSeekHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null && "api.deepseek.com".equalsIgnoreCase(host);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String rawBase(ProviderSpec spec) {
        if (spec == null) return "";
        String raw = spec.baseUrl();
        if (raw != null && !raw.isBlank()) return raw.trim();
        return ProviderSpec.defaults(spec.provider()).effectiveBaseUrl();
    }

    private static String cacheKey(ProviderSpec spec) {
        if (spec == null) return "";
        return spec.effectiveBaseUrl();
    }
}
