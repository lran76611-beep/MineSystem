package com.minesystem.client.ui;

import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.minesystem.state.CompanionSlot;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Tier-2 gentle motion, Day/Night computed colors, zero fractional CSS opacity,
 * transform-only transitions, and in-place row selection preservation for Personas, Saves,
 * and Settings.
 */
class Tier2PersonaSettingsMotionDomTest {

    private static final Path CSS_DIR = Path.of("src", "main", "resources", "assets", "apricityui", "apricity", "aisys");

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void tier2CssFilesUseTransformOnlyTransitionsAndNoFractionalOpacity() throws Exception {
        for (String name : List.of("opus-personas.css", "opus-settings.css")) {
            String css = Files.readString(CSS_DIR.resolve(name), StandardCharsets.UTF_8);

            // No fractional CSS opacity property (0 < v < 1)
            Matcher opacity = Pattern.compile("opacity\\s*:\\s*([0-9.]+)").matcher(css);
            while (opacity.find()) {
                double value = Double.parseDouble(opacity.group(1));
                assertTrue(value == 0.0 || value == 1.0,
                        name + " must not use fractional CSS opacity: " + opacity.group(0));
            }

            // No background-color / color / border-color / opacity / all in transition:
            Matcher transition = Pattern.compile("transition\\s*:\\s*([^;]+);").matcher(css);
            while (transition.find()) {
                String val = transition.group(1).toLowerCase();
                assertFalse(val.contains("background"), name + " transition must not animate background: " + val);
                assertFalse(val.contains("border"), name + " transition must not animate border: " + val);
                assertFalse(val.contains("opacity"), name + " transition must not animate opacity: " + val);
                assertFalse(val.contains("all"), name + " transition must not use all: " + val);
                assertFalse(Pattern.compile("(^|[,\\s])color\\b").matcher(val).find(),
                        name + " transition must not animate color: " + val);
            }
        }
    }

    @Test
    void personasSavesAndSettingsPreserveDayNightColorsAndTransformTransitions() throws Exception {
        for (boolean dark : new boolean[]{false, true}) {
            Document personas = ScreenThemeDomTest.page("personas", 960, 540);
            try {
                AisysPageTheme.apply(personas, dark);
                Element confirm = personas.getElementById("confirm");
                assertNotNull(confirm);
                assertEquals("#d9a441", confirm.getComputedStyle().get("background-color").toLowerCase());
                String confirmColor = confirm.getComputedStyle().get("color").toLowerCase();
                assertTrue("#ffffff".equals(confirmColor) || "#fff".equals(confirmColor),
                        "confirm color must be white, got: " + confirmColor);
                assertEquals(1.0, Double.parseDouble(confirm.getComputedStyle().get("opacity")), 0.001);
                assertTrue(confirm.getComputedStyle().get("transition").contains("transform"));
            } finally {
                personas.disposeLifecycle();
            }

            Document saves = ScreenThemeDomTest.page("saves", 960, 540);
            try {
                AisysPageTheme.apply(saves, dark);
                Element activate = saves.getElementById("activate");
                assertNotNull(activate);
                assertTrue(activate.getComputedStyle().get("transition").contains("transform"));
                Element impression = saves.getElementById("impressionMini");
                assertNotNull(impression);
                assertTrue(impression.getAttribute("class").contains("aisys-row-in"));
                assertTrue(impression.getComputedStyle().get("transition").contains("transform"));
            } finally {
                saves.disposeLifecycle();
            }

            Document settings = ScreenThemeDomTest.page("settings", 960, 540);
            try {
                AisysPageTheme.apply(settings, dark);
                Element tabChat = settings.getElementById("tabChat");
                assertNotNull(tabChat);
                assertTrue(tabChat.getComputedStyle().get("transition").contains("transform"));
                if (dark) {
                    Element sources = settings.getElementById("sources");
                    Element activeSelected = new Element(settings, "div");
                    activeSelected.setAttribute("class", "source active selected");
                    sources.appendChild(activeSelected);
                    assertEquals("#242a3c", activeSelected.getComputedStyle().get("background-color").toLowerCase());
                }
            } finally {
                settings.disposeLifecycle();
            }
        }
    }

    @Test
    void savesSlotSelectionUpdatesInPlaceWithoutWipingDom(@TempDir Path root) throws Exception {
        Document saves = ScreenThemeDomTest.page("saves", 960, 540);
        try {
            AisysSavesUi.localize(saves);
            CompanionSlot s1 = new CompanionSlot("s1", "Slot One", root.resolve("s1").toFile(), 1000L);
            CompanionSlot s2 = new CompanionSlot("s2", "Slot Two", root.resolve("s2").toFile(), 2000L);
            List<CompanionSlot> slots = List.of(s1, s2);

            AisysSavesUi.renderList(saves, slots, "s1", "s1");
            Element list = saves.getElementById("slots");
            List<Element> initialRows = List.copyOf(list.getChildren());
            assertEquals(2, initialRows.size());
            assertTrue(initialRows.get(0).getAttribute("class").contains("aisys-row-in"));
            assertTrue(initialRows.get(0).getAttribute("class").contains("selected"));
            assertEquals("40ms", initialRows.get(0).getInlineStylePropertyValue("animation-delay"));
            assertEquals("70ms", initialRows.get(1).getInlineStylePropertyValue("animation-delay"));

            // Selecting s2 with same slot list must update in place without rebuilding DOM nodes.
            AisysSavesUi.renderList(saves, slots, "s2", "s1");
            List<Element> afterRows = list.getChildren();
            assertEquals(2, afterRows.size());
            assertSame(initialRows.get(0), afterRows.get(0), "row 0 node must be preserved on selection change");
            assertSame(initialRows.get(1), afterRows.get(1), "row 1 node must be preserved on selection change");
            assertFalse(afterRows.get(0).getAttribute("class").contains("selected"));
            assertEquals("false", afterRows.get(0).getAttribute("aria-pressed"));
            assertTrue(afterRows.get(1).getAttribute("class").contains("selected"));
            assertEquals("true", afterRows.get(1).getAttribute("aria-pressed"));
        } finally {
            saves.disposeLifecycle();
        }
    }

