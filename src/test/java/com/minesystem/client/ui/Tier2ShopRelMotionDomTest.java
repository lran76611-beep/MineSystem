package com.minesystem.client.ui;

import com.minesystem.client.ClientShop;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Tier-2 motion, theme, opacity, and in-place selection contracts for
 * {@code shop.html}, {@code affinity.html}, and {@code story.html}.
 */
class Tier2ShopRelMotionDomTest {
    private static final Path AISYS_DIR = Path.of("src/main/resources/assets/apricityui/apricity/aisys");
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
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void cssContractsUseTransformOnlyTransitionsAndNoForbiddenPrimitives() throws Exception {
        for (String file : List.of("opus-shop.css", "opus-relationship.css")) {
            String css = Files.readString(AISYS_DIR.resolve(file));
            assertFalse(css.contains(":empty"), file + " must not use :empty");
            assertFalse(css.contains("filter:"), file + " must not use filter");
            assertFalse(css.contains("backdrop-filter:"), file + " must not use backdrop-filter");
            assertFalse(css.contains("inset"), file + " must not use inset shadows");

            Matcher transitions = Pattern.compile("transition\\s*:\\s*([^;]+);").matcher(css);
            int count = 0;
            while (transitions.find()) {
                count++;
                String value = transitions.group(1).toLowerCase(java.util.Locale.ROOT);
                assertTrue(value.contains("transform"), file + " transition must animate transform: " + value);
                assertFalse(value.contains("background"), file + " transition must not animate background: " + value);
                assertFalse(value.contains("color"), file + " transition must not animate color: " + value);
                assertFalse(value.contains("border"), file + " transition must not animate border: " + value);
                assertFalse(value.contains("opacity"), file + " transition must not animate opacity: " + value);
                assertFalse(value.contains("all"), file + " transition must not animate all: " + value);
            }
            assertTrue(count > 0, file + " should declare transform transitions");

            Matcher opacities = Pattern.compile("opacity\\s*:\\s*([0-9.]+)").matcher(css);
            while (opacities.find()) {
                double v = Double.parseDouble(opacities.group(1));
                assertFalse(v > 0.0 && v < 1.0, file + " must not use fractional opacity: " + v);
            }
        }
    }

    @Test
    void shopDayNightColorsZeroOpacityAndInPlaceSelection() throws Exception {
        for (boolean dark : List.of(true, false)) {
            Document doc = ScreenThemeDomTest.parsedPage("shop", 960, 540);
            try (var context = Document.withContext(doc)) {
                AisysPageTheme.apply(doc, dark);
                ClientShop.onSync(SNAPSHOT);
                AisysShopUi.View view = new AisysShopUi.View();
                AisysShopUi.render(doc, view);
                layout(doc);

                assertEquals(dark ? "#242a3c" : "#fcfbfa",
                        doc.getElementById("detail").getComputedStyle().get("background-color").toLowerCase());
                assertNoFractionalOpacity(doc, "shop-" + (dark ? "dark" : "light"));

                Element entries = doc.getElementById("entries");
                Element breadBefore = entries.querySelector("[data-entry=\"bread\"]");
                Element pickBefore = entries.querySelector("[data-entry=\"pick\"]");
                assertNotNull(breadBefore);
                assertNotNull(pickBefore);
                assertTrue(breadBefore.getClassList().contains("aisys-row-in"));
                assertFalse(breadBefore.getInlineStylePropertyValue("animation-delay").isBlank());

                view.selectedId = "pick";
                AisysShopUi.render(doc, view);
                layout(doc);
                assertSame(breadBefore, entries.querySelector("[data-entry=\"bread\"]"),
                        "shop item selection must update in place without wiping #entries");
                assertSame(pickBefore, entries.querySelector("[data-entry=\"pick\"]"),
                        "shop item selection must preserve row nodes");
                assertEquals("true", pickBefore.getAttribute("aria-selected"));
                assertEquals("false", breadBefore.getAttribute("aria-selected"));

                view.ledgerOpen = true;
                AisysShopUi.render(doc, view);
                layout(doc);
                List<Element> ledgerLines = doc.getElementById("ledgerList").querySelectorAll(".ledger-line");
                assertEquals(2, ledgerLines.size());
                assertTrue(ledgerLines.get(0).getClassList().contains("aisys-row-in"));
                assertFalse(ledgerLines.get(0).getInlineStylePropertyValue("animation-delay").isBlank());
            } finally {
                doc.disposeLifecycle();
            }
        }
    }

