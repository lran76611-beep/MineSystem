package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.ChatStore;
import com.minesystem.client.ui.AisysRadialUi;
import com.minesystem.client.ui.AisysPageScale;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AuiMotion;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.AuiPageTransition;
import com.minesystem.knowledge.CardStore;
import com.minesystem.tasks.QuestStore;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.util.Map;

/**
 * The radial menu, shown while a key is held - the Opus amber wheel as a native AUI page.
 *
 * <p>Opened on the key's press and resolved on its release, so the gesture is press-drag-release like
 * every other game's wheel: hold, move towards what you want, let go. The screen reads the key's raw
 * state each tick rather than waiting for a release event, because a key that is released outside this
 * screen - or while the window is unfocused - would otherwise leave the wheel up. Clicking an entry, or
 * pressing its number, opens it at once, as in the reference.
 *
 * <p>Letting go inside the dead zone opens nothing: that is how the gesture is cancelled. Escape closes it
 * the same way.
 *
 * <p>The page is held at the pages' fixed scale (about two framebuffer pixels per document pixel), so the
 * wheel is the same physical size at every Minecraft GUI scale. Its geometry comes from
 * {@link AisysRadial#wheel}, in document pixels, and is written inline: the reference sizes everything
 * from the wheel edge with calc(), which AUI cannot multiply. Selection state is written inline as well,
 * because a class change does not recompute an element's style on this engine.
 */
@OnlyIn(Dist.CLIENT)
public class AisysRadialScreen extends ApricityScreen {

    public static final String PAGE = "screens/radial.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Limits file-backed badge refreshes to twice per second while the wheel is held. */
    private static final int BADGE_REFRESH_TICKS = 10;
    private static final String AMBER = "#e8b65a";
    private static final String INK_DARK = "#2f2b33";

    /** The key that has to stay down. Set by the caller so this screen does not depend on the binding. */
    private final InputConstants.Key held;

    /** True once the gesture has been resolved, so the closing path does not double-open. */
    private boolean resolved;
    /** The entry under the pointer, or -1 inside the dead zone. */
    private int highlighted = -1;
    /** The selection last painted, so the inline writes happen on changes only. */
    private int painted = Integer.MIN_VALUE;
    /** Latest state-backed counts, refreshed on ticks while the held wheel is open. */
    private final Map<String, Integer> unreadCounts = new java.util.HashMap<>();
    /** Portion of {@code unreadCounts.get("cards")} whose state is {@link CardStore.ReadState#MENTIONED}. */
    private int mentionedCards;
    private int badgeRefreshTicks;

    private AisysRadial.Wheel wheel;
    private double builtWidth = -1, builtHeight = -1;
    private Document initializedDocument;
    private final AisysRadialUi radialUi;
    private final AuiMotion motion = new AuiMotion(AuiMotion.Profile.RADIAL);

    public AisysRadialScreen(InputConstants.Key held) {
        this(held, new AisysRadialUi(AisysRadial.ENTRIES.stream()
                .map(entry -> new AisysRadialUi.Item(entry.id(), label(entry))).toList(),
                AisysRadialScreen::iconSource, AisysRadialScreen::activePortrait),
                readUnreadCounts(), readMentionedCards());
    }

    /** Keeps event regressions independent of player-backed counts and GPU texture providers. */
    AisysRadialScreen(InputConstants.Key held, AisysRadialUi radialUi, Map<String, Integer> initialCounts) {
        this(held, radialUi, initialCounts, 0);
    }

    AisysRadialScreen(InputConstants.Key held, AisysRadialUi radialUi,
                      Map<String, Integer> initialCounts, int initialMentionedCards) {
        super(PAGE);
        this.held = held;
        this.radialUi = radialUi;
        setPauseGame(false);
        // The world stays visible behind the wheel; the page draws its own veil.
        setShowDefaultBackground(false);
        unreadCounts.putAll(initialCounts);
        this.mentionedCards = Math.max(0, initialMentionedCards);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        lockPageScale();
        Document document = getLinkedDocument();
        boolean fresh = document != null && !document.isDisposed() && document != initializedDocument;
        if (fresh) {
            initializedDocument = document;
            AisysPageTheme.install(document);
            motion.startOpen();
        }
        builtWidth = -1;
        buildIfResized();
    }

