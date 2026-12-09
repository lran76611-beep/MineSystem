package com.minesystem.voice;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Curated domestic and overseas audio service presets plus microphone sensitivity profiles.
 *
 * <p>All cloud presets speak standard OpenAI-compatible {@code /audio/transcriptions} or
 * {@code /audio/speech} endpoints already handled by {@link AsrClient} and {@link TtsClient},
 * keeping onboarding one click away without adding fragile third-party SDKs.
 */
@OnlyIn(Dist.CLIENT)
public final class VoicePresets {

    private VoicePresets() {
    }

    public record AsrPreset(String id, String nameKey, String noteKey,
                            String baseUrl, String model, String language) {
    }

    public record TtsDefaults(String baseUrl, String model, String voice) {
    }

    public record MicPreset(String id, int energyThreshold, int silenceMs, int minSpeechMs, int preRollMs) {
    }

    public static final String ASR_CUSTOM_ID = "custom";

    public static final List<AsrPreset> ASR_PRESETS = List.of(
            new AsrPreset("siliconflow-cn",
                    "minesystem.audio.asrPreset.siliconflowCn",
                    "minesystem.audio.asrPreset.siliconflowCn.note",
                    "https://api.siliconflow.cn/v1",
                    "FunAudioLLM/SenseVoiceSmall",
                    "zh"),
            new AsrPreset("siliconflow-global",
                    "minesystem.audio.asrPreset.siliconflowGlobal",
                    "minesystem.audio.asrPreset.siliconflowGlobal.note",
                    "https://api.siliconflow.com/v1",
                    "FunAudioLLM/SenseVoiceSmall",
                    ""),
            new AsrPreset("groq",
                    "minesystem.audio.asrPreset.groq",
                    "minesystem.audio.asrPreset.groq.note",
                    "https://api.groq.com/openai/v1",
                    "whisper-large-v3-turbo",
                    ""),
            new AsrPreset("openai",
                    "minesystem.audio.asrPreset.openai",
                    "minesystem.audio.asrPreset.openai.note",
                    "https://api.openai.com/v1",
                    "gpt-4o-mini-transcribe",
                    ""),
            new AsrPreset(ASR_CUSTOM_ID,
                    "minesystem.audio.asrPreset.custom",
                    "minesystem.audio.asrPreset.custom.note",
                    "", "", "")
    );

    public static final MicPreset MIC_QUIET = new MicPreset("quiet", 300, 800, 250, 300);
    public static final MicPreset MIC_NORMAL = new MicPreset("normal", 500, 900, 300, 300);
    public static final MicPreset MIC_NOISY = new MicPreset("noisy", 900, 1000, 350, 350);

    public static final List<MicPreset> MIC_PRESETS = List.of(MIC_QUIET, MIC_NORMAL, MIC_NOISY);

    private static final Set<String> KNOWN_TTS_URLS = Set.of(
            "https://api.openai.com/v1",
            "https://api.siliconflow.cn/v1",
            "https://api.siliconflow.com/v1",
            "http://127.0.0.1:8808",
            "http://127.0.0.1:9880"
    );

    private static final Set<String> KNOWN_TTS_MODELS = Set.of(
            "tts-1",
            "tts-1-hd",
            "gpt-4o-mini-tts",
            "funaudiollm/cosyvoice2-0.5b",
            "indexteam/indextts-2"
    );

    private static final Set<String> KNOWN_TTS_VOICES = Set.of(
            "alloy", "ash", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer"
    );

    public static AsrPreset findAsr(String id) {
        if (id != null) {
            for (AsrPreset preset : ASR_PRESETS) {
                if (preset.id().equals(id)) return preset;
            }
        }
        return ASR_PRESETS.get(ASR_PRESETS.size() - 1);
    }

    /** Matches an existing ASR base URL to a known preset, or {@link #ASR_CUSTOM_ID}. */
    public static String detectAsrPreset(String baseUrl) {
        String normalized = normalizeUrl(baseUrl);
        if (normalized.isEmpty()) return ASR_CUSTOM_ID;
        for (AsrPreset preset : ASR_PRESETS) {
            if (!preset.baseUrl().isEmpty() && normalized.equals(normalizeUrl(preset.baseUrl()))) {
                return preset.id();
            }
        }
        return ASR_CUSTOM_ID;
    }

