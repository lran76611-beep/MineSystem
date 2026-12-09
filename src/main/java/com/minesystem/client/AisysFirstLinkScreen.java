package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.avatar.AisysPortrait;
import com.minesystem.client.ui.AisysSettingsUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.AutoPlanningUi;
import com.minesystem.client.ui.FirstLinkPersonaText;
import com.minesystem.llm.ChatProtocol;
import com.minesystem.llm.LlmClient;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.LlmSources;
import com.minesystem.llm.ModelCatalog;
import com.minesystem.llm.ModelInfo;
import com.minesystem.llm.SourcePresets;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionSlot;
import com.minesystem.state.CompanionSlots;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The system terminal's first-link page (docs/HANDOFF_FIRST_LINK.md, docs/DESIGN_FIRST_ACTIVATION.html).
 *
 * <p>Using the terminal before the link boots this page: a terminal boot sequence (the full one the first
 * time in a session, a short one after), then four steps - choose a persona, connect a model, name the
 * save, confirm. Confirming creates the save, enters it, tells the server (which removes the terminal),
 * plays the link animation and closes; the first meeting follows as it always has.
 *
 * <p>The page owns no state of its own: {@link Draft} keeps what was chosen for the rest of the session, so
 * Esc, the key tutorial and a second right-click all come back to the same step. The API key is written to
 * the sources only once the model-list check has accepted it, exactly as the key guide does.
 */
