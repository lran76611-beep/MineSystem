package com.minesystem.client.ui;

import com.minesystem.llm.LlmSource;
import com.minesystem.llm.ModelInfo;
import com.minesystem.voice.TtsAdapter;
import com.google.gson.JsonParser;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.style.Text;
import net.minecraft.locale.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Native ApricityUI geometry and text regressions for the settings redesign. */
class SettingsNativeDomTest {
    private static final List<Integer> WIDTHS = List.of(360, 640, 1000);
    private static final String LANG_DIR = "src/main/resources/assets/minesystem/lang/";
    private Language previousLanguage;

    private record Box(double x, double y, double width, double height) {
        double right() { return x + width; }
        double bottom() { return y + height; }
    }

    @AfterEach
    void restoreGlobalFixtureState() {
        if (previousLanguage != null) {
            Language.inject(previousLanguage);
            previousLanguage = null;
        }
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void headerIsContained() throws Exception { matrix((d, w, l) -> assertTopbar(d, w)); }
    @Test void interfaceIsContained() throws Exception { matrix(SettingsNativeDomTest::assertInterfaceTab); }
    @Test void proactiveIsContained() throws Exception { matrix((d, w, l) -> assertProactiveTab(d, w)); }
    @Test void audioIsContained() throws Exception { matrix((d, w, l) -> assertAudioTab(d, w)); }
    @Test void apiIsContained() throws Exception { matrix((d, w, l) -> assertApiTab(d, w)); }

    @FunctionalInterface private interface Check { void run(Document d, int width, String locale); }

    private void matrix(Check check) throws Exception {
        previousLanguage = Language.getInstance();
        try {
            for (String locale : List.of("en_us", "zh_cn")) {
                installLanguage(locale);
                for (int width : WIDTHS) {
                    Document document = ScreenThemeDomTest.page("settings", width, 720);
                    try {
                        try (var context = Document.withContext(document)) {
                            localize(document);
                            check.run(document, width, locale);
                        }
                    } finally {
                        document.disposeLifecycle();
                    }
                }
            }
        } finally {
            Language.inject(previousLanguage);
            previousLanguage = null;
            Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    private static void installLanguage(String locale) throws Exception {
        var translations = JsonParser.parseString(Files.readString(Path.of(LANG_DIR + locale + ".json")))
                .getAsJsonObject();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(
                    net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(
                        text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
    }

    private static void localize(Document document) {
        AisysSettingsUi.localize(document);
        AisysSettingsUi.localizeAudio(document);
        AisysProactiveUi.localize(document);
    }

    private static void layout(Document document) {
        document.flushPendingStyleUpdates();
        Document.runWithContext(document, () -> {
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        });
    }

    private static Box box(Element element) {
        var rect = element.getBoundingClientRect();
        return new Box(rect.x, rect.y, rect.width, rect.height);
    }

    private static Element id(Document document, String id) {
        Element element = document.getElementById(id);
        assertNotNull(element, "settings DOM id #" + id);
        return element;
    }

    private static void assertPositive(Element element, String label) {
        Box rect = box(element);
        assertTrue(rect.width > 0 && rect.height > 0, label + " has no native area: " + rect);
    }

    private static void assertContained(Element parent, Element child, String label) {
        Box outer = box(parent), inner = box(child);
        assertTrue(inner.x >= outer.x - 1 && inner.y >= outer.y - 1
                        && inner.right() <= outer.right() + 1 && inner.bottom() <= outer.bottom() + 1,
                label + " escapes its parent: parent=" + outer + ", child=" + inner);
    }

    private static void assertNoOverlap(Element first, Element second, String label) {
        Box a = box(first), b = box(second);
        boolean separated = a.right() <= b.x + 1 || b.right() <= a.x + 1
                || a.bottom() <= b.y + 1 || b.bottom() <= a.y + 1;
        assertTrue(separated, label + " overlap: " + a + " / " + b);
    }

    private static void assertTextFits(Element element, String label) {
        String content = element.getTextContent();
        assertNotNull(content, label + " text");
        assertFalse(content.isBlank(), label + " must have visible text");
        Box rect = box(element);
        assertTrue(rect.width > 0 && rect.height > 0, label + " text has no native box: " + rect);
        Text text = Text.of(element);
        assertNotNull(text.content, label + " is measurable by ApricityUI");
        var wrapped = Text.wrap(element, text);
        assertTrue(wrapped.width() <= rect.width + 1,
                label + " text width exceeds its native box: " + wrapped.width() + " / " + rect.width);
        assertTrue(wrapped.lines().size() * text.lineHeight <= rect.height + 1,
                label + " wrapped text exceeds its native box: lines=" + wrapped.lines().size() + ", rect=" + rect);
    }

    private static void assertNoLayout(Element element, String label) {
        Box rect = box(element);
        assertTrue(rect.width <= 0.01 && rect.height <= 0.01,
                label + " must be hidden without consuming layout space: " + rect);
    }

    private static void assertTopbar(Document document, int width) {
        Element bar = document.body.querySelector(".bar");
        assertNotNull(bar);
        Element title = id(document, "pageTitle");
        Element tabs = id(document, "tabs");
        Element status = id(document, "status");
        Element close = id(document, "close");
        layout(document);
        assertPositive(bar, "topbar at " + width);
        for (Element item : List.of(title, tabs, status, close)) {
            assertPositive(item, "topbar item at " + width);
            assertContained(bar, item, "topbar item at " + width);
        }
        assertTrue(box(status).height > 0, "save status is not collapsed by :empty at " + width);
        assertTextFits(title, "settings title at " + width);
        assertTextFits(status, "save status at " + width);
        assertTextFits(close, "close button at " + width);
        for (String tabId : List.of("tabChat", "tabAudio", "tabProactive", "tabInterface")) {
            Element tab = id(document, tabId);
            assertPositive(tab, tabId + " at " + width);
            assertContained(tabs, tab, tabId + " at " + width);
            assertTextFits(tab, tabId + " label at " + width);
        }
        List<Element> chrome = List.of(title, tabs, status, close);
        for (int i = 0; i < chrome.size(); i++) {
            for (int j = i + 1; j < chrome.size(); j++)
                assertNoOverlap(chrome.get(i), chrome.get(j), "topbar at " + width);
        }
    }

    private static void assertInterfaceTab(Document document, int width, String locale) {
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.INTERFACE);
        AisysSettingsUi.fillCorners(document);
        AisysSettingsUi.setValue(document, AisysSettingsUi.IFACE_SPEED_ID, "8");
        AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_MODE_ID, "subtitle");
        AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_PIN_SIDE_ID, "left");
        layout(document);

        Element stage = id(document, "hudStage"), main = id(document, "ifaceOnly");
        assertPositive(stage, "interface overview sidebar at " + width);
        assertPositive(main, "interface main panel at " + width);
        assertNoOverlap(stage, main, "interface columns at " + width);
        assertTrue(box(stage).width <= 341, "interface overview sidebar exceeds 340px at " + width + ": " + box(stage));
        // The presentation choice is retired and hidden; only the window side is a segmented track now.
        for (String groupId : List.of("ifaceModeGroup", "ifaceSpeedGroup", "ifaceBubbleGroup")) {
            Element group = id(document, groupId);
            assertEquals("none", group.getInlineStylePropertyValue("display"), groupId + " remains retired");
            assertNoLayout(group, groupId + " at " + width);
        }
        // AUI retains descendant rectangles under display:none; the ancestor removes the whole
        // subtree from layout/paint/hit testing. Exercise that gate instead of stale cached boxes.
        for (String controlId : List.of("ifaceModeSeg", "ifaceSpeedDown", "ifaceSpeed", "ifaceSpeedUp",
                "ifaceCorner", "ifaceSize", "ifaceBubbleSeconds", "ifacePreviewChars")) {
            Element control = id(document, controlId);
            assertFalse(com.sighs.apricityui.style.Interaction.isDisplayed(control), controlId + " is not displayed");
            var actions = new java.util.concurrent.atomic.AtomicInteger();
            control.addEventListener("click", ignored -> actions.incrementAndGet());
            com.sighs.apricityui.event.Event.tiggerEvent(new com.sighs.apricityui.event.Event(control, "click"));
            assertEquals(0, actions.get(), controlId + " cannot receive hidden clicks");
        }
        for (String[] segment : new String[][]{{"ifacePinSeg", "ifacePinLeft", "ifacePinRight"}}) {
            Element track = id(document, segment[0]);
            Element a = id(document, segment[1]), b = id(document, segment[2]);
            assertContained(track, a, segment[0] + " first option at " + width);
            assertContained(track, b, segment[0] + " second option at " + width);
            assertTrue(Math.abs(box(a).y - box(b).y) <= 1,
                    segment[0] + " options must share one row at " + width + ": " + box(a) + " / " + box(b));
            assertNoOverlap(a, b, segment[0] + " at " + width);
        }
        assertNoLayout(id(document, "ifaceMode"), "hidden interface mode select at " + width);
        assertNoLayout(id(document, "ifacePinSide"), "hidden interface pin select at " + width);
        assertNoLayout(id(document, "ifaceUiScale"), "hidden interface ui scale select at " + width);
        assertNoLayout(id(document, "ifaceSave"), "hidden interface save button at " + width);
        Element scaleTrack = id(document, "ifaceUiScaleSeg");
        assertPositive(scaleTrack, "interface ui scale segmented track at " + width);
        for (String btnId : List.of("ifaceScaleSmall", "ifaceScaleAuto", "ifaceScaleLarge", "ifaceScaleXLarge")) {
            Element btn = id(document, btnId);
            assertPositive(btn, btnId + " at " + width);
            assertContained(scaleTrack, btn, btnId + " inside scale track at " + width);
        }

        String reply = "en_us".equals(locale) ? "Synthetic preview, second line." : "合成预览文字，第二行。";
        SettingsHudPreview.frame(document, "synthetic.png", reply, "bottom_right", 80, 80, 0,
                "subtitle", 8, "left", 1000);
        layout(document);
        Element preview = id(document, "hudPreview");
        Element bubble = id(document, "hudPreviewBubble");
        Element hotbar = document.body.querySelector(".mock-hotbar");
        Element ground = document.body.querySelector(".mock-ground");
        assertNotNull(hotbar);
        assertNotNull(ground);
        assertPositive(bubble, "subtitle preview at " + width);
        assertPositive(hotbar, "mock hotbar at " + width);
        assertContained(preview, bubble, "subtitle bubble at " + width);
        assertContained(preview, hotbar, "mock hotbar at " + width);
        assertTrue(box(bubble).bottom() <= box(hotbar).y + 1,
                "subtitle bubble must sit above the mock hotbar at " + width + ": " + box(bubble) + " / " + box(hotbar));
        assertNoOverlap(bubble, hotbar, "subtitle bubble / hotbar at " + width);
        assertEquals("relative", bubble.getComputedStyle().get("position"));
        assertEquals("1", bubble.getComputedStyle().get("z-index"), "reply paints above the ground at " + width);
        assertEquals("absolute", ground.getComputedStyle().get("position"));
        assertTextFits(bubble, "subtitle preview text at " + width);
    }

    private static void assertProactiveTab(Document document, int width) {
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.PROACTIVE);
        AisysProactiveUi.renderPersonaPrompt(document, "Synthetic rule: {player} may speak.\nA second line.");
        for (String[] pair : AisysProactiveUi.SWITCHES) id(document, pair[1]).setChecked(false);
        AisysSettingsUi.setValue(document, AisysProactiveUi.SILENCE_ID, "120");
        AisysSettingsUi.setValue(document, AisysProactiveUi.ENV_COOLDOWN_ID, "300");
        AisysProactiveUi.paint(document);
        layout(document);

        String[][] triggerSwitches = {
                {"proEnabledSwitch", "proOnly"},
                {"proTrigJournalSwitch", "proTrigJournalCard"},
                {"proTrigSilenceSwitch", "proTrigSilenceCard"},
                {"proTrigBackSwitch", "proTrigBackCard"},
                {"proTrigEnvironmentSwitch", "proTrigEnvironmentCard"},
                {"proTrigFirstSwitch", "proTrigFirstCard"}
        };
        for (String[] entry : triggerSwitches) {
            Element card = id(document, entry[1]), button = id(document, entry[0]);
            Element knob = button.querySelector(".knob");
            assertNotNull(knob, entry[0] + " knob");
            id(document, AisysProactiveUi.checkboxFor(entry[0])).setChecked(false);
            AisysProactiveUi.paint(document);
            layout(document);
            Box offTrack = box(button), offKnob = box(knob);
            assertPositive(button, entry[0] + " off switch at " + width);
            assertPositive(knob, entry[0] + " off knob at " + width);
            assertContained(button, knob, entry[0] + " off knob stays on its track at " + width);
            assertContained(card, button, entry[0] + " off switch at " + width);
            assertTrue(offTrack.right() <= box(card).right() + 1, entry[0] + " exceeds card right edge at " + width);
            assertTrue(offKnob.x <= offTrack.x + 5, entry[0] + " off knob is not at the left end: " + offKnob + " / " + offTrack);

            id(document, AisysProactiveUi.checkboxFor(entry[0])).setChecked(true);
            AisysProactiveUi.paint(document);
            layout(document);
            Box onTrack = box(button), onKnob = box(knob);
            assertContained(button, knob, entry[0] + " on knob stays on its track at " + width);
            assertContained(card, button, entry[0] + " on switch at " + width);
            assertTrue(onTrack.right() <= box(card).right() + 1, entry[0] + " exceeds card right edge at " + width);
            assertTrue(onKnob.right() >= onTrack.right() - 5,
                    entry[0] + " on knob is not at the right end: " + onKnob + " / " + onTrack);
            assertTrue(onKnob.x > offKnob.x, entry[0] + " knob did not travel from off to on");
        }

        Element enabledSwitch = id(document, "proEnabledSwitch");
        Element titleRow = document.body.querySelector(".pro-title-row");
        assertNotNull(titleRow);
        assertContained(titleRow, enabledSwitch, "overall proactive switch at " + width);
        Element silenceCard = id(document, "proTrigSilenceCard");
        Element envCard = id(document, "proTrigEnvironmentCard");
        Element silence = id(document, "proSilenceGroup"), environment = id(document, "proEnvGroup");
        assertContained(silenceCard, silence, "nested silence fields at " + width);
        assertContained(envCard, environment, "nested environment fields at " + width);
        assertContained(silence, id(document, "proSilenceSeconds"), "nested silence input at " + width);
        assertContained(environment, id(document, "proEnvCooldown"), "nested environment input at " + width);
        for (String[] item : new String[][]{{"proTrigJournalCard", "proTrigJournalSub"},
                {"proTrigSilenceCard", "proTrigSilenceSub"}, {"proTrigBackCard", "proTrigBackSub"},
                {"proTrigEnvironmentCard", "proTrigEnvironmentSub"}, {"proTrigFirstCard", "proTrigFirstSub"}}) {
            Element card = id(document, item[0]), description = id(document, item[1]);
            assertContained(card, description, item[1] + " wrapped description at " + width);
            assertTextFits(description, item[1] + " at " + width);
        }
        for (Element wrapper : document.body.querySelectorAll(".ctl.seg-source"))
            assertNoLayout(wrapper, "hidden proactive checkbox wrapper at " + width);

        Element chevron = id(document, AisysProactiveUi.PROMPT_CHEVRON_ID);
        AisysProactiveUi.renderPersonaPrompt(document, "Synthetic rule: {player} may speak.");
        layout(document);
        assertChevronPainted(chevron, "closed proactive prompt chevron at " + width);
        assertEquals("rotate(-45deg)", chevron.getInlineStylePropertyValue("transform"));
        AisysProactiveUi.togglePrompt(document);
        layout(document);
        assertChevronPainted(chevron, "open proactive prompt chevron at " + width);
        assertEquals("rotate(45deg)", chevron.getInlineStylePropertyValue("transform"));
        AisysProactiveUi.togglePrompt(document);
        layout(document);
        assertEquals("rotate(-45deg)", chevron.getInlineStylePropertyValue("transform"));
    }

    private static void assertAudioTab(Document document, int width) {
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.AUDIO);
        AisysSettingsUi.setValue(document, AisysSettingsUi.ENERGY_THRESHOLD_ID, "500");
        AisysSettingsUi.paintAudio(document);
        layout(document);
        Element params = id(document, "inputParams");
        Element[] paramFields = {id(document, "energyField"), id(document, "silenceField"),
                id(document, "minSpeechField"), id(document, "preRollField"), id(document, "micSecondsField")};
        for (Element field : paramFields) assertContained(params, field, "audio parameter at " + width);
        for (String textId : List.of("energyHelp", "silenceHelp", "minSpeechHelp", "preRollHelp", "micSecondsHelp"))
            assertTextFits(id(document, textId), textId + " at " + width);
        if (width == 1000) {
            assertTrue(Math.abs(box(paramFields[0]).y - box(paramFields[1]).y) <= 1
                            && Math.abs(box(paramFields[1]).y - box(paramFields[2]).y) <= 1,
                    "wide audio parameters must start in a three-column row: " + box(paramFields[0]) + " / "
                            + box(paramFields[1]) + " / " + box(paramFields[2]));
        }

        Element meter = id(document, "micMeterField");
        Element track = meter.querySelector(".meter-track"), threshold = id(document, "micThreshold");
        assertNotNull(track);
        Box trackBox = box(track), thresholdBox = box(threshold);
        assertPositive(track, "microphone meter at " + width);
        assertContained(meter, threshold, "microphone threshold at " + width);
        double expectedCenter = trackBox.x + trackBox.width * (AisysSettingsUi.thresholdPercent(500) / 100.0);
        assertEquals(expectedCenter, thresholdBox.x + thresholdBox.width / 2.0, 2.0,
                "threshold position matches the production percentage at " + width);
        assertEquals(AisysSettingsUi.thresholdPercent(500) + "%", threshold.getInlineStylePropertyValue("left"));

        String[] inputFields = {"inputHead", "inputModeRow", "inputModeNote", "micBox", "micTestField",
                "micMeterField", "micMeterStatus", "micSensRow", "micSensSeg", "micSensQuiet", "micSensNormal",
                "micSensNoisy", "voiceEnabledField", "listenAlwaysOnField", "inputParams",
                "micSecondsField", "silenceField", "minSpeechField", "energyField", "preRollField"};
        String[] asrFields = {"asrHead", "asrPresetField", "asrPresetNote", "asrBaseUrlField", "asrApiKeyField",
                "asrKeyEye", "asrReuseKey", "asrModelField", "asrModelPickerField", "asrLanguageField",
                "asrTestRow", "asrTest", "asrTestStatus"};
        String[] ttsFields = {"ttsHead", "ttsEnabledField", "ttsAdapterField", "adapterNote", "ttsBaseUrlField",
                "ttsApiKeyField", "ttsKeyEye", "ttsReuseKey", "ttsModelField", "ttsModelPickerField", "ttsVoiceField",
                "voicePickerField", "ttsControlField", "ttsFormatField", "ttsVolumeField", "refBox", "refHead",
                "refPersonaNote", "ttsRefPathField", "ttsRefTextField", "ttsCloneNameField", "cloneRow",
                "ttsPreviewRow", "ttsPreviewStatus"};
        for (String section : List.of("input", "asr", "tts")) {
            AisysSettingsUi.showAudioSection(document, section);
            layout(document);
            String activeHead = switch (section) {
                case "input" -> "inputHead";
                case "asr" -> "asrHead";
                default -> "ttsHead";
            };
            assertPositive(id(document, activeHead), "selected " + section + " section at " + width);
            assertNotEquals("none", id(document, "audioError").getInlineStylePropertyValue("display"),
                    "shared audio error slot stays available on " + section + " at " + width);
            for (String field : inputFields)
                if (!section.equals("input")) assertNoLayout(id(document, field), section + " hides input field " + field + " at " + width);
            for (String field : asrFields)
                if (!section.equals("asr")) assertNoLayout(id(document, field), section + " hides ASR field " + field + " at " + width);
            for (String field : ttsFields)
                if (!section.equals("tts")) assertNoLayout(id(document, field), section + " hides TTS field " + field + " at " + width);
        }
        assertNoLayout(id(document, "asrModelPickerField"), "unpopulated ASR picker at " + width);
        TtsAdapter withoutReferences = new TtsAdapter();
        withoutReferences.id = "synthetic-no-reference";
        withoutReferences.name = "Synthetic adapter";
        AisysSettingsUi.setAdapterFields(document, withoutReferences);
        layout(document);
        Element referenceBox = id(document, "refBox");
        assertNoLayout(referenceBox, "reference audio box for an adapter without ref support at " + width);
    }

