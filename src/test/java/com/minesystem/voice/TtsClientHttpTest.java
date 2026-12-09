package com.minesystem.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives {@link TtsClient} against a local HTTP server standing in for real
 * services. The gradio case replays the exact wire protocol captured from the
 * official VoxCPM2 WebUI: /config for the fn index, /gradio_api/upload,
 * /gradio_api/queue/join, an SSE queue stream, and a file download.
 */
class TtsClientHttpTest {

    private HttpServer server;
    private String base;
    private final TtsClient tts = new TtsClient();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void respond(String path, byte[] body, String contentType,
                         AtomicReference<String> seenBody, AtomicReference<String> seenPath) {
        server.createContext(path, exchange -> {
            if (seenPath != null) seenPath.set(exchange.getRequestURI().getPath());
            if (seenBody != null) {
                seenBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
    }

    @Test
    void anOpenaiAdapterShapesTheBodyFromItsFields(@TempDir Path dir) throws Exception {
        byte[] audio = "RIFF0000WAVEfmt".getBytes(StandardCharsets.US_ASCII);
        AtomicReference<String> seenBody = new AtomicReference<>();
        respond("/tts", audio, "audio/wav", seenBody, null);

        Path ref = dir.resolve("hello.wav");
        Files.writeString(ref, "RIFFwavref", StandardCharsets.US_ASCII);

        TtsAdapter adapter = new TtsAdapter();
        adapter.id = "sovits-like";
        adapter.path = "/tts";
        adapter.inputField = "text";
        adapter.modelField = "";
        adapter.voiceField = "";
        adapter.formatField = "";
        adapter.extra.put("prompt_text", "{refText}");
        adapter.extra.put("ref_audio_path", "{refPath}");

        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;
        cfg.model = "ignored-model";
        cfg.voice = "ignored-voice";
        cfg.format = "wav";
        cfg.refAudioPath = ref.toString();
        cfg.refText = "你好";

        TtsClient.Result result = tts.synthesize(adapter, cfg, "测试一句话");
        assertTrue(result.ok(), result.error());
        assertArrayEquals(audio, result.audio());

        JsonObject body = JsonParser.parseString(seenBody.get()).getAsJsonObject();
        assertEquals("测试一句话", body.get("text").getAsString(), "inputField renames the text field");
        assertFalse(body.has("model"), "a blank modelField omits the field");
        assertFalse(body.has("voice"), "a blank voiceField omits the field");
        assertFalse(body.has("response_format"), "a blank formatField omits the field");
        assertEquals("你好", body.get("prompt_text").getAsString(), "the {refText} placeholder fills in");
        assertEquals(ref.toString(), body.get("ref_audio_path").getAsString(), "the {refPath} placeholder fills in");
    }

    @Test
    void aPlaceholderWithoutReferenceAudioDropsItsEntry() throws Exception {
        AtomicReference<String> seenBody = new AtomicReference<>();
        respond("/audio/speech", "RIFF".getBytes(StandardCharsets.US_ASCII), "audio/wav", seenBody, null);

        TtsAdapter adapter = new TtsAdapter();
        adapter.extra.put("ref_audio", "{refB64}");
        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;
        cfg.refAudioPath = "";

        TtsClient.Result result = tts.synthesize(adapter, cfg, "无参考音频");
        assertTrue(result.ok(), result.error());
        assertFalse(JsonParser.parseString(seenBody.get()).getAsJsonObject().has("ref_audio"),
                "a missing reference must not send an empty placeholder");
    }

    @Test
    void cloneUploadSendsTheReferenceAndReturnsTheVoiceUri(@TempDir Path dir) throws Exception {
        Path ref = dir.resolve("ref.wav");
        Files.writeString(ref, "RIFF____WAVEfmt", StandardCharsets.US_ASCII);
        AtomicReference<String> seenBody = new AtomicReference<>();
        respond("/uploads/audio/voice", "{\"uri\":\"speech:my-voice:a:b\"}".getBytes(StandardCharsets.UTF_8),
                "application/json", seenBody, null);

        TtsAdapter adapter = new TtsAdapter();
        adapter.id = "siliconflow-like";
        adapter.baseUrl = base;
        adapter.clonePath = "/uploads/audio/voice";

        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;
        cfg.model = "FunAudioLLM/CosyVoice2-0.5B";
        cfg.refAudioPath = ref.toString();
        cfg.refText = "参考内容";
        cfg.cloneName = "my-voice";

        TtsClient.CloneOutcome outcome = tts.cloneVoice(adapter, cfg);
        assertTrue(outcome.ok(), outcome.error());
        assertEquals("speech:my-voice:a:b", outcome.voiceUri());

        JsonObject body = JsonParser.parseString(seenBody.get()).getAsJsonObject();
        assertEquals("FunAudioLLM/CosyVoice2-0.5B", body.get("model").getAsString());
        assertEquals("my-voice", body.get("customName").getAsString());
        assertEquals("参考内容", body.get("text").getAsString());
        assertTrue(body.get("audio").getAsString().startsWith("data:audio/wav;base64,"),
                "the reference is sent as a base64 data uri");
    }

    @Test
    void cloneWithoutAReferenceFileFailsBeforeAnyRequest() {
        TtsAdapter adapter = new TtsAdapter();
        adapter.clonePath = "/uploads/audio/voice";
        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;
        cfg.refAudioPath = "";
        cfg.refText = "no file behind this";

        TtsClient.CloneOutcome outcome = tts.cloneVoice(adapter, cfg);
        assertFalse(outcome.ok());
        assertTrue(outcome.error().contains("reference audio"));
    }

    @Test
    void theGradioFlowFollowsTheCapturedVoxcpmProtocol(@TempDir Path dir) throws Exception {
        byte[] audio = "RIFF0000WAVEdata64k".getBytes(StandardCharsets.US_ASCII);
        AtomicReference<String> joinBody = new AtomicReference<>();

        respond("/config",
                "{\"dependencies\":[{\"id\":4,\"api_name\":\"generate\"}]}".getBytes(StandardCharsets.UTF_8),
                "application/json", null, null);
        respond("/gradio_api/upload", "[\"C:\\\\gtmp\\\\ref.wav\"]".getBytes(StandardCharsets.UTF_8),
                "application/json", null, null);
        respond("/gradio_api/queue/join", "{\"event_id\":\"evt1\"}".getBytes(StandardCharsets.UTF_8),
                "application/json", joinBody, null);

        // The real WebUI answers with the raw Windows path in the url field;
        // that shape once broke URI.create (illegal character in path).
        String audioPath = "C:\\gtmp\\audio.wav";                                  // as the client sees it
        String jsonEscaped = audioPath.replace("\\", "\\\\");                       // escaped inside the JSON text
        String fileUrl = base + "/gradio_api/file=" + audioPath;
        String completed = "{\"msg\":\"process_completed\",\"output\":{\"data\":"
                + "[{\"path\":\"" + jsonEscaped + "\",\"url\":\""
                + fileUrl.replace("\\", "\\\\") + "\"}],"
                + "\"error\":\"\"},\"success\":true}";
        String sse = "data: {\"msg\":\"estimation\"}\n\n"
                + "data: {\"msg\":\"process_starts\"}\n\n"
                + "data: {\"msg\":\"heartbeat\"}\n\n"
                + "data: " + completed + "\n\n";
        respond("/gradio_api/queue/data", sse.getBytes(StandardCharsets.UTF_8), "text/event-stream", null, null);
        AtomicReference<String> filePath = new AtomicReference<>();
        // Root context as a catch-all: the sun HttpServer's prefix matching is
        // unreliable on the "=" in the file route, and the longest-prefix rule
        // still lets the other endpoints win on their own paths.
        server.createContext("/", exchange -> {
            filePath.set(exchange.getRequestURI().getPath());
            exchange.getResponseHeaders().set("Content-Type", "audio/wav");
            exchange.sendResponseHeaders(200, audio.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(audio);
            }
        });
        assertTrue(filePath.get() == null, "no request should have been made yet");

        Path ref = dir.resolve("ref.wav");
        Files.writeString(ref, "RIFFwavref", StandardCharsets.US_ASCII);

        TtsAdapter adapter = new TtsAdapter();
        adapter.id = "voxcpm-webui";
        adapter.kind = "gradio";
        adapter.baseUrl = base;
        adapter.apiName = "generate";
        adapter.argCount = 10;
        adapter.args.put("text", 0);
        adapter.args.put("control", 1);
        adapter.args.put("reference", 2);
        adapter.args.put("refTextToggle", 3);
        adapter.args.put("refText", 4);
        adapter.constants.put("5", 2.0);
        adapter.constants.put("6", false);
        adapter.constants.put("7", false);
        adapter.constants.put("8", 10);
        adapter.seedIndex = 9;

        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;
        cfg.control = "年轻的女性声音，温柔清晰";
        cfg.refAudioPath = ref.toString();
        cfg.refText = "你好，我是你的系统。";

        TtsClient.Result result = tts.synthesize(adapter, cfg, "克隆一句话");
        assertTrue(result.ok(), result.error());
        assertArrayEquals(audio, result.audio());
        String downloadPath = filePath.get();
        assertNotNull(downloadPath, "the result file must be downloaded");
        assertTrue(downloadPath.startsWith("/gradio_api/file="),
                "the download must hit the gradio file route, got: " + downloadPath);

        JsonObject join = JsonParser.parseString(joinBody.get()).getAsJsonObject();
        assertEquals(4, join.get("fn_index").getAsInt(), "the fn index resolves from /config");
        var data = join.getAsJsonArray("data");
        assertEquals(10, data.size());
        assertEquals("克隆一句话", data.get(0).getAsString());
        assertEquals("年轻的女性声音，温柔清晰", data.get(1).getAsString());
        JsonObject reference = data.get(2).getAsJsonObject();
        assertEquals("C:\\gtmp\\ref.wav", reference.get("path").getAsString(),
                "the uploaded server path goes into the reference arg");
        assertEquals("gradio.FileData", reference.getAsJsonObject("meta").get("_type").getAsString(),
                "gradio 6 requires the FileData meta wrapper");
        assertTrue(data.get(3).getAsBoolean(), "a non-blank transcript turns use_prompt_text on");
        assertEquals("你好，我是你的系统。", data.get(4).getAsString());
        assertEquals(2.0, data.get(5).getAsDouble(), 1e-9, "constants land on their positions");
        assertTrue(data.get(9).isJsonPrimitive(), "the seed position gets a number");
    }

    @Test
    void anAppErrorInTheQueueStreamBecomesAFailure() throws Exception {
        respond("/config",
                "{\"dependencies\":[{\"id\":2,\"api_name\":\"generate\"}]}".getBytes(StandardCharsets.UTF_8),
                "application/json", null, null);
        respond("/gradio_api/queue/join", "{\"event_id\":\"evt2\"}".getBytes(StandardCharsets.UTF_8),
                "application/json", null, null);
        String completed = "{\"msg\":\"process_completed\",\"output\":{\"error\":\"VoxCPM._generate() boom\"},"
                + "\"success\":false}";
        String sse = "data: {\"msg\":\"process_starts\"}\n\n" + "data: " + completed + "\n\n";
        respond("/gradio_api/queue/data", sse.getBytes(StandardCharsets.UTF_8), "text/event-stream", null, null);

        TtsAdapter adapter = new TtsAdapter();
        adapter.kind = "gradio";
        adapter.baseUrl = base;
        adapter.apiName = "generate";
        adapter.argCount = 1;
        adapter.args.put("text", 0);

        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = base;

        TtsClient.Result result = tts.synthesize(adapter, cfg, "任意文本");
        assertFalse(result.ok(), "an app-side error must surface as a failure");
        assertTrue(result.error().contains("VoxCPM._generate() boom"), result.error());
    }
}
