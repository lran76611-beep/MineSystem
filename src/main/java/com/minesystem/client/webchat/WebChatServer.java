package com.minesystem.client.webchat;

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
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Screen-scoped loopback HTTP transport for the web chat. */
public final class WebChatServer implements AutoCloseable {
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final int MAX_ACTIONS = 32;
    private static final Set<String> ACTION_TYPES = Set.of("send", "stop", "older", "model", "reasoning", "click", "fallback", "draft", "references");
    private static final Map<String, String> ASSETS = Map.of(
            "index.html", "text/html; charset=utf-8",
            "chat.css", "text/css; charset=utf-8",
            "chat.js", "application/javascript; charset=utf-8");
    private static final String RESOURCE_ROOT = "/assets/minesystem/webchat/";

    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    private final String token;
    private final String basePath;
    private final String origin;
    private final Object actionLock = new Object();
    private final ArrayDeque<JsonObject> actions = new ArrayDeque<>();
    private record Published(String json, long revision) { }
    private volatile Published state = new Published("{}", -1);
    private volatile boolean closed;
    private volatile long lastStateReadNanos;

    public long lastStateReadNanos() { return lastStateReadNanos; }

    /** Binds to an ephemeral port on IPv4 loopback and starts serving immediately. */
    public WebChatServer() throws IOException {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        token = HexFormat.of().formatHex(secret);
        basePath = "/" + token + "/";

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        server = HttpServer.create(new InetSocketAddress(loopback, 0), 16);
        int port = server.getAddress().getPort();
        origin = "http://127.0.0.1:" + port;
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "aisys-webchat-http");
            thread.setDaemon(true);
            return thread;
        };
        executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(32), threads, new ThreadPoolExecutor.CallerRunsPolicy());
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    /** Secret screen-local entry URL. Do not log or persist this value. */
    public String uri() {
        return origin + basePath + "index.html";
    }

    /** Publishes one immutable body/revision pair, so conditional readers cannot see a torn update. */
    public void publish(String json) { publish(json, -1); }

    public void publish(String json, long revision) {
        if (json == null) throw new IllegalArgumentException("json must not be null");
        synchronized (actionLock) { if (!closed) state = new Published(json, revision); }
    }

    /** Returns and removes browser commands in arrival order. */
    public List<JsonObject> drainActions() {
        synchronized (actionLock) {
            List<JsonObject> drained = new ArrayList<>(actions.size());
            while (!actions.isEmpty()) drained.add(actions.removeFirst());
            return drained;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            InetAddress remote = exchange.getRemoteAddress().getAddress();
            if (remote == null || !remote.isLoopbackAddress() || !validHost(exchange.getRequestHeaders())) {
                respond(exchange, 403, "{\"ok\":false}");
                return;
            }
            String path = exchange.getRequestURI().getRawPath();
            if (path == null || !path.startsWith(basePath)) {
                respond(exchange, 404, "{\"ok\":false}");
                return;
            }
            String resource = path.substring(basePath.length());
            if (resource.equals("state")) {
                if (!exchange.getRequestMethod().equals("GET")) {
                    respond(exchange, 405, "{\"ok\":false}");
                } else if (!validReadOrigin(exchange.getRequestHeaders())) {
                    respond(exchange, 403, "{\"ok\":false}");
                } else {
                    String query = exchange.getRequestURI().getRawQuery();
                    Long since = null;
                    if (query != null) {
                        if (!query.matches("since=[0-9]{1,19}")) {
                            respond(exchange, 400, "{\"ok\":false}");
                            return;
                        }
                        try { since = Long.parseLong(query.substring(6)); }
                        catch (NumberFormatException invalid) {
                            respond(exchange, 400, "{\"ok\":false}");
                            return;
                        }
                    }
                    Published current = state;
                    lastStateReadNanos = System.nanoTime();
                    if (since != null && since == current.revision()) {
                        addSecurityHeaders(exchange.getResponseHeaders());
                        exchange.sendResponseHeaders(204, -1);
                    } else respond(exchange, 200, current.json(), "application/json; charset=utf-8");
                }
                return;
            }
            if (resource.equals("action")) {
                handleAction(exchange);
                return;
            }
            String contentType = ASSETS.get(resource);
            if (contentType == null) {
                respond(exchange, 404, "{\"ok\":false}");
            } else if (!exchange.getRequestMethod().equals("GET")) {
                respond(exchange, 405, "{\"ok\":false}");
            } else if (!validReadOrigin(exchange.getRequestHeaders())) {
                respond(exchange, 403, "{\"ok\":false}");
            } else {
                serveAsset(exchange, resource, contentType);
            }
        } catch (IOException ignored) {
            // A client may disconnect mid-request; the server owns no durable request data.
            exchange.close();
        } catch (RuntimeException ignored) {
            respond(exchange, 400, "{\"ok\":false}");
        } finally {
            exchange.close();
        }
    }

    private void handleAction(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("POST")) {
            respond(exchange, 405, "{\"ok\":false}");
            return;
        }
        Headers headers = exchange.getRequestHeaders();
        if (!origin.equals(headers.getFirst("Origin"))) {
            respond(exchange, 403, "{\"ok\":false}");
            return;
        }
        String contentType = headers.getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
            respond(exchange, 415, "{\"ok\":false}");
            return;
        }
        byte[] bytes = readBounded(exchange.getRequestBody());
        if (bytes == null) {
            respond(exchange, 413, "{\"ok\":false}");
            return;
        }
        final JsonObject action;
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw new IllegalArgumentException();
            action = parsed.getAsJsonObject();
            for (String key : action.keySet()) {
                if (!key.equals("type") && !key.equals("value") && !key.equals("target")) throw new IllegalArgumentException();
            }
            JsonElement type = action.get("type");
            if (type == null || !type.isJsonPrimitive() || !type.getAsJsonPrimitive().isString()
                    || !ACTION_TYPES.contains(type.getAsString())) throw new IllegalArgumentException();
            validateOptionalString(action, "value", 16384);
            validateOptionalString(action, "target", 128);
            String kind = type.getAsString();
            if (Set.of("send", "model", "reasoning", "draft").contains(kind) && !action.has("value"))
                throw new IllegalArgumentException();
            if (kind.equals("click") && (!action.has("target") || action.get("target").getAsString().isBlank()))
                throw new IllegalArgumentException();
        } catch (RuntimeException malformed) {
            respond(exchange, 400, "{\"ok\":false}");
            return;
        }
        int status;
        synchronized (actionLock) {
            if (closed) status = 410;
            else if (actions.size() >= MAX_ACTIONS) status = 429;
            else { actions.addLast(action.deepCopy()); status = 202; }
        }
        // Network writes must never hold the lock the render thread drains.
        respond(exchange, status, status == 202 ? "{\"ok\":true}" : "{\"ok\":false}");
    }

    private static void validateOptionalString(JsonObject object, String key, int maxLength) {
        if (!object.has(key)) return;
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > maxLength) throw new IllegalArgumentException();
    }

    private boolean validHost(Headers headers) {
        return origin.substring("http://".length()).equals(headers.getFirst("Host"));
    }

    private boolean validReadOrigin(Headers headers) {
        String requestOrigin = headers.getFirst("Origin");
        if (requestOrigin != null && !origin.equals(requestOrigin)) return false;
        String fetchSite = headers.getFirst("Sec-Fetch-Site");
        return fetchSite == null || !fetchSite.equalsIgnoreCase("cross-site");
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            while (true) {
                int count = input.read(buffer, 0, Math.min(buffer.length, MAX_BODY_BYTES + 1 - total));
                if (count < 0) return output.toByteArray();
                total += count;
                if (total > MAX_BODY_BYTES) return null;
                output.write(buffer, 0, count);
            }
        }
    }

    private void serveAsset(HttpExchange exchange, String name, String contentType) throws IOException {
        byte[] bytes;
        try (InputStream input = WebChatServer.class.getResourceAsStream(RESOURCE_ROOT + name)) {
            if (input == null) {
                respond(exchange, 404, "{\"ok\":false}");
                return;
            }
            bytes = input.readAllBytes();
        }
        Headers headers = exchange.getResponseHeaders();
        addSecurityHeaders(headers);
        headers.set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        respond(exchange, status, body, "application/json; charset=utf-8");
    }

    private static void respond(HttpExchange exchange, int status, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        addSecurityHeaders(headers);
        headers.set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static void addSecurityHeaders(Headers headers) {
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
    }

    @Override
    public void close() {
        synchronized (actionLock) {
            if (closed) return;
            closed = true;
            actions.clear();
            state = new Published("{}", -1);
        }
        server.stop(0);
        executor.shutdownNow();
    }
}
