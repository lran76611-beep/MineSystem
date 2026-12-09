package com.minesystem.client.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class ActivationNavigationDomTest {
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    private JsonObject language(String locale) throws Exception {
        try (var in = getClass().getResourceAsStream("/assets/minesystem/lang/" + locale + ".json")) {
            assertNotNull(in);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    private void labels(Document document, JsonObject lang) {
        for (String[] pair : new String[][]{{"activationNote", "note"}, {"activationContinue", "verify"},
                {"activationStatus", "status.ready"}})
            document.getElementById(pair[0]).setTextContent(lang.get("minesystem.activation." + pair[1]).getAsString());
    }
    private void layout(Document document) {
        document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
    }

    @Test void continueButtonRemainsVisibleOutsideEveryScrollingTab() throws Exception {
        for (int width : new int[]{360, 1000}) {
            Document document = ScreenThemeDomTest.page("settings", width);
            AisysSettingsUi.configureActivation(document, true);
            var footer = document.getElementById("activationFooter");
            var button = document.getElementById("activationContinue");
            assertSame(document.body.querySelector(".app"), footer.parentElement);
            for (String locale : new String[]{"zh_cn", "en_us"}) {
                labels(document, language(locale));
                for (var tab : AisysSettingsUi.Tab.values()) {
                    AisysSettingsUi.showTab(document, tab);
                    layout(document);
                    assertEquals("flex", footer.getComputedStyle().get("display"));
                    assertFalse("none".equals(button.getComputedStyle().get("display")));
                    var bounds = button.getBoundingClientRect();
                    assertTrue(bounds.width > 0 && bounds.height > 0);
                    assertTrue(bounds.top >= 0 && bounds.bottom <= 360, locale + " " + tab + " bottom=" + bounds.bottom);
                    assertTrue(bounds.left >= 0 && bounds.right <= width, "button must remain inside viewport");
                }
            }
            document.body.querySelector(".detail").setScrollTop(10000);
            layout(document);
            assertTrue(button.getBoundingClientRect().bottom <= 360);
        }
    }

    @Test void verificationCanRetryAndRegularSettingsHideFirstUseControls() throws Exception {
        Document document = ScreenThemeDomTest.page("settings", 1000);
        AisysSettingsUi.configureActivation(document, true);
        var button = document.getElementById("activationContinue");
        AisysSettingsUi.setActivationBusy(document, true);
        assertTrue(button.hasAttribute("disabled"));
        AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.failed");
        AisysSettingsUi.setActivationBusy(document, false);
        assertFalse(button.hasAttribute("disabled"));
        assertFalse(document.getElementById("activationStatus").getTextContent().isBlank());
        AisysSettingsUi.configureActivation(document, false);
        assertEquals("none", document.getElementById("activationFooter").getComputedStyle().get("display"));
        AisysSettingsUi.configureActivation(document, true);
        assertEquals("flex", document.getElementById("activationFooter").getComputedStyle().get("display"));
    }

    @Test void bothLanguagesExplainWhereContinueLeadsAndHowToRecover() throws Exception {
        for (String locale : new String[]{"zh_cn", "en_us"}) {
            JsonObject lang = language(locale);
            for (String suffix : new String[]{"note", "verify", "status.ready", "status.noSource", "status.changed",
                    "status.busy", "status.checking", "status.failed", "status.verified"})
                assertFalse(lang.get("minesystem.activation." + suffix).getAsString().isBlank());
        }
        assertTrue(language("zh_cn").get("minesystem.activation.verify").getAsString().contains("选择人格"));
    }
}
