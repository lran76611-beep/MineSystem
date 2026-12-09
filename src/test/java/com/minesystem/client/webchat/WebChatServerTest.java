package com.minesystem.client.webchat;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class WebChatServerTest {
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Test void servesSecretScopedStateAndFixedAssetsWithSecurityHeaders() throws Exception {
        try (WebChatServer server = new WebChatServer()) {
            URI page = URI.create(server.uri());
            assertEquals("127.0.0.1", page.getHost());
            assertTrue(page.getPort() > 0);
            assertTrue(page.getPath().matches("/[0-9a-f]{64}/index\\.html"));

            server.publish("{\"messages\":[{\"text\":\"ephemeral\"}]}");
            HttpResponse<String> state = get(URI.create(base(page) + "state"));
            assertEquals(200, state.statusCode());
            assertEquals("{\"messages\":[{\"text\":\"ephemeral\"}]}", state.body());
            assertTrue(server.lastStateReadNanos() > 0);
            HttpResponse<String> asset = get(page);
            assertEquals(200, asset.statusCode());
            assertTrue(asset.body().contains("MineSystem Chat"));
            assertEquals("no-store", asset.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("nosniff", asset.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertTrue(asset.headers().firstValue("Content-Security-Policy").orElseThrow().contains("default-src 'none'"));
            assertTrue(asset.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

            assertEquals(404, get(URI.create(base(page) + "%2e%2e/index.html")).statusCode());
            assertEquals(404, get(URI.create(base(page) + "other/index.html")).statusCode());
        }
    }

    @Test void validatesOriginHostMethodsAndActionJson() throws Exception {
        try (WebChatServer server = new WebChatServer()) {
            URI page = URI.create(server.uri());
            String action = base(page) + "action";
            assertEquals(403, post(action, "{\"type\":\"send\"}", null, "application/json").statusCode());
            assertEquals(403, post(action, "{\"type\":\"send\"}", "null", "application/json").statusCode());
            assertEquals(415, post(action, "{\"type\":\"send\"}", origin(page), "text/plain").statusCode());
            assertEquals(405, send(HttpRequest.newBuilder(URI.create(action)).GET().build()).statusCode());
            assertEquals(400, post(action, "not-json", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "[]", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"unrecognized\"}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"send\",\"extra\":true}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"send\",\"value\":3}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"click\"}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"draft\"}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"send\",\"target\":\"" + "x".repeat(129) + "\"}", origin(page), "application/json").statusCode());
            assertEquals(400, post(action, "{\"type\":\"send\",\"value\":\"" + "x".repeat(16385) + "\"}", origin(page), "application/json").statusCode());
            assertEquals(403, rawHostStatus(page, "attacker.invalid:" + page.getPort()));

            HttpResponse<String> accepted = post(action, "{\"type\":\"send\",\"value\":\"hello\",\"target\":\"composer\"}", origin(page), "application/json");
            assertEquals(202, accepted.statusCode());
            assertEquals(JsonParser.parseString("{\"type\":\"send\",\"value\":\"hello\",\"target\":\"composer\"}"), server.drainActions().get(0));
            assertTrue(server.drainActions().isEmpty());
        }
    }

    @Test void enforcesRequestAndPendingQueueBounds() throws Exception {
        try (WebChatServer server = new WebChatServer()) {
            URI page = URI.create(server.uri());
            String action = base(page) + "action";
            String tooLarge = "{\"type\":\"send\",\"value\":\"" + "x".repeat(65_536) + "\"}";
            assertTrue(tooLarge.getBytes(StandardCharsets.UTF_8).length > 64 * 1024);
            assertEquals(413, post(action, tooLarge, origin(page), "application/json").statusCode());
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (int i = 0; i < 33; i++) responses.add(post(action, "{\"type\":\"click\",\"target\":\"" + i + "\"}", origin(page), "application/json"));
            for (int i = 0; i < 32; i++) assertEquals(202, responses.get(i).statusCode());
            assertEquals(429, responses.get(32).statusCode());
            assertEquals(32, server.drainActions().size());
        }
    }

    @Test void closeIsIdempotentClearsStateAndActionsAndStopsListener() throws Exception {
        WebChatServer server = new WebChatServer();
        URI page = URI.create(server.uri());
        assertEquals(202, post(base(page) + "action", "{\"type\":\"stop\"}", origin(page), "application/json").statusCode());
        server.publish("{\"secret\":\"transient\"}");
        server.close();
        server.close();
        assertTrue(server.drainActions().isEmpty());
        assertThrows(IOException.class, () -> get(URI.create(base(page) + "state")));
    }

    @Test void unchangedStateHasNoPayloadButStillRefreshesHeartbeat() throws Exception {
        try (WebChatServer server = new WebChatServer()) {
            URI state = URI.create(base(URI.create(server.uri())) + "state");
            String body = "{\"revision\":7,\"rows\":[\"" + "x".repeat(20000) + "\"]}";
            server.publish(body, 7);
            assertEquals(body, get(state).body());
            long before = server.lastStateReadNanos();
            var same = get(URI.create(state + "?since=7"));
            assertEquals(204, same.statusCode());
            assertEquals("", same.body());
            assertTrue(server.lastStateReadNanos() > before);
            assertEquals("no-store", same.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals(body, get(URI.create(state + "?since=6")).body());
            server.publish("{\"revision\":8}", 8);
            assertEquals("{\"revision\":8}", get(URI.create(state + "?since=7")).body());
        }
    }

    @Test void conditionalReadsKeepOriginGuardsAndRejectAmbiguousRevisions() throws Exception {
        try (WebChatServer server = new WebChatServer()) {
            URI state = URI.create(base(URI.create(server.uri())) + "state");
            server.publish("{}", 1);
            for (String query : List.of("since=-1", "since=x", "since=1&since=2", "since=9999999999999999999", "other=1"))
                assertEquals(400, get(URI.create(state + "?" + query)).statusCode());
            assertEquals(0, server.lastStateReadNanos(), "invalid requests are not a page handshake");
            assertEquals(403, send(HttpRequest.newBuilder(URI.create(state + "?since=1"))
                    .header("Origin", "https://attacker.invalid").GET().build()).statusCode());
            assertEquals(403, send(HttpRequest.newBuilder(URI.create(state + "?since=1"))
                    .header("Sec-Fetch-Site", "cross-site").GET().build()).statusCode());
            assertEquals(0, server.lastStateReadNanos());
        }
    }

    private static String base(URI page) {
        Matcher matcher = Pattern.compile("^(/[^/]+/)").matcher(page.getPath());
        assertTrue(matcher.find());
        return "http://127.0.0.1:" + page.getPort() + matcher.group(1);
    }

    private static String origin(URI page) { return "http://127.0.0.1:" + page.getPort(); }

    private static HttpResponse<String> get(URI uri) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build());
    }

    private static HttpResponse<String> post(String uri, String body, String origin, String contentType) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(3))
                .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
        if (origin != null) request.header("Origin", origin);
        return send(request.build());
    }

    private static HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static int rawHostStatus(URI page, String host) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", page.getPort()), 2000);
            socket.setSoTimeout(2000);
            String path = page.getPath().replace("index.html", "state");
            OutputStream output = socket.getOutputStream();
            output.write(("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            String status = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
            return Integer.parseInt(status.split(" ")[1]);
        }
    }
}
