package com.minesystem.voice;

import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * Speech synthesis through a {@link TtsAdapter}: either a single OpenAI-shaped
 * {@code POST} ({@code /audio/speech}, SiliconFlow, GPT-SoVITS api_v2, VoxCPM2
 * on vLLM-Omni — all just differently configured bodies) or a Gradio WebUI
 * driven by {@link GradioTtsFlow}.
 *
 * <p>Prefers WAV output because it needs no decoder at all; MP3 also plays
 * thanks to the bundled jlayer decoder. Whatever the service returns is sniffed
 * at playback time.
 */
@OnlyIn(Dist.CLIENT)
public final class TtsClient {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private final GradioTtsFlow gradio = new GradioTtsFlow(client);

    /** One synthesis job's form values. {@code refPath} is the configured reference file. */
    public record Request(String text, String model, String voice, String format,
                          String control, byte[] refAudio, String refPath, String refText) {
    }

    public record Result(boolean ok, byte[] audio, String error) {
        public static Result success(byte[] audio) {
            return new Result(true, audio, "");
        }

        public static Result failure(String error) {
            return new Result(false, new byte[0], error);
        }

        /** Carries a known failure out of deep control flow without stringly returns. */
        public static final class Holder extends RuntimeException {
            public final Result result;

            Holder(Result result) {
                super(result.error(), null, false, false);
                this.result = result;
            }
        }

        static Holder fail(String error) {
            return new Holder(failure(error));
        }
    }

    /** Result of a clone-upload: the voice id to put into the voice field. */
    public record CloneOutcome(boolean ok, String voiceUri, String error) {
    }

    /**
     * Synthesizes {@code text} through the adapter. Falls back to the plain
     * OpenAI body when the adapter id no longer resolves, so a deleted preset
     * degrades to the safest shape instead of failing.
     */
    public Result synthesize(TtsAdapter adapter, VoiceSettings.Tts cfg, String text) {
        if (text == null || text.isBlank()) return Result.failure("nothing to speak");
        if (adapter == null) adapter = new TtsAdapter();
        String base = pick(cfg.baseUrl, adapter.baseUrl, "https://api.openai.com/v1");
        Request request = toRequest(cfg, text);
        if (adapter.isGradio()) {
            return gradio.synthesize(adapter, base, cfg.apiKey, request);
        }
        return synthesizeOpenAi(adapter, base, cfg.apiKey, request);
    }