    private static void assertApiTab(Document document, int width) {
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.CHAT);
        LlmSource source = new LlmSource("synthetic-source", "Synthetic source", "custom",
                "openai-chat", "https://synthetic.invalid/v1");
        source.currentModel = "synthetic-model";
        ModelInfo model = source.addModel(source.currentModel);
        model.name = "Model One";
        model.contextLength = 131_072;
        model.supportsTools = true;
        AisysSettingsUi.updateSourceActions(document, source, source.id);
        // The full screen populates the selected-source heading from its edited source before measuring it.
        id(document, "sourceTitle").setTextContent(source.name);
        AisysSettingsUi.renderModels(document, source, false, source.currentModel);
        layout(document);

        assertEquals(source.name, id(document, "sourceTitle").getTextContent(),
                "synthetic selected-source title at " + width);
        Element heading = id(document, "sourceHeading");
        Element activate = id(document, "activate");
        List<Element> headingItems = List.of(id(document, "sourceTitle"), id(document, "sourceState"),
                id(document, "toggle"), id(document, "toggleLabel"), activate);
        for (Element item : headingItems) {
            assertPositive(item, "API #" + item.getAttribute("id") + " at " + width);
            assertContained(heading, item, "API source title/action at " + width);
        }
        for (int i = 0; i < headingItems.size(); i++) {
            Element item = headingItems.get(i);
            if (item != id(document, "toggle")) assertTextFits(item, "API header item at " + width);
            for (int j = i + 1; j < headingItems.size(); j++)
                assertNoOverlap(item, headingItems.get(j), "API title/action row at " + width);
        }
        assertFalse(activate.hasAttribute("disabled"), "the current source action stays present and enabled at " + width);
        assertEquals("0.6", activate.getInlineStylePropertyValue("opacity"),
                "the production current-source state is muted, not hidden or disabled at " + width);
        Element row = id(document, "models").querySelector(".model");
        assertNotNull(row, "synthetic model row");
        assertPositive(row, "model row at " + width);
        Element contextBadge = row.querySelector(".mc-ctx");
        Element toolsBadge = row.querySelector(".mc-ctx.tools");
        Element expand = row.querySelector("button[data-expand]");
        Element remove = row.querySelector("button[data-remove]");
        assertNotNull(contextBadge);
        assertNotNull(toolsBadge);
        assertNotNull(expand);
        assertNotNull(remove);
        for (Element child : List.of(contextBadge, toolsBadge, expand, remove)) {
            assertPositive(child, "model badge/action at " + width);
            assertContained(row, child, "model badge/action at " + width);
        }
        assertTextFits(contextBadge, "model context badge at " + width);
        assertTextFits(toolsBadge, "model tools badge at " + width);
        assertNoOverlap(contextBadge, toolsBadge, "model badges at " + width);
        assertNoOverlap(toolsBadge, expand, "model tools badge / expand action at " + width);
        assertNoOverlap(expand, remove, "model actions at " + width);
        Element modelChevron = expand.querySelector(".chev");
        assertNotNull(modelChevron);
        assertChevronPainted(modelChevron, "model expansion chevron at " + width);
        assertEquals("rotate(-135deg)", modelChevron.getInlineStylePropertyValue("transform"));

