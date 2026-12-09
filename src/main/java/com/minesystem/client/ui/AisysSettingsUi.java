package com.minesystem.client.ui;

import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.LlmSources;
import com.minesystem.llm.ModelInfo;
import com.minesystem.llm.SourcePresets;
import com.minesystem.llm.TokenEstimator;
import com.minesystem.config.AisysConfig;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.proactive.ProactiveController;
import com.minesystem.proactive.ProactiveSettings;
import com.minesystem.client.ui.AisysProactiveUi;
import com.minesystem.voice.TtsAdapter;
import com.minesystem.voice.VoiceSettings;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;

/**
 * DOM bridge for screens/settings.html. Pure view: it renders the source store
 * and reports back the values the user typed; the screen owns the actions.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysSettingsUi {

    public static final String SOURCES_ID = "sources";
    public static final String PRESET_ID = "presetPicker";
    public static final String NAME_ID = "name";
    public static final String PROTOCOL_ID = "protocol";
    public static final String BASE_URL_ID = "baseUrl";
    public static final String BASE_URL_NOTE_ID = "baseUrlNote";
    public static final String API_KEY_ID = "apiKey";
    public static final String MODELS_ID = "models";
    public static final String ADD_MODEL_ID = "addModel";
    public static final String NEW_MODEL_ID = "newModel";
    public static final String STATUS_ID = "status";
    public static final String ERROR_ID = "error";
    public static final String MODEL_NOTE_ID = "modelNote";
    public static final String MODEL_META_ID = "modelMeta";
    public static final String TOOLS_ONLY_ID = "toolsOnly";
    public static final String MODEL_CONTEXT_ID = "modelContext";
    public static final String MODEL_CONTEXT_NOTE_ID = "modelContextNote";
    public static final String MODEL_MAX_TOKENS_ID = "modelMaxTokens";
    public static final String MODEL_MAX_TOKENS_NOTE_ID = "modelMaxTokensNote";
    public static final String KEY_EYE_ID = "keyEye";
    public static final String ACTIVATION_NOTE_ID = "activationNote";
    public static final String ACTIVATION_FOOTER_ID = "activationFooter";
    public static final String ACTIVATION_CONTINUE_ID = "activationContinue";
    public static final String ACTIVATION_STATUS_ID = "activationStatus";
    public static final String SRC_COUNT_ID = "sourceCount";
    public static final String AUDIO_NAV_INPUT_ID = "audioNavInput";
    public static final String AUDIO_NAV_ASR_ID = "audioNavAsr";
    public static final String AUDIO_NAV_TTS_ID = "audioNavTts";
    public static final String MIC_TEST_ID = "micTest";
    public static final String MIC_METER_ID = "micMeter";
    public static final String MIC_METER_STATUS_ID = "micMeterStatus";
    public static final String TTS_PREVIEW_TEXT_ID = "ttsPreviewText";
    public static final String TTS_PREVIEW_STATUS_ID = "ttsPreviewStatus";
    public static final String HUD_PREVIEW_BUBBLE_ID = "hudPreviewBubble";
    public static final String HUD_PREVIEW_PORTRAIT_ID = "hudPreviewPortrait";
    public static final String HUD_PREVIEW_CAPTION_ID = "hudPreviewCaption";
    public static final String SOURCE_TITLE_ID = "sourceTitle";
    public static final String SOURCE_STATE_ID = "sourceState";

    // ---- audio tab --------------------------------------------------------

    public static final String TAB_CHAT_ID = "tabChat";
    public static final String TAB_AUDIO_ID = "tabAudio";
    public static final String TAB_PROACTIVE_ID = "tabProactive";
    public static final String TAB_INTERFACE_ID = "tabInterface";
    public static final String IFACE_CORNER_ID = "ifaceCorner";
    public static final String IFACE_MODE_ID = "ifaceMode";
    public static final String IFACE_SPEED_ID = "ifaceSpeed";
    public static final String IFACE_PIN_SIDE_ID = "ifacePinSide";
    public static final String IFACE_UI_SCALE_ID = "ifaceUiScale";
    public static final String IFACE_SIZE_ID = "ifaceSize";
    public static final String IFACE_BUBBLE_ID = "ifaceBubbleSeconds";
    public static final String IFACE_PREVIEW_ID = "ifacePreviewChars";
    /** How many times she may speak in one turn; see {@code SpeakTool}. */
    public static final String IFACE_SPEAK_ID = "ifaceSpeakLimit";
    public static final String IFACE_NOTE_ID = "ifaceNote";
    public static final String IFACE_SAVE_ID = "ifaceSave";
    /** Opens in-game layout editing (HudLayoutScreen); the reset returns the HUD to its automatic layout. */
    public static final String IFACE_EDIT_LAYOUT_ID = "ifaceEditLayout";
    public static final String IFACE_RESET_LAYOUT_ID = "ifaceResetLayout";
    /** The segmented buttons and the speed stepper that write the hidden selects / the speed field. */
    public static final String IFACE_MODE_SUBTITLE_ID = "ifaceModeSubtitle";
    public static final String IFACE_MODE_BUBBLE_ID = "ifaceModeBubble";
    public static final String IFACE_PIN_LEFT_ID = "ifacePinLeft";
    public static final String IFACE_PIN_RIGHT_ID = "ifacePinRight";
    public static final String IFACE_SCALE_SMALL_ID = "ifaceScaleSmall";
    public static final String IFACE_SCALE_AUTO_ID = "ifaceScaleAuto";
    public static final String IFACE_SCALE_LARGE_ID = "ifaceScaleLarge";
    public static final String IFACE_SCALE_XLARGE_ID = "ifaceScaleXLarge";
    public static final String IFACE_SPEED_DOWN_ID = "ifaceSpeedDown";
    public static final String IFACE_SPEED_UP_ID = "ifaceSpeedUp";
    public static final String PRO_SAVE_ID = "proSave";
    public static final String PRO_TRY_ID = "proTryNow";
    public static final String VOICE_ENABLED_ID = "voiceEnabled";
    public static final String MIC_SENS_QUIET_ID = "micSensQuiet";
    public static final String MIC_SENS_NORMAL_ID = "micSensNormal";
    public static final String MIC_SENS_NOISY_ID = "micSensNoisy";
    public static final String ASR_PRESET_ID = "asrPreset";
    public static final String ASR_PRESET_NOTE_ID = "asrPresetNote";
    public static final String ASR_BASE_URL_ID = "asrBaseUrl";
    public static final String ASR_API_KEY_ID = "asrApiKey";
    public static final String ASR_KEY_EYE_ID = "asrKeyEye";
    public static final String ASR_REUSE_KEY_ID = "asrReuseKey";
    public static final String ASR_MODEL_ID = "asrModel";
    public static final String ASR_MODEL_PICKER_ID = "asrModelPicker";
    public static final String ASR_LANGUAGE_ID = "asrLanguage";
    public static final String ASR_TEST_ID = "asrTest";
    public static final String ASR_TEST_STATUS_ID = "asrTestStatus";
    public static final String TTS_ENABLED_ID = "ttsEnabled";
    public static final String TTS_ADAPTER_ID = "ttsAdapter";
    public static final String ADAPTER_NOTE_ID = "adapterNote";
    public static final String TTS_BASE_URL_ID = "ttsBaseUrl";
    public static final String TTS_API_KEY_ID = "ttsApiKey";
    public static final String TTS_KEY_EYE_ID = "ttsKeyEye";
    public static final String TTS_REUSE_KEY_ID = "ttsReuseKey";
    public static final String TTS_MODEL_ID = "ttsModel";
    public static final String TTS_MODEL_PICKER_ID = "ttsModelPicker";
    public static final String IFACE_STAY_ID = "ifaceStayUntilNext";
    /** The notice dock and message box checkboxes, each with its config value and label key. */
    public static final String[][] IFACE_NOTICE_FIELDS = {
            {"ifaceNoticeDock", "lblNoticeDock", "minesystem.iface.notice.dock"},
            {"ifaceNoticeCards", "lblNoticeCards", "minesystem.iface.notice.cards"},
            {"ifaceNoticeQuests", "lblNoticeQuests", "minesystem.iface.notice.quests"},
            {"ifaceNoticeGoals", "lblNoticeGoals", "minesystem.iface.notice.goals"},
            {"ifaceNoticeUnlocks", "lblNoticeUnlocks", "minesystem.iface.notice.unlocks"},
            {"ifaceNoticeWarnings", "lblNoticeWarnings", "minesystem.iface.notice.warnings"},
            {"ifaceNoticeAnimate", "lblNoticeAnimate", "minesystem.iface.notice.animate"},
            {"ifaceNoticeAlsoChat", "lblNoticeAlsoChat", "minesystem.iface.notice.alsoChat"},
            {"ifaceComposer", "lblComposer", "minesystem.iface.notice.composer"}};

    private static net.minecraftforge.common.ForgeConfigSpec.BooleanValue noticeValue(String id) {
        return switch (id) {
            case "ifaceNoticeDock" -> AisysConfig.NOTICE_DOCK;
            case "ifaceNoticeCards" -> AisysConfig.NOTICE_CARDS;
            case "ifaceNoticeQuests" -> AisysConfig.NOTICE_QUESTS;
            case "ifaceNoticeGoals" -> AisysConfig.NOTICE_GOALS;
            case "ifaceNoticeUnlocks" -> AisysConfig.NOTICE_UNLOCKS;
            case "ifaceNoticeWarnings" -> AisysConfig.NOTICE_WARNINGS;
            case "ifaceNoticeAnimate" -> AisysConfig.NOTICE_ANIMATE;
            case "ifaceNoticeAlsoChat" -> AisysConfig.NOTICE_ALSO_CHAT;
            default -> AisysConfig.HUD_COMPOSER;
        };
    }
    public static final String TTS_VOICE_ID = "ttsVoice";
    public static final String VOICE_PICKER_ID = "voicePicker";
    public static final String TTS_CONTROL_ID = "ttsControl";
    public static final String TTS_FORMAT_ID = "ttsFormat";
    public static final String TTS_VOLUME_ID = "ttsVolume";
    public static final String TTS_REF_PATH_ID = "ttsRefPath";
    public static final String TTS_REF_TEXT_ID = "ttsRefText";
    public static final String TTS_CLONE_NAME_ID = "ttsCloneName";
    public static final String AUDIO_ERROR_ID = "audioError";

    // ---- always-on listening ----------------------------------------------

    public static final String LISTEN_ALWAYS_ON_ID = "listenAlwaysOn";
    public static final String MIC_SECONDS_ID = "micSeconds";
    public static final String SILENCE_MS_ID = "silenceMs";
    public static final String MIN_SPEECH_MS_ID = "minSpeechMs";
    public static final String ENERGY_THRESHOLD_ID = "energyThreshold";
    public static final String PRE_ROLL_MS_ID = "preRollMs";

    /** The synthesis response formats every OpenAI-shaped service understands. */
    public static final List<String> TTS_FORMATS = List.of("wav", "mp3", "opus", "flac", "aac");

    /** Field visibility is kept separate from pane visibility so original input nodes survive. */
    public static final String[] CHAT_ONLY_IDS = {
            "side", "sourceCount", "sourceHeading", SOURCE_TITLE_ID, SOURCE_STATE_ID,
            "lblName", "name", "lblProtocol", "protocol", "lblBaseUrl", "baseUrl", BASE_URL_NOTE_ID,
            "lblApiKey", "apiKey", "fetch", "testConnection", "activate", "toggle", "remove", "chatSep1",
            "secSource", "secModels", "models", "newModel", "addModel",
            "toolsOnly", "toolsOnlyLabel", "selectedModelFields", "lblModelContext", "modelContext",
            "lblModelMaxTokens", "modelMaxTokens", "modelContextNote", "modelMaxTokensNote",
            "modelNote", "modelMeta", "error", "keyEye",
    };

    public static final String[] AUDIO_ONLY_IDS = {
            "audioNav", "inputHead", "inputModeRow", "inputModeNote", "micBox",
            "micTestField", "micMeterField", "micMeterStatus", "micSensRow", "micSensSeg",
            "micSensQuiet", "micSensNormal", "micSensNoisy", "ttsPreviewRow", "ttsPreviewStatus",
            "voiceEnabledField", "listenAlwaysOnField", "inputParams",
            "micSecondsField", "silenceField", "minSpeechField", "energyField", "preRollField",
            "asrHead", "asrPresetField", "asrPresetNote", "asrBaseUrlField", "asrApiKeyField",
            "asrKeyEye", "asrReuseKey", "asrModelField", "asrModelPickerField", "asrLanguageField",
            "asrTestRow", "asrTest", "asrTestStatus",
            "ttsHead", "ttsEnabledField", "ttsAdapterField", "adapterNote",
            "ttsBaseUrlField", "ttsApiKeyField", "ttsKeyEye", "ttsReuseKey",
            "ttsModelField", "ttsModelPickerField",
            "ttsVoiceField", "voicePickerField", "ttsControlField", "ttsFormatField",
            "ttsVolumeField", "refBox", "refHead", "refPersonaNote", "ttsRefPathField", "ttsRefTextField",
            "ttsCloneNameField", "cloneRow", "audioBtnRow", "audioError",
    };
    /** The audio switches and the checkbox each stands for. */
    public static final String[][] AUDIO_SWITCHES = {
            {"voiceEnabledSwitch", "voiceEnabled"},
            {"ttsEnabledSwitch", "ttsEnabled"},
    };
    public static final String TOOLS_ONLY_SWITCH_ID = "toolsOnlySwitch";
    public static final String INPUT_MODE_PTT_ID = "inputModePtt";
    public static final String INPUT_MODE_OPEN_ID = "inputModeOpen";

    /** The unprompted-speech tab. Ids are pro-prefixed: this markup shares one document with the chat
     * form, which already owns generic names like "enabled" and "error". */
    /**
     * The wrappers that hold a tab's elements.
     *
     * <p>These have to be hidden with the group, not just the elements inside them. Hiding only the
     * children leaves the box in the flex chain, so a tab that is switched away still occupies its gap and
     * height - which reads as the tab not having changed at all, and is what made the merged form look like
     * it had not merged.
     */
    public static final String[] PROACTIVE_WRAPPERS = {"proSide", "proOnly"};
    public static final String[] INTERFACE_WRAPPERS = {"hudStage", "ifaceOnly"};

    public static final String[] PROACTIVE_ONLY_IDS = {
            "proHead", "proPersonaReadout", "proReasonReadout",
            "proEnabled", "proEnabledLabel",
            "lblProMinInterval", "proMinInterval",
            "lblProSilence", "proSilenceSeconds",
            "lblProEnvCooldown", "proEnvCooldown",
            "proTriggersHead",
            "proTrigJournal", "lblProTrigJournal",
            "proTrigSilence", "lblProTrigSilence",
            "proTrigBack", "lblProTrigBack",
            "proTrigEnvironment", "lblProTrigEnvironment",
            "proTrigFirstMeeting", "lblProTrigFirst",
            "proSave", "proTryNow", "proFileNote",
    };

    /** The HUD and bubble settings, which were only reachable by editing the config file. */
    public static final String[] INTERFACE_ONLY_IDS = {
            "ifaceHead", "lblIfaceCorner", "ifaceCorner",
            "lblIfaceSize", "ifaceSize",
            "lblIfaceBubble", "ifaceBubbleSeconds",
            "lblIfacePreview", "ifacePreviewChars",
            "lblIfaceDialogue", "lblIfaceSpeakLimit", "ifaceSpeakLimit", "ifaceSpeakNote",
            "ifaceNote", "ifaceSave",
    };

    /** The settings page's tabs, in the order they are shown. */
    public enum Tab {
        CHAT, AUDIO, PROACTIVE, INTERFACE
    }

    /** Shows only the selected tab's two bounded peers, without rebuilding its form. */
    public static void showTab(Document document, Tab tab) {
        installInteractionGuards(document);
        toggleAll(document, new String[]{"chatDetail"}, tab != Tab.CHAT);
        toggleAll(document, new String[]{"audioSide", "audioDetail"}, tab != Tab.AUDIO);
        toggleAll(document, CHAT_ONLY_IDS, tab != Tab.CHAT);
        toggleAll(document, AUDIO_ONLY_IDS, tab != Tab.AUDIO);
        toggleAll(document, PROACTIVE_ONLY_IDS, tab != Tab.PROACTIVE);
        toggleAll(document, INTERFACE_ONLY_IDS, tab != Tab.INTERFACE);
        // And the wrappers themselves, or the box stays in the layout; see PROACTIVE_WRAPPERS.
        toggleAll(document, PROACTIVE_WRAPPERS, tab != Tab.PROACTIVE);
        toggleAll(document, INTERFACE_WRAPPERS, tab != Tab.INTERFACE);
        Element pane = byId(document, "chatDetail");
        if (pane != null && pane.parentElement != null) {
            // Tab peers change participation together; invalidate their common flex geometry once.
            com.minesystem.client.ui.AuiDom.invalidateLayoutSubtree(pane.parentElement);
            AuiDom.childrenChanged(pane.parentElement);
        }
    }

    /** AUI can hit-test descendants of a hidden parent; cancel before target handlers run. */
    public static void installInteractionGuards(Document document) {
        if (document == null || document.body == null
                || "true".equals(document.body.getAttribute("data-settings-guard"))) return;
        document.body.setAttribute("data-settings-guard", "true");
        for (String type : new String[]{"click", "mousedown", "pointerdown", "keydown", "input", "change", "focus"}) {
            document.body.addEventListener(type, event -> {
                if (!(event.target instanceof Element target) || interactionAvailable(target)) return;
                event.preventDefault();
                event.stopImmediatePropagation();
            }, true);
        }
    }

    static boolean interactionAvailable(Element target) {
        for (Element element = target; element != null; element = element.parentElement) {
            if ("none".equals(element.getInlineStylePropertyValue("display"))
                    || element.hasAttribute("disabled")) return false;
        }
        return true;
    }

    /** Kept for the two-state callers; the audio tab is the only alternative to chat. */
    public static void showTab(Document document, boolean chat) {
        showTab(document, chat ? Tab.CHAT : Tab.AUDIO);
    }

    /**
     * Flips a tab button's pressed look.
     *
     * <p>Set inline per button rather than by a class: on this engine a class change does not recompute
     * an element's style, which is the note the HUD lives by too.
     */
    public static void markActiveTab(Document document, Tab tab) {
        boolean dark = AisysPageTheme.isNight(document);
        for (Tab candidate : Tab.values()) {
            paintPill(byId(document, tabButtonId(candidate)), candidate == tab, dark);
        }
    }

    /**
     * One option of a segmented track (the tabs, the interface choices): the chosen one is lifted onto
     * paper, the rest are bare muted text on the track. Inline for the same reason as above.
     */
    static void paintPill(Element button, boolean on, boolean dark) {
        if (button == null) return;
        button.setInlineStyleProperty("background", on ? (dark ? "#242A3C" : "#FCFBFA") : "transparent");
        button.setInlineStyleProperty("color", on ? (dark ? "#ECEEF6" : "#2F2B33") : (dark ? "#A3AAC2" : "#76748A"));
        button.setAttribute("aria-pressed", Boolean.toString(on));
        AuiDom.touch(button);
    }

    /** The button id for a tab. Ids are spelled out so the DOM contract test can see them. */
    public static String tabButtonId(Tab tab) {
        return switch (tab) {
            case CHAT -> TAB_CHAT_ID;
            case AUDIO -> TAB_AUDIO_ID;
            case PROACTIVE -> TAB_PROACTIVE_ID;
            case INTERFACE -> TAB_INTERFACE_ID;
        };
    }

    private static void toggleAll(Document document, String[] ids, boolean hide) {
        for (String id : ids) {
            Element element = byId(document, id);
            if (element == null) continue;
            if (hide) {
                Document.runWithContext(document, () -> element.setInlineStyleProperty("display", "none"));
            } else {
                Document.runWithContext(document, () -> element.removeInlineStyleProperty("display"));
            }
        }
    }

    private AisysSettingsUi() {
    }

    public static Element byId(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        return document.getElementById(id);
    }

    /** First-use navigation stays outside the scrolling/tab-specific form. */
    public static void configureActivation(Document document, boolean active) {
        setText(document, "pageTitle", active ? "minesystem.activation.title" : "minesystem.sources.title");
        Element footer = byId(document, ACTIVATION_FOOTER_ID);
        if (footer != null) footer.setInlineStyleProperty("display", active ? "flex" : "none");
        setText(document, ACTIVATION_NOTE_ID, "minesystem.activation.note");
        setText(document, ACTIVATION_CONTINUE_ID, "minesystem.activation.verify");
        setText(document, "activate", "minesystem.sources.activate");
        if (active) setActivationStatus(document, "minesystem.activation.status.ready");
        setActivationBusy(document, false);
    }

    public static void setActivationStatus(Document document, String key) {
        setStatusKey(document, key);
        setText(document, ACTIVATION_STATUS_ID, key);
    }

    public static void setActivationBusy(Document document, boolean busy) {
        Element button = byId(document, ACTIVATION_CONTINUE_ID);
        if (button == null) return;
        if (busy) button.setAttribute("disabled", "disabled");
        else button.removeAttribute("disabled");
        setText(document, ACTIVATION_CONTINUE_ID, busy
                ? "minesystem.activation.status.checking" : "minesystem.activation.verify");
    }

    /** Static page chrome (title, button labels, hints). */
    public static void localize(Document document) {
        setText(document, "pageTitle", "minesystem.sources.title");
        setText(document, "close", "minesystem.settings.close");
        setText(document, "listHead", "minesystem.sources.list");
        setText(document, "addHead", "minesystem.sources.addFromTemplate");
        setText(document, "add", "minesystem.sources.add");
        setText(document, "fetch", "minesystem.sources.fetch");
        setText(document, "activate", "minesystem.sources.activate");
        setText(document, "toggleLabel", "minesystem.sources.enabledLabel");
        setText(document, "removeNote", "minesystem.sources.removeNote");
        setText(document, "remove", "minesystem.sources.remove");
        setText(document, "secSource", "minesystem.sources.section.source");
        setText(document, "secModels", "minesystem.sources.section.models");
        setText(document, "addModel", "minesystem.sources.addModel");
        setLocalizedPlaceholder(document, NEW_MODEL_ID, "minesystem.sources.addModelHint");
        setText(document, "lblName", "minesystem.sources.field.name");
        setText(document, "lblProtocol", "minesystem.sources.field.protocol");
        setText(document, "lblBaseUrl", "minesystem.sources.field.baseUrl");
        setText(document, "lblApiKey", "minesystem.sources.field.apiKey");
        setText(document, "toolsOnlyLabel", "minesystem.sources.toolsOnly");
        setText(document, "lblModelContext", "minesystem.sources.field.modelContext");
        setText(document, "lblModelMaxTokens", "minesystem.sources.field.modelMaxTokens");
        setText(document, "modelNote", "minesystem.sources.modelNote");
        setText(document, "keyEye", "minesystem.sources.showKey");
        setText(document, "tabProactive", "minesystem.sources.tab.proactive");
        setText(document, "tabInterface", "minesystem.sources.tab.interface");
        setText(document, "ifaceHead", "minesystem.iface.head");
        setText(document, "lblIfaceCorner", "minesystem.iface.field.corner");
        setText(document, "lblIfaceSize", "minesystem.iface.field.size");
        setText(document, "lblIfaceBubble", "minesystem.iface.field.bubble");
        setText(document, "lblIfacePreview", "minesystem.iface.field.preview");
        setText(document, IFACE_SAVE_ID, "minesystem.iface.save");
        setText(document, "testConnection", "minesystem.sources.testConnection");
        setText(document, "lblMicTest", "minesystem.audio.micTest");
        setText(document, "micMeterLabel", "minesystem.audio.thresholdMark");
        setText(document, "audioReset", "minesystem.audio.resetInput");
        setText(document, "ttsStop", "minesystem.audio.stopPreview");
        setText(document, "lblIfaceStay", "minesystem.iface.field.untilNext");
        setText(document, "hudReplay", "minesystem.iface.replay");
        setText(document, "lblIfaceMode", "minesystem.iface.mode");
        setText(document, "lblIfaceSpeed", "minesystem.iface.speed");
        setText(document, "lblIfacePinSide", "minesystem.iface.pinSide");
        setText(document, "lblIfaceUiScale", "minesystem.iface.uiScale");
        setText(document, "lblIfaceLayout", "minesystem.iface.layout");
        setText(document, IFACE_EDIT_LAYOUT_ID, "minesystem.iface.layout.edit");
        setText(document, IFACE_RESET_LAYOUT_ID, "minesystem.iface.layout.reset");
        setText(document, "ifaceLayoutNote", "minesystem.iface.layout.note");
        setText(document, "lblIfaceNotice", "minesystem.iface.notice.head");
        setText(document, "ifaceNoticeNote", "minesystem.iface.notice.note");
        for (String[] field : IFACE_NOTICE_FIELDS) setText(document, field[1], field[2]);
        setText(document, "ifaceIntro", "minesystem.iface.intro");
        setText(document, IFACE_MODE_SUBTITLE_ID, "minesystem.iface.mode.subtitle");
        setText(document, IFACE_MODE_BUBBLE_ID, "minesystem.iface.mode.bubble");
        setText(document, IFACE_PIN_LEFT_ID, "minesystem.iface.pinSide.left");
        setText(document, IFACE_PIN_RIGHT_ID, "minesystem.iface.pinSide.right");
        setText(document, IFACE_SCALE_SMALL_ID, "minesystem.iface.uiScale.small");
        setText(document, IFACE_SCALE_AUTO_ID, "minesystem.iface.uiScale.auto");
        setText(document, IFACE_SCALE_LARGE_ID, "minesystem.iface.uiScale.large");
        setText(document, IFACE_SCALE_XLARGE_ID, "minesystem.iface.uiScale.xlarge");
        setText(document, "ifaceSpeedUnit", "minesystem.iface.cps");
        setText(document, "ifaceBubbleHead", "minesystem.iface.bubble.head");
        setText(document, "ifaceBubbleUnit", "minesystem.iface.unit.seconds");
        setText(document, "ifacePreviewUnit", "minesystem.iface.unit.chars");
        setText(document, "lblIfaceDialogue", "minesystem.iface.dialogue.head");
        setText(document, "lblIfaceSpeakLimit", "minesystem.iface.field.speakLimit");
        setText(document, "ifaceSpeakUnit", "minesystem.iface.unit.times");
        setText(document, "ifaceSpeakNote", "minesystem.iface.speakLimit.note");
        setText(document, "refBrowse", "minesystem.audio.refBrowse");
    }

    private static void setLocalizedPlaceholder(Document document, String id, String translationKey) {
        Element element = byId(document, id);
        if (element == null) return;
        element.setAttribute("placeholder", Component.translatable(translationKey).getString());
    }

    private static void setText(Document document, String id, String translationKey) {
        Element element = byId(document, id);
        if (element != null) {
            element.setTextContent(Component.translatable(translationKey).getString());
        }
    }

    /** Fills the protocol dropdown once; values are stable protocol ids. */
    public static void fillProtocols(Document document) {
        Element select = byId(document, PROTOCOL_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String protocol : ChatProtocol.allIds()) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", protocol);
                option.setTextContent(protocolLabel(protocol));
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
    }

    public static void fillPresets(Document document) {
        Element select = byId(document, PRESET_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (SourcePresets.Preset preset : SourcePresets.ALL) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", preset.key());
                option.setTextContent(preset.displayName());
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
    }

    public static String selectedPreset(Document document) {
        Element select = byId(document, PRESET_ID);
        return select == null ? SourcePresets.CUSTOM.key() : valueOf(select);
    }

    /**
     * Updates the selected source's header: the enable switch, the "make current" button and the badge
     * beside the title. All inline - a class change is not recomputed by this engine, which is also why the
     * badge's look is not carried by the "current" / "off" class tokens any more.
     */
    public static void updateSourceActions(Document document, LlmSource source, String activeId) {
        if (source == null) return;
        boolean dark = AisysPageTheme.isNight(document);
        boolean current = source.id != null && source.id.equals(activeId);
        Element toggle = byId(document, "toggle");
        AisysProactiveUi.paintSwitch(toggle, source.enabled, dark);
        if (toggle != null) toggle.setAttribute("title", Component.translatable(source.enabled
                ? "minesystem.sources.disable" : "minesystem.sources.enable").getString());
        setText(document, "activate", current ? "minesystem.sources.isCurrent" : "minesystem.sources.activate");
        Element activate = byId(document, "activate");
        if (activate != null) {
            activate.setInlineStyleProperty("opacity", current ? "0.6" : "1");
            AuiDom.touch(activate);
        }
        Element title = byId(document, SOURCE_TITLE_ID);
        if (title != null) title.setTextContent(source.name == null ? source.id : source.name);
        Element state = byId(document, SOURCE_STATE_ID);
        if (state != null) {
            String text = current ? Component.translatable("minesystem.sources.currentBadge").getString()
                    : source.enabled ? "" : Component.translatable("minesystem.sources.stopped").getString();
            state.setTextContent(text);
            state.setAttribute("class", "source-state" + (current ? " current" : source.enabled ? " enabled" : " off"));
            state.setInlineStyleProperty("display", text.isEmpty() ? "none" : "block");
            state.setInlineStyleProperty("background", current ? (dark ? "#4A3D24" : "#F5E6C4") : "transparent");
            state.setInlineStyleProperty("border-color", current ? "transparent" : (dark ? "#3F4862" : "#D5D4E0"));
            AuiDom.touch(state);
        }
        Element count = byId(document, "modelCount");
        if (count != null) AuiDom.setText(count, Component.translatable("minesystem.sources.modelCountShort",
                source.models().size()).getString());
    }

    /**
     * Renders the source list: one row per source, with its type as a badge and its enabled state as
     * a dot.
     *
     * <p>The list is of the player's sources, and the type is an attribute of a row rather than its
     * identity. It used to be the identity in two ways that are now fixed: the type selector sat
     * permanently above the list (so the column read as a list of vendors to add rather than the
     * endpoints you have), and a source created from a template took the template's name (so two
     * DeepSeek sources were both called "DeepSeek"). The badge keeps the type visible - it is what
     * says which wire dialect a source speaks - and the dot is the enable switch.
     */
    public static void renderSourceList(Document document, LlmSources sources) {
        List<LlmSource> all = sources == null ? List.of() : sources.all();
        LlmSource active = sources == null ? null : sources.active();
        renderSourceList(document, all, active == null ? "" : active.id);
    }

    /**
     * As {@link #renderSourceList(Document, LlmSources)}, over plain data.
     *
     * <p>The split exists because the renderer needs nothing but the list and the preferred id: taking
     * the store bound it to a class that reads the config directory on construction, which made the
     * rendering untestable and gave this method more reach than it needed.
     */
    public static void renderSourceList(Document document, List<LlmSource> sources, String activeId) {
        renderSourceList(document, sources, activeId, activeId);
    }

    /** Renders active service state separately from the source currently being edited. */
    public static void renderSourceList(Document document, List<LlmSource> sources,
                                        String activeId, String selectedId) {
        Element list = byId(document, SOURCES_ID);
        if (list == null) return;
        Document.runWithContext(document, () -> {
            if (!sources.isEmpty() && sameSourceRows(list, sources, activeId)) {
                for (int i = 0; i < sources.size(); i++) {
                    LlmSource source = sources.get(i);
                    boolean isActive = source.id != null && source.id.equals(activeId);
                    boolean isSelected = source.id != null && source.id.equals(selectedId);
                    Element row = list.getChildren().get(i);
                    String base = "source" + (isActive ? " active" : "") + (isSelected ? " selected" : "")
                            + (source.enabled ? "" : " off");
                    String rowClass = row.getAttribute("class");
                    if (rowClass != null && rowClass.contains("aisys-row-in")) base += " aisys-row-in";
                    row.setAttribute("class", base);
                    paintSourceSelection(row, isSelected);
                    AuiDom.touch(row);
                }
                Element count = byId(document, SRC_COUNT_ID);
                if (count != null) count.setTextContent(Component.translatable(
                        "minesystem.sources.count", sources.size()).getString());
                return;
            }
            list.setTextContent("");
            for (int i = 0; i < sources.size(); i++) {
                LlmSource source = sources.get(i);
                boolean isActive = source.id != null && source.id.equals(activeId);
                boolean isSelected = source.id != null && source.id.equals(selectedId);

                // Each row keeps the two states distinct: editing a standby source must not imply activation.
                Element row = AuiDom.create(document, "div",
                        "source aisys-row-in" + (isActive ? " active" : "") + (isSelected ? " selected" : "")
                                + (source.enabled ? "" : " off"));
                row.setAttribute("data-id", source.id);
                row.setAttribute("data-source-sig", sourceRowSig(source, isActive));
                row.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");
                paintSourceSelection(row, isSelected);

                Element head = AuiDom.create(document, "div", "sr-head");
                Element name = AuiDom.create(document, "span", "n");
                name.setTextContent(source.name == null ? source.id : source.name);
                Element dot = AuiDom.create(document, "span", "sr-dot");
                dot.setAttribute("data-toggle", source.id);
                dot.setAttribute("title", Component.translatable(source.enabled
                        ? "minesystem.sources.disable" : "minesystem.sources.enable").getString());
                head.appendChild(name);
                // The badge says what the row's state means in words (the reference's "✦ 当前" and
                // "已停用"); the dot after it stays the quick enable switch.
                if (isActive || !source.enabled) {
                    Element badge = AuiDom.create(document, "span", "sr-badge" + (isActive ? " current" : " off"));
                    // The diamond is a drawn mark rather than a "✦" glyph, which the YaHei chain may lack.
                    if (isActive) badge.appendChild(AuiDom.create(document, "span", "star-mark"));
                    Element badgeText = AuiDom.create(document, "span", null);
                    badgeText.setTextContent(Component.translatable(isActive
                            ? "minesystem.sources.current" : "minesystem.sources.stopped").getString());
                    badge.appendChild(badgeText);
                    head.appendChild(badge);
                }
                head.appendChild(dot);

                Element meta = AuiDom.create(document, "div", "m");
                meta.setTextContent(Component.translatable("minesystem.sources.rowMeta",
                        SourcePresets.typeLabel(source.preset),
                        Component.translatable("minesystem.sources.modelCount", source.models().size()).getString())
                        .getString());

                row.appendChild(head);
                row.appendChild(meta);
                list.appendChild(row);
            }
            AuiDom.childrenChanged(list);
            Element count = byId(document, SRC_COUNT_ID);
            if (count != null) count.setTextContent(Component.translatable(
                    "minesystem.sources.count", sources.size()).getString());
        });
    }

    private static boolean sameSourceRows(Element list, List<LlmSource> sources, String activeId) {
        List<Element> children = list.getChildren();
        if (children.size() != sources.size()) return false;
        for (int i = 0; i < sources.size(); i++) {
            LlmSource source = sources.get(i);
            boolean isActive = source.id != null && source.id.equals(activeId);
            if (!sourceRowSig(source, isActive).equals(children.get(i).getAttribute("data-source-sig"))) {
                return false;
            }
        }
        return true;
    }

    private static String sourceRowSig(LlmSource source, boolean isActive) {
        return (source.id == null ? "" : source.id) + "|" + isActive + "|" + source.enabled + "|"
                + (source.name == null ? "" : source.name) + "|" + source.models().size() + "|" + source.preset;
    }

    private static void paintSourceSelection(Element row, boolean isSelected) {
        if (isSelected) {
            row.setInlineStyleProperty("border-top", "1px solid var(--sky-ink)");
            row.setInlineStyleProperty("border-bottom", "1px solid var(--sky-ink)");
        } else {
            row.removeInlineStyleProperty("border-top");
            row.removeInlineStyleProperty("border-bottom");
        }
    }

    /**
     * Renders the model list: one row per kept model, each selectable, with the ones the endpoint never confirmed marked.
     */
    public static void renderModels(Document document, LlmSource source) {
        renderModels(document, source, false, "");
    }

    public static void renderModels(Document document, LlmSource source, boolean toolsOnly) {
        renderModels(document, source, toolsOnly, "");
    }

    public static void renderModels(Document document, LlmSource source, boolean toolsOnly,
                                    String expandedModelId) {
        Element list = byId(document, MODELS_ID);
        if (list == null) return;
        Document.runWithContext(document, () -> {
            list.setTextContent("");
            if (source == null) {
                AuiDom.childrenChanged(list);
                return;
            }
            List<ModelInfo> models = source.models();
            List<ModelInfo> shown = new ArrayList<>();
            for (ModelInfo model : models) {
                if (toolsOnly && !Boolean.TRUE.equals(model.supportsTools)
                        && !(model.id != null && model.id.equals(source.currentModel))) continue;
                shown.add(model);
            }
            if (shown.isEmpty()) {
                Element empty = AuiDom.create(document, "div", "model-empty");
                empty.setTextContent(Component.translatable(models.isEmpty()
                        ? "minesystem.sources.noModels"
                        : "minesystem.sources.allFiltered").getString());
                list.appendChild(empty);
            }
            for (int i = 0; i < shown.size(); i++) {
                ModelInfo model = shown.get(i);
                boolean current = model.id != null && model.id.equals(source.currentModel);
                boolean expanded = model.id != null && model.id.equals(expandedModelId);
                Element row = AuiDom.create(document, "div", "model aisys-row-in" + (current ? " current" : ""));
                row.setAttribute("data-model", model.id);
                row.setAttribute("data-pick", model.id);
                row.setAttribute("title", Component.translatable("minesystem.sources.useModel").getString());
                row.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");

                // The radio mark: a ring, with an amber dot when this is the source's model.
                Element pick = AuiDom.create(document, "span", "mc-pick");
                if (current) pick.appendChild(AuiDom.create(document, "span", "mc-pick-dot"));
                // Name on top, the id under it in the code face when the two differ; the raw metadata
                // summary ("ctx 1048576 · tools") is no longer printed, its parts are the badges below.
                Element mid = AuiDom.create(document, "div", "mc-mid");
                Element id = AuiDom.create(document, "div", "mc-id");
                String display = model.name == null || model.name.isBlank() ? model.id : model.name;
                id.setTextContent(display == null ? "" : display);
                mid.appendChild(id);
                if (model.id != null && !model.id.equals(display)) {
                    Element raw = AuiDom.create(document, "div", "mc-raw");
                    raw.setTextContent(model.id);
                    mid.appendChild(raw);
                }
                row.appendChild(pick);
                row.appendChild(mid);
                if (model.contextLength != null && model.contextLength > 0) {
                    Element ctx = AuiDom.create(document, "span", model.contextManual ? "mc-ctx manual" : "mc-ctx");
                    ctx.setTextContent(compactTokens(model.contextLength));
                    ctx.setAttribute("title", Component.translatable("minesystem.sources.field.modelContext").getString());
                    row.appendChild(ctx);
                }
                if (Boolean.TRUE.equals(model.supportsTools)) {
                    Element tools = AuiDom.create(document, "span", "mc-ctx tools");
                    tools.setTextContent(Component.translatable("minesystem.sources.toolsBadge").getString());
                    row.appendChild(tools);
                }
                if (source.cachedModel(model.id) == null) {
                    Element mark = AuiDom.create(document, "span", "mc-note");
                    mark.setTextContent(Component.translatable("minesystem.sources.manualModel").getString());
                    row.appendChild(mark);
                }
                Element expand = AuiDom.create(document, "button", "mc-del");
                expand.setAttribute("type", "button");
                expand.setAttribute("data-expand", model.id);
                expand.setAttribute("aria-expanded", Boolean.toString(expanded));
                // A chevron drawn from two borders, turned to point up while the editor is open.
                Element chevron = AuiDom.create(document, "span", "chev");
                chevron.setInlineStyleProperty("transform", expanded ? "rotate(-135deg)" : "rotate(45deg)");
                expand.appendChild(chevron);
                row.appendChild(expand);
                Element remove = AuiDom.create(document, "button", "mc-del");
                remove.setAttribute("type", "button");
                remove.setAttribute("data-remove", model.id);
                remove.setTextContent("×");
                remove.setAttribute("title", Component.translatable("minesystem.sources.removeModel").getString());
                row.appendChild(remove);
                list.appendChild(row);

                Element editor = AuiDom.create(document, "div", "model-editor");
                editor.setAttribute("data-model-editor", model.id);
                if (!expanded) editor.setInlineStyleProperty("display", "none");
                Element ctxField = modelField(document, model.id, "context",
                        Component.translatable("minesystem.sources.field.modelContext").getString(),
                        model.contextManual ? Integer.toString(model.contextLength) : "",
                        model.contextLength == null || model.contextLength <= 0 ? "" : Integer.toString(model.contextLength));
                Element maxField = modelField(document, model.id, "maxTokens",
                        Component.translatable("minesystem.sources.field.modelMaxTokens").getString(),
                        model.maxTokensManual ? Integer.toString(model.maxTokens) : "",
                        model.maxTokens == null || model.maxTokens <= 0 ? "" : Integer.toString(model.maxTokens));
                editor.appendChild(ctxField);
                editor.appendChild(maxField);
                list.appendChild(editor);
            }
            AuiDom.childrenChanged(list);
        });
    }


    /**
     * A context window as the reference prints it: "1M", "128k", "200k", "32k". Powers of two read in
     * binary units (1048576 is "1M", 131072 is "128k"), everything else in decimal.
     */
    static String compactTokens(int tokens) {
        if (tokens <= 0) return "";
        if (tokens % 1_048_576 == 0) return tokens / 1_048_576 + "M";
        if (tokens % 1024 == 0 && tokens < 1_048_576) return tokens / 1024 + "k";
        if (tokens >= 1_000_000) {
            String value = String.format(java.util.Locale.ROOT, "%.1f", tokens / 1_000_000.0);
            return (value.endsWith(".0") ? value.substring(0, value.length() - 2) : value) + "M";
        }
        if (tokens >= 1000) return Math.round(tokens / 1000.0) + "k";
        return Integer.toString(tokens);
    }

    /** Applies every open per-model editor without touching fields hidden in collapsed rows. */
    public static void applyModelEditors(Document document, LlmSource source) {
        Element list = byId(document, MODELS_ID);
        if (list == null || source == null) return;
        applyModelEditors(list, source);
    }

    private static void applyModelEditors(Element element, LlmSource source) {
        if (element.getAttribute("data-model-editor") != null
                && "none".equals(element.getInlineStylePropertyValue("display"))) return;
        String contextModel = element.getAttribute("data-model-context");
        String maxModel = element.getAttribute("data-model-maxTokens");
        if (contextModel != null && !contextModel.isBlank()) {
            source.setModelContext(contextModel, parseIntOrZero(element.getValue()));
        } else if (maxModel != null && !maxModel.isBlank()) {
            source.setModelMaxTokens(maxModel, parseIntOrZero(element.getValue()));
        }
        for (Element child : element.getChildren()) applyModelEditors(child, source);
    }

    /** Refreshes the local HUD preview from current settings and the latest real reply. */
    public static void previewInterfaceFields(Document document) {
        refreshHudPreview(document);
    }

    /** Updates the audio subsection selector without rebuilding the document. */
    public static void markAudioSection(Document document, String section) {
        activeAudioSection = section == null ? "input" : section;
        showAudioSection(document, activeAudioSection);
    }

    public static String activeAudioSection() {
        return activeAudioSection;
    }

    public static void setPersistedStatus(Document document, boolean success) {
        setStatusState(document, success ? "saved" : "error");
    }

    /** Writes a source-list removal confirmation state without rebuilding the list. */
    public static void setRemoveConfirmation(Element button, boolean confirm) {
        if (button == null) return;
        if (confirm) {
            button.setAttribute("data-confirm", "true");
            button.setAttribute("class", "btn danger confirm-remove");
            button.setTextContent(Component.translatable("minesystem.sources.confirmRemove").getString());
        } else {
            button.removeAttribute("data-confirm");
            button.setAttribute("class", "btn danger");
            button.setTextContent(Component.translatable("minesystem.sources.remove").getString());
        }
        // The confirming look is inline: the class token is kept for tests, but a class change is not
        // recomputed by this engine, so on its own it never showed.
        paintConfirm(button, confirm);
    }

    /** Displays a connection-test outcome without changing activation state. */
    public static void setConnectionResult(Document document, boolean success, String detail) {
        setError(document, success ? "" : (detail == null ? "" : detail));
        setStatusKey(document, success ? "minesystem.sources.status.connectionOk"
                : "minesystem.sources.status.connectionFailed");
    }
    private static void paintConfirm(Element button, boolean confirm) {
        if (confirm) {
            button.setInlineStyleProperty("background", "#8E2F3A");
            button.setInlineStyleProperty("border-color", "#8E2F3A");
            button.setInlineStyleProperty("color", "#FFFFFF");
        } else {
            button.removeInlineStyleProperty("background");
            button.removeInlineStyleProperty("border-color");
            button.removeInlineStyleProperty("color");
        }
        AuiDom.touch(button);
    }

    private static Element modelField(Document document, String modelId, String kind,
                                      String labelText, String value, String placeholder) {
        Element field = AuiDom.create(document, "div", "field");
        Element label = AuiDom.create(document, "label", null);
        label.setTextContent(labelText);
        Element ctl = AuiDom.create(document, "span", "ctl");
        Element input = AuiDom.create(document, "input", null);
        input.setAttribute("type", "text");
        input.setAttribute("data-editor", "true");
        input.setAttribute("data-model-" + kind, modelId);
        input.setAttribute("placeholder", placeholder);
        input.setValue(value);
        ctl.appendChild(input);
        field.appendChild(label);
        field.appendChild(ctl);
        return field;
    }

    private static void setModelRemoveConfirmation(Element element, String modelId, boolean confirm) {
        if (modelId.equals(element.getAttribute("data-remove"))) {
            if (confirm) {
                element.setAttribute("data-confirm", "true");
                element.setAttribute("class", "mc-del confirm-remove");
                element.setTextContent("?");
                paintConfirm(element, true);
            } else {
                element.removeAttribute("data-confirm");
                element.setAttribute("class", "mc-del");
                element.setTextContent("×");
                paintConfirm(element, false);
            }
        }
        for (Element child : element.getChildren()) setModelRemoveConfirmation(child, modelId, confirm);
    }

    private static void clearModelRemoveConfirmations(Element element) {
        if ("true".equals(element.getAttribute("data-confirm"))) {
            element.removeAttribute("data-confirm");
            element.setAttribute("class", "mc-del");
            element.setTextContent("×");
            paintConfirm(element, false);
        }
        for (Element child : element.getChildren()) clearModelRemoveConfirmations(child);
    }

    public static void setModelRemoveConfirmation(Document document, String modelId, boolean confirm) {
        Element list = byId(document, MODELS_ID);
        if (list == null || modelId == null) return;
        if (confirm) clearModelRemoveConfirmations(list);
        setModelRemoveConfirmation(list, modelId, confirm);
    }

    /** Reads the id off a clicked element's own attribute. */
    public static String clickedAttr(com.sighs.apricityui.event.Event event, String attr) {
        if (event == null) return null;
        Object target = event.target;
        if (!(target instanceof Element element)) return null;
        for (Element at = element; at != null; at = at.parentElement) {
            String value = at.getAttribute(attr);
            if (value != null && !value.isBlank()) return value;
        }
        return null;
    }

    public static void showSource(Document document, LlmSource source) {
        showSource(document, source, "");
    }

    public static void showSource(Document document, LlmSource source, String expandedModelId) {
        if (source == null) return;
        setValue(document, NAME_ID, source.name);
        setValue(document, BASE_URL_ID, source.baseUrl);
        setKeyRevealed(document, source, false);
        selectOption(document, PROTOCOL_ID, source.protocol);
        renderModels(document, source, toolsOnly(document), expandedModelId);
        refreshModelContext(document, source);
        updateBaseUrlPreview(document, source);
        updateModelMeta(document, source);
        toggleAll(document, new String[]{"selectedModelFields"}, true);
    }

    /**
     * Points the context field at the selected model.
     *
     * <p>The window is per model, and the list is the selector, so this field edits whichever model is
     * selected - the same field for every model rather than one control per row, which would be a wall
     * of inputs for a fetched catalog.
     */
    public static void refreshModelContext(Document document, LlmSource source) {
        Element field = byId(document, MODEL_CONTEXT_ID);
        if (field == null || source == null) return;
        ModelInfo selected = source.findModel(source.currentModel);
        int value = selected != null && selected.contextLength != null ? selected.contextLength : 0;
        setValue(document, MODEL_CONTEXT_ID, value > 0 ? Integer.toString(value) : "");
        int maxTokens = selected != null && selected.maxTokens != null ? selected.maxTokens : 0;
        setValue(document, MODEL_MAX_TOKENS_ID, maxTokens > 0 ? Integer.toString(maxTokens) : "");
        String note;
        if (selected == null) {
            // No model selected, so there is nothing for the number to describe.
            note = Component.translatable("minesystem.sources.modelContext.none").getString();
        } else if (selected.contextManual) {
            note = Component.translatable("minesystem.sources.modelContext.manual").getString();
        } else if (value > 0) {
            note = Component.translatable("minesystem.sources.modelContext.fetched").getString();
        } else {
            note = Component.translatable("minesystem.sources.modelContext.blank").getString();
        }
        Element noteEl = byId(document, MODEL_CONTEXT_NOTE_ID);
        if (noteEl != null) noteEl.setTextContent(note);

        // The reply limit is never "unknown" the way the window can be: a request has to state a number,
        // so blank means the default is in use rather than no limit.
        String maxNote;
        if (selected == null) {
            maxNote = Component.translatable("minesystem.sources.modelTokens.none").getString();
        } else if (selected.maxTokensManual) {
            maxNote = Component.translatable("minesystem.sources.modelTokens.manual",
                    LlmSource.DEFAULT_MAX_TOKENS).getString();
        } else {
            maxNote = Component.translatable("minesystem.sources.modelTokens.blank",
                    LlmSource.DEFAULT_MAX_TOKENS).getString();
        }
        Element maxNoteEl = byId(document, MODEL_MAX_TOKENS_NOTE_ID);
        if (maxNoteEl != null) maxNoteEl.setTextContent(maxNote);
        updateBaseUrlPreview(document, source);
    }

    /**
     * What the API key field shows: the real value when revealed, dots otherwise.
     *
     * <p>AUI's {@code Input} has no password mode - its kinds are text, number, colour, button,
     * checkbox, radio, file, range and hidden - so {@code type="password"} would render the key in
     * clear. The mask is therefore applied to the value itself, and the field is never masked while it
     * has focus: a masked field cannot be edited, since the caret would land on dots that stand for
     * nothing.
     *
     * <p>A pure function of the key and the reveal state, so the rule is checkable without a document.
     * The mask is a fixed width rather than one dot per character: the length of a key is itself
     * something not to put on screen.
     */
    public static String keyDisplay(String apiKey, boolean revealed) {
        if (revealed) return apiKey == null ? "" : apiKey;
        return apiKey == null || apiKey.isBlank() ? "" : MASK;
    }

    static final String MASK = "••••••••••••";

    /**
     * Which key fields are currently revealed, by field id.
     *
     * <p>Per field rather than one flag, because the page holds three of them - the chat source's, the
     * ASR one and the TTS one - and revealing one must not reveal another. Session state only: it is
     * never written to disk.
     */
    private static final java.util.Set<String> revealedKeys = new java.util.HashSet<>();

    public static boolean keyRevealed(String fieldId) {
        return revealedKeys.contains(fieldId);
    }

    /** Whether a field holds the caret. AUI tracks this on the element and on the document's ring. */
    public static boolean isFocused(Document document, Element field) {
        return field != null
                && (field.isFocus || (document != null && document.getFocusedElement() == field));
    }

    /** HTML input type for an API key field: {@code "text"} when revealed, {@code "password"} when hidden. */
    public static String keyInputType(boolean revealed) {
        return revealed ? "text" : "password";
    }

    /**
     * Applies only the visibility mode ({@code type="text"} vs {@code type="password"}) and eye button
     * label without touching the input's value, so toggling mid-edit never overwrites typed characters.
     */
    private static void applyKeyVisibility(Document document, String fieldId, String eyeId, boolean revealed) {
        if (revealed) revealedKeys.add(fieldId);
        else revealedKeys.remove(fieldId);
        Element field = byId(document, fieldId);
        if (field != null) {
            Document.runWithContext(document, () -> {
                field.setAttribute("type", keyInputType(revealed));
                field.invalidateStyle();
                AuiDom.touch(field);
            });
        }
        Element eye = byId(document, eyeId);
        if (eye != null) {
            eye.setTextContent(Component.translatable(revealed
                    ? "minesystem.sources.hideKey"
                    : "minesystem.sources.showKey").getString());
        }
    }

    /** Toggles reveal/mask mode for one API key field in place without clobbering unsaved edits. */
    public static void toggleKeyRevealed(Document document, String fieldId, String eyeId) {
        applyKeyVisibility(document, fieldId, eyeId, !keyRevealed(fieldId));
    }

    /**
     * Populates a key field with its real value and sets its reveal state via native {@code type="password"}
     * vs {@code type="text"}. Focusing or selecting the field while hidden keeps rendering {@code '*'}
     * masks and never leaks plaintext or overwrites in-progress edits.
     */
    public static void setKeyRevealed(Document document, String fieldId, String eyeId,
                                      String apiKey, boolean revealed) {
        setValue(document, fieldId, apiKey == null ? "" : apiKey);
        applyKeyVisibility(document, fieldId, eyeId, revealed);
    }

    /** Convenience for the chat source's own key field. */
    public static void setKeyRevealed(Document document, LlmSource source, boolean revealed) {
        setKeyRevealed(document, API_KEY_ID, KEY_EYE_ID,
                source == null ? "" : source.apiKey, revealed);
    }

    /**
     * Re-syncs the field's reveal mode from {@link #revealedKeys} without ever auto-revealing on focus.
     */
    public static void refreshKeyField(Document document, String fieldId, String apiKey) {
        Element field = byId(document, fieldId);
        if (field == null) return;
        boolean revealed = revealedKeys.contains(fieldId);
        Document.runWithContext(document, () -> {
            field.setAttribute("type", keyInputType(revealed));
            if (!isFocused(document, field)) {
                AuiDom.setControlValue(field, apiKey == null ? "" : apiKey);
            }
            field.invalidateStyle();
            AuiDom.touch(field);
        });
    }

    /** Convenience for the chat source's own key field. */
    public static void refreshKeyField(Document document, LlmSource source) {
        if (source == null) return;
        refreshKeyField(document, API_KEY_ID, source.apiKey);
    }

    /**
     * Whether a field's contents are a real edit rather than a mask left in place.
     *
     * <p>A masked value is not the key, so writing it back would replace a real key with dots the first
     * time any other field was edited - and every field edit saves the source.
     */
    public static boolean keyWasEdited(String fieldValue) {
        return !MASK.equals(fieldValue);
    }

    /**
     * @deprecated replaced by {@link #renderModels}: the model set is a list now, not a dropdown.
     *             Kept as a bridge for callers not yet moved over; do not add new ones.
     */
    @Deprecated
    public static void fillModels(Document document, LlmSource source, boolean toolsOnly) {
        renderModels(document, source);
    }

    /** Shows metadata for the model currently in use. */
    public static void updateModelMeta(Document document, LlmSource source) {
        Element meta = byId(document, MODEL_META_ID);
        if (meta == null || source == null) return;
        String current = source.currentModel;
        String summary = "";
        if (current != null && !current.isBlank()) {
            ModelInfo model = source.findModel(current);
            if (model == null) model = source.cachedModel(current);
            if (model != null) summary = model.metadataSummary();
        }
        AuiDom.setText(meta, summary);
    }

    // ---- the proactive tab -------------------------------------------------

    /** The four HUD corners, in the order the selector shows them. */
    static final java.util.List<String> CORNERS =
            java.util.List.of("bottom_right", "bottom_left", "top_right", "top_left");

    /** Fills the selector with the corners, once. */
    public static void fillCorners(Document document) {
        Element select = byId(document, IFACE_CORNER_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String corner : CORNERS) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", corner);
                option.setTextContent(Component.translatable(
                        "minesystem.iface.corner." + corner).getString());
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
        fillHudChoices(document, IFACE_MODE_ID, java.util.List.of("subtitle", "bubble"), "minesystem.iface.mode.");
        fillHudChoices(document, IFACE_PIN_SIDE_ID, java.util.List.of("left", "right"), "minesystem.iface.pinSide.");
        fillHudChoices(document, IFACE_UI_SCALE_ID, AisysPageScale.PRESETS, "minesystem.iface.uiScale.");
    }

    private static void fillHudChoices(Document document, String id, java.util.List<String> values, String prefix) {
        Element select = byId(document, id);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String value : values) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", value);
                option.setTextContent(Component.translatable(prefix + value).getString());
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
    }

    /**
     * Fills and reads the proactive tab.
     *
     * <p>The values live in ProactiveSettings (its own file, not the TOML config), so reading them goes
     * through that object and saving is an explicit button - unlike the interface tab, whose values are
     * config entries that apply as they are committed.
     */
    public static void showProactiveTab(Document document) {
        ProactiveSettings settings = com.minesystem.AisysMod.getProactiveSettings();
        if (settings == null) {
            AisysProactiveUi.setError(document, "proactive settings unavailable");
            return;
        }
        AisysProactiveUi.localize(document);
        AisysProactiveUi.show(document, settings);
        Persona persona = PersonaRegistry.active();
        AisysProactiveUi.showPersona(document, persona);
        ProactiveController controller = com.minesystem.AisysMod.getProactive();
        AisysProactiveUi.showReason(document,
                controller == null ? "" : controller.lastRefusal(),
                controller != null && controller.hasCandidate());
        AisysProactiveUi.setError(document, "");
    }

    /** Commits the proactive form, used when leaving the tab and from its save button. */
    public static boolean commitProactive(Document document) {
        ProactiveSettings settings = com.minesystem.AisysMod.getProactiveSettings();
        if (settings == null) return false;
        AisysProactiveUi.apply(document, settings);
        return settings.save();
    }

    // ---- the interface tab ------------------------------------------------

    /**
     * Fills the interface tab from the config.
     *
     * <p>These were TOML-only: HUD size and the bubble's timing are the two settings a player is most
     * likely to want to change, and changing them meant finding and editing a config file.
     */
    public static void showInterfaceTab(Document document) {
        fillCorners(document);
        selectOption(document, IFACE_MODE_ID, AisysConfig.HUD_MODE.get());
        setValue(document, IFACE_SPEED_ID, Integer.toString(AisysConfig.HUD_SUBTITLE_SPEED.get()));
        selectOption(document, IFACE_PIN_SIDE_ID, AisysConfig.HUD_PIN_SIDE.get());
        selectOption(document, IFACE_UI_SCALE_ID, AisysPageScale.normalizePreset(
                configOr(AisysConfig.HUD_UI_SCALE::get, AisysPageScale.PRESET_AUTO)));
        selectOption(document, IFACE_CORNER_ID, AisysConfig.HUD_CORNER.get());
        setValue(document, IFACE_SIZE_ID, Integer.toString(AisysConfig.HUD_SIZE.get()));
        int stay = AisysConfig.HUD_BUBBLE_SECONDS.get();
        setValue(document, IFACE_BUBBLE_ID, Integer.toString(stay));
        setChecked(document, IFACE_STAY_ID, stay == 0);
        fillNoticeSettings(document);
        setValue(document, IFACE_PREVIEW_ID, Integer.toString(AisysConfig.HUD_PREVIEW_CHARS.get()));
        setValue(document, IFACE_SPEAK_ID, Integer.toString(configOr(AisysConfig.SPEAK_LIMIT::get,
                com.minesystem.agent.SpeakTool.DEFAULT_LIMIT)));
        setText(document, IFACE_NOTE_ID, Component.translatable("minesystem.iface.note").getString());
        refreshHudPreview(document);
        paintInterfaceChoices(document);
    }

    /** A segmented button was pressed: writes the hidden select it stands for and repaints the track. */
    public static void chooseInterfaceOption(Document document, String selectId, String value) {
        selectOption(document, selectId, value);
        paintInterfaceChoices(document);
    }

    /** − / + beside the reading speed, clamped to the range the config accepts. */
    public static void stepInterfaceSpeed(Document document, int delta) {
        int speed = clampField(read(document, IFACE_SPEED_ID), configOr(AisysConfig.HUD_SUBTITLE_SPEED::get, 8), 4, 16);
        setValue(document, IFACE_SPEED_ID, Integer.toString(Math.max(4, Math.min(16, speed + delta))));
        paintInterfaceChoices(document);
    }

    /**
     * Paints the interface tab's choices from the form's current values: the chosen segment of each
     * track, which group belongs to the chosen presentation (reading speed for the subtitle strip, the
     * corner settings for the bubble), and the one-line explanations under them.
     */
    public static void paintInterfaceChoices(Document document) {
        if (document == null || document.isDisposed()) return;
        boolean dark = AisysPageTheme.isNight(document);
        Element modeSelect = byId(document, IFACE_MODE_ID);
        String mode = modeSelect == null ? "" : valueOf(modeSelect);
        if (!"subtitle".equals(mode) && !"bubble".equals(mode)) mode = configOr(AisysConfig.HUD_MODE::get, "subtitle");
        boolean subtitle = !"bubble".equals(mode);
        paintPill(byId(document, IFACE_MODE_SUBTITLE_ID), subtitle, dark);
        paintPill(byId(document, IFACE_MODE_BUBBLE_ID), !subtitle, dark);
        Element pinSelect = byId(document, IFACE_PIN_SIDE_ID);
        String side = pinSelect == null ? "" : valueOf(pinSelect);
        if (!"left".equals(side) && !"right".equals(side)) side = configOr(AisysConfig.HUD_PIN_SIDE::get, "right");
        boolean left = "left".equals(side);
        paintPill(byId(document, IFACE_PIN_LEFT_ID), left, dark);
        paintPill(byId(document, IFACE_PIN_RIGHT_ID), !left, dark);
        Element scaleSelect = byId(document, IFACE_UI_SCALE_ID);
        String scaleVal = scaleSelect == null ? "" : valueOf(scaleSelect);
        if (scaleVal == null || scaleVal.isBlank()) {
            scaleVal = configOr(AisysConfig.HUD_UI_SCALE::get, AisysPageScale.PRESET_AUTO);
        }
        String uiScale = AisysPageScale.normalizePreset(scaleVal);
        paintPill(byId(document, IFACE_SCALE_SMALL_ID), AisysPageScale.PRESET_SMALL.equals(uiScale), dark);
        paintPill(byId(document, IFACE_SCALE_AUTO_ID), AisysPageScale.PRESET_AUTO.equals(uiScale), dark);
        paintPill(byId(document, IFACE_SCALE_LARGE_ID), AisysPageScale.PRESET_LARGE.equals(uiScale), dark);
        paintPill(byId(document, IFACE_SCALE_XLARGE_ID), AisysPageScale.PRESET_XLARGE.equals(uiScale), dark);
        // The HUD is the pinned window only now (docs/DESIGN_HUD_TRACKER.html): no presentation to choose,
        // no reading speed or corner bubble to set. The groups stay in the form, hidden.
        showGroup(document, "ifaceModeGroup", false);
        showGroup(document, "ifaceSpeedGroup", false);
        showGroup(document, "ifaceBubbleGroup", false);
        setText(document, "ifaceModeNote", "minesystem.iface.mode.note." + (subtitle ? "subtitle" : "bubble"));
        int speed = clampField(read(document, IFACE_SPEED_ID), configOr(AisysConfig.HUD_SUBTITLE_SPEED::get, 8), 4, 16);
        AuiDom.setText(byId(document, "ifaceSpeedNote"), Component.translatable("minesystem.iface.speed.note",
                speedNoteSeconds(speed)).getString());
        setText(document, "ifacePinNote", "minesystem.iface.pinSide.note");
        setText(document, "ifaceUiScaleNote", "minesystem.iface.uiScale.note");
        paintNoticeSwitches(document);
    }

    /** Switch button id backing one interface checkbox. */
    public static String noticeSwitchId(String checkboxId) {
        return checkboxId + "Switch";
    }

    /** Toggles one interface switch's hidden checkbox and repaints the tab's switches. */
    public static void toggleInterfaceSwitch(Document document, String checkboxId) {
        if (document == null || document.isDisposed() || checkboxId == null) return;
        setChecked(document, checkboxId, !checked(document, checkboxId));
        paintNoticeSwitches(document);
    }

    /** Paints all Opus pill switches on the interface tab and dims sub-options when the dock is off. */
    public static void paintNoticeSwitches(Document document) {
        if (document == null || document.isDisposed()) return;
        boolean dark = AisysPageTheme.isNight(document);
        for (String[] field : IFACE_NOTICE_FIELDS) {
            AisysProactiveUi.paintSwitch(byId(document, noticeSwitchId(field[0])), checked(document, field[0]), dark);
        }
        Element subs = byId(document, "ifaceNoticeSubs");
        if (subs != null) {
            boolean dockOn = checked(document, "ifaceNoticeDock");
            subs.setInlineStyleProperty("opacity", dockOn ? "1" : "0.48");
            AuiDom.touch(subs);
        }
    }

    /** "A 20-character sentence stays about X s": the subtitle timeline's own dwell, one decimal. */
    static String speedNoteSeconds(int speed) {
        long millis = com.minesystem.avatar.HudSentenceTimeline.dwellMillis(20, speed, 1600L);
        return String.format(java.util.Locale.ROOT, "%.1f", millis / 1000.0);
    }

    /** A config value, or the default when the config is not loaded (the page's DOM tests). */
    private static <T> T configOr(java.util.function.Supplier<T> value, T fallback) {
        try {
            T read = value.get();
            return read == null ? fallback : read;
        } catch (RuntimeException notLoaded) {
            return fallback;
        }
    }

    private static void showGroup(Document document, String id, boolean show) {
        Element group = byId(document, id);
        if (group == null) return;
        String wanted = show ? "flex" : "none";
        if (wanted.equals(group.getInlineStylePropertyValue("display"))) return;
        Document.runWithContext(document, () -> group.setInlineStyleProperty("display", wanted));
        if (group.parentElement != null) {
            com.minesystem.client.ui.AuiDom.invalidateLayoutSubtree(group.parentElement);
            AuiDom.childrenChanged(group.parentElement);
        }
    }

    /** Keep form mapping separate from disk writes and preview side effects. */
    static void fillNoticeSettings(Document document) {
        for (String[] field : IFACE_NOTICE_FIELDS) {
            boolean value = configOr(() -> noticeValue(field[0]).get(),
                    !"ifaceNoticeUnlocks".equals(field[0]) && !"ifaceNoticeAlsoChat".equals(field[0]));
            setChecked(document, field[0], value);
        }
        paintNoticeSwitches(document);
    }

    static void applyNoticeSettings(Document document) {
        for (String[] field : IFACE_NOTICE_FIELDS) {
            if (byId(document, field[0]) != null) noticeValue(field[0]).set(checked(document, field[0]));
        }
    }

    public static boolean commitInterface(Document document) {
        String mode = valueOf(byId(document, IFACE_MODE_ID));
        if ("subtitle".equals(mode) || "bubble".equals(mode)) AisysConfig.HUD_MODE.set(mode);
        AisysConfig.HUD_SUBTITLE_SPEED.set(clampField(read(document, IFACE_SPEED_ID),
                AisysConfig.HUD_SUBTITLE_SPEED.get(), 4, 16));
        String pinSide = valueOf(byId(document, IFACE_PIN_SIDE_ID));
        if ("left".equals(pinSide) || "right".equals(pinSide)) AisysConfig.HUD_PIN_SIDE.set(pinSide);
        String uiScale = valueOf(byId(document, IFACE_UI_SCALE_ID));
        if (uiScale != null && !uiScale.isBlank()) {
            AisysConfig.HUD_UI_SCALE.set(AisysPageScale.normalizePreset(uiScale));
        }
        String corner = valueOf(byId(document, IFACE_CORNER_ID));
        if (corner != null && CORNERS.contains(corner)) AisysConfig.HUD_CORNER.set(corner);
        AisysConfig.HUD_SIZE.set(clampField(read(document, IFACE_SIZE_ID), AisysConfig.HUD_SIZE.get(), 16, 320));
        int bubble = checked(document, IFACE_STAY_ID) ? 0
                : clampField(read(document, IFACE_BUBBLE_ID), AisysConfig.HUD_BUBBLE_SECONDS.get(), 1, 300);
        AisysConfig.HUD_BUBBLE_SECONDS.set(bubble);
        applyNoticeSettings(document);
        AisysConfig.HUD_PREVIEW_CHARS.set(clampField(read(document, IFACE_PREVIEW_ID),
                AisysConfig.HUD_PREVIEW_CHARS.get(), 10, 400));
        AisysConfig.SPEAK_LIMIT.set(clampField(read(document, IFACE_SPEAK_ID), AisysConfig.SPEAK_LIMIT.get(),
                com.minesystem.agent.SpeakTool.MIN_LIMIT, com.minesystem.agent.SpeakTool.MAX_LIMIT));
        try {
            AisysConfig.SPEC.save();
        } catch (RuntimeException failure) {
            return false;
        }
        com.minesystem.avatar.HudAvatar hud = com.minesystem.AisysMod.getHudAvatar();
        if (hud != null) hud.applyLayout();
        refreshHudPreview(document);
        return true;
    }

    public static void refreshHudPreview(Document document) {
        com.minesystem.persona.Persona persona = PersonaRegistry.active();
        String src = com.minesystem.avatar.AisysPortrait.textureSrcFor(persona);
        String line = "";
        com.minesystem.chat.ChatStore store = com.minesystem.AisysMod.getChatStore();
        com.google.gson.JsonObject latest = store == null ? null : store.latestSpokenReply();
        if (latest != null && latest.has("content") && !latest.get("content").isJsonNull()) {
            try { line = latest.get("content").getAsString(); } catch (RuntimeException ignored) { line = ""; }
        }
        line = ExpressionTagStream.stripLeadingTag(line);
        if (line.isBlank()) line = Component.translatable("minesystem.iface.preview.noRealLine").getString();
        String corner = valueOf(byId(document, IFACE_CORNER_ID));
        if (corner == null || !CORNERS.contains(corner)) corner = AisysConfig.HUD_CORNER.get();
        int pixels = clampField(read(document, IFACE_SIZE_ID), AisysConfig.HUD_SIZE.get(), 16, 320);
        int chars = clampField(read(document, IFACE_PREVIEW_ID), AisysConfig.HUD_PREVIEW_CHARS.get(), 10, 400);
        boolean keep = checked(document, IFACE_STAY_ID);
        Element durationField = byId(document, IFACE_BUBBLE_ID);
        if (durationField != null) {
            if (keep) durationField.setAttribute("disabled", "disabled");
            else durationField.removeAttribute("disabled");
        }
        int seconds = keep ? 0 : clampField(read(document, IFACE_BUBBLE_ID),
                Math.max(1, AisysConfig.HUD_BUBBLE_SECONDS.get()), 1, 300);
        // Always the timeline presentation: the corner bubble is retired.
        String mode = "subtitle";
        int speed = clampField(read(document, IFACE_SPEED_ID), AisysConfig.HUD_SUBTITLE_SPEED.get(), 4, 16);
        String pinSide = valueOf(byId(document, IFACE_PIN_SIDE_ID));
        if (!"left".equals(pinSide) && !"right".equals(pinSide)) pinSide = AisysConfig.HUD_PIN_SIDE.get();
        if (!SettingsHudPreview.frame(document, src, line, corner, pixels, chars, seconds,
                mode, speed, pinSide, System.currentTimeMillis())) return;
        setText(document, HUD_PREVIEW_CAPTION_ID, "minesystem.iface.pinSide." + pinSide);
    }

    /**
     * Clamps a field's value into the range the config accepts.
     *
     * <p>Blank and unparseable are told apart from a typed number, which matters for one field: the
     * bubble's 0 is a legal value meaning "stay until the next reply", while an empty field means "leave it
     * alone". An earlier version treated both as empty and a typed 0 was silently replaced by the previous
     * value - so the setting could not be set to 0 at all.
     *
     * @param raw      the field's text, or null/blank when nothing was entered
     * @param fallback the value to keep when the field is blank or not a number
     */
    static int clampField(String raw, int fallback, int min, int max) {
        if (raw == null || raw.isBlank()) return fallback;
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException notANumber) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static void setStatus(Document document, String translationKey, Object... args) {
        Element status = byId(document, STATUS_ID);
        if (status == null) return;
        AuiDom.setText(status, Component.translatable(translationKey, args).getString());
    }

    public static void setStatusKey(Document document, String translationKey) {
        setStatus(document, translationKey);
    }
    public static void setStatusState(Document document, String state) {
        Element status = byId(document, STATUS_ID);
        if (status == null) return;
        status.setAttribute("data-state", state);
        setStatusText(document, Component.translatable("minesystem.settings.status." + state).getString());
    }

    public static void setStatusText(Document document, String text) {
        AuiDom.setText(byId(document, STATUS_ID), text);
    }

    public static void setError(Document document, String text) {
        AuiDom.setText(byId(document, ERROR_ID), text);
    }

    // ---- form reads -------------------------------------------------------

    public static String read(Document document, String id) {
        Element element = byId(document, id);
        if (element == null) return "";
        String value = element.getValue();
        return value == null ? "" : value.trim();
    }

    /**
     * The model the source has selected.
     *
     * <p>Read from the source rather than from a control: the model is chosen by clicking a row in the
     * list, and the list is rendered from the source, so the source is the record.
     */
    public static String selectedModel(Document document, LlmSource source) {
        return source == null || source.currentModel == null ? "" : source.currentModel;
    }

    public static String selectedProtocol(Document document) {
        Element select = byId(document, PROTOCOL_ID);
        return select == null ? ChatProtocol.OPENAI_CHAT : valueOf(select);
    }

    /** Sets the tools-only filter and paints its switch. */
    public static void setToolsOnly(Document document, boolean value) {
        setChecked(document, TOOLS_ONLY_ID, value);
        AisysProactiveUi.paintSwitch(byId(document, TOOLS_ONLY_SWITCH_ID), value, AisysPageTheme.isNight(document));
    }

    public static boolean toolsOnly(Document document) {
        Element box = byId(document, TOOLS_ONLY_ID);
        return box != null && box.isChecked();
    }

    /**
     * Updates the live resolved endpoint preview under {@code #baseUrl}.
     * Reads the current protocol and base URL directly from the DOM so unsaved edits reflect immediately.
     */
    public static void updateBaseUrlPreview(Document document, LlmSource source) {
        Element noteEl = byId(document, BASE_URL_NOTE_ID);
        if (noteEl == null) return;
        String protocol = selectedProtocol(document);
        String baseUrl = read(document, BASE_URL_ID);
        String model = source == null || source.currentModel == null ? "" : source.currentModel.strip();
        if (baseUrl.isBlank() && source != null && "dsh".equalsIgnoreCase(source.preset)) {
            String live = source.toSpec().baseUrl();
            if (live != null && !live.isBlank()) baseUrl = live;
        }
        if (baseUrl.isBlank()) {
            noteEl.setTextContent(Component.translatable("minesystem.sources.baseUrlTip").getString());
            return;
        }
        String chatUrl = previewEndpoint(protocol, baseUrl, model);
        String modelsUrl = previewModelsEndpoint(protocol, baseUrl);
        noteEl.setTextContent(Component.translatable("minesystem.sources.baseUrlPreview", chatUrl, modelsUrl).getString());
    }

    private static final java.util.regex.Pattern PREVIEW_PASTED_TAIL = java.util.regex.Pattern.compile(
            "(?:/chat/completions|/responses|/messages|/models/[^/?#]+:(?:stream)?[Gg]enerateContent|/models)(?:\\?.*)?$");
    private static final java.util.regex.Pattern PREVIEW_GEMINI_VERSION = java.util.regex.Pattern.compile(
            ".*/v[0-9]+(?:beta[0-9]*|alpha[0-9]*)?$");

    /** Computes the resolved streaming chat URL without touching {@code llm/}. */
    public static String previewEndpoint(String protocolId, String rawBaseUrl, String rawModel) {
        String trimmed = rawBaseUrl == null ? "" : rawBaseUrl.strip();
        if (trimmed.isEmpty()) return "";
        if (trimmed.endsWith("#")) {
            return trimmed.substring(0, trimmed.length() - 1).strip();
        }
        String protocol = protocolId == null || protocolId.isBlank() ? ChatProtocol.OPENAI_CHAT : protocolId;
        String base = normalizePreviewBase(protocol, trimmed);
        if (ChatProtocol.GEMINI.equals(protocol)) {
            String model = rawModel == null ? "" : rawModel.strip();
            if (model.startsWith("models/")) model = model.substring(7);
            if (model.isEmpty()) model = "<model>";
            return base + "/models/" + model + ":streamGenerateContent?alt=sse";
        }
        String suffix = switch (protocol) {
            case ChatProtocol.OPENAI_RESPONSES -> "/responses";
            case ChatProtocol.ANTHROPIC_MESSAGES -> "/messages";
            default -> "/chat/completions";
        };
        return base + suffix;
    }

    /** Computes the resolved model-catalog URL without touching {@code llm/}. */
    public static String previewModelsEndpoint(String protocolId, String rawBaseUrl) {
        String trimmed = rawBaseUrl == null ? "" : rawBaseUrl.strip();
        if (trimmed.isEmpty()) return "";
        if (trimmed.endsWith("#")) {
            return derivePreviewModelsFromLiteral(trimmed.substring(0, trimmed.length() - 1).strip());
        }
        String protocol = protocolId == null || protocolId.isBlank() ? ChatProtocol.OPENAI_CHAT : protocolId;
        return normalizePreviewBase(protocol, trimmed) + "/models";
    }

    private static String derivePreviewModelsFromLiteral(String literal) {
        int q = literal.indexOf('?');
        String withoutQuery = q >= 0 ? literal.substring(0, q) : literal;
        String stripped = PREVIEW_PASTED_TAIL.matcher(withoutQuery).replaceFirst("");
        if (!stripped.equals(withoutQuery)) {
            return stripped.replaceAll("/+$", "") + "/models";
        }
        return (withoutQuery.endsWith("/") ? withoutQuery : withoutQuery + "/") + "models";
    }

    private static String normalizePreviewBase(String protocol, String trimmed) {
        String base = trimmed.replaceAll("/+$", "");
        base = PREVIEW_PASTED_TAIL.matcher(base).replaceFirst("").replaceAll("/+$", "");
        if (ChatProtocol.GEMINI.equals(protocol)) {
            if (!PREVIEW_GEMINI_VERSION.matcher(base).matches()) base += "/v1beta";
            return base;
        }
        if (base.endsWith("/v1beta")) {
            return base.substring(0, base.length() - 7) + "/v1";
        }
        if (base.matches("^https?://[^/]+$") && !isDeepSeekPreviewHost(base)) {
            base += "/v1";
        }
        return base;
    }

    private static boolean isDeepSeekPreviewHost(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host != null && "api.deepseek.com".equalsIgnoreCase(host);
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Copies the form fields the user edited back onto the source object. */
    public static void applyForm(Document document, LlmSource source) {
        if (source == null) return;
        source.name = read(document, NAME_ID);
        source.baseUrl = read(document, BASE_URL_ID);
        // Key inputs hold the real value under native type="password" / type="text" masking; still guard
        // against the legacy MASK sentinel so stale callers cannot overwrite a real key with dots.
        String key = read(document, API_KEY_ID);
        if (keyWasEdited(key)) {
            source.apiKey = key;
        }
        source.protocol = selectedProtocol(document);
    }

    // ---- audio tab --------------------------------------------------------

    /** Static page chrome for the audio tab (labels, hints). */
    public static void localizeAudio(Document document) {
        setText(document, TAB_CHAT_ID, "minesystem.sources.tab.chat");
        setText(document, TAB_AUDIO_ID, "minesystem.sources.tab.audio");
        setText(document, "lblVoiceEnabled", "minesystem.audio.field.voiceLoop");
        setText(document, "lblAlwaysOn", "minesystem.audio.field.alwaysOn");
        setText(document, "lblTtsEnabled", "minesystem.audio.ttsEnabled");
        setText(document, "lblMicSeconds", "minesystem.audio.field.micSeconds");
        setText(document, "lblSilenceMs", "minesystem.audio.field.silenceMs");
        setText(document, "lblMinSpeechMs", "minesystem.audio.field.minSpeechMs");
        setText(document, "lblEnergy", "minesystem.audio.field.energy");
        setText(document, "lblPreRollMs", "minesystem.audio.field.preRollMs");
        setText(document, "asrHeadLabel", "minesystem.audio.nav.asr");
        setText(document, "inputHeadLabel", "minesystem.audio.nav.input");
        setText(document, "ttsHeadLabel", "minesystem.audio.nav.tts");
        setText(document, INPUT_MODE_PTT_ID, "minesystem.audio.nav.ptt");
        setText(document, INPUT_MODE_OPEN_ID, "minesystem.audio.nav.open");
        setText(document, "micTestHelp", "minesystem.audio.micTestHelp");
        setText(document, "energyHelp", "minesystem.audio.help.energy");
        setText(document, "silenceHelp", "minesystem.audio.help.silenceMs");
        setText(document, "minSpeechHelp", "minesystem.audio.help.minSpeechMs");
        setText(document, "preRollHelp", "minesystem.audio.help.preRollMs");
        setText(document, "micSecondsHelp", "minesystem.audio.help.micSeconds");
        setText(document, "micSecondsUnit", "minesystem.iface.unit.seconds");
        setText(document, "refHelp", "minesystem.audio.refHelp");
        setText(document, "audioSideHead", "minesystem.audio.sideHead");
        setText(document, "audioSideNote", "minesystem.audio.sideNote");
        setText(document, "lblAsrBaseUrl", "minesystem.audio.field.baseUrl");
        setText(document, "lblAsrPreset", "minesystem.audio.field.preset");
        setText(document, "lblAsrApiKey", "minesystem.audio.field.apiKey");
        setText(document, "lblAsrModel", "minesystem.audio.field.model");
        setText(document, "asrFetch", "minesystem.audio.fetchModels");
        setText(document, "lblAsrLanguage", "minesystem.audio.field.language");
        setText(document, ASR_REUSE_KEY_ID, "minesystem.audio.reuseTtsKey");
        setText(document, ASR_TEST_ID, "minesystem.audio.testAsr");
        setText(document, "lblMicSens", "minesystem.audio.micSens");
        setText(document, MIC_SENS_QUIET_ID, "minesystem.audio.micSens.quiet");
        setText(document, MIC_SENS_NORMAL_ID, "minesystem.audio.micSens.normal");
        setText(document, MIC_SENS_NOISY_ID, "minesystem.audio.micSens.noisy");
        setText(document, "ttsEnabledLabel", "minesystem.audio.ttsEnabled");
        setText(document, "lblTtsAdapter", "minesystem.audio.field.adapter");
        setText(document, "lblTtsBaseUrl", "minesystem.audio.field.baseUrl");
        setText(document, "lblTtsApiKey", "minesystem.audio.field.apiKey");
        setText(document, ASR_KEY_EYE_ID, "minesystem.sources.showKey");
        setText(document, TTS_KEY_EYE_ID, "minesystem.sources.showKey");
        setText(document, TTS_REUSE_KEY_ID, "minesystem.audio.reuseAsrKey");
        setText(document, "lblTtsModel", "minesystem.audio.field.model");
        setText(document, "ttsFetch", "minesystem.audio.fetchModels");
        setText(document, "lblTtsVoice", "minesystem.audio.field.voice");
        setText(document, "ttsVoices", "minesystem.audio.fetchVoices");
        setText(document, "lblTtsControl", "minesystem.audio.field.control");
        setText(document, "lblTtsFormat", "minesystem.audio.field.format");
        setText(document, "lblTtsVolume", "minesystem.audio.field.volume");
        setText(document, "refHead", "minesystem.audio.refHead");
        setText(document, "refPersonaNoteText", "minesystem.audio.refPersonaNote");
        setText(document, "lblRefPath", "minesystem.audio.field.refPath");
        setText(document, "lblRefText", "minesystem.audio.field.refText");
        setText(document, "ttsClone", "minesystem.audio.clone");
        setText(document, "lblCloneName", "minesystem.audio.field.cloneName");
        setText(document, "audioSave", "minesystem.audio.save");
        setText(document, "ttsTest", "minesystem.audio.test");
        setText(document, "audioNavInputLabel", "minesystem.audio.nav.input");
        setText(document, "audioNavAsrLabel", "minesystem.audio.nav.asr");
        setText(document, "audioNavTtsLabel", "minesystem.audio.nav.tts");
    }

    /** Refreshes audio navigation summaries from the current form values. */
    public static void updateAudioNav(Document document) {
        Element input = byId(document, "audioNavInputSummary");
        Element asr = byId(document, "audioNavAsrSummary");
        Element tts = byId(document, "audioNavTtsSummary");
        String mode = Component.translatable(checked(document, LISTEN_ALWAYS_ON_ID)
                ? "minesystem.audio.nav.open" : "minesystem.audio.nav.ptt").getString();
        String enabledText = Component.translatable(checked(document, VOICE_ENABLED_ID)
                ? "minesystem.settings.enabled" : "minesystem.settings.disabled").getString();
        if (input != null) input.setTextContent(mode + " · " + enabledText);
        String model = read(document, ASR_MODEL_ID);
        if (asr != null) asr.setTextContent(model.isBlank()
                ? Component.translatable("minesystem.audio.nav.unconfigured").getString() : model);
        String adapterId = valueOf(byId(document, TTS_ADAPTER_ID));
        // The form already owns the adapter labels; rendering it must not initialize game registries.
        String adapterName = adapterId;
        Element adapterSelect = byId(document, TTS_ADAPTER_ID);
        if (adapterSelect != null) {
            for (Element option : adapterSelect.getChildren()) {
                if (java.util.Objects.equals(adapterId, option.getAttribute("value"))) {
                    adapterName = option.getTextContent();
                    break;
                }
            }
        }
        String ttsEnabled = Component.translatable(checked(document, TTS_ENABLED_ID)
                ? "minesystem.settings.enabled" : "minesystem.settings.disabled").getString();
        if (tts != null) tts.setTextContent((adapterName == null || adapterName.isBlank()
                ? Component.translatable("minesystem.audio.nav.unconfigured").getString() : adapterName)
                + " · " + ttsEnabled);
    }

    /** Fills the ASR preset dropdown; keeps the detected/selected preset active. */
    public static void fillAsrPresets(Document document, String currentId) {
        Element select = byId(document, ASR_PRESET_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (com.minesystem.voice.VoicePresets.AsrPreset preset : com.minesystem.voice.VoicePresets.ASR_PRESETS) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", preset.id());
                option.setTextContent(Component.translatable(preset.nameKey()).getString());
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
        String target = (currentId == null || currentId.isBlank())
                ? com.minesystem.voice.VoicePresets.ASR_CUSTOM_ID : currentId;
        Document.runWithContext(document, () -> select.setValue(target));
        setAsrPresetNote(document, target);
    }

    /** Updates the explanatory note beneath the ASR preset dropdown. */
    public static void setAsrPresetNote(Document document, String presetId) {
        var preset = com.minesystem.voice.VoicePresets.findAsr(presetId);
        AuiDom.setText(byId(document, ASR_PRESET_NOTE_ID),
                Component.translatable(preset.noteKey()).getString());
    }

    public static void setAsrTestStatus(Document document, String message) {
        AuiDom.setText(byId(document, ASR_TEST_STATUS_ID), message == null ? "" : message);
    }

    /** Fills the adapter dropdown; keeps the settings' current id selected. */
    public static void fillAdapters(Document document, List<TtsAdapter> adapters, String currentId) {
        Element select = byId(document, TTS_ADAPTER_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (TtsAdapter adapter : adapters) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", adapter.id);
                option.setTextContent(adapter.name);
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
        if (currentId != null && !currentId.isBlank()) {
            Document.runWithContext(document, () -> select.setValue(currentId));
        }
    }

    private static final java.util.Map<Document, TtsAdapter> AUDIO_ADAPTERS = new java.util.WeakHashMap<>();

    /** Applies visibility from the active adapter's declared field capabilities. */
    public static void setAdapterFields(Document document, TtsAdapter adapter) {
        AUDIO_ADAPTERS.put(document, adapter);
        Element ttsNav = byId(document, AUDIO_NAV_TTS_ID);
        if (ttsNav != null && !"true".equals(ttsNav.getAttribute("aria-pressed"))) return;
        setFieldVisible(document, "ttsBaseUrlField", adapter != null && adapter.supportsSettingField("baseUrl"));
        setFieldVisible(document, "ttsApiKeyField", adapter != null && adapter.supportsSettingField("apiKey"));
        boolean model = adapter != null && adapter.supportsSettingField("model");
        boolean voice = adapter != null && adapter.supportsSettingField("voice");
        setFieldVisible(document, "ttsModelField", model);
        setFieldVisible(document, "ttsModelPickerField", model && hasOptions(document, TTS_MODEL_PICKER_ID));
        setFieldVisible(document, "ttsVoiceField", voice);
        setFieldVisible(document, "voicePickerField", voice && hasOptions(document, VOICE_PICKER_ID));
        setFieldVisible(document, "ttsControlField", adapter != null && adapter.supportsSettingField("control"));
        setFieldVisible(document, "ttsFormatField", adapter != null && adapter.supportsSettingField("format"));
        setFieldVisible(document, "ttsVolumeField", adapter != null && adapter.supportsSettingField("volume"));
        boolean reference = adapter != null && adapter.supportsSettingField("ref");
        // The reference box holds the path, text, clone name and clone button: hiding the box hides them.
        toggleAll(document, new String[]{"refBox"}, !reference);
        setFieldVisible(document, "ttsCloneNameField", adapter != null && adapter.supportsSettingField("cloneName"));
        setFieldVisible(document, "cloneRow", adapter != null && adapter.supportsClone());
        setFieldVisible(document, "adapterNote", adapter != null && adapter.description != null && !adapter.description.isBlank());
        setFieldVisible(document, "ttsPreviewRow", adapter != null && adapter.isSupported());
    }

    private static void setFieldVisible(Document document, String id, boolean visible) {
        toggleAll(document, new String[]{id}, !visible);
    }

    public static void showAudioSection(Document document, String section) {
        String[] input = {"inputHead", "inputModeRow", "inputModeNote", "micBox", "micTestField", "micMeterField",
                "micMeterStatus", "micSensRow", "micSensSeg", "micSensQuiet", "micSensNormal", "micSensNoisy",
                "voiceEnabledField", "listenAlwaysOnField", "inputParams",
                "micSecondsField", "silenceField", "minSpeechField", "energyField", "preRollField"};
        String[] asr = {"asrHead", "asrPresetField", "asrPresetNote", "asrBaseUrlField", "asrApiKeyField",
                "asrKeyEye", "asrReuseKey", "asrModelField", "asrLanguageField",
                "asrTestRow", "asrTest", "asrTestStatus"};
        String[] tts = {"ttsHead", "ttsEnabledField", "ttsAdapterField", "adapterNote",
                "ttsBaseUrlField", "ttsApiKeyField", "ttsKeyEye", "ttsReuseKey", "ttsModelField",
                "ttsVoiceField", "ttsControlField", "ttsFormatField", "ttsVolumeField",
                "refBox", "refHead", "refPersonaNote", "ttsRefPathField", "ttsRefTextField", "ttsCloneNameField",
                "cloneRow", "ttsPreviewRow", "ttsPreviewStatus"};
        toggleAll(document, input, !"input".equals(section));
        toggleAll(document, asr, !"asr".equals(section));
        toggleAll(document, tts, !"tts".equals(section));
        toggleAll(document, new String[]{"audioBtnRow", "audioError"}, false);
        // A picker is shown only once a fetch has filled it, in its own section.
        setFieldVisible(document, "asrModelPickerField", "asr".equals(section) && hasOptions(document, ASR_MODEL_PICKER_ID));
        setFieldVisible(document, "ttsModelPickerField", "tts".equals(section) && hasOptions(document, TTS_MODEL_PICKER_ID));
        setFieldVisible(document, "voicePickerField", "tts".equals(section) && hasOptions(document, VOICE_PICKER_ID));
        boolean dark = AisysPageTheme.isNight(document);
        for (String[] nav : new String[][]{{AUDIO_NAV_INPUT_ID, "input"}, {AUDIO_NAV_ASR_ID, "asr"}, {AUDIO_NAV_TTS_ID, "tts"}}) {
            Element button = byId(document, nav[0]);
            if (button == null) continue;
            boolean on = nav[1].equals(section);
            button.setAttribute("aria-pressed", Boolean.toString(on));
            button.setInlineStyleProperty("background", on ? (dark ? "#242A3C" : "#FCFBFA") : "transparent");
            button.setInlineStyleProperty("border-left-color", on ? "#D9A441" : "transparent");
            AuiDom.touch(button);
        }
        if ("tts".equals(section) && AUDIO_ADAPTERS.containsKey(document)) {
            setAdapterFields(document, AUDIO_ADAPTERS.get(document));
        }
        Element pane = byId(document, "audioDetail");
        if (pane != null) {
            com.minesystem.client.ui.AuiDom.invalidateLayoutSubtree(pane);
            AuiDom.childrenChanged(pane);
        }
    }

    private static boolean hasOptions(Document document, String selectId) {
        Element select = byId(document, selectId);
        return select != null && !select.getChildren().isEmpty();
    }

    /**
     * Paints the audio form's choices from its current values: the two switches, the push-to-talk /
     * always-on segments and the line under them. Inline, like every selected state on this page.
     */
    public static void paintAudio(Document document) {
        if (document == null || document.isDisposed()) return;
        boolean dark = AisysPageTheme.isNight(document);
        for (String[] pair : AUDIO_SWITCHES) AisysProactiveUi.paintSwitch(byId(document, pair[0]), checked(document, pair[1]), dark);
        boolean open = checked(document, LISTEN_ALWAYS_ON_ID);
        paintPill(byId(document, INPUT_MODE_PTT_ID), !open, dark);
        paintPill(byId(document, INPUT_MODE_OPEN_ID), open, dark);
        Element note = byId(document, "inputModeNote");
        if (note != null) {
            String text = Component.translatable(open ? "minesystem.audio.mode.note.open"
                    : "minesystem.audio.mode.note.ptt").getString()
                    + Component.translatable("minesystem.audio.mode.note.loop").getString();
            if (!text.equals(note.getTextContent())) AuiDom.setText(note, text);
        }
        int energy = parseIntIn(read(document, ENERGY_THRESHOLD_ID), 500, 0, 100_000);
        int silence = parseIntIn(read(document, SILENCE_MS_ID), 900, 200, 5000);
        int minSpeech = parseIntIn(read(document, MIN_SPEECH_MS_ID), 300, 100, 3000);
        String activeSens = com.minesystem.voice.VoicePresets.detectMicPreset(energy, silence, minSpeech);
        paintPill(byId(document, MIC_SENS_QUIET_ID), "quiet".equals(activeSens), dark);
        paintPill(byId(document, MIC_SENS_NORMAL_ID), "normal".equals(activeSens), dark);
        paintPill(byId(document, MIC_SENS_NOISY_ID), "noisy".equals(activeSens), dark);
        placeMicThreshold(document, energy);
    }

    /** Flips the checkbox behind an audio switch or segment and repaints. */
    public static void setAudioChoice(Document document, String checkboxId, boolean value) {
        setChecked(document, checkboxId, value);
        paintAudio(document);
        updateAudioNav(document);
    }

    /** The meter's scale: twice the threshold's headroom, at least 2000 RMS, as the level uses. */
    static int meterMax(int threshold) {
        return Math.max(2000, threshold * 3);
    }

    /** Where the threshold line sits on the meter, as a percentage of its width. */
    static int thresholdPercent(int threshold) {
        return Math.max(0, Math.min(100, (int) Math.round(100.0 * Math.max(0, threshold) / meterMax(threshold))));
    }

    private static void placeMicThreshold(Document document, int threshold) {
        String left = thresholdPercent(threshold) + "%";
        for (String id : new String[]{"micThreshold", "micMeterLabel"}) {
            Element mark = byId(document, id);
            if (mark == null || left.equals(mark.getInlineStylePropertyValue("left"))) continue;
            mark.setInlineStyleProperty("left", left);
            AuiDom.touch(mark);
        }
    }

    public static void setMicLevel(Document document, int rms, int threshold, boolean testing) {
        Element level = byId(document, MIC_METER_ID);
        int max = meterMax(threshold);
        int width = Math.max(0, Math.min(100, (int) Math.round(100.0 * Math.max(0, rms) / max)));
        if (level != null) {
            level.setInlineStyleProperty("width", width + "%");
            // Inline, not a "hot" class: a class change is not recomputed by this engine.
            level.setInlineStyleProperty("background", rms >= threshold && testing ? "#D9A441"
                    : AisysPageTheme.isNight(document) ? "#9DB8E6" : "#6F8FBF");
            AuiDom.touch(level);
        }
        placeMicThreshold(document, threshold);
        Element status = byId(document, MIC_METER_STATUS_ID);
        if (status != null) status.setTextContent(testing
                ? Component.translatable("minesystem.audio.micRms", rms,
                    Component.translatable(rms >= threshold ? "minesystem.audio.micAbove" : "minesystem.audio.micBelow").getString()).getString()
                : Component.translatable("minesystem.audio.micStopped").getString());
        Element button = byId(document, MIC_TEST_ID);
        if (button != null) button.setTextContent(Component.translatable(testing
                ? "minesystem.audio.stopMicTest" : "minesystem.audio.startMicTest").getString());
    }
    public static void fillFormats(Document document) {
        Element select = byId(document, TTS_FORMAT_ID);
        if (select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String format : TTS_FORMATS) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", format);
                option.setTextContent(format);
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
        });
    }
    private static String activeAudioSection = "input";

    /** Pushes the stored voice settings into the audio form. */
    public static void showAudio(Document document, VoiceSettings settings) {
        if (settings == null) return;
        setChecked(document, VOICE_ENABLED_ID, settings.voiceEnabled);
        setChecked(document, LISTEN_ALWAYS_ON_ID, settings.listen.alwaysOn);
        setValue(document, MIC_SECONDS_ID, Integer.toString(settings.listen.micSeconds));
        setValue(document, SILENCE_MS_ID, Integer.toString(settings.listen.silenceMs));
        setValue(document, MIN_SPEECH_MS_ID, Integer.toString(settings.listen.minSpeechMs));
        setValue(document, ENERGY_THRESHOLD_ID, Integer.toString(settings.listen.energyThreshold));
        setValue(document, PRE_ROLL_MS_ID, Integer.toString(settings.listen.preRollMs));
        setValue(document, ASR_BASE_URL_ID, settings.asr.baseUrl);
        String detectedAsr = com.minesystem.voice.VoicePresets.detectAsrPreset(settings.asr.baseUrl);
        fillAsrPresets(document, detectedAsr);
        // Masked like the chat source's key, and for the same reason: these are credentials on a screen
        // the player may well be sharing. Each field masks separately.
        setKeyRevealed(document, ASR_API_KEY_ID, ASR_KEY_EYE_ID, settings.asr.apiKey, false);
        setValue(document, ASR_MODEL_ID, settings.asr.model);
        setValue(document, ASR_LANGUAGE_ID, settings.asr.language);
        setChecked(document, TTS_ENABLED_ID, settings.tts.enabled);
        setValue(document, TTS_BASE_URL_ID, settings.tts.baseUrl);
        setKeyRevealed(document, TTS_API_KEY_ID, TTS_KEY_EYE_ID, settings.tts.apiKey, false);
        setValue(document, TTS_MODEL_ID, settings.tts.model);
        setValue(document, TTS_VOICE_ID, settings.tts.voice);
        setValue(document, TTS_CONTROL_ID, settings.tts.control);
        selectOption(document, TTS_FORMAT_ID, settings.tts.format);
        setValue(document, TTS_VOLUME_ID, Double.toString(settings.tts.volume));
        setValue(document, TTS_REF_PATH_ID, settings.tts.refAudioPath);
        setValue(document, TTS_REF_TEXT_ID, settings.tts.refText);
        setValue(document, TTS_CLONE_NAME_ID, settings.tts.cloneName);
        selectOption(document, TTS_ADAPTER_ID, settings.tts.adapterId);
        hidePickerField(document, "asrModelPickerField");
        hidePickerField(document, "ttsModelPickerField");
        hidePickerField(document, "voicePickerField");
        updateAudioNav(document);
        paintAudio(document);
    }

    /** Picker fields stay hidden until a fetch fills them. */
    private static void hidePickerField(Document document, String fieldId) {
        Element field = byId(document, fieldId);
        if (field == null) return;
        Document.runWithContext(document, () -> field.setInlineStyleProperty("display", "none"));
    }

    /** Copies the audio form back onto the settings object (not saved). */
    public static void applyAudio(Document document, VoiceSettings settings) {
        if (settings == null) return;
        settings.voiceEnabled = checked(document, VOICE_ENABLED_ID);
        settings.listen.alwaysOn = checked(document, LISTEN_ALWAYS_ON_ID);
        settings.listen.micSeconds = parseIntIn(read(document, MIC_SECONDS_ID),
                settings.listen.micSeconds, 2, 120);
        settings.listen.silenceMs = parseIntIn(read(document, SILENCE_MS_ID),
                settings.listen.silenceMs, 200, 5000);
        settings.listen.minSpeechMs = parseIntIn(read(document, MIN_SPEECH_MS_ID),
                settings.listen.minSpeechMs, 100, 3000);
        settings.listen.energyThreshold = parseIntIn(read(document, ENERGY_THRESHOLD_ID),
                settings.listen.energyThreshold, 0, 100_000);
        settings.listen.preRollMs = parseIntIn(read(document, PRE_ROLL_MS_ID),
                settings.listen.preRollMs, 0, 2000);
        settings.asr.baseUrl = read(document, ASR_BASE_URL_ID);
        String asrKey = read(document, ASR_API_KEY_ID);
        if (keyWasEdited(asrKey)) settings.asr.apiKey = asrKey;
        settings.asr.model = read(document, ASR_MODEL_ID);
        settings.asr.language = read(document, ASR_LANGUAGE_ID);
        settings.tts.enabled = checked(document, TTS_ENABLED_ID);
        String adapterId = valueOf(byId(document, TTS_ADAPTER_ID));
        if (adapterId != null && !adapterId.isBlank()) settings.tts.adapterId = adapterId;
        settings.tts.baseUrl = read(document, TTS_BASE_URL_ID);
        String ttsKey = read(document, TTS_API_KEY_ID);
        if (keyWasEdited(ttsKey)) settings.tts.apiKey = ttsKey;
        settings.tts.model = read(document, TTS_MODEL_ID);
        settings.tts.voice = read(document, TTS_VOICE_ID);
        settings.tts.control = read(document, TTS_CONTROL_ID);
        String format = valueOf(byId(document, TTS_FORMAT_ID));
        if (format != null && !format.isBlank()) settings.tts.format = format;
        settings.tts.volume = parseDoubleOr(read(document, TTS_VOLUME_ID), settings.tts.volume);
        settings.tts.refAudioPath = read(document, TTS_REF_PATH_ID);
        settings.tts.refText = read(document, TTS_REF_TEXT_ID);
        settings.tts.cloneName = read(document, TTS_CLONE_NAME_ID);
    }

    /** Shows an adapter's description; blank when unknown. */
    public static void setAdapterNote(Document document, TtsAdapter adapter) {
        AuiDom.setText(byId(document, ADAPTER_NOTE_ID),
                adapter == null || adapter.description == null ? "" : adapter.description);
    }

    public static void setAudioError(Document document, String text) {
        AuiDom.setText(byId(document, AUDIO_ERROR_ID), text);
    }

    public static void setTtsPreviewStatus(Document document, String message) {
        AuiDom.setText(byId(document, TTS_PREVIEW_STATUS_ID), message == null ? "" : message);
    }

    /**
     * Fills a picker select and reveals its field. The picker only writes its
     * choice into the adjacent free-text field (the screen owns that handler),
     * so a service without a /models or /audio/voices endpoint still works —
     * the text field is the source of truth.
     */
    public static void fillPicker(Document document, String fieldId, String selectId, List<String> values) {
        Element field = byId(document, fieldId);
        Element select = byId(document, selectId);
        if (field == null || select == null) return;
        Document.runWithContext(document, () -> {
            select.setTextContent("");
            for (String value : values) {
                Element option = AuiDom.create(document, "option", null);
                option.setAttribute("value", value);
                option.setTextContent(value);
                select.appendChild(option);
            }
            AuiDom.childrenChanged(select);
            if (values.isEmpty()) {
                field.setInlineStyleProperty("display", "none");
            } else {
                field.removeInlineStyleProperty("display");
                select.setValue(values.get(0));
            }
        });
    }

    /** Writes the picker's current choice into a text field; no-op when hidden or empty. */
    public static void applyPicker(Document document, String pickerId, String targetId) {
        Element select = byId(document, pickerId);
        if (select == null) return;
        String value = valueOf(select);
        if (value == null || value.isBlank()) return;
        setValue(document, targetId, value);
    }

    public static void setChecked(Document document, String id, boolean checked) {
        Element element = byId(document, id);
        if (element == null) return;
        Document.runWithContext(document, () -> element.setChecked(checked));
    }

    public static boolean checked(Document document, String id) {
        Element element = byId(document, id);
        return element != null && element.isChecked();
    }

    // ---- helpers ----------------------------------------------------------

    private static int parseIntOrZero(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Math.max(0, Integer.parseInt(value.trim().replace(",", "").replace("_", "")));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double parseDoubleOr(String value, double fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            double parsed = Double.parseDouble(value.trim());
            return Math.max(0.0, Math.min(1.0, parsed));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Parses an integer, clamped to [min, max]; blank or garbage keeps the fallback. */
    private static int parseIntIn(String value, int fallback, int min, int max) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(value.trim())));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String valueOf(Element select) {
        String value = select.getValue();
        return value == null ? "" : value;
    }

    /** Writes a single control's value; visible to screens that fill fields programmatically. */
    public static void setValue(Document document, String id, String value) {
        Element element = byId(document, id);
        if (element != null) {
            Document.runWithContext(document, () -> AuiDom.setControlValue(element, value));
        }
    }

    private static void selectOption(Document document, String id, String value) {
        Element select = byId(document, id);
        if (select == null || value == null || value.isBlank()) return;
        Document.runWithContext(document, () -> select.setValue(value));
    }

    static String protocolLabel(String protocol) {
        return switch (protocol) {
            case ChatProtocol.OPENAI_CHAT -> "chat/completions（OpenAI 通用）";
            case ChatProtocol.OPENAI_RESPONSES -> "responses（OpenAI 新版）";
            case ChatProtocol.ANTHROPIC_MESSAGES -> "messages（Anthropic）";
            default -> protocol;
        };
    }
}
