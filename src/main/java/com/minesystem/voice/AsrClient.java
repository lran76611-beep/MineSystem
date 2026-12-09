package com.minesystem.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Remote speech recognition: {@code POST {base}/audio/transcriptions} with a
 * multipart body, the same shape OpenAI-compatible services accept.
 */
@OnlyIn(Dist.CLIENT)
public final class AsrClient {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    /** Result of a transcription attempt. */
    public record Result(boolean ok, String text, String error) {
        static Result success(String text) {
            return new Result(true, text, "");
        }

        static Result failure(String error) {
            return new Result(false, "", error);
        }
    }

    public Result transcribe(String baseUrl, String apiKey, String model,
                             String language, byte[] wav) {
        if (wav == null || wav.length == 0) return Result.failure("no audio recorded");

        String base = (baseUrl == null || baseUrl.isBlank())
                ? "https://api.openai.com/v1" : TtsClient.withScheme(baseUrl);

        String boundary = "----aisys" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, model, language, wav);

        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/audio/transcriptions"))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .timeout(Duration.ofSeconds(90))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey.trim());
            }

            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return Result.failure("HTTP " + response.statusCode() + ": " + snippet(response.body()));
            }
            return Result.success(parseText(response.body()));
        } catch (java.net.http.HttpTimeoutException e) {
            return Result.failure("transcription timed out");
        } catch (java.net.ConnectException e) {
            return Result.failure(TtsClient.connectRefused(base + "/audio/transcriptions"));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] ASR request failed: {}", e.toString());
            return Result.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Transcription endpoints return either {"text":...} or {"text":...} nested under data. */
    static String parseText(String json) {
        if (json == null || json.isBlank()) return "";
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("text") && !root.get("text").isJsonNull()) {
                return root.get("text").getAsString().trim();
            }
            if (root.has("data") && root.get("data").isJsonObject()) {
                JsonObject data = root.getAsJsonObject("data");
                if (data.has("text") && !data.get("text").isJsonNull()) {
                    return data.get("text").getAsString().trim();
                }
            }
            if (root.has("result") && root.get("result").isJsonObject()) {
                JsonObject result = root.getAsJsonObject("result");
                if (result.has("text") && !result.get("text").isJsonNull()) {
                    return result.get("text").getAsString().trim();
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[minesystem] could not parse transcription response");
        }
        return "";
    }

    /** Builds the multipart body: model, optional language, then the audio file. */
    static byte[] multipart(String boundary, String model, String language, byte[] wav) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        appendText(out, boundary, "model", model == null || model.isBlank() ? "whisper-1" : model);
        if (language != null && !language.isBlank()) {
            appendText(out, boundary, "language", language);
        }

        StringBuilder head = new StringBuilder();
        head.append("--").append(boundary).append("\r\n");
        head.append("Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n");
        head.append("Content-Type: audio/wav\r\n\r\n");
        write(out, head.toString().getBytes(StandardCharsets.UTF_8));
        write(out, wav);
        write(out, "\r\n".getBytes(StandardCharsets.UTF_8));

        write(out, ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private static void appendText(ByteArrayOutputStream out, String boundary, String name, String value) {
        StringBuilder head = new StringBuilder();
        head.append("--").append(boundary).append("\r\n");
        head.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n");
        head.append(value).append("\r\n");
        write(out, head.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void write(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    private static String snippet(String body) {
        if (body == null) return "";
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 200 ? oneLine.substring(0, 200) + "..." : oneLine;
    }
}
