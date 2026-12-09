package com.minesystem.llm;

/** Built-in source templates. All fields stay editable after creation. */
public final class SourcePresets {

    public record Preset(String key, String displayName, String protocol, String baseUrl, String note) {
    }

    public static final Preset DEEPSEEK = new Preset("deepseek", "DeepSeek",
            ChatProtocol.OPENAI_CHAT, "https://api.deepseek.com", "models 只返回 ID");

    public static final Preset OPENAI = new Preset("openai", "OpenAI (GPT)",
            ChatProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "models 只返回 ID");

    /** GPT via the Responses dialect — same vendor, the other wire shape. */
    public static final Preset OPENAI_RESPONSES = new Preset("openai_responses", "OpenAI Responses",
            ChatProtocol.OPENAI_RESPONSES, "https://api.openai.com/v1", "走 /responses 协议");

    public static final Preset GEMINI = new Preset("gemini", "Gemini (OpenAI 兼容)",
            ChatProtocol.OPENAI_CHAT, "https://generativelanguage.googleapis.com/v1beta/openai",
            "OpenAI 兼容端点");

    /** New native sources must not silently rewrite an existing compatibility endpoint. */
    public static final Preset GEMINI_NATIVE = new Preset("gemini_native", "Gemini",
            ChatProtocol.GEMINI, "https://generativelanguage.googleapis.com",
            "原生 generateContent 协议");

    public static final Preset CLAUDE = new Preset("claude", "Claude",
            ChatProtocol.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1", "原生 /messages 协议");

    public static final Preset OPENROUTER = new Preset("openrouter", "OpenRouter",
            ChatProtocol.OPENAI_CHAT, "https://openrouter.ai/api/v1", "免 key 可拉取，含上下文/价格元数据");

    public static final Preset OLLAMA = new Preset("ollama", "Ollama (本地)",
            ChatProtocol.OPENAI_CHAT, "http://localhost:11434/v1", "本地，无需 key");

    public static final Preset DSH = new Preset("dsh", "DeepSeek Harness (DSH)",
            ChatProtocol.OPENAI_CHAT, "", "自动连接本机 DSH，免填 key");

    public static final Preset CUSTOM = new Preset("custom", "自定义端点",
            ChatProtocol.OPENAI_CHAT, "", "任意 OpenAI 兼容端点");

    public static final java.util.List<Preset> ALL = java.util.List.of(
            DEEPSEEK, DSH, OPENAI, OPENAI_RESPONSES, GEMINI_NATIVE, GEMINI, CLAUDE, OPENROUTER, OLLAMA, CUSTOM);

    private SourcePresets() {
    }

    public static Preset byKey(String key) {
        if (key == null) return CUSTOM;
        for (Preset preset : ALL) {
            if (preset.key().equalsIgnoreCase(key)) return preset;
        }
        return CUSTOM;
    }

    /**
     * The label for a source's type badge.
     *
     * <p>Read from the template rather than the source's own name, because that is the whole repair
     * this exists for: the type used to BE the name, so a list of the player's endpoints read as a
     * list of vendors and two sources of one type were indistinguishable. As a badge the type stays
     * visible - it is what tells you which wire dialect a source speaks - without standing in for the
     * source's identity.
     */
    public static String typeLabel(String presetKey) {
        Preset preset = byKey(presetKey);
        // The custom template is named "自定义端点", which as a badge reads as a placeholder; the bare
        // word is what the column wants.
        return "custom".equals(preset.key()) ? "自定义" : preset.displayName();
    }

    /** Presets a fresh source should be seeded with on first launch. */
    public static java.util.List<Preset> seed() {
        return java.util.List.of(DEEPSEEK, OPENAI, GEMINI_NATIVE, CLAUDE, CUSTOM);
    }
}
