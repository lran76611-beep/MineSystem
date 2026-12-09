package com.minesystem.voice;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Drives a Gradio WebUI the way its own client does, verified against the
 * official VoxCPM2 WebUI (gradio 6.22, port 8808):
 *
 * <ol>
 *   <li>{@code POST {base}/gradio_api/queue/join} with
 *       {@code {"data": [...], "fn_index": N, "session_hash": S, "event_data": null}}
 *       — the positional argument array comes from the adapter's {@code args}
 *       and {@code constants}; {@code fn_index} comes from the app's
 *       {@code /config} unless the adapter pins it.</li>
 *   <li>{@code GET {base}/gradio_api/queue/data?session_hash=S} — an SSE stream
 *       whose {@code data:} lines are JSON with a {@code msg} field
 *       (estimation, heartbeat, process_starts, process_completed).</li>
 *   <li>On completion, {@code output.data[0]} is a file reference; download it
 *       via the {@code url} (absolute or relative) or
 *       {@code /gradio_api/file=<path>}.</li>
 * </ol>
 *
 * <p>A reference audio file, when set, is uploaded first via
 * {@code POST {base}/gradio_api/upload} and placed into the argument array as
 * {@code {"path": ..., "meta": {"_type": "gradio.FileData"}}} — gradio 6 rejects
 * a bare server path string.
 */
@OnlyIn(Dist.CLIENT)
final class GradioTtsFlow {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    private final HttpClient client;
    /** Uploaded reference path and resolved fn index, per base URL - both are
     * session constants, and re-sending a 450 KB reference for every sentence
     * of every reply is pure waste. */
    private final java.util.Map<String, String> refUploads = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Integer> fnIndexes = new java.util.concurrent.ConcurrentHashMap<>();

    GradioTtsFlow(HttpClient client) {
        this.client = client;
    }