    @Override
    public void resize(Minecraft mc, int width, int height) {
        super.resize(mc, width, height);
        lockPageScale();
        builtWidth = -1;
        buildIfResized();
    }

    @Override
    public void removed() {
        initializedDocument = null;
        super.removed();
    }

    private void lockPageScale() {
        if (minecraft != null && minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(getLinkedDocument(), window.getGuiScale(), window.getWidth(), window.getHeight());
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        lockPageScale();
        buildIfResized();
        Document document = getLinkedDocument();
        AuiMotion.Frame frame = motion.sample(document, minecraft == null);
        if (motion.isClosingOrClosed() && frame.closeFinished()) {
            if (minecraft != null) minecraft.setScreen(null);
            return;
        }
        if (!resolved && !AuiPageTransition.isBlockingInput() && wheel != null && document != null && !document.isDisposed()) {
            com.sighs.apricityui.layout.Position at = document.getMouseDocumentPosition();
            if (at != null) {
                highlighted = AisysRadial.indexFor(at.x - wheel.centerX(), at.y - wheel.centerY(),
                        AisysRadial.size(), wheel.deadZone());
            }
            paintSelection(document);
        }
        float pivotX = wheel != null ? (float) wheel.centerX() : width / 2.0f;
        float pivotY = wheel != null ? (float) wheel.centerY() : height / 2.0f;
        var pose = graphics.pose();
        pose.pushPose();
        AuiMotion.applyPose(pose, pivotX, pivotY, frame);
        super.render(graphics, mouseX, mouseY, partialTick);
        pose.popPose();
        boolean night = document == null || AisysPageTheme.isNight(document);
        AuiPageTransition.renderSharedOverlay(graphics, width, height, night, AuiMotion.isReduced(document));
    }

    // ---- building the page ------------------------------------------------------------------------

    /** (Re)builds the wheel for the current viewport; cheap no-op while the size is unchanged. */
    private void buildIfResized() {
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        com.sighs.apricityui.layout.Size viewport;
        try {
            viewport = document.getViewportSize();
        } catch (RuntimeException unavailable) {
            return;
        }
        if (viewport == null || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (Math.abs(viewport.width() - builtWidth) < 0.5 && Math.abs(viewport.height() - builtHeight) < 0.5) return;
        builtWidth = viewport.width();
        builtHeight = viewport.height();
        wheel = AisysRadial.wheel(viewport.width(), viewport.height());
        Document.runWithContext(document, () -> build(document));
        painted = Integer.MIN_VALUE;
    }

    private void build(Document document) {
        radialUi.build(document, wheel);
        radialUi.paintBadges(document, unreadCounts, AisysRadial::badgeLabel, mentionedCards);
    }

    /** Short caption from the lang file, falling back to the key-binding name. */
    private static String label(AisysRadial.Entry entry) {
        String key = AisysRadial.labelKey(entry.id());
        if (!key.isEmpty() && net.minecraft.client.resources.language.I18n.exists(key)) {
            return Component.translatable(key).getString();
        }
        return Component.translatable(entry.langKey()).getString();
    }

    private static String iconSource(String id) {
        for (AisysRadial.Entry entry : AisysRadial.ENTRIES) {
            if (entry.id().equals(id)) {
                ResourceLocation icon = AisysRadialTextures.texture(entry.id());
                return icon == null ? null : icon.toString();
            }
        }
        return null;
    }

    /**
     * Only the active persona's actual configured portrait; nothing for an inactive companion or a persona
     * without art. The public designation is never needed here - the hub names the entry, not her.
     */
    private static String activePortrait() {
        var context = AisysMod.companion();
        var state = context == null || !context.isActivated() ? null : context.state();
        com.minesystem.persona.Persona persona = state == null ? null
                : com.minesystem.persona.PersonaRegistry.get(state.personaId());
        if (persona == null) return null;
        try {
            return com.minesystem.avatar.AisysPortrait.textureSrc();
        } catch (Throwable t) {
            // The wheel remains usable when the active persona has no readable portrait asset.
            return null;
        }
    }

    // ---- selection --------------------------------------------------------------------------------

    private void paintSelection(Document document) {
        if (highlighted == painted) return;
        painted = highlighted;
        radialUi.paintSelection(document, highlighted);
        paintHub(document);
    }

    /** The hub names the entry under the pointer and what it holds; idle, it says how to cancel. */
    private void paintHub(Document document) {
        Element title = AuiDom.byId(document, "hubTitle");
        Element desc = AuiDom.byId(document, "hubDesc");
        boolean night = AisysPageTheme.isNight(document);
        String idleTitle = night ? "#C3BEB3" : "#4E4740";
        String activeTitle = night ? "#F3EEE3" : "#2A2622";
        String descColor = night ? "#A9A69F" : "#6B6258";
        String amberHighlight = night ? "#E8BA62" : "#A8701C";
        String sageHighlight = night ? "#6BC49C" : "#2F7D5B";
        if (highlighted < 0) {
            AuiDom.setText(title, Component.translatable("minesystem.radial.cancel").getString());
            if (title != null) {
                title.setInlineStyleProperty("color", idleTitle);
                title.setInlineStyleProperty("font-weight", "normal");
            }
            AuiDom.setText(desc, "");
            return;
        }
        AisysRadial.Entry selected = AisysRadial.ENTRIES.get(highlighted);
        AuiDom.setText(title, label(selected));
        if (title != null) {
            title.setInlineStyleProperty("color", activeTitle);
            title.setInlineStyleProperty("font-weight", "bold");
        }
        int total = unreadCounts.getOrDefault(selected.id(), 0);
        boolean showBadge;
        boolean mentionOnly = false;
        String text;
        if ("cards".equals(selected.id()) && total > 0) {
            text = cardsCenterBadgeText(total, mentionedCards);
            showBadge = !text.isEmpty();
            mentionOnly = mentionedCards >= total;
        } else {
            String badge = AisysRadial.centerBadgeLabel(selected.id(), total);
            String badgeKey = AisysRadial.centerBadgeKey(selected.id());
            String descriptionKey = AisysRadial.centerDescriptionKey(selected.id());
            showBadge = !badge.isEmpty() && !badgeKey.isEmpty();
            text = showBadge ? Component.translatable(badgeKey, badge).getString()
                    : descriptionKey.isEmpty() ? "" : Component.translatable(descriptionKey).getString();
        }
        AuiDom.setText(desc, text);
        if (desc != null) {
            desc.setInlineStyleProperty("color",
                    !showBadge ? descColor : mentionOnly ? sageHighlight : amberHighlight);
        }
    }

    /** Formats the hub caption for the cards slice, distinguishing unread and mentioned cards. */
    static String cardsCenterBadgeText(int total, int mentioned) {
        if (total <= 0) return "";
        int m = Math.max(0, Math.min(total, mentioned));
        int fresh = Math.max(0, total - m);
        if (m > 0 && fresh == 0) {
            return Component.translatable("minesystem.radial.badge.cardsMentioned",
                    AisysRadial.badgeLabel(m)).getString();
        }
        if (m > 0) {
            return Component.translatable("minesystem.radial.badge.cardsMixed",
                    AisysRadial.badgeLabel(fresh), AisysRadial.badgeLabel(m)).getString();
        }
        return Component.translatable(AisysRadial.centerBadgeKey("cards"),
                AisysRadial.badgeLabel(total)).getString();
    }


    // ---- live counts ------------------------------------------------------------------------------

    /** Reads real badge sources for the bounded refresh while the wheel is held. */
    private static Map<String, Integer> readUnreadCounts() {
        int chat = 0;
        int cards = 0;
        int quests = 0;

        try {
            ChatStore store = AisysMod.getChatStore();
            if (store != null) chat = store.unreadCount();
        } catch (Throwable t) {
            LOGGER.debug("[minesystem] could not read chat unread count: {}", t.toString());
        }
        try {
            cards = CardStore.unreadCount();
        } catch (Throwable t) {
            LOGGER.debug("[minesystem] could not read card unread count: {}", t.toString());
        }
        try {
            QuestStore store = QuestStore.forCurrentWorld();
            if (store != null) quests = AisysRadial.actionableQuestCount(store.list());
        } catch (Throwable t) {
            LOGGER.debug("[minesystem] could not read actionable task count: {}", t.toString());
        }

        return AisysRadial.badgeCounts(Map.of("chat", chat, "cards", cards, "quests", quests));
    }

    private static int readMentionedCards() {
        try {
            return CardStore.mentionedCount();
        } catch (Throwable t) {
            LOGGER.debug("[minesystem] could not read mentioned card count: {}", t.toString());
            return 0;
        }
    }

    // ---- input and resolution ---------------------------------------------------------------------

    @Override
    public void tick() {
        super.tick();
        if (resolved) return;
        if (++badgeRefreshTicks >= BADGE_REFRESH_TICKS) {
            badgeRefreshTicks = 0;
            unreadCounts.clear();
            unreadCounts.putAll(readUnreadCounts());
            mentionedCards = readMentionedCards();
            Document document = getLinkedDocument();
            radialUi.paintBadges(document, unreadCounts, AisysRadial::badgeLabel, mentionedCards);
            if (document != null && !document.isDisposed()) paintHub(document);
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getWindow() == null) {
            resolve(-1);
            return;
        }
        boolean down = InputConstants.isKeyDown(minecraft.getWindow().getWindow(), held.getValue());
        releaseIfKeyUp(down);
    }

    void releaseIfKeyUp(boolean down) {
        if (down || resolved) return;
        Document document = confirmationDocument();
        resolve(indexAt(document == null ? null : document.getMouseDocumentPosition()));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // The reference confirms on click as well as on release.
        if (!resolved && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Document document = confirmationDocument();
            highlighted = indexAt(document == null ? null : document.guiToDocumentPosition(
                    new com.sighs.apricityui.layout.Position(mouseX, mouseY)));
            if (highlighted >= 0) {
                resolve(highlighted);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** Confirm from the event's current coordinates, never from the last painted highlight. */
    private Document confirmationDocument() {
        lockPageScale();
        buildIfResized();
        Document document = getLinkedDocument();
        return document == null || document.isDisposed() ? null : document;
    }

    private int indexAt(com.sighs.apricityui.layout.Position at) {
        return wheel == null || at == null ? -1 : AisysRadial.indexFor(
                at.x - wheel.centerX(), at.y - wheel.centerY(), AisysRadial.size(), wheel.deadZone());
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Number keys choose directly, 1 being the entry straight up and 0 the 10th entry.
        int digit = keyCode == GLFW.GLFW_KEY_0 ? 9 : keyCode - GLFW.GLFW_KEY_1;
        if (!resolved && digit >= 0 && digit < Math.min(10, AisysRadial.size())) {
            resolve(digit);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /** Closes the wheel and opens what was chosen, if anything. */
    void resolve(int index) {
        if (resolved) return;
        resolved = true;
        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
        if (index < 0) {
            Document document = getLinkedDocument();
            if (this.minecraft == null || AuiMotion.isReduced(document)) {
                if (mc != null) mc.setScreen(null);
                return;
            }
            if (document != null && !document.isDisposed()) {
                Element wheelEl = document.getElementById("wheel");
                if (wheelEl != null) {
                    String cls = wheelEl.getAttribute("class");
                    if (cls == null || !cls.contains("is-closing")) {
                        wheelEl.setAttribute("class", cls == null || cls.isBlank() ? "is-closing" : cls + " is-closing");
                    }
                }
            }
            motion.startClose();
            return;
        }
        if (this.minecraft != null && this.minecraft.getWindow() != null) {
            boolean night = AisysPageTheme.isNight(getLinkedDocument());
            String caption = label(AisysRadial.ENTRIES.get(index));
            AuiPageTransition.navigateFromRadial(() -> {
                if (minecraft != null) minecraft.setScreen(null);
                try {
                    AisysRadial.open(index);
                } catch (Throwable t) {
                    // One panel failing to open must not leave the player with no screen at all.
                    LOGGER.warn("[minesystem] radial entry failed to open: {}", t.toString());
                }
            }, caption, night);
            return;
        }
        // Cleared before opening, so the new screen does not inherit this one as its parent.
        if (mc != null) mc.setScreen(null);
        try {
            AisysRadial.open(index);
        } catch (Throwable t) {
            // One panel failing to open must not leave the player with no screen at all.
            LOGGER.warn("[minesystem] radial entry failed to open: {}", t.toString());
        }
    }

    @Override
    public void onClose() {
        // Escape, or any other close: nothing is chosen, which is the documented way to cancel.
        resolve(-1);
    }
}
