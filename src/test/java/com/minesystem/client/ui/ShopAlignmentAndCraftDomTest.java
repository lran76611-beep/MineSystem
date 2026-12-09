package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.init.Element.DOMRect;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies pixel-accurate vertical alignment and editorial detail-pane layout in shop.html. */
class ShopAlignmentAndCraftDomTest {
    private static final String SNAPSHOT = """
            {"available":true,"balance":370,"currency":{"name":"Points"},
             "categories":[{"id":"food","label":"Food"},{"id":"tools","label":"Tools"}],
             "entries":[
               {"id":"bread","category":"food","type":"item","item":"minecraft:bread","name":"Bread","price":15,"count":16,"icon":"minecraft:bread"},
               {"id":"torch","category":"tools","type":"item","item":"minecraft:torch","name":"Torch","price":20,"count":16,"icon":"minecraft:torch"},
               {"id":"sword","category":"tools","type":"item","item":"minecraft:iron_sword","name":"Iron Sword","price":60,"count":1,"icon":"minecraft:iron_sword"}],
             "log":[]}
            """;

    @AfterEach
    void reset() {
        ClientShop.reset();
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void coinNumbersSteppersAndCheckoutStayAlignedAndInsideAcrossViewportsAndThemes() throws Exception {
        for (int[] viewport : new int[][]{{360, 720}, {640, 360}, {960, 540}}) {
            for (boolean dark : List.of(true, false)) {
                Document document = ScreenThemeDomTest.parsedPage("shop", viewport[0], viewport[1]);
                String ctx = viewport[0] + "x" + viewport[1] + " " + (dark ? "dark" : "light");
                try (var ignored = Document.withContext(document)) {
                    AisysPageTheme.apply(document, dark);
                    ClientShop.onSync(SNAPSHOT);
                    AisysShopUi.View view = new AisysShopUi.View();
                    AisysShopUi.render(document, view);
                    settle(document);

                    assertMidAligned(
                            document.body.querySelector(".wallet .coin").getBoundingClientRect(),
                            id(document, "balance").getBoundingClientRect(),
                            ctx + " wallet coin vs #balance");

                    for (Element row : id(document, "entries").querySelectorAll(".shop-row")) {
                        assertNotNull(row.querySelector(".row-icon-box"), ctx + " row-icon-box");
                        Element coin = row.querySelector(".coin");
                        List<Element> priceSpans = row.querySelectorAll(".row-price > span");
                        assertFalse(priceSpans.isEmpty());
                        Element amount = priceSpans.get(priceSpans.size() - 1);
                        assertMidAligned(coin.getBoundingClientRect(), amount.getBoundingClientRect(),
                                ctx + " row coin vs price");
                    }

                    assertMidAligned(
                            document.body.querySelector(".detail-price .coin").getBoundingClientRect(),
                            id(document, "detailPrice").getBoundingClientRect(),
                            ctx + " detail-price coin vs #detailPrice");

                    assertMidAligned(
                            document.body.querySelector(".buy-total .coin").getBoundingClientRect(),
                            id(document, "total").getBoundingClientRect(),
                            ctx + " buy-total coin vs #total");

                    DOMRect stepper = document.body.querySelector(".stepper").getBoundingClientRect();
                    for (String partId : List.of("quantityDown", "quantity", "quantityUp")) {
                        assertMidAligned(stepper, id(document, partId).getBoundingClientRect(),
                                ctx + " stepper vs #" + partId);
                    }

                    assertEquals(3, id(document, "detailSpecs").querySelectorAll(".detail-spec").size(),
                            ctx + " detailSpecs populated");

                    inside(id(document, "detail").getBoundingClientRect(),
                            id(document, "buy").getBoundingClientRect(),
                            ctx + " #buy inside #detail");

                    DOMRect buyBox = document.body.querySelector(".buy-box").getBoundingClientRect();
                    DOMRect dropNote = id(document, "dropNote").getBoundingClientRect();
                    double bottomClearance = (buyBox.y + buyBox.height) - (dropNote.y + dropNote.height);
                    double minClearance = viewport[1] <= 440 ? 2.0 : 4.0;
                    assertTrue(bottomClearance >= minClearance,
                            ctx + " .buy-note bottom clearance=" + bottomClearance + " < " + minClearance);
                } finally {
                    document.disposeLifecycle();
                }
            }
        }
    }

    @Test
    void closeAndThemeToggleComputePointerCursorInNightAndDayThemes() throws Exception {
        for (boolean dark : List.of(true, false)) {
            Document document = ScreenThemeDomTest.parsedPage("shop", 960, 540);
            String ctx = dark ? "night" : "day";
            try (var ignored = Document.withContext(document)) {
                AisysPageTheme.apply(document, dark);
                settle(document);
                assertEquals("pointer", id(document, "close").getComputedStyle().get("cursor"),
                        ctx + " shop #close cursor");
                assertEquals("pointer", id(document, "themeToggle").getComputedStyle().get("cursor"),
                        ctx + " shop #themeToggle cursor");
            } finally {
                document.disposeLifecycle();
            }
        }
    }

    private static void settle(Document document) {
        document.rebuildSelectorIndex();
        for (int frame = 0; frame < 3; frame++) {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        }
    }

    private static void assertMidAligned(DOMRect a, DOMRect b, String label) {
        assertTrue(a.width > 0 && a.height > 0, label + " rectA non-empty");
        assertTrue(b.width > 0 && b.height > 0, label + " rectB non-empty");
        double midA = a.y + a.height / 2.0;
        double midB = b.y + b.height / 2.0;
        assertTrue(Math.abs(midA - midB) <= 2.0,
                label + " vertical midpoint delta=" + Math.abs(midA - midB) + " (A=" + midA + ", B=" + midB + ")");
    }

    private static void inside(DOMRect outer, DOMRect inner, String label) {
        assertTrue(inner.width > 0 && inner.height > 0
                        && inner.x >= outer.x - 1 && inner.y >= outer.y - 1
                        && inner.x + inner.width <= outer.x + outer.width + 1
                        && inner.y + inner.height <= outer.y + outer.height + 1,
                label + ": [" + inner.x + "," + inner.y + "," + inner.width + "," + inner.height + "] within ["
                        + outer.x + "," + outer.y + "," + outer.width + "," + outer.height + "]");
    }

    private static Element id(Document document, String id) {
        Element element = document.getElementById(id);
        assertNotNull(element, "shop DOM #" + id);
        return element;
    }
}
