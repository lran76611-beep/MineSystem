package com.minesystem.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceSettingsTest {

    @Test
    void aFreshFileIsSeededFromTheTomlValuesOnce(@TempDir Path dir) throws Exception {
        File file = dir.resolve("voice.json").toFile();
        VoiceSettings settings = VoiceSettings.load(file, Map.of(
                "voice.enabled", "true",
                "tts.api_key", "sk-from-toml",
                "tts.model", "tts-1-hd"));
        assertTrue(settings.voiceEnabled, "the seed carries the toml loop switch");
        assertEquals("sk-from-toml", settings.tts.apiKey);
        assertEquals("tts-1-hd", settings.tts.model);

        // The seed only applies on creation: afterwards voice.json is the truth.
        VoiceSettings reloaded = VoiceSettings.load(file, Map.of("voice.enabled", "false"));
        assertTrue(reloaded.voiceEnabled, "a re-read must not re-apply the seed");
        assertEquals("sk-from-toml", reloaded.tts.apiKey);
    }

    @Test
    void editsSurviveARoundTrip(@TempDir Path dir) throws Exception {
        File file = dir.resolve("voice.json").toFile();
        VoiceSettings settings = VoiceSettings.load(file, Map.of());
        settings.tts.enabled = true;
        settings.tts.adapterId = "voxcpm-webui";
        settings.tts.baseUrl = "http://127.0.0.1:8808";
        settings.tts.volume = 0.5;
        settings.asr.language = "zh";
        settings.listen.alwaysOn = true;
        settings.listen.silenceMs = 700;
        settings.listen.energyThreshold = 800;
        settings.save();

        String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
        assertTrue(raw.contains("voxcpm-webui"), "the adapter id is persisted");

        VoiceSettings reloaded = VoiceSettings.load(file, Map.of());
        assertTrue(reloaded.tts.enabled);
        assertEquals("voxcpm-webui", reloaded.tts.adapterId);
        assertEquals("http://127.0.0.1:8808", reloaded.tts.baseUrl);
        assertEquals(0.5, reloaded.tts.volume, 1e-9);
        assertEquals("zh", reloaded.asr.language);
        assertTrue(reloaded.listen.alwaysOn, "the always-on switch persists");
        assertEquals(700, reloaded.listen.silenceMs);
        assertEquals(800, reloaded.listen.energyThreshold);
    }

    @Test
    void toStringNeverCarriesKeys(@TempDir Path dir) {
        VoiceSettings settings = VoiceSettings.load(dir.resolve("voice.json").toFile(), Map.of());
        settings.asr.apiKey = "sk-very-secret";
        settings.tts.apiKey = "sk-also-secret";
        String text = settings.toString();
        assertFalse(text.contains("sk-"), "keys must never leak through toString: " + text);
    }

    @Test
    void aMalformedFileFallsBackToSeedDefaults(@TempDir Path dir) throws Exception {
        File file = dir.resolve("voice.json").toFile();
        Files.writeString(file.toPath(), "{ not json", StandardCharsets.UTF_8);
        VoiceSettings settings = VoiceSettings.load(file, Map.of());
        assertFalse(settings.voiceEnabled);
        assertEquals("whisper-1", settings.asr.model);
        // And saving repairs the file.
        settings.save();
        VoiceSettings repaired = VoiceSettings.load(file, Map.of());
        assertEquals("whisper-1", repaired.asr.model);
    }
}
