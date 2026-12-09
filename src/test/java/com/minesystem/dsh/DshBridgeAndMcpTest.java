package com.minesystem.dsh;

import com.minesystem.llm.LlmSource;
import com.minesystem.llm.ModelCatalog;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.llm.SourcePresets;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies DSH loopback discovery, live spec refresh, ModelCatalog interop, and LocalMcpServer JSON-RPC 2.0. */
class DshBridgeAndMcpTest {

    @AfterEach
    void cleanup() {
        DshBridgeDiscovery.setDshHomeOverrideForTests(null);
        DshPluginBundle.setExtractedDirOverrideForTests(null);
    }

    @Test
    void discoveryReadsLoopbackBridgeProbesHealthAndRefreshesLlmSourceSpec(@TempDir Path dshHome) throws Exception {
        DshBridgeDiscovery.setDshHomeOverrideForTests(dshHome);
        assertNull(DshBridgeDiscovery.readBridgeFile());
        assertNull(DshBridgeDiscovery.probeRunning());
        assertFalse(DshBridgeDiscovery.installPrompt().contains("YOUR_GITHUB_USER"));
        assertTrue(DshBridgeDiscovery.installPrompt().contains(DshBridgeDiscovery.PLUGIN_PACKAGE));

        // Non-loopback URL must be rejected for security.
        Files.writeString(DshBridgeDiscovery.bridgeDiscoveryFile(),
                "{\"baseUrl\":\"http://192.168.1.9:3080/v1\",\"token\":\"bad\"}", StandardCharsets.UTF_8);
        assertNull(DshBridgeDiscovery.readBridgeFile(), "non-loopback DSH URLs must be rejected");

        // Spin up a real loopback mock DSH bridge server.
        String token = "dsh-session-secret-01";
        HttpServer mockDsh = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8);
        mockDsh.createContext("/health", ex -> {
            byte[] b = "{\"ok\":true,\"defaultModel\":\"deepseek-official/deepseek-chat\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        mockDsh.createContext("/v1/models", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!("Bearer " + token).equals(auth)) {
                ex.sendResponseHeaders(401, -1);
                ex.close();
                return;
            }
            byte[] b = ("{\"object\":\"list\",\"data\":["
                    + "{\"id\":\"deepseek-official/deepseek-chat\",\"context_length\":128000},"
                    + "{\"id\":\"local/qwen3\"}"
                    + "]}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        mockDsh.start();

        try {
            int port = mockDsh.getAddress().getPort();
            String baseUrl = "http://127.0.0.1:" + port + "/v1";
            String healthUrl = "http://127.0.0.1:" + port + "/health";
            Files.writeString(DshBridgeDiscovery.bridgeDiscoveryFile(),
                    "{\"version\":1,\"baseUrl\":\"" + baseUrl + "\",\"healthUrl\":\"" + healthUrl
                            + "\",\"token\":\"" + token + "\",\"defaultModel\":\"deepseek-official/deepseek-chat\"}",
                    StandardCharsets.UTF_8);

            DshBridgeDiscovery.BridgeInfo probed = DshBridgeDiscovery.probeRunning();
            assertNotNull(probed);
            assertEquals(baseUrl, probed.baseUrl());
            assertEquals("deepseek-official/deepseek-chat", probed.defaultModel());

            // Keyless saved DSH source dynamically adopts live baseUrl + token on toSpec()!
            LlmSource source = new LlmSource("s-dsh", SourcePresets.DSH.displayName(),
                    SourcePresets.DSH.key(), SourcePresets.DSH.protocol(), "");
            source.currentModel = "deepseek-official/deepseek-chat";
            ProviderSpec spec = source.toSpec();
            assertEquals(baseUrl, spec.baseUrl());
            assertEquals(token, spec.apiKey());
            assertEquals("deepseek-official/deepseek-chat", spec.model());

            // PackPlanningController & KeyGuide must recognize keyless DSH sources with blank saved baseUrl!
            assertTrue(com.minesystem.goals.PackPlanningController.isModelAvailable(source),
                    "planning/route analysis must treat active live DSH bridge as an available model");
            source.enabled = false;
            assertFalse(com.minesystem.goals.PackPlanningController.isModelAvailable(source));
            source.enabled = true;
            assertTrue(com.minesystem.client.AisysKeyGuideScreen.hasConfiguredSource(List.of(source)),
                    "key guide must not block Settings when a keyless DSH source is configured");

            // When DSH bridge file disappears, planning accurately reports the model unavailable.
            Files.deleteIfExists(DshBridgeDiscovery.bridgeDiscoveryFile());
            assertFalse(com.minesystem.goals.PackPlanningController.isModelAvailable(source));
            Files.writeString(DshBridgeDiscovery.bridgeDiscoveryFile(),
                    "{\"version\":1,\"baseUrl\":\"" + baseUrl + "\",\"healthUrl\":\"" + healthUrl
                            + "\",\"token\":\"" + token + "\",\"defaultModel\":\"deepseek-official/deepseek-chat\"}",
                    StandardCharsets.UTF_8);

            // ModelCatalog fetches cleanly against the DSH bridge using Bearer auth.
            ModelCatalog.FetchResult catalog = ModelCatalog.fetch(spec);
            assertTrue(catalog.isOk(), catalog.message());
            assertEquals(2, catalog.models().size());
            assertEquals("deepseek-official/deepseek-chat", catalog.models().get(0).id);
            assertEquals(128000, catalog.models().get(0).contextLength);

            // Non-DSH specs are completely untouched.
            ProviderSpec ds = ProviderSpec.defaults("deepseek");
            assertSame(ds, DshBridgeDiscovery.applyLiveBridge(ds));
        } finally {
            mockDsh.stop(0);
        }
    }

    @Test
    void localMcpServerServesJsonRpc20EnforcesBearerAuthAndCleansUpDiscovery(@TempDir Path dshHome) throws Exception {
        Path discovery = dshHome.resolve(DshBridgeDiscovery.MC_MCP_FILE_NAME);
        AtomicReference<String> lastCalled = new AtomicReference<>("");
        List<LocalMcpServer.ToolDescriptor> tools = ClientMcpHost.toolDescriptors();
        assertEquals(9, tools.size());
        assertTrue(tools.stream().anyMatch(t -> "mc_speak".equals(t.name())));
        assertTrue(tools.stream().anyMatch(t -> "mc_send_chat".equals(t.name())));
        assertTrue(tools.stream().anyMatch(t -> "mc_publish_card".equals(t.name())));

        HttpClient http = HttpClient.newHttpClient();
        try (LocalMcpServer mcp = new LocalMcpServer(
                discovery,
                tools,
                (name, args) -> {
                    lastCalled.set(name + ":" + (args.has("text") ? args.get("text").getAsString() : ""));
                    return LocalMcpServer.ToolResult.ok("delivered:" + name);
                },
                () -> new LocalMcpServer.HealthStatus("0.15.231", "sp_test", true))) {

            assertTrue(Files.isRegularFile(discovery));
            JsonObject meta = JsonParser.parseString(Files.readString(discovery, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals(mcp.mcpUrl(), meta.get("mcpUrl").getAsString());
            assertEquals(mcp.token(), meta.get("token").getAsString());
            assertEquals("0.15.231", meta.get("modVersion").getAsString());

            // /health works without token
            HttpResponse<String> health = http.send(HttpRequest.newBuilder(URI.create(mcp.healthUrl())).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, health.statusCode());
            assertTrue(JsonParser.parseString(health.body()).getAsJsonObject().get("ok").getAsBoolean());

            // /mcp rejects unauthenticated call
            HttpResponse<String> unauth = http.send(HttpRequest.newBuilder(URI.create(mcp.mcpUrl()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(401, unauth.statusCode());

            // initialize returns protocolVersion + Mcp-Session-Id
            HttpResponse<String> init = http.send(HttpRequest.newBuilder(URI.create(mcp.mcpUrl()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + mcp.token())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, init.statusCode());
            assertTrue(init.headers().firstValue("Mcp-Session-Id").isPresent());
            JsonObject initJson = JsonParser.parseString(init.body()).getAsJsonObject();
            assertEquals(LocalMcpServer.PROTOCOL_VERSION,
                    initJson.getAsJsonObject("result").get("protocolVersion").getAsString());

            // tools/list returns all 9 tools
            HttpResponse<String> listRes = http.send(HttpRequest.newBuilder(URI.create(mcp.mcpUrl()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + mcp.token())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}"))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, listRes.statusCode());
            assertEquals(9, JsonParser.parseString(listRes.body()).getAsJsonObject()
                    .getAsJsonObject("result").getAsJsonArray("tools").size());

            // tools/call dispatches mc_speak
            HttpResponse<String> callRes = http.send(HttpRequest.newBuilder(URI.create(mcp.mcpUrl()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + mcp.token())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"mc_speak\",\"arguments\":{\"text\":\"测试游戏内播报\"}}}"))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, callRes.statusCode());
            assertEquals("mc_speak:测试游戏内播报", lastCalled.get());
            JsonObject callJson = JsonParser.parseString(callRes.body()).getAsJsonObject().getAsJsonObject("result");
            assertFalse(callJson.get("isError").getAsBoolean());
            assertEquals("delivered:mc_speak",
                    callJson.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
        }

        // Discovery file is cleaned up on close.
        assertFalse(Files.exists(discovery));
    }

    @Test
    void dshPresetIsRegisteredAndRecognizedAsKeylessInFirstLink() {
        assertTrue(SourcePresets.ALL.contains(SourcePresets.DSH));
        assertFalse(SourcePresets.seed().contains(SourcePresets.DSH),
                "existing seed list stays unchanged for default installs");
        assertEquals(SourcePresets.DSH, SourcePresets.byKey("dsh"));
    }

    @Test
    void bundledDshPluginExtractsCleanlyAndInstallPromptUsesLocalDirectory(@TempDir Path configDir) throws Exception {
        Path extracted = DshPluginBundle.extractTo(configDir);
        assertNotNull(extracted);
        assertEquals(configDir.toAbsolutePath().normalize().resolve(DshPluginBundle.RELATIVE_CONFIG_DIR), extracted);
        for (String rel : DshPluginBundle.BUNDLED_FILES) {
            assertTrue(Files.isRegularFile(extracted.resolve(rel)), "missing extracted plugin file: " + rel);
        }
        String pkg = Files.readString(extracted.resolve("package.json"), StandardCharsets.UTF_8);
        assertTrue(pkg.contains("\"name\": \"dsh-minesystem\""));
        assertFalse(pkg.contains("aisyscompanion"));
        String discoveryJs = Files.readString(extracted.resolve("lib/discovery.js"), StandardCharsets.UTF_8);
        assertTrue(discoveryJs.contains("minesystem-bridge.json"));
        assertTrue(discoveryJs.contains("minesystem-mc-mcp.json"));
        assertFalse(discoveryJs.contains("YOUR_GITHUB_USER"));

        // Install prompt points directly to the extracted local directory with zero placeholders
        String prompt = DshBridgeDiscovery.installPrompt();
        String normalizedPath = extracted.toAbsolutePath().normalize().toString().replace('\\', '/');
        assertTrue(prompt.contains(normalizedPath), "prompt must include extracted local path: " + prompt);
        assertTrue(prompt.contains("dsh-minesystem"));
        assertFalse(prompt.contains("YOUR_GITHUB_USER"));
        assertFalse(prompt.contains("aisyscompanion"));

        // Re-extracts cleanly if a file is deleted
        Files.delete(extracted.resolve("SKILL.md"));
        assertFalse(Files.exists(extracted.resolve("SKILL.md")));
        assertNotNull(DshPluginBundle.extractTo(configDir));
        assertTrue(Files.isRegularFile(extracted.resolve("SKILL.md")));
    }
}
