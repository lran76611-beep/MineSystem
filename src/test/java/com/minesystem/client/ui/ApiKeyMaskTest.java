package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.llm.LlmSource;
import com.minesystem.voice.VoiceSettings;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The API key stays masked unless the player explicitly clicks its reveal toggle, and edits in
 * either hidden or revealed mode persist without being overwritten on focus or toggle.
 *
 * <p>ApricityUI 1.2.7 natively masks {@code type="password"} in {@code Input.drawTextInput} using
 * {@code '*'} while keeping the real value inside the input control. That replaces the older
 * value-swapping mask (which had to reveal on focus and broke edits whenever FocusRing re-fired
 * focus on clicks inside the field).
 */
class ApiKeyMaskTest {

    private static final Path PAGE = Path.of("src", "main", "resources", "assets", "apricityui",
            "apricity", "screens", "settings.html");
    private static final Path SETTINGS_CSS = Path.of("src", "main", "resources", "assets",
            "apricityui", "apricity", "aisys", "opus-settings.css");
    private static final Path SCREEN_SRC = Path.of("src", "main", "java", "com", "minesystem",
            "client", "AisysSettingsScreen.java");

    private static String page() throws Exception {
        return Files.readString(PAGE, StandardCharsets.UTF_8);
    }

    private static Document parsedSettings() throws Exception {
        Document document = ScreenThemeDomTest.parsedPage("settings", 640);
        CSS.readCSS(Files.readString(SETTINGS_CSS, StandardCharsets.UTF_8),
                document.CSSCache, "test://opus-settings.css", new Size(640, 360));
        document.rebuildSelectorIndex();
        document.documentElement.invalidateStyle();
        AisysPageTheme.apply(document, true);
        return document;
    }

    @Test
    void aHiddenKeyIsReplacedRatherThanTrimmed() {
        String masked = AisysSettingsUi.keyDisplay("sk-abcdefghijklmnopqrstuvwxyz012345", false);

        assertFalse(masked.contains("sk-"), masked);
        assertFalse(masked.contains("vwxyz"), masked);
        assertEquals(AisysSettingsUi.MASK, masked);
        assertEquals(AisysSettingsUi.MASK.length(),
                AisysSettingsUi.keyDisplay("short", false).length());
    }

    @Test
    void revealingShowsTheKeyAsEntered() {
        String key = "sk-abcdefghijklmnopqrstuvwxyz012345";
        assertEquals(key, AisysSettingsUi.keyDisplay(key, true));
        assertEquals("password", AisysSettingsUi.keyInputType(false));
        assertEquals("text", AisysSettingsUi.keyInputType(true));
    }

    @Test
    void anEmptyKeyShowsAsEmptyEitherWay() {
        assertEquals("", AisysSettingsUi.keyDisplay(null, false));
        assertEquals("", AisysSettingsUi.keyDisplay("", false));
        assertEquals("", AisysSettingsUi.keyDisplay(null, true));
        assertEquals("", AisysSettingsUi.keyDisplay("", true));
    }

    @Test
    void thePageUsesNativePasswordInputsStyledAndPairedWithEyes() throws Exception {
        String html = page().replaceAll("(?s)<!--.*?-->", "");
        String css = Files.readString(SETTINGS_CSS, StandardCharsets.UTF_8);

        assertTrue(html.contains("input[type=\"password\"]"),
                "settings.html inline styles must match input[type=\"password\"]");
        assertTrue(css.contains(".settings-page input[type=\"password\"]"),
                "opus-settings.css must style input[type=\"password\"] identically to text inputs");

        for (String[] pair : new String[][]{
                {AisysSettingsUi.API_KEY_ID, AisysSettingsUi.KEY_EYE_ID},
                {AisysSettingsUi.ASR_API_KEY_ID, AisysSettingsUi.ASR_KEY_EYE_ID},
                {AisysSettingsUi.TTS_API_KEY_ID, AisysSettingsUi.TTS_KEY_EYE_ID}}) {
            assertTrue(html.contains("id=\"" + pair[0] + "\" type=\"password\""),
                    "key field must default to native type=\"password\": " + pair[0]);
            assertTrue(html.contains("id=\"" + pair[1] + "\""), "missing reveal button " + pair[1]);
        }
    }

    @Test
    void aMaskIsNotAnEdit() {
        assertFalse(AisysSettingsUi.keyWasEdited(AisysSettingsUi.MASK),
                "the legacy mask sentinel must not be read back as a key");
        assertTrue(AisysSettingsUi.keyWasEdited("sk-real-key"));
        assertTrue(AisysSettingsUi.keyWasEdited(""), "clearing the field is a real edit");
    }