        AisysSettingsUi.setRemoveConfirmation(id(document, "remove"), true);
        AisysSettingsUi.setModelRemoveConfirmation(document, source.currentModel, true);
        layout(document);
        assertConfirmPainted(id(document, "remove"), "source deletion confirmation at " + width);
        assertConfirmPainted(remove, "model deletion confirmation at " + width);
        assertNoLayout(id(document, "selectedModelFields"), "superseded selected-model fields at " + width);
    }

    private static void assertChevronPainted(Element chevron, String label) {
        assertPositive(chevron, label);
        var box = com.sighs.apricityui.layout.Box.of(chevron);
        for (String side : List.of("right", "bottom")) {
            var border = box.getBorderSide(side);
            assertTrue(border.size() > 0, label + " has a positive " + side + " edge");
            assertTrue((border.color().getValue() >>> 24) > 0, label + " has a visible " + side + " edge");
            assertEquals("solid", border.type(), label + " draws a real " + side + " edge");
        }
    }


    private static void assertConfirmPainted(Element button, String label) {
        assertEquals("#8E2F3A", normalizedColor(button.getComputedStyle().get("background-color")),
                label + " is red");
        assertEquals("#FFFFFF", normalizedColor(button.getComputedStyle().get("color")),
                label + " uses white text");
    }

    private static String normalizedColor(String color) {
        assertNotNull(color);
        String normalized = color.trim().toUpperCase(java.util.Locale.ROOT);
        if (normalized.matches("#[0-9A-F]{3}"))
            return "#" + normalized.charAt(1) + normalized.charAt(1) + normalized.charAt(2)
                    + normalized.charAt(2) + normalized.charAt(3) + normalized.charAt(3);
        return normalized;
    }

    @Test
    void ultrawideCapsAppWidthAndCentersCleanly() throws Exception {
        Document document = ScreenThemeDomTest.page("settings", 1600, 600);
        try {
            AisysSettingsUi.localize(document);
            AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.INTERFACE);
            AisysSettingsUi.paintInterfaceChoices(document);
            layout(document);
            Element app = document.body.querySelector(".app");
            assertNotNull(app);
            var appBox = box(app);
            assertTrue(appBox.width <= 1321, "ultrawide .app width capped at 1320px: " + appBox);
            assertTrue(appBox.width >= 1318, "ultrawide .app uses full 1320px budget: " + appBox);
            double center = appBox.x + appBox.width * 0.5;
            assertTrue(Math.abs(center - 800.0) <= 2.0,
                    "ultrawide .app stays centered in 1600px viewport: " + appBox);
        } finally {
            document.disposeLifecycle();
        }
    }
}