    /** Recommended defaults for a bundled TTS adapter id, or null for unknown custom adapters. */
    public static TtsDefaults ttsDefaults(String adapterId) {
        if (adapterId == null) return null;
        return switch (adapterId) {
            case "siliconflow" -> new TtsDefaults("https://api.siliconflow.cn/v1", "FunAudioLLM/CosyVoice2-0.5B", "");
            case "siliconflow-global" -> new TtsDefaults("https://api.siliconflow.com/v1", "FunAudioLLM/CosyVoice2-0.5B", "");
            case "openai" -> new TtsDefaults("https://api.openai.com/v1", "tts-1", "alloy");
            case "voxcpm-webui" -> new TtsDefaults("http://127.0.0.1:8808", "", "");
            case "gpt-sovits-api2" -> new TtsDefaults("http://127.0.0.1:9880", "", "");
            default -> null;
        };
    }

    /**
     * Picks the next Base URL when switching TTS adapters: replaces blank values or another
     * bundled preset's default URL while preserving a player's custom endpoint.
     */
    public static String resolveTtsBaseUrl(String currentValue, TtsAdapter selected) {
        String fallback = selected == null ? "" : (selected.baseUrl == null ? "" : selected.baseUrl);
        TtsDefaults defaults = selected == null ? null : ttsDefaults(selected.id);
        String target = defaults != null && !defaults.baseUrl().isEmpty() ? defaults.baseUrl() : fallback;
        if (target.isEmpty()) return currentValue == null ? "" : currentValue;
        String normalized = normalizeUrl(currentValue);
        if (normalized.isEmpty() || KNOWN_TTS_URLS.contains(normalized)) return target;
        return currentValue;
    }

    /** Replaces blank or another bundled preset's default TTS model without clobbering custom input. */
    public static String resolveTtsModel(String currentValue, TtsAdapter selected) {
        TtsDefaults defaults = selected == null ? null : ttsDefaults(selected.id);
        if (defaults == null || defaults.model().isEmpty()) return currentValue == null ? "" : currentValue;
        String trimmed = currentValue == null ? "" : currentValue.trim();
        if (trimmed.isEmpty() || KNOWN_TTS_MODELS.contains(trimmed.toLowerCase(Locale.ROOT))) {
            return defaults.model();
        }
        return currentValue;
    }

    /**
     * Adjusts the voice field on adapter switch: fills OpenAI's default when blank and clears
     * OpenAI-only built-in voice names (e.g. {@code alloy}) when moving to a clone adapter.
     */
    public static String resolveTtsVoice(String currentValue, TtsAdapter selected) {
        if (selected == null) return currentValue == null ? "" : currentValue;
        TtsDefaults defaults = ttsDefaults(selected.id);
        String trimmed = currentValue == null ? "" : currentValue.trim();
        if (selected.supportsClone()) {
            return KNOWN_TTS_VOICES.contains(trimmed.toLowerCase(Locale.ROOT)) ? "" : (currentValue == null ? "" : currentValue);
        }
        if (trimmed.isEmpty() && defaults != null && !defaults.voice().isEmpty()) {
            return defaults.voice();
        }
        return currentValue == null ? "" : currentValue;
    }

    public static MicPreset findMicPreset(String id) {
        if (id == null) return null;
        for (MicPreset preset : MIC_PRESETS) {
            if (preset.id().equals(id)) return preset;
        }
        return null;
    }

    /** Returns the active sensitivity preset id when current parameters match it, else empty. */
    public static String detectMicPreset(int energyThreshold, int silenceMs, int minSpeechMs) {
        for (MicPreset preset : MIC_PRESETS) {
            if (preset.energyThreshold() == energyThreshold
                    && preset.silenceMs() == silenceMs
                    && preset.minSpeechMs() == minSpeechMs) {
                return preset.id();
            }
        }
        return "";
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        String trimmed = url.trim().toLowerCase(Locale.ROOT);
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return trimmed;
    }
}