    @Test
    void focusingOrEditingHiddenChatKeyNeverLeaksOrRevertsValue() throws Exception {
        Document document = parsedSettings();
        try {
            LlmSource source = new LlmSource("s1", "Test", "custom", "openai_chat", "https://example.test/v1");
            source.apiKey = "sk-original-secret-12345";

            AisysSettingsUi.showSource(document, source);
            Element keyField = document.getElementById(AisysSettingsUi.API_KEY_ID);
            assertNotNull(keyField);
            assertEquals("password", keyField.getAttribute("type"),
                    "hidden chat key must use native password masking");
            assertEquals("sk-original-secret-12345", keyField.getValue());
            assertFalse(AisysSettingsUi.keyRevealed(AisysSettingsUi.API_KEY_ID));

            // Focusing and re-focusing (as FocusRing does on every click inside an input) must not reveal.
            document.setFocusedElement(keyField);
            document.setFocusedElement(keyField);
            assertEquals("password", keyField.getAttribute("type"),
                    "focusing/selecting a hidden key field must never reveal plaintext");
            assertFalse(AisysSettingsUi.keyRevealed(AisysSettingsUi.API_KEY_ID));

            // Editing while hidden must be preserved across refresh and applied cleanly by applyForm.
            AuiDom.setControlValue(keyField, "sk-updated-secret-99999");
            AisysSettingsUi.refreshKeyField(document, source);
            assertEquals("password", keyField.getAttribute("type"),
                    "refreshKeyField while focused must keep hidden key masked");
            assertEquals("sk-updated-secret-99999", keyField.getValue(),
                    "refreshKeyField while focused must not clobber unsaved edits");

            // Toggling the eye mid-edit switches type without wiping the edited value.
            AisysSettingsUi.toggleKeyRevealed(document, AisysSettingsUi.API_KEY_ID, AisysSettingsUi.KEY_EYE_ID);
            assertEquals("text", keyField.getAttribute("type"));
            assertTrue(AisysSettingsUi.keyRevealed(AisysSettingsUi.API_KEY_ID));
            assertEquals("sk-updated-secret-99999", keyField.getValue());

            AisysSettingsUi.toggleKeyRevealed(document, AisysSettingsUi.API_KEY_ID, AisysSettingsUi.KEY_EYE_ID);
            assertEquals("password", keyField.getAttribute("type"));
            assertFalse(AisysSettingsUi.keyRevealed(AisysSettingsUi.API_KEY_ID));
            assertEquals("sk-updated-secret-99999", keyField.getValue());

            // applyForm saves the new key even while hidden.
            AisysSettingsUi.applyForm(document, source);
            assertEquals("sk-updated-secret-99999", source.apiKey);

            // Clearing the key while hidden also persists.
            AuiDom.setControlValue(keyField, "");
            AisysSettingsUi.applyForm(document, source);
            assertEquals("", source.apiKey);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void audioKeysStayMaskedOnFocusAndPersistEditsWhileHiddenOrRevealed(@TempDir Path tempDir) throws Exception {
        Document document = parsedSettings();
        try {
            java.io.File voiceFile = tempDir.resolve("voice.json").toFile();
            VoiceSettings settings = VoiceSettings.load(voiceFile, java.util.Map.of());
            settings.asr.apiKey = "sk-asr-old";
            settings.tts.apiKey = "sk-tts-old";

            AisysSettingsUi.showAudio(document, settings);
            Element asrField = document.getElementById(AisysSettingsUi.ASR_API_KEY_ID);
            Element ttsField = document.getElementById(AisysSettingsUi.TTS_API_KEY_ID);
            assertNotNull(asrField);
            assertNotNull(ttsField);

            assertEquals("password", asrField.getAttribute("type"));
            assertEquals("password", ttsField.getAttribute("type"));

            document.setFocusedElement(asrField);
            assertEquals("password", asrField.getAttribute("type"),
                    "focusing hidden ASR key must not reveal plaintext");
            AuiDom.setControlValue(asrField, "sk-asr-new");

            AisysSettingsUi.toggleKeyRevealed(document, AisysSettingsUi.TTS_API_KEY_ID, AisysSettingsUi.TTS_KEY_EYE_ID);
            assertEquals("text", ttsField.getAttribute("type"));
            assertEquals("password", asrField.getAttribute("type"),
                    "revealing TTS key must not reveal ASR key");
            AuiDom.setControlValue(ttsField, "sk-tts-new");

            AisysSettingsUi.applyAudio(document, settings);
            assertTrue(settings.save(), "updated audio keys must persist to voice.json");
            VoiceSettings reloaded = VoiceSettings.load(voiceFile, java.util.Map.of());
            assertEquals("sk-asr-new", reloaded.asr.apiKey);
            assertEquals("sk-tts-new", reloaded.tts.apiKey);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void settingsScreenDoesNotAttachFocusAutoRevealHandlersOnApiKeyFields() throws Exception {
        String source = Files.readString(SCREEN_SRC, StandardCharsets.UTF_8);
        assertFalse(source.contains("keyField.addEventListener(\"focus\""),
                "chat key field must not overwrite/reveal on focus");
        assertFalse(source.contains("field.addEventListener(\"focus\""),
                "audio key fields must not overwrite/reveal on focus");
    }

    @Test
    void thePlaintextDisclosureIsGone() throws Exception {
        // It explained where the key is stored and that it is not logged, which is an implementation
        // detail the player does not need in order to use the field.
        String html = page();
        assertFalse(html.contains("id=\"keyNote\""), "the chat tab's note must be gone");
        assertFalse(html.contains("id=\"audioKeyNote\""), "and the audio tab's");

        for (String lang : new String[]{"en_us", "zh_cn"}) {
            Path file = Path.of("src", "main", "resources", "assets", "minesystem",
                    "lang", lang + ".json");
            String json = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(json.contains("sources.keyNote"), lang + " still defines the note");
            assertFalse(json.contains("audio.keyNote"), lang + " still defines the audio note");
            assertFalse(json.contains("明文保存"), lang + " still says the key is stored in plaintext");
            assertFalse(json.contains("stored in plaintext"), lang + " still says so in English");
        }
    }

    @Test
    void theNotesThatRemainDoNotContradictThePage() throws Exception {
        // modelNote said the list is fetched automatically and needs no typing, which stopped being
        // true when the add-a-model row went in. A note that contradicts the controls beside it is
        // worse than no note.
        for (String lang : new String[]{"en_us", "zh_cn"}) {
            Path file = Path.of("src", "main", "resources", "assets", "minesystem",
                    "lang", lang + ".json");
            String json = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(json.contains("sources.modelNote"), lang + " must still explain the model list");
        }
    }
}