    @Test
    void settingsSourceSelectionUpdatesInPlaceAndModelsStagger() throws Exception {
        Document settings = ScreenThemeDomTest.page("settings", 960, 540);
        try {
            LlmSource s1 = new LlmSource("s1", "Primary", "custom", ChatProtocol.OPENAI_CHAT, "http://a/v1");
            LlmSource s2 = new LlmSource("s2", "Standby", "custom", ChatProtocol.OPENAI_CHAT, "http://b/v1");
            s1.addModel("m1");
            s1.addModel("m2");
            List<LlmSource> sources = List.of(s1, s2);

            AisysSettingsUi.renderSourceList(settings, sources, "s1", "s1");
            Element list = settings.getElementById("sources");
            List<Element> initialRows = List.copyOf(list.getChildren());
            assertEquals(2, initialRows.size());
            assertTrue(initialRows.get(0).getAttribute("class").contains("aisys-row-in"));
            assertTrue(initialRows.get(0).getAttribute("class").contains("selected"));
            assertEquals("40ms", initialRows.get(0).getInlineStylePropertyValue("animation-delay"));
            assertEquals("70ms", initialRows.get(1).getInlineStylePropertyValue("animation-delay"));

            // Selecting s2 with same sources must update in place without rebuilding DOM nodes.
            AisysSettingsUi.renderSourceList(settings, sources, "s1", "s2");
            List<Element> afterRows = list.getChildren();
            assertEquals(2, afterRows.size());
            assertSame(initialRows.get(0), afterRows.get(0), "source 0 node must be preserved on selection change");
            assertSame(initialRows.get(1), afterRows.get(1), "source 1 node must be preserved on selection change");
            assertFalse(afterRows.get(0).getAttribute("class").contains("selected"));
            assertTrue(afterRows.get(1).getAttribute("class").contains("selected"));

            // Models list build applies aisys-row-in + capped animation-delay.
            AisysSettingsUi.renderModels(settings, s1);
            List<Element> models = settings.getElementById("models").querySelectorAll(".model");
            assertEquals(2, models.size());
            assertTrue(models.get(0).getAttribute("class").contains("aisys-row-in"));
            assertEquals("40ms", models.get(0).getInlineStylePropertyValue("animation-delay"));
            assertEquals("70ms", models.get(1).getInlineStylePropertyValue("animation-delay"));
        } finally {
            settings.disposeLifecycle();
        }
    }

    @Test
    void expandedModelEditorInputsStayWideAndRightOfLabels() throws Exception {
        for (int[] viewport : new int[][]{new int[]{640, 480}, new int[]{960, 540}}) {
            int width = viewport[0];
            int height = viewport[1];
            Document settings = ScreenThemeDomTest.page("settings", width, height);
            try {
                AisysSettingsUi.localize(settings);
                AisysSettingsUi.showTab(settings, AisysSettingsUi.Tab.CHAT);
                LlmSource s1 = new LlmSource("s1", "Primary", "custom", ChatProtocol.OPENAI_CHAT, "http://a/v1");
                s1.addModel("m1");
                AisysSettingsUi.renderSourceList(settings, List.of(s1), "s1", "s1");
                AisysSettingsUi.renderModels(settings, s1, false, "m1");
                settings.flushPendingStyleUpdates();
                Document.runWithContext(settings, () -> {
                    settings.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(settings);
                });

                List<Element> inputs = settings.querySelectorAll(".model-editor input[data-editor=\"true\"]");
                assertEquals(2, inputs.size(), "expanded model editor must render context and maxTokens inputs at " + width + "x" + height);
                Element editor = settings.querySelector(".model-editor[data-model-editor=\"m1\"]");
                assertNotNull(editor);
                List<Element> fields = editor.querySelectorAll(".field");
                assertEquals(2, fields.size());
                for (Element field : fields) {
                    Element label = field.querySelector("label");
                    Element input = field.querySelector("input[data-editor=\"true\"]");
                    assertNotNull(label);
                    assertNotNull(input);
                    var labelBox = label.getBoundingClientRect();
                    var inputBox = input.getBoundingClientRect();
                    assertTrue(inputBox.width >= 80.0f,
                            "model editor input must not collapse at " + width + "x" + height + ", got width=" + inputBox.width);
                    assertTrue(inputBox.x >= labelBox.x + labelBox.width - 0.5f,
                            "model editor input must sit to the right of its label without overlapping at "
                                    + width + "x" + height + " (label=" + labelBox.x + "+" + labelBox.width
                                    + ", input=" + inputBox.x + ")");
                }
            } finally {
                settings.disposeLifecycle();
            }
        }
    }
}
