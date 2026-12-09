package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

/**
 * The settings page's tabs, exercised on the real page.
 *
 * <p>The page is parsed from the shipped file rather than reconstructed, which is the difference that
 * matters here: the bug this caught was a wrapper element that the page has and the toggle lists did not
 * know about, so a test building its own DOM could not have seen it. Hiding only a group's elements left
 * the wrapper in the flex chain, so a switched-away tab still occupied height and the merged form looked
 * like it had not merged.
 */
class TabSwitchTest {

    private static String resource(String path) throws Exception {
        try (var in = TabSwitchTest.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing shipped resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The shipped page, parsed by AUI's own parser. */
    private static Document page() throws Exception {
        Document document = new Document("test://settings", false);
        HTML.putTemple("test/settings.html",
                resource("assets/apricityui/apricity/screens/settings.html"));
        HTML.DocumentRoot root = HTML.create(document, "test/settings.html");
        document.documentElement = root.documentElement();
        document.head = root.head();
        document.body = root.body();
        AisysPageTheme.apply(document, true);
        return document;
    }

    private static boolean hidden(Document document, String id) {
        Element element = document.getElementById(id);
        assertNotNull(element, "no element #" + id);
        return "none".equals(element.getInlineStylePropertyValue("display"));
    }

    @Test
    void eachTabShowsItsOwnFieldsAndNoOthers() throws Exception {
        Document document = page();
        // One representative element per tab, plus the wrappers the merged groups live in.
        // One element or wrapper per tab. The audio fields are asserted through their field wrappers:
        // several of the inputs are only in a group indirectly, hidden by the .field box around them, and
        // asserting the input would be asserting a mechanism the page does not use.
        String[][] perTab = {
                {"chat", "name", "models", "side"},
                {"audio", "asrApiKeyField", "ttsApiKeyField"},
                {"proactive", "proEnabled", "proMinInterval", "proOnly"},
                {"interface", "ifaceCorner", "ifaceSize", "ifaceOnly"},
        };

        for (AisysSettingsUi.Tab tab : AisysSettingsUi.Tab.values()) {
            AisysSettingsUi.showTab(document, tab);
            String own = tab.name().toLowerCase(java.util.Locale.ROOT);
            for (String[] group : perTab) {
                boolean shouldShow = group[0].equals(own);
                for (int i = 1; i < group.length; i++) {
                    assertEquals(!shouldShow, hidden(document, group[i]),
                            group[i] + " should be " + (shouldShow ? "shown" : "hidden")
                                    + " on the " + tab + " tab");
                }
            }
        }
    }

    @Test
    void theWrappersAreToggledNotJustTheirContents() throws Exception {
        // The specific failure: a wrapper left visible keeps its height and gap, so the page looks
        // unchanged even though every field inside it is hidden.
        Document document = page();
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.PROACTIVE);
        assertEquals(false, hidden(document, "proOnly"), "the proactive wrapper shows on its own tab");
        assertEquals(true, hidden(document, "ifaceOnly"), "and the interface one does not");

        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.CHAT);
        assertEquals(true, hidden(document, "proOnly"), "the proactive wrapper hides when leaving");
        assertEquals(true, hidden(document, "ifaceOnly"), "so does the interface wrapper");
    }

    @Test
    void theIdleLinesAreNeverHidden() throws Exception {
        // The status and error lines belong to the page, not to a tab: a tab that hid them would make a
        // refusal or an error invisible depending on where the player was standing.
        Document document = page();
        for (AisysSettingsUi.Tab tab : AisysSettingsUi.Tab.values()) {
            AisysSettingsUi.showTab(document, tab);
            assertEquals(false, hidden(document, "status"), "status must stay visible on " + tab);
        }
    }

