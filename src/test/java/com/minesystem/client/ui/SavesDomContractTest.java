package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slot/persona screens read elements by id; a typo in either the HTML or a
 * constant silently breaks that control. Every id a bridge declares must exist in
 * its page, and the buttons the screens wire (which carry no constant) must too.
 */
class SavesDomContractTest {

    private static String page(String name) throws Exception {
        try (java.io.InputStream in = SavesDomContractTest.class
                .getResourceAsStream("/assets/apricityui/apricity/screens/" + name)) {
            if (in == null) throw new IllegalStateException("missing shipped page: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, Boolean> idsIn(String html) {
        Map<String, Boolean> present = new HashMap<>();
        Matcher ids = Pattern.compile("id=\"([^\"]+)\"").matcher(html);
        while (ids.find()) present.put(ids.group(1), true);
        return present;
    }

    private static String missingIds(Class<?> bridge, Map<String, Boolean> present) throws Exception {
        StringBuilder missing = new StringBuilder();
        for (Field field : bridge.getFields()) {
            if (!field.getName().endsWith("_ID") || !Modifier.isStatic(field.getModifiers())) continue;
            String id = (String) field.get(null);
            if (id == null || id.isBlank()) continue;
            if (!present.containsKey(id)) {
                missing.append(field.getName()).append(" -> #").append(id).append('\n');
            }
        }
        return missing.toString();
    }

    @Test
    void theSlotManagerPageHasEverythingTheScreenWires() throws Exception {
        Map<String, Boolean> present = idsIn(page("saves.html"));

        String missing = missingIds(AisysSavesUi.class, present);
        assertTrue(missing.isEmpty(), "ids referenced by the screen but missing from saves.html:\n" + missing);

        for (String id : new String[]{"create", "activate", "slotName", "remove", "close",
                "impression", "back", "pageTitle", AisysSavesUi.NEW_NAME_ID, "deleteHelp", "dataPath"}) {
            assertTrue(present.containsKey(id), "the slot manager page must contain #" + id);
        }
    }

    @Test
    void theProactiveFormIsInTheSettingsPage() throws Exception {
        // The unprompted-speech settings used to have a page of their own; they are a tab of the settings
        // page now, so that is the page whose ids have to match what the bridge wires. Checked against
        // settings.html deliberately - a test still reading proactive.html would be asserting about a file
        // that no longer exists, which is exactly what this one did the moment the merge happened.
        Map<String, Boolean> present = idsIn(page("settings.html"));

        String missing = missingIds(AisysProactiveUi.class, present);
        assertTrue(missing.isEmpty(), "ids missing from settings.html:\n" + missing);

        // The tab's own save and try-now live here; the title, close and error belong to the page that now
        // hosts it, and the settings contract test asserts those.
        for (String id : new String[]{"proSave", "proTryNow", "proEnabled", "proMinInterval"}) {
            assertTrue(present.containsKey(id), "the proactive tab must contain #" + id);
        }
        // And the old page is gone, so nothing can keep pointing at it.
        assertTrue(!java.nio.file.Files.exists(java.nio.file.Path.of(
                        "src", "main", "resources", "assets", "apricityui", "apricity",
                        "screens", "proactive.html")),
                "proactive.html should have been removed with the merge");
    }

    @Test
    void thePersonaChooserPageHasEverythingTheScreenWires() throws Exception {
        Map<String, Boolean> present = idsIn(page("personas.html"));

        String missing = missingIds(AisysPersonaUi.class, present);
        assertTrue(missing.isEmpty(), "ids missing from personas.html:\n" + missing);

        for (String id : new String[]{"confirm", "close", "pageTitle", "cards", "about", "voice",
                "description", "tags", "stepPersonas", "stepSaves"}) {
            assertTrue(present.containsKey(id), "the persona chooser must contain #" + id);
        }

        String css = java.nio.file.Files.readString(java.nio.file.Path.of("src", "main", "resources", "assets",
                "apricityui", "apricity", "aisys", "opus-personas.css"));
        assertTrue(css.contains(".card.selected"), "the selected card needs its own visible state");
        assertTrue(css.contains(".persona-card-visual"), "persona feedback owns one visual wrapper inside the hit box");
        assertTrue(css.contains("transition: transform 160ms ease-out"), "the visual wrapper lifts smoothly on hover");
        assertTrue(css.contains(".card.persona-card .art { align-items: flex-start; justify-content: center; }"),
                "persona art uses the reference top-cover crop alignment");
        assertTrue(css.contains("flex-wrap: wrap"), "the gallery wraps cards rather than relying on a horizontal strip");
        assertTrue(css.contains(".placeholder"), "unused catalogue positions are non-persona placeholders");
    }
}