    /**
     * SiliconFlow-style clone upload: reference audio + transcript + custom name
     * become a reusable voice id for the {@code voice} field.
     */
    public CloneOutcome cloneVoice(TtsAdapter adapter, VoiceSettings.Tts cfg) {
        if (adapter == null || !adapter.supportsClone()) {
            return new CloneOutcome(false, "", "this adapter has no clone endpoint");
        }
        File ref = referenceAudioFile(cfg);
        byte[] refBytes = ref == null ? null : refAudio(ref.getAbsolutePath());
        if (refBytes == null) {
            return new CloneOutcome(false, "", "reference audio missing (typed path or persona)");
        }
        String transcript = referenceText(cfg);
        if (transcript.isBlank()) {
            return new CloneOutcome(false, "", "the reference audio needs its transcript");
        }
        String base = pick(cfg.baseUrl, adapter.baseUrl, "https://api.siliconflow.cn/v1");
        String name = cfg.cloneName == null || cfg.cloneName.isBlank()
                ? "aisys-" + UUID.randomUUID().toString().substring(0, 8) : cfg.cloneName.trim();

        JsonObject body = new JsonObject();
        body.addProperty("model", cfg.model);
        body.addProperty("customName", name);
        body.addProperty("text", transcript.trim());
        body.addProperty("audio", dataUri(refBytes));
        try {
            HttpResponse<String> response = post(base + adapter.clonePath, cfg.apiKey,
                    body.toString(), Duration.ofSeconds(120));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new CloneOutcome(false, "", "HTTP " + response.statusCode() + ": "
                        + snippet(response.body()));
            }
            JsonObject root = GSON.fromJson(response.body(), JsonObject.class);
            if (root == null || !root.has("uri")) {
                return new CloneOutcome(false, "", "clone response has no uri: " + snippet(response.body()));
            }
            return new CloneOutcome(true, root.get("uri").getAsString(), "");
        } catch (java.net.ConnectException e) {
            return new CloneOutcome(false, "", connectRefused(base + adapter.clonePath));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] voice clone failed: {}", e.toString());
            return new CloneOutcome(false, "", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Lists the voice ids a service exposes (OpenAI-compatible /audio/voices). */
    public java.util.List<String> listVoices(String baseUrl, String apiKey) {
        String base = pick(baseUrl, "", "https://api.openai.com/v1");
        java.util.List<String> voices = new java.util.ArrayList<>();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/audio/voices"))
                    .timeout(Duration.ofSeconds(20))
                    .GET();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) return voices;

            JsonObject root = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
            com.google.gson.JsonArray array = null;
            if (root.has("data") && root.get("data").isJsonArray()) array = root.getAsJsonArray("data");
            else if (root.has("voices") && root.get("voices").isJsonArray()) array = root.getAsJsonArray("voices");
            if (array == null) return voices;
            for (var element : array) {
                if (element.isJsonObject() && element.getAsJsonObject().has("id")) {
                    voices.add(element.getAsJsonObject().get("id").getAsString());
                } else if (element.isJsonPrimitive()) {
                    voices.add(element.getAsString());
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[minesystem] voice list unavailable: {}", e.toString());
        }
        return voices;
    }

    // ---- openai kind -------------------------------------------------------

    private Result synthesizeOpenAi(TtsAdapter adapter, String base, String apiKey, Request request) {
        String path = adapter.path == null || adapter.path.isBlank() ? "/audio/speech" : adapter.path;
        JsonObject body = new JsonObject();
        body.addProperty(field(adapter.inputField, "input"), request.text());
        String modelField = blankToNull(adapter.modelField);
        if (modelField != null && notBlank(request.model())) body.addProperty(modelField, request.model());
        String voiceField = blankToNull(adapter.voiceField);
        if (voiceField != null && notBlank(request.voice())) body.addProperty(voiceField, request.voice());
        String formatField = blankToNull(adapter.formatField);
        if (formatField != null && notBlank(request.format())) {
            body.addProperty(formatField, normaliseFormat(request.format()));
        }
        if (adapter.extra != null) {
            for (Map.Entry<String, String> entry : adapter.extra.entrySet()) {
                String value = substitute(entry.getValue(), request);
                if (value != null) body.addProperty(entry.getKey(), value);
            }
        }

        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(base + path))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(90))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }
            HttpResponse<byte[]> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Result.failure("HTTP " + response.statusCode() + ": "
                        + snippet(new String(response.body(), StandardCharsets.UTF_8)));
            }
            byte[] audio = response.body();
            if (audio == null || audio.length == 0) return Result.failure("empty audio response");
            return Result.success(audio);
        } catch (java.net.http.HttpTimeoutException e) {
            return Result.failure("speech request timed out");
        } catch (java.net.ConnectException e) {
            return Result.failure(connectRefused(base + path));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] TTS request failed: {}", e.toString());
            return Result.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * Placeholder substitution for adapter {@code extra} values. A value that
     * needs the reference audio but gets none drops the whole entry: sending an
     * empty path or empty base64 would only produce a confusing server error.
     */
    static String substitute(String value, Request request) {
        if (value == null) return null;
        String out = value
                .replace("{text}", nullToEmpty(request.text()))
                .replace("{model}", nullToEmpty(request.model()))
                .replace("{voice}", nullToEmpty(request.voice()))
                .replace("{format}", nullToEmpty(request.format()))
                .replace("{control}", nullToEmpty(request.control()))
                .replace("{refText}", nullToEmpty(request.refText()));
        boolean needsRef = out.contains("{ref");
        if (needsRef) {
            if (request.refAudio() == null) return null;
            out = out.replace("{refB64}", Base64.getEncoder().encodeToString(request.refAudio()))
                    .replace("{refDataUri}", dataUri(request.refAudio()))
                    .replace("{refPath}", nullToEmpty(request.refPath()));
        }
        return out;
    }

    /** Some services ignore {@code response_format}; this only normalises what we ask for. */
    static String normaliseFormat(String format) {
        if (format == null) return "wav";
        String value = format.trim().toLowerCase();
        return switch (value) {
            case "mp3", "wav", "opus", "flac", "aac" -> value;
            default -> "wav";
        };
    }

    static String snippet(String value) {
        if (value == null) return "";
        String oneLine = value.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 200 ? oneLine.substring(0, 200) + "..." : oneLine;
    }

    // ---- helpers -----------------------------------------------------------

    private Request toRequest(VoiceSettings.Tts cfg, String text) {
        File ref = referenceAudioFile(cfg);
        byte[] bytes = ref == null ? null : refAudio(ref.getAbsolutePath());
        return new Request(text, cfg.model, cfg.voice, cfg.format, cfg.control,
                bytes, ref == null ? null : ref.getAbsolutePath(), referenceText(cfg));
    }

    /**
     * The hand-typed reference wins; otherwise the active persona's own
     * reference audio - a persona that ships a voice uses it with zero
     * configuration.
     */
    private static File referenceAudioFile(VoiceSettings.Tts cfg) {
        if (notBlank(cfg.refAudioPath)) {
            File file = new File(cfg.refAudioPath);
            if (file.isFile()) return file;
        }
        Persona persona = PersonaRegistry.active();
        return persona == null ? null : persona.referenceAudio();
    }

    /** The typed transcript wins; otherwise the active persona's reference text. */
    private static String referenceText(VoiceSettings.Tts cfg) {
        if (notBlank(cfg.refText)) return cfg.refText;
        Persona persona = PersonaRegistry.active();
        return persona == null || persona.referenceText == null ? "" : persona.referenceText;
    }

    /** Reads the configured reference audio; a missing file silently means "no reference". */
    private static byte[] refAudio(String path) {
        if (path == null || path.isBlank()) return null;
        try {
            File file = new File(path);
            if (!file.isFile()) {
                LOGGER.warn("[minesystem] reference audio not found: {}", path);
                return null;
            }
            return Files.readAllBytes(file.toPath());
        } catch (Exception e) {
            LOGGER.warn("[minesystem] cannot read reference audio {}: {}", path, e.toString());
            return null;
        }
    }

    /** base64 data URI with the mime sniffed from magic bytes. */
    static String dataUri(byte[] audio) {
        String mime = "audio/mpeg";
        if (audio.length >= 12 && audio[0] == 'R' && audio[1] == 'I' && audio[2] == 'F' && audio[3] == 'F'
                && audio[8] == 'W' && audio[9] == 'A' && audio[10] == 'V' && audio[11] == 'E') {
            mime = "audio/wav";
        } else if (audio.length >= 4 && (audio[0] == 'O' && audio[1] == 'g' && audio[2] == 'g' && audio[3] == 'S')) {
            mime = "audio/ogg";
        } else if (audio.length >= 4 && audio[0] == 'f' && audio[1] == 'L' && audio[2] == 'a' && audio[3] == 'C') {
            mime = "audio/flac";
        } else if (audio.length >= 3 && (audio[0] == 'I' && audio[1] == 'D' && audio[2] == '3')) {
            mime = "audio/mpeg";
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(audio);
    }

    private HttpResponse<String> post(String url, String apiKey, String json, Duration timeout) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey.trim());
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String pick(String primary, String fallback, String last) {
        if (notBlank(primary)) return withScheme(primary);
        if (notBlank(fallback)) return withScheme(fallback);
        return last;
    }

    /**
     * Base URLs are hand-typed, and "127.0.0.1:8808" without a scheme is the
     * natural way to type a local address - but java.net.http refuses a URI
     * with no scheme ("URI with undefined scheme"). Plain host:port is HTTP
     * everywhere in this mod's context, so add it.
     */
    static String withScheme(String base) {
        String trimmed = base.trim().replaceAll("/+$", "");
        trimmed = trimmed.replaceFirst("(?i)^[a-z][a-z0-9+.-]*://(localhost(:[0-9]+)?)", "http://127.0.0.1$2");
        if (trimmed.matches("(?i)^localhost(:[0-9]+)?(/.*)?")) {
            trimmed = trimmed.replaceFirst("(?i)^localhost", "127.0.0.1");
        }
        return trimmed.matches("(?i)^[a-z][a-z0-9+.-]*://.*") ? trimmed : "http://" + trimmed;
    }

    /** A connect refusal names the address and says what it usually means. */
    static String connectRefused(String url) {
        return "无法连接 " + url + "（服务没在运行，或端口写错了？）";
    }

    private static String field(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