    @Test
    void affinityAndStoryDayNightColorsZeroOpacityAndInPlaceChapterSelection(@TempDir Path tempDir) throws Exception {
        CompanionState state = CompanionState.load(tempDir.toFile());
        Persona persona = storyPersona(state.personaId());

        for (String screen : List.of("affinity", "story")) {
            for (boolean dark : List.of(true, false)) {
                Document doc = ScreenThemeDomTest.parsedPage(screen, 960, 540);
                try (var context = Document.withContext(doc)) {
                    AisysPageTheme.apply(doc, dark);
                    AisysAffinityUi.render(doc, state, persona);
                    AisysStoryUi.render(doc, state, AisysStoryUi.INTRO_ID, persona);
                    layout(doc);

                    assertNoFractionalOpacity(doc, screen + "-" + (dark ? "dark" : "light"));

                    List<Element> dims = doc.getElementById("rows").querySelectorAll(".dimension");
                    assertFalse(dims.isEmpty());
                    assertTrue(dims.get(0).getClassList().contains("aisys-row-in"));
                    assertFalse(dims.get(0).getInlineStylePropertyValue("animation-delay").isBlank());

                    Element chapters = doc.getElementById("chapters");
                    Element introBtn = chapters.querySelector("[data-id=\"\"]");
                    Element ch1Btn = chapters.querySelector("[data-id=\"ch1\"]");
                    assertNotNull(introBtn);
                    assertNotNull(ch1Btn);
                    assertTrue(introBtn.getClassList().contains("on"));
                    assertEquals(dark ? "#242a3c" : "#fcfbfa",
                            introBtn.getComputedStyle().get("background-color").toLowerCase());
                    assertTrue(chapters.querySelector(".ch-item").getClassList().contains("aisys-row-in"));

                    AisysStoryUi.render(doc, state, "ch1", persona);
                    layout(doc);
                    assertSame(introBtn, chapters.querySelector("[data-id=\"\"]"),
                            "chapter selection must update in place without wiping #chapters");
                    assertSame(ch1Btn, chapters.querySelector("[data-id=\"ch1\"]"),
                            "chapter selection must preserve chapter button nodes");
                    assertTrue(ch1Btn.getClassList().contains("on"));
                    assertFalse(introBtn.getClassList().contains("on"));
                    assertEquals(dark ? "#242a3c" : "#fcfbfa",
                            ch1Btn.getComputedStyle().get("background-color").toLowerCase());
                    assertTrue(doc.getElementById("readerPage").getClassList().contains("aisys-row-in"));
                } finally {
                    doc.disposeLifecycle();
                }
            }
        }
    }

    private static Persona storyPersona(String id) {
        Persona persona = new Persona();
        persona.id = id;
        persona.codename = "Observer";
        persona.name = "Observer";
        persona.backstory = new Persona.Backstory();
        persona.backstory.intro = "Prologue text.";
        Persona.Chapter ch1 = new Persona.Chapter();
        ch1.id = "ch1";
        ch1.title = "Chapter 1";
        ch1.recollection = "Memory 1.";
        Persona.Chapter ch2 = new Persona.Chapter();
        ch2.id = "ch2";
        ch2.title = "Chapter 2";
        ch2.recollection = "Memory 2.";
        persona.backstory.chapters = List.of(ch1, ch2);
        return persona;
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static void assertNoFractionalOpacity(Document document, String label) {
        for (Element element : document.body.querySelectorAll("*")) {
            String inlineOpacity = element.getInlineStylePropertyValue("opacity");
            if (inlineOpacity != null && !inlineOpacity.isBlank()) {
                double v = Double.parseDouble(inlineOpacity);
                assertFalse(v > 0.0 && v < 1.0, label + " inline fractional opacity on " + element.tagName + "#" + element.getAttribute("id"));
            }
            String computed = element.getComputedStyle().get("opacity");
            if (computed != null && !computed.isBlank()) {
                double v = Double.parseDouble(computed);
                assertFalse(v > 0.0 && v < 1.0, label + " computed fractional opacity on " + element.tagName + "#" + element.getAttribute("id"));
            }
        }
    }
}
