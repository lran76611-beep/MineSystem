package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysSettingsUi;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.LlmSources;
import com.minesystem.client.ui.AisysProactiveUi;
import com.minesystem.llm.ModelCatalog;
import com.minesystem.llm.ModelInfo;
import com.minesystem.llm.ProviderSpec;
import com.minesystem.voice.TtsAdapter;
import com.minesystem.voice.VoiceSettings;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hosts screens/settings.html: manage API sources and pull their model lists.
 * Catalog fetches run off-thread and hop back to the client thread.
 */
@OnlyIn(Dist.CLIENT)
public class AisysSettingsScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/settings.html";
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ExecutorService FETCHER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Aisys-ModelFetch");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean fetching = new AtomicBoolean();
    private final com.minesystem.voice.TtsClient tts = new com.minesystem.voice.TtsClient();
    private final boolean activationFlow;
    private LlmSource editing;
    /** True while the audio tab is the visible one; decides what close() persists. */
    private boolean audioTab;
    /** The tab on screen, so leaving it can commit the right state. */
    private AisysSettingsUi.Tab currentTab = AisysSettingsUi.Tab.CHAT;
    private boolean chatDirty;
    private boolean audioDirty;
    private boolean proactiveDirty;
    private boolean interfaceDirty;
    private long saveDueAt;
    private long confirmationExpiresAt;
    private String pendingModelRemoval = "";
    private volatile long previewGeneration;
    private java.util.concurrent.Future<?> previewTask;
    private boolean previewPlaying;
    private volatile boolean previewPlaybackStarted;
    private final com.minesystem.voice.VoicePlayback previewPlayback =
            new com.minesystem.voice.VoicePlayback();
    private boolean micLevelTesting;
    private long micTestGeneration;
    private long screenGeneration;
    private String expandedModelId = "";
    private String pendingSourceRemoval = "";
    private long testConnectionGeneration;
    private long audioServiceGeneration;
    private String proactivePersonaPromptKey = "";
    public AisysSettingsScreen() {
        this(AisysMod.companion() == null || !AisysMod.companion().isActivated());
    }

    /** Reopens the page on its Interface tab, as HudLayoutScreen does when layout editing ends. */
    public static AisysSettingsScreen openOnInterface() {
        AisysSettingsScreen screen = new AisysSettingsScreen(false);
        screen.initialTab = AisysSettingsUi.Tab.INTERFACE;
        return screen;
    }

    private AisysSettingsUi.Tab initialTab = AisysSettingsUi.Tab.CHAT;

    private AisysSettingsScreen(boolean activationFlow) {
        super(PAGE);
        this.activationFlow = activationFlow;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    /** Opens the API gate used before a first persona/save activation. */
    public static void openForActivation() {
        // A player with no key anywhere starts on the step-by-step guide; it hands back here (or to the
        // persona chooser once the key checks out).
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> AisysKeyGuideScreen.shouldOfferFirst(AisysMod.getSources())
                        ? new AisysKeyGuideScreen() : new AisysSettingsScreen(true),
                Component.translatable("minesystem.settings.title").getString()));
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] settings page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;

        AisysSettingsUi.localize(document);
        AisysSettingsUi.fillProtocols(document);
        AisysSettingsUi.fillPresets(document);

        LlmSources sources = AisysMod.getSources();
        if (sources == null) {
            AisysSettingsUi.setError(document, "source store unavailable");
            return;
        }
        AisysSettingsUi.configureActivation(document, activationFlow);
        Element list = AisysSettingsUi.byId(document, AisysSettingsUi.SOURCES_ID);
        if (list != null) {
            list.addEventListener("click", event -> {
                String toggled = AisysSettingsUi.clickedAttr(event, "data-toggle");
                if (toggled != null) {
                    if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                    LlmSource source = sources.find(toggled);
                    if (source == null) return;
                    source.enabled = !source.enabled;
                    AisysSettingsUi.setPersistedStatus(document, sources.update(source));
                    refresh(document, sources);
                    return;
                }
                String id = clickedSourceId(event);
                if (id == null || editing != null && id.equals(editing.id)) return;
                if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                LlmSource source = sources.find(id);
                if (source == null) return;
                editing = source;
                expandedModelId = "";
                if (!pendingSourceRemoval.isBlank()) {
                    Element removeButton = AisysSettingsUi.byId(document, "remove");
                    if (removeButton != null) AisysSettingsUi.setRemoveConfirmation(removeButton, false);
                }
                pendingSourceRemoval = "";
                pendingModelRemoval = "";
                confirmationExpiresAt = 0;
                AisysSettingsUi.showSource(document, source);
                refresh(document, sources);
            });
        }

        Element models = AisysSettingsUi.byId(document, AisysSettingsUi.MODELS_ID);
        if (models != null) {
            models.addEventListener("input", event -> markDirty(AisysSettingsUi.Tab.CHAT, 500));
            models.addEventListener("change", event -> markDirty(AisysSettingsUi.Tab.CHAT, 500));
            models.addEventListener("click", event -> {
                if (editing == null) return;
                if ("true".equals(AisysSettingsUi.clickedAttr(event, "data-editor"))) return;
                String expand = AisysSettingsUi.clickedAttr(event, "data-expand");
                if (expand != null) {
                    AisysSettingsUi.applyModelEditors(document, editing);
                    expandedModelId = expand.equals(expandedModelId) ? "" : expand;
                    AisysSettingsUi.renderModels(document, editing,
                            AisysSettingsUi.toolsOnly(document), expandedModelId);
                    return;
                }
                String remove = AisysSettingsUi.clickedAttr(event, "data-remove");
                if (remove != null) {
                    if (!remove.equals(pendingModelRemoval) || System.currentTimeMillis() > confirmationExpiresAt) {
                        pendingModelRemoval = remove;
                        confirmationExpiresAt = System.currentTimeMillis() + 5000;
                        AisysSettingsUi.setModelRemoveConfirmation(document, remove, true);
                        return;
                    }
                    if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                    AisysSettingsUi.applyModelEditors(document, editing);
                    editing.removeModel(remove);
                    pendingModelRemoval = "";
                    expandedModelId = expandedModelId.equals(remove) ? "" : expandedModelId;
                    boolean saved = sources.update(editing);
                    AisysSettingsUi.renderModels(document, editing, AisysSettingsUi.toolsOnly(document), expandedModelId);
                    AisysSettingsUi.setPersistedStatus(document, saved);
                    refresh(document, sources);
                    return;
                }
                String pick = AisysSettingsUi.clickedAttr(event, "data-pick");
                if (pick != null && !pick.equals(editing.currentModel)) {
                    if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                    AisysSettingsUi.applyModelEditors(document, editing);
                    editing.currentModel = pick;
                    editing.addSavedModel(pick);
                    boolean saved = sources.update(editing);
                    AisysSettingsUi.renderModels(document, editing,
                            AisysSettingsUi.toolsOnly(document), expandedModelId);
                    AisysSettingsUi.refreshModelContext(document, editing);
                    AisysSettingsUi.setPersistedStatus(document, saved);
                    refresh(document, sources);
                }
            });
        }



        Element addModel = AisysSettingsUi.byId(document, AisysSettingsUi.ADD_MODEL_ID);
        if (addModel != null) {
            addModel.addEventListener("click", event -> {
                if (editing == null || !commit(document, AisysSettingsUi.Tab.CHAT)) return;
                AisysSettingsUi.applyModelEditors(document, editing);
                String id = AisysSettingsUi.read(document, AisysSettingsUi.NEW_MODEL_ID).trim();
                if (id.isEmpty()) {
                    AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.needModel");
                    return;
                }
                boolean existed = editing.findModel(id) != null;
                editing.addModel(id);
                if (!existed && (editing.currentModel == null || editing.currentModel.isBlank())) {
                    editing.currentModel = id;
                }
                boolean saved = sources.update(editing);
                AisysSettingsUi.setValue(document, AisysSettingsUi.NEW_MODEL_ID, "");
                AisysSettingsUi.renderModels(document, editing,
                        AisysSettingsUi.toolsOnly(document), expandedModelId);
                AisysSettingsUi.setPersistedStatus(document, saved);
                refresh(document, sources);
                AisysSettingsUi.setStatus(document, existed
                        ? "minesystem.sources.status.modelExists"
                        : "minesystem.sources.status.added", id);
            });
        }

        Element toggle = AisysSettingsUi.byId(document, "toggle");
        if (toggle != null) {
            toggle.addEventListener("click", event -> {
                if (editing == null || !commit(document, AisysSettingsUi.Tab.CHAT)) return;
                editing.enabled = !editing.enabled;
                boolean saved = sources.update(editing);
                refresh(document, sources);
                AisysSettingsUi.setPersistedStatus(document, saved);
            });
        }
        // Native type="password" vs type="text" toggle: never overwrite the field value on toggle or focus.
        Element keyEye = AisysSettingsUi.byId(document, AisysSettingsUi.KEY_EYE_ID);
        if (keyEye != null) {
            keyEye.addEventListener("click", event -> {
                if (editing == null) return;
                AisysSettingsUi.toggleKeyRevealed(document,
                        AisysSettingsUi.API_KEY_ID, AisysSettingsUi.KEY_EYE_ID);
            });
        }

        // Persist API key edits immediately on blur. Do NOT attach a focus listener: AUI's FocusRing
        // re-dispatches focus on every click inside an already-focused input, which both leaked hidden
        // keys and overwrote in-progress edits with the stale stored value.
        Element keyField = AisysSettingsUi.byId(document, AisysSettingsUi.API_KEY_ID);
        if (keyField != null) {
            keyField.addEventListener("blur", event -> {
                if (editing == null) return;
                commit(document, AisysSettingsUi.Tab.CHAT);
            });
        }

        // The context field belongs to the selected model, so editing it records an override on that
        // model - and the row's own figure has to be redrawn to show it.
        Element modelContext = AisysSettingsUi.byId(document, AisysSettingsUi.MODEL_CONTEXT_ID);
        if (modelContext != null) {
            modelContext.addEventListener("change", event -> {
                if (editing == null) return;
                AisysSettingsUi.applyForm(document, editing);
                sources.update(editing);
                AisysSettingsUi.renderModels(document, editing,
                        AisysSettingsUi.toolsOnly(document));
                AisysSettingsUi.refreshModelContext(document, editing);
            });
        }

        Element add = AisysSettingsUi.byId(document, "add");
        if (add != null) {
            add.addEventListener("click", event -> {
                if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                LlmSource created = sources.addFromPreset(AisysSettingsUi.selectedPreset(document));
                editing = created;
                expandedModelId = "";
                refresh(document, sources);
                AisysSettingsUi.showSource(document, created);
                if (keyField != null) keyField.focus();
                AisysSettingsUi.setPersistedStatus(document, sources.lastSaveSucceeded());
            });
        }

        Element remove = AisysSettingsUi.byId(document, "remove");
        if (remove != null) {
            remove.addEventListener("click", event -> {
                if (editing == null) return;
                if (!editing.id.equals(pendingSourceRemoval) || System.currentTimeMillis() > confirmationExpiresAt) {
                    pendingSourceRemoval = editing.id;
                    confirmationExpiresAt = System.currentTimeMillis() + 5000;
                    AisysSettingsUi.setRemoveConfirmation(remove, true);
                    return;
                }
                if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
                String removedId = editing.id;
                if (!sources.remove(removedId)) {
                    AisysSettingsUi.setStatusKey(document, "minesystem.sources.lastRemaining");
                    return;
                }
                pendingSourceRemoval = "";
                editing = sources.active();
                expandedModelId = "";
                refresh(document, sources);
                AisysSettingsUi.showSource(document, editing);
                AisysSettingsUi.setRemoveConfirmation(remove, false);
                AisysSettingsUi.setPersistedStatus(document, sources.lastSaveSucceeded());
            });
        }

        Element activate = AisysSettingsUi.byId(document, "activate");
        if (activate != null) {
            activate.addEventListener("click", event -> {
                if (editing == null || !commit(document, AisysSettingsUi.Tab.CHAT)) return;
                editing.enabled = true;
                boolean saved = sources.update(editing);
                if (saved) sources.setActive(editing.id);
                refresh(document, sources);
                AisysSettingsUi.setPersistedStatus(document, saved && sources.lastSaveSucceeded());
            });
        }

        Element continueActivation = AisysSettingsUi.byId(document, AisysSettingsUi.ACTIVATION_CONTINUE_ID);
        if (continueActivation != null && activationFlow) {
            continueActivation.addEventListener("click", event -> {
                if (commit(document, currentTab)) verifyActivation(document, sources);
            });
        }

        // The key guide: in the first-use footer, and as a small link beside the key field.
        for (String[] guide : new String[][]{{"keyGuide", "minesystem.keyguide.entry"},
                {"keyGuideLink", "minesystem.keyguide.entryShort"}}) {
            Element button = AisysSettingsUi.byId(document, guide[0]);
            if (button == null) continue;
            button.setTextContent(Component.translatable(guide[1]).getString());
            button.addEventListener("click", event -> {
                if (document.isDisposed()) return;
                commit(document, currentTab);
                com.minesystem.client.ui.AuiPageTransition.navigate(AisysKeyGuideScreen::new, "");
            });
        }

        Element fetch = AisysSettingsUi.byId(document, "fetch");
        if (fetch != null) fetch.addEventListener("click", event -> fetchModels(document, sources));

        Element testConnection = AisysSettingsUi.byId(document, "testConnection");
        if (testConnection != null) testConnection.addEventListener("click", event -> testConnection(document));

        Element toolsOnly = AisysSettingsUi.byId(document, AisysSettingsUi.TOOLS_ONLY_ID);
        if (toolsOnly != null) {
            // Filters the rendered list now rather than a dropdown. Kept because a fetched catalog can
            // be long enough that "which of these can call tools" is the only question worth asking.
            toolsOnly.addEventListener("change", event -> {
                if (editing != null) {
                    AisysSettingsUi.applyModelEditors(document, editing);
                    AisysSettingsUi.renderModels(document, editing,
                            AisysSettingsUi.toolsOnly(document), expandedModelId);
                }
            });
        }

        // The visible control is a switch over that checkbox; it flips it and filters the same way.
        Element toolsOnlySwitch = AisysSettingsUi.byId(document, AisysSettingsUi.TOOLS_ONLY_SWITCH_ID);
        if (toolsOnlySwitch != null) toolsOnlySwitch.addEventListener("click", event -> {
            AisysSettingsUi.setToolsOnly(document, !AisysSettingsUi.toolsOnly(document));
            if (editing != null) {
                AisysSettingsUi.applyModelEditors(document, editing);
                AisysSettingsUi.renderModels(document, editing,
                        AisysSettingsUi.toolsOnly(document), expandedModelId);
            }
        });

        // The proactive tab's own save and try-now, and the interface tab's save.
        Element proSave = AisysSettingsUi.byId(document, AisysSettingsUi.PRO_SAVE_ID);
        if (proSave != null) {
            proSave.addEventListener("click", event -> {
                boolean saved = commit(document, AisysSettingsUi.Tab.PROACTIVE);
                if (saved) AisysSettingsUi.setStatusKey(document, "minesystem.proactive.status.saved");
                AisysSettingsUi.setPersistedStatus(document, saved);
            });
        }
        Element promptDisclosure = AisysSettingsUi.byId(document, AisysProactiveUi.PROMPT_TOGGLE_ID);
        if (promptDisclosure != null) {
            promptDisclosure.addEventListener("click", event -> AisysProactiveUi.togglePrompt(document));
        }
        // The switches flip the hidden checkboxes the form reads; a programmatic write raises no change
        // event, so each marks the tab dirty itself and the shared autosave picks it up.
        for (String[] pair : AisysProactiveUi.SWITCHES) {
            Element switchButton = AisysSettingsUi.byId(document, pair[0]);
            if (switchButton == null) continue;
            String checkbox = pair[1];
            switchButton.addEventListener("click", event -> {
                AisysProactiveUi.toggleSwitch(document, checkbox);
                AisysProactiveUi.showPersonaState(document, com.minesystem.persona.PersonaRegistry.active());
                markDirty(AisysSettingsUi.Tab.PROACTIVE, 500);
            });
        }
        for (String id : new String[]{AisysProactiveUi.MIN_INTERVAL_ID, AisysProactiveUi.SILENCE_ID,
                AisysProactiveUi.ENV_COOLDOWN_ID}) {
            Element field = AisysSettingsUi.byId(document, id);
            if (field != null) field.addEventListener("input", event -> AisysProactiveUi.paint(document));
        }
        Element proTry = AisysSettingsUi.byId(document, AisysSettingsUi.PRO_TRY_ID);
        if (proTry != null) {
            proTry.addEventListener("click", event -> {
                if (!commit(document, AisysSettingsUi.Tab.PROACTIVE)) return;
                com.minesystem.proactive.ProactiveController controller = AisysMod.getProactive();
                if (controller == null) {
                    AisysProactiveUi.setError(document, "");
                    AisysSettingsUi.setStatusKey(document, "minesystem.proactive.status.unavailable");
                    return;
                }
                String refusal = controller.tryNow();
                AisysProactiveUi.setError(document, refusal == null ? "" : refusal);
                AisysSettingsUi.setStatusKey(document, refusal == null
                        ? "minesystem.proactive.status.started"
                        : "minesystem.proactive.status.refused");
            });
        }
        Element ifaceSave = AisysSettingsUi.byId(document, AisysSettingsUi.IFACE_SAVE_ID);
        if (ifaceSave != null) {
            ifaceSave.addEventListener("click", event -> commit(document, AisysSettingsUi.Tab.INTERFACE));
        }
        Element editLayout = AisysSettingsUi.byId(document, AisysSettingsUi.IFACE_EDIT_LAYOUT_ID);
        if (editLayout != null) editLayout.addEventListener("click", event -> openLayoutEditor(document));
        Element resetLayout = AisysSettingsUi.byId(document, AisysSettingsUi.IFACE_RESET_LAYOUT_ID);
        if (resetLayout != null) resetLayout.addEventListener("click", event -> {
            com.minesystem.avatar.HudAvatar hud = com.minesystem.avatar.HudAvatar.instance();
            if (hud != null) hud.resetLayout();
            else {
                com.minesystem.config.AisysConfig.HUD_LAYOUT.set("");
                com.minesystem.config.AisysConfig.SPEC.save();
            }
            AisysSettingsUi.setStatusKey(document, "minesystem.iface.layout.resetDone");
        });
        // The segmented choices and the speed stepper write the same controls the commit reads (the
        // hidden selects, the speed field); a programmatic write raises no change event, so they mark
        // the tab dirty themselves and the shared autosave picks it up.
        wireInterfaceChoice(document, AisysSettingsUi.IFACE_MODE_SUBTITLE_ID, AisysSettingsUi.IFACE_MODE_ID, "subtitle");
        wireInterfaceChoice(document, AisysSettingsUi.IFACE_MODE_BUBBLE_ID, AisysSettingsUi.IFACE_MODE_ID, "bubble");
        wireInterfaceChoice(document, AisysSettingsUi.IFACE_PIN_LEFT_ID, AisysSettingsUi.IFACE_PIN_SIDE_ID, "left");
        wireInterfaceChoice(document, AisysSettingsUi.IFACE_PIN_RIGHT_ID, AisysSettingsUi.IFACE_PIN_SIDE_ID, "right");
        wireInterfaceScaleChoice(document, AisysSettingsUi.IFACE_SCALE_SMALL_ID, com.minesystem.client.ui.AisysPageScale.PRESET_SMALL);
        wireInterfaceScaleChoice(document, AisysSettingsUi.IFACE_SCALE_AUTO_ID, com.minesystem.client.ui.AisysPageScale.PRESET_AUTO);
        wireInterfaceScaleChoice(document, AisysSettingsUi.IFACE_SCALE_LARGE_ID, com.minesystem.client.ui.AisysPageScale.PRESET_LARGE);
        wireInterfaceScaleChoice(document, AisysSettingsUi.IFACE_SCALE_XLARGE_ID, com.minesystem.client.ui.AisysPageScale.PRESET_XLARGE);
        for (String[] field : AisysSettingsUi.IFACE_NOTICE_FIELDS) {
            String checkboxId = field[0];
            Element sw = AisysSettingsUi.byId(document, AisysSettingsUi.noticeSwitchId(checkboxId));
            if (sw == null) continue;
            sw.addEventListener("click", event -> {
                AisysSettingsUi.toggleInterfaceSwitch(document, checkboxId);
                markDirty(AisysSettingsUi.Tab.INTERFACE, 400);
            });
        }
        wireSpeedStep(document, AisysSettingsUi.IFACE_SPEED_DOWN_ID, -1);
        wireSpeedStep(document, AisysSettingsUi.IFACE_SPEED_UP_ID, 1);
        Element speedField = AisysSettingsUi.byId(document, AisysSettingsUi.IFACE_SPEED_ID);
        if (speedField != null) speedField.addEventListener("input",
                event -> AisysSettingsUi.paintInterfaceChoices(document));
        Element replay = AisysSettingsUi.byId(document, "hudReplay");
        if (replay != null) replay.addEventListener("click", event -> {
            com.minesystem.client.ui.SettingsHudPreview.replay(document);
            AisysSettingsUi.refreshHudPreview(document);
        });

        Element close = AisysSettingsUi.byId(document, "close");
        if (close != null) {
            close.addEventListener("click", event -> onClose());
        }

        editing = sources.active();
        refresh(document, sources);

        // Navigation must remain available even when the optional voice services are absent.
        for (AisysSettingsUi.Tab tab : AisysSettingsUi.Tab.values()) {
            Element button = AisysSettingsUi.byId(document, AisysSettingsUi.tabButtonId(tab));
            if (button != null) button.addEventListener("click", event -> showPage(document, tab));
        }
        wireAudio(document);
        // Chat first: it is the tab the page exists for. Returning from layout editing reopens Interface.
        currentTab = activationFlow ? AisysSettingsUi.Tab.CHAT : initialTab;
        AisysSettingsUi.showTab(document, currentTab);
        AisysSettingsUi.markActiveTab(document, currentTab);
        applyTabState(document, currentTab);
        screenGeneration = document.getRefreshGeneration();
        wireAutosave(document);
    }

    private void wireAutosave(Document document) {
        for (String id : new String[]{AisysSettingsUi.NAME_ID, AisysSettingsUi.BASE_URL_ID,
                AisysSettingsUi.API_KEY_ID, AisysSettingsUi.MODEL_CONTEXT_ID,
                AisysSettingsUi.MODEL_MAX_TOKENS_ID}) {
            Element field = AisysSettingsUi.byId(document, id);
            if (field != null) {
                field.addEventListener("input", event -> markDirty(AisysSettingsUi.Tab.CHAT, 500));
                field.addEventListener("change", event -> markDirty(AisysSettingsUi.Tab.CHAT, 500));
                if (AisysSettingsUi.NAME_ID.equals(id)) field.addEventListener("input", event -> {
                    Element title = AisysSettingsUi.byId(document, AisysSettingsUi.SOURCE_TITLE_ID);
                    if (title != null) title.setTextContent(AisysSettingsUi.read(document, id));
                });
                if (AisysSettingsUi.BASE_URL_ID.equals(id)) field.addEventListener("input", event ->
                        AisysSettingsUi.updateBaseUrlPreview(document, editing));
            }
        }
        Element protocol = AisysSettingsUi.byId(document, AisysSettingsUi.PROTOCOL_ID);
        if (protocol != null) protocol.addEventListener("change", event -> {
            AisysSettingsUi.updateBaseUrlPreview(document, editing);
            markDirty(AisysSettingsUi.Tab.CHAT, 500);
        });

        String[] audioFields = {AisysSettingsUi.VOICE_ENABLED_ID, AisysSettingsUi.LISTEN_ALWAYS_ON_ID,
                AisysSettingsUi.MIC_SECONDS_ID, AisysSettingsUi.SILENCE_MS_ID,
                AisysSettingsUi.MIN_SPEECH_MS_ID, AisysSettingsUi.ENERGY_THRESHOLD_ID,
                AisysSettingsUi.PRE_ROLL_MS_ID, AisysSettingsUi.ASR_BASE_URL_ID,
                AisysSettingsUi.ASR_API_KEY_ID, AisysSettingsUi.ASR_MODEL_ID,
                AisysSettingsUi.ASR_LANGUAGE_ID, AisysSettingsUi.TTS_ENABLED_ID,
                AisysSettingsUi.TTS_ADAPTER_ID, AisysSettingsUi.TTS_BASE_URL_ID,
                AisysSettingsUi.TTS_API_KEY_ID, AisysSettingsUi.TTS_MODEL_ID,
                AisysSettingsUi.TTS_VOICE_ID, AisysSettingsUi.TTS_CONTROL_ID,
                AisysSettingsUi.TTS_FORMAT_ID, AisysSettingsUi.TTS_VOLUME_ID,
                AisysSettingsUi.TTS_REF_PATH_ID, AisysSettingsUi.TTS_REF_TEXT_ID,
                AisysSettingsUi.TTS_CLONE_NAME_ID};
        for (String id : audioFields) {
            Element field = AisysSettingsUi.byId(document, id);
            if (field == null) continue;
            field.addEventListener("input", event -> {
                if (isTtsField(id) && previewPlaying) stopTtsPreview(document);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
                AisysSettingsUi.updateAudioNav(document);
            });
            field.addEventListener("change", event -> {
                if (isTtsField(id) && previewPlaying) stopTtsPreview(document);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
                AisysSettingsUi.updateAudioNav(document);
            });
        }
        Element previewText = AisysSettingsUi.byId(document, AisysSettingsUi.TTS_PREVIEW_TEXT_ID);
        if (previewText != null) previewText.addEventListener("input", event -> {
            if (previewPlaying) stopTtsPreview(document);
        });
        for (String id : new String[]{AisysProactiveUi.ENABLED_ID, AisysProactiveUi.MIN_INTERVAL_ID,
                AisysProactiveUi.SILENCE_ID, AisysProactiveUi.ENV_COOLDOWN_ID,
                AisysProactiveUi.TRIG_JOURNAL_ID, AisysProactiveUi.TRIG_SILENCE_ID,
                AisysProactiveUi.TRIG_BACK_ID, AisysProactiveUi.TRIG_ENVIRONMENT_ID,
                AisysProactiveUi.TRIG_FIRST_ID}) {
            Element field = AisysSettingsUi.byId(document, id);
            if (field != null) {
                field.addEventListener("input", event -> markDirty(AisysSettingsUi.Tab.PROACTIVE, 500));
                field.addEventListener("change", event -> markDirty(AisysSettingsUi.Tab.PROACTIVE, 500));
            }
        }
        for (String id : new String[]{AisysSettingsUi.IFACE_CORNER_ID, AisysSettingsUi.IFACE_SIZE_ID,
                AisysSettingsUi.IFACE_BUBBLE_ID, AisysSettingsUi.IFACE_PREVIEW_ID, AisysSettingsUi.IFACE_SPEAK_ID,
                AisysSettingsUi.IFACE_STAY_ID,
                AisysSettingsUi.IFACE_MODE_ID, AisysSettingsUi.IFACE_SPEED_ID, AisysSettingsUi.IFACE_PIN_SIDE_ID}) {
            Element field = AisysSettingsUi.byId(document, id);
            if (field != null) {
                field.addEventListener("input", event -> markDirty(AisysSettingsUi.Tab.INTERFACE, 400));
                field.addEventListener("change", event -> markDirty(AisysSettingsUi.Tab.INTERFACE, 400));
            }
        }
    }

    /**
     * Saves the Interface tab, then leaves the page for in-game layout editing over the world. Refused,
     * with a reason, when there is no world, no active companion or the HUD is switched off - the HUD
     * only exists in those conditions.
     */
    private void openLayoutEditor(Document document) {
        Minecraft minecraft = Minecraft.getInstance();
        com.minesystem.avatar.HudAvatar hud = com.minesystem.avatar.HudAvatar.instance();
        var context = AisysMod.companion();
        if (minecraft.level == null || context == null || !context.isActivated() || hud == null || !hud.isEnabled()) {
            AisysSettingsUi.setStatusKey(document, "minesystem.iface.layout.unavailable");
            return;
        }
        if (!commit(document, AisysSettingsUi.Tab.INTERFACE)) return;
        minecraft.setScreen(new HudLayoutScreen(true));
    }

    private void wireInterfaceChoice(Document document, String buttonId, String selectId, String value) {
        Element button = AisysSettingsUi.byId(document, buttonId);
        if (button == null) return;
        button.addEventListener("click", event -> {
            AisysSettingsUi.chooseInterfaceOption(document, selectId, value);
            AisysSettingsUi.refreshHudPreview(document);
            markDirty(AisysSettingsUi.Tab.INTERFACE, 400);
        });
    }

    private void wireInterfaceScaleChoice(Document document, String buttonId, String preset) {
        Element button = AisysSettingsUi.byId(document, buttonId);
        if (button == null) return;
        button.addEventListener("click", event -> {
            String normalized = com.minesystem.client.ui.AisysPageScale.normalizePreset(preset);
            AisysSettingsUi.chooseInterfaceOption(document, AisysSettingsUi.IFACE_UI_SCALE_ID, normalized);
            try {
                com.minesystem.config.AisysConfig.HUD_UI_SCALE.set(normalized);
            } catch (RuntimeException ignored) {
                // Config unavailable in headless tests.
            }
            if (minecraft != null && minecraft.getWindow() != null) {
                var window = minecraft.getWindow();
                com.minesystem.client.ui.AisysPageScale.apply(document, window.getGuiScale(),
                        window.getWidth(), window.getHeight(), normalized);
            }
            markDirty(AisysSettingsUi.Tab.INTERFACE, 400);
        });
    }

    private void wireSpeedStep(Document document, String buttonId, int delta) {
        Element button = AisysSettingsUi.byId(document, buttonId);
        if (button == null) return;
        button.addEventListener("click", event -> {
            AisysSettingsUi.stepInterfaceSpeed(document, delta);
            AisysSettingsUi.refreshHudPreview(document);
            markDirty(AisysSettingsUi.Tab.INTERFACE, 400);
        });
    }

    private static boolean isTtsField(String id) {
        return id != null && id.startsWith("tts");
    }

    private void markDirty(AisysSettingsUi.Tab tab, long delayMs) {
        switch (tab) {
            case CHAT -> chatDirty = true;
            case AUDIO -> audioDirty = true;
            case PROACTIVE -> proactiveDirty = true;
            case INTERFACE -> interfaceDirty = true;
        }
        saveDueAt = System.currentTimeMillis() + delayMs;
        Document document = getLinkedDocument();
        if (document != null && !document.isDisposed()) AisysSettingsUi.setStatusState(document, "dirty");
    }

    @Override
    public void tick() {
        super.tick();
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed() || !document.isCurrentGeneration(screenGeneration)) return;
        long now = System.currentTimeMillis();
        if (confirmationExpiresAt != 0 && now > confirmationExpiresAt) {
            confirmationExpiresAt = 0;
            if (!pendingModelRemoval.isBlank()) {
                AisysSettingsUi.setModelRemoveConfirmation(document, pendingModelRemoval, false);
            }
            pendingModelRemoval = "";
            pendingSourceRemoval = "";
            Element remove = AisysSettingsUi.byId(document, "remove");
            if (remove != null) AisysSettingsUi.setRemoveConfirmation(remove, false);
        }
        if (currentTab == AisysSettingsUi.Tab.AUDIO && micLevelTesting) {
            com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
            if (voice == null || !voice.isMicLevelTesting()) {
                micLevelTesting = false;
                AisysSettingsUi.setMicLevel(document, 0,
                        parseThreshold(AisysSettingsUi.read(document, AisysSettingsUi.ENERGY_THRESHOLD_ID)), false);
                AisysSettingsUi.setAudioError(document,
                        Component.translatable("minesystem.audio.micUnavailable").getString());
            }
        }
        if (currentTab == AisysSettingsUi.Tab.PROACTIVE) updateProactiveLiveState(document);
        if (currentTab == AisysSettingsUi.Tab.INTERFACE) AisysSettingsUi.previewInterfaceFields(document);
        if (currentTab == AisysSettingsUi.Tab.AUDIO && previewPlaybackStarted
                && !previewPlayback.isPlaying()) {
            previewPlaybackStarted = false;
            previewPlaying = false;
            AisysSettingsUi.setTtsPreviewStatus(document,
                    Component.translatable("minesystem.audio.status.finished").getString());
        }
        if (saveDueAt == 0 || now < saveDueAt) return;
        saveDueAt = 0;
        AisysSettingsUi.setStatusState(document, "saving");
        commit(document, currentTab);
    }

    private void updateProactiveLiveState(Document document) {
        com.minesystem.persona.Persona persona = com.minesystem.persona.PersonaRegistry.active();
        String promptKey = proactivePersonaPromptKey(persona);
        if (!promptKey.equals(proactivePersonaPromptKey)) {
            AisysProactiveUi.showPersona(document, persona);
            proactivePersonaPromptKey = promptKey;
        } else {
            AisysProactiveUi.showPersonaState(document, persona);
        }
        com.minesystem.proactive.ProactiveController controller = AisysMod.getProactive();
        if (controller != null) {
            AisysProactiveUi.showReason(document, controller.lastRefusal(), controller.hasCandidate());
            com.minesystem.proactive.ProactiveSettings settings = AisysMod.getProactiveSettings();
            AisysProactiveUi.showCountdown(document, controller.secondsUntilInterval(),
                    settings == null ? 0 : settings.minIntervalSeconds);
        }
    }

    private static String proactivePersonaPromptKey(com.minesystem.persona.Persona persona) {
        if (persona == null) return "";
        StringBuilder key = new StringBuilder(String.valueOf(persona.id)).append('\0')
                .append(persona.proactive != null && persona.proactive.enabled).append('\0')
                .append(persona.proactive == null ? "" : String.valueOf(persona.proactive.prompt));
        if (persona.proactive != null && persona.proactive.affinityGates != null) {
            for (var gate : persona.proactive.affinityGates) {
                if (gate != null) key.append('\0').append(gate.dimension).append(':').append(gate.minTier);
            }
        }
        return key.toString();
    }

    /** Applies pending edits and releases user-requested audio resources before the page goes away. */
    @Override
    public void onClose() {
        Document document = getLinkedDocument();
        if (document != null && !document.isDisposed()) commit(document, currentTab);
        stopMicLevelTest(document);
        stopTtsPreview(document);
        audioServiceGeneration++;
        screenGeneration++;
        super.onClose();
        com.minesystem.client.AisysImeCompat.forceImeOff();
    }

    /** Pushes the stored listen settings into the running voice controller. */
    private static void syncListenMode() {
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (voice != null) voice.applyListenMode();
    }

    // ---- audio tab ---------------------------------------------------------

    /** Wires the audio page: tab switching, form load, fetch/clone/test actions. */
    /**
     * Wires one audio key field's eye button and blur commit.
     *
     * <p>Uses native {@code type="password"} / {@code type="text"} masking so focusing/selecting never
     * reveals plaintext and repeated clicks inside the field never clobber in-progress edits.
     */
    private void wireAudioKey(Document document, String fieldId, String eyeId) {
        Element eye = AisysSettingsUi.byId(document, eyeId);
        if (eye != null) {
            eye.addEventListener("click", event ->
                    AisysSettingsUi.toggleKeyRevealed(document, fieldId, eyeId));
        }
        Element field = AisysSettingsUi.byId(document, fieldId);
        if (field == null) return;
        field.addEventListener("blur", event -> commit(document, AisysSettingsUi.Tab.AUDIO));
    }

    private void wireAudio(Document document) {
        VoiceSettings settings = AisysMod.getVoiceSettings();
        com.minesystem.voice.TtsAdapterStore adapters = AisysMod.getTtsAdapters();
        if (settings == null || adapters == null) {
            AisysSettingsUi.setAudioError(document, "voice settings unavailable");
            return;
        }

        AisysSettingsUi.localizeAudio(document);
        AisysSettingsUi.fillAdapters(document, adapters.all(), settings.tts.adapterId);
        AisysSettingsUi.fillFormats(document);
        AisysSettingsUi.showAudio(document, settings);
        AisysSettingsUi.setAdapterNote(document, adapters.find(settings.tts.adapterId));
        AisysSettingsUi.setAdapterFields(document, adapters.find(settings.tts.adapterId));
        AisysSettingsUi.showAudioSection(document, AisysSettingsUi.activeAudioSection());
        // The audio tab's two keys use native password masking just like the chat source key.
        wireAudioKey(document, AisysSettingsUi.ASR_API_KEY_ID, AisysSettingsUi.ASR_KEY_EYE_ID);
        wireAudioKey(document, AisysSettingsUi.TTS_API_KEY_ID, AisysSettingsUi.TTS_KEY_EYE_ID);


        Element adapter = AisysSettingsUi.byId(document, AisysSettingsUi.TTS_ADAPTER_ID);
        if (adapter != null) {
            adapter.addEventListener("change", event -> {
                String id = AisysSettingsUi.read(document, AisysSettingsUi.TTS_ADAPTER_ID);
                TtsAdapter selected = adapters.find(id);
                if (selected != null) {
                    String nextUrl = com.minesystem.voice.VoicePresets.resolveTtsBaseUrl(
                            AisysSettingsUi.read(document, AisysSettingsUi.TTS_BASE_URL_ID), selected);
                    String nextModel = com.minesystem.voice.VoicePresets.resolveTtsModel(
                            AisysSettingsUi.read(document, AisysSettingsUi.TTS_MODEL_ID), selected);
                    String nextVoice = com.minesystem.voice.VoicePresets.resolveTtsVoice(
                            AisysSettingsUi.read(document, AisysSettingsUi.TTS_VOICE_ID), selected);
                    AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_BASE_URL_ID, nextUrl);
                    AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_MODEL_ID, nextModel);
                    AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_VOICE_ID, nextVoice);
                }
                AisysSettingsUi.setAdapterNote(document, selected);
                AisysSettingsUi.setAdapterFields(document, selected);
                AisysSettingsUi.updateAudioNav(document);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            });
        }

        Element asrPreset = AisysSettingsUi.byId(document, AisysSettingsUi.ASR_PRESET_ID);
        if (asrPreset != null) {
            asrPreset.addEventListener("change", event -> {
                String presetId = AisysSettingsUi.read(document, AisysSettingsUi.ASR_PRESET_ID);
                var preset = com.minesystem.voice.VoicePresets.findAsr(presetId);
                if (!com.minesystem.voice.VoicePresets.ASR_CUSTOM_ID.equals(preset.id())) {
                    AisysSettingsUi.setValue(document, AisysSettingsUi.ASR_BASE_URL_ID, preset.baseUrl());
                    AisysSettingsUi.setValue(document, AisysSettingsUi.ASR_MODEL_ID, preset.model());
                    AisysSettingsUi.setValue(document, AisysSettingsUi.ASR_LANGUAGE_ID, preset.language());
                }
                AisysSettingsUi.setAsrPresetNote(document, preset.id());
                AisysSettingsUi.updateAudioNav(document);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            });
        }

        Element asrReuseKey = AisysSettingsUi.byId(document, AisysSettingsUi.ASR_REUSE_KEY_ID);
        if (asrReuseKey != null) {
            asrReuseKey.addEventListener("click", event -> copyAudioKey(document,
                    AisysSettingsUi.TTS_API_KEY_ID, AisysSettingsUi.ASR_API_KEY_ID,
                    AisysSettingsUi.ASR_KEY_EYE_ID));
        }
        Element ttsReuseKey = AisysSettingsUi.byId(document, AisysSettingsUi.TTS_REUSE_KEY_ID);
        if (ttsReuseKey != null) {
            ttsReuseKey.addEventListener("click", event -> copyAudioKey(document,
                    AisysSettingsUi.ASR_API_KEY_ID, AisysSettingsUi.TTS_API_KEY_ID,
                    AisysSettingsUi.TTS_KEY_EYE_ID));
        }
        Element asrTest = AisysSettingsUi.byId(document, AisysSettingsUi.ASR_TEST_ID);
        if (asrTest != null) {
            asrTest.addEventListener("click", event -> testAsr(document));
        }

        for (String[] sens : new String[][]{
                {AisysSettingsUi.MIC_SENS_QUIET_ID, "quiet"},
                {AisysSettingsUi.MIC_SENS_NORMAL_ID, "normal"},
                {AisysSettingsUi.MIC_SENS_NOISY_ID, "noisy"}}) {
            Element btn = AisysSettingsUi.byId(document, sens[0]);
            var preset = com.minesystem.voice.VoicePresets.findMicPreset(sens[1]);
            if (btn == null || preset == null) continue;
            btn.addEventListener("click", event -> {
                AisysSettingsUi.setValue(document, AisysSettingsUi.ENERGY_THRESHOLD_ID,
                        Integer.toString(preset.energyThreshold()));
                AisysSettingsUi.setValue(document, AisysSettingsUi.SILENCE_MS_ID,
                        Integer.toString(preset.silenceMs()));
                AisysSettingsUi.setValue(document, AisysSettingsUi.MIN_SPEECH_MS_ID,
                        Integer.toString(preset.minSpeechMs()));
                AisysSettingsUi.setValue(document, AisysSettingsUi.PRE_ROLL_MS_ID,
                        Integer.toString(preset.preRollMs()));
                AisysSettingsUi.paintAudio(document);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            });
        }

        for (String[] nav : new String[][]{{AisysSettingsUi.AUDIO_NAV_INPUT_ID, "input"},
                {AisysSettingsUi.AUDIO_NAV_ASR_ID, "asr"},
                {AisysSettingsUi.AUDIO_NAV_TTS_ID, "tts"}}) {
            Element button = AisysSettingsUi.byId(document, nav[0]);
            if (button != null) button.addEventListener("click", event -> {
                if (micLevelTesting && !"input".equals(nav[1])) stopMicLevelTest(document);
                if (previewPlaying && !"tts".equals(nav[1])) stopTtsPreview(document);
                audioServiceGeneration++;
                AisysSettingsUi.markAudioSection(document, nav[1]);
                AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.ready");
            });
        }

        // Switches and the input-mode segments write the hidden checkboxes applyAudio reads. A
        // programmatic write raises no change event, so they mark the tab dirty themselves.
        for (String[] pair : AisysSettingsUi.AUDIO_SWITCHES) {
            Element switchButton = AisysSettingsUi.byId(document, pair[0]);
            if (switchButton == null) continue;
            String checkbox = pair[1];
            switchButton.addEventListener("click", event -> {
                if (AisysSettingsUi.TTS_ENABLED_ID.equals(checkbox) && previewPlaying) stopTtsPreview(document);
                AisysSettingsUi.setAudioChoice(document, checkbox, !AisysSettingsUi.checked(document, checkbox));
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            });
        }
        for (String[] mode : new String[][]{{AisysSettingsUi.INPUT_MODE_PTT_ID, "false"},
                {AisysSettingsUi.INPUT_MODE_OPEN_ID, "true"}}) {
            Element button = AisysSettingsUi.byId(document, mode[0]);
            if (button == null) continue;
            boolean open = Boolean.parseBoolean(mode[1]);
            button.addEventListener("click", event -> {
                AisysSettingsUi.setAudioChoice(document, AisysSettingsUi.LISTEN_ALWAYS_ON_ID, open);
                markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            });
        }
        for (String paramId : new String[]{AisysSettingsUi.ENERGY_THRESHOLD_ID,
                AisysSettingsUi.SILENCE_MS_ID, AisysSettingsUi.MIN_SPEECH_MS_ID}) {
            Element field = AisysSettingsUi.byId(document, paramId);
            if (field != null) field.addEventListener("input",
                    event -> AisysSettingsUi.paintAudio(document));
        }

        Element micTest = AisysSettingsUi.byId(document, AisysSettingsUi.MIC_TEST_ID);
        if (micTest != null) micTest.addEventListener("click", event -> {
            if (micLevelTesting) {
                stopMicLevelTest(document);
                return;
            }
            int threshold = parseThreshold(AisysSettingsUi.read(document, AisysSettingsUi.ENERGY_THRESHOLD_ID));
            com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
            long meterRequest = ++micTestGeneration;
            if (voice == null || !voice.startMicLevelTest(rms -> Minecraft.getInstance().execute(() -> {
                if (meterRequest == micTestGeneration && micLevelTesting && !document.isDisposed()
                        && document.isCurrentGeneration(screenGeneration)
                        && Minecraft.getInstance().screen == this
                        && currentTab == AisysSettingsUi.Tab.AUDIO) {
                    AisysSettingsUi.setMicLevel(document, rms, threshold, true);
                }
            }))) {
                AisysSettingsUi.setMicLevel(document, 0, threshold, false);
                AisysSettingsUi.setAudioError(document, Component.translatable("minesystem.audio.micUnavailable").getString());
                return;
            }
            micLevelTesting = true;
            AisysSettingsUi.setMicLevel(document, 0, threshold, true);

        });
        Element resetInput = AisysSettingsUi.byId(document, "audioReset");
        if (resetInput != null) resetInput.addEventListener("click", event -> {
            AisysSettingsUi.applyAudio(document, settings);
            settings.voiceEnabled = false;
            settings.listen = new VoiceSettings.Listen();
            AisysSettingsUi.showAudio(document, settings);
            boolean saved = settings.save();
            saveDueAt = 0;
            audioDirty = !saved;
            syncListenMode();
            AisysSettingsUi.setPersistedStatus(document, saved);
        });

        Element save = AisysSettingsUi.byId(document, "audioSave");
        if (save != null) save.addEventListener("click", event -> {
            AisysSettingsUi.applyAudio(document, settings);
            boolean saved = settings.save();
            saveDueAt = 0;
            audioDirty = !saved;
            syncListenMode();
            AisysSettingsUi.setAudioError(document, "");
            AisysSettingsUi.setPersistedStatus(document, saved);
        });

        wirePicker(document, AisysSettingsUi.ASR_MODEL_PICKER_ID, AisysSettingsUi.ASR_MODEL_ID);
        wirePicker(document, AisysSettingsUi.TTS_MODEL_PICKER_ID, AisysSettingsUi.TTS_MODEL_ID);
        wirePicker(document, AisysSettingsUi.VOICE_PICKER_ID, AisysSettingsUi.TTS_VOICE_ID);

        Element asrFetch = AisysSettingsUi.byId(document, "asrFetch");
        if (asrFetch != null) {
            asrFetch.addEventListener("click", event -> fetchAudioModels(document,
                    AisysSettingsUi.ASR_BASE_URL_ID, AisysSettingsUi.ASR_API_KEY_ID,
                    "asrModelPickerField", AisysSettingsUi.ASR_MODEL_PICKER_ID));
        }
        Element ttsFetch = AisysSettingsUi.byId(document, "ttsFetch");
        if (ttsFetch != null) {
            ttsFetch.addEventListener("click", event -> fetchAudioModels(document,
                    AisysSettingsUi.TTS_BASE_URL_ID, AisysSettingsUi.TTS_API_KEY_ID,
                    "ttsModelPickerField", AisysSettingsUi.TTS_MODEL_PICKER_ID));
        }

        Element ttsVoices = AisysSettingsUi.byId(document, "ttsVoices");
        if (ttsVoices != null) {
            ttsVoices.addEventListener("click", event -> fetchVoices(document));
        }
        Element browse = AisysSettingsUi.byId(document, "refBrowse");
        if (browse != null) browse.addEventListener("click", event -> {
            try {
                String file = org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                        "Reference audio", AisysSettingsUi.read(document, AisysSettingsUi.TTS_REF_PATH_ID),
                        (org.lwjgl.PointerBuffer) null, "Audio file", false);
                if (file != null && !file.isBlank()) {
                    stopTtsPreview(document);
                    AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_REF_PATH_ID, file);
                    markDirty(AisysSettingsUi.Tab.AUDIO, 500);
                }
            } catch (RuntimeException | LinkageError failure) {
                AisysSettingsUi.setAudioError(document,
                        Component.translatable("minesystem.audio.refBrowseUnavailable").getString());
            }
        });
        Element ttsClone = AisysSettingsUi.byId(document, "ttsClone");
        if (ttsClone != null) {
            ttsClone.addEventListener("click", event -> cloneVoice(document));
        }
        Element ttsTest = AisysSettingsUi.byId(document, "ttsTest");
        if (ttsTest != null) ttsTest.addEventListener("click", event -> testSpeak(document));
        Element ttsStop = AisysSettingsUi.byId(document, "ttsStop");
        if (ttsStop != null) ttsStop.addEventListener("click", event -> stopTtsPreview(document));

        }
    /**
     * Switches tabs, persisting the page being left.
     *
     * <p>Each tab owns different state, so leaving one commits its pending edits: chat edits a source,
     * audio edits the voice settings, proactive edits its own file, and the interface tab edits config
     * values. Committing the wrong one, or none, is how an edit gets silently dropped by a tab switch.
     */
    private void showPage(Document document, AisysSettingsUi.Tab tab) {
        if (tab == currentTab) return;
        if (!commit(document, currentTab)) return;
        saveDueAt = 0;
        if (currentTab == AisysSettingsUi.Tab.AUDIO) {
            audioServiceGeneration++;
            stopMicLevelTest(document);
            stopTtsPreview(document);
        }
        currentTab = tab;
        audioTab = tab == AisysSettingsUi.Tab.AUDIO;
        AisysSettingsUi.showTab(document, tab);
        AisysSettingsUi.markActiveTab(document, tab);
        applyTabState(document, tab);
    }

    /** Persists the pending fields of one tab and reports the real save result. */
    private boolean commit(Document document, AisysSettingsUi.Tab tab) {
        if (document == null || document.isDisposed()) return false;
        VoiceSettings settings = AisysMod.getVoiceSettings();
        boolean saved;
        switch (tab) {
            case AUDIO -> {
                if (settings == null) return false;
                AisysSettingsUi.applyAudio(document, settings);
                saved = settings.save();
                if (saved) syncListenMode();
                audioDirty = !saved;
            }
            case CHAT -> {
                LlmSources sources = AisysMod.getSources();
                if (editing == null || sources == null) return false;
                AisysSettingsUi.applyForm(document, editing);
                AisysSettingsUi.applyModelEditors(document, editing);
                saved = sources.update(editing);
                chatDirty = !saved;
            }
            case PROACTIVE -> {
                saved = AisysSettingsUi.commitProactive(document);
                proactiveDirty = !saved;
            }
            case INTERFACE -> {
                saved = AisysSettingsUi.commitInterface(document);
                interfaceDirty = !saved;
            }
            default -> saved = false;
        }
        if (saved) saveDueAt = 0;
        AisysSettingsUi.setPersistedStatus(document, saved);
        return saved;
    }

    private void applyTabState(Document document, AisysSettingsUi.Tab tab) {
        switch (tab) {
            case CHAT -> {
                if (editing != null) AisysSettingsUi.showSource(document, editing, expandedModelId);
            }
            case AUDIO -> {
                VoiceSettings settings = AisysMod.getVoiceSettings();
                if (settings != null) {
                    AisysSettingsUi.showAudio(document, settings);
                    com.minesystem.voice.TtsAdapterStore adapters = AisysMod.getTtsAdapters();
                    TtsAdapter adapter = adapters == null ? null : adapters.find(settings.tts.adapterId);
                    AisysSettingsUi.setAdapterFields(document, adapter);
                    AisysSettingsUi.showAudioSection(document, AisysSettingsUi.activeAudioSection());
                }
            }
            case PROACTIVE -> {
                AisysSettingsUi.showProactiveTab(document);
                proactivePersonaPromptKey = proactivePersonaPromptKey(
                        com.minesystem.persona.PersonaRegistry.active());
            }
            case INTERFACE -> AisysSettingsUi.showInterfaceTab(document);
        }
        refreshStatus(document, tab);
    }

    /** A status line that describes the tab rather than the last thing any tab did. */
    private void refreshStatus(Document document, AisysSettingsUi.Tab tab) {
        AisysSettingsUi.setStatusKey(document, switch (tab) {
            case CHAT -> "minesystem.sources.status.ready";
            case AUDIO -> "minesystem.audio.status.ready";
            case PROACTIVE -> "minesystem.proactive.status.ready";
            case INTERFACE -> "minesystem.iface.status.ready";
        });
    }

    /** Picker selects feed their free-text field; the field stays the source of truth. */
    private void wirePicker(Document document, String pickerId, String targetId) {
        Element picker = AisysSettingsUi.byId(document, pickerId);
        if (picker == null) return;
        picker.addEventListener("change", event -> {
            AisysSettingsUi.applyPicker(document, pickerId, targetId);
            markDirty(AisysSettingsUi.Tab.AUDIO, 500);
            AisysSettingsUi.updateAudioNav(document);
        });
    }

    /** Pulls {base}/models for an audio service and offers the ids in its picker. */
    private void fetchAudioModels(Document document, String urlId, String keyId,
                                  String pickerFieldId, String pickerId) {
        if (!commit(document, AisysSettingsUi.Tab.AUDIO)) return;
        String base = AisysSettingsUi.read(document, urlId);
        String key = audioKeyValue(document, keyId);
        String section = "asrModelPickerField".equals(pickerFieldId) ? "asr" : "tts";
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.fetching");

        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        long request = ++audioServiceGeneration;
        FETCHER.submit(() -> {
            ModelCatalog.FetchResult result;
            try {
                result = ModelCatalog.fetch(new ProviderSpec("custom", key, base, "", 0.7, 4096, "", ""));
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] audio model fetch failed: {}", t.toString());
                result = null;
            }
            ModelCatalog.FetchResult outcome = result;
            minecraft.execute(() -> {
                if (request != audioServiceGeneration || document.isDisposed()
                        || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this || currentTab != AisysSettingsUi.Tab.AUDIO
                        || !section.equals(AisysSettingsUi.activeAudioSection())
                        || !base.equals(AisysSettingsUi.read(document, urlId))
                        || !key.equals(audioKeyValue(document, keyId))) return;
                if (outcome == null) {
                    AisysSettingsUi.setAudioError(document, "fetch crashed, see log");
                    AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.failed");
                    return;
                }
                if (!outcome.isOk()) {
                    AisysSettingsUi.setAudioError(document, ModelCatalog.describeError(outcome));
                    AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.failed");
                    return;
                }
                List<String> ids = outcome.models().stream().map(model -> model.id).toList();
                AisysSettingsUi.fillPicker(document, pickerFieldId, pickerId, ids);
                AisysSettingsUi.setStatus(document, "minesystem.audio.status.fetched", ids.size());
            });
        });
    }

    /** Pulls /audio/voices into the voice picker. */
    private void fetchVoices(Document document) {
        if (!commit(document, AisysSettingsUi.Tab.AUDIO)) return;
        String base = AisysSettingsUi.read(document, AisysSettingsUi.TTS_BASE_URL_ID);
        String key = audioKeyValue(document, AisysSettingsUi.TTS_API_KEY_ID);
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.fetching");

        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        long request = ++audioServiceGeneration;

        FETCHER.submit(() -> {
            List<String> voices = tts.listVoices(base, key);
            minecraft.execute(() -> {
                if (request != audioServiceGeneration || document.isDisposed()
                        || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this || currentTab != AisysSettingsUi.Tab.AUDIO
                        || !"tts".equals(AisysSettingsUi.activeAudioSection())
                        || !base.equals(AisysSettingsUi.read(document, AisysSettingsUi.TTS_BASE_URL_ID))
                        || !key.equals(audioKeyValue(document, AisysSettingsUi.TTS_API_KEY_ID))) return;
                AisysSettingsUi.fillPicker(document, "voicePickerField",
                        AisysSettingsUi.VOICE_PICKER_ID, voices);
                if (voices.isEmpty()) {
                    AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.noVoices");
                } else {
                    AisysSettingsUi.setStatus(document, "minesystem.audio.status.fetched", voices.size());
                }
            });
        });
    }

    /** Uploads the reference audio as a cloned voice; the result lands in the voice field. */
    private void cloneVoice(Document document) {
        if (!commit(document, AisysSettingsUi.Tab.AUDIO)) return;
        com.minesystem.voice.TtsAdapterStore adapters = AisysMod.getTtsAdapters();
        if (adapters == null) return;
        VoiceSettings.Tts cfg = ttsFromForm(document);
        String adapterId = AisysSettingsUi.read(document, AisysSettingsUi.TTS_ADAPTER_ID);
        TtsAdapter adapter = adapters.find(adapterId);
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.cloning");

        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        long request = ++audioServiceGeneration;

        FETCHER.submit(() -> {
            var outcome = tts.cloneVoice(adapter, cfg);
            minecraft.execute(() -> {
                if (request != audioServiceGeneration || document.isDisposed()
                        || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this
                        || currentTab != AisysSettingsUi.Tab.AUDIO
                        || !"tts".equals(AisysSettingsUi.activeAudioSection())
                        || !adapterId.equals(AisysSettingsUi.read(document, AisysSettingsUi.TTS_ADAPTER_ID))
                        || !sameTtsConfig(cfg, ttsFromForm(document))) return;
                if (outcome.ok()) {
                    AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_VOICE_ID, outcome.voiceUri());
                    AisysSettingsUi.setAudioError(document, "");
                    commit(document, AisysSettingsUi.Tab.AUDIO);
                    AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.cloned");
                } else {
                    AisysSettingsUi.setAudioError(document, outcome.error());
                    AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.failed");
                }
            });
        });
    }

    /** Copies an API key between ASR and TTS so shared providers (e.g. SiliconFlow / OpenAI) need one paste. */
    private void copyAudioKey(Document document, String fromId, String toId, String toEyeId) {
        String key = audioKeyValue(document, fromId);
        if (key == null || key.isBlank()) {
            AisysSettingsUi.setAudioError(document,
                    Component.translatable("minesystem.audio.reuseKeyEmpty").getString());
            return;
        }
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setKeyRevealed(document, toId, toEyeId, key, false);
        commit(document, AisysSettingsUi.Tab.AUDIO);
        AisysSettingsUi.setStatusKey(document, "minesystem.audio.status.keyCopied");
    }

    /** Records 3 seconds from the microphone and transcribes through the current ASR form values. */
    private void testAsr(Document document) {
        if (!commit(document, AisysSettingsUi.Tab.AUDIO)) return;
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (voice == null) {
            AisysSettingsUi.setAudioError(document,
                    Component.translatable("minesystem.audio.micUnavailable").getString());
            return;
        }
        if (micLevelTesting) stopMicLevelTest(document);
        String base = AisysSettingsUi.read(document, AisysSettingsUi.ASR_BASE_URL_ID);
        String key = audioKeyValue(document, AisysSettingsUi.ASR_API_KEY_ID);
        String model = AisysSettingsUi.read(document, AisysSettingsUi.ASR_MODEL_ID);
        String language = AisysSettingsUi.read(document, AisysSettingsUi.ASR_LANGUAGE_ID);
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setAsrTestStatus(document,
                Component.translatable("minesystem.audio.asrTesting").getString());

        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        long request = ++audioServiceGeneration;
        FETCHER.submit(() -> {
            var result = voice.testAsrOnce(base, key, model, language, 3);
            minecraft.execute(() -> {
                if (request != audioServiceGeneration || document.isDisposed()
                        || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this
                        || currentTab != AisysSettingsUi.Tab.AUDIO
                        || !"asr".equals(AisysSettingsUi.activeAudioSection())) return;
                if (!result.ok()) {
                    AisysSettingsUi.setAudioError(document, result.error());
                    AisysSettingsUi.setAsrTestStatus(document,
                            Component.translatable("minesystem.audio.status.failed").getString());
                } else if (result.text().isBlank()) {
                    AisysSettingsUi.setAsrTestStatus(document,
                            Component.translatable("minesystem.audio.asrTestEmpty").getString());
                } else {
                    AisysSettingsUi.setAudioError(document, "");
                    AisysSettingsUi.setAsrTestStatus(document,
                            Component.translatable("minesystem.audio.asrTestHeard", result.text()).getString());
                }
            });
        });
    }

    /** Synthesizes the preview sentence, auto-filling a default sample line when the box is blank. */
    private void testSpeak(Document document) {
        com.minesystem.voice.TtsAdapterStore adapters = AisysMod.getTtsAdapters();
        if (adapters == null) return;
        String rawSentence = AisysSettingsUi.read(document, AisysSettingsUi.TTS_PREVIEW_TEXT_ID);
        if (rawSentence.isBlank()) {
            rawSentence = Component.translatable("minesystem.audio.testSentence").getString();
            AisysSettingsUi.setValue(document, AisysSettingsUi.TTS_PREVIEW_TEXT_ID, rawSentence);
        }
        final String sentence = rawSentence;
        stopTtsPreview(document);
        VoiceSettings.Tts cfg = ttsFromForm(document);
        TtsAdapter adapter = adapters.find(AisysSettingsUi.read(document, AisysSettingsUi.TTS_ADAPTER_ID));
        long request = ++previewGeneration;
        long generation = document.getRefreshGeneration();
        previewPlaying = true;
        previewPlaybackStarted = false;
        AisysSettingsUi.setAudioError(document, "");
        AisysSettingsUi.setTtsPreviewStatus(document,
                Component.translatable("minesystem.audio.status.synthesizing").getString());

        Minecraft minecraft = Minecraft.getInstance();
        previewTask = FETCHER.submit(() -> {
            var result = tts.synthesize(adapter, cfg, sentence);
            minecraft.execute(() -> {
                if (!isPreviewCurrent(document, generation, request)) return;
                if (!result.ok()) {
                    previewPlaying = false;
                    AisysSettingsUi.setAudioError(document, result.error());
                    AisysSettingsUi.setTtsPreviewStatus(document,
                            Component.translatable("minesystem.audio.status.failed").getString());
                    return;
                }
                AisysSettingsUi.setTtsPreviewStatus(document,
                        Component.translatable("minesystem.audio.status.playing").getString());
                previewTask = FETCHER.submit(() -> {
                    if (request != previewGeneration) return;
                    String error = previewPlayback.play(result.audio(), (float) cfg.volume);
                    if (request != previewGeneration) {
                        previewPlayback.stop();
                        return;
                    }
                    minecraft.execute(() -> {
                        if (!isPreviewCurrent(document, generation, request)) return;
                        if (error != null && !error.isBlank()) {
                            previewPlaying = false;
                            AisysSettingsUi.setAudioError(document, error);
                            AisysSettingsUi.setTtsPreviewStatus(document,
                                    Component.translatable("minesystem.audio.status.failed").getString());
                        } else {
                            previewPlaybackStarted = true;
                        }
                    });
                });
            });
        });
    }

    private boolean isPreviewCurrent(Document document, long generation, long request) {
        return request == previewGeneration && !document.isDisposed()
                && document.isCurrentGeneration(generation) && Minecraft.getInstance().screen == this
                && currentTab == AisysSettingsUi.Tab.AUDIO
                && "tts".equals(AisysSettingsUi.activeAudioSection());
    }

    private void stopTtsPreview(Document document) {
        boolean wasPlaying = previewPlaying;
        previewGeneration++;
        java.util.concurrent.Future<?> task = previewTask;
        previewTask = null;
        if (task != null) task.cancel(true);
        previewPlayback.stop();
        previewPlaying = false;
        previewPlaybackStarted = false;
        if (wasPlaying && document != null && !document.isDisposed()) {
            AisysSettingsUi.setTtsPreviewStatus(document,
                    Component.translatable("minesystem.audio.status.cancelled").getString());
        }
    }

    private void stopMicLevelTest(Document document) {
        micTestGeneration++;
        micLevelTesting = false;
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (voice != null) voice.stopMicLevelTest();
        if (document != null && !document.isDisposed()) {
            AisysSettingsUi.setMicLevel(document, 0,
                    parseThreshold(AisysSettingsUi.read(document, AisysSettingsUi.ENERGY_THRESHOLD_ID)), false);
        }
    }

    private static int parseThreshold(String raw) {
        try { return Math.max(0, Integer.parseInt(raw.trim())); }
        catch (RuntimeException ignored) { return 500; }
    }

    private static String audioKeyValue(Document document, String fieldId) {
        String value = AisysSettingsUi.read(document, fieldId);
        if (AisysSettingsUi.keyWasEdited(value)) return value;
        VoiceSettings settings = AisysMod.getVoiceSettings();
        if (settings == null) return "";
        return AisysSettingsUi.ASR_API_KEY_ID.equals(fieldId) ? settings.asr.apiKey : settings.tts.apiKey;
    }
    /** A scratch Tts holding the form's current values, without touching stored settings. */
    private static VoiceSettings.Tts ttsFromForm(Document document) {
        VoiceSettings.Tts cfg = new VoiceSettings.Tts();
        cfg.baseUrl = AisysSettingsUi.read(document, AisysSettingsUi.TTS_BASE_URL_ID);
        cfg.apiKey = audioKeyValue(document, AisysSettingsUi.TTS_API_KEY_ID);
        cfg.model = AisysSettingsUi.read(document, AisysSettingsUi.TTS_MODEL_ID);
        cfg.voice = AisysSettingsUi.read(document, AisysSettingsUi.TTS_VOICE_ID);
        cfg.control = AisysSettingsUi.read(document, AisysSettingsUi.TTS_CONTROL_ID);
        cfg.format = AisysSettingsUi.read(document, AisysSettingsUi.TTS_FORMAT_ID);
        try {
            cfg.volume = Math.max(0.0, Math.min(1.0,
                    Double.parseDouble(AisysSettingsUi.read(document, AisysSettingsUi.TTS_VOLUME_ID).trim())));
        } catch (NumberFormatException bad) {
            cfg.volume = 1.0;
        }
        cfg.refAudioPath = AisysSettingsUi.read(document, AisysSettingsUi.TTS_REF_PATH_ID);
        cfg.refText = AisysSettingsUi.read(document, AisysSettingsUi.TTS_REF_TEXT_ID);
        cfg.cloneName = AisysSettingsUi.read(document, AisysSettingsUi.TTS_CLONE_NAME_ID);
        return cfg;
    }

    private static boolean sameTtsConfig(VoiceSettings.Tts left, VoiceSettings.Tts right) {
        return java.util.Objects.equals(left.baseUrl, right.baseUrl)
                && java.util.Objects.equals(left.apiKey, right.apiKey)
                && java.util.Objects.equals(left.model, right.model)
                && java.util.Objects.equals(left.voice, right.voice)
                && java.util.Objects.equals(left.control, right.control)
                && java.util.Objects.equals(left.format, right.format)
                && Double.compare(left.volume, right.volume) == 0
                && java.util.Objects.equals(left.refAudioPath, right.refAudioPath)
                && java.util.Objects.equals(left.refText, right.refText)
                && java.util.Objects.equals(left.cloneName, right.cloneName);
    }

    /** Applies any pending form edits, then fetches this source's catalog. */
    /** Tests the saved endpoint without activating it or changing its model selection. */
    private void testConnection(Document document) {
        LlmSources sources = AisysMod.getSources();
        if (sources == null || editing == null) return;
        AisysSettingsUi.applyForm(document, editing);
        if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
        if (!fetching.compareAndSet(false, true)) {
            AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.busy");
            return;
        }
        LlmSource target = editing;
        var spec = target.toSpec();
        long request = ++testConnectionGeneration;
        long generation = document.getRefreshGeneration();
        Minecraft minecraft = Minecraft.getInstance();
        AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.testingConnection");
        AisysSettingsUi.setError(document, "");
        FETCHER.submit(() -> {
            ModelCatalog.FetchResult result;
            try {
                result = ModelCatalog.fetch(spec);
            } catch (Throwable ignored) {
                result = null;
            }
            ModelCatalog.FetchResult outcome = result;
            minecraft.execute(() -> {
                fetching.set(false);
                if (request != testConnectionGeneration || document.isDisposed()
                        || !document.isCurrentGeneration(generation) || Minecraft.getInstance().screen != this
                        || currentTab != AisysSettingsUi.Tab.CHAT || editing != target
                        || sources.find(target.id) != target || !spec.equals(target.toSpec())) return;
                if (outcome != null && outcome.isOk()) {
                    AisysSettingsUi.setConnectionResult(document, true, "");
                } else {
                    String resolved = AisysSettingsUi.previewModelsEndpoint(target.protocol, spec.baseUrl());
                    String detail = outcome == null ? "connection test failed" : ModelCatalog.describeError(outcome);
                    if (!resolved.isEmpty() && !detail.contains(resolved)) {
                        detail = detail + " (" + resolved + ")";
                    }
                    AisysSettingsUi.setConnectionResult(document, false, detail);
                }
            });
        });
    }

    /** Applies pending edits before fetching this source's catalog. */
    private void fetchModels(Document document, LlmSources sources) {
        if (editing == null || currentTab != AisysSettingsUi.Tab.CHAT) return;
        AisysSettingsUi.applyForm(document, editing);
        if (!commit(document, AisysSettingsUi.Tab.CHAT)) return;
        if (!fetching.compareAndSet(false, true)) {
            AisysSettingsUi.setError(document, "already fetching");
            return;
        }
        LlmSource target = editing;
        var requestedSpec = target.toSpec();
        AisysSettingsUi.setError(document, "");
        AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.fetching");
        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        FETCHER.submit(() -> {
            ModelCatalog.FetchResult result;
            try {
                result = ModelCatalog.fetch(requestedSpec);
            } catch (Throwable ignored) {
                result = null;
            }
            ModelCatalog.FetchResult outcome = result;
            minecraft.execute(() -> {
                fetching.set(false);
                if (document.isDisposed() || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this) return;
                if (editing != target || sources.find(target.id) != target
                        || currentTab != AisysSettingsUi.Tab.CHAT) return;
                AisysSettingsUi.applyForm(document, target);
                AisysSettingsUi.applyModelEditors(document, target);
                if (!requestedSpec.equals(target.toSpec())) {
                    boolean saved = sources.update(target);
                    if (!saved) {
                        AisysSettingsUi.setPersistedStatus(document, false);
                        return;
                    }
                    AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.staleFetch");
                    return;
                }
                if (outcome == null || !outcome.isOk()) {
                    String resolved = AisysSettingsUi.previewModelsEndpoint(target.protocol, requestedSpec.baseUrl());
                    String detail = outcome == null ? "fetch failed" : ModelCatalog.describeError(outcome);
                    if (!resolved.isEmpty() && !detail.contains(resolved)) {
                        detail = detail + " (" + resolved + ")";
                    }
                    AisysSettingsUi.setError(document, detail);
                    AisysSettingsUi.setStatusKey(document, "minesystem.sources.status.failed");
                    return;
                }
                List<ModelInfo> fetched = outcome.models();
                target.cachedModels = fetched;
                target.cacheTime = System.currentTimeMillis();
                int added = target.mergeFetched(fetched);
                if (target.currentModel == null || target.currentModel.isBlank()) {
                    target.currentModel = target.models().isEmpty() ? "" : target.models().get(0).id;
                }
                boolean saved = sources.update(target);
                if (!saved) {
                    AisysSettingsUi.setPersistedStatus(document, false);
                    return;
                }
                long withMeta = fetched.stream().filter(model -> !model.idOnly()).count();
                AisysSettingsUi.setError(document, "");
                AisysSettingsUi.setStatus(document, "minesystem.sources.status.fetched",
                        fetched.size(), withMeta, added);
                AisysSettingsUi.renderModels(document, target,
                        AisysSettingsUi.toolsOnly(document), expandedModelId);
                AisysSettingsUi.refreshModelContext(document, target);
                AisysSettingsUi.updateModelMeta(document, target);
                refresh(document, sources);
            });
        });
    }
    private void verifyActivation(Document document, LlmSources sources) {
        if (editing == null) {
            AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.noSource");
            return;
        }
        if (!commit(document, AisysSettingsUi.Tab.CHAT)) {
            AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.saveFailed");
            return;
        }
        if (!fetching.compareAndSet(false, true)) {
            AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.busy");
            return;
        }
        LlmSource target = editing;
        var checkedSpec = target.toSpec();
        var binding = AisysMod.companion();
        String worldKey = binding == null ? null : binding.boundWorldKey();
        AisysSettingsUi.setActivationBusy(document, true);
        AisysSettingsUi.setError(document, "");
        AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.checking");
        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        FETCHER.submit(() -> {
            ModelCatalog.FetchResult result;
            try {
                result = ModelCatalog.fetch(checkedSpec);
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] activation verification failed: {}", t.toString());
                result = null;
            }
            ModelCatalog.FetchResult outcome = result;
            minecraft.execute(() -> {
                fetching.set(false);
                if (document.isDisposed() || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this) return;
                AisysSettingsUi.setActivationBusy(document, false);
                if (editing == target && currentTab == AisysSettingsUi.Tab.CHAT) AisysSettingsUi.applyForm(document, target);
                if (editing != target || sources.find(target.id) != target || !checkedSpec.equals(target.toSpec())
                        || binding != AisysMod.companion()
                        || (binding != null && !java.util.Objects.equals(worldKey, binding.boundWorldKey()))) {
                    AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.changed");
                    return;
                }
                if (outcome == null || !outcome.isOk()) {
                    if (currentTab != AisysSettingsUi.Tab.CHAT) showPage(document, AisysSettingsUi.Tab.CHAT);
                    AisysSettingsUi.setError(document, outcome == null
                            ? "verification failed, see log" : ModelCatalog.describeError(outcome));
                    AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.failed");
                    return;
                }
                target.cachedModels = outcome.models();
                target.cacheTime = System.currentTimeMillis();
                target.mergeFetched(outcome.models());
                if (target.currentModel == null || target.currentModel.isBlank()) {
                    target.currentModel = target.models().isEmpty() ? "" : target.models().get(0).id;
                }
                target.enabled = true;
                boolean saved = sources.update(target);
                if (!saved) {
                    AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.saveFailed");
                    return;
                }
                sources.setActive(target.id);
                if (!sources.lastSaveSucceeded()) {
                    AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.saveFailed");
                    return;
                }
                AisysSettingsUi.setActivationStatus(document, "minesystem.activation.status.verified");
                AisysPersonaScreen.openAfterApiVerification();
            });
        });
    }

    private void refresh(Document document, LlmSources sources) {
        LlmSource active = sources.active();
        String activeId = active == null ? "" : active.id;
        AisysSettingsUi.renderSourceList(document, sources.all(), activeId, editing == null ? "" : editing.id);
        if (editing != null) AisysSettingsUi.updateSourceActions(document, editing, activeId);
    }
    /** Reads data-id off the clicked source row (or its child). */
    private static String clickedSourceId(com.sighs.apricityui.event.Event event) {
        if (event == null) return null;
        Object target = event.target;
        if (!(target instanceof Element element)) return null;
        Element current = element;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            if (current.hasAttribute("data-id")) {
                String id = current.getAttribute("data-id");
                return id == null || id.isBlank() ? null : id;
            }
            current = current.parentElement;
        }
        return null;
    }
}
