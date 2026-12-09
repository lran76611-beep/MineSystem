package com.minesystem.llm;

public record ProviderSpec(
        String provider,
        String apiKey,
        String baseUrl,
        String model,
        double temperature,
        int maxTokens,
        String extraJson,
        String protocol,
        String reasoningEffort,
        int contextLength
) {
    /** Reasoning-effort levels; {@link #REASONING_DEFAULT} sends no parameter. */
    public static final String REASONING_DEFAULT = "default";
    public static final String REASONING_OFF = "off";
    public static final String REASONING_LOW = "low";
    public static final String REASONING_MEDIUM = "medium";
    public static final String REASONING_HIGH = "high";

    public ProviderSpec {
        if (protocol == null || protocol.isBlank()) protocol = ChatProtocol.OPENAI_CHAT;
        if (reasoningEffort == null || reasoningEffort.isBlank()) reasoningEffort = REASONING_DEFAULT;
    }

    /** True when a reasoning parameter should be sent at all. */
    public boolean reasoningEnabled() {
        return REASONING_OFF.equals(reasoningEffort) || isReasoningLevel(reasoningEffort);
    }

    public static boolean isReasoningLevel(String value) {
        return REASONING_LOW.equals(value) || REASONING_MEDIUM.equals(value) || REASONING_HIGH.equals(value);
    }

    /** All selectable levels, in display order. */
    public static java.util.List<String> reasoningLevels() {
        return java.util.List.of(REASONING_DEFAULT, REASONING_OFF, REASONING_LOW, REASONING_MEDIUM, REASONING_HIGH);
    }

    /** Convenience constructor: no reasoning override, unknown context window. */
    public ProviderSpec(String provider, String apiKey, String baseUrl, String model,
                        double temperature, int maxTokens, String extraJson, String protocol,
                        String reasoningEffort) {
        this(provider, apiKey, baseUrl, model, temperature, maxTokens, extraJson, protocol,
                reasoningEffort, 0);
    }

    /** Convenience constructor with no reasoning override. */
    public ProviderSpec(String provider, String apiKey, String baseUrl, String model,
                        double temperature, int maxTokens, String extraJson, String protocol) {
        this(provider, apiKey, baseUrl, model, temperature, maxTokens, extraJson, protocol,
                REASONING_DEFAULT);
    }

    public ChatProtocol dialect() {
        return ChatProtocol.of(protocol);
    }

    public static ProviderSpec defaults(String provider) {
        String p = provider == null ? "deepseek" : provider.toLowerCase();
        return switch (p) {
            case "openai" -> new ProviderSpec(p, "", "https://api.openai.com/v1", "gpt-4o", 0.7, 4096, "",
                    ChatProtocol.OPENAI_CHAT);
            case "ark" -> new ProviderSpec(p, "", "https://ark.cn-beijing.volces.com/api/v3", "doubao-pro-32k",
                    0.7, 4096, "", ChatProtocol.OPENAI_CHAT);
            case "ollama" -> new ProviderSpec(p, "", "http://localhost:11434/v1", "llama3", 0.7, 4096, "",
                    ChatProtocol.OPENAI_CHAT);
            case "custom" -> new ProviderSpec(p, "", "", "", 0.7, 4096, "",
                    ChatProtocol.OPENAI_CHAT);
            default -> new ProviderSpec("deepseek", "", "https://api.deepseek.com", "deepseek-flash",
                    0.7, 4096, "", ChatProtocol.OPENAI_CHAT);
        };
    }

    /**
     * Soft input budget for context assembly. Derived from the model window when
     * known, leaving room for the reply; 0 means "no limit known".
     */
    public int contextBudget() {
        int window = contextLength;
        if (window <= 0) return 0;
        // Reserve a quarter of the window for the reply and the system prompt.
        return Math.max(512, window - Math.max(1024, window / 4));
    }

    public String effectiveBaseUrl() {
        if (baseUrl != null && !baseUrl.isBlank()) return baseUrl.replaceAll("/+$", "");
        return defaults(provider).effectiveBaseUrl();
    }
}
