package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysPersonaUi;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.minesystem.state.CompanionSlot;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/** Native step one: preview personas without changing the live runtime. */
@OnlyIn(Dist.CLIENT)
public class AisysPersonaScreen extends AisysGuiScreen {
    public static final String PAGE = "screens/personas.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static String nextSelectionId;

    private final List<Persona> personas = new ArrayList<>();
    private String selectedId;

    public AisysPersonaScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        var context = AisysMod.companion();
        if (context == null || !context.isActivated()) {
            // Before the link the persona is chosen on the terminal's first-link page.
            AisysFirstLinkScreen.open();
            return;
        }
        openAfterApiVerification();
    }

    /** Opens the chooser after the API gate has completed successfully. */
    public static void openAfterApiVerification() {
        nextSelectionId = null;
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                AisysPersonaScreen::new, net.minecraft.network.chat.Component.translatable("minesystem.personas.title").getString()));
    }

    /** Reopens step one on the persona just being inspected, without activating it. */
    public static void openForPersona(String id) {
        nextSelectionId = id;
        Minecraft.getInstance().execute(() -> com.minesystem.client.ui.AuiPageTransition.navigate(
                AisysPersonaScreen::new, net.minecraft.network.chat.Component.translatable("minesystem.personas.title").getString()));
    }

    @Override
    protected void init() {
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] persona page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;
        AisysPersonaUi.localize(document);
        personas.clear();
        personas.addAll(PersonaRegistry.all().values());
        if (personas.isEmpty()) {
            AisysPersonaUi.setError(document, "minesystem.personas.error.none");
            return;
        }

        String requested = nextSelectionId;
        nextSelectionId = null;
        if (!containsPersona(selectedId)) {
            if (containsPersona(requested)) selectedId = requested;
            else {
                String current = currentPersonaId();
                selectedId = containsPersona(current) ? current : personas.get(0).id;
            }
        }

        Element cards = AisysPersonaUi.byId(document, AisysPersonaUi.CARDS_ID);
        if (cards != null) {
            cards.addEventListener("click", event -> {
                if (document.isDisposed()) return;
                String id = clickedPersonaId(event);
                if (!containsPersona(id)) return;
                selectedId = id;
                AisysPersonaUi.select(document, personas, selectedId);
            });
            cards.addEventListener("dblclick", event -> {
                if (document.isDisposed()) return;
                String id = clickedPersonaId(event);
                if (!containsPersona(id)) return;
                selectedId = id;
                AisysSavesScreen.openForPersona(id);
            });
        }
        Element confirm = AisysPersonaUi.byId(document, "confirm");
        if (confirm != null) confirm.addEventListener("click", event -> {
            if (!document.isDisposed() && containsPersona(selectedId))
                AisysSavesScreen.openForPersona(selectedId);
        });
        Element close = AisysPersonaUi.byId(document, "close");
        if (close != null) close.addEventListener("click", event -> {
            if (!document.isDisposed()) onClose();
        });
        render(document);
    }

    private boolean containsPersona(String id) {
        return id != null && personas.stream().anyMatch(persona -> persona != null && id.equals(persona.id));
    }

    private void render(Document document) {
        AisysPersonaUi.render(document, personas, selectedId, currentPersonaId());
    }

    /** Only a live activated slot gets the current badge; previewing never changes it. */
    private static String currentPersonaId() {
        var context = AisysMod.companion();
        if (context == null || !context.isActivated() || context.slots() == null) return "";
        CompanionSlot active = context.slots().active();
        return active == null ? "" : context.slots().personaOf(active);
    }

    private static String clickedPersonaId(com.sighs.apricityui.event.Event event) {
        if (event == null || !(event.target instanceof Element element)) return null;
        Element current = element;
        for (int depth = 0; depth < 5 && current != null; depth++, current = current.parentElement) {
            if (current.hasAttribute("data-id")) {
                String id = current.getAttribute("data-id");
                return id == null || id.isBlank() ? null : id;
            }
        }
        return null;
    }
}
