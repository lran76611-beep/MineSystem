package com.minesystem.voice;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One TTS backend, described by a JSON file in {@code config/minesystem/tts/}.
 *
 * <p>The audio page's synthesis request is driven entirely by these files: a new
 * service with an unusual shape is a new JSON file, not a code change. Two kinds
 * cover the ecosystem we know about:
 *
 * <ul>
 *   <li>{@code openai} — a single {@code POST} whose JSON body is assembled from
 *       the field names below plus {@link #extra} (values may contain
 *       {@code {text} {model} {voice} {format} {refB64} {refDataUri} {refPath}
 *       {refText}} placeholders, filled from the form when a reference audio file
 *       is set). The response body is the audio bytes. OpenAI, SiliconFlow,
 *       GPT-SoVITS api_v2 and VoxCPM2 served by vLLM-Omni all fit this kind.</li>
 *   <li>{@code gradio} — a Gradio WebUI, driven the way its own client does it:
 *       upload the reference file, join the queue at the adapter's
 *       {@link #apiName} with a positional argument array built from
 *       {@link #args} and {@link #constants}, read the queue's SSE stream, then
 *       download the output file. Verified against the official VoxCPM2 WebUI.</li>
 * </ul>
 *
 * <p>Files are seeded from the jar on first run and never overwritten, so a
 * bundled preset can be edited locally like any persona asset.
 */
@OnlyIn(Dist.CLIENT)
public class TtsAdapter {

    public String id = "";
    public String name = "";
    public String description = "";
    public String kind = "openai";
    /** Suggested base URL for an empty form field. */
    public String baseUrl = "";

    // ---- kind = openai ----------------------------------------------------

    /** Endpoint path appended to the base URL. */
    public String path = "/audio/speech";
    public String inputField = "input";
    /** Blank omits the field from the request body. */
    public String modelField = "model";
    public String voiceField = "voice";
    public String formatField = "response_format";
    /** Extra body entries copied verbatim, with placeholder substitution. */
    public Map<String, String> extra = new LinkedHashMap<>();
    /** Clone-upload endpoint (e.g. SiliconFlow /uploads/audio/voice); blank disables. */
    public String clonePath = "";

    // ---- kind = gradio ----------------------------------------------------

    public String apiName = "generate";
    /** Resolved from the app's /config when null. */
    public Integer fnIndex = null;
    public int argCount = 0;
    /** UI value → argument position: text, control, reference, refText, refTextToggle. */
    public Map<String, Integer> args = new LinkedHashMap<>();
    /** Fixed values by position, e.g. sliders and checkboxes the form does not expose. */
    public Map<String, Object> constants = new LinkedHashMap<>();
    /** Position fed a random seed integer, for apps that require one (e.g. VoxCPM). */
    public Integer seedIndex = null;
    public int timeoutSeconds = 300;

    public boolean isGradio() {
        return "gradio".equals(kind);
    }

    public boolean supportsClone() {
        return clonePath != null && !clonePath.isBlank();
    }

    /** True when the kind is one we know how to drive. */
    public boolean isSupported() {
        return "openai".equals(kind) || isGradio();
    }

    /** Returns whether the adapter can consume a value from the matching settings control. */
    public boolean supportsSettingField(String field) {
        return switch (field) {
            case "baseUrl", "volume" -> true;
            case "apiKey" -> !isGradio();
            case "model" -> !isGradio() && notBlank(modelField);
            case "voice" -> !isGradio() && notBlank(voiceField);
            case "format" -> !isGradio() && notBlank(formatField);
            case "control" -> (isGradio() && hasArg("control")) || containsExtraPlaceholder("{control}");
            case "ref" -> (isGradio() && (hasArg("reference") || hasArg("refText")))
                    || containsAnyExtraPlaceholder("{refB64}", "{refDataUri}", "{refPath}", "{refText}");
            case "cloneName" -> supportsClone();
            default -> false;
        };
    }

    private boolean hasArg(String key) {
        return args != null && args.containsKey(key);
    }

    private boolean containsExtraPlaceholder(String placeholder) {
        if (extra == null) return false;
        return extra.values().stream().anyMatch(value -> value != null && value.contains(placeholder));
    }

    private boolean containsAnyExtraPlaceholder(String... placeholders) {
        for (String placeholder : placeholders) if (containsExtraPlaceholder(placeholder)) return true;
        return false;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
