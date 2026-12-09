package com.minesystem.client.ui;

import com.minesystem.client.webchat.WebChatTrial;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.AuiWebViewService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WebChatTrialTest {
    @AfterEach void reset() {
        System.clearProperty("aui.test.viewport.width"); System.clearProperty("aui.test.viewport.height");
    }

    @Test void handshakeHidesOnlyNativeMainChildrenAndCloseRestoresThem() throws Exception {
        var original = AuiServices.webView();
        AuiServices.setWebView(fake());
        var document = ScreenThemeDomTest.page("chat", 854);
        var messages = document.getElementById("messages");
        String visibility = messages.getInlineStylePropertyValue("visibility");
        var valid = new AtomicBoolean(true);
        var invoked = new AtomicInteger();
        WebChatTrial[] owner = new WebChatTrial[1];
        try (var trial = new WebChatTrial(document, valid::get, () -> {
            JsonObject state = new JsonObject(); state.add("rows", new JsonArray()); return state;
        }, command -> invoked.incrementAndGet(), () -> owner[0].close())) {
            owner[0] = trial;
            assertFalse(trial.activated());
            assertEquals(visibility, messages.getInlineStylePropertyValue("visibility"));
            var frame = document.getElementById("webChatFrame");
            assertNotNull(frame);
            URI page = URI.create(frame.getAttribute("src"));
            trial.setLossless(true);
            assertEquals("lossless", frame.getAttribute("capture"));
            assertEquals(page.toString(), frame.getAttribute("src"), "codec switch never navigates");
            trial.setLossless(false);
            assertEquals("auto", frame.getAttribute("capture"));
            assertSame(frame, document.getElementById("webChatFrame"));
            String base = page.toString().replace("index.html", "");
            {
                var client = HttpClient.newHttpClient();
                assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "state"))
                        .timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
                trial.tick();
                assertTrue(trial.activated());
                assertEquals("hidden", messages.getInlineStylePropertyValue("visibility"));
                assertNotEquals("hidden", document.getElementById("portrait").getInlineStylePropertyValue("visibility"));
                String origin = "http://127.0.0.1:" + page.getPort();
                var command = HttpRequest.newBuilder(URI.create(base + "action"))
                        .header("Origin", origin).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"older\"}")).build();
                assertEquals(202, client.send(command, HttpResponse.BodyHandlers.ofString()).statusCode());
                valid.set(false);
                trial.tick();
                assertEquals(0, invoked.get(), "queued actions cannot cross the screen/store guard");
                assertFalse(trial.activated());
                assertNull(document.getElementById("webChatFrame"));
                String restored = messages.getInlineStylePropertyValue("visibility");
                assertTrue((visibility == null || visibility.isBlank()) ? restored == null || restored.isBlank() : visibility.equals(restored));
                assertThrows(java.io.IOException.class, () -> client.send(HttpRequest.newBuilder(URI.create(base + "state"))
                        .timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.ofString()));
            }
        } finally { AuiServices.setWebView(original); }
    }
    @Test void sameScreenFallbackKeepsQueuedDraftButNeverExecutesQueuedSend() throws Exception {
        var original = AuiServices.webView();
        AuiServices.setWebView(fake());
        var document = ScreenThemeDomTest.page("chat", 854);
        var invoked = new java.util.ArrayList<String>();
        try (var trial = new WebChatTrial(document, () -> true, JsonObject::new,
                command -> invoked.add(command.get("type").getAsString()), () -> {})) {
            URI page = URI.create(document.getElementById("webChatFrame").getAttribute("src"));
            var client = HttpClient.newHttpClient();
            for (String type : java.util.List.of("draft", "send")) {
                var request = HttpRequest.newBuilder(URI.create(page.toString().replace("index.html", "action")))
                        .timeout(Duration.ofSeconds(2))
                        .header("Origin", "http://127.0.0.1:" + page.getPort()).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"" + type + "\",\"value\":\"draft\"}")).build();
                assertEquals(202, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            }
            trial.close();
            assertEquals(java.util.List.of("draft"), invoked);
            assertNull(document.getElementById("webChatFrame"));
        } finally { AuiServices.setWebView(original); }
    }


    @Test void unchangedSnapshotsKeepRevisionWhileMetadataAndRowsUpdateIndependently() throws Exception {
        var original = AuiServices.webView();
        AuiServices.setWebView(fake());
        var document = ScreenThemeDomTest.page("chat", 854);
        var changed = new AtomicInteger();
        try (var trial = new WebChatTrial(document, () -> true, () -> {
            JsonObject state = new JsonObject();
            state.addProperty("status", changed.get());
            state.addProperty("rowsRevision", 5);
            state.add("rows", new JsonArray());
            return state;
        }, command -> {}, () -> {})) {
            URI page = URI.create(document.getElementById("webChatFrame").getAttribute("src"));
            String url = page.toString().replace("index.html", "state");
            var client = HttpClient.newHttpClient();
            var response = client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
            var before = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
            Thread.sleep(110);
            trial.tick();
            var same = client.send(HttpRequest.newBuilder(URI.create(url + "?since=" + before.get("revision"))).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, same.statusCode());
            changed.incrementAndGet();
            Thread.sleep(110);
            trial.tick();
            var after = com.google.gson.JsonParser.parseString(client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString()).body()).getAsJsonObject();
            assertTrue(after.get("revision").getAsLong() > before.get("revision").getAsLong());
            assertEquals(before.get("rowsRevision"), after.get("rowsRevision"));
            assertEquals(1, after.get("status").getAsInt());
        } finally { AuiServices.setWebView(original); }
    }

    private static AuiWebViewService fake() {
        return new AuiWebViewService() {
            public boolean isAvailable() { return true; }
            public View create(String url, int width, int height, boolean capture, int quality) {
                return (View) Proxy.newProxyInstance(View.class.getClassLoader(), new Class<?>[]{View.class},
                        (proxy, method, args) -> switch (method.getName()) {
                            case "id" -> 1L;
                            case "isValid" -> true;
                            case "status" -> "ready=yes nav=1";
                            default -> null;
                        });
            }
        };
    }
}
