package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.minesystem.net.ShopResultPacket;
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

/** Verifies the 3-layer point shop redemption celebration and #status visibility fix across themes and viewports. */
class ShopRedemptionFeedbackDomTest {
    private final net.minecraft.locale.Language previousLanguage = net.minecraft.locale.Language.getInstance();
    private static final String SNAPSHOT = """
            {"available":true,"balance":90,"currency":{"name":"Points"},
             "categories":[{"id":"food","label":"Food"}],
             "entries":[
               {"id":"bread","category":"food","type":"item","item":"minecraft:bread","name":"Bread","description":"Fresh loaf","price":15,"count":4,"limit":8,"bought":2,"per":"day","icon":"minecraft:bread"}],
             "log":[{"delta":60,"kind":"quest","label":"Starter task","at":1000}]}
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
    void redemptionSuccessLifecycleAcrossThemesAndViewports() throws Exception {
        for (String locale : List.of("zh_cn", "en_us")) {
            installLanguage(locale);
            for (int[] viewport : new int[][]{{360, 720}, {640, 360}, {960, 540}}) {
                for (boolean dark : List.of(true, false)) {
                    Document doc = ScreenThemeDomTest.parsedPage("shop", viewport[0], viewport[1]);
                    String ctx = locale + " " + viewport[0] + "x" + viewport[1] + " " + (dark ? "dark" : "light");
                    try (var ignored = Document.withContext(doc)) {
                        AisysPageTheme.apply(doc, dark);
                        ClientShop.onSync(SNAPSHOT);
                        AisysShopUi.View view = new AisysShopUi.View();
                        long t0 = 100_000L;

                        ShopResultPacket okPacket = new ShopResultPacket("bread", true, "minesystem.shop.result.bought", 30L);
                        AisysShopUi.recordFeedback(view, okPacket, 2, t0);
                        AisysShopUi.render(doc, view, t0);
                        settle(doc);

                        // t = 0ms: all 3 layers active
                        assertEquals("flex", id(doc, "buyReceipt").getInlineStylePropertyValue("display"), ctx + " #buyReceipt visible");
                        assertTrue(id(doc, "buyReceiptTitle").getTextContent().contains("✓"), ctx + " receipt title check");
                        assertTrue(id(doc, "buyReceiptTitle").getTextContent().contains("×8"), ctx + " receipt total count 4*2=8");
                        assertTrue(id(doc, "buyReceiptSub").getTextContent().contains("−30"), ctx + " receipt spent");

                        Element buy = id(doc, "buy");
                        assertTrue(buy.getClassList().contains("is-stamped"), ctx + " #buy stamped");
                        assertTrue(buy.getTextContent().startsWith("✓ "), ctx + " #buy stamped text");

                        Element wallet = id(doc, "wallet");
                        assertNotEquals("none", wallet.getInlineStylePropertyValue("box-shadow"), ctx + " #wallet pulsing");
                        assertEquals("inline-flex", id(doc, "walletDelta").getInlineStylePropertyValue("display"), ctx + " #walletDelta visible");
                        assertEquals("−30", id(doc, "walletDelta").getTextContent(), ctx + " #walletDelta text");
                        assertEquals("inline-flex", id(doc, "status").getInlineStylePropertyValue("display"), ctx + " #status visible");

                        // Bar ordering and #buy inside #detail
                        DOMRect bar = doc.body.querySelector(".bar").getBoundingClientRect();
                        DOMRect prev = id(doc, "pageTitle").getBoundingClientRect();
                        for (String name : List.of("viewSeg", "status", "wallet", "themeToggle", "close")) {
                            DOMRect box = id(doc, name).getBoundingClientRect();
                            inside(bar, box, ctx + " bar " + name);
                            assertTrue(box.x >= prev.x + prev.width - 1,
                                    ctx + " " + name + " ordered: prev=[" + prev.x + "," + prev.width + "] cur=[" + box.x + "," + box.width + "]");
                            prev = box;
                        }
                        inside(id(doc, "detail").getBoundingClientRect(), buy.getBoundingClientRect(), ctx + " #buy inside #detail with receipt");
                        assertNoFractionalOpacity(doc, ctx);

                        // t = 700ms: wallet pulse reverted, delta & stamp still active
                        AisysShopUi.tickFeedback(doc, view, t0 + 700L);
                        settle(doc);
                        assertEquals("none", wallet.getInlineStylePropertyValue("box-shadow"), ctx + " t=700ms wallet pulse ended");
                        assertEquals("inline-flex", id(doc, "walletDelta").getInlineStylePropertyValue("display"), ctx + " t=700ms delta active");
                        assertTrue(buy.getClassList().contains("is-stamped"), ctx + " t=700ms buy stamp active");

                        // t = 1500ms: delta hidden, buy restored, receipt still visible
                        AisysShopUi.tickFeedback(doc, view, t0 + 1500L);
                        settle(doc);
                        assertEquals("none", id(doc, "walletDelta").getInlineStylePropertyValue("display"), ctx + " t=1500ms delta hidden");
                        assertFalse(buy.getClassList().contains("is-stamped"), ctx + " t=1500ms buy restored");
                        assertEquals(AisysShopUi.t("minesystem.shop.buy"), buy.getTextContent(), ctx + " t=1500ms buy label");
                        assertEquals("flex", id(doc, "buyReceipt").getInlineStylePropertyValue("display"), ctx + " t=1500ms receipt still visible");

                        // t = 4600ms: receipt & status auto-retired
                        AisysShopUi.tickFeedback(doc, view, t0 + 4600L);
                        settle(doc);
                        assertEquals("none", id(doc, "buyReceipt").getInlineStylePropertyValue("display"), ctx + " t=4600ms receipt retired");
                        assertEquals("none", id(doc, "status").getInlineStylePropertyValue("display"), ctx + " t=4600ms status retired");
                        assertTrue(AisysShopUi.isIdleFeedbackNoOp(view), ctx + " t=4600ms idle feedback no-op");
                        AisysShopUi.tickFeedback(doc, view, t0 + 4700L);
                        assertTrue(AisysShopUi.isIdleFeedbackNoOp(view), ctx + " t=4700ms remains idle no-op");
                    } finally {
                        doc.disposeLifecycle();
                    }
                }
            }
        }
    }

    @Test
    void redemptionFailureShowsOxbloodReceiptAndStatusWithoutStampOrWalletPulse() throws Exception {
        installLanguage("zh_cn");
        Document doc = ScreenThemeDomTest.parsedPage("shop", 960, 540);
        try (var ignored = Document.withContext(doc)) {
            AisysPageTheme.apply(doc, true);
            ClientShop.onSync(SNAPSHOT);
            AisysShopUi.View view = new AisysShopUi.View();
            long t0 = 200_000L;

            ShopResultPacket failPacket = new ShopResultPacket("bread", false, "minesystem.shop.result.balance", 0L);
            AisysShopUi.recordFeedback(view, failPacket, 1, t0);
            AisysShopUi.render(doc, view, t0);
            settle(doc);

            assertEquals("flex", id(doc, "buyReceipt").getInlineStylePropertyValue("display"));
            assertTrue(id(doc, "buyReceiptTitle").getTextContent().contains("✕"));
            assertEquals(AisysShopUi.t("minesystem.shop.result.balance"), id(doc, "buyReceiptSub").getTextContent());
            assertEquals("inline-flex", id(doc, "status").getInlineStylePropertyValue("display"));
            assertFalse(id(doc, "buy").getClassList().contains("is-stamped"));
            String walletShadow = id(doc, "wallet").getInlineStylePropertyValue("box-shadow");
            assertTrue(walletShadow == null || walletShadow.isEmpty() || "none".equals(walletShadow));
            assertEquals("none", id(doc, "walletDelta").getInlineStylePropertyValue("display"));
        } finally {
            doc.disposeLifecycle();
        }
    }

    @Test
    void idleTickFeedbackPerformsZeroDomMutations() throws Exception {
        installLanguage("zh_cn");
        Document doc = ScreenThemeDomTest.parsedPage("shop", 960, 540);
        try (var ignored = Document.withContext(doc)) {
            AisysPageTheme.apply(doc, true);
            ClientShop.onSync(SNAPSHOT);
            AisysShopUi.View view = new AisysShopUi.View();
            AisysShopUi.render(doc, view);
            settle(doc);

            assertTrue(AisysShopUi.isIdleFeedbackNoOp(view));
            // Sentinel inline attribute/style on #buyReceipt and #wallet to verify tickFeedback does not touch them
            id(doc, "buyReceipt").setInlineStyleProperty("border", "9px solid red");
            id(doc, "wallet").setInlineStyleProperty("box-shadow", "0 0 99px red");

            AisysShopUi.tickFeedback(doc, view, 500_000L);
            assertEquals("9px solid red", id(doc, "buyReceipt").getInlineStylePropertyValue("border"));
            assertEquals("0 0 99px red", id(doc, "wallet").getInlineStylePropertyValue("box-shadow"));
        } finally {
            doc.disposeLifecycle();
        }
    }

    private static void settle(Document document) {
        document.flushPendingStyleUpdates();
        document.rebuildSelectorIndex();
        for (int frame = 0; frame < 3; frame++) {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        }
    }

    private static void inside(DOMRect outer, DOMRect inner, String label) {
        assertTrue(inner.width > 0 && inner.height > 0 && inner.x >= outer.x - 1 && inner.y >= outer.y - 1
                        && inner.x + inner.width <= outer.x + outer.width + 1
                        && inner.y + inner.height <= outer.y + outer.height + 1,
                label + ": [" + inner.x + "," + inner.y + "," + inner.width + "," + inner.height + "] within ["
                        + outer.x + "," + outer.y + "," + outer.width + "," + outer.height + "]");
    }

    private static void assertNoFractionalOpacity(Document document, String label) {
        for (Element element : document.body.querySelectorAll("*")) {
            String inlineOpacity = element.getInlineStylePropertyValue("opacity");
            if (inlineOpacity != null && !inlineOpacity.isBlank()) {
                double v = Double.parseDouble(inlineOpacity);
                assertFalse(v > 0.0 && v < 1.0, label + " inline fractional opacity on #" + element.getAttribute("id"));
            }
            String computed = element.getComputedStyle().get("opacity");
            if (computed != null && !computed.isBlank()) {
                double v = Double.parseDouble(computed);
                assertFalse(v > 0.0 && v < 1.0, label + " computed fractional opacity on #" + element.getAttribute("id"));
            }
        }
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