@OnlyIn(Dist.CLIENT)
public class AisysFirstLinkScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/firstlink.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String K = "minesystem.firstlink.";
    private static final String MASK_DOTS = "••••••••••••";
    static final int STEPS = 4;
    /** The page's rem (opus-firstlink.css {@code :root}); card and portrait sizes are derived from it. */
    static final double REM = 12.0;
    /** Boot timing, in milliseconds: one line every LINE_MS, then the flash and the logo. */
    static final long FULL_LINE_MS = 430L, QUICK_LINE_MS = 260L, FIRST_LINE_AT = 200L;
    static final long FULL_LOGO_HOLD_MS = 1300L, QUICK_LOGO_HOLD_MS = 550L;
    static final long LINK_MS = 2300L;

    private static final ExecutorService CHECKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Aisys-FirstLinkCheck");
        thread.setDaemon(true);
        return thread;
    });

    /** The providers the first link offers; the settings page has the rest. */
    enum Provider {
        DEEPSEEK("deepseek", SourcePresets.DEEPSEEK, true),
        DSH("dsh", SourcePresets.DSH, true),
        OPENAI("openai", SourcePresets.OPENAI, false),
        GEMINI("gemini", SourcePresets.GEMINI_NATIVE, false),
        CLAUDE("claude", SourcePresets.CLAUDE, false),
        CUSTOM("custom", SourcePresets.CUSTOM, false);

        final String id;
        final SourcePresets.Preset preset;
        final boolean hasTutorial;

        Provider(String id, SourcePresets.Preset preset, boolean hasTutorial) {
            this.id = id;
            this.preset = preset;
            this.hasTutorial = hasTutorial;
        }

        static Provider of(String presetKey) {
            for (Provider provider : values()) if (provider.preset.key().equalsIgnoreCase(presetKey)) return provider;
            return null;
        }
    }

    /** What the player has chosen so far, kept for the session and dropped when the world changes. */
    static final class Draft {
        String worldKey;
        int step;
        String personaId;
        Provider provider = Provider.DEEPSEEK;
        String customProtocol = ChatProtocol.OPENAI_CHAT;
        String key = "";
        String baseUrl = "";
        /** The model chosen from the fetched list (or typed, for a custom endpoint). */
        String model = "";
        /** The models the last successful fetch returned, and what they were fetched for. */
        List<ModelInfo> models = new ArrayList<>();
        String fetchedFor = "";
        /** Also list models that report no tool calling. */
        boolean showAll;
        String slotName;
        boolean autoPlan = true;
        /** The chosen model passed the test conversation (or an already working source is in use). */
        boolean connected;
        /** {@link #connected} because of a source that already worked, not a check made here. */
        boolean existing;
        /** Saved source id picked in existing-source mode (or saved by a new-source test). */
        String selectedSourceId = "";
        /** True when the player explicitly chose to add/configure a new source instead of picking an existing one. */
        boolean addingNewSource;
        String connectedLabel = "";
        /** The page has booted once this session: later openings play the short boot. */
        boolean booted;
    }

    static final Draft DRAFT = new Draft();
    /** Set by the key tutorial's way back: skip the boot and draw the eye to the key field. */
    private static boolean returningFromGuide;

    private final AtomicBoolean checking = new AtomicBoolean();
    private final List<Persona> personas = new ArrayList<>();
    private final boolean quickBoot;
    private final boolean focusKey;
    private long bootStartedAt = -1L;
    private int bootLinesShown;
    private boolean logoShown;
    private long linkStartedAt = -1L;
    private int linkPhase = -1;
    private String linkedName = "";
    /** Native type="password" vs type="text" reveal flag; always defaults to hidden (stream-safe). */
    private boolean keyRevealed;

    private AisysFirstLinkScreen(boolean quickBoot, boolean focusKey) {
        super(PAGE);
        this.quickBoot = quickBoot;
        this.focusKey = focusKey;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    /** Right-click on the terminal: boots (fully the first time this session) and shows the step left off. */
    public static void open() {
        Minecraft.getInstance().execute(() -> {
            syncDraftWorld();
            Minecraft.getInstance().setScreen(new AisysFirstLinkScreen(DRAFT.booted, false));
        });
    }

    /** The key tutorial handing back: straight to the model step with the key field highlighted. */
    public static void returnFromGuide() {
        Minecraft.getInstance().execute(() -> {
            syncDraftWorld();
            DRAFT.step = 1;
            DRAFT.addingNewSource = true;
            returningFromGuide = true;
            Minecraft.getInstance().setScreen(new AisysFirstLinkScreen(true, true));
        });
    }

    private static void syncDraftWorld() {
        syncDraftWorld(CompanionContext.worldKey());
    }

    static void syncDraftWorld(String world) {
        if (!Objects.equals(world, DRAFT.worldKey)) {
            Draft fresh = new Draft();
            fresh.worldKey = world;
            copy(fresh, DRAFT);
        }
    }

    static void resetDraftAfterLink() {
        copy(new Draft(), DRAFT);
    }

    static void copy(Draft from, Draft to) {
        to.worldKey = from.worldKey;
        to.step = from.step;
        to.personaId = from.personaId;
        to.provider = from.provider;
        to.customProtocol = from.customProtocol;
        to.key = from.key;
        to.baseUrl = from.baseUrl;
        to.model = from.model;
        to.models = new ArrayList<>(from.models);
        to.fetchedFor = from.fetchedFor;
        to.showAll = from.showAll;
        to.slotName = from.slotName;
        to.autoPlan = from.autoPlan;
        to.connected = from.connected;
        to.existing = from.existing;
        to.selectedSourceId = from.selectedSourceId;
        to.addingNewSource = from.addingNewSource;
        to.connectedLabel = from.connectedLabel;
        to.booted = from.booted;
    }

    // ---- lifecycle ------------------------------------------------------------------------------------

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] first-link page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;
        personas.clear();
        personas.addAll(PersonaRegistry.all().values());
        personas.removeIf(persona -> persona == null || persona.id == null);
        if (DRAFT.personaId == null || personas.stream().noneMatch(p -> p.id.equals(DRAFT.personaId))) {
            String caller = TerminalSummons.recentCallerId();
            DRAFT.personaId = caller != null && personas.stream().anyMatch(p -> p.id.equals(caller)) ? caller : null;
        }
        if (DRAFT.slotName == null) DRAFT.slotName = t("save.default");
        adoptExistingSource();
        localize(document);
        bind(document);
        if (returningFromGuide) bootStartedAt = -2L;
        returningFromGuide = false;
        if (bootStartedAt == -1L) {
            startBoot(document);
        } else if (bootStartedAt >= 0) {
            // Re-initialised mid-boot (a resize rebuilds the page): replay the lines already due.
            bootLinesShown = 0;
            logoShown = false;
            display(document, "wiz", "none");
            display(document, "boot", "block");
        } else {
            showWizard(document);
            if (linkStartedAt >= 0) {
                linkPhase = -1;
                display(document, "linking", "flex");
            }
        }
    }

    @Override
    protected void onDocumentResized(Document document) {
        if (bootStartedAt < 0 && linkStartedAt < 0) {
            if (DRAFT.step == 0) renderCards(document);
            else if (DRAFT.step == 2) renderAutoPlanChips(document);
        }
    }

    @Override
    public void tick() {
        super.tick();
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        if (bootStartedAt >= 0) tickBoot(document);
        if (linkStartedAt >= 0) tickLink(document);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            Document document = getLinkedDocument();
            if (bootStartedAt >= 0 && document != null) {
                finishBoot(document);
                return true;
            }
            if (linkStartedAt >= 0) return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (linkStartedAt >= 0) return;
        super.onClose();
    }

    // ---- text -----------------------------------------------------------------------------------------

    private void localize(Document document) {
        text(document, "brand", t("brand"));
        text(document, "footNote", t("footNote"));
        text(document, "back", t("back"));
        for (int i = 0; i < STEPS; i++) {
            text(document, "title" + i, t("step" + i + ".title"));
            text(document, "sub" + i, t("step" + i + ".sub"));
        }
        text(document, "existingLabel", t("model.existingTitle"));
        text(document, "addNewSource", t("model.addNewSource"));
        text(document, "useExistingSource", t("model.useExisting"));
        text(document, "backToExistingHint", t("model.backToExistingHint"));
        text(document, "providerLabel", t("model.provider"));
        text(document, "keyLabel", t("model.key"));
        text(document, "toggleKey", t(keyRevealed ? "model.hideKey" : "model.showKey"));
        text(document, "pasteKey", t("model.paste"));
        text(document, "customProtocolLabel", t("model.protocol"));
        text(document, "baseUrlLabel", t("model.baseUrl"));
        text(document, "test", t("model.test"));
        text(document, "fetchModels", t("model.fetch"));
        text(document, "modelListLabel", t("model.list"));
        text(document, "manualLabel", t("model.manual"));
        text(document, "playGuide", t("model.playGuide"));
        text(document, "slotLabel", t("save.name"));
        text(document, "autoPlanLabel", t("save.autoPlan"));
        text(document, "autoPlanHint", t("save.autoPlanHint"));
        text(document, "warn", t("confirm.warn"));
        text(document, "linkTitle", t("link.title"));
        text(document, "bootSkip", t("boot.skip"));
        placeholder(document, "keyInput", t("model.keyPlaceholder"));
        placeholder(document, "baseUrl", "https://api.example.com/v1");
        placeholder(document, "modelId", t("model.modelPlaceholder"));
        Element close = AuiDom.byId(document, "close");
        if (close != null) close.setAttribute("aria-label", t("close"));
    }

    private void bind(Document document) {
        on(document, "close", this::onClose);
        on(document, "back", () -> {
            if (DRAFT.step > 0) showStep(document, DRAFT.step - 1);
        });
        on(document, "next", () -> next(document));
        on(document, "boot", () -> {
            if (bootStartedAt >= 0) finishBoot(document);
        });
        on(document, "toggleKey", () -> {
            keyRevealed = !keyRevealed;
            syncKeyVisibility(document);
        });
        on(document, "pasteKey", () -> pasteFromClipboard(document));
        on(document, "addNewSource", () -> {
            DRAFT.addingNewSource = true;
            DRAFT.key = "";
            keyRevealed = false;
            disconnect(document);
            renderModelStep(document);
        });
        on(document, "useExistingSource", () -> {
            DRAFT.addingNewSource = false;
            adoptExistingSource();
            renderModelStep(document);
            gate(document);
        });
        Element existingSources = AuiDom.byId(document, "existingSources");
        if (existingSources != null) existingSources.addEventListener("click", event -> {
            String id = clickedDataId(event, "data-source-id");
            if (id == null) return;
            LlmSources sources = AisysMod.getSources();
            LlmSource picked = sources == null ? null : sources.find(id);
            if (!isConfiguredSource(picked)) return;
            selectExistingSource(picked);
            renderModelStep(document);
            gate(document);
        });
        on(document, "test", () -> test(document));
        on(document, "playGuide", () -> {
            if (DRAFT.provider == Provider.DSH) {
                copyDshInstallPrompt(document);
            } else if (DRAFT.provider.hasTutorial) {
                AisysKeyGuideScreen.openForFirstLink();
            }
        });

        Element keyInput = AuiDom.byId(document, "keyInput");
        if (keyInput != null) {
            // Native type="password" masking (AUI 1.2.7): never attach a focus auto-reveal listener,
            // so focusing, clicking, or pasting (Ctrl+V) never flashes plaintext on stream.
            keyInput.addEventListener("input", event -> {
                String value = keyInput.getValue();
                if (value == null || value.contains(MASK_DOTS)) return;
                String before = DRAFT.key;
                DRAFT.key = value;
                disconnect(document);
                // A jump of a whole key at once is a paste (Ctrl+V): clean & fetch the model list straight away.
                if (value.length() - (before == null ? 0 : before.length()) >= 8) {
                    String cleaned = AisysKeyGuideScreen.cleanKey(value);
                    DRAFT.key = cleaned;
                    if (!cleaned.equals(value)) AuiDom.setControlValue(keyInput, cleaned);
                    fetch(document);
                }
            });
        }
        Element baseUrl = AuiDom.byId(document, "baseUrl");
        if (baseUrl != null) baseUrl.addEventListener("input", event -> {
            DRAFT.baseUrl = baseUrl.getValue() == null ? "" : baseUrl.getValue().strip();
            disconnect(document);
            updateUrlPreview(document);
        });
        Element model = AuiDom.byId(document, "modelId");
        if (model != null) model.addEventListener("input", event -> {
            DRAFT.model = model.getValue() == null ? "" : model.getValue().strip();
            disconnect(document);
            renderModels(document);
            updateUrlPreview(document);
        });
        on(document, "fetchModels", () -> fetch(document));
        on(document, "showAll", () -> {
            DRAFT.showAll = !DRAFT.showAll;
            renderModels(document);
        });
        Element models = AuiDom.byId(document, "models");
        if (models != null) models.addEventListener("click", event -> {
            String id = clickedDataId(event, "data-model");
            if (id == null || id.equals(DRAFT.model)) return;
            DRAFT.model = id;
            disconnect(document);
            Element manual = AuiDom.byId(document, "modelId");
            if (manual != null) AuiDom.setControlValue(manual, DRAFT.provider == Provider.CUSTOM ? id : "");
            renderModels(document);
            updateUrlPreview(document);
        });
        Element customProtocols = AuiDom.byId(document, "customProtocols");
        if (customProtocols != null) customProtocols.addEventListener("click", event -> {
            String id = clickedDataId(event, "data-protocol");
            if (id == null || id.equals(DRAFT.customProtocol) || !ChatProtocol.allIds().contains(id)) return;
            DRAFT.customProtocol = id;
            disconnect(document);
            renderCustomProtocols(document);
            updateBaseUrlUi(document);
        });
        Element slotName = AuiDom.byId(document, "slotName");
        if (slotName != null) slotName.addEventListener("input", event -> {
            DRAFT.slotName = slotName.getValue() == null ? "" : slotName.getValue();
            gate(document);
            renderFacts(document);
        });
        Element autoPlanChips = AuiDom.byId(document, "autoPlanChips");
        if (autoPlanChips != null) autoPlanChips.addEventListener("click", event -> {
            String value = clickedDataId(event, "data-autoplan");
            if (value == null) return;
            boolean next = "on".equals(value);
            if (next == DRAFT.autoPlan) return;
            DRAFT.autoPlan = next;
            renderAutoPlanChips(document);
            renderFacts(document);
        });
        Element cards = AuiDom.byId(document, "cards");
        if (cards != null) cards.addEventListener("click", event -> {
            String id = clickedDataId(event, "data-persona");
            if (id == null || personas.stream().noneMatch(p -> p.id.equals(id))) return;
            DRAFT.personaId = id;
            renderCards(document);
            gate(document);
        });
        Element providers = AuiDom.byId(document, "providers");
        if (providers != null) providers.addEventListener("click", event -> {
            String id = clickedDataId(event, "data-provider");
            for (Provider provider : Provider.values()) {
                if (provider.id.equals(id) && provider != DRAFT.provider) {
                    DRAFT.provider = provider;
                    DRAFT.key = "";
                    keyRevealed = false;
                    disconnect(document);
                    renderModelStep(document);
                    if (provider == Provider.DSH && com.minesystem.dsh.DshBridgeDiscovery.readBridgeFile() != null) {
                        fetch(document);
                    }
                }
            }
        });
    }

    // ---- boot -----------------------------------------------------------------------------------------

    private List<String[]> bootScript() {
        if (quickBoot) {
            return List.of(new String[]{t("boot.resume"), ""},
                    new String[]{Component.translatable(K + "boot.continue", DRAFT.step + 1).getString(), "ok"});
        }
        boolean hasModel = DRAFT.connected;
        int count = personas.size();
        return List.of(
                new String[]{t("boot.header"), ""},
                new String[]{t("boot.host"), ""},
                new String[]{Component.translatable(K + "boot.world", worldName()).getString(), ""},
                new String[]{Component.translatable(K + "boot.beacons", count).getString(), "ok"},
                new String[]{hasModel ? t("boot.modelReady") : t("boot.modelMissing"), hasModel ? "ok" : "warn"},
                new String[]{t("boot.protocol"), ""},
                new String[]{t("boot.waiting"), "ok"});
    }

    private void startBoot(Document document) {
        bootStartedAt = System.currentTimeMillis();
        bootLinesShown = 0;
        logoShown = false;
        display(document, "wiz", "none");
        display(document, "boot", "block");
    }

    private void tickBoot(Document document) {
        long elapsed = System.currentTimeMillis() - bootStartedAt;
        List<String[]> script = bootScript();
        long step = quickBoot ? QUICK_LINE_MS : FULL_LINE_MS;
        int due = elapsed < FIRST_LINE_AT ? 0
                : (int) Math.min(script.size(), (elapsed - FIRST_LINE_AT) / step + 1);
        if (due > bootLinesShown) {
            Element lines = AuiDom.byId(document, "bootLines");
            if (lines != null) {
                int from = bootLinesShown;
                Document.runWithContext(document, () -> {
                    for (int i = from; i < due; i++) {
                        String[] row = script.get(i);
                        Element line = AuiDom.create(document, "div", "fl-line");
                        line.setTextContent(row[0]);
                        if ("ok".equals(row[1])) line.setInlineStyleProperty("color", "#E8B65A");
                        else if ("warn".equals(row[1])) line.setInlineStyleProperty("color", "#E79BA4");
                        lines.appendChild(line);
                    }
                });
                AuiDom.childrenChanged(lines);
            }
            bootLinesShown = due;
            Element meter = AuiDom.byId(document, "bootMeter");
            if (meter != null) {
                meter.setInlineStyleProperty("width", Math.round(100.0 * due / script.size()) + "%");
                AuiDom.touch(meter);
            }
        }
        long linesEnd = FIRST_LINE_AT + script.size() * step;
        if (!logoShown && elapsed >= linesEnd + 150) {
            logoShown = true;
            Element logoHost = AuiDom.byId(document, "logoHost");
            Element flashHost = AuiDom.byId(document, "flashHost");
            Document.runWithContext(document, () -> {
                if (flashHost != null) flashHost.setInnerHTML("<div class=\"fl-flash\"></div>");
                if (logoHost != null) logoHost.setInnerHTML("<div class=\"fl-logo\"><div class=\"fl-mark\"><div class=\"fl-gem\"></div></div>"
                        + "<div class=\"fl-logo-title\">" + escape(t("boot.logo")) + "</div>"
                        + "<div class=\"fl-logo-sub\">SYSTEM · LINK</div></div>");
            });
            if (flashHost != null) AuiDom.childrenChanged(flashHost);
            if (logoHost != null) AuiDom.childrenChanged(logoHost);
        }
        if (elapsed >= linesEnd + (quickBoot ? QUICK_LOGO_HOLD_MS : FULL_LOGO_HOLD_MS)) finishBoot(document);
    }

    private void finishBoot(Document document) {
        bootStartedAt = -2L;
        DRAFT.booted = true;
        showWizard(document);
    }

    // ---- the wizard ----------------------------------------------------------------------------------

    private void showWizard(Document document) {
        if (bootStartedAt >= 0) bootStartedAt = -2L;
        display(document, "boot", "none");
        display(document, "wiz", "flex");
        showStep(document, Math.max(0, Math.min(STEPS - 1, DRAFT.step)));
        if (focusKey && DRAFT.step == 1) highlightKeyField(document);
    }

    private void showStep(Document document, int step) {
        DRAFT.step = step;
        for (int i = 0; i < STEPS; i++) display(document, "pane" + i, i == step ? "flex" : "none");
        renderSteps(document);
        enabledVisible(document, "back", step > 0);
        text(document, "next", step == STEPS - 1 ? t("activate") : t("next"));
        switch (step) {
            case 0 -> renderCards(document);
            case 1 -> renderModelStep(document);
            case 2 -> {
                Element name = AuiDom.byId(document, "slotName");
                if (name != null) AuiDom.setControlValue(name, DRAFT.slotName == null ? "" : DRAFT.slotName);
                renderAutoPlanChips(document);
                renderFacts(document);
            }
            default -> renderConfirm(document);
        }
        gate(document);
    }

    private void next(Document document) {
        if (linkStartedAt >= 0 || !stepDone(DRAFT.step)) return;
        if (DRAFT.step < STEPS - 1) showStep(document, DRAFT.step + 1);
        else activate(document);
    }

    static boolean stepDone(Draft draft, int step, boolean personaKnown) {
        return switch (step) {
            case 0 -> personaKnown;
            case 1 -> draft.connected;
            case 2 -> draft.slotName != null && !draft.slotName.isBlank();
            default -> personaKnown && draft.connected && draft.slotName != null && !draft.slotName.isBlank();
        };
    }

    private boolean stepDone(int step) {
        boolean personaKnown = DRAFT.personaId != null && personas.stream().anyMatch(p -> p.id.equals(DRAFT.personaId));
        return stepDone(DRAFT, step, personaKnown);
    }

    private void gate(Document document) {
        enabled(document, "next", stepDone(DRAFT.step) && linkStartedAt < 0);
    }

    private void renderSteps(Document document) {
        Element steps = AuiDom.byId(document, "steps");
        if (steps == null) return;
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < STEPS; i++) {
            String style = i == DRAFT.step ? "color:#ECEEF6;border-color:rgba(232, 182, 90, 0.55);background:rgba(232, 182, 90, 0.10)"
                    : i < DRAFT.step ? "color:#9DC4A8" : "";
            html.append("<span class=\"fl-step\"").append(style.isEmpty() ? "" : " style=\"" + style + "\"").append(">")
                    .append(i + 1).append(' ').append(escape(t("step" + i + ".chip"))).append("</span>");
        }
        Document.runWithContext(document, () -> steps.setInnerHTML(html.toString()));
        AuiDom.childrenChanged(steps);
    }

    // ---- step 1: persona -----------------------------------------------------------------------------

    private void renderCards(Document document) {
        Element cards = AuiDom.byId(document, "cards");
        if (cards == null) return;
        double width = viewportWidth(document);
        double height = viewportHeight(document);
        int[] metrics = personaCardMetrics(width, height, personas.size());
        int cardWidth = metrics[0], artWidth = metrics[1], artHeight = metrics[2];
        String caller = TerminalSummons.recentCallerId();
        Document.runWithContext(document, () -> {
            cards.setTextContent("");
            for (Persona persona : personas) {
                boolean selected = persona.id.equals(DRAFT.personaId);
                Element card = AuiDom.create(document, "div", "fl-card");
                card.setAttribute("data-persona", persona.id);
                card.setInlineStyleProperty("width", cardWidth + "px");
                if (selected) {
                    card.setInlineStyleProperty("border-color", "#E8B65A");
                    card.setInlineStyleProperty("background", "rgba(48, 44, 40, 0.9)");
                }
                Element art = AuiDom.create(document, "div", "fl-card-art");
                art.setInlineStyleProperty("width", artWidth + "px");
                art.setInlineStyleProperty("height", artHeight + "px");
                appendPortrait(document, art, persona, artWidth, artHeight);
                card.appendChild(art);

                Element info = AuiDom.create(document, "div", "fl-card-info");
                Element name = AuiDom.create(document, "div", "fl-card-name");
                name.setTextContent(FirstLinkPersonaText.name(persona));
                info.appendChild(name);
                Element role = AuiDom.create(document, "div", "fl-card-role");
                role.setTextContent(FirstLinkPersonaText.role(persona));
                info.appendChild(role);
                List<String> tags = FirstLinkPersonaText.tags(persona, 3);
                if (!tags.isEmpty()) {
                    Element row = AuiDom.create(document, "div", "fl-tags");
                    for (String tag : tags) {
                        Element chip = AuiDom.create(document, "span", "fl-tag");
                        chip.setTextContent(tag);
                        row.appendChild(chip);
                    }
                    info.appendChild(row);
                }
                Element text = AuiDom.create(document, "div", "fl-card-text");
                text.setTextContent(clip(FirstLinkPersonaText.description(persona), 70));
                info.appendChild(text);
                String line = callLine(persona);
                if (!line.isEmpty()) {
                    Element call = AuiDom.create(document, "div", "fl-call");
                    call.setTextContent("「" + line + "」");
                    info.appendChild(call);
                }
                card.appendChild(info);
                if (persona.id.equals(caller)) {
                    Element heard = AuiDom.create(document, "span", "fl-heard");
                    heard.setTextContent(t("persona.heard"));
                    card.appendChild(heard);
                }
                cards.appendChild(card);
            }
            if (personas.isEmpty()) {
                Element empty = AuiDom.create(document, "div", "fl-card-text");
                empty.setTextContent(Component.translatable("minesystem.personas.error.none").getString());
                cards.appendChild(empty);
            }
        });
        AuiDom.childrenChanged(cards);
    }

    /** Computes balanced {cardWidth, artWidth, artHeight} matching actual .fl-app/.fl-body 1.8rem horizontal padding. */
    static int[] personaCardMetrics(double viewportWidth, double viewportHeight, int personaCount) {
        double vw = Double.isFinite(viewportWidth) && viewportWidth > 0 ? viewportWidth : 960.0;
        double vh = Double.isFinite(viewportHeight) && viewportHeight > 0 ? viewportHeight : 540.0;
        int count = Math.max(1, personaCount);
        int columns = Math.max(1, Math.min(count, vw < 58 * REM ? 1 : vw < 72 * REM ? 2 : 3));
        double available = Math.min(vw - 2 * 1.8 * REM, 96 * REM) - 2 * 1.8 * REM - 4;
        int cardWidth = (int) Math.max(16 * REM, Math.floor((available - (columns - 1) * 1.2 * REM) / columns));
        double maxArtHeight = Math.max(9.5 * REM, Math.min(20 * REM, vh * 0.44));
        int artWidth = (int) Math.max(7.5 * REM, Math.min(13 * REM, Math.min(cardWidth / 3.0, maxArtHeight / 1.45)));
        int artHeight = (int) Math.round(artWidth * 1.45);
        return new int[]{cardWidth, artWidth, artHeight};
    }

    private static void appendPortrait(Document document, Element host, Persona persona, int width, int height) {
        String source = AisysPortrait.textureSrcFor(persona);
        double aspect = AisysPortrait.chooserAspect(persona);
        if (source == null || !Double.isFinite(aspect) || aspect <= 0) return;
        double w = Math.max(width, height * aspect);
        double h = Math.max(height, width / aspect);
        Element texture = AuiDom.create(document, "texture", null);
        texture.setAttribute("src", source);
        texture.setInlineStyleProperty("width", w + "px");
        texture.setInlineStyleProperty("height", h + "px");
        texture.setInlineStyleProperty("flex", "0 0 auto");
        host.appendChild(texture);
    }

    /** The line this persona called with, when it was the last caller; else its first call line. */
    private static String callLine(Persona persona) {
        List<String> lines = TerminalSummons.usableLines(persona.summons);
        return lines.isEmpty() ? "" : lines.get(0);
    }

    // ---- step 2: model -------------------------------------------------------------------------------

    /** Whether a saved source is already configured and ready to select directly in first-link. */
    static boolean isConfiguredSource(LlmSource source) {
        if (source == null || !source.enabled || source.currentModel == null || source.currentModel.isBlank()) {
            return false;
        }
        return source.hasKey()
                || ("custom".equalsIgnoreCase(source.preset) && source.baseUrl != null && !source.baseUrl.isBlank())
                || "ollama".equalsIgnoreCase(source.preset)
                || com.minesystem.dsh.DshBridgeDiscovery.PRESET_KEY.equalsIgnoreCase(source.preset);
    }

    /** Configured, enabled sources from {@code all} that can be picked directly without re-entering a key. */
    static List<LlmSource> configuredSources(List<LlmSource> all) {
        List<LlmSource> ready = new ArrayList<>();
        if (all == null) return ready;
        for (LlmSource source : all) {
            if (isConfiguredSource(source)) ready.add(source);
        }
        return ready;
    }

    static String sourceLabel(LlmSource source) {
        if (source == null) return "";
        String name = source.name == null || source.name.isBlank() ? source.preset : source.name.strip();
        String model = source.currentModel == null ? "" : source.currentModel.strip();
        return model.isEmpty() ? name : name + " · " + model;
    }

    private static void selectExistingSource(LlmSource active) {
        if (!isConfiguredSource(active)) return;
        Provider provider = Provider.of(active.preset);
        if (provider != null) DRAFT.provider = provider;
        DRAFT.baseUrl = active.baseUrl == null ? "" : active.baseUrl.strip();
        if (active.protocol != null && !active.protocol.isBlank()) DRAFT.customProtocol = active.protocol;
        DRAFT.model = active.currentModel == null ? "" : active.currentModel.strip();
        DRAFT.selectedSourceId = active.id == null ? "" : active.id;
        DRAFT.connected = true;
        DRAFT.existing = true;
        DRAFT.connectedLabel = sourceLabel(active);
    }

    /** A player whose saved sources already work skips re-entry: pick a configured source directly. */
    private static void adoptExistingSource() {
        if (DRAFT.connected || DRAFT.addingNewSource) return;
        LlmSources sources = AisysMod.getSources();
        if (sources == null) return;
        LlmSource preferred = DRAFT.selectedSourceId != null && !DRAFT.selectedSourceId.isBlank()
                ? sources.find(DRAFT.selectedSourceId) : null;
        if (isConfiguredSource(preferred)) {
            selectExistingSource(preferred);
            return;
        }
        LlmSource active = sources.active();
        if (isConfiguredSource(active)) {
            selectExistingSource(active);
            return;
        }
        List<LlmSource> ready = configuredSources(sources.all());
        if (!ready.isEmpty()) selectExistingSource(ready.get(0));
    }

    /** Anything that changes what would be tested undoes the test; new credentials also drop the list. */
    private void disconnect(Document document) {
        DRAFT.connected = false;
        DRAFT.existing = false;
        DRAFT.connectedLabel = "";
        if (!DRAFT.fetchedFor.isEmpty() && !DRAFT.fetchedFor.equals(fetchSignature())) {
            DRAFT.models = new ArrayList<>();
            DRAFT.fetchedFor = "";
            if (DRAFT.provider != Provider.CUSTOM) DRAFT.model = "";
            renderModels(document);
            fetchStatus(document, "", t("status.fetchFirst"));
        }
        status(document, "", t("status.untested"));
        gate(document);
    }

    /** What a fetched list belongs to: the provider, the key and (for a custom endpoint) the protocol and address. */
    private static String fetchSignature() {
        return DRAFT.provider.id + "|" + AisysKeyGuideScreen.cleanKey(DRAFT.key) + "|"
                + (DRAFT.provider == Provider.CUSTOM ? DRAFT.customProtocol + "|" + DRAFT.baseUrl.strip() : "");
    }

    private void renderModelStep(Document document) {
        LlmSources sources = AisysMod.getSources();
        List<LlmSource> ready = sources == null ? List.of() : configuredSources(sources.all());
        boolean hasConfigured = !ready.isEmpty();
        boolean showExistingPicker = hasConfigured && !DRAFT.addingNewSource;
        if (showExistingPicker && (!DRAFT.connected || !DRAFT.existing)) {
            adoptExistingSource();
        }
        text(document, "sub1", t(showExistingPicker ? "step1.subExisting" : "step1.sub"));
        display(document, "existingPane", showExistingPicker ? "flex" : "none");
        display(document, "newSourcePane", showExistingPicker ? "none" : "flex");
        display(document, "backToExistingBar", !showExistingPicker && hasConfigured ? "flex" : "none");
        if (showExistingPicker) {
            LlmSource active = sources.active();
            renderExistingSources(document, ready, active == null ? "" : active.id);
            gate(document);
            return;
        }
        Element providers = AuiDom.byId(document, "providers");
        if (providers != null) {
            StringBuilder html = new StringBuilder();
            for (Provider provider : Provider.values()) {
                boolean on = provider == DRAFT.provider;
                html.append("<span class=\"fl-chip\" data-provider=\"").append(provider.id).append('"')
                        .append(on ? " style=\"border-color:#E8B65A;color:#ECEEF6;background:rgba(232, 182, 90, 0.10)\"" : "")
                        .append('>').append(escape(t("provider." + provider.id))).append("</span>");
            }
            Document.runWithContext(document, () -> providers.setInnerHTML(html.toString()));
            AuiDom.childrenChanged(providers);
        }
        boolean custom = DRAFT.provider == Provider.CUSTOM;
        boolean dsh = DRAFT.provider == Provider.DSH;
        display(document, "keyLabel", dsh ? "none" : "block");
        display(document, "keyRow", dsh ? "none" : "flex");
        text(document, "fetchModels", t(dsh ? "model.detectDsh" : "model.fetch"));
        display(document, "custom", custom ? "block" : "none");
        if (custom) {
            renderCustomProtocols(document);
            updateBaseUrlUi(document);
        }
        Element keyInput = AuiDom.byId(document, "keyInput");
        if (keyInput != null) {
            syncKeyVisibility(document);
            String desired = DRAFT.key == null ? "" : DRAFT.key;
            if (!desired.equals(keyInput.getValue())) AuiDom.setControlValue(keyInput, desired);
            keyInput.setAttribute("placeholder", DRAFT.existing && DRAFT.key.isEmpty()
                    ? t("model.keyKept") : t("model.keyPlaceholder"));
        }
        Element baseUrl = AuiDom.byId(document, "baseUrl");
        if (baseUrl != null) AuiDom.setControlValue(baseUrl, DRAFT.baseUrl);
        display(document, "manualRow", custom ? "block" : "none");
        Element model = AuiDom.byId(document, "modelId");
        if (model != null) AuiDom.setControlValue(model, custom ? DRAFT.model : "");
        renderModels(document);
        text(document, "guideTitle", t("guide." + DRAFT.provider.id + ".title"));
        Element steps = AuiDom.byId(document, "guideSteps");
        if (steps != null) {
            Document.runWithContext(document, () -> {
                steps.setTextContent("");
                for (int i = 1; i <= 4; i++) {
                    String key = K + "guide." + DRAFT.provider.id + "." + i;
                    String line = Component.translatable(key).getString();
                    if (line.equals(key) || line.isBlank()) break;
                    Element row = AuiDom.create(document, "div", "fl-guide-line");
                    row.setTextContent(i + ". " + line);
                    steps.appendChild(row);
                }
            });
            AuiDom.childrenChanged(steps);
        }
        text(document, "playGuide", t(dsh ? "model.copyDshPrompt" : "model.playGuide"));
        display(document, "playGuide", DRAFT.provider.hasTutorial ? "flex" : "none");
        if (!checking.get()) {
            if (!DRAFT.models.isEmpty()) fetchStatus(document, "ok",
                    Component.translatable(K + "status.fetched", DRAFT.models.size()).getString());
            else fetchStatus(document, "", t("status.fetchFirst"));
        }
        if (DRAFT.connected) {
            status(document, "ok", DRAFT.existing
                    ? Component.translatable(K + "status.existing", DRAFT.connectedLabel).getString()
                    : Component.translatable(K + "status.ok", DRAFT.connectedLabel).getString());
        } else if (!checking.get()) {
            status(document, "", t("status.untested"));
        }
    }

    private void renderExistingSources(Document document, List<LlmSource> ready, String activeId) {
        Element host = AuiDom.byId(document, "existingSources");
        if (host == null) return;
        Document.runWithContext(document, () -> {
            host.setTextContent("");
            for (LlmSource source : ready) {
                boolean selected = source.id != null && source.id.equals(DRAFT.selectedSourceId);
                boolean isDefault = source.id != null && source.id.equals(activeId);
                Element card = AuiDom.create(document, "div", "fl-source-card");
                card.setAttribute("data-source-id", source.id == null ? "" : source.id);
                if (selected) {
                    card.setInlineStyleProperty("border-color", "#E8B65A");
                    card.setInlineStyleProperty("background", "rgba(48, 44, 40, 0.90)");
                }
                Element head = AuiDom.create(document, "div", "fl-source-head");
                Element name = AuiDom.create(document, "span", "fl-source-name");
                name.setTextContent(source.name == null || source.name.isBlank() ? source.preset : source.name.strip());
                head.appendChild(name);
                Element spacer = AuiDom.create(document, "span", "fl-spacer");
                head.appendChild(spacer);
                if (isDefault) {
                    Element defTag = AuiDom.create(document, "span", "fl-source-tag");
                    defTag.setTextContent(t("model.badgeActive"));
                    head.appendChild(defTag);
                }
                Element badge = AuiDom.create(document, "span", "fl-source-badge");
                badge.setTextContent(selected ? t("model.badgeSelected") : t("model.badgeReady"));
                if (selected) {
                    badge.setInlineStyleProperty("color", "#2F2B33");
                    badge.setInlineStyleProperty("background", "#E8B65A");
                    badge.setInlineStyleProperty("border-color", "#E8B65A");
                }
                head.appendChild(badge);
                card.appendChild(head);

                Element meta = AuiDom.create(document, "div", "fl-source-meta");
                Element model = AuiDom.create(document, "span", "fl-source-model");
                model.setTextContent(source.currentModel == null ? "" : source.currentModel.strip());
                meta.appendChild(model);
                Provider known = Provider.of(source.preset);
                String providerTag = known != null ? t("provider." + known.id) : source.preset;
                if (providerTag != null && !providerTag.isBlank()) {
                    Element pTag = AuiDom.create(document, "span", "fl-source-tag");
                    pTag.setTextContent(providerTag);
                    meta.appendChild(pTag);
                }
                if (source.protocol != null && !source.protocol.isBlank() && ChatProtocol.allIds().contains(source.protocol)) {
                    Element protoTag = AuiDom.create(document, "span", "fl-source-tag");
                    protoTag.setTextContent(t("protocol." + source.protocol));
                    meta.appendChild(protoTag);
                }
                card.appendChild(meta);
                host.appendChild(card);
            }
        });
        AuiDom.childrenChanged(host);
        if (DRAFT.connected && !DRAFT.connectedLabel.isBlank()) {
            statusLine(document, "existingStatus", "existingDot", "ok",
                    Component.translatable(K + "status.existingPicked", DRAFT.connectedLabel).getString());
        } else {
            statusLine(document, "existingStatus", "existingDot", "", t("status.untested"));
        }
    }

    private void renderCustomProtocols(Document document) {
        Element protocols = AuiDom.byId(document, "customProtocols");
        if (protocols == null) return;
        StringBuilder html = new StringBuilder();
        for (String protocol : ChatProtocol.allIds()) {
            boolean on = protocol.equals(DRAFT.customProtocol);
            html.append("<span class=\"fl-chip\" data-protocol=\"").append(protocol).append('"')
                    .append(on ? " style=\"border-color:#E8B65A;color:#ECEEF6;background:rgba(232, 182, 90, 0.10)\"" : "")
                    .append('>').append(escape(t("protocol." + protocol))).append("</span>");
        }
        Document.runWithContext(document, () -> protocols.setInnerHTML(html.toString()));
        AuiDom.childrenChanged(protocols);
    }

    private void updateBaseUrlUi(Document document) {
        String hint = ChatProtocol.GEMINI.equals(DRAFT.customProtocol)
                ? "https://generativelanguage.googleapis.com"
                : "https://api.example.com/v1";
        placeholder(document, "baseUrl", hint);
        updateUrlPreview(document);
    }

    private void updateUrlPreview(Document document) {
        if (DRAFT.provider != Provider.CUSTOM) return;
        String resolved = AisysSettingsUi.previewEndpoint(DRAFT.customProtocol, DRAFT.baseUrl, DRAFT.model);
        if (resolved.isEmpty()) {
            text(document, "urlPreview", t("model.urlLiteralTip"));
        } else {
            text(document, "urlPreview", Component.translatable(K + "model.urlPreview", resolved).getString());
        }
    }

    /** The fetched models as rows; models reporting no tool calling are hidden unless asked for. */
    private void renderModels(Document document) {
        Element list = AuiDom.byId(document, "models");
        boolean any = !DRAFT.models.isEmpty();
        display(document, "modelBlock", any ? "flex" : "none");
        if (list == null || !any) return;
        List<ModelInfo> visible = visibleModels(DRAFT.models, DRAFT.showAll);
        int hidden = DRAFT.models.size() - visible.size();
        text(document, "showAll", DRAFT.showAll ? t("model.toolsOnly")
                : Component.translatable(K + "model.showAll", hidden).getString());
        display(document, "showAll", hidden > 0 || DRAFT.showAll ? "block" : "none");
        Document.runWithContext(document, () -> {
            list.setTextContent("");
            for (ModelInfo info : visible) {
                boolean on = info.id.equals(DRAFT.model);
                Element row = AuiDom.create(document, "div", "fl-model");
                row.setAttribute("data-model", info.id);
                if (on) {
                    row.setInlineStyleProperty("border-color", "#E8B65A");
                    row.setInlineStyleProperty("background", "rgba(232, 182, 90, 0.12)");
                }
                Element name = AuiDom.create(document, "span", "fl-model-id");
                name.setTextContent(info.id);
                if (on) name.setInlineStyleProperty("color", "#ECEEF6");
                row.appendChild(name);
                Element tag = AuiDom.create(document, "span", "fl-model-tag");
                tag.setTextContent(Boolean.TRUE.equals(info.supportsTools) ? t("model.tagTools")
                        : Boolean.FALSE.equals(info.supportsTools) ? t("model.tagNoTools") : t("model.tagUnknown"));
                if (Boolean.FALSE.equals(info.supportsTools)) tag.setInlineStyleProperty("color", "#E79BA4");
                row.appendChild(tag);
                list.appendChild(row);
            }
        });
        AuiDom.childrenChanged(list);
    }

    /** Models offered in the list: every one unless it says it cannot call tools, or all of them. */
    static List<ModelInfo> visibleModels(List<ModelInfo> models, boolean showAll) {
        List<ModelInfo> visible = new ArrayList<>();
        if (models == null) return visible;
        for (ModelInfo info : models) {
            if (info == null || info.id == null || info.id.isBlank()) continue;
            if (showAll || !Boolean.FALSE.equals(info.supportsTools)) visible.add(info);
        }
        return visible;
    }

    /**
     * The model selected after a fetch: the previous choice if it is still offered, DeepSeek's documented
     * default for DeepSeek, then the first model known to call tools, then the first offered.
     */
    static String defaultModel(Provider provider, List<ModelInfo> visible, String previous) {
        if (visible == null || visible.isEmpty()) return previous == null ? "" : previous;
        for (ModelInfo info : visible) if (info.id.equals(previous)) return previous;
        if (provider == Provider.DEEPSEEK) {
            for (ModelInfo info : visible) if (AisysKeyGuideScreen.MODEL.equals(info.id)) return info.id;
        }
        for (ModelInfo info : visible) if (Boolean.TRUE.equals(info.supportsTools)) return info.id;
        return visible.get(0).id;
    }

    private void highlightKeyField(Document document) {
        Element row = AuiDom.byId(document, "keyRow");
        if (row != null) {
            row.setInlineStyleProperty("animation", "fl-field 1.4s ease-in-out 3");
            AuiDom.touch(row);
        }
        Element input = AuiDom.byId(document, "keyInput");
        if (input != null) input.focus();
    }

    private void syncKeyVisibility(Document document) {
        Element keyInput = AuiDom.byId(document, "keyInput");
        if (keyInput != null) {
            Document.runWithContext(document, () -> {
                keyInput.setAttribute("type", keyRevealed ? "text" : "password");
                keyInput.invalidateStyle();
                AuiDom.touch(keyInput);
            });
        }
        text(document, "toggleKey", t(keyRevealed ? "model.hideKey" : "model.showKey"));
    }

    private void pasteFromClipboard(Document document) {
        String clip = "";
        try {
            clip = Minecraft.getInstance().keyboardHandler.getClipboard();
        } catch (Throwable ignored) {
        }
        String key = AisysKeyGuideScreen.cleanKey(clip);
        if (key.isEmpty()) {
            fetchStatus(document, "bad", t("status.clipboardEmpty"));
            return;
        }
        DRAFT.key = key;
        keyRevealed = false;
        syncKeyVisibility(document);
        Element input = AuiDom.byId(document, "keyInput");
        if (input != null) AuiDom.setControlValue(input, key);
        disconnect(document);
        fetch(document);
    }

    /** A source shaped like the one the page would save, for the fetch and the test conversation. */
    static LlmSource probe(Provider provider, String protocol, String key, String baseUrl, String model) {
        String effectiveProtocol = (protocol == null || protocol.isBlank()) ? provider.preset.protocol() : protocol;
        LlmSource probe = new LlmSource("probe", provider.preset.displayName(), provider.preset.key(),
                effectiveProtocol, baseUrl);
        probe.apiKey = key;
        probe.currentModel = model;
        return probe;
    }

    private static String protocolFor(Provider provider) {
        return provider == Provider.CUSTOM ? DRAFT.customProtocol : provider.preset.protocol();
    }

    private static String baseUrlFor(Provider provider) {
        return provider == Provider.CUSTOM ? DRAFT.baseUrl.strip() : provider.preset.baseUrl();
    }

    private void copyDshInstallPrompt(Document document) {
        try {
            com.minesystem.dsh.DshPluginBundle.extractTo(
                    net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get());
            Minecraft.getInstance().keyboardHandler.setClipboard(
                    com.minesystem.dsh.DshBridgeDiscovery.installPrompt());
            fetchStatus(document, "ok", t("status.dshCopied"));
        } catch (Throwable ignored) {
            fetchStatus(document, "bad", t("status.dshCopyFailed"));
        }
    }

    /** Step one of connecting: the model list, which also proves the key and the address. */
    private void fetch(Document document) {
        Provider provider = DRAFT.provider;
        boolean dsh = provider == Provider.DSH;
        String key = dsh ? "" : AisysKeyGuideScreen.cleanKey(DRAFT.key);
        String baseUrl = baseUrlFor(provider);
        if (provider == Provider.CUSTOM && baseUrl.isEmpty()) {
            fetchStatus(document, "bad", t("status.baseUrlMissing"));
            return;
        }
        if (provider != Provider.CUSTOM && !dsh && key.isEmpty()) {
            fetchStatus(document, "bad", t("status.empty"));
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            fetchStatus(document, "testing", t("status.busy"));
            return;
        }
        String protocol = protocolFor(provider);
        String signature = fetchSignature();
        var initialSpec = probe(provider, protocol, key, baseUrl, "").toSpec();
        fetchStatus(document, "testing", t(dsh ? "status.detectingDsh" : "status.fetching"));
        enabled(document, "fetchModels", false);
        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        CHECKER.submit(() -> {
            com.minesystem.dsh.DshBridgeDiscovery.BridgeInfo dshBridge = null;
            ModelCatalog.FetchResult fetched = null;
            boolean dshOffline = false;
            try {
                if (dsh) {
                    dshBridge = com.minesystem.dsh.DshBridgeDiscovery.probeRunning();
                    if (dshBridge == null) {
                        dshOffline = true;
                    } else {
                        var liveSpec = probe(provider, protocol, dshBridge.token(), dshBridge.baseUrl(), "").toSpec();
                        fetched = ModelCatalog.fetch(liveSpec);
                    }
                } else {
                    fetched = ModelCatalog.fetch(initialSpec);
                }
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] first-link model fetch failed: {}", t.toString());
                fetched = null;
            }
            ModelCatalog.FetchResult outcome = fetched;
            com.minesystem.dsh.DshBridgeDiscovery.BridgeInfo foundDsh = dshBridge;
            boolean missingDsh = dshOffline;
            minecraft.execute(() -> {
                checking.set(false);
                boolean live = live(document, generation);
                if (live) enabled(document, "fetchModels", true);
                if (!signature.equals(fetchSignature())) {
                    if (live) fetchStatus(document, "", t("status.changed"));
                    return;
                }
                if (missingDsh) {
                    if (live) fetchStatus(document, "bad", t("status.dshNotFound"));
                    return;
                }
                if (outcome == null || !outcome.isOk()) {
                    String effectiveUrl = foundDsh != null ? foundDsh.baseUrl() : baseUrl;
                    String resolved = AisysSettingsUi.previewModelsEndpoint(protocol, effectiveUrl);
                    String detail = outcome == null ? "see log" : ModelCatalog.describeError(outcome);
                    if (!resolved.isEmpty() && !detail.contains(resolved)) detail = detail + " (" + resolved + ")";
                    if (live) fetchStatus(document, "bad", Component.translatable(K + "status.failed", detail).getString());
                    return;
                }
                DRAFT.models = new ArrayList<>(outcome.models());
                DRAFT.fetchedFor = signature;
                String preferred = (foundDsh != null && !foundDsh.defaultModel().isBlank())
                        ? foundDsh.defaultModel() : DRAFT.model;
                DRAFT.model = defaultModel(provider, visibleModels(DRAFT.models, DRAFT.showAll), preferred);
                DRAFT.connected = false;
                DRAFT.existing = false;
                if (!live) return;
                if (provider == Provider.CUSTOM) {
                    Element manual = AuiDom.byId(document, "modelId");
                    if (manual != null) AuiDom.setControlValue(manual, DRAFT.model);
                }
                renderModels(document);
                fetchStatus(document, "ok", Component.translatable(
                        K + (dsh ? "status.dshFetched" : "status.fetched"), DRAFT.models.size()).getString());
                status(document, "", t("status.pickThenTest"));
                gate(document);
            });
        });
    }

    /**
     * Step two: one short conversation with the chosen model that must answer by calling a tool. It proves
     * what the list cannot - that the model answers at all (balance, access) and that it calls tools, which
     * the companion depends on. Only then is the source written and made current.
     */
    private void test(Document document) {
        Provider provider = DRAFT.provider;
        boolean dsh = provider == Provider.DSH;
        String key = dsh ? "" : AisysKeyGuideScreen.cleanKey(DRAFT.key);
        String baseUrl = baseUrlFor(provider);
        String model = DRAFT.model == null ? "" : DRAFT.model.strip();
        boolean listed = !DRAFT.models.isEmpty() && DRAFT.fetchedFor.equals(fetchSignature());
        // A custom endpoint may not offer a model list; its typed model can be tested directly.
        if (!listed && provider != Provider.CUSTOM) {
            status(document, "bad", t("status.fetchFirst"));
            return;
        }
        if (provider == Provider.CUSTOM && baseUrl.isEmpty()) {
            status(document, "bad", t("status.baseUrlMissing"));
            return;
        }
        if (model.isEmpty()) {
            status(document, "bad", t("status.pickModel"));
            return;
        }
        LlmSources sources = AisysMod.getSources();
        if (sources == null) {
            status(document, "bad", t("status.noStore"));
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            status(document, "testing", t("status.busy"));
            return;
        }
        String protocol = protocolFor(provider);
        String signature = fetchSignature();
        LlmSource probe = probe(provider, protocol, key, baseUrl, model);
        probe.maxTokens = TEST_MAX_TOKENS;
        var spec = probe.toSpec();
        List<ModelInfo> fetchedModels = listed ? new ArrayList<>(DRAFT.models) : List.of();
        status(document, "testing", Component.translatable(K + "status.testing", model).getString());
        enabled(document, "test", false);
        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        CHECKER.submit(() -> {
            String failure = null;
            boolean calledTool = false;
            try {
                LlmClient.ChatResult result;
                try (var ignoredScope = com.minesystem.llm.LlmUsageTracker.scope("first_link", 1)) {
                    result = new LlmClient().chatForcing(spec,
                            List.of(LlmClient.userMsg(TEST_PROMPT)), List.of(testTool()), TEST_TOOL, chunk -> { });
                }
                calledTool = result != null && result.toolCalls() != null && !result.toolCalls().isEmpty();
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] first-link test conversation failed: {}", t.toString());
                failure = clip(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), 200);
            }
            String failed = failure;
            boolean toolOk = calledTool;
            minecraft.execute(() -> {
                checking.set(false);
                boolean live = live(document, generation);
                if (live) enabled(document, "test", true);
                if (!signature.equals(fetchSignature()) || !model.equals(DRAFT.model == null ? "" : DRAFT.model.strip())) {
                    if (live) status(document, "", t("status.changed"));
                    return;
                }
                if (failed != null) {
                    String resolved = AisysSettingsUi.previewEndpoint(protocol, baseUrl, model);
                    String msg = !resolved.isEmpty() && !failed.contains(resolved) ? failed + " (" + resolved + ")" : failed;
                    if (live) status(document, "bad", Component.translatable(K + "status.testFailed", msg).getString());
                    return;
                }
                if (!toolOk) {
                    if (live) status(document, "bad", Component.translatable(K + "status.noTool", model).getString());
                    return;
                }
                LlmSource target = adopt(sources, provider.preset, key, baseUrl);
                if (provider == Provider.CUSTOM) target.protocol = protocol;
                if (!fetchedModels.isEmpty()) {
                    target.cachedModels = fetchedModels;
                    target.cacheTime = System.currentTimeMillis();
                    target.mergeFetched(fetchedModels);
                }
                if (target.findModel(model) == null) target.addModel(model);
                target.currentModel = model;
                target.enabled = true;
                if (!sources.update(target)) {
                    if (live) status(document, "bad", t("status.saveFailed"));
                    return;
                }
                sources.setActive(target.id);
                if (!sources.lastSaveSucceeded()) {
                    if (live) status(document, "bad", t("status.saveFailed"));
                    return;
                }
                DRAFT.connected = true;
                DRAFT.existing = false;
                DRAFT.selectedSourceId = target.id == null ? "" : target.id;
                DRAFT.connectedLabel = t("provider." + provider.id) + " · " + model;
                if (live) {
                    status(document, "ok", Component.translatable(K + "status.ok", DRAFT.connectedLabel).getString());
                    gate(document);
                }
            });
        });
    }

    static final String TEST_TOOL = "connection_check";
    static final String TEST_PROMPT = "Connection test. Call the connection_check tool with ok=true. Do not reply with text.";
    static final int TEST_MAX_TOKENS = 512;

    /** The one tool the test conversation offers, in the shared declaration shape the protocols convert. */
    static JsonObject testTool() {
        JsonObject ok = new JsonObject();
        ok.addProperty("type", "boolean");
        JsonObject properties = new JsonObject();
        properties.add("ok", ok);
        JsonObject parameters = new JsonObject();
        parameters.addProperty("type", "object");
        parameters.add("properties", properties);
        com.google.gson.JsonArray required = new com.google.gson.JsonArray();
        required.add("ok");
        parameters.add("required", required);
        JsonObject function = new JsonObject();
        function.addProperty("name", TEST_TOOL);
        function.addProperty("description", "Confirms that the connection works.");
        function.add("parameters", parameters);
        JsonObject wrapper = new JsonObject();
        wrapper.addProperty("type", "function");
        wrapper.add("function", function);
        return wrapper;
    }

    private boolean live(Document document, long generation) {
        return !document.isDisposed() && document.isCurrentGeneration(generation) && Minecraft.getInstance().screen == this;
    }

    /**
     * The source the connection goes into: one of this template that already holds the key (and, for a
     * custom endpoint, the address), else an empty one of the template, else a new one. A source holding
     * a different key is never overwritten. The key guide's DeepSeek-only adopt, for every provider.
     */
    static LlmSource adopt(LlmSources sources, SourcePresets.Preset preset, String key, String baseUrl) {
        boolean custom = "custom".equals(preset.key());
        LlmSource empty = null;
        for (LlmSource source : sources.all()) {
            if (source == null || !preset.key().equalsIgnoreCase(source.preset)) continue;
            String url = source.baseUrl == null ? "" : source.baseUrl.strip();
            boolean sameUrl = !custom || url.equals(baseUrl);
            String held = source.apiKey == null ? "" : source.apiKey;
            if (sameUrl && key.equals(held)) return source;
            if (empty == null && held.isBlank() && (!custom || url.isEmpty() || sameUrl)) empty = source;
        }
        LlmSource target = empty != null ? empty : sources.addFromPreset(preset.key());
        target.apiKey = key;
        if (custom) target.baseUrl = baseUrl;
        else if (target.baseUrl == null || target.baseUrl.isBlank()) target.baseUrl = preset.baseUrl();
        return target;
    }

    // ---- steps 3 and 4 --------------------------------------------------------------------------------

    /**
     * Definite pixel width for each auto-planning comparison card on step 3.
     * AUI 1.2.7 computes auto-height for {@code flex: 1 1 0} items inside a {@code flex-wrap: wrap}
     * row before resolving their wrapped width, which clipped multi-line English bullets. Giving each
     * card an explicit pixel width with {@code flex: 0 0 auto} (matching step 1's persona cards)
     * lets text wrap cleanly before card height is finalized.
     */
    static int planCardWidth(double viewportWidth) {
        double vw = Double.isFinite(viewportWidth) && viewportWidth > 0 ? viewportWidth : 960.0;
        double available = Math.min(vw - 2 * 1.8 * REM, 96 * REM) - 2 * 1.8 * REM - 0.4 * REM - 16;
        int columns = available >= 38 * REM ? 2 : 1;
        return (int) Math.max(16 * REM, Math.floor((available - (columns - 1) * 0.85 * REM) / columns));
    }

    private void renderAutoPlanChips(Document document) {
        Element chips = AuiDom.byId(document, "autoPlanChips");
        if (chips == null) return;
        int cardWidth = planCardWidth(viewportWidth(document));
        Document.runWithContext(document, () -> {
            chips.setTextContent("");
            for (boolean on : new boolean[]{true, false}) {
                boolean selected = DRAFT.autoPlan == on;
                String prefix = on ? "save.autoPlan.on" : "save.autoPlan.off";
                Element card = AuiDom.create(document, "div", "fl-plan-card");
                card.setAttribute("data-autoplan", on ? "on" : "off");
                card.setInlineStyleProperty("width", cardWidth + "px");
                if (selected) {
                    card.setInlineStyleProperty("border-color", "#E8B65A");
                    card.setInlineStyleProperty("background", "rgba(48, 44, 40, 0.90)");
                }
                Element head = AuiDom.create(document, "div", "fl-plan-head");
                Element title = AuiDom.create(document, "span", "fl-plan-title");
                title.setTextContent(t(prefix));
                if (selected) title.setInlineStyleProperty("color", "#F2D16B");
                head.appendChild(title);
                Element spacer = AuiDom.create(document, "span", "fl-spacer");
                head.appendChild(spacer);
                Element badge = AuiDom.create(document, "span", "fl-plan-badge");
                badge.setTextContent(t(prefix + "Badge"));
                if (selected) {
                    badge.setInlineStyleProperty("color", "#2F2B33");
                    badge.setInlineStyleProperty("background", "#E8B65A");
                    badge.setInlineStyleProperty("border-color", "#E8B65A");
                }
                head.appendChild(badge);
                card.appendChild(head);

                Element lead = AuiDom.create(document, "div", "fl-plan-lead");
                lead.setTextContent(t(prefix + "Lead"));
                card.appendChild(lead);

                Element points = AuiDom.create(document, "div", "fl-plan-points");
                for (int idx = 1; idx <= 3; idx++) {
                    Element point = AuiDom.create(document, "div", "fl-plan-point");
                    point.setTextContent("· " + t(prefix + "Point" + idx));
                    points.appendChild(point);
                }
                card.appendChild(points);
                chips.appendChild(card);
            }
        });
        AuiDom.childrenChanged(chips);
    }

    private void renderFacts(Document document) {
        facts(document, "facts2", new String[][]{
                {t("fact.world"), worldName()},
                {t("fact.persona"), personaName()},
                {t("fact.model"), modelLabel()},
                {t("fact.autoPlan"), t(DRAFT.autoPlan ? "save.autoPlan.on" : "save.autoPlan.off")}});
    }

    private void renderConfirm(Document document) {
        facts(document, "facts3", new String[][]{
                {t("fact.persona"), personaName()},
                {t("fact.save"), DRAFT.slotName == null ? "" : DRAFT.slotName.strip()},
                {t("fact.model"), modelLabel()},
                {t("fact.autoPlan"), t(DRAFT.autoPlan ? "save.autoPlan.on" : "save.autoPlan.off")}});
        text(document, "warn", t(DRAFT.autoPlan ? "confirm.warn" : "confirm.warnOff"));
        Element art = AuiDom.byId(document, "confirmArt");
        Persona persona = persona();
        if (art != null) {
            int[] size = confirmPortraitSize(viewportHeight(document));
            int width = size[0], height = size[1];
            art.setInlineStyleProperty("width", width + "px");
            art.setInlineStyleProperty("height", height + "px");
            Document.runWithContext(document, () -> {
                art.setTextContent("");
                if (persona != null) appendPortrait(document, art, persona, width, height);
            });
            AuiDom.childrenChanged(art);
        }
        display(document, "activateError", "none");
    }

    /** Scales the step-4 confirmation portrait to fit inside the viewport without pushing the frame. */
    static int[] confirmPortraitSize(double viewportHeight) {
        double vh = Double.isFinite(viewportHeight) && viewportHeight > 0 ? viewportHeight : 540.0;
        int height = (int) Math.round(Math.max(10.0 * REM, Math.min(22.0 * REM, vh * 0.46)));
        int width = (int) Math.round(height * (16.5 / 24.5));
        return new int[]{width, height};
    }

    private void facts(Document document, String id, String[][] rows) {
        Element host = AuiDom.byId(document, id);
        if (host == null) return;
        StringBuilder html = new StringBuilder();
        for (String[] row : rows) {
            html.append("<div class=\"fl-fact\"><span class=\"fl-fact-k\">").append(escape(row[0]))
                    .append("</span><span class=\"fl-fact-v\">").append(escape(row[1] == null || row[1].isBlank() ? "—" : row[1]))
                    .append("</span></div>");
        }
        Document.runWithContext(document, () -> host.setInnerHTML(html.toString()));
        AuiDom.childrenChanged(host);
    }

    private Persona persona() {
        for (Persona persona : personas) if (persona.id.equals(DRAFT.personaId)) return persona;
        return null;
    }

    private String personaName() {
        Persona persona = persona();
        return persona == null ? "" : FirstLinkPersonaText.name(persona);
    }

    private static String modelLabel() {
        return DRAFT.connected ? DRAFT.connectedLabel : "";
    }

    private static String worldName() {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            if (minecraft.getSingleplayerServer() != null) return minecraft.getSingleplayerServer().getWorldData().getLevelName();
            if (minecraft.getCurrentServer() != null) return minecraft.getCurrentServer().name;
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    // ---- the link -------------------------------------------------------------------------------------

    /** Creates the save, enters it and reports the link; the animation then closes the page. */
    private void activate(Document document) {
        Persona persona = persona();
        String name = DRAFT.slotName == null ? "" : DRAFT.slotName.strip();
        CompanionContext context = AisysMod.companion();
        CompanionSlots slots = context == null ? null : context.slots();
        String failure = null;
        CompanionSlot made = null;
        if (persona == null || name.isEmpty() || !DRAFT.connected) failure = t("error.incomplete");
        else if (context == null || slots == null || !Objects.equals(slots.worldKey(), CompanionContext.worldKey()))
            failure = t("error.world");
        else {
            made = slots.create(name, persona.id);
            if (made == null) failure = t("error.create");
            else if (!context.activate(made.id()) || !context.isActivated()) failure = t("error.enter");
        }
        if (failure != null) {
            text(document, "activateError", failure);
            display(document, "activateError", "block");
            return;
        }
        if (!slots.markEntered(made.id(), System.currentTimeMillis()))
            LOGGER.warn("[minesystem] first-link enter timestamp was not persisted for slot {}", made.id());
        if (DRAFT.existing && DRAFT.selectedSourceId != null && !DRAFT.selectedSourceId.isBlank()) {
            LlmSources sources = AisysMod.getSources();
            if (sources != null && sources.find(DRAFT.selectedSourceId) != null) {
                sources.setActive(DRAFT.selectedSourceId);
            }
        }
        if (!DRAFT.autoPlan) {
            AutoPlanningUi.setEnabled(context.state(), false);
        }
        AisysMod.bindChatStore(context.chatStore());
        com.minesystem.avatar.HudAvatar hud = AisysMod.getHudAvatar();
        if (hud != null) hud.refresh();
        com.minesystem.client.ui.AisysPortraitStage.invalidatePlan();
        AisysPortrait.invalidateChooser();
        TerminalSummons.linked(context.boundWorldKey());
        TerminalSummons.sendLinked(true);
        linkedName = FirstLinkPersonaText.name(persona);
        resetDraftAfterLink();
        linkStartedAt = System.currentTimeMillis();
        linkPhase = -1;
        enabled(document, "next", false);
        enabledVisible(document, "back", false);
        display(document, "linking", "flex");
        tickLink(document);
        LOGGER.info("[minesystem] system linked: persona={} slot={}", persona.id, made.id());
        this.linkedSlotName = name;
    }

    private String linkedSlotName = "";

    private void tickLink(Document document) {
        long elapsed = System.currentTimeMillis() - linkStartedAt;
        int phase = elapsed < 700 ? 0 : elapsed < 1400 ? 1 : 2;
        if (phase != linkPhase) {
            linkPhase = phase;
            text(document, "linkSub", switch (phase) {
                case 0 -> t("link.sync");
                case 1 -> Component.translatable(K + "link.save", linkedSlotName).getString();
                default -> Component.translatable(K + "link.done", linkedName).getString();
            });
        }
        if (elapsed >= LINK_MS) {
            linkStartedAt = -1L;
            Minecraft.getInstance().setScreen(null);
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------

    private static String t(String key) {
        return Component.translatable(K + key).getString();
    }

    static String masked(String key) {
        return AisysKeyGuideScreen.masked(key);
    }

    static String clip(String text, int max) {
        if (text == null) return "";
        String clean = text.strip();
        if (clean.codePointCount(0, clean.length()) <= max) return clean;
        return clean.substring(0, clean.offsetByCodePoints(0, max)) + "…";
    }

    static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static double viewportWidth(Document document) {
        try {
            return document.getViewportSize().width();
        } catch (RuntimeException unavailable) {
            return 960;
        }
    }

    private static double viewportHeight(Document document) {
        try {
            return document.getViewportSize().height();
        } catch (RuntimeException unavailable) {
            return 540;
        }
    }

    private void status(Document document, String kind, String message) {
        statusLine(document, "status", "statusDot", kind, message);
    }

    private void fetchStatus(Document document, String kind, String message) {
        statusLine(document, "fetchStatus", "fetchDot", kind, message);
    }

    private void statusLine(Document document, String textId, String dotId, String kind, String message) {
        text(document, textId, message);
        Element dot = AuiDom.byId(document, dotId);
        Element status = AuiDom.byId(document, textId);
        String color = switch (kind) {
            case "ok" -> "#9DC4A8";
            case "bad" -> "#E79BA4";
            case "testing" -> "#9DB8E6";
            default -> "";
        };
        if (dot != null) {
            if (color.isEmpty()) dot.removeInlineStyleProperty("background");
            else dot.setInlineStyleProperty("background", color);
            AuiDom.touch(dot);
        }
        if (status != null) {
            if (color.isEmpty() || "testing".equals(kind)) status.removeInlineStyleProperty("color");
            else status.setInlineStyleProperty("color", color);
            AuiDom.touch(status);
        }
    }

    private static void text(Document document, String id, String value) {
        AuiDom.setText(AuiDom.byId(document, id), value);
    }

    private static void placeholder(Document document, String id, String value) {
        Element element = AuiDom.byId(document, id);
        if (element != null) element.setAttribute("placeholder", value);
    }

    /** Visibility is written inline: AUI does not recompute a rule when a class changes. */
    private static void display(Document document, String id, String value) {
        Element element = AuiDom.byId(document, id);
        if (element == null) return;
        element.setInlineStyleProperty("display", value);
        AuiDom.touch(element);
    }

    private static void enabled(Document document, String id, boolean on) {
        Element element = AuiDom.byId(document, id);
        if (element == null) return;
        if (on) element.removeAttribute("disabled");
        else element.setAttribute("disabled", "disabled");
        AuiDom.touch(element);
    }

    private static void enabledVisible(Document document, String id, boolean on) {
        Element element = AuiDom.byId(document, id);
        if (element == null) return;
        element.setInlineStyleProperty("visibility", on ? "visible" : "hidden");
        AuiDom.touch(element);
    }

    private static void on(Document document, String id, Runnable action) {
        Element element = AuiDom.byId(document, id);
        if (element != null) element.addEventListener("click", event -> {
            if (!document.isDisposed()) action.run();
        });
    }

    private static String clickedDataId(com.sighs.apricityui.event.Event event, String attribute) {
        if (event == null || !(event.target instanceof Element element)) return null;
        Element current = element;
        for (int depth = 0; depth < 6 && current != null; depth++, current = current.parentElement) {
            if (current.hasAttribute(attribute)) {
                String id = current.getAttribute(attribute);
                return id == null || id.isBlank() ? null : id;
            }
        }
        return null;
    }
}
