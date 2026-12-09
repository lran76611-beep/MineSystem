package com.minesystem.client.ui;

import com.minesystem.client.AmberChatBackdrop;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AisysPageThemeTest {
    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static String color(Element element, String property) {
        return element.getComputedStyle().get(property).toLowerCase();
    }

    @Test void actualTemplateNormalizationReproducesLostRootClassesBeforeHostRepair() throws Exception {
        Document document = ScreenThemeDomTest.parsedPage("chat", 854);
        assertNull(document.documentElement.getAttribute("class"),
                "negative control: AUI 1.2.7 returns body-only markup");
        Element header = document.body.querySelector(".bar");
        assertEquals("#2f2b33", color(header, "color"), "old host really falls back to day");
        assertEquals("#e9e8f2", color(document.documentElement, "background-color"));
        AisysPageTheme.install(document);
        assertTrue(AisysPageTheme.isNight(document));
        assertTrue(document.documentElement.getAttribute("class").contains("chat-sky"));
        assertEquals("transparent", color(document.documentElement, "background-color"));
        assertEquals("#eceef6", color(header, "color"));
        assertEquals("#242a3c", color(AisysChatUi.appendMessage(document, "ai", "real text"), "background-color"));
    }

    @Test void everyHostPageCanRecoverNightThenSelectDayWithoutHtmlAttributeInjection() throws Exception {
        for (String screen : List.of("chat", "cards", "settings", "goals", "quests",
                "personas", "saves", "affinity", "story")) {
            Document document = ScreenThemeDomTest.parsedPage(screen, 854);
            AisysPageTheme.apply(document, true);
            Element header = document.body.querySelector(".bar");
            assertEquals("#eceef6", color(header, "color"), screen);
            assertEquals(screen.equals("chat"), document.documentElement.getAttribute("class").contains("chat-sky"));
            assertTrue(document.documentElement.getAttribute("class").contains("native-sky"), screen);
            AisysPageTheme.apply(document, false);
            assertEquals("#2f2b33", color(header, "color"), screen);
            assertEquals("transparent", color(document.documentElement, "background-color"), screen);
        }
    }

    @Test void repeatedInstallAndClicksKeepDraftTranscriptLazyBodyAndExistingEvents() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        Element originalRoot = document.documentElement, originalBody = document.body;
        Element messages = document.getElementById("messages"), input = document.getElementById("input");
        Element row = AisysChatUi.appendMessage(document, "ai", "unchanged history");
        Element tool = AisysChatUi.appendToolStatus(document, "lookup", false, "Error: unavailable", null);
        Element lazy = tool.querySelector(".tool-body");
        AuiDom.setControlValue(input, "unsent draft 中文");
        AmberSkyControls.bind(document, AmberChatBackdrop.Mode.DRAW, mode -> {});
        AisysPageTheme.install(document);
        AisysPageTheme.install(document);
        Element toggle = document.getElementById("themeToggle");
        for (int i = 0; i < 20; i++) {
            boolean previous = AisysPageTheme.isNight(document);
            toggle.click();
            assertEquals(!previous, AisysPageTheme.isNight(document), "exactly one listener");
            assertEquals(Boolean.toString(!previous), toggle.getAttribute("aria-pressed"));
            assertSame(originalRoot, document.documentElement);
            assertSame(originalBody, document.body);
            assertSame(row, messages.getChildren().get(0));
            assertSame(tool, messages.getChildren().get(1));
            assertEquals("unsent draft 中文", input.getValue());
            assertEquals("", lazy.getTextContent(), "theme switching must not eagerly materialize output");
            assertEquals("true", document.getElementById("skyDRAW").getAttribute("aria-pressed"));
            assertEquals(previous ? "#2f2b33" : "#eceef6",
                    color(document.getElementById("skyDRAW").querySelector(".sky-mode-label"), "color"));
        }
        tool.querySelector(".tool-head").click();
        assertEquals("Error: unavailable", lazy.getTextContent(), "original lazy event survives");
        assertTrue(AisysPageTheme.isNight(document), "restore process preference for other tests");
        Document reopened = ScreenThemeDomTest.parsedPage("chat", 854);
        AisysPageTheme.install(reopened);
        assertTrue(AisysPageTheme.isNight(reopened));
    }

    @Test void rootFlagsArePreservedAndDisposedOrMissingDocumentsAreHarmless() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 854);
        document.documentElement.setAttribute("class", "custom-root motion-reduced theme-dark chat-sky");
        AisysPageTheme.apply(document, false);
        AisysPageTheme.apply(document, true);
        assertEquals("custom-root motion-reduced chat-sky native-sky theme-dark", document.documentElement.getAttribute("class"));
        assertDoesNotThrow(() -> AisysPageTheme.install(null));
        assertDoesNotThrow(() -> AisysPageTheme.apply(new Document("test://empty", false), true));
        document.disposeLifecycle();
        assertDoesNotThrow(() -> AisysPageTheme.install(document));
        assertDoesNotThrow(() -> AisysPageTheme.apply(document, false));
    }

    @Test void selectedSettingsTabKeepsItsIdentityWhileItsCachedInkFollowsTheme() throws Exception {
        Document document = ScreenThemeDomTest.page("settings", 854);
        AisysSettingsUi.markActiveTab(document, AisysSettingsUi.Tab.AUDIO);
        Element selected = document.getElementById(AisysSettingsUi.tabButtonId(AisysSettingsUi.Tab.AUDIO));
        AisysPageTheme.apply(document, false);
        assertEquals("true", selected.getAttribute("aria-pressed"));
        assertEquals("#fcfbfa", color(selected, "background-color"));
        assertEquals("#2f2b33", color(selected, "color"));
        AisysPageTheme.apply(document, true);
        assertEquals("#242a3c", color(selected, "background-color"));
        assertEquals("#eceef6", color(selected, "color"));
    }

    @Test void rightHandControlsRemainInsideTheHeaderWithEmptyAndLongStatuses() throws Exception {
        for (int width : new int[]{320, 384, 640, 1280}) {
            Document document = ScreenThemeDomTest.page("chat", width);
            try (var context = Document.withContext(document)) {
                for (String status : List.of("", "就绪", "A long provider error that must not push the close button off screen")) {
                    AisysChatUi.setStatus(document, status);
                    document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
                    double previousRight = -1;
                    assertNull(document.getElementById("webChatToggle"), "native header has no web trial entry");
                    for (String id : List.of("themeToggle", "skyModes", "close")) {
                        var rect = document.getElementById(id).getBoundingClientRect();
                        assertTrue(rect.width > 0 && rect.height > 0, id);
                        assertTrue(rect.left >= previousRight - 1, id + " overlaps at " + width);
                        assertTrue(rect.left >= 0 && rect.right <= width + 1,
                                id + " exceeds " + width + ": " + rect.left + ".." + rect.right);
                        previousRight = rect.right;
                    }
                    if (width == 1280) assertTrue(document.getElementById("themeToggle").getBoundingClientRect().left > width / 2.0);
                }
            }
        }
    }

    @Test void onlyNativePageHostInstallsPolicyWithoutReloadOrGlobalOptionsWrites() throws Exception {
        String host = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysGuiScreen.java"));
        assertTrue(host.contains("AisysPageTheme.install(getLinkedDocument())"));
        String policy = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysPageTheme.java"));
        assertFalse(policy.contains(".refresh()"));
        assertFalse(policy.contains("refreshStyles()"));
        assertFalse(policy.contains("minecraft.options"));
        assertFalse(policy.contains("Files.write"));
    }
}