    @Test
    void everyTabButtonIsPresentAndPressable() throws Exception {
        Document document = page();
        for (AisysSettingsUi.Tab tab : AisysSettingsUi.Tab.values()) {
            Element button = document.getElementById(AisysSettingsUi.tabButtonId(tab));
            assertNotNull(button, "no button for " + tab);
        }
        // The pressed look is set inline per button, so it must not throw on the real page.
        AisysSettingsUi.markActiveTab(document, AisysSettingsUi.Tab.PROACTIVE);
        Element active = document.getElementById(AisysSettingsUi.TAB_PROACTIVE_ID);
        // 0.15.84: one segmented track, the chosen tab lifted onto paper (night paper #242A3C).
        assertEquals("#242A3C", active.getInlineStylePropertyValue("background"));
        assertEquals("true", active.getAttribute("aria-pressed"));
        assertEquals("#ECEEF6", active.getInlineStylePropertyValue("color"));
        Element idle = document.getElementById(AisysSettingsUi.TAB_CHAT_ID);
        assertEquals("transparent", idle.getInlineStylePropertyValue("background"));
        assertEquals("#A3AAC2", idle.getInlineStylePropertyValue("color"));
        assertEquals("false", idle.getAttribute("aria-pressed"));
    }
    @Test
    void audioSubsectionsNavigateOnTheParsedSettingsPage() throws Exception {
        Document document = page();

        AisysSettingsUi.showAudioSection(document, "asr");
        assertEquals(false, hidden(document, "asrBaseUrlField"));
        assertEquals(true, hidden(document, "micTestField"));
        assertEquals("true", document.getElementById(AisysSettingsUi.AUDIO_NAV_ASR_ID)
                .getAttribute("aria-pressed"));

        AisysSettingsUi.showAudioSection(document, "tts");
        assertEquals(true, hidden(document, "asrBaseUrlField"));
        assertEquals("true", document.getElementById(AisysSettingsUi.AUDIO_NAV_TTS_ID)
                .getAttribute("aria-pressed"));

        AisysSettingsUi.showAudioSection(document, "input");
        assertEquals(false, hidden(document, "micTestField"));
        assertEquals("true", document.getElementById(AisysSettingsUi.AUDIO_NAV_INPUT_ID)
                .getAttribute("aria-pressed"));
    }

    @Test
    void modelDeleteConfirmationMovesToTheLatestRowOnTheParsedPage() throws Exception {
        Document document = page();
        LlmSource source = new LlmSource("s1", "source", "custom", ChatProtocol.OPENAI_CHAT, "http://x/v1");
        source.addModel("first");
        source.addModel("second");
        AisysSettingsUi.renderModels(document, source);

        AisysSettingsUi.setModelRemoveConfirmation(document, "first", true);
        Element first = findWithAttr(document.getElementById(AisysSettingsUi.MODELS_ID), "data-remove", "first");
        Element second = findWithAttr(document.getElementById(AisysSettingsUi.MODELS_ID), "data-remove", "second");
        assertNotNull(first);
        assertNotNull(second);
        assertEquals("true", first.getAttribute("data-confirm"));

        AisysSettingsUi.setModelRemoveConfirmation(document, "second", true);

        assertEquals(null, first.getAttribute("data-confirm"), "only one model can await confirmation");
        assertEquals("true", second.getAttribute("data-confirm"));
    }

    private static Element findWithAttr(Element element, String name, String value) {
        if (element == null) return null;
        if (value.equals(element.getAttribute(name))) return element;
        for (Element child : element.getChildren()) {
            Element match = findWithAttr(child, name, value);
            if (match != null) return match;
        }
        return null;
    }

    @Test
    void personaPromptVariablesAndDisclosureWorkOnTheParsedPage() throws Exception {
        Document document = page();
        AisysProactiveUi.renderPersonaPrompt(document,
                "React to {observation}; keep {mood_2} in this exact form.");

        Element toggle = document.getElementById(AisysProactiveUi.PROMPT_TOGGLE_ID);
        Element readout = document.getElementById(AisysProactiveUi.PROMPT_READOUT_ID);
        Element variable = findWithClass(readout, "pro-variable");
        assertNotNull(variable);
        assertEquals("{observation}", variable.getTextContent());
        assertEquals("false", toggle.getAttribute("aria-expanded"));
        assertEquals("none", readout.getInlineStylePropertyValue("display"));

        AisysProactiveUi.togglePrompt(document);
        assertEquals("true", toggle.getAttribute("aria-expanded"));
        assertEquals(false, "none".equals(readout.getInlineStylePropertyValue("display")));
        AisysProactiveUi.togglePrompt(document);
        assertEquals("false", toggle.getAttribute("aria-expanded"));
        assertEquals("none", readout.getInlineStylePropertyValue("display"));
    }

    private static Element findWithClass(Element element, String className) {
        if (element == null) return null;
        String classes = element.getAttribute("class");
        if (classes != null && java.util.Arrays.asList(classes.split("\\s+")).contains(className)) return element;
        for (Element child : element.getChildren()) {
            Element match = findWithClass(child, className);
            if (match != null) return match;
        }
        return null;
    }

}
