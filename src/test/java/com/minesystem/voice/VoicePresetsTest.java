package com.minesystem.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Regression coverage for curated domestic/overseas ASR & TTS presets and mic sensitivity profiles. */
class VoicePresetsTest {

    @Test
    void detectsDomesticAndOverseasAsrPresetsByNormalizedUrl() {
        assertEquals("siliconflow-cn", VoicePresets.detectAsrPreset("https://api.siliconflow.cn/v1/"));
        assertEquals("siliconflow-global", VoicePresets.detectAsrPreset("HTTPS://API.SILICONFLOW.COM/V1"));
        assertEquals("groq", VoicePresets.detectAsrPreset("https://api.groq.com/openai/v1"));
        assertEquals("openai", VoicePresets.detectAsrPreset("https://api.openai.com/v1"));
        assertEquals("custom", VoicePresets.detectAsrPreset("https://relay.example.invalid/v1"));
        assertEquals("custom", VoicePresets.detectAsrPreset(""));
    }

    @Test
    void switchingTtsAdapterReplacesPresetDefaultsWithoutClobberingCustomEndpoints() {
        TtsAdapter sfCn = new TtsAdapter();
        sfCn.id = "siliconflow";
        sfCn.baseUrl = "https://api.siliconflow.cn/v1";
        sfCn.clonePath = "/uploads/audio/voice";

        TtsAdapter openAi = new TtsAdapter();
        openAi.id = "openai";
        openAi.baseUrl = "https://api.openai.com/v1";

        // Moving from OpenAI defaults to SiliconFlow replaces URL/model and clears OpenAI-only voice "alloy".
        assertEquals("https://api.siliconflow.cn/v1",
                VoicePresets.resolveTtsBaseUrl("https://api.openai.com/v1", sfCn));
        assertEquals("FunAudioLLM/CosyVoice2-0.5B",
                VoicePresets.resolveTtsModel("tts-1", sfCn));
        assertEquals("", VoicePresets.resolveTtsVoice("alloy", sfCn));

        // Moving to OpenAI fills defaults when blank.
        assertEquals("https://api.openai.com/v1", VoicePresets.resolveTtsBaseUrl("", openAi));
        assertEquals("tts-1", VoicePresets.resolveTtsModel("", openAi));
        assertEquals("alloy", VoicePresets.resolveTtsVoice("", openAi));

        // Custom user relay, custom model, and custom cloned voice URI are preserved.
        assertEquals("https://my-relay.example/v1",
                VoicePresets.resolveTtsBaseUrl("https://my-relay.example/v1", sfCn));
        assertEquals("my-custom-tts-v2",
                VoicePresets.resolveTtsModel("my-custom-tts-v2", sfCn));
        assertEquals("speech:my-companion:abc123",
                VoicePresets.resolveTtsVoice("speech:my-companion:abc123", sfCn));
    }

    @Test
    void micSensitivityPresetsMatchAndDetectCleanly() {
        assertEquals("quiet", VoicePresets.detectMicPreset(300, 800, 250));
        assertEquals("normal", VoicePresets.detectMicPreset(500, 900, 300));
        assertEquals("noisy", VoicePresets.detectMicPreset(900, 1000, 350));
        assertEquals("", VoicePresets.detectMicPreset(650, 900, 300));
    }
}
