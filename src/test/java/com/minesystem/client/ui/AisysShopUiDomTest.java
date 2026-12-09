package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.init.Element.DOMRect;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Production shop template and renderer contracts, committed through native ApricityUI. */
class AisysShopUiDomTest {
    private final net.minecraft.locale.Language previousLanguage = net.minecraft.locale.Language.getInstance();
    private static final String SNAPSHOT = """
            {"available":true,"balance":90,"currency":{"name":"Points"},
             "categories":[{"id":"food","label":"Food"},{"id":"tools","label":"Tools"}],
             "entries":[
               {"id":"bread","category":"food","type":"item","item":"minecraft:bread","name":"Bread","description":"Fresh loaf","price":15,"count":4,"limit":8,"bought":2,"per":"day","icon":"minecraft:bread"},
               {"id":"pick","category":"tools","type":"item","item":"minecraft:iron_pickaxe","name":"Iron Pickaxe","description":"Mining tool","price":100,"count":1,"icon":"minecraft:iron_pickaxe"},
               {"id":"locked","category":"tools","type":"command","name":"Locked kit","description":"Complete a goal","price":10,"lockedBy":["iron_age"]}],
             "log":[{"delta":60,"kind":"quest","label":"Starter task","at":1000},
                    {"delta":-30,"kind":"buy","label":"bread ×2","at":1000}]}
            """;

