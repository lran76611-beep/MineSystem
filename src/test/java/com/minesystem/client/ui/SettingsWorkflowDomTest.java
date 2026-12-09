package com.minesystem.client.ui;

import com.sighs.apricityui.event.Event;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SettingsWorkflowDomTest {
    @AfterEach void resetViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    private static Document page(int width) throws Exception {
        Document document = ScreenThemeDomTest.parsedPage("settings", width);
        CSS.readCSS(Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-settings.css")),
                document.CSSCache, "test://opus-settings.css", new Size(width, 360));
        document.rebuildSelectorIndex();
        document.documentElement.invalidateStyle();
        AisysPageTheme.apply(document, true);
        return document;
    }

    @Test void tabSpecificColumnsSurviveRealTemplateNormalizationAndKeepInputNodes() throws Exception {
        Document document = page(640);
        Element input = document.getElementById("asrBaseUrl");
        input.setValue("  http://unfinished.test/v1  ");
        Element body = document.getElementById("chatDetail").parentElement;
        for (String id : List.of("side", "chatDetail", "audioSide", "audioDetail", "proSide", "proOnly", "hudStage", "ifaceOnly")) {
            assertSame(body, document.getElementById(id).parentElement, id + " is a direct bounded peer");
        }
        assertEquals("column", document.getElementById("audioNav").getComputedStyle().get("flex-direction"));
        for (var tab : AisysSettingsUi.Tab.values()) AisysSettingsUi.showTab(document, tab);
        assertSame(input, document.getElementById("asrBaseUrl"));
        assertEquals("  http://unfinished.test/v1  ", input.getValue());
        document.disposeLifecycle();
    }

    @Test void hiddenTabAndHiddenAudioSubsectionCannotRunTargetHandlers() throws Exception {
        Document document = page(640);
        AtomicInteger actions = new AtomicInteger();
        Element target = document.getElementById("refBrowse");
        target.addEventListener("click", ignored -> actions.incrementAndGet());
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.CHAT);
        Event.tiggerEvent(new Event(target, "click"));
        assertEquals(0, actions.get());
        AisysSettingsUi.showTab(document, AisysSettingsUi.Tab.AUDIO);
        AisysSettingsUi.showAudioSection(document, "input");
        Event.tiggerEvent(new Event(target, "click"));
        assertEquals(0, actions.get());
        AisysSettingsUi.showAudioSection(document, "tts");
        document.getElementById("ttsRefPathField").removeInlineStyleProperty("display");
        Event.tiggerEvent(new Event(target, "click"));
        assertEquals(1, actions.get(), "visible controls remain usable");
        document.disposeLifecycle();
    }

    @Test void everyTabHasTwoNonOverlappingPanesAndLayoutSettlesAtSmallAndWideSizes() {
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            for (int width : List.of(360, 640, 1000)) {
                Document document = page(width);
                String[][] peers = {{"side", "chatDetail"}, {"audioSide", "audioDetail"},
                        {"proSide", "proOnly"}, {"hudStage", "ifaceOnly"}};
                try (var context = Document.withContext(document)) {
                    for (var tab : AisysSettingsUi.Tab.values()) {
                        AisysSettingsUi.showTab(document, tab);
                        if (tab == AisysSettingsUi.Tab.AUDIO) AisysSettingsUi.showAudioSection(document, "input");
                        document.flushPendingStyleUpdates();
                        var left = document.getElementById(peers[tab.ordinal()][0]).getBoundingClientRect();
                        var right = document.getElementById(peers[tab.ordinal()][1]).getBoundingClientRect();
                        assertTrue(left.width > 0 && left.height > 0, tab + " left " + left);
                        assertTrue(right.width > 0 && right.height > 0, tab + " right " + right);
                        if (width <= 520)
                            assertTrue(right.y >= left.bottom - 1, width + " " + tab + " stacked panes overlap");
                        else assertTrue(right.x >= left.right - 1, width + " " + tab + " columns overlap");
                        assertTrue(right.right <= width + 1, width + " " + tab + " overflows viewport: " + right.right);
                    }
                }
                document.disposeLifecycle();
            }
        });
    }

    @Test void localPreviewCountsDownReplaysAndKeepsZeroSecondsWithoutRewritingStableContent() throws Exception {
        Document document = page(640);
        assertTrue(SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "bottom_right", 80, 2, 2, 1000));
        Element bubble = document.getElementById("hudPreviewBubble");
        assertEquals("A😀…", bubble.getTextContent(), "truncate code points, not UTF-16 halves");
        assertFalse(SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "bottom_right", 80, 2, 2, 2000));
        assertEquals("50%", document.getElementById("hudPreviewTimer").getInlineStylePropertyValue("width"));
        SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "bottom_right", 80, 2, 2, 3000);
        assertEquals("none", bubble.getInlineStylePropertyValue("display"));
        SettingsHudPreview.replay(document);
        SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "bottom_right", 80, 2, 2, 4000);
        assertNotEquals("none", bubble.getInlineStylePropertyValue("display"));
        SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "top_left", 80, 2, 0, 5000);
        SettingsHudPreview.frame(document, "portrait.png", "A😀BC", "top_left", 80, 2, 0, 500000);
        assertNotEquals("none", bubble.getInlineStylePropertyValue("display"));
        assertEquals("none", document.getElementById("hudPreviewTimer").getInlineStylePropertyValue("display"));
        assertEquals("until-next", document.getElementById("hudPreview").getAttribute("data-countdown"));
        document.disposeLifecycle();
    }

    @Test void subtitlePreviewUsesTheRealTimelineSpeedAndKeepsFullSentencesLocal() throws Exception {
        Document slow = page(640);
        Document fast = page(640);
        String line = "第一句有足够内容。第二句也有足够内容。";
        try {
            for (String id : List.of("ifaceMode", "ifaceSpeed", "ifacePinSide"))
                assertNotNull(slow.getElementById(id), "the shipped settings control exists: " + id);
            AisysSettingsUi.fillCorners(slow);
            assertTrue(slow.getElementById("ifaceMode").getTextContent().length() > 0);
            SettingsHudPreview.frame(slow, "real.png", line, "bottom_right", 80, 2, 0, "subtitle", 4, "left", 1000);
            SettingsHudPreview.frame(fast, "real.png", line, "bottom_right", 80, 2, 0, "subtitle", 16, "right", 1000);
            assertEquals("第一句有足够内容。", slow.getElementById("hudPreviewBubble").getTextContent());
            assertEquals("left", slow.getElementById("hudPreview").getAttribute("data-pin-side"));
            assertEquals(line, slow.getElementById("hudPreviewPin").getTextContent());
            SettingsHudPreview.frame(slow, "real.png", line, "bottom_right", 80, 2, 0, "subtitle", 4, "left", 3000);
            SettingsHudPreview.frame(fast, "real.png", line, "bottom_right", 80, 2, 0, "subtitle", 16, "right", 3000);
            assertEquals("第一句有足够内容。", slow.getElementById("hudPreviewBubble").getTextContent());
            assertEquals("第二句也有足够内容。", fast.getElementById("hudPreviewBubble").getTextContent());
            SettingsHudPreview.frame(slow, "real.png", line, "bottom_right", 80, 2, 0, "bubble", 4, "right", 3100);
            assertEquals("第一…", slow.getElementById("hudPreviewBubble").getTextContent());
            assertEquals("bubble", slow.getElementById("hudPreview").getAttribute("data-mode"));
            assertEquals(line, slow.getElementById("hudPreviewPin").getTextContent());
            assertEquals("第一句有足够内容。第二句也有足够内容。", line);
        } finally { slow.disposeLifecycle(); fast.disposeLifecycle(); }
    }
    @Test void interfaceChoicesWriteTheHiddenSelectsAndKeepTheRetiredPresentationGroupsHidden() throws Exception {
        Document document = page(640);
        try {
            AisysSettingsUi.fillCorners(document);
            AisysSettingsUi.setValue(document, "ifaceSpeed", "8");
            AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_MODE_ID, "subtitle");
            assertEquals("subtitle", document.getElementById("ifaceMode").getValue());
            assertEquals("true", document.getElementById("ifaceModeSubtitle").getAttribute("aria-pressed"));
            assertEquals("false", document.getElementById("ifaceModeBubble").getAttribute("aria-pressed"));
            // The HUD is the pinned window only (docs/DESIGN_HUD_TRACKER.html): whatever the hidden select
            // holds, the presentation, reading-speed and corner-bubble groups stay hidden.
            for (String mode : new String[]{"subtitle", "bubble"}) {
                AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_MODE_ID, mode);
                assertEquals(mode, document.getElementById("ifaceMode").getValue());
                for (String group : new String[]{"ifaceModeGroup", "ifaceSpeedGroup", "ifaceBubbleGroup"})
                    assertEquals("none", document.getElementById(group).getInlineStylePropertyValue("display"), group);
            }
            AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_PIN_SIDE_ID, "left");
            assertEquals("left", document.getElementById("ifacePinSide").getValue());
            assertEquals("true", document.getElementById("ifacePinLeft").getAttribute("aria-pressed"));
            for (int i = 0; i < 20; i++) AisysSettingsUi.stepInterfaceSpeed(document, 1);
            assertEquals("16", document.getElementById("ifaceSpeed").getValue(), "clamped to the config range");
            for (int i = 0; i < 20; i++) AisysSettingsUi.stepInterfaceSpeed(document, -1);
            assertEquals("4", document.getElementById("ifaceSpeed").getValue());
            assertEquals("5.6", AisysSettingsUi.speedNoteSeconds(4), "20 / 4 + 0.6, the timeline's dwell");
            assertEquals("1.9", AisysSettingsUi.speedNoteSeconds(16), "20 / 16 + 0.6 rounds up to 1.9");
        } finally { document.disposeLifecycle(); }
    }

    @Test void previewPlacesTheReplyInlineForEachPresentation() throws Exception {
        Document document = page(640);
        try {
            SettingsHudPreview.frame(document, "real.png", "一句话。", "top_left", 80, 40, 0, "subtitle", 8, "left", 1000);
            Element stage = document.getElementById("hudPreview");
            assertEquals("column", stage.getInlineStylePropertyValue("flex-direction"));
            assertEquals("none", document.getElementById("hudPreviewPortrait").getInlineStylePropertyValue("display"));
            assertEquals("1.2%", document.getElementById("hudPreviewPin").getInlineStylePropertyValue("left"));
            SettingsHudPreview.frame(document, "real.png", "一句话。", "top_right", 80, 40, 0, "bubble", 8, "right", 2000);
            assertEquals("row-reverse", stage.getInlineStylePropertyValue("flex-direction"));
            assertEquals("flex-start", stage.getInlineStylePropertyValue("align-items"));
            assertEquals("block", document.getElementById("hudPreviewPortrait").getInlineStylePropertyValue("display"));
            assertEquals("1.2%", document.getElementById("hudPreviewPin").getInlineStylePropertyValue("right"));
        } finally { document.disposeLifecycle(); }
    }
    @Test void proactiveSwitchesFlipTheHiddenCheckboxesAndRepaintCountAndNestedFields() throws Exception {
        Document document = page(1000);
        try {
            for (String id : AisysProactiveUi.TRIGGERS) document.getElementById(id).setChecked(true);
            document.getElementById(AisysProactiveUi.ENABLED_ID).setChecked(true);
            AisysSettingsUi.setValue(document, AisysProactiveUi.MIN_INTERVAL_ID, "180");
            AisysProactiveUi.paint(document);
            assertEquals("5 / 5", document.getElementById(AisysProactiveUi.TRIGGER_COUNT_ID).getTextContent());
            assertEquals("true", document.getElementById("proTrigSilenceSwitch").getAttribute("aria-pressed"));
            assertEquals(AisysProactiveUi.TRIG_SILENCE_ID, AisysProactiveUi.checkboxFor("proTrigSilenceSwitch"));
            AisysProactiveUi.toggleSwitch(document, AisysProactiveUi.TRIG_SILENCE_ID);
            assertFalse(document.getElementById(AisysProactiveUi.TRIG_SILENCE_ID).isChecked());
            assertEquals("4 / 5", document.getElementById(AisysProactiveUi.TRIGGER_COUNT_ID).getTextContent());
            assertEquals("false", document.getElementById("proTrigSilenceSwitch").getAttribute("aria-pressed"));
            assertEquals("flex-start", document.getElementById("proTrigSilenceSwitch").getInlineStylePropertyValue("justify-content"));
            assertEquals("0.5", document.getElementById("proSilenceGroup").getInlineStylePropertyValue("opacity"));
            assertEquals("1", document.getElementById("proEnvGroup").getInlineStylePropertyValue("opacity"));
            assertFalse(document.getElementById("proMinIntervalNote").getTextContent().isEmpty());
            AisysProactiveUi.showCountdown(document, 50, 200);
            assertEquals("75%", document.getElementById(AisysProactiveUi.COUNTDOWN_BAR_ID).getInlineStylePropertyValue("width"));
            AisysProactiveUi.toggleSwitch(document, AisysProactiveUi.ENABLED_ID);
            AisysProactiveUi.showCountdown(document, 50, 200);
            assertEquals("0%", document.getElementById(AisysProactiveUi.COUNTDOWN_BAR_ID).getInlineStylePropertyValue("width"));
            assertEquals("", document.getElementById(AisysProactiveUi.COUNTDOWN_TEXT_ID).getTextContent());
        } finally { document.disposeLifecycle(); }
    }
    @Test void audioSwitchesSegmentsAndThresholdLineArePaintedFromTheHiddenControls() throws Exception {
        Document document = page(1000);
        try {
            AisysSettingsUi.setValue(document, AisysSettingsUi.ENERGY_THRESHOLD_ID, "500");
            AisysSettingsUi.setAudioChoice(document, AisysSettingsUi.LISTEN_ALWAYS_ON_ID, true);
            assertTrue(document.getElementById(AisysSettingsUi.LISTEN_ALWAYS_ON_ID).isChecked());
            assertEquals("true", document.getElementById(AisysSettingsUi.INPUT_MODE_OPEN_ID).getAttribute("aria-pressed"));
            assertEquals("false", document.getElementById(AisysSettingsUi.INPUT_MODE_PTT_ID).getAttribute("aria-pressed"));
            AisysSettingsUi.setAudioChoice(document, AisysSettingsUi.TTS_ENABLED_ID, true);
            assertEquals("true", document.getElementById("ttsEnabledSwitch").getAttribute("aria-pressed"));
            assertEquals("25%", document.getElementById("micThreshold").getInlineStylePropertyValue("left"),
                    "500 of a 2000 scale");
            assertEquals(30, AisysSettingsUi.thresholdPercent(600));
            assertEquals(33, AisysSettingsUi.thresholdPercent(5000), "the scale grows to three times the threshold");
            AisysSettingsUi.showAudioSection(document, "asr");
            assertEquals("none", document.getElementById("asrModelPickerField").getInlineStylePropertyValue("display"),
                    "an unfilled picker stays hidden in its own section");
            assertEquals("none", document.getElementById("micBox").getInlineStylePropertyValue("display"));
            assertEquals("#D9A441", document.getElementById(AisysSettingsUi.AUDIO_NAV_ASR_ID).getInlineStylePropertyValue("border-left-color"));
        } finally { document.disposeLifecycle(); }
    }
    @Test void chatHeaderBadgeSwitchAndCompactContextAreWrittenInline() throws Exception {
        Document document = page(1000);
        try {
            var source = new com.minesystem.llm.LlmSource("s1", "DeepSeek", "custom",
                    com.minesystem.llm.ChatProtocol.OPENAI_CHAT, "http://x/v1");
            source.addModel("deepseek-flash");
            AisysSettingsUi.updateSourceActions(document, source, "s1");
            assertEquals("true", document.getElementById("toggle").getAttribute("aria-pressed"));
            assertEquals("block", document.getElementById(AisysSettingsUi.SOURCE_STATE_ID).getInlineStylePropertyValue("display"));
            source.enabled = false;
            AisysSettingsUi.updateSourceActions(document, source, "other");
            assertEquals("false", document.getElementById("toggle").getAttribute("aria-pressed"));
            assertEquals("transparent", document.getElementById(AisysSettingsUi.SOURCE_STATE_ID).getInlineStylePropertyValue("background"));
            source.enabled = true;
            AisysSettingsUi.updateSourceActions(document, source, "other");
            assertEquals("none", document.getElementById(AisysSettingsUi.SOURCE_STATE_ID).getInlineStylePropertyValue("display"),
                    "an enabled source that is not current needs no badge");
            assertEquals("1M", AisysSettingsUi.compactTokens(1_048_576));
            assertEquals("128k", AisysSettingsUi.compactTokens(131_072));
            assertEquals("200k", AisysSettingsUi.compactTokens(200_000));
            assertEquals("1.5M", AisysSettingsUi.compactTokens(1_500_000));
            assertEquals("1M", AisysSettingsUi.compactTokens(1_000_000));
            AisysSettingsUi.setToolsOnly(document, true);
            assertTrue(AisysSettingsUi.toolsOnly(document));
            assertEquals("true", document.getElementById(AisysSettingsUi.TOOLS_ONLY_SWITCH_ID).getAttribute("aria-pressed"));
        } finally { document.disposeLifecycle(); }
    }
}
