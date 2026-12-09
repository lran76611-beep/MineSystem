package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The redesigned shop page's pure decisions and its markup contract (docs/DESIGN_SHOP_HUD_AMBER.html). */
class AisysShopUiTest {

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    @Test
    void theRightPanelKeepsTheChosenEntryWhileItIsListedAndOtherwiseTakesTheFirst() {
        List<JsonObject> shown = List.of(json("{\"id\":\"a\"}"), json("{\"id\":\"b\"}"));
        assertEquals("b", AisysShopUi.selected(shown, "b"));
        assertEquals("a", AisysShopUi.selected(shown, "gone"), "filtered away: the first listed");
        assertEquals("a", AisysShopUi.selected(shown, ""));
        assertEquals("", AisysShopUi.selected(List.of(), "a"));
    }

    @Test
    void theLedgerSumsBySourceInAFixedOrder() {
        JsonArray log = JsonParser.parseString("""
                [{"kind":"buy","delta":-40},{"kind":"quest","delta":60},{"kind":"quest","delta":20},
                 {"kind":"","delta":100},{"kind":"buy","delta":-250},{"kind":"admin","delta":5}]""").getAsJsonArray();
        assertEquals(List.of(new AisysShopUi.Sum("quest", 2, 80), new AisysShopUi.Sum("reward", 1, 100),
                new AisysShopUi.Sum("buy", 2, -290), new AisysShopUi.Sum("admin", 1, 5)), AisysShopUi.sums(log));
        assertEquals(List.of(), AisysShopUi.sums(new JsonArray()));
        assertEquals("+60", AisysShopUi.signed(60));
        assertEquals("−40", AisysShopUi.signed(-40));
        assertEquals("0", AisysShopUi.signed(0));
    }

    @Test
    void stateDecidesWhatTheButtonOffers() {
        JsonObject open = json("{\"id\":\"a\",\"price\":40}");
        JsonObject locked = json("{\"id\":\"b\",\"price\":40,\"lockedBy\":[\"铁器时代\"]}");
        JsonObject done = json("{\"id\":\"c\",\"price\":40,\"limit\":1,\"bought\":1}");
        assertEquals(AisysShopUi.State.AVAILABLE, AisysShopUi.state(open, 135));
        assertEquals(AisysShopUi.State.SHORT, AisysShopUi.state(open, 10));
        assertEquals(AisysShopUi.State.LOCKED, AisysShopUi.state(locked, 1000));
        assertEquals(AisysShopUi.State.SOLD_OUT, AisysShopUi.state(done, 1000));
        assertEquals(AisysShopUi.t("minesystem.shop.buy"), AisysShopUi.buyLabel(open, AisysShopUi.State.AVAILABLE, 135, false));
        assertEquals(AisysShopUi.t("minesystem.shop.buy.short", 30L), AisysShopUi.buyLabel(open, AisysShopUi.State.SHORT, 10, false));
        assertEquals(AisysShopUi.t("minesystem.shop.buy.locked"), AisysShopUi.buyLabel(locked, AisysShopUi.State.LOCKED, 0, false));
        assertEquals(AisysShopUi.t("minesystem.shop.soldOut"), AisysShopUi.buyLabel(done, AisysShopUi.State.SOLD_OUT, 0, false));
        assertEquals(AisysShopUi.t("minesystem.shop.buying"), AisysShopUi.buyLabel(open, AisysShopUi.State.AVAILABLE, 135, true));
        assertNotEquals(AisysShopUi.buyLabel(open, AisysShopUi.State.AVAILABLE, 135, false),
                AisysShopUi.buyLabel(open, AisysShopUi.State.SHORT, 10, false));
    }

    @Test
    void herLineFallsBackToTheDescriptionAndContentsAreOptional() {
        assertEquals("拿着。", ClientShop.entryLine(json("{\"line\":\"拿着。\",\"description\":\"说明\"}")));
        assertEquals("说明", ClientShop.entryLine(json("{\"description\":\"说明\"}")));
        assertEquals("", ClientShop.entryLine(json("{}")));
        assertEquals(0, ClientShop.contents(json("{}")).size());
        assertEquals(1, ClientShop.contents(json("{\"contents\":[{\"item\":\"minecraft:bread\",\"count\":8}]}")).size());
    }

    @Test
    void thePageIsTwoColumnsWithTheExchangeAtTheFootAndNoDialog() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/shop.html"),
                StandardCharsets.UTF_8);
        for (String id : new String[]{"tabGoods", "tabLedger", "themeToggle", "search", "categories", "entries",
                "earnNote", "goodsSide", "ledgerSide", "ledgerSums", "detail", "detailQuote", "detailLine",
                "detailContents", "quantityDown", "quantityUp", "total", "after", "buy", "dropNote", "ledgerPaper", "ledgerList"})
            assertTrue(html.contains("id=\"" + id + "\""), id);
        assertFalse(html.contains("id=\"confirm\""), "the exchange is no longer a dialog over the page");
        assertFalse(html.contains("/aisys/ui.css"), "the shop keeps amber.css only");
        String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-shop.css"),
                StandardCharsets.UTF_8);
        assertFalse(css.contains(":empty"), "an :empty rule is evaluated once on this engine");
    }
}
