package com.minesystem.dsh;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Lightweight loopback-only MCP Streamable HTTP server (JSON-RPC 2.0) embedded in the client mod.
 *
 * <p>Binds strictly to {@code 127.0.0.1} on an ephemeral port, requires a per-session random Bearer
 * token on {@code /mcp}, and publishes a small discovery file at {@code $DSH_HOME/minesystem-mc-mcp.json}
 * so {@code dsh-minesystem} (and any local MCP client) can auto-discover and connect cleanly.
 */
public final class LocalMcpServer implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "2025-03-26";
    private static final int MAX_BODY_BYTES = 512 * 1024;
    private static final Gson GSON = new Gson();

    public record ToolDescriptor(String name, String description, JsonObject inputSchema) { }

    public record ToolResult(String text, boolean isError) {
        public static ToolResult ok(String text) {
            return new ToolResult(text == null ? "" : text, false);
        }

        public static ToolResult error(String text) {
            return new ToolResult(text == null ? "error" : text, true);
        }
    }

    public record HealthStatus(String modVersion, String world, boolean activated) { }

    @FunctionalInterface
    public interface ToolHandler {
        ToolResult call(String name, JsonObject arguments);
    }

    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    private final String token;
    private final String sessionId;
    private final int port;
    private final String mcpUrl;
    private final String healthUrl;
    private final Path discoveryFile;
    private final List<ToolDescriptor> tools;
    private final ToolHandler handler;
    private final Supplier<HealthStatus> statusSupplier;
    private volatile boolean closed;

    public LocalMcpServer(Path discoveryFile, List<ToolDescriptor> tools,
                          ToolHandler handler, Supplier<HealthStatus> statusSupplier) throws IOException {
        this.discoveryFile = discoveryFile;
        this.tools = tools == null ? List.of() : List.copyOf(tools);
        this.handler = handler;
        this.statusSupplier = statusSupplier == null
                ? () -> new HealthStatus("", "", false) : statusSupplier;

        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        this.token = HexFormat.of().formatHex(secret);
        this.sessionId = "mc-" + UUID.randomUUID();

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        this.server = HttpServer.create(new InetSocketAddress(loopback, 0), 16);
        this.port = server.getAddress().getPort();
        this.mcpUrl = "http://127.0.0.1:" + port + "/mcp";
        this.healthUrl = "http://127.0.0.1:" + port + "/health";

        ThreadFactory threads = runnable -> {
            Thread t = new Thread(runnable, "Aisys-LocalMcp");
            t.setDaemon(true);
            return t;
        };
        this.executor = new ThreadPoolExecutor(2, 4, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32), threads, new ThreadPoolExecutor.CallerRunsPolicy());
        this.server.setExecutor(executor);
        this.server.createContext("/", this::handle);
        this.server.start();
        writeDiscoveryFile();
    }

    public int port() { return port; }
    public String mcpUrl() { return mcpUrl; }
    public String healthUrl() { return healthUrl; }
    public String token() { return token; }
    public Path discoveryFile() { return discoveryFile; }

    /** Refreshes the discovery file when world/activation metadata changes. */
    public void refreshDiscovery() {
        if (!closed) writeDiscoveryFile();
    }

    private void writeDiscoveryFile() {
        if (discoveryFile == null) return;
        try {
            Path parent = discoveryFile.getParent();
            if (parent != null) Files.createDirectories(parent);
            HealthStatus status = safeStatus();
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            root.addProperty("host", "127.0.0.1");
            root.addProperty("port", port);
            root.addProperty("mcpUrl", mcpUrl);
            root.addProperty("healthUrl", healthUrl);
            root.addProperty("token", token);
            root.addProperty("modVersion", status.modVersion());
            root.addProperty("world", status.world());
            root.addProperty("activated", status.activated());
            root.addProperty("pid", ProcessHandle.current().pid());
            root.addProperty("updatedAt", System.currentTimeMillis());

            Path tmp = Files.createTempFile(parent, ".aisys-mcp-", ".tmp");
            try {
                Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, discoveryFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception fallback) {
                    Files.move(tmp, discoveryFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Exception ignored) {
            // Best-effort discovery write must never disrupt gameplay.
        }
    }

    private HealthStatus safeStatus() {
        try {
            HealthStatus s = statusSupplier.get();
            return s == null ? new HealthStatus("", "", false) : s;
        } catch (Throwable t) {
            return new HealthStatus("", "", false);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            InetAddress remote = exchange.getRemoteAddress().getAddress();
            if (remote == null || !remote.isLoopbackAddress() || !validLocalHost(exchange.getRequestHeaders())) {
                respondJson(exchange, 403, errorBody(-32000, "Loopback access only"));
                return;
            }
            String path = exchange.getRequestURI().getRawPath();
            String method = exchange.getRequestMethod();

            if ("GET".equals(method) && "/health".equals(path)) {
                HealthStatus status = safeStatus();
                JsonObject res = new JsonObject();
                res.addProperty("ok", true);
                res.addProperty("protocolVersion", PROTOCOL_VERSION);
                res.addProperty("modVersion", status.modVersion());
                res.addProperty("world", status.world());
                res.addProperty("activated", status.activated());
                JsonArray names = new JsonArray();
                for (ToolDescriptor t : tools) names.add(t.name());
                res.add("tools", names);
                respondJson(exchange, 200, res);
                return;
            }

            if (!"/mcp".equals(path)) {
                respondJson(exchange, 404, errorBody(-32004, "Not found"));
                return;
            }
            if (!authorized(exchange.getRequestHeaders())) {
                respondJson(exchange, 401, errorBody(-32001, "Unauthorized"));
                return;
            }
            if (!"POST".equals(method)) {
                respondJson(exchange, 405, errorBody(-32600, "Method not allowed"));
                return;
            }

            String rawBody = readBody(exchange.getRequestBody());
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(rawBody);
            } catch (Exception invalid) {
                respondJson(exchange, 400, rpcError(null, -32700, "Parse error"));
                return;
            }
            if (!parsed.isJsonObject()) {
                respondJson(exchange, 400, rpcError(null, -32600, "Invalid JSON-RPC request"));
                return;
            }
            JsonObject req = parsed.getAsJsonObject();
            JsonElement id = req.has("id") ? req.get("id") : null;
            String rpcMethod = req.has("method") && !req.get("method").isJsonNull()
                    ? req.get("method").getAsString() : "";
            JsonObject params = req.has("params") && req.get("params").isJsonObject()
                    ? req.getAsJsonObject("params") : new JsonObject();

            if ("notifications/initialized".equals(rpcMethod) || (id == null && rpcMethod.startsWith("notifications/"))) {
                exchange.getResponseHeaders().set("Mcp-Session-Id", sessionId);
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }

            JsonObject response = dispatchRpc(id, rpcMethod, params);
            exchange.getResponseHeaders().set("Mcp-Session-Id", sessionId);
            respondJson(exchange, 200, response);
        } catch (BodyTooLargeException large) {
            respondJson(exchange, 413, errorBody(-32600, "Request body too large"));
        } catch (Throwable err) {
            respondJson(exchange, 500, rpcError(null, -32603, "Internal error: " + err.getMessage()));
        } finally {
            exchange.close();
        }
    }

    private JsonObject dispatchRpc(JsonElement id, String method, JsonObject params) {
        return switch (method) {
            case "initialize" -> {
                JsonObject result = new JsonObject();
                result.addProperty("protocolVersion", PROTOCOL_VERSION);
                JsonObject caps = new JsonObject();
                caps.add("tools", new JsonObject());
                result.add("capabilities", caps);
                JsonObject serverInfo = new JsonObject();
                serverInfo.addProperty("name", "minesystem-mc");
                serverInfo.addProperty("version", safeStatus().modVersion());
                result.add("serverInfo", serverInfo);
                yield rpcResult(id, result);
            }
            case "ping" -> rpcResult(id, new JsonObject());
            case "tools/list" -> {
                JsonObject result = new JsonObject();
                JsonArray arr = new JsonArray();
                for (ToolDescriptor tool : tools) {
                    JsonObject item = new JsonObject();
                    item.addProperty("name", tool.name());
                    item.addProperty("description", tool.description());
                    item.add("inputSchema", tool.inputSchema() == null ? emptyObjectSchema() : tool.inputSchema());
                    arr.add(item);
                }
                result.add("tools", arr);
                yield rpcResult(id, result);
            }
            case "tools/call" -> {
                String name = params.has("name") && !params.get("name").isJsonNull()
                        ? params.get("name").getAsString().trim() : "";
                JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject()
                        ? params.getAsJsonObject("arguments") : new JsonObject();
                if (name.isEmpty()) {
                    yield rpcError(id, -32602, "Missing tool name");
                }
                ToolResult callResult;
                try {
                    callResult = handler == null
                            ? ToolResult.error("No tool handler configured")
                            : handler.call(name, args);
                    if (callResult == null) callResult = ToolResult.ok("");
                } catch (Throwable failure) {
                    callResult = ToolResult.error("Tool execution failed: " + failure.getMessage());
                }
                JsonObject result = new JsonObject();
                JsonArray content = new JsonArray();
                JsonObject textBlock = new JsonObject();
                textBlock.addProperty("type", "text");
                textBlock.addProperty("text", callResult.text());
                content.add(textBlock);
                result.add("content", content);
                result.addProperty("isError", callResult.isError());
                yield rpcResult(id, result);
            }
            default -> rpcError(id, -32601, "Method not found: " + method);
        };
    }

    private static JsonObject emptyObjectSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return schema;
    }

    private static JsonObject rpcResult(JsonElement id, JsonObject result) {
        JsonObject obj = new JsonObject();
        obj.addProperty("jsonrpc", "2.0");
        if (id != null) obj.add("id", id);
        obj.add("result", result);
        return obj;
    }

    private static JsonObject rpcError(JsonElement id, int code, String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("jsonrpc", "2.0");
        if (id != null) obj.add("id", id);
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message == null ? "" : message);
        obj.add("error", err);
        return obj;
    }

    private static JsonObject errorBody(int code, String message) {
        return rpcError(null, code, message);
    }

    private boolean authorized(Headers headers) {
        String auth = headers.getFirst("Authorization");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] given = auth.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        byte[] want = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, want);
    }

    private static boolean validLocalHost(Headers headers) {
        String host = headers.getFirst("Host");
        if (host == null || host.isBlank()) return true;
        String clean = host.trim().toLowerCase(Locale.ROOT);
        return clean.matches("127\\.0\\.0\\.1(:[0-9]+)?")
                || clean.matches("localhost(:[0-9]+)?")
                || clean.matches("\\[::1\\](:[0-9]+)?");
    }

    private static final class BodyTooLargeException extends IOException { }

    private static String readBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > MAX_BODY_BYTES) throw new BodyTooLargeException();
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void respondJson(HttpExchange exchange, int status, JsonObject payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        closed = true;
        try {
            if (discoveryFile != null) Files.deleteIfExists(discoveryFile);
        } catch (Exception ignored) {
        }
        try {
            server.stop(0);
        } catch (Exception ignored) {
        }
        executor.shutdownNow();
    }
}
