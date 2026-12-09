package com.minesystem.client;

import com.minesystem.client.ui.AisysCardsUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/** Hosts cards.html for browsing, searching, asking, sharing, and pruning knowledge cards. */
@OnlyIn(Dist.CLIENT)
public class AisysCardsScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/cards.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    /** How long a card has to stay selected before it counts as read, so paging past one does not. */
    static final long READ_DWELL_MS = 1000L;

    /** Reopen the chat page on close: set when the page was opened from a card in the transcript. */
    private final boolean returnToChat;
    private final CardReadDwell readDwell = new CardReadDwell();
    /** Set from the card store's listener (any thread); the page repaints on its next tick. */
    private volatile boolean libraryChanged;
    private final java.util.function.Consumer<CardStore.Change> libraryListener = change -> libraryChanged = true;

    /** Where this visit came from and whether it opens on unread cards only; applied in init. */
    private final String origin;
    private final boolean unreadOnly;

    public AisysCardsScreen() {
        this(false, null, false);
    }

    /**
     * @param returnToChat reopen the chat page on close (opened from a card in the transcript)
     * @param origin shown above the card as "来自：…", or null
     * @param unreadOnly open on the unread filter (the HUD's "view all")
     */
    public AisysCardsScreen(boolean returnToChat, String origin, boolean unreadOnly) {
        super(PAGE);
        this.returnToChat = returnToChat;
        this.origin = origin;
        this.unreadOnly = unreadOnly;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    /**
     * Whether the selected card has now been on screen long enough to count as read.
     * Pure, so the rule is checkable without a client.
     */
    public static boolean dwellComplete(String selected, String dwellCardId, long dwellSince, long now) {
        return selected != null && selected.equals(dwellCardId) && now - dwellSince >= READ_DWELL_MS;
    }

    @Override
    protected void init() {
        if (isDocumentInitialized(getLinkedDocument())) {
            super.init();
            return;
        }
        super.init();
        readDwell.reset();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] cards page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;

        Element title = AuiDom.byId(document, AisysCardsUi.TITLE_ID);
        if (title != null) title.setTextContent(Component.translatable("minesystem.cards.title").getString());

        AisysCardsUi.setActions(new AisysCardsUi.Actions() {
            @Override
            public boolean ask(KnowledgeCard card) {
                return isSelected(card) && AisysPanels.ask(AisysCardsUi.askQuestion(card));
            }

            @Override
            public boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
                return isSelected(card) && ClientCardSharing.share(card, completion);
            }

            @Override
            public boolean delete(String cardId) {
                return cardId != null && cardId.equals(AisysCardsUi.selected())
                        && CardStore.get(cardId) != null && CardStore.delete(cardId);
            }
        });
        AisysCardsUi.bindControls(document);

        Element close = AuiDom.byId(document, AisysCardsUi.CLOSE_ID);
        if (close != null) {
            // A round "×" like every other page; the word stays as its accessible label.
            close.setTextContent("×");
            close.setAttribute("aria-label", Component.translatable("minesystem.cards.close").getString());
            close.addEventListener("click", event -> onClose());
        }

        // Applied here rather than by the caller: the screen being replaced resets the visit state
        // in its removed(), which runs after the caller but before this init.
        AisysCardsUi.setOrigin(origin);
        AisysCardsUi.setUnreadOnly(unreadOnly);
        AisysCardsUi.onRepaint(this::render);
        CardStore.addListener(libraryListener);
        render();
    }

    @Override
    public void onClose() {
        if (returnToChat && minecraft != null) {
            // Back to the conversation the card was opened from, not straight to the game.
            com.minesystem.client.ui.AuiPageTransition.navigateAction(
                    () -> minecraft.setScreen(new AisysChatScreen()), "");
            return;
        }
        super.onClose();
    }

    /** Revalidates identity against the live library immediately before an action. */
    private static boolean isSelected(KnowledgeCard card) {
        return card != null && card.id != null && card.id.equals(AisysCardsUi.selected())
                && CardStore.get(card.id) != null;
    }

    /** Redraws both panes from the store. */
    private void render() {
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        try {
            AisysCardsUi.render(document, AisysCardsUi.query());
        } catch (Exception e) {
            LOGGER.error("[minesystem] failed to render cards", e);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Document document = getLinkedDocument();
        if (document != null && !document.isDisposed()) {
            AisysCardsUi.advanceDetailReveal(document, System.nanoTime() / 1_000_000L);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        Element detail = AuiDom.byId(document, AisysCardsUi.DETAIL_ID);
        if (minecraft != null && minecraft.screen == this && document != null && !document.isDisposed()
                && detail != null) {
            String id = detail.getAttribute("data-card-id");
            String revision = detail.getAttribute("data-card-revision");
            try {
                readDwell.observe(id == null || id.isEmpty() ? null : id,
                        Long.parseLong(revision == null ? "0" : revision), System.nanoTime() / 1_000_000L);
            } catch (NumberFormatException invalidRevision) {
                readDwell.reset();
            }
        } else {
            readDwell.reset();
        }
    }

    @Override
    public void tick() {
        super.tick();
        long now = System.currentTimeMillis();
        AisysCardsUi.tickDeleteConfirmation(now);
        // Refresh first; only a revision actually drawn for a full dwell may be acknowledged.
        if (libraryChanged) {
            libraryChanged = false;
            render();
        }
        Document document = getLinkedDocument();
        if (minecraft == null || minecraft.screen != this || document == null || document.isDisposed()) {
            readDwell.reset();
            return;
        }
        synchronized (CardStore.class) {
            String selected = AisysCardsUi.selected();
            KnowledgeCard card = CardStore.get(selected);
            if (card != null && readDwell.ready(selected, CardStore.activityAt(card),
                    System.nanoTime() / 1_000_000L)) {
                CardStore.markRead(selected);
                // A failed durable write may retry, but only after another full displayed dwell.
                readDwell.reset();
            }
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            boolean clearedByInput = AisysCardsUi.consumeEscapeClear();
            Document document = getLinkedDocument();
            Element search = AuiDom.byId(document, AisysCardsUi.SEARCH_ID);
            if (clearedByInput) return true;
            if (document != null && search != null && document.getFocusedElement() == search) {
                if (AisysCardsUi.isSearchComposing()) return true;
                String value = search.getValue();
                if (value != null && !value.isEmpty()) {
                    AisysCardsUi.clearSearch(search);
                    return true;
                }
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void removed() {
        readDwell.reset();
        CardStore.removeListener(libraryListener);
        AisysCardsUi.resetVisit();
        AisysCardsUi.stopDetailReveal(getLinkedDocument());
        AisysCardsUi.resetActions();
        AisysCardsUi.onRepaint(null);
        super.removed();
    }
}