    @AfterEach
    void reset() {
        ClientShop.reset();
        net.minecraft.locale.Language.inject(previousLanguage);
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void productionPageUsesAmberShopStylesWithoutOpaqueUiStylesheet() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/shop.html"));
        assertFalse(html.contains("/aisys/ui.css"), "shop must not import the world-opaque global UI sheet");
        assertTrue(html.contains("/aisys/amber.css"));
        assertTrue(html.contains("/aisys/opus-shop.css"));
        for (int width : List.of(360, 640, 960)) {
            Document document = ScreenThemeDomTest.parsedPage("shop", width, 720);
            try {
                try (var context = Document.withContext(document)) {
                    ClientShop.onSync(SNAPSHOT);
                    AisysShopUi.View view = new AisysShopUi.View();
                    AisysShopUi.render(document, view);
                    assertEquals("90", id(document, "balance").getTextContent());
                    assertEquals(3, id(document, "entries").querySelectorAll(".shop-row").size());
                    assertEquals(3, id(document, "categories").querySelectorAll(".shop-chip").size());
                    assertTrue(id(document, "entries").querySelector("[data-entry=\"bread\"]") != null);
                    assertEquals("Bread ×4", id(document, "entries").querySelector("[data-entry=\"bread\"] .row-name").getTextContent());
                    assertEquals("bread", view.selectedId, "the first listed entry is selected automatically");
                    assertEquals("Fresh loaf", id(document, "detailLine").getTextContent());

                    view.category = "food";
                    view.query = " FRESH ";
                    AisysShopUi.render(document, view);
                    assertEquals(1, id(document, "entries").querySelectorAll(".shop-row").size(),
                            "category and case-insensitive description search narrow the rows");
                    assertEquals("bread", id(document, "entries").querySelector(".shop-row").getAttribute("data-entry"));

                    view.query = "";
                    view.selectedId = "bread";
                    view.quantity = 3;
                    AisysShopUi.render(document, view);
                    assertEquals("3", id(document, "quantity").getTextContent());
                    assertEquals("45", id(document, "total").getTextContent());
                    assertEquals("45", id(document, "after").getTextContent());
                    assertFalse(id(document, "buy").hasAttribute("disabled"));

                    view.category = AisysShopUi.CATEGORY_ALL;
                    view.selectedId = "pick";
                    view.quantity = 1;
                    AisysShopUi.render(document, view);
                    assertTrue(id(document, "buy").hasAttribute("disabled"), "insufficient balance cannot confirm");
                    view.selectedId = "locked";
                    AisysShopUi.render(document, view);
                    assertTrue(id(document, "buy").hasAttribute("disabled"), "locked goods cannot confirm");

                    view.selectedId = "";
                    view.ledgerOpen = true;
                    AisysShopUi.render(document, view);
                    assertEquals(2, id(document, "ledgerList").querySelectorAll(".ledger-line").size());
                    assertTrue(id(document, "ledgerList").getTextContent().contains("Starter task"));
                    assertTrue(id(document, "ledgerList").getTextContent().contains("Bread"));
                }
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    @Test
    void absentServerSnapshotHasUnavailableEmptyStateAndNoPurchasableCards() throws Exception {
        ClientShop.reset();
        Document document = ScreenThemeDomTest.parsedPage("shop", 640, 720);
        try {
            try (var context = Document.withContext(document)) {
                AisysShopUi.render(document, new AisysShopUi.View());
                assertTrue(id(document, "entries").querySelectorAll(".shop-row").isEmpty());
                assertFalse(ClientShop.available());
                assertEquals("0", id(document, "balance").getTextContent());
                AisysShopUi.setStatus(document, AisysShopUi.t("minesystem.shop.unavailable"));
                assertFalse(id(document, "status").getTextContent().isBlank());
            }
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void nativeColumnsHeaderAndCheckoutSurviveThemesAndLedgerRoundTrip() throws Exception {
        for (String locale : List.of("zh_cn", "en_us")) {
            installLanguage(locale);
            for (int[] viewport : new int[][]{{360, 720}, {640, 360}, {960, 540}}) {
            Document document = ScreenThemeDomTest.parsedPage("shop", viewport[0], viewport[1]);
            try (var context = Document.withContext(document)) {
                ClientShop.onSync(SNAPSHOT);
                AisysShopUi.View view = new AisysShopUi.View();
                for (boolean dark : new boolean[]{true, false}) {
                    AisysPageTheme.apply(document, dark);
                    view.ledgerOpen = false;
                    AisysShopUi.render(document, view);
                    settle(document);
                    DOMRect header = document.body.querySelector(".bar").getBoundingClientRect();
                    DOMRect previous = id(document, "pageTitle").getBoundingClientRect();
                    for (String name : List.of("viewSeg", "wallet", "themeToggle", "close")) {
                        DOMRect box = id(document, name).getBoundingClientRect();
                        inside(header, box, "header " + name + " at " + viewport[0]);
                        assertTrue(box.x >= previous.x + previous.width - 1, name + " must follow the previous control");
                        previous = box;
                    }
                    columns(document, "goodsSide", "detail");
                    inside(id(document, "detail").getBoundingClientRect(),
                            id(document, "buy").getBoundingClientRect(), "visible checkout at " + viewport[0]);
                    assertEquals(dark ? "#242a3c" : "#fcfbfa",
                            id(document, "detail").getComputedStyle().get("background-color").toLowerCase());

                    view.ledgerOpen = true;
                    AisysShopUi.render(document, view);
                    settle(document);
                    columns(document, "ledgerSide", "ledgerPaper");
                    assertEquals("none", id(document, "goodsSide").getComputedStyle().get("display"));
                    assertEquals("none", id(document, "detail").getComputedStyle().get("display"));
                    assertEquals(2, id(document, "ledgerSums").querySelectorAll(".ledger-sum").size());
                    view.ledgerOpen = false;
                    AisysShopUi.render(document, view);
                    settle(document);
                    columns(document, "goodsSide", "detail");
                    assertEquals("bread", view.selectedId);
                    assertEquals("none", id(document, "ledgerPaper").getComputedStyle().get("display"));
                }
            } finally {
                document.disposeLifecycle();
            }
        }
        }
    }

    @Test
    void authoredQuoteContentsAndEmptyFilterDoNotLeaveStaleDetails() throws Exception {
        ClientShop.onSync(SNAPSHOT.replace("\"description\":\"Fresh loaf\"",
                "\"description\":\"Fresh loaf\",\"line\":\"Take a snack.\","
                        + "\"contents\":[{\"item\":\"minecraft:bread\",\"count\":4}]"));
        Document document = ScreenThemeDomTest.parsedPage("shop", 640, 720);
        try (var context = Document.withContext(document)) {
            AisysShopUi.View view = new AisysShopUi.View();
            AisysShopUi.render(document, view);
            settle(document);
            assertEquals("Take a snack.", id(document, "detailLine").getTextContent());
            assertEquals("Fresh loaf", id(document, "detailDesc").getTextContent());
            assertEquals(1, id(document, "detailContents").querySelectorAll(".content-item").size());
            assertEquals("minecraft:bread", id(document, "detailContents").querySelector("item-icon").getAttribute("src"));
            assertTrue(id(document, "detailContents").getTextContent().contains("×4"));
            view.query = "nonexistent";
            AisysShopUi.render(document, view);
            settle(document);
            assertEquals("", view.selectedId);
            assertEquals("none", id(document, "detailBody").getComputedStyle().get("display"));
            assertEquals("block", id(document, "detailEmpty").getComputedStyle().get("display"));
            view.query = "pick";
            AisysShopUi.render(document, view);
            settle(document);
            assertEquals("pick", view.selectedId);
            assertEquals("Mining tool", id(document, "detailLine").getTextContent());
            assertEquals("none", id(document, "detailContentsBox").getComputedStyle().get("display"));
            assertEquals("none", id(document, "detailDesc").getComputedStyle().get("display"));
            assertTrue(id(document, "buy").hasAttribute("disabled"));
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void twentyEntryCatalogStaysInsideViewportAndListScrollsInsideSidePanel() throws Exception {
        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            if (i > 0) entries.append(',');
            entries.append("{\"id\":\"e").append(i).append("\",\"category\":\"food\",\"type\":\"item\",\"item\":\"minecraft:bread\",")
                    .append("\"name\":\"Item ").append(i).append("\",\"description\":\"Desc ").append(i)
                    .append("\",\"price\":15,\"count\":1,\"icon\":\"minecraft:bread\"}");
        }
        String snapshot = "{\"available\":true,\"balance\":0,\"currency\":{\"name\":\"Points\"},"
                + "\"categories\":[{\"id\":\"food\",\"label\":\"Food\"}],\"entries\":[" + entries + "],\"log\":[]}";
        final int viewportHeight = 720;
        Document document = ScreenThemeDomTest.parsedPage("shop", 1280, viewportHeight);
        // The shared fixture pins body to the viewport; the game does not, so the page's own CSS must bound it.
        document.body.removeInlineStyleProperty("width");
        document.body.removeInlineStyleProperty("height");
        document.documentElement.invalidateStyle();
        document.body.invalidateStyle();
        try (var context = Document.withContext(document)) {
            ClientShop.onSync(snapshot);
            AisysShopUi.View view = new AisysShopUi.View();
            AisysShopUi.render(document, view);
            settle(document);
            assertEquals(20, id(document, "entries").querySelectorAll(".shop-row").size());
            for (String name : List.of("shopApp", "goodsSide", "detail")) {
                DOMRect box = id(document, name).getBoundingClientRect();
                assertTrue(box.y + box.height <= viewportHeight + 1, name + " must end inside the viewport: " + rect(box));
            }
            DOMRect body = document.body.getBoundingClientRect();
            assertTrue(body.height <= viewportHeight + 1, "page height must not grow with the list: " + rect(body));
            DOMRect side = id(document, "goodsSide").getBoundingClientRect();
            DOMRect list = id(document, "entries").getBoundingClientRect();
            inside(side, list, "list inside its side panel");
            DOMRect note = id(document, "earnNote").getBoundingClientRect();
            assertTrue(note.y + note.height <= side.y + side.height + 1, "footer note stays inside side panel: " + rect(note));
            assertEquals("auto", id(document, "entries").getComputedStyle().get("overflow-y"), "the list is the scroll container");
            inside(id(document, "detail").getBoundingClientRect(), id(document, "buy").getBoundingClientRect(), "buy visible");
            DOMRect buy = id(document, "buy").getBoundingClientRect();
            assertTrue(buy.y + buy.height <= viewportHeight + 1, "buy button reachable without scrolling the page");
        } finally {
            document.disposeLifecycle();
        }
    }

    private static void settle(Document document) {
        document.rebuildSelectorIndex();
        for (int frame = 0; frame < 3; frame++) {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        }
    }

    private static void columns(Document document, String left, String right) {
        DOMRect side = id(document, left).getBoundingClientRect();
        DOMRect paper = id(document, right).getBoundingClientRect();
        DOMRect body = document.body.querySelector(".shop-body").getBoundingClientRect();
        inside(document.body.getBoundingClientRect(), body, "shop body");
        inside(body, side, left);
        inside(body, paper, right);
        assertTrue(paper.x >= side.x + side.width + 1, "columns must not overlap: " + side + " / " + paper);
        assertEquals(side.y, paper.y, 1, "columns share the top edge");
    }

    private static void inside(DOMRect outer, DOMRect inner, String label) {
        assertTrue(inner.width > 0 && inner.height > 0 && inner.x >= outer.x - 1 && inner.y >= outer.y - 1
                        && inner.x + inner.width <= outer.x + outer.width + 1
                        && inner.y + inner.height <= outer.y + outer.height + 1,
                label + ": " + rect(inner) + " within " + rect(outer));
    }

    private static String rect(DOMRect box) {
        return "[" + box.x + ", " + box.y + ", " + box.width + ", " + box.height + "]";
    }

    private static void installLanguage(String locale) throws Exception {
        var translations = com.google.gson.JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/minesystem/lang/" + locale + ".json"))).getAsJsonObject();
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                    net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(
                        text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    private static Element id(Document document, String id) {
        Element element = document.getElementById(id);
        assertNotNull(element, "shop DOM #" + id);
        return element;
    }
}
