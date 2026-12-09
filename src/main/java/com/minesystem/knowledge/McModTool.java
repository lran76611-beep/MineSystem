package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks things up on MC百科 (mcmod.cn), the Chinese Minecraft mod encyclopedia.
 *
 * <p>Two routes, mirroring how the community mod search tools do it: an item id
 * resolves through {@code api.mcmod.cn/getItem} to a numeric page, and anything
 * else falls back to the site search. Page text is read from the
 * {@code .item-content} container and flattened to plain text.
 *
 * <p>This is HTML reading rather than a documented API, so results are cached per
 * page and the response is capped in size.
 */
@OnlyIn(Dist.CLIENT)
public final class McModTool implements Tool {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String ITEM_API = "https://api.mcmod.cn/getItem/?regname=";
    private static final String SEARCH_URL = "https://search.mcmod.cn/s?key=";
    private static final String ITEM_PAGE = "https://www.mcmod.cn/item/%d.html";
    private static final String CLASS_PAGE = "https://www.mcmod.cn/class/%d.html";
    /** A mod's content index for one type, e.g. /item/list/5214-4.html for its mobs. */
    private static final String LIST_PAGE = "https://www.mcmod.cn/item/list/%d-%d.html";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) minesystem/1.0";

    private static final String RESULT_MARKER = "<div class=\"result-item\">";

    /**
     * A mod page's content-type navigation: an id, the type number, and the label with its
     * count. Read from the mod page rather than hardcoded, so a type the site adds later
     * still appears and one it renumbers does not break.
     */
    private static final Pattern TYPE_LINK = Pattern.compile(
            "<a[^>]+href=\"/item/list/\\d+-(\\d+)\\.html\"[^>]*>(.*?)</a>", Pattern.DOTALL);

    /** A mod page's own id, from any link back to it. */
    private static final Pattern CLASS_HREF_ID = Pattern.compile(
            "/class/(\\d+)\\.html");

    /** One entry in a content list: the page id and its name (`末影甲虫`). */
    private static final Pattern REL_ITEM_LINK = Pattern.compile(
            "<a[^>]+href=\"/item/(\\d+)\\.html\"[^>]*>(.*?)</a>", Pattern.DOTALL);

    /** An absolute item link, used to pull the page id out of a search hit. */
    private static final Pattern ITEM_HREF_ID = Pattern.compile(
            "/item/(\\d+)\\.html");
    /**
     * Entry blocks differ by result kind (mods insert a category block), so the
     * head is cut up to the body and the entry is named by its last non-empty link.
     */
    private static final Pattern RESULT_HEAD = Pattern.compile(
            "<div class=\"head\">(.*?)(?:</div>\\s*){1,3}<div class=\"body\">", Pattern.DOTALL);
    private static final Pattern RESULT_BODY = Pattern.compile(
            "<div class=\"body\">(.*?)</div>", Pattern.DOTALL);
    private static final Pattern ANY_LINK = Pattern.compile(
            "<a[^>]*href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern RESULT_LINK = Pattern.compile(
            "href=\"(https://www\\.mcmod\\.cn/(?:item|class|mod|post)/\\d+\\.html)\"");
    private static final Pattern RESULT_COUNT = Pattern.compile(
            "(找到约?\\s*\\d+\\s*条结果|共约\\s*\\d+\\s*页)");
    private static final Pattern SECTION_HEADING = Pattern.compile("\\[h[1-6]=([^\\]]*)]");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Page id -> flattened text, so repeated questions do not re-fetch. */
    private final Map<Integer, String> pageCache = new LinkedHashMap<>();
    private final Map<Integer, String> titleCache = new LinkedHashMap<>();

    @Override public String name() { return "mcmod_query"; }

    @Override public String description() {
        return "Read MC百科 (mcmod.cn) pages. Narrowest route first: "
                + "(1) mod=<name> to list content types, then mod+type for entry ids; "
                + "(2) page=<id> to read an entry (never answer from a list alone); "
                + "(3) item=<id/name> for local item pages; "
                + "(4) search=<one specific term> as last resort. Paged via offset.";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject mod = new JsonObject();
        mod.addProperty("type", "string");
        mod.addProperty("description", "Mod name (lists its content types).");
        JsonObject type = new JsonObject();
        type.addProperty("type", "integer");
        type.addProperty("description", "Content type id from mod listing (e.g. 4=生物).");
        JsonObject page = new JsonObject();
        page.addProperty("type", "integer");
        page.addProperty("description", "Entry page id to read.");
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Local item id or name.");
        JsonObject search = new JsonObject();
        search.addProperty("type", "string");
        search.addProperty("description", "Single specific search term (last resort).");

        props.add("mod", mod);
        props.add("type", type);
        props.add("page", page);
        props.add("item", item);
        props.add("search", search);
        Pagination.addProperties(props);
        Cards.addSourceProperty(props);
        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        Pagination page = Pagination.of(args);

        // An explicit page id: the model followed a hit or a list entry and wants that
        // entry read. This is the step that used to be missing — the search returned links
        // and nothing ever opened them.
        int pageId = intArg(args, "page", 0);
        if (pageId > 0) {
            String entry = readEntry(pageId, page);
            return entry == null ? ReceiptText.error("minesystem.receipt.mcmod.error.page", pageId) : entry;
        }

        // Mod-first: locate the mod, list what it adds, then read one entry. Fewer and more
        // precise requests than searching a multi-word phrase.
        String mod = str(args, "mod");
        if (!mod.isBlank()) {
            return modContent(mod, intArg(args, "type", 0), page);
        }

        String item = str(args, "item");
        if (!item.isBlank()) {
            String itemResult = byItem(item, page);
            if (itemResult != null) return itemResult;
        }

        String search = str(args, "search");
        if (search.isBlank() && !item.isBlank()) search = item;
        if (search.isBlank()) {
            return ReceiptText.error("minesystem.receipt.mcmod.error.noQuery");
        }
        return search(search, page, Cards.wantsCard(args));
    }

    /**
     * Resolves an item through getItem, which returns the site's numeric id (0 or
     * non-numeric when unknown), then reads that page.
     */
    private String byItem(String query, Pagination page) {
        String regName = itemIdFor(query);
        if (regName == null) return null;

        String body = get(ITEM_API + encode(regName));
        if (body == null) return null;
        int pageId = firstInt(body);
        if (pageId <= 0) return null;
        return readEntry(pageId, page);
    }

    /**
     * Reads one entry page: title, a page of its text, and the source link.
     *
     * <p>The cached text is the whole page, so the window is applied here: the model sees
     * one page's worth and the note tells it the total and how to reach the rest, instead
     * of one giant blob that crowds out the conversation.
     */
    private String readEntry(int pageId, Pagination page) {
        String text = pageText(pageId);
        if (text == null || text.isBlank()) return null;

        String url = String.format(ITEM_PAGE, pageId);
        String title = pageTitle(pageId);
        StringBuilder sb = new StringBuilder();
        if (!title.isBlank()) sb.append(title).append('\n');
        String shown = page.textWindow(text);
        sb.append(shown.trim()).append('\n').append(ReceiptText.t("minesystem.receipt.wiki.source", url));
        sb.append(page.textNote(text.length(), shown.length()));
        return sb.toString();
    }

    /** Resolves an id or display name to the registry id getItem expects. */
    private String itemIdFor(String query) {
        return KnowledgeSupport.onClientThread(() -> {
            var item = KnowledgeSupport.resolve(query);
            return item == null ? "" : KnowledgeSupport.idOf(item);
        }, "");
    }

    /**
     * Lists what one mod adds, by content type, then lets the entry be read.
     *
     * <p>This is the reliable way to use MC百科: a mod name is unambiguous and its content
     * is indexed by type, whereas a multi-word phrase search matches loosely and pulls in
     * addons, spawn eggs and other mods' versions of the same thing.
     *
     * <p>Without a {@code type} it returns the type index with counts, so the model can
     * choose; with one it lists that type's entries, paged, each carrying the entry id to
     * read next.
     */
    private String modContent(String modQuery, int type, Pagination page) {
        String searchBody = get(SEARCH_URL + encode(modQuery));
        if (searchBody == null) return ReceiptText.error("minesystem.receipt.mcmod.error.network");

        int classId = firstClassId(searchBody);
        if (classId <= 0) {
            return ReceiptText.t("minesystem.receipt.mcmod.noMod", modQuery);
        }

        String classUrl = String.format(CLASS_PAGE, classId);
        String classBody = get(classUrl);
        if (classBody == null) return ReceiptText.error("minesystem.receipt.mcmod.error.modPage", classUrl);

        String classTitle = firstTitle(classBody);
        List<ContentType> types = contentTypes(classBody);

        if (type <= 0) {
            Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.mcmod.types", classTitle.isBlank() ? modQuery : classTitle));
            for (ContentType contentType : types) {
                receipt.row("- type=" + contentType.type() + " " + contentType.label());
            }
            receipt.after(ReceiptText.t("minesystem.receipt.wiki.source", classUrl));
            return receipt.build();
        }

        String listUrl = String.format(LIST_PAGE, classId, type);
        String listBody = get(listUrl);
        if (listBody == null) return ReceiptText.error("minesystem.receipt.mcmod.error.list", listUrl);

        List<String> entries = new ArrayList<>();
        for (Entry entry : contentEntries(listBody)) {
            entries.add("- page=" + entry.pageId() + "  " + entry.name());
        }
        if (entries.isEmpty()) {
            return ReceiptText.t("minesystem.receipt.mcmod.noEntries", type, listUrl);
        }

        Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.mcmod.entries", classTitle.isBlank() ? modQuery : classTitle,
                type, entries.size()));
        for (String line : page.window(entries)) receipt.row(line);
        receipt.after(ReceiptText.t("minesystem.receipt.wiki.source", listUrl));
        receipt.next(page.note(entries.size()));
        return receipt.build();
    }

    /**
     * The hit whose title best covers the query, or -1 when none can be opened.
     *
     * <p>Scored by how many query words appear in the title, because a loose match puts an
     * addon or a spawn egg on top — opening the first hit blindly picked the wrong
     * candidate every time the phrase had more than one word. Hits with no readable page
     * are skipped rather than chosen and then failing.
     */
    private static int bestMatch(String term, List<String> titles, List<Integer> ids) {
        String[] words = term.trim().toLowerCase(java.util.Locale.ROOT).split("\\s+");
        int best = -1;
        int bestScore = 0;
        for (int i = 0; i < titles.size(); i++) {
            if (ids.get(i) <= 0) continue;
            String title = titles.get(i).toLowerCase(java.util.Locale.ROOT);
            int score = 0;
            for (String word : words) {
                if (!word.isBlank() && title.contains(word)) score++;
            }
            // Prefer the fullest match; on a tie keep the earlier (higher-ranked) hit.
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return bestScore > 0 ? best : -1;
    }

    /** One row of a mod page's content-type navigation. */
    record ContentType(int type, String label) {}

    /** One row of a content list: the page id to read, and the entry's name. */
    record Entry(int pageId, String name) {}

    /**
     * The content types a mod page advertises: the number to pass back as {@code type}, and
     * the label with its count.
     *
     * <p>Static and package-private so the test drives this code rather than a copy of the
     * pattern. It used to be inline with the test holding its own duplicate pattern, and the
     * two disagreed about the capture groups: the test read {@code group(1)} and {@code group(2)}
     * and passed, while this read {@code group(3)} and threw on every call. The mod route - the one
     * the description tells the model to prefer - was therefore dead, and no test could notice.
     */
    static List<ContentType> contentTypes(String classBody) {
        List<ContentType> types = new ArrayList<>();
        Matcher matcher = TYPE_LINK.matcher(classBody);
        while (matcher.find()) {
            // Group 1 is the type number and group 2 the label. The type number comes from the
            // href, never from the label: the label's own number is the entry count
            // ("生物/实体 ... (47条)"), so parsing it gave a count where an id was needed.
            String label = toText(matcher.group(2));
            if (label.isBlank()) continue;
            types.add(new ContentType(parse(matcher.group(1), 0), label));
        }
        return types;
    }

    /** The entries a content list exposes, deduplicated by page id, in page order. */
    static List<Entry> contentEntries(String listBody) {
        List<Entry> entries = new ArrayList<>();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        Matcher matcher = REL_ITEM_LINK.matcher(listBody);
        while (matcher.find()) {
            int id = parse(matcher.group(1), 0);
            if (id <= 0 || !seen.add(id)) continue;
            String name = toText(matcher.group(2));
            if (name.isBlank()) continue;
            entries.add(new Entry(id, name));
        }
        return entries;
    }

    /** The item page id inside a link, or 0 when the link points somewhere else. */
    static int pageIdIn(String link) {
        Matcher matcher = ITEM_HREF_ID.matcher(link);
        return matcher.find() ? parse(matcher.group(1), 0) : 0;
    }

    /**
     * The hit's own title and link, as a pair: the last labelled anchor, because the first
     * is the category badge and its text is empty.
     */
    static String[] labelledLink(String head) {
        String title = "";
        String link = "";
        Matcher anchors = ANY_LINK.matcher(head);
        while (anchors.find()) {
            String text = toText(anchors.group(2));
            if (text.isBlank()) continue;
            title = text;
            link = anchors.group(1);
        }
        return new String[]{title, link};
    }

    /** Reads a small integer argument, returning {@code fallback} when absent or bad. */
    private static int intArg(JsonObject args, String key, int fallback) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
        try {
            return args.get(key).getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }


    /** The class (mod) id of the first mod hit, which is what its content index needs. */
    private static int firstClassId(String html) {
        Matcher matcher = CLASS_HREF_ID.matcher(html);
        return matcher.find() ? parse(matcher.group(1), 0) : 0;
    }

    private static String firstTitle(String html) {
        Matcher matcher = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL).matcher(html);
        return matcher.find() ? toText(matcher.group(1)) : "";
    }

    private static int parse(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private String search(String term, Pagination page, boolean asCard) {
        String body = get(SEARCH_URL + encode(term));
        if (body == null) return ReceiptText.error("minesystem.receipt.mcmod.error.network");

        List<String> blocks = new ArrayList<>();
        int at = body.indexOf(RESULT_MARKER);
        // Parse every block; paging happens on the parsed results so the total
        // count is known and the rest are reachable.
        while (at >= 0) {
            int next = body.indexOf(RESULT_MARKER, at + RESULT_MARKER.length());
            blocks.add(next < 0 ? body.substring(at) : body.substring(at, next));
            at = next;
        }
        if (blocks.isEmpty()) {
            return ReceiptText.t("minesystem.receipt.mcmod.noResults", term);
        }

        String count = "";
        Matcher countMatcher = RESULT_COUNT.matcher(body);
        if (countMatcher.find()) count = countMatcher.group(1);

        // Parse every entry first: paging needs the whole list, and the page note needs
        // the true total, so the cap has to move off the parse and onto the output.
        List<String> lines = new ArrayList<>();
        List<Integer> hitIds = new ArrayList<>();
        List<String> hitTitles = new ArrayList<>();
        for (String block : blocks) {
            String head = firstGroup(RESULT_HEAD, block);
            String link = firstGroup(RESULT_LINK, block);

            // The entry's own link is the last labelled anchor in the head; any
            // earlier one is the category badge, whose text is empty.
            String[] labelled = labelledLink(head);
            String title = labelled[0];
            String titleLink = labelled[1];
            if (titleLink.isBlank()) titleLink = link;

            String snippet = firstGroup(RESULT_BODY, block);
            StringBuilder line = new StringBuilder();
            line.append("- ").append(title);
            if (!titleLink.isBlank()) line.append("\n  ").append(titleLink);
            String cleanSnippet = toText(snippet);
            if (!cleanSnippet.isBlank()) {
                if (cleanSnippet.length() > 160) cleanSnippet = cleanSnippet.substring(0, 160) + "…";
                line.append("\n  ").append(cleanSnippet);
            }
            lines.add(line.toString());

            hitIds.add(pageIdIn(titleLink));
            hitTitles.add(title);
        }

        StringBuilder sb = new StringBuilder();
        sb.append(count.isBlank() ? ReceiptText.t("minesystem.receipt.mcmod.search", term, lines.size())
                : ReceiptText.t("minesystem.receipt.mcmod.searchCount", term, lines.size(), count)).append('\n');
        for (String line : page.window(lines)) sb.append(line).append('\n');

        // A multi-word search matches loosely: hits include addons, spawn eggs and other mods'
        // versions of the same thing. One note says so; how to search better is in the description.
        if (term.trim().contains(" ")) {
            sb.append(ReceiptText.t("minesystem.receipt.note", ReceiptText.t("minesystem.receipt.mcmod.note.loose"))).append('\n');
        }
        String pageLine = page.note(lines.size()).trim();
        if (!pageLine.isEmpty()) sb.append(pageLine).append('\n');

        // Open the best-matching hit. Links alone are not an answer, and a second call
        // rarely follows — this is the step that was missing entirely.
        int best = bestMatch(term, hitTitles, hitIds);
        if (best >= 0) {
            String entry = readEntry(hitIds.get(best), page);
            if (entry != null) {
                sb.append('\n').append(ReceiptText.t("minesystem.receipt.mcmod.opened")).append('\n').append(entry);
            }
        }

        if (asCard) {
            // Handed back for the model to curate rather than laid out here. A search
            // result is a list of candidates — the useful ones depend on the question, and
            // the list also carries unrelated hits and page navigation. Turning it into a
            // card here is what produced cards whose body was a search page.
            sb.append(Cards.curateNote(lines.size()));
        }
        return sb.toString().trim();
    }

    /** Fetches and flattens an item page, cached by page id. */
    private String pageText(int pageId) {
        String cached = pageCache.get(pageId);
        if (cached != null) return cached;

        String body = get(String.format(ITEM_PAGE, pageId));
        if (body == null) return null;

        // The full text is cached and returned; the caller pages it. Cutting it here
        // would make the tail unreachable, since this is also what gets cached.
        String text = toText(extractContentContainer(body));
        if (pageCache.size() < 64) pageCache.put(pageId, text);
        return text;
    }

    private String pageTitle(int pageId) {
        // The item page's <title> already reads "钻石 (Diamond) - [MC]我的世界原版".
        String cached = titleCache.get(pageId);
        if (cached != null) return cached;
        String body = get(String.format(ITEM_PAGE, pageId));
        if (body == null) return "";
        Matcher matcher = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL).matcher(body);
        String title = matcher.find() ? toText(matcher.group(1)) : "";
        if (titleCache.size() < 64) titleCache.put(pageId, title);
        return title;
    }

    /**
     * Pulls the {@code .item-content} block out of a page by balancing div tags,
     * since the container has nested children.
     */
    static String extractContentContainer(String html) {
        Matcher open = Pattern.compile("<div[^>]*class=\"item-content[^\"]*\"[^>]*>").matcher(html);
        if (!open.find()) return "";
        int start = open.end();
        int depth = 1;
        Matcher tags = Pattern.compile("<(/?)div\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        tags.region(start, html.length());
        while (tags.find()) {
            if (tags.group(1).isEmpty()) {
                depth++;
            } else {
                depth--;
                if (depth == 0) return html.substring(start, tags.start());
            }
        }
        return html.substring(start);
    }

    /** Strips markup and decodes entities into readable plain text. */
    static String toText(String html) {
        if (html == null || html.isEmpty()) return "";
        String text = html
                .replaceAll("(?s)<script\\b.*?</script>", " ")
                .replaceAll("(?s)<style\\b.*?</style>", " ")
                .replaceAll("(?s)<!--.*?-->", " ");
        // Keep block boundaries as newlines so sections stay readable.
        text = text.replaceAll("(?i)<(br|/p|/div|/li|/tr|/h[1-6])\\b[^>]*>", "\n");
        text = text.replaceAll("<[^>]+>", " ");
        text = unescape(text);
        // mcmod marks headings inline as [h2=挖掘方式]; render them as their own line.
        text = SECTION_HEADING.matcher(text).replaceAll("\n$1\n");
        text = text.replace('\u00a0', ' ');
        text = text.replaceAll("[ \\t]+", " ");
        text = text.replaceAll(" *\\n *", "\n");
        text = text.replaceAll("\\n{2,}", "\n");
        return text.trim();
    }

    private static String unescape(String value) {
        return value.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    private static String firstGroup(Pattern pattern, String source) {
        Matcher matcher = pattern.matcher(source);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static int firstInt(String body) {
        Matcher matcher = Pattern.compile("-?\\d+").matcher(body);
        if (!matcher.find()) return -1;
        try {
            return Integer.parseInt(matcher.group());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** mcmod throttles bursts, so requests are spaced and retried once. */
    private static final long MIN_REQUEST_GAP_MS = 700L;
    private static volatile long lastRequestAt;

    private String get(String url) {
        for (int attempt = 0; attempt < 3; attempt++) {
            String body = getOnce(url, attempt);
            if (body != null) return body;
        }
        return null;
    }

    private String getOnce(String url, int attempt) {
        throttle();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Accept", "text/html,application/json")
                    .header("User-Agent", UA)
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("[minesystem] mcmod HTTP {} for {}", response.statusCode(), url);
                return null;
            }
            String body = response.body();
            // Under burst load mcmod returns a stub page (~20KB) instead of the
            // real one. Search pages carry a result list and item pages an
            // item-content block; a search request missing its list is a throttle
            // stub, so retry rather than reporting "no results".
            if (body != null && url.contains("search.mcmod.cn")
                    && !body.contains("search-result-list")) {
                LOGGER.info("[minesystem] mcmod throttled search ({} bytes), attempt {}",
                        body.length(), attempt + 1);
                return null;
            }
            return body;
        } catch (Exception e) {
            LOGGER.warn("[minesystem] mcmod request failed {}: {}", url, e.toString());
            return null;
        }
    }

    /** Keeps successive mcmod requests apart; bursts get throttled. */
    private static synchronized void throttle() {
        long now = System.currentTimeMillis();
        long wait = MIN_REQUEST_GAP_MS - (now - lastRequestAt);
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastRequestAt = System.currentTimeMillis();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String str(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
        try {
            return args.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }
}
