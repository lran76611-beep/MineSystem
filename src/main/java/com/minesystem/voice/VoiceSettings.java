package com.minesystem.voice;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * Live settings for the voice loop, edited from the API page's audio tab.
 *
 * <p>This mirrors {@link com.minesystem.llm.LlmSources}: a JSON file in
 * {@code config/minesystem/} rather than Forge's TOML spec, so that edits
 * apply without a client restart and keys typed into the UI are never run
 * through Forge's config machinery. The TOML {@code [voice]} section is only
 * read once, to seed this file, when it does not exist yet.
 *
 * <p>API keys are stored in plaintext here — the same trust model as
 * sources.json — and never written to the log.
 */
@OnlyIn(Dist.CLIENT)
public class VoiceSettings {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    /** Speech recognition (OpenAI-compatible /audio/transcriptions). */
    public static class Asr {
        public String baseUrl = "https://api.openai.com/v1";
        public String apiKey = "";
        public String model = "whisper-1";
        public String language = "";
    }

    /** Speech synthesis, driven by a TTS adapter from the adapter store. */
    public static class Tts {
        public boolean enabled;
        public String adapterId = "openai";
        public String baseUrl = "https://api.openai.com/v1";
        public String apiKey = "";
        public String model = "tts-1";
        public String voice = "alloy";
        /** Voice design instruction (VoxCPM-style services; empty elsewhere). */
        public String control = "";
        public String format = "wav";
        public double volume = 1.0;
        /** Reference audio for voice cloning, as a local file path. */
        public String refAudioPath = "";
        /** Transcript of the reference audio (ultimate cloning / clone upload). */
        public String refText = "";
        /** Custom name for the cloned voice (SiliconFlow-style clone upload). */
        public String cloneName = "";
    }

    /** Always-on microphone: on/off and the segmentation tunables. */
    public static class Listen {
        public boolean alwaysOn;
        /** Longest single utterance, in seconds. */
        public int micSeconds = 15;
        /** How much trailing silence (ms) ends an utterance. */
        public int silenceMs = 900;
        /** Utterances shorter than this (ms) are noise, not speech. */
        public int minSpeechMs = 300;
        /** RMS energy above which a 20 ms frame counts as speech. */
        public int energyThreshold = 500;
        /** Kept before the first loud frame so word starts are not clipped (ms). */
        public int preRollMs = 300;
    }

    /** Gates the voice loop as a whole. */
    public boolean voiceEnabled;
    public Asr asr = new Asr();
    public Tts tts = new Tts();
    public Listen listen = new Listen();

    private transient File file;

    private VoiceSettings(File file) {
        this.file = file;
    }

    /**
     * Loads {@code voice.json}, or seeds a fresh one when absent. {@code seed}
     * carries the TOML values as {@code section.key} → string so an existing
     * setup survives the migration without Forge config classes on the path.
     */
    public static VoiceSettings load(File file, Map<String, String> seed) {
        if (file.isFile()) {
            try {
                String raw = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
                VoiceSettings read = GSON.fromJson(root, VoiceSettings.class);
                if (read != null) {
                    if (read.asr == null) read.asr = new Asr();
                    if (read.tts == null) read.tts = new Tts();
                    if (read.listen == null) read.listen = new Listen();
                    read.file = file;
                    return read;
                }
            } catch (Exception e) {
                LOGGER.warn("[minesystem] failed to read {}: {}", file, e.toString());
            }
        }
        VoiceSettings settings = new VoiceSettings(file);
        settings.seedFrom(seed);
        settings.save();
        return settings;
    }

    /** TOML values, applied only where the user had moved them off the defaults. */
    private void seedFrom(Map<String, String> seed) {
        voiceEnabled = bool(seed.get("voice.enabled"), voiceEnabled);
        asr.baseUrl = string(seed.get("asr.base_url"), asr.baseUrl);
        asr.apiKey = string(seed.get("asr.api_key"), asr.apiKey);
        asr.model = string(seed.get("asr.model"), asr.model);
        asr.language = string(seed.get("asr.language"), asr.language);
        tts.enabled = bool(seed.get("tts.enabled"), tts.enabled);
        tts.baseUrl = string(seed.get("tts.base_url"), tts.baseUrl);
        tts.apiKey = string(seed.get("tts.api_key"), tts.apiKey);
        tts.model = string(seed.get("tts.model"), tts.model);
        tts.voice = string(seed.get("tts.voice"), tts.voice);
        tts.format = string(seed.get("tts.format"), tts.format);
        tts.volume = seed.containsKey("tts.volume")
                ? parseDouble(seed.get("tts.volume"), tts.volume) : tts.volume;
        listen.micSeconds = seed.containsKey("voice.mic_seconds")
                ? parseInt(seed.get("voice.mic_seconds"), listen.micSeconds) : listen.micSeconds;
    }

    public synchronized boolean save() {
        try {
            File parent = file == null ? null : file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
            Files.writeString(file.toPath(), GSON.toJson(this), StandardCharsets.UTF_8);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] failed to write {}: {}", file, e.toString());
            return false;
        }
    }

    /** The file the settings were loaded from (also where save writes). */
    public File file() {
        return file;
    }

    @Override
    public String toString() {
        // Never include keys: this class ends up in logs if anything prints it.
        return "VoiceSettings{voiceEnabled=" + voiceEnabled + ", asrConfigured="
                + (!asr.apiKey.isBlank()) + ", ttsConfigured=" + (!tts.apiKey.isBlank()) + "}";
    }

    private static boolean bool(String raw, boolean fallback) {
        return raw == null ? fallback : raw.equalsIgnoreCase("true");
    }

    private static String string(String raw, String fallback) {
        return raw == null ? fallback : raw;
    }

    private static double parseDouble(String raw, double fallback) {
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
