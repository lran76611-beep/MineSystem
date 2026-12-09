package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysSavesUi;
import com.minesystem.client.ui.PublicPersonaText;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionContext;
import com.minesystem.state.CompanionSlot;
import com.minesystem.state.CompanionSlots;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;

/** Step two: inspect or create this persona's world slots, then explicitly enter one. */
@OnlyIn(Dist.CLIENT)
public class AisysSavesScreen extends AisysGuiScreen {
    public static final String PAGE = "screens/saves.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static String personaId = "observer";

    private CompanionSlot selected;
    private String deleteArmedId;
    private long deleteArmExpiresAt;
    private String nameDraft;
    private String nameDraftSlotId;
    private String newNameDraft = "";
    private String deleteArmedWorldKey;
    private String nameDraftWorldKey;
    private String newNameDraftWorldKey;
    private boolean nameComposing;
    private boolean newNameComposing;

    public AisysSavesScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void openForPersona(String id) {
        personaId = id == null || id.isBlank() ? "observer" : id;
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> new AisysSavesScreen(), net.minecraft.network.chat.Component.translatable("minesystem.saves.title").getString()));
    }

    public static void reopen() {
        CompanionContext context = AisysMod.companion();
        CompanionSlots slots = context == null ? null : context.slots();
        String currentOwner = slots == null ? null : slots.personaOf(slots.active());
        personaId = currentOwner == null ? "observer" : currentOwner;
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                () -> new AisysSavesScreen(), net.minecraft.network.chat.Component.translatable("minesystem.saves.title").getString()));
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null) { LOGGER.warn("[minesystem] saves page missing: {}", PAGE); return; }
        if (!markDocumentInitialized(document)) return;
        AisysSavesUi.localize(document);
        Element close = AisysSavesUi.byId(document, "close");
        if (close != null) close.addEventListener("click", event -> {
            if (!document.isDisposed()) onClose();
        });
        CompanionContext context = AisysMod.companion();
        CompanionSlots slots = context == null ? null : context.slots();
        if (context == null || slots == null) {
            AisysSavesUi.setError(document, "minesystem.saves.error.unbound");
            return;
        }
        String boundWorldKey = slots.worldKey();
        if (!java.util.Objects.equals(boundWorldKey, context.boundWorldKey())
                || !java.util.Objects.equals(boundWorldKey, CompanionContext.worldKey())) {
            AisysSavesUi.setError(document, "minesystem.saves.error.worldChanged");
            return;
        }
        if (nameDraftWorldKey != null && !java.util.Objects.equals(nameDraftWorldKey, boundWorldKey)) {
            nameDraft = null;
            nameDraftSlotId = null;
            nameDraftWorldKey = null;
        }
        if (newNameDraftWorldKey != null && !java.util.Objects.equals(newNameDraftWorldKey, boundWorldKey)) {
            newNameDraft = "";
            newNameDraftWorldKey = null;
        }
        if (deleteArmedId != null && !java.util.Objects.equals(deleteArmedWorldKey, boundWorldKey))
            disarmDelete(document);
        nameComposing = false;
        newNameComposing = false;
        Persona persona = PersonaRegistry.all().get(personaId);
        if (persona == null) {
            AisysSavesUi.setError(document, "minesystem.personas.error.none");
            return;
        }
        AisysSavesUi.setPersona(document, persona);
        List<CompanionSlot> mine = slots.slotsFor(personaId);
        AisysSavesUi.setPersonaNote(document, PublicPersonaText.name(persona));
        if (selected == null || !mine.contains(selected)) selected = slots.initialSelectionFor(personaId);

        Element list = AisysSavesUi.byId(document, AisysSavesUi.SLOTS_ID);
        if (list != null) list.addEventListener("click", event -> {
            if (!bindingCurrent(document, context, slots, boundWorldKey)) return;
            CompanionSlot clicked = slots.find(clickedSlotId(event));
            if (clicked == null || !mineFor(slots, clicked)) return;
            selected = clicked;
            nameDraft = null;
            nameDraftSlotId = clicked.id();
            nameDraftWorldKey = null;
            disarmDelete(document);
            showSelection(document, context, slots, persona);
        });

        Element newName = AisysSavesUi.byId(document, AisysSavesUi.NEW_NAME_ID);
        if (newName != null) {
            AisysSavesUi.setNewNameDraft(document, newNameDraft);
            newName.addEventListener("input", event -> {
                newNameDraft = newName.getValue() == null ? "" : newName.getValue();
                newNameDraftWorldKey = boundWorldKey;
            });
            newName.addEventListener("compositionstart", event -> newNameComposing = true);
            newName.addEventListener("compositionend", event -> newNameComposing = false);
            newName.addEventListener("keydown", event -> {
                if (!(event instanceof com.sighs.apricityui.event.KeyEvent key) || newNameComposing
                        || !"Enter".equals(key.key) || !bindingCurrent(document, context, slots, boundWorldKey)) return;
                createSlot(document, context, slots, persona);
            });
        }
        Element create = AisysSavesUi.byId(document, "create");
        if (create != null) create.addEventListener("click", event -> {
            if (bindingCurrent(document, context, slots, boundWorldKey)) createSlot(document, context, slots, persona);
        });

        Element enter = AisysSavesUi.byId(document, "activate");
        if (enter != null) enter.addEventListener("click", event -> {
            // The slot in use shows "当前存档" and is off; a click on it must not reload it.
            if (enter.hasAttribute("disabled")) return;
            if (!bindingCurrent(document, context, slots, boundWorldKey)) return;
            if (requireSelection(document, slots)) enter(document, context, slots, selected, boundWorldKey, persona);
        });
        Element name = AisysSavesUi.byId(document, AisysSavesUi.NAME_ID);
        if (name != null) {
            if (selected != null && selected.id().equals(nameDraftSlotId) && nameDraft != null)
                AisysSavesUi.setNameDraft(document, nameDraft);
            name.addEventListener("input", event -> {
                if (selected != null) {
                    nameDraftSlotId = selected.id();
                    nameDraft = name.getValue() == null ? "" : name.getValue();
                    nameDraftWorldKey = boundWorldKey;
                }
            });
            name.addEventListener("compositionstart", event -> nameComposing = true);
            name.addEventListener("compositionend", event -> nameComposing = false);
            name.addEventListener("keydown", event -> {
                if (!(event instanceof com.sighs.apricityui.event.KeyEvent key) || nameComposing
                        || !bindingCurrent(document, context, slots, boundWorldKey)) return;
                if ("Enter".equals(key.key)) commitRename(document, context, slots, boundWorldKey, persona);
                else if ("Escape".equals(key.key)) {
                    nameDraft = null;
                    nameDraftWorldKey = null;
                    AisysSavesUi.setNameDraft(document, selected == null ? "" : selected.name());
                }
            });
            name.addEventListener("blur", event -> {
                if (!bindingCurrent(document, context, slots, boundWorldKey)) return;
                if (!nameComposing) commitRename(document, context, slots, boundWorldKey, persona);
            });
        }

        Element remove = AisysSavesUi.byId(document, "remove");
        if (remove != null) remove.addEventListener("click", event -> {
            if (!bindingCurrent(document, context, slots, boundWorldKey) || !requireSelection(document, slots)) return;
            if (isProtected(slots, selected)) {
                disarmDelete(document);
                AisysSavesUi.setStatus(document, slots.all().size() <= 1
                        ? "minesystem.saves.status.lastSlot" : "minesystem.saves.status.currentProtected");
                return;
            }
            long now = System.currentTimeMillis();
            if (!selected.id().equals(deleteArmedId) || now > deleteArmExpiresAt
                    || !java.util.Objects.equals(boundWorldKey, deleteArmedWorldKey)) {
                deleteArmedId = selected.id();
                deleteArmedWorldKey = boundWorldKey;
                deleteArmExpiresAt = now + 4000L;
                AisysSavesUi.setDeleteArmed(document, true);
                AisysSavesUi.setStatus(document, "minesystem.saves.status.confirmDelete", selected.name());
                return;
            }
            String doomed = selected.id();
            disarmDelete(document);
            if (!slots.remove(doomed)) {
                AisysSavesUi.setStatus(document, "minesystem.saves.status.removeFailed");
                showSelection(document, context, slots, persona);
                return;
            }
            selected = null;
            nameDraft = null;
            nameDraftSlotId = null;
            nameDraftWorldKey = null;
            showSelection(document, context, slots, persona);
            AisysSavesUi.setStatus(document, "minesystem.saves.status.removed");
        });

        Element impression = AisysSavesUi.byId(document, "impression");
        Element miniImpression = AisysSavesUi.byId(document, "impressionMini");
        if (impression != null) impression.addEventListener("click", event -> inspect(document, context, slots, boundWorldKey));
        if (miniImpression != null) miniImpression.addEventListener("click", event -> inspect(document, context, slots, boundWorldKey));
        Element back = AisysSavesUi.byId(document, "back");
        if (back != null) back.addEventListener("click", event -> {
            if (bindingCurrent(document, context, slots, boundWorldKey)) AisysPersonaScreen.openForPersona(personaId);
        });
        Element change = AisysSavesUi.byId(document, "changePersona");
        if (change != null) change.addEventListener("click", event -> {
            if (bindingCurrent(document, context, slots, boundWorldKey)) AisysPersonaScreen.openForPersona(personaId);
        });

        showSelection(document, context, slots, persona);
        AisysSavesUi.setStatus(document, selected == null
                ? "minesystem.saves.status.noSlots" : "minesystem.saves.status.ready");
    }

    private void createSlot(Document document, CompanionContext context, CompanionSlots slots, Persona persona) {
        if (!bindingCurrent(document, context, slots, slots.worldKey())) return;
        String requested = AisysSavesUi.readNewName(document);
        CompanionSlot made = slots.create(requested, personaId);
        if (made == null) {
            AisysSavesUi.setError(document, "minesystem.saves.error.createFailed");
            return;
        }
        newNameDraft = "";
        newNameDraftWorldKey = null;
        AisysSavesUi.clearNewName(document);
        selected = made;
        nameDraft = null;
        nameDraftWorldKey = null;
        nameDraftSlotId = made.id();
        disarmDelete(document);
        showSelection(document, context, slots, persona);
        AisysSavesUi.setStatus(document, "minesystem.saves.status.created", made.name());
    }

    private void commitRename(Document document, CompanionContext context, CompanionSlots slots,
                              String worldKey, Persona persona) {
        if (!bindingCurrent(document, context, slots, worldKey) || !requireSelection(document, slots)) return;
        if (!mineFor(slots, selected)) {
            AisysSavesUi.setError(document, "minesystem.saves.error.worldChanged");
            return;
        }
        String value = AisysSavesUi.readName(document);
        if (value.isBlank()) {
            AisysSavesUi.setNameDraft(document, selected.name());
            nameDraft = null;
            nameDraftWorldKey = null;
            AisysSavesUi.setError(document, "minesystem.saves.error.emptyName");
            return;
        }
        if (value.equals(selected.name())) { nameDraft = null; nameDraftWorldKey = null; return; }
        String slotId = selected.id();
        if (slots.rename(slotId, value)) {
            nameDraft = null;
            nameDraftWorldKey = null;
            nameDraftSlotId = slotId;
            AisysSavesUi.clearError(document);
            showSelection(document, context, slots, persona);
            AisysSavesUi.setStatus(document, "minesystem.saves.status.renamed", selected.name());
        } else AisysSavesUi.setError(document, "minesystem.saves.error.renameFailed");
    }

    private void inspect(Document document, CompanionContext context, CompanionSlots slots, String worldKey) {
        if (!bindingCurrent(document, context, slots, worldKey) || !requireSelection(document, slots)) return;
        if (!mineFor(slots, selected)) return;
        AisysAffinityScreen.openInspection(selected.dir(), worldKey, selected.id(), personaId);
    }

    private static boolean mineFor(CompanionSlots slots, CompanionSlot slot) {
        return slot != null && personaId.equals(slots.personaOf(slot));
    }
    private static boolean isProtected(CompanionSlots slots, CompanionSlot slot) {
        return slot == null || slots.all().size() <= 1 || slots.active() != null
                && slot.id().equals(slots.active().id());
    }

    private boolean bindingCurrent(Document document, CompanionContext context,
                                   CompanionSlots slots, String worldKey) {
        if (document == null || document.isDisposed()) return false;
        if (AisysMod.companion() == context && context.slots() == slots
                && java.util.Objects.equals(worldKey, slots.worldKey())
                && java.util.Objects.equals(worldKey, context.boundWorldKey())
                && java.util.Objects.equals(worldKey, CompanionContext.worldKey())) return true;
        AisysSavesUi.setError(document, "minesystem.saves.error.worldChanged");
        return false;
    }

    /** Explicit guarded entry is the sole action that binds/switches the active runtime. */
    private void enter(Document document, CompanionContext context, CompanionSlots slots,
                       CompanionSlot slot, String worldKey, Persona persona) {
        if (!bindingCurrent(document, context, slots, worldKey) || slot == null
                || !mineFor(slots, slot) || !context.activate(slot.id())) {
            AisysSavesUi.setStatus(document, "minesystem.saves.status.enterFailed");
            return;
        }
        CompanionSlot nowActive = slots.active();
        if (!bindingCurrent(document, context, slots, worldKey) || !context.isActivated()
                || nowActive == null || !slot.id().equals(nowActive.id())) {
            AisysSavesUi.setStatus(document, "minesystem.saves.status.enterFailed");
            return;
        }
        if (!slots.markEntered(slot.id(), System.currentTimeMillis()))
            LOGGER.warn("[minesystem] successful enter timestamp was not persisted for slot {}", slot.id());
        rebindRuntime(context);
        showSelection(document, context, slots, persona);
        AisysSavesUi.setStatus(document, "minesystem.saves.status.entered", slot.name());
    }

    private void showSelection(Document document, CompanionContext context, CompanionSlots slots, Persona persona) {
        List<CompanionSlot> mine = slots.slotsFor(personaId);
        if (selected == null || !mine.contains(selected)) selected = slots.initialSelectionFor(personaId);
        CompanionSlot active = slots.active();
        String activeId = active == null ? "" : active.id();
        AisysSavesUi.renderList(document, mine, selected == null ? "" : selected.id(), activeId);
        if (selected == null) {
            AisysSavesUi.showSlot(document, null, persona, null, null, null, false, true);
            AisysSavesUi.setStatus(document, "minesystem.saves.status.noSlots");
            return;
        }
        if (!selected.id().equals(nameDraftSlotId)) {
            nameDraft = null;
            nameDraftSlotId = selected.id();
            nameDraftWorldKey = null;
        }
        CompanionState readonly = CompanionState.loadReadOnly(selected.dir(), selected.id(), personaId);
        CompanionState.InspectionStats stats = readonly == null ? null
                : CompanionState.inspectionStatsReadOnly(selected.dir());
        Integer ongoing = readonly == null ? null : CompanionState.ongoingTasksReadOnly(selected.dir());
        AisysSavesUi.showSlot(document, selected, persona, readonly, stats, ongoing,
                selected.id().equals(activeId), isProtected(slots, selected));
        if (nameDraft != null && selected.id().equals(nameDraftSlotId)) AisysSavesUi.setNameDraft(document, nameDraft);
        AisysSavesUi.clearError(document);
    }

    private boolean requireSelection(Document document, CompanionSlots slots) {
        if (selected != null && mineFor(slots, selected)) return true;
        AisysSavesUi.setStatus(document, "minesystem.saves.status.pickFirst");
        return false;
    }
    private void disarmDelete(Document document) {
        if (deleteArmedId != null) AisysSavesUi.setDeleteArmed(document, false);
        deleteArmedId = null;
        deleteArmedWorldKey = null;
        deleteArmExpiresAt = 0L;
    }
    private void rebindRuntime(CompanionContext context) {
        AisysMod.bindChatStore(context.chatStore());
        com.minesystem.avatar.HudAvatar hud = AisysMod.getHudAvatar();
        if (hud != null) hud.refresh();
        com.minesystem.client.ui.AisysPortraitStage.invalidatePlan();
        com.minesystem.avatar.AisysPortrait.invalidateChooser();
    }

    private static String clickedSlotId(com.sighs.apricityui.event.Event event) {
        if (event == null || !(event.target instanceof Element element)) return null;
        Element current = element;
        for (int depth = 0; depth < 4 && current != null; depth++, current = current.parentElement)
            if (current.hasAttribute("data-id")) return current.getAttribute("data-id");
        return null;
    }
}
