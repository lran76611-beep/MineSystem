package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.nio.file.Files;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The screen reads elements by id; a typo in either the HTML or a constant
 * silently breaks that control. Every {@code *_ID} constant in
 * {@link AisysSettingsUi} must exist as {@code id="..."} in settings.html.
 */
class SettingsDomContractTest {

    @Test
    void everyIdConstantExistsInThePage() throws Exception {
        String html = new String(getClass()
                .getResourceAsStream("/assets/apricityui/apricity/screens/settings.html")
                .readAllBytes(), StandardCharsets.UTF_8);

        Map<String, Boolean> present = new HashMap<>();
        Matcher ids = Pattern.compile("id=\"([^\"]+)\"").matcher(html);
        while (ids.find()) present.put(ids.group(1), true);

        StringBuilder missing = new StringBuilder();
        for (Field field : AisysSettingsUi.class.getFields()) {
            String name = field.getName();
            if (!name.endsWith("_ID") || !Modifier.isStatic(field.getModifiers())) continue;
            String id = (String) field.get(null);
            if (id == null || id.isBlank()) continue;
            if (!present.containsKey(id)) missing.append(name).append(" -> #").append(id).append('\n');
        }
        assertTrue(missing.isEmpty(), "ids referenced by the screen but missing from settings.html:\n" + missing);

        // Both toggle lists must resolve, so the tab switcher can never half-switch.
        int hiddenAudio = 0;
        for (String id : AisysSettingsUi.AUDIO_ONLY_IDS) {
            if (!html.contains("id=\"" + id + "\"")) missing.append("audio:").append(id).append('\n');
            else hiddenAudio++;
        }
        for (String id : AisysSettingsUi.CHAT_ONLY_IDS) {
            if (!html.contains("id=\"" + id + "\"")) missing.append("chat:").append(id).append('\n');
        }
        assertTrue(missing.isEmpty(), "toggle-list ids missing from settings.html:\n" + missing);
        assertTrue(hiddenAudio == AisysSettingsUi.AUDIO_ONLY_IDS.length, "audio ids incomplete");
    }

    @Test
    void everyCheckboxIsWrappedInAControlSpan() throws Exception {
        // The page has `input, select { width: 100% }`, so a bare checkbox fills its row and pushes its
        // own label out of the column - which is exactly what shipped: a player saw an empty unlabelled
        // box and no text, because the text was painted outside the clipped column. Every other
        // checkbox was wrapped, which is why only this one broke.
        String html = new String(getClass()
                .getResourceAsStream("/assets/apricityui/apricity/screens/settings.html")
                .readAllBytes(), StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "");

        java.util.regex.Matcher boxes = java.util.regex.Pattern
                .compile("<input[^>]*type=\"checkbox\"[^>]*>").matcher(html);
        int found = 0;
        StringBuilder bare = new StringBuilder();
        while (boxes.find()) {
            found++;
            // Wrapped means the input's line begins with the span that gives it a size.
            int lineStart = html.lastIndexOf('\n', boxes.start()) + 1;
            String prefix = html.substring(lineStart, boxes.start());
            if (!prefix.contains("class=\"ctl\"") && !prefix.contains("class=\"ctl ")) {
                bare.append(boxes.group()).append('\n');
            }
        }
        assertTrue(found > 0, "the page must still have checkboxes");
        assertTrue(bare.isEmpty(),
                "a bare checkbox picks up width:100% and loses its label:\n" + bare);
    }
    @Test
    void firstActivationExposesAnApiGateBeforePersonaSelection() throws Exception {
        String html = new String(getClass()
                .getResourceAsStream("/assets/apricityui/apricity/screens/settings.html")
                .readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(html.contains("id=\"activationNote\""),
                "first activation needs a visible connectivity condition");

        String screen = Files.readString(
                java.nio.file.Path.of("src/main/java/com/minesystem/client/AisysSettingsScreen.java"),
                StandardCharsets.UTF_8);
        int verifyStart = screen.indexOf("private void verifyActivation");
        assertTrue(verifyStart >= 0, "settings screen must own the first-use API check");
        String verify = screen.substring(verifyStart);
        int fetch = verify.indexOf("ModelCatalog.fetch(checkedSpec)");
        int failureGate = verify.indexOf("if (outcome == null || !outcome.isOk())");
        int activate = verify.indexOf("sources.setActive(target.id)");
        int persona = verify.indexOf("AisysPersonaScreen.openAfterApiVerification()");
        assertTrue(fetch >= 0 && fetch < failureGate && failureGate < activate && activate < persona,
                "only a successful API check may enable/select its source and continue to personas");
        assertTrue(verify.contains("target.enabled = true;"),
                "the verified source must be usable by the runtime");
        assertTrue(screen.contains("this(AisysMod.companion() == null || !AisysMod.companion().isActivated())"),
                "ordinary settings entry must also offer activation for an inactive world");
        int button = screen.indexOf("Element continueActivation =");
        int handler = screen.indexOf("continueActivation.addEventListener(\"click\"", button);
        int verifyCall = screen.indexOf("verifyActivation(document, sources);", handler);
        assertTrue(button >= 0 && handler > button && verifyCall > handler,
                "the dedicated visible button must start the API gate");
        assertTrue(verify.contains("!checkedSpec.equals(target.toSpec())"));
        assertTrue(verify.contains("!java.util.Objects.equals(worldKey, binding.boundWorldKey())"));
        assertTrue(!verify.contains("slots.create(") && !verify.contains("context.activate("),
                "API verification must not create or activate a companion slot");

        String personaScreen = Files.readString(
                java.nio.file.Path.of("src/main/java/com/minesystem/client/AisysPersonaScreen.java"),
                StandardCharsets.UTF_8);
        assertTrue(personaScreen.contains("if (context == null || !context.isActivated())")
                        && personaScreen.contains("AisysFirstLinkScreen.open();"),
                "new users must be routed through the terminal's first-link page, which owns the API check");
        assertTrue(personaScreen.contains("openAfterApiVerification();"),
                "activated users must retain the direct persona-management path");
    }
}
