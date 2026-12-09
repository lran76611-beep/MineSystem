package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.avatar.AisysPortrait;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.client.ui.AisysAffinityUi;
import com.minesystem.client.ui.AisysStoryUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionSlot;
import com.minesystem.state.CompanionSlots;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.io.File;
import java.util.Objects;

/** Common impression/story tabs, including an owner-validated non-mutating slot inspection mode. */
@OnlyIn(Dist.CLIENT)
public class AisysAffinityScreen extends AisysGuiScreen {
    public static final String PAGE = "screens/affinity.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private final File inspectDir;
    private final String inspectWorld, inspectSlot, inspectPersona;
    private String tab;
    private String selectedChapterId;
    private CompanionState renderedState;
    private boolean inspectionInvalid;

    public AisysAffinityScreen() { this("impression", null, null, null, null); }

    private AisysAffinityScreen(String tab, File dir, String world, String slot, String persona) {
        super(PAGE);
        this.tab = "story".equals(tab) ? "story" : "impression";
        inspectDir = dir;
        inspectWorld = world;
        inspectSlot = slot;
        inspectPersona = persona;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                AisysAffinityScreen::new, Component.translatable("minesystem.relationship.title.impression").getString()));
    }

    public static void openStory() {
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> new AisysAffinityScreen("story", null, null, null, null),
                Component.translatable("minesystem.relationship.title.story").getString()));
    }

    public static void openInspection(File dir, String world, String slot, String persona) {
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> new AisysAffinityScreen("impression", dir, world, slot, persona),
                Component.translatable("minesystem.relationship.title.impression").getString()));
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) {
            LOGGER.warn("[minesystem] relationship page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;
        AisysAffinityUi.localize(document);
        AisysStoryUi.localize(document);

        Element close = AisysAffinityUi.byId(document, "close");
        if (close != null) close.addEventListener("click", event -> { if (live(document)) onClose(); });

        CompanionContext context = AisysMod.companion();
        renderedState = resolveState(context);
        inspectionInvalid = inspectDir != null && renderedState == null;
        // The reference opens the story on the player-facing prologue intro.
        selectedChapterId = AisysStoryUi.INTRO_ID;

        Element impressionTab = AisysAffinityUi.byId(document, "tabImpression");
        Element storyTab = AisysAffinityUi.byId(document, "tabStory");
        if (impressionTab != null) impressionTab.addEventListener("click", event -> {
            if (live(document) && refreshBoundState(document, context)) switchTab(document, "impression", context);
        });
        if (storyTab != null) storyTab.addEventListener("click", event -> {
            if (live(document) && refreshBoundState(document, context)) switchTab(document, "story", context);
        });

        Element chapters = AisysStoryUi.byId(document, AisysStoryUi.CHAPTERS_ID);
        if (chapters != null) chapters.addEventListener("click", event -> {
            if (!live(document) || !"story".equals(tab) || !refreshBoundState(document, context)
                    || renderedState == null) return;
            String id = AisysStoryUi.clickedChapterId(event);
            if (!AisysStoryUi.selectable(renderedState, id)) return;
            selectedChapterId = id;
            render(document);
        });

        // "Next chapter" on the impression tab opens that chapter's page on the story tab.
        Element next = AisysAffinityUi.byId(document, AisysAffinityUi.NEXT_BOX_ID);
        if (next != null) next.addEventListener("click", event -> {
            if (!live(document) || !"impression".equals(tab) || !refreshBoundState(document, context)
                    || renderedState == null) return;
            String id = AisysStoryUi.clickedChapterId(event);
            if (!AisysStoryUi.chapterExists(renderedState, id)) return;
            selectedChapterId = id;
            render(document);
            switchTab(document, "story", context);
        });

        // Canvases cannot follow CSS variables; AisysPageTheme's own listener has already switched the
        // root class when this one runs, so a re-render repaints the stars and the chart in the new theme.
        Element theme = AisysAffinityUi.byId(document, "themeToggle");
        if (theme != null) theme.addEventListener("click", event -> { if (live(document)) render(document); });

        Element markRead = AisysStoryUi.byId(document, AisysStoryUi.READ_BUTTON_ID);
        if (markRead != null) markRead.addEventListener("click", event -> {
            if (!live(document) || !"story".equals(tab) || inspectDir != null
                    || !refreshBoundState(document, context) || selectedChapterId == null
                    || !isCurrentBoundState(context)
                    || !AisysStoryUi.canMarkRead(renderedState, selectedChapterId)) return;
            if (renderedState.recordReadChapter(renderedState.personaId(), selectedChapterId)) render(document);
        });

        render(document);
        switchTab(document, tab, context);
    }

    private CompanionState resolveState(CompanionContext context) {
        if (inspectDir == null) {
            if (context == null || context != AisysMod.companion() || !context.isActivated()
                    || !Objects.equals(context.boundWorldKey(), CompanionContext.worldKey())) return null;
            CompanionState activeState = context.state();
            CompanionSlots slots = context.slots();
            CompanionSlot active = slots == null ? null : slots.active();
            return activeState != null && active != null && activeState.worldDir().equals(active.dir())
                    ? activeState : null;
        }
        if (context == null || inspectWorld == null || inspectSlot == null || inspectPersona == null
                || !Objects.equals(context.boundWorldKey(), inspectWorld)
                || !Objects.equals(CompanionContext.worldKey(), inspectWorld)
                || !inspectSlot.equals(inspectDir.getName())) return null;
        CompanionSlots slots = context.slots();
        CompanionSlot slot = slots == null ? null : slots.find(inspectSlot);
        if (slot == null || !slot.dir().equals(inspectDir) || !inspectPersona.equals(slots.personaOf(slot))) return null;
        return CompanionState.loadReadOnly(inspectDir, inspectSlot, inspectPersona);
    }

    /** Refreshes only a read-only projection for inspection; live state is never rebound here. */
    private boolean refreshBoundState(Document document, CompanionContext context) {
        if (!live(document)) return false;
        if (inspectDir != null) {
            renderedState = resolveState(context);
            inspectionInvalid = renderedState == null;
            render(document);
            return !inspectionInvalid;
        }
        if (context == null || context != AisysMod.companion()
                || !Objects.equals(context.boundWorldKey(), CompanionContext.worldKey())
                || !context.isActivated()) {
            renderedState = null;
            render(document);
            return false;
        }
        renderedState = context.state();
        if (!isCurrentBoundState(context)) {
            renderedState = null;
            render(document);
            return false;
        }
        render(document);
        return true;
    }

    private boolean isCurrentBoundState(CompanionContext context) {
        if (inspectDir != null || context == null || context != AisysMod.companion()
                || !context.isActivated()
                || !Objects.equals(context.boundWorldKey(), CompanionContext.worldKey())
                || context.state() != renderedState) return false;
        CompanionSlots slots = context.slots();
        CompanionSlot active = slots == null ? null : slots.active();
        return active != null && renderedState.worldDir().equals(active.dir());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Document document = getLinkedDocument();
        if (live(document)) AisysAffinityUi.fitChart(document);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void render(Document document) {
        if (!live(document)) return;
        AisysAffinityUi.render(document, renderedState);
        renderWho(document);
        AisysStoryUi.render(document, renderedState, selectedChapterId);
        if (inspectionInvalid) {
            AuiDom.setText(AisysStoryUi.byId(document, AisysStoryUi.STATUS_ID),
                    Component.translatable("minesystem.relationship.inspection.invalid").getString());
        }
        updateReadButton(document, AisysMod.companion());
    }

    /** AUI can dispatch descendant hit tests after a panel is hidden; handlers are also tab-guarded. */
    private void switchTab(Document document, String next, CompanionContext context) {
        tab = "story".equals(next) ? "story" : "impression";
        AisysAffinityUi.setTab(document, "story".equals(tab));
        updateReadButton(document, context);
    }

    private void updateReadButton(Document document, CompanionContext context) {
        boolean enabled = "story".equals(tab) && inspectDir == null
                && AisysStoryUi.canMarkRead(renderedState, selectedChapterId)
                && isCurrentBoundState(context);
        AisysStoryUi.setReadEnabled(document, enabled);
    }

    /** Persona name, chibi avatar and slot for the header; the avatar texture is uploaded once per source. */
    private void renderWho(Document document) {
        Persona persona = renderedState == null ? null : PersonaRegistry.all().get(renderedState.personaId());
        String slotName = null;
        CompanionContext context = AisysMod.companion();
        CompanionSlots slots = context == null ? null : context.slots();
        if (renderedState != null && slots != null) {
            CompanionSlot slot = inspectDir != null ? slots.find(inspectSlot) : slots.active();
            if (slot != null && slot.dir().equals(renderedState.worldDir())) slotName = slot.name();
        }
        String source = null;
        double aspect = 0;
        if (persona != null) {
            try {
                source = AisysPortrait.avatarSrcFor(persona);
                aspect = source == null ? 0 : AisysPortrait.avatarAspect(persona);
            } catch (RuntimeException failure) {
                LOGGER.debug("[minesystem] relationship avatar unavailable for {}", persona.id, failure);
            }
        }
        AisysAffinityUi.setWho(document, persona, slotName, source, aspect);
    }

    private static boolean live(Document document) { return document != null && !document.isDisposed(); }
}
