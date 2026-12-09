package com.minesystem.client.ui;

import com.minesystem.persona.Persona;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Computed native styles, not a browser substitute for AUI. */
class NativeAmberParityTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/apricityui/apricity");
    private static final List<String> SCREENS = List.of(
            "chat", "cards", "settings", "goals", "quests", "personas", "saves", "affinity", "story");

    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static Element append(Document document, Element parent, String classes) {
        Element element = new Element(document, "div");
        element.setAttribute("class", classes);
        Document.runWithContext(document, () -> parent.appendChild(element));
        return element;
    }

    private static String style(Element element, String property) {
        return element.getComputedStyle().get(property).toLowerCase();
    }

    @Test void amberNightReachesEveryNativePage() throws Exception {
        for (String screen : SCREENS) {
            String html = Files.readString(ASSETS.resolve("screens/" + screen + ".html"));
            assertTrue(html.contains("href=\"/aisys/amber.css\""), screen);
            assertTrue(html.contains("class=\"theme-dark"), screen);
            Document document = ScreenThemeDomTest.page(screen, 720);
            Element header = document.body.querySelector(".app .bar");
            assertNotNull(header, screen);
            assertEquals("9px", style(document.documentElement, "font-size"), screen);
            assertEquals("#eceef6", style(header, "color"), screen);
            assertTrue(style(header, "border-left").contains("#d9a441"), screen);
            Element primary = append(document, document.body.querySelector(".app"), "btn primary");
            assertEquals("#d9a441", style(primary, "background-color"), screen);
            assertEquals("#2f2b33", style(primary, "color"), screen);
        }
    }

    @Test void chatBubblesAndSelectionUseTheReferenceNightRoles() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 720);
        Element ai = AisysChatUi.appendMessage(document, "ai", "真实文本");
        Element user = AisysChatUi.appendMessage(document, "user", "玩家文本");
        assertEquals("#242a3c", style(ai, "background-color"));
        assertTrue(style(ai, "border-left").contains("#d9a441"));
        assertEquals("#2e3b58", style(user, "background-color"));
        Document settings = ScreenThemeDomTest.page("settings", 720);
        Element selected = append(settings, settings.getElementById("sources"), "source active selected");
        AuiDom.touch(selected);
        settings.flushPendingStyleUpdates();
        Document.runWithContext(settings, () -> {
            settings.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(settings);
        });
        assertTrue(style(selected, "border-left").contains("#d9a441"), style(selected, "border-left"));
        assertEquals("#242a3c", style(selected, "background-color"));
        assertEquals(0xFFD9A441, com.sighs.apricityui.layout.Box.of(selected).getBorderLeftSide().color().getValue());
        Element currentModel = append(settings, settings.getElementById("models"), "model current");
        assertEquals("#242a3c", style(currentModel, "background-color"));
        Element disabled = append(settings, settings.body.querySelector(".app"), "btn");
        disabled.setAttribute("disabled", "disabled");
        assertEquals("1.0", style(disabled, "opacity"));
        assertEquals("#2a3044", style(disabled, "background-color"));
        assertEquals("#69718a", style(disabled, "color"));
    }

    @Test void redesignedLifecycleBordersReachTheActualAuiBoxParser() throws Exception {
        Document goals = ScreenThemeDomTest.page("goals", 720);
        for (Object[] state : List.of(new Object[]{"node done", 0xFF9ACA9F},
                new Object[]{"node unclaimed", 0xFFD9A441}, new Object[]{"node available", 0xFF9DB8E6},
                new Object[]{"node locked", 0xFF3F4862})) {
            Element row = append(goals, goals.getElementById("detail"), (String) state[0]);
            assertEquals(state[1], com.sighs.apricityui.layout.Box.of(row).getBorderLeftSide().color().getValue(), (String) state[0]);
        }
        Document tasks = ScreenThemeDomTest.page("quests", 720);
        Element settled = append(tasks, tasks.getElementById("quests"), "task-card finished");
        assertEquals(0xFF9ACA9F, com.sighs.apricityui.layout.Box.of(settled).getBorderLeftSide().color().getValue());
    }

    @Test void personaSelectionUsesAmberAuiBorderAndInertSlots() throws Exception {
        Document document = ScreenThemeDomTest.page("personas", 1280, 800);
        Persona persona = new Persona();
        persona.id = "observer";
        persona.codename = "Observer";
        AisysPersonaUi.render(document, List.of(persona), persona.id, "");
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
        Element cards = document.getElementById("cards");
        Element selected = cards.querySelector(".persona-card.selected");
        assertNotNull(selected);
        Element selectedVisual = selected.querySelector(".persona-card-visual");
        assertNotNull(selectedVisual, "the visual surface owns the selected border");
        assertEquals(0xFFD9A441, Box.of(selectedVisual).getBorderLeftSide().color().getValue());
        assertEquals(2, cards.getChildren().size(), "one real persona and one future position");
        assertEquals(1, cards.querySelectorAll(".placeholder").size());
        assertTrue(selected.querySelectorAll(".badge.current").isEmpty());
        assertTrue(cards.querySelectorAll(".placeholder[data-id]").isEmpty());
        assertTrue(cards.querySelectorAll(".placeholder[role=button]").isEmpty());
        document.disposeLifecycle();
    }

    @Test void toolsAndPortraitRemainWithoutDiagnosticSwitches() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 720);
        AmberSkyControls.bind(document, com.minesystem.client.AmberChatBackdrop.Mode.FLOW, mode -> {});
        assertNull(document.body.querySelector(".diagnostic-controls"));
        assertNull(document.getElementById("skyEnabled"));
        assertNull(document.getElementById("portraitEnabled"));
        assertNotNull(document.getElementById("themeToggle"));
        assertEquals("#242a3c", style(document.getElementById("skyFLOW"), "background-color"));
        assertEquals("none", style(document.getElementById("portraitName"), "display"));
        Element tool = append(document, document.getElementById("messages"), "msg tool tool-group");
        Element item = append(document, tool, "tool-group-item");
        assertEquals("#9db8e6", style(append(document, item, "tool-star"), "color"));
        Element failed = append(document, tool, "tool-failed");
        assertEquals("#e58c97", style(append(document, failed, "tool-star tool-failure-mark"), "color"));
    }

    @Test void portraitFooterUsesOnlyTheActivePublicDesignation() throws Exception {
        Document document = ScreenThemeDomTest.page("chat", 720);
        Persona persona = new Persona();
        persona.codename = "公开代号";
        persona.name = "显示名";
        persona.realName = "不可泄漏的真名";
        AisysPortraitStage.setName(document, persona);
        Element footer = document.getElementById("portraitName");
        assertEquals("公开代号", footer.getTextContent());
        assertNotEquals("none", style(footer, "display"));
        AisysPortraitStage.uninstall(document);
        assertEquals("公开代号", footer.getTextContent(), "disabling art does not fabricate a new identity");
        persona.codename = "";
        AisysPortraitStage.setName(document, persona);
        assertEquals("显示名", footer.getTextContent());
        AisysPortraitStage.setName(document, null);
        assertEquals("", footer.getTextContent());
        assertEquals("none", style(footer, "display"));
        document.disposeLifecycle();
        assertDoesNotThrow(() -> AisysPortraitStage.setName(document, persona));
    }
}
