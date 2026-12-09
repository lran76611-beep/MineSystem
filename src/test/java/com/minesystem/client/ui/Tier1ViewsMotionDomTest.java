package com.minesystem.client.ui;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ReferenceDrafts;
import com.minesystem.client.AisysRadial;
import com.minesystem.client.reference.ReferenceCatalog;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies Zero-FBO motion, Day/Night parity, and DOM shell stability across Tier-1 Views 3-6. */
class Tier1ViewsMotionDomTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    @TempDir Path temp;

    @AfterEach
    void cleanup() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
        AisysCardsUi.stopDetailReveal(null);
        AisysCardsUi.select(null);
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.resetVisit();
    }

    @Test
    void radialEliminatesOpacityAnimationsAndInlineSelectionOpacity() throws Exception {
        String radialHtml = Files.readString(ASSETS.resolve("screens/radial.html"));
        assertFalse(radialHtml.contains("radial-fade"), "radial-fade keyframe must be deleted");
        assertFalse(radialHtml.contains("opacity"), "radial.html must contain zero opacity rules");
        assertTrue(radialHtml.contains("radial-settle"), "radial.html defines closing settle keyframe");

        Document doc = ScreenThemeDomTest.parsedPage("radial", 640, 360);
        try (var context = Document.withContext(doc)) {
            List<AisysRadialUi.Item> items = AisysRadial.ENTRIES.stream()
                    .map(e -> new AisysRadialUi.Item(e.id(), e.id())).toList();
            AisysRadialUi ui = new AisysRadialUi(items, id -> "test:radial/" + id, () -> "test:radial/portrait");
            ui.build(doc, AisysRadial.wheel(640, 360));
            ui.paintSelection(doc, 2);
            for (Element node : doc.getElementById("wheelNodes").querySelectorAll(".node")) {
                Element disc = node.querySelector(".disc");
                String opacity = disc.getInlineStylePropertyValue("opacity");
                assertTrue(opacity == null || opacity.isEmpty(), "disc selection must not set inline opacity");
            }
        } finally {
            doc.disposeLifecycle();
        }
    }

    @Test
    void composeAndReferenceDrawerSupportDayNightUnfoldAndInPlaceResultUpdates() throws Exception {
        String composeHtml = Files.readString(ASSETS.resolve("screens/compose.html"));
        assertTrue(composeHtml.contains("/aisys/tokens.css"), "compose.html links /aisys/tokens.css");
        assertTrue(composeHtml.contains("html.theme-dark") && composeHtml.contains("html.theme-light"),
                "compose.html supports both Day and Night tokens");
        String refCss = Files.readString(ASSETS.resolve("aisys/references.css"));
        assertTrue(refCss.contains("#referencePanel.open") && refCss.contains("aisys-unfold"));
        assertFalse(refCss.contains("border-color 90ms") || refCss.contains("transition: border-color"));

        Object conv = new Object();
        for (boolean night : new boolean[]{true, false}) {
            Document doc = ScreenThemeDomTest.parsedPage("compose", 640, 360);
            try (var context = Document.withContext(doc)) {
                AisysPageTheme.apply(doc, night);
                assertEquals("transparent", doc.documentElement.getComputedStyle().get("background-color"));

                ChatReference itemA = new ChatReference(ChatReference.Kind.ITEM, "minecraft:apple", "Apple", "Apple", "item:minecraft:apple", false);
                ChatReference itemB = new ChatReference(ChatReference.Kind.ITEM, "minecraft:bread", "Bread", "Bread", "item:minecraft:bread", false);
                ChatReferenceUi ui = new ChatReferenceUi(doc, conv, night ? 1L : 2L, () -> true,
                        (kind, query, offset) -> new ReferenceCatalog.Page(List.of(itemA, itemB), 2, 0, 10, "registry", ""));

                ui.open();
                Element panel = doc.getElementById(ChatReferenceUi.PANEL);
                assertTrue(panel.getClassList().contains("open"));
                assertEquals("flex", panel.getInlineStylePropertyValue("display"));
                assertTrue(panel.getInlineStylePropertyValue("animation").contains("aisys-unfold")
                        || panel.getComputedStyle().get("animation").contains("aisys-unfold"));

                Element prev = doc.getElementById(ChatReferenceUi.PREVIOUS);
                String prevOpacity = prev.getInlineStylePropertyValue("opacity");
                assertTrue(prevOpacity == null || prevOpacity.isEmpty(), "disabled pager uses solid tokens, not opacity");

                List<Element> beforeRows = doc.getElementById(ChatReferenceUi.RESULTS).querySelectorAll(".reference-result");
                assertEquals(2, beforeRows.size());
                ui.add(itemA);
                List<Element> afterRows = doc.getElementById(ChatReferenceUi.RESULTS).querySelectorAll(".reference-result");
                assertSame(beforeRows.get(0), afterRows.get(0), "drafting a row updates in place without wiping results");
                assertTrue(afterRows.get(0).getClassList().contains("selected"));

                ui.close();
                assertFalse(panel.getClassList().contains("open"));
                assertEquals("none", panel.getInlineStylePropertyValue("display"));
            } finally {
                ReferenceDrafts.clear(conv, night ? 1L : 2L);
                doc.disposeLifecycle();
            }
        }
    }

    @Test
    void cardsPreserveRowShellsOnSwitchAndUseZeroFboDetailReveal() throws Exception {
        String opusCardsCss = Files.readString(ASSETS.resolve("aisys/opus-cards.css"));
        assertFalse(opusCardsCss.contains("opacity: 0"), "opus-cards.css must not hide .detail-reveal with opacity: 0");
        assertTrue(opusCardsCss.contains("aisys-rise"));

        CardStore.init(temp.resolve("cards").toFile());
        KnowledgeCard c1 = new KnowledgeCard();
        c1.id = "card-a";
        c1.title = "Alpha";
        c1.summary = "Summary A";
        CardStore.save(c1);
        KnowledgeCard c2 = new KnowledgeCard();
        c2.id = "card-b";
        c2.title = "Beta";
        c2.summary = "Summary B";
        CardStore.save(c2);
        CardStore.markAllRead();

        Document doc = ScreenThemeDomTest.page("cards", 854, 360);
        try (var context = Document.withContext(doc)) {
            AisysCardsUi.bindControls(doc);
            AisysCardsUi.select("card-a");
            AisysCardsUi.render(doc, "");

            List<Element> rowsBefore = doc.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row");
            assertEquals(2, rowsBefore.size());
            Element rowABefore = rowsBefore.stream()
                    .filter(r -> "card-a".equals(r.getAttribute("data-card-id"))).findFirst().orElseThrow();
            Element rowBBefore = rowsBefore.stream()
                    .filter(r -> "card-b".equals(r.getAttribute("data-card-id"))).findFirst().orElseThrow();
            assertTrue(rowABefore.getClassList().contains("active"));
            assertFalse(rowBBefore.getClassList().contains("active"));

            AisysCardsUi.select("card-b");
            AisysCardsUi.render(doc, "");
            List<Element> rowsAfter = doc.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row");
            Element rowAAfter = rowsAfter.stream()
                    .filter(r -> "card-a".equals(r.getAttribute("data-card-id"))).findFirst().orElseThrow();
            Element rowBAfter = rowsAfter.stream()
                    .filter(r -> "card-b".equals(r.getAttribute("data-card-id"))).findFirst().orElseThrow();
            assertSame(rowABefore, rowAAfter, "switching card selection keeps #cards row shells");
            assertSame(rowBBefore, rowBAfter);
            assertFalse(rowAAfter.getClassList().contains("active"));
            assertTrue(rowBAfter.getClassList().contains("active"));

            doc.documentElement.getClassList().add("motion-reduced");
            AisysCardsUi.advanceDetailReveal(doc, 1_000L);
            Element reveal = doc.getElementById(AisysCardsUi.DETAIL_ID).querySelector(".detail-reveal");
            assertEquals("translateY(0px)", reveal.getInlineStylePropertyValue("transform"));
        } finally {
            doc.disposeLifecycle();
        }
    }

    @Test
    void chatPreservesPortraitAndMsgInvariantsWhileRemovingPulseOpacityInDayAndNight() throws Exception {
        String chatHtml = Files.readString(ASSETS.resolve("screens/chat.html"));
        int toolPulseIdx = chatHtml.indexOf("@keyframes aisys-tool-pulse");
        int thinkIdx = chatHtml.indexOf("@keyframes aisys-think");
        assertTrue(toolPulseIdx > 0 && thinkIdx > toolPulseIdx);
        String pulseSection = chatHtml.substring(toolPulseIdx, thinkIdx + 200);
        assertFalse(pulseSection.contains("opacity"), "aisys-tool-pulse and aisys-think must be Zero-FBO");
        assertTrue(chatHtml.contains(".portrait-layer") && chatHtml.contains("transition: opacity 420ms ease"));

        String toolChainCss = Files.readString(ASSETS.resolve("aisys/tool-chain.css"));
        assertFalse(toolChainCss.contains("opacity"));

        for (boolean night : new boolean[]{true, false}) {
            Document doc = ScreenThemeDomTest.parsedPage("chat", 854, 480);
            try (var context = Document.withContext(doc)) {
                AisysPageTheme.apply(doc, night);
                Element ai = AisysChatUi.appendMessage(doc, "ai", "Hello");
                assertEquals("none", ai.getComputedStyle().get("animation"),
                        "msg animation must remain none in both Day and Night");
            } finally {
                doc.disposeLifecycle();
            }
        }
    }
}
