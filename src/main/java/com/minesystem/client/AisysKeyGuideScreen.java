package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.LlmSources;
import com.minesystem.llm.ModelCatalog;
import com.minesystem.llm.SourcePresets;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A step-by-step guide to getting a DeepSeek API key (docs/HANDOFF_KEY_GUIDE.md).
 *
 * <p>Each step shows a real screenshot of the platform with an animated pointer, a pulsing highlight and a
 * click ripple on what to press, and opens that page in the system browser. The last step takes the key,
 * checks it with the same model-list request as the activation gate, and on success fills a DeepSeek
 * source with the key and {@link #MODEL}, makes it the active one, and carries on to the persona chooser
 * when the companion has not been activated yet.
 */
@OnlyIn(Dist.CLIENT)
public class AisysKeyGuideScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/keyguide.html";
    /** The model a new player starts on. deepseek-chat / deepseek-reasoner were retired in July 2026. */
    public static final String MODEL = "deepseek-flash";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String SHOTS = "minesystem:textures/gui/keyguide/";
    private static final String K = "minesystem.keyguide.";
    private static final String MASK_DOTS = "••••••••••••";

    private static final ExecutorService CHECKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Aisys-KeyGuideCheck");
        thread.setDaemon(true);
        return thread;
    });

    /** A rectangle on a screenshot, as fractions of its width and height. */
    record Spot(double x, double y, double w, double h) { }

    /**
     * One step. {@code spots} are highlighted in order (numbered when there are two or more); the pointer
     * clicks the last one. Coordinates were measured on the shipped 1280x640 images.
     */
    record Step(String id, String image, String url, List<Spot> spots) { }

    static final List<Step> STEPS = List.of(
            new Step("login", "01-login.png", "https://platform.deepseek.com/sign_in", List.of(
                    new Spot(0.5930, 0.6340, 0.0440, 0.0380),
                    new Spot(0.3700, 0.6860, 0.2620, 0.0660))),
            new Step("email", "02-email.png", null, List.of(
                    new Spot(0.4620, 0.7160, 0.1050, 0.0580))),
            new Step("topup", "03-topup.png", "https://platform.deepseek.com/top_up", List.of(
                    new Spot(0.0067, 0.1800, 0.1233, 0.0427),
                    new Spot(0.6787, 0.1707, 0.0393, 0.0413))),
            new Step("apikeys", "04-apikeys.png", "https://platform.deepseek.com/api_keys", List.of(
                    new Spot(0.0067, 0.1320, 0.1233, 0.0440),
                    new Spot(0.8920, 0.2013, 0.0827, 0.0400))),
            new Step("create", "05-create.png", null, List.of(
                    new Spot(0.3700, 0.4720, 0.2600, 0.0640),
                    new Spot(0.5320, 0.5660, 0.0980, 0.0580))),
            new Step("copy", "06-copy.png", null, List.of(
                    new Spot(0.5610, 0.5480, 0.0660, 0.0600))),
            new Step("paste", null, null, List.of()));

    private static final String POINTER_SVG = "<svg viewBox=\"0 0 16 16\"><path d=\"M2 1 L2 13.5 L5.3 10.4 L7.5 15.2 "
            + "L9.6 14.2 L7.4 9.5 L11.9 9.5 Z\" fill=\"#ffffff\" stroke=\"#2F2B33\" stroke-width=\"1.1\" "
            + "stroke-linejoin=\"round\"></path></svg>";

    private final AtomicBoolean checking = new AtomicBoolean();
    /**
     * Opened from the first-link page (docs/HANDOFF_FIRST_LINK.md): the guide has no key field of its own
     * there. It ends on the copy step, whose button - like "I have a key" and closing - hands back to the
     * page's key field.
     */
    private final boolean firstLink;
    private int step;
    private String pendingKey = "";
    /** Native type="password" vs type="text" reveal flag; always defaults to hidden (stream-safe). */
    private boolean keyRevealed;
    /** Set once a key has been checked and saved: the last button then leaves the guide. */
    private boolean saved;
    private int laidOutWidth = -1, laidOutHeight = -1;

    public AisysKeyGuideScreen() {
        this(false);
    }

    private AisysKeyGuideScreen(boolean firstLink) {
        super(PAGE);
        this.firstLink = firstLink;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                AisysKeyGuideScreen::new, ""));
    }

    /** The tutorial button on the first-link page's model step. */
    public static void openForFirstLink() {
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> new AisysKeyGuideScreen(true), ""));
    }

    /** Steps shown: all of them, or without the paste step when the first-link page takes the key. */
    int stepCount() {
        return firstLink ? STEPS.size() - 1 : STEPS.size();
    }

    @Override
    public void onClose() {
        if (firstLink) {
            AisysFirstLinkScreen.returnFromGuide();
            return;
        }
        super.onClose();
    }

    /**
     * Whether the first activation should start here rather than on the settings form: nothing the player
     * has holds a key yet. A player who already set one up (or uses a keyless endpoint they configured)
     * goes straight to the form.
     */
    public static boolean shouldOfferFirst(LlmSources sources) {
        if (sources == null) return false;
        return !hasConfiguredSource(sources.all());
    }

    /** True when any saved source already holds a key or is a configured keyless DSH bridge. */
    public static boolean hasConfiguredSource(java.util.List<LlmSource> list) {
        if (list == null) return false;
        for (LlmSource source : list) {
            if (source == null) continue;
            if (source.apiKey != null && !source.apiKey.isBlank()) return true;
            if (source.enabled && "dsh".equalsIgnoreCase(source.preset)
                    && source.currentModel != null && !source.currentModel.isBlank()) return true;
        }
        return false;
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] key guide page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;
        text(document, "pageTitle", t("title"));
        text(document, "haveKey", t("haveKey"));
        text(document, "prev", t("prev"));
        text(document, "pasteTitle", t("paste.title"));
        text(document, "toggleKey", t(keyRevealed ? "paste.hideKey" : "paste.showKey"));
        text(document, "pasteButton", t("paste.button"));
        text(document, "pasteHint", t("paste.hint"));
        Element close = AuiDom.byId(document, "close");
        if (close != null) close.setAttribute("aria-label", t("close"));
        Element input = AuiDom.byId(document, "keyInput");
        if (input != null) input.setAttribute("placeholder", "sk-...");

        on(document, "close", this::onClose);
        on(document, "haveKey", () -> {
            if (firstLink) AisysFirstLinkScreen.returnFromGuide();
            else com.minesystem.client.ui.AuiPageTransition.navigate(
                    AisysSettingsScreen::new, Component.translatable("minesystem.settings.title").getString());
        });
        on(document, "prev", () -> go(document, step - 1));
        on(document, "next", () -> next(document));
        on(document, "openSite", () -> openSite(document));
        on(document, "toggleKey", () -> {
            keyRevealed = !keyRevealed;
            syncKeyVisibility(document);
        });
        on(document, "pasteButton", () -> pasteFromClipboard(document));
        if (input != null) {
            // Native type="password" masking (AUI 1.2.7): never auto-reveal plaintext on focus or paste.
            input.addEventListener("input", event -> {
                String value = input.getValue();
                if (value != null && !value.contains(MASK_DOTS)) pendingKey = value;
            });
        }
        laidOutWidth = laidOutHeight = -1;
        go(document, step);
    }

    @Override
    protected void onDocumentResized(Document document) {
        laidOutWidth = laidOutHeight = -1;
        drawStage(document);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // A window resize changes the room for the screenshot; the marks are placed in pixels from it.
        if (minecraft != null && (minecraft.getWindow().getWidth() != laidOutWidth
                || minecraft.getWindow().getHeight() != laidOutHeight)) {
            Document document = getLinkedDocument();
            if (document != null && !document.isDisposed()) drawStage(document);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    // ---- steps ------------------------------------------------------------------------------------

    private void go(Document document, int target) {
        step = Math.max(0, Math.min(stepCount() - 1, target));
        Step current = STEPS.get(step);
        text(document, "stepCount", Component.translatable(K + "count", step + 1, stepCount()).getString());
        text(document, "stepTitle", t("step." + current.id() + ".title"));
        text(document, "stepText", t("step." + current.id() + ".text"));
        String tipKey = K + "step." + current.id() + ".tip";
        String tip = Component.translatable(tipKey).getString();
        boolean hasTip = !tip.equals(tipKey) && !tip.isBlank();
        text(document, "stepTip", hasTip ? tip : "");
        display(document, "stepTip", hasTip ? "block" : "none");
        boolean hasSite = current.url() != null;
        text(document, "openSite", hasSite ? t("step." + current.id() + ".open") : "");
        display(document, "openSite", hasSite ? "flex" : "none");
        enabled(document, "prev", step > 0);
        boolean last = step == stepCount() - 1;
        text(document, "next", !last ? t("next") : firstLink ? t("toPaste") : saved ? t("done") : t("save"));
        drawDots(document);
        display(document, "frame", current.image() != null ? "block" : "none");
        display(document, "pasteBox", current.image() == null ? "flex" : "none");
        if (last) {
            keyRevealed = false;
            syncKeyVisibility(document);
            Element input = AuiDom.byId(document, "keyInput");
            if (input != null) AuiDom.setControlValue(input, pendingKey);
        }
        drawStage(document);
    }

    private void next(Document document) {
        if (step < stepCount() - 1) {
            go(document, step + 1);
            return;
        }
        if (firstLink) {
            AisysFirstLinkScreen.returnFromGuide();
            return;
        }
        if (saved) {
            com.minesystem.client.ui.AuiPageTransition.navigate(
                    AisysSettingsScreen::new, Component.translatable("minesystem.settings.title").getString());
            return;
        }
        saveAndCheck(document);
    }

    private void openSite(Document document) {
        String url = STEPS.get(step).url();
        if (url == null) return;
        try {
            Util.getPlatform().openUri(url);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] cannot open {}: {}", url, t.toString());
            text(document, "stepTip", Component.translatable(K + "openFailed", url).getString());
            display(document, "stepTip", "block");
        }
    }

    private void drawDots(Document document) {
        Element dots = AuiDom.byId(document, "dots");
        if (dots == null) return;
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < stepCount(); i++) {
            String color = i == step ? "#D9A441" : i < step ? "rgba(217, 164, 65, 0.45)" : "";
            html.append("<span class=\"kg-dot\"").append(color.isEmpty() ? "" : " style=\"background:" + color + "\"")
                    .append("></span>");
        }
        Document.runWithContext(document, () -> dots.setInnerHTML(html.toString()));
        AuiDom.childrenChanged(dots);
    }

    /** Sizes the frame to the window (2:1) and rebuilds the screenshot and its marks. */
    private void drawStage(Document document) {
        if (minecraft == null) return;
        laidOutWidth = minecraft.getWindow().getWidth();
        laidOutHeight = minecraft.getWindow().getHeight();
        Step current = STEPS.get(step);
        Element frame = AuiDom.byId(document, "frame");
        if (frame == null || current.image() == null) return;
        int[] size = frameSize(laidOutWidth / 2.0, laidOutHeight / 2.0);
        int width = size[0], height = size[1];
        frame.setInlineStyleProperty("width", width + "px");
        frame.setInlineStyleProperty("height", height + "px");

        StringBuilder marks = new StringBuilder();
        List<Spot> spots = current.spots();
        for (int i = 0; i < spots.size(); i++) {
            Spot spot = spots.get(i);
            double x = spot.x() * width, y = spot.y() * height, w = spot.w() * width, h = spot.h() * height;
            // A small target still gets a box the eye can find.
            double grow = Math.max(0, 12 - Math.min(w, h)) / 2 + 2;
            marks.append(box("kg-spot", x - grow, y - grow, w + grow * 2, h + grow * 2, null));
            if (spots.size() > 1) {
                marks.append(box("kg-badge", x - grow - 7, y - grow - 7, -1, -1, Integer.toString(i + 1)));
            }
        }
        if (!spots.isEmpty()) {
            Spot target = spots.get(spots.size() - 1);
            double px = (target.x() + target.w() * 0.55) * width, py = (target.y() + target.h() * 0.6) * height;
            marks.append(box("kg-ring", px - 13, py - 13, -1, -1, null));
            marks.append("<div class=\"kg-pointer\" style=\"left:").append(fmt(px - 3)).append("px;top:")
                    .append(fmt(py - 2)).append("px\">").append(POINTER_SVG).append("</div>");
        }
        Element shot = AuiDom.create(document, "texture", "kg-shot");
        shot.setAttribute("src", SHOTS + current.image());
        shot.setAttribute("blur", "true");
        shot.setInlineStyleProperty("width", width + "px");
        shot.setInlineStyleProperty("height", height + "px");
        Document.runWithContext(document, () -> {
            frame.setInnerHTML(marks.toString());
            frame.insertBefore(shot, frame.getFirstChild());
        });
        AuiDom.childrenChanged(frame);
    }

    /**
     * The screenshot's size in document pixels: as large as fits beside the 220px column, under the bar,
     * at the images' 2:1. Exposed for the test.
     */
    static int[] frameSize(double documentWidth, double documentHeight) {
        double roomWidth = documentWidth - 26 - 220 - 10 - 24;
        double roomHeight = documentHeight - 24 - 36 - 10 - 24;
        double width = Math.max(160, Math.min(roomWidth, roomHeight * 2));
        int w = (int) Math.floor(width);
        return new int[]{w, w / 2};
    }

    private static String box(String className, double x, double y, double w, double h, String content) {
        StringBuilder style = new StringBuilder("left:").append(fmt(x)).append("px;top:").append(fmt(y)).append("px");
        if (w >= 0) style.append(";width:").append(fmt(w)).append("px;height:").append(fmt(h)).append("px");
        return "<div class=\"" + className + "\" style=\"" + style + "\">" + (content == null ? "" : content) + "</div>";
    }

    private static String fmt(double value) {
        return String.valueOf(Math.round(value * 10) / 10.0);
    }

    // ---- the key ----------------------------------------------------------------------------------

    private void syncKeyVisibility(Document document) {
        Element input = AuiDom.byId(document, "keyInput");
        if (input != null) {
            Document.runWithContext(document, () -> {
                input.setAttribute("type", keyRevealed ? "text" : "password");
                input.invalidateStyle();
                AuiDom.touch(input);
            });
        }
        text(document, "toggleKey", t(keyRevealed ? "paste.hideKey" : "paste.showKey"));
    }

    private void pasteFromClipboard(Document document) {
        String clip = "";
        try {
            clip = Minecraft.getInstance().keyboardHandler.getClipboard();
        } catch (Throwable ignored) {
        }
        String key = cleanKey(clip);
        if (key.isEmpty()) {
            result(document, t("status.clipboardEmpty"));
            return;
        }
        pendingKey = key;
        keyRevealed = false;
        syncKeyVisibility(document);
        Element input = AuiDom.byId(document, "keyInput");
        if (input != null) AuiDom.setControlValue(input, pendingKey);
        result(document, key.startsWith("sk-") ? t("status.pasted") : t("status.notSk"));
    }

    /** Strips what a copy tends to carry along: spaces, line breaks, quotes. */
    static String cleanKey(String raw) {
        if (raw == null) return "";
        String key = raw.strip();
        if (key.length() >= 2 && (key.startsWith("\"") && key.endsWith("\"") || key.startsWith("'") && key.endsWith("'")))
            key = key.substring(1, key.length() - 1).strip();
        return key.replaceAll("\\s+", "");
    }

    /** What the field shows when it does not have focus: enough to see that a key is there. */
    static String masked(String key) {
        if (key == null || key.isBlank()) return "";
        String tail = key.length() > 8 ? key.substring(key.length() - 4) : "";
        return (key.startsWith("sk-") ? "sk-" : "") + MASK_DOTS + tail;
    }

    private void saveAndCheck(Document document) {
        String key = cleanKey(pendingKey);
        if (key.isEmpty()) {
            result(document, t("status.empty"));
            return;
        }
        LlmSources sources = AisysMod.getSources();
        if (sources == null) {
            result(document, t("status.noStore"));
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            result(document, t("status.busy"));
            return;
        }
        // Checked on a copy: nothing is written until the key has been accepted.
        SourcePresets.Preset preset = SourcePresets.DEEPSEEK;
        LlmSource probe = new LlmSource("probe", preset.displayName(), preset.key(), preset.protocol(), preset.baseUrl());
        probe.apiKey = key;
        probe.currentModel = MODEL;
        var spec = probe.toSpec();
        enabled(document, "next", false);
        text(document, "next", t("status.checkingShort"));
        result(document, t("status.checking"));
        Minecraft minecraft = Minecraft.getInstance();
        long generation = document.getRefreshGeneration();
        CHECKER.submit(() -> {
            ModelCatalog.FetchResult fetched;
            try {
                fetched = ModelCatalog.fetch(spec);
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] key guide check failed: {}", t.toString());
                fetched = null;
            }
            ModelCatalog.FetchResult outcome = fetched;
            minecraft.execute(() -> {
                checking.set(false);
                if (document.isDisposed() || !document.isCurrentGeneration(generation)
                        || Minecraft.getInstance().screen != this) return;
                enabled(document, "next", true);
                text(document, "next", t("save"));
                if (outcome == null || !outcome.isOk()) {
                    String detail = outcome == null ? "see log" : ModelCatalog.describeError(outcome);
                    result(document, Component.translatable(K + "status.failed", detail).getString());
                    return;
                }
                LlmSource target = adopt(sources, key);
                target.cachedModels = outcome.models();
                target.cacheTime = System.currentTimeMillis();
                target.mergeFetched(outcome.models());
                // Kept even if the list did not advertise it: it is the documented name, and the activation
                // gate would otherwise pick whichever model happened to come first.
                if (target.findModel(MODEL) == null) target.addModel(MODEL);
                target.currentModel = MODEL;
                target.enabled = true;
                if (!sources.update(target)) {
                    result(document, t("status.saveFailed"));
                    return;
                }
                sources.setActive(target.id);
                if (!sources.lastSaveSucceeded()) {
                    result(document, t("status.saveFailed"));
                    return;
                }
                pendingKey = "";
                saved = true;
                var companion = AisysMod.companion();
                if (companion == null || !companion.isActivated()) {
                    AisysPersonaScreen.openAfterApiVerification();
                    return;
                }
                result(document, t("status.ok"));
                text(document, "next", t("done"));
            });
        });
    }

    /**
     * The DeepSeek source the key goes into: the one that already holds this key, else an empty DeepSeek
     * template (first launch seeds one), else a new one. A source holding a different key is never
     * overwritten.
     */
    static LlmSource adopt(LlmSources sources, String key) {
        LlmSource empty = null;
        for (LlmSource source : sources.all()) {
            if (source == null || !"deepseek".equalsIgnoreCase(source.preset)) continue;
            if (key.equals(source.apiKey)) return source;
            if (empty == null && (source.apiKey == null || source.apiKey.isBlank())) empty = source;
        }
        LlmSource target = empty != null ? empty : sources.addFromPreset(SourcePresets.DEEPSEEK.key());
        target.apiKey = key;
        if (target.baseUrl == null || target.baseUrl.isBlank()) target.baseUrl = SourcePresets.DEEPSEEK.baseUrl();
        return target;
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private void result(Document document, String message) {
        text(document, "result", message);
        display(document, "result", message != null && !message.isBlank() ? "block" : "none");
    }

    private static String t(String key) {
        return Component.translatable(K + key).getString();
    }

    private static void text(Document document, String id, String value) {
        AuiDom.setText(AuiDom.byId(document, id), value);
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

    private static void on(Document document, String id, Runnable action) {
        Element element = AuiDom.byId(document, id);
        if (element != null) element.addEventListener("click", event -> {
            if (!document.isDisposed()) action.run();
        });
    }
}
