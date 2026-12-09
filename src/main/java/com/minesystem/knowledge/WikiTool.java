package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Looks things up on minecraft.wiki.
 *
 * <p>Two-step: {@code opensearch} to resolve the best page title, then
 * {@code query&prop=extracts} for a plain-text intro. Pure HTTP, so unlike the
 * other knowledge tools this one needs no client-thread hop.
 */
@OnlyIn(Dist.CLIENT)
public final class WikiTool implements Tool {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String API = "https://minecraft.wiki/api.php";

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Override public String name() { return "wiki_query"; }

    @Override public String description() {
        return "Search the Minecraft Wiki for a topic (item, mob, mechanic, block) and return a "
                + "short plain-text summary. Use for game knowledge beyond items and recipes. "
                + "Long pages come paged; the reply names the total and the next 'offset'.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject query = new JsonObject();
        query.addProperty("type", "string");
        query.addProperty("description", "What to look up, e.g. 'redstone repeater' or 'villager trading'.");
        props.add("query", query);
        Pagination.addProperties(props);
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("query");
        schema.add("required", required);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        String query = args.has("query") && !args.get("query").isJsonNull() ? args.get("query").getAsString() : "";
        if (query.isBlank()) return ReceiptText.error("minesystem.receipt.error.required", "query");

        try {
            String title = bestTitle(query);
            if (title == null) return ReceiptText.t("minesystem.receipt.wiki.none", query);
            String extract = extract(title);
            if (extract == null || extract.isBlank()) {
                return ReceiptText.t("minesystem.receipt.wiki.empty", title) + "\n" + ReceiptText.t("minesystem.receipt.wiki.source", pageUrl(title));
            }
            // Paged rather than truncated: the opening of an article is usually enough,
            // but "usually" is not a reason to make the rest unreachable. The page
            // boundary is a paragraph or sentence, never mid-word.
            Pagination page = Pagination.of(args);
            String shown = page.textWindow(extract);
            return title + "\n" + shown.trim() + "\n" + ReceiptText.t("minesystem.receipt.wiki.source", pageUrl(title))
                    + page.textNote(extract.length(), shown.length());
        } catch (java.net.http.HttpTimeoutException e) {
            return ReceiptText.error("minesystem.receipt.wiki.error.timeout");
        } catch (Exception e) {
            LOGGER.warn("[minesystem] wiki lookup failed: {}", e.toString());
            return ReceiptText.error("minesystem.receipt.wiki.error.failed", e.getClass().getSimpleName());
        }
    }

    /** Resolves the query to an existing page title via opensearch. */
    private String bestTitle(String query) throws Exception {
        String url = API + "?action=opensearch&limit=1&format=json&search=" + encode(query);
        JsonArray array = getJsonArray(url);
        if (array == null || array.size() < 2 || !array.get(1).isJsonArray()) return null;
        JsonArray titles = array.get(1).getAsJsonArray();
        if (titles.isEmpty() || !titles.get(0).isJsonPrimitive()) return null;
        String title = titles.get(0).getAsString();
        return title.isBlank() ? null : title;
    }

    /** Fetches the intro section as plain text. */
    private String extract(String title) throws Exception {
        String url = API + "?action=query&prop=extracts&explaintext=1&exintro=1&redirects=1&format=json&titles="
                + encode(title);
        JsonObject root = getJsonObject(url);
        if (root == null) return null;
        JsonObject query = root.has("query") && root.get("query").isJsonObject()
                ? root.getAsJsonObject("query") : null;
        if (query == null || !query.has("pages") || !query.get("pages").isJsonObject()) return null;
        for (var entry : query.getAsJsonObject("pages").entrySet()) {
            JsonObject page = entry.getValue().getAsJsonObject();
            if (page.has("extract") && !page.get("extract").isJsonNull()) {
                return page.get("extract").getAsString();
            }
        }
        return null;
    }

    private JsonArray getJsonArray(String url) throws Exception {
        String body = get(url);
        return body == null ? null : JsonParser.parseString(body).getAsJsonArray();
    }

    private JsonObject getJsonObject(String url) throws Exception {
        String body = get(url);
        return body == null ? null : JsonParser.parseString(body).getAsJsonObject();
    }

    private String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Accept", "application/json")
                .header("User-Agent", "minesystem-minecraft-mod/1.0")
                .timeout(Duration.ofSeconds(20))
                .GET()
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            LOGGER.warn("[minesystem] wiki HTTP {}", response.statusCode());
            return null;
        }
        return response.body();
    }

    private static String pageUrl(String title) {
        return "https://minecraft.wiki/w/" + title.replace(' ', '_');
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