    /**
     * Runs the full flow. {@code request} carries the form values; the adapter
     * says where each one lands in the argument array.
     */
    TtsClient.Result synthesize(TtsAdapter adapter, String baseUrl, String apiKey,
                                TtsClient.Request request) {
        String base = baseUrl.replaceAll("/+$", "");
        try {
            int fnIndex = resolveFnIndex(adapter, base, apiKey);

            Object[] data = new Object[Math.max(0, adapter.argCount)];
            if (adapter.constants != null) {
                for (Map.Entry<String, Object> entry : adapter.constants.entrySet()) {
                    data[Integer.parseInt(entry.getKey())] = entry.getValue();
                }
            }
            if (adapter.args != null) {
                for (Map.Entry<String, Integer> entry : adapter.args.entrySet()) {
                    String what = entry.getKey();
                    int index = entry.getValue();
                    switch (what) {
                        case "text" -> data[index] = request.text();
                        case "control" -> data[index] = request.control() == null ? "" : request.control();
                        case "refText" -> data[index] = request.refText() == null ? "" : request.refText();
                        case "refTextToggle" -> data[index] = request.refText() != null
                                && !request.refText().isBlank();
                        case "reference" -> data[index] = referenceFile(base, apiKey, request);
                        default -> LOGGER.warn("[minesystem] unknown gradio arg '{}' in adapter {}",
                                what, adapter.id);
                    }
                }
            }
            if (adapter.seedIndex != null) {
                data[adapter.seedIndex] = ThreadLocalRandom.current().nextLong(0, 1L << 31);
            }

            String session = UUID.randomUUID().toString().replace("-", "");
            JsonObject join = new JsonObject();
            join.addProperty("fn_index", fnIndex);
            join.addProperty("session_hash", session);
            join.add("data", GSON.toJsonTree(data));
            join.add("event_data", null);

            joinQueue(base, apiKey, join);
            JsonObject completed = readStream(base + "/gradio_api/queue/data?session_hash=" + session,
                    timeoutMs(adapter));
            if (completed == null) return TtsClient.Result.failure("gradio stream ended without a result");
            if (!completed.has("output") || !completed.get("output").isJsonObject()) {
                return TtsClient.Result.failure("gradio result without output");
            }
            JsonObject output = completed.getAsJsonObject("output");
            if (!completed.has("success") || !completed.get("success").getAsBoolean()) {
                String message = output.has("error") && !output.get("error").isJsonNull()
                        ? textOr(output.get("error")) : "(no message)";
                return TtsClient.Result.failure("gradio app error: " + message);
            }
            JsonArray result = output.has("data") && output.get("data").isJsonArray()
                    ? output.getAsJsonArray("data") : null;
            if (result == null || result.size() == 0) return TtsClient.Result.failure("gradio result without data");

            String fileRef = fileReference(result.get(0));
            if (fileRef == null) return TtsClient.Result.failure("gradio result has no audio file");
            byte[] audio = download(base, apiKey, fileRef);
            if (audio.length == 0) return TtsClient.Result.failure("empty audio from gradio app");
            return TtsClient.Result.success(audio);
        } catch (TtsClient.Result.Holder failure) {
            return failure.result;
        } catch (java.net.http.HttpTimeoutException e) {
            return TtsClient.Result.failure("gradio app timed out");
        } catch (java.net.ConnectException e) {
            return TtsClient.Result.failure(TtsClient.connectRefused(base));
        } catch (Exception e) {
            LOGGER.warn("[minesystem] gradio TTS flow failed: {}", e.toString());
            return TtsClient.Result.failure(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ---- steps -------------------------------------------------------------

    private int resolveFnIndex(TtsAdapter adapter, String base, String apiKey) throws Exception {
        if (adapter.fnIndex != null) return adapter.fnIndex;
        Integer cached = fnIndexes.get(base);
        if (cached != null) return cached;
        JsonObject config = getJson(base + "/config", apiKey);
        if (config != null && config.has("dependencies") && config.get("dependencies").isJsonArray()) {
            for (JsonElement element : config.getAsJsonArray("dependencies")) {
                if (!element.isJsonObject()) continue;
                JsonObject dependency = element.getAsJsonObject();
                if (adapter.apiName.equals(textOr(dependency.get("api_name")))) {
                    int index = dependency.get("id").getAsInt();
                    fnIndexes.put(base, index);
                    return index;
                }
            }
        }
        throw TtsClient.Result.fail("api '" + adapter.apiName + "' not found in the app's /config");
    }

    private String joinQueue(String base, String apiKey, JsonObject join) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + "/gradio_api/queue/join"))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(60))
                .POST(HttpRequest.BodyPublishers.ofString(join.toString(), StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey.trim());
        HttpResponse<String> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw TtsClient.Result.fail("queue join HTTP " + response.statusCode() + ": "
                    + TtsClient.snippet(response.body()));
        }
        JsonObject body = GSON.fromJson(response.body(), JsonObject.class);
        if (body == null || !body.has("event_id")) {
            throw TtsClient.Result.fail("queue join did not return an event id");
        }
        return body.get("event_id").getAsString();
    }

    /** Reads the queue's SSE stream until the joined job completes; null on a silent close. */
    private JsonObject readStream(String sessionUrl, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(sessionUrl))
                .timeout(Duration.ofMillis(timeoutMs))
                .GET();
        HttpResponse<java.io.InputStream> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw TtsClient.Result.fail("queue stream HTTP " + response.statusCode());
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (System.nanoTime() > deadline) {
                    throw TtsClient.Result.fail("gradio app timed out mid-generation");
                }
                line = line.trim();
                if (!line.startsWith("data:") || line.length() <= 5) continue;
                JsonObject msg;
                try {
                    msg = GSON.fromJson(line.substring(5).trim(), JsonObject.class);
                } catch (Exception e) {
                    continue;
                }
                if (msg == null || !msg.has("msg")) continue;
                String kind = textOr(msg.get("msg"));
                if ("process_completed".equals(kind)) return msg;
                if ("error".equals(kind)) {
                    throw TtsClient.Result.fail("gradio error event: " + msg);
                }
                // estimation / heartbeat / process_starts just mark progress.
            }
        }
        return null;
    }

    /** Uploads the reference wav and wraps it the way gradio 6 validates. */
    private Object referenceFile(String base, String apiKey, TtsClient.Request request) throws Exception {
        byte[] audio = request.refAudio();
        if (audio == null || audio.length == 0) return null;
        String fileName = request.refPath() == null || request.refPath().isBlank()
                ? "reference.wav" : new File(request.refPath()).getName();
        String cacheKey = base + "|" + (request.refPath() == null ? "" : request.refPath());
        String cachedPath = refUploads.get(cacheKey);
        if (cachedPath != null) return fileData(cachedPath);
        String boundary = "----aisys" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"files\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(audio);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(base + "/gradio_api/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .timeout(Duration.ofSeconds(60))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey.trim());
        HttpResponse<String> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw TtsClient.Result.fail("reference upload HTTP " + response.statusCode() + ": "
                    + TtsClient.snippet(response.body()));
        }
        JsonArray uploaded = GSON.fromJson(response.body(), JsonArray.class);
        if (uploaded == null || uploaded.size() == 0 || !uploaded.get(0).isJsonPrimitive()) {
            throw TtsClient.Result.fail("reference upload returned no path");
        }
        String serverPath = uploaded.get(0).getAsString();
        refUploads.put(cacheKey, serverPath);
        return fileData(serverPath);
    }

    /** The gradio FileData wrapper: a bare server path is rejected by gradio 6. */
    private static JsonObject fileData(String serverPath) {
        JsonObject file = new JsonObject();
        file.addProperty("path", serverPath);
        JsonObject meta = new JsonObject();
        meta.addProperty("_type", "gradio.FileData");
        file.add("meta", meta);
        return file;
    }

    /** Output data[0]: the file's url when present, else its path via the file route. */
    private String fileReference(JsonElement element) {
        if (element == null || !element.isJsonObject()) return null;
        JsonObject file = element.getAsJsonObject();
        if (file.has("url") && !file.get("url").isJsonNull()) {
            return file.get("url").getAsString();
        }
        if (file.has("path") && !file.get("path").isJsonNull()) {
            return "/gradio_api/file=" + file.get("path").getAsString();
        }
        return null;
    }

    private byte[] download(String base, String apiKey, String fileRef) throws Exception {
        URI uri = resolveFileUri(base, fileRef);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(120))
                .GET();
        if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey.trim());
        HttpResponse<byte[]> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw TtsClient.Result.fail("audio download HTTP " + response.statusCode());
        }
        byte[] audio = response.body();
        return audio == null ? new byte[0] : audio;
    }

    // ---- helpers -----------------------------------------------------------

    private static long timeoutMs(TtsAdapter adapter) {
        return (adapter.timeoutSeconds > 0 ? adapter.timeoutSeconds : 300) * 1000L;
    }

    private static String textOr(JsonElement element) {
        return element == null || element.isJsonNull() ? "" : element.getAsString();
    }

    /** File refs carry Windows paths; Java URIs refuse raw backslashes, so normalise BEFORE parsing. */
    private static URI resolveFileUri(String base, String fileRef) throws Exception {
        URI baseUri = URI.create(base);
        // The real WebUI's url field embeds the raw Windows path (C:\Users\...),
        // and URI.create throws "illegal character in path" on the first backslash
        // - so flatten separators first, then cut the path out of the absolute form.
        String ref = fileRef.replace('\\', '/');
        if (ref.startsWith("http")) {
            int pathStart = ref.indexOf('/', ref.indexOf("//") + 2);
            ref = pathStart >= 0 ? ref.substring(pathStart) : "/";
        }
        String path = ref.startsWith("/") ? ref : "/" + ref;
        return new URI(baseUri.getScheme(), null, baseUri.getHost(), baseUri.getPort(), path, null, null);
    }

    private JsonObject getJson(String url, String apiKey) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .GET();
        if (apiKey != null && !apiKey.isBlank()) builder.header("Authorization", "Bearer " + apiKey.trim());
        HttpResponse<String> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) return null;
        return GSON.fromJson(response.body(), JsonObject.class);
    }
}
