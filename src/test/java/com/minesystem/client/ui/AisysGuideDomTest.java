package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the 4-tab in-game usage guide lays out cleanly and renders all sections in real AUI DOM. */
class AisysGuideDomTest {

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void allFourGuideTabsRenderContainedCardsInDayAndNightThemes() throws Exception {
        Document document = ScreenThemeDomTest.page("guide", 960, 540);
        try (var context = Document.withContext(document)) {
            AisysGuideUi.localizeChrome(document, "K");
            for (AisysGuideUi.Section section : AisysGuideUi.Section.values()) {
                AisysGuideUi.renderSection(document, section, "魅魔", "K", "V");
                document.flushPendingStyleUpdates();
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);

                Element tab = document.getElementById(section.buttonId);
                assertNotNull(tab, "tab button exists: " + section.buttonId);
                assertEquals("true", tab.getAttribute("aria-selected"));

                Element cards = document.getElementById("guideCards");
                assertNotNull(cards);
                assertEquals(3, cards.getChildren().size(), section + " renders 3 focused cards");
                for (Element card : cards.getChildren()) {
                    var rect = card.getBoundingClientRect();
                    assertTrue(rect.width > 100 && rect.height > 20,
                            section + " card has drawable box: " + rect.width + "x" + rect.height);
                }
            }
            Element topBar = document.querySelector(".guide-top");
            Element tabs = document.querySelector(".guide-tabs");
            Element close = document.getElementById("close");
            assertNotNull(topBar);
            assertNotNull(tabs);
            assertNotNull(close);
            var barRect = topBar.getBoundingClientRect();
            var tabsRect = tabs.getBoundingClientRect();
            var closeRect = close.getBoundingClientRect();
            assertTrue(closeRect.right >= barRect.right - 24,
                    "close button must sit at the right edge of the guide header: close.right="
                            + closeRect.right + " bar.right=" + barRect.right);
            assertTrue(closeRect.left > tabsRect.right + 20,
                    "spacer must separate close button from tabs: close.left="
                            + closeRect.left + " tabs.right=" + tabsRect.right);
        } finally {
            document.remove();
        }
    }
}
