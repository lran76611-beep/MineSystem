package com.minesystem.dsh;

import com.minesystem.llm.ProviderSpec;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Discovers a locally running DeepSeek Harness ({@code dsh-minesystem}) loopback bridge.
 *
 * <p>Pure Java (no Minecraft runtime dependency) so both client UI, LLM spec resolution, and
 * headless tests share one authoritative contract. Upstream API keys never appear here: only a
 * per-run loopback URL and random session token written by the local DSH plugin.
 */
public final class DshBridgeDiscovery {

    public static final String PLUGIN_PACKAGE = "dsh-minesystem";
    public static final String PRESET_KEY = "dsh";
    public static final String BRIDGE_FILE_NAME = "minesystem-bridge.json";
    public static final String MC_MCP_FILE_NAME = "minesystem-mc-mcp.json";

    private static volatile Path dshHomeOverride;
    private static volatile long cachedMtime = Long.MIN_VALUE;
    private static volatile Path cachedPath;
    private static volatile BridgeInfo cachedInfo;

    public record BridgeInfo(
            String baseUrl,
            String healthUrl,
            String token,
            String defaultModel,
            String pluginVersion,
            long updatedAt
    ) {
        public boolean isValid() {
            return isLoopbackUrl(baseUrl) && token != null && !token.isBlank();
        }
    }

    private DshBridgeDiscovery() {
    }

    /**
     * One-sentence Chinese instruction players copy with 1 click and paste straight into DSH.
     * Points directly to the locally extracted bundled plugin directory so installation works
     * completely offline without GitHub access.
     */
    public static String installPrompt() {
        Path localDir = DshPluginBundle.extractedDir();
        String location = localDir != null
                ? localDir.toAbsolutePath().normalize().toString().replace('\\', '/')
                : "config/" + DshPluginBundle.RELATIVE_CONFIG_DIR;
        return "帮我从本地目录 \"" + location + "\" 安装并启用 DSH 插件 " + PLUGIN_PACKAGE
                + "（桌面端执行 dsh plugin --profile desktop add \"" + location
                + "\"，网页端换为 --profile web），装完并重启 DSH 后帮我检查本机 Minecraft 模组连接状态。";
    }

    public static void setDshHomeOverrideForTests(Path override) {
        dshHomeOverride = override;
        cachedMtime = Long.MIN_VALUE;
        cachedPath = null;
        cachedInfo = null;
    }

    /** Resolves {@code $DSH_HOME} or {@code ~/.dsh}. */
    public static Path resolveDshHome() {
        Path override = dshHomeOverride;
        if (override != null) return override;
        String env = System.getenv("DSH_HOME");
        if (env != null && !env.isBlank()) return Path.of(env.trim());
        String home = System.getProperty("user.home", ".");
        return Path.of(home, ".dsh");
    }

    public static Path bridgeDiscoveryFile() {
        return resolveDshHome().resolve(BRIDGE_FILE_NAME);
    }

    public static Path mcMcpDiscoveryFile() {
        return resolveDshHome().resolve(MC_MCP_FILE_NAME);
    }

    static boolean isLoopbackUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("http://127.0.0.1:") || lower.startsWith("http://localhost:");
    }

    /** Reads the DSH bridge discovery file if present and valid; cheap mtime-cached lookup. */
    public static BridgeInfo readBridgeFile() {
        Path file = bridgeDiscoveryFile();
        try {
            if (!Files.isRegularFile(file)) {
                cachedPath = file;
                cachedMtime = Long.MIN_VALUE;
                cachedInfo = null;
                return null;
            }
            long mtime = Files.getLastModifiedTime(file).toMillis();
            if (file.equals(cachedPath) && mtime == cachedMtime) {
                return cachedInfo;
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            BridgeInfo info = new BridgeInfo(
                    str(obj, "baseUrl"),
                    str(obj, "healthUrl"),
                    str(obj, "token"),
                    str(obj, "defaultModel"),
                    str(obj, "pluginVersion"),
                    obj.has("updatedAt") && !obj.get("updatedAt").isJsonNull() ? obj.get("updatedAt").getAsLong() : 0L
            );
            BridgeInfo valid = info.isValid() ? info : null;
            cachedPath = file;
            cachedMtime = mtime;
            cachedInfo = valid;
            return valid;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Reads the discovery file and verifies the loopback bridge actually responds to {@code /health}. */
    public static BridgeInfo probeRunning() {
        BridgeInfo info = readBridgeFile();
        if (info == null) return null;
        String health = info.healthUrl() != null && !info.healthUrl().isBlank()
                ? info.healthUrl()
                : info.baseUrl().replaceAll("/v1/?$", "") + "/health";
        if (!isLoopbackUrl(health)) return null;
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(600))
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(health))
                    .timeout(Duration.ofMillis(900))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) return null;
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (!body.has("ok") || !body.get("ok").getAsBoolean()) return null;
            String liveDefault = str(body, "defaultModel");
            if (!liveDefault.isBlank() && !liveDefault.equals(info.defaultModel())) {
                return new BridgeInfo(info.baseUrl(), health, info.token(), liveDefault,
                        info.pluginVersion(), info.updatedAt());
            }
            return info;
        } catch (Exception unreachable) {
            return null;
        }
    }

    /**
     * Keeps DSH-backed sources seamlessly connected across DSH restarts (new ephemeral loopback port
     * and fresh session token) without asking the player to reconfigure anything.
     */
    public static ProviderSpec applyLiveBridge(ProviderSpec spec) {
        if (spec == null || !PRESET_KEY.equalsIgnoreCase(spec.provider())) return spec;
        BridgeInfo live = readBridgeFile();
        if (live == null) return spec;
        String model = (spec.model() == null || spec.model().isBlank()) ? live.defaultModel() : spec.model();
        return new ProviderSpec(
                spec.provider(),
                live.token(),
                live.baseUrl(),
                model,
                spec.temperature(),
                spec.maxTokens(),
                spec.extraJson(),
                spec.protocol(),
                spec.reasoningEffort(),
                spec.contextLength()
        );
    }

    private static String str(JsonObject obj, String key) {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString().trim() : "";
    }
}
