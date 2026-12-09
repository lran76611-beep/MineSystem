package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.avatar.HudAvatar;
import com.minesystem.avatar.HudPalette;
import com.minesystem.chat.ChatStore;
import com.minesystem.chat.TranscriptPlan;
import com.minesystem.chat.reference.ChatReference;
import com.minesystem.client.reference.ReferenceCatalog;
import com.minesystem.client.ui.AisysChatUi;
import com.minesystem.client.ui.AisysPageScale;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.AuiMotion;
import com.minesystem.client.ui.ChatReferenceUi;
import com.minesystem.client.ui.ExpressionTagStream;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Typing into the HUD's floating message box (design: docs/DESIGN_HUD_COMPOSER.html).
 *
 * <p>The overlay never takes keyboard input - its page keeps pointer events off and the hold-for-mouse
 * screen only frees the cursor - so clicking the box opens this non-pausing, background-free page, which
 * draws a real text field in the same place. It shares the chat page's draft and reference draft
 * ({@link ChatDrafts}, {@code ReferenceDrafts}) and its reference picker ({@link ChatReferenceUi}), and
 * sends through the same {@link AgentLoop#sendReferencedMessage}; the reply then plays on the HUD.
 *
 * <p>Enter sends and closes; Shift+Enter keeps a line break; Escape first closes the picker, then the
 * page; a click outside the box closes it without reaching the world. Up and Down recall the last messages
 * sent from here while the field is empty or showing one of them.
 */
@OnlyIn(Dist.CLIENT)
public final class HudComposeScreen extends ApricityScreen {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final String PAGE = "screens/compose.html";
    static final String WRAP_ID = "composeWrap";
    static final String HISTORY_ID = "composeHistory";
    static final String SEND_ID = "composeSend";
    static final String HINT_ID = "composeHint";
    static final String STATUS_ID = "composeStatus";
    private static java.util.function.Consumer<String> cardHandler = id -> AisysPanels.card(
            id, Component.translatable("minesystem.cards.origin.quickChat").getString(), false);

    static void setCardHandlerForTests(java.util.function.Consumer<String> handler) {
        cardHandler = handler == null
                ? id -> AisysPanels.card(id, Component.translatable("minesystem.cards.origin.quickChat").getString(), false)
                : handler;
    }
    static final int HISTORY_LIMIT = 20;
    static final int HISTORY_EPOCH_LIMIT = 4;
    private static final int INITIAL_HISTORY_MIN_ENTRIES = 8;
    private static final int MAX_AUTO_FILL_PAGES = 3;
    /** Recall history is private to the conversation and history epoch that produced it. */
    private static final Map<Object, Map<Long, List<String>>> HISTORY = new java.util.WeakHashMap<>();

    private final boolean openReferences;
    private ChatStore conversation;
    private long epoch;
    private ChatReferenceUi referenceUi;
    private int recall = -1;
    /** Lines the field grows to before it scrolls. */
    static final int MAX_LINES = 4;
    /** The field's font size in page px (set by place), and what it was last sized for. */
    private double fontPx = 9.0;
    private String fittedValue;
    private double fittedWidth;
    private double fittedFont = Double.NaN;
    private double placedViewportWidth = Double.NaN;
    private double placedViewportHeight = Double.NaN;
    private boolean closed;
    private boolean hudNotified;
    private boolean initialFocusArmed;
    private long historyBeforeOffset;
    private boolean historyHasOlder;
    private boolean loadingOlderHistory;
    private boolean hasHistoryRows;
    private boolean pendingSnapToBottom;
    private boolean lastReferenceOpen;
    private Document initializedDocument;
    private final AuiMotion motion = new AuiMotion(new AuiMotion.Profile(160L, 0.0f, 1.0f, 0L, 0.0f, 1.0f));

    public HudComposeScreen(boolean openReferences) {
        super(PAGE);
        this.openReferences = openReferences;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    @Override
    protected void init() {
        Document existing = getLinkedDocument();
        if (existing != null && !existing.isDisposed() && existing == initializedDocument) {
            super.init();
            refreshLayoutAfterResize(getLinkedDocument());
            return;
        }
        saveDraft();
        closed = false;
        hudNotified = false;
        initialFocusArmed = !openReferences;
        historyBeforeOffset = 0L;
        historyHasOlder = false;
        loadingOlderHistory = false;
        hasHistoryRows = false;
        pendingSnapToBottom = false;
        lastReferenceOpen = openReferences;
        placedViewportWidth = Double.NaN;
        placedViewportHeight = Double.NaN;
        motion.startOpen();
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] compose page missing: {}", PAGE);
            return;
        }
        initializedDocument = document;
        if (minecraft != null && minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(document, window.getGuiScale(), window.getWidth(), window.getHeight());
        }
        try (Document.ContextScope ignored = Document.withContext(document)) {
            AisysPageTheme.install(document);
            applyThemeStyles(document);
            conversation = AisysMod.getChatStore();
            epoch = conversation == null ? -1L : conversation.historyEpoch();
            ChatStore bound = conversation;
            long boundEpoch = epoch;
            referenceUi = new ChatReferenceUi(document, bound, boundEpoch,
                    () -> currentBinding(document));
            localize(document);
            place(document);
            loadInitialHistory(document);
            markVisibleAsRead();
            bindHistoryWheel(document);
            bindHistoryCardClicks(document);
            bindOutsideClick(document, () -> {
                if (closed || getLinkedDocument() != document) return;
                HudAvatar hud = HudAvatar.instance();
                String hudAction = hud == null ? null : hud.handleQuickChatClick();
                if (hudAction == null) {
                    onClose();
                } else if (HudAvatar.isCardAction(hudAction)) {
                    onClose();
                    hud.openCardTarget(hudAction);
                }
            });
            bindEscapeKey(document, () -> {
                if (!closed && getLinkedDocument() == document) handleEscape();
            });
            if (document.documentElement != null) {
                document.documentElement.addEventListener("mousedown", event -> {
                    if (!initialFocusArmed) return;
                    Element target = event.target instanceof Element el ? el : null;
                    Element inputEl = document.getElementById(AisysChatUi.INPUT_ID);
                    for (Element node = target; node != null; node = node.parentElement) {
                        if (node == inputEl) return;
                    }
                    initialFocusArmed = false;
                });
            }

            Element input = document.getElementById(AisysChatUi.INPUT_ID);
            if (input != null) {
                AuiDom.setControlValue(input, ChatDrafts.recall(conversation));
                input.addEventListener("keydown", event -> {
                    if (!(event instanceof com.sighs.apricityui.event.KeyEvent key)) return;
                    if (!currentBinding(document)) return;
                    if ("Enter".equals(key.key)) {
                        if (!key.shiftKey) {
                            event.preventDefault();
                            submit();
                        }
                    } else if ("ArrowUp".equals(key.key) || "ArrowDown".equals(key.key)) {
                        recallHistory(input, "ArrowUp".equals(key.key));
                    }
                });
                // Preserve existing multiline drafts: flattening after a later edit destroys Shift+Enter lines.
                input.addEventListener("input", event -> {
                    if (!currentBinding(document)) return;
                    initialFocusArmed = false;
                    String value = input.getValue() == null ? "" : input.getValue();
                    ChatDrafts.remember(conversation, value);
                });
            }
            Element send = document.getElementById(SEND_ID);
            if (send != null) send.addEventListener("click", event -> {
                event.preventDefault();
                if (!currentBinding(document)) return;
                submit();
            });
            if (openReferences && referenceUi != null) {
                referenceUi.open();
                updateHistoryVisibility(document);
            } else if (input != null) {
                input.focus();
            }
        }
    }

    private void localize(Document document) {
        Element input = document.getElementById(AisysChatUi.INPUT_ID);
        if (input != null) input.setPlaceholder(Component.translatable("minesystem.hud.compose.placeholder",
                speakerName()).getString());
        AuiDom.setText(document.getElementById(SEND_ID), Component.translatable("minesystem.hud.compose.send").getString());
        AuiDom.setText(document.getElementById(HINT_ID), Component.translatable("minesystem.hud.compose.keys").getString());
    }

    /** Paints Amber Companion Slate Day/Night styles inline so external sheet quirks cannot override them. */
    static void applyThemeStyles(Document document) {
        if (document == null || document.isDisposed()) return;
        boolean night = AisysPageTheme.isNight(document);
        HudPalette pal = HudPalette.forTheme(night);

        Element composer = document.getElementById("composer");
        if (composer != null) {
            composer.setInlineStyleProperty("border-radius", "12px");
            composer.setInlineStyleProperty("padding", "0.48em 0.65em 0.48em 0.55em");
            composer.setInlineStyleProperty("background", night
                    ? "linear-gradient(180deg, rgba(36, 42, 60, 0.96) 0%, rgba(24, 28, 46, 0.94) 100%)"
                    : "linear-gradient(180deg, rgba(254, 251, 246, 0.98) 0%, rgba(245, 239, 228, 0.96) 100%)");
            composer.setInlineStyleProperty("border", night
                    ? "1px solid rgba(232, 182, 90, 0.56)"
                    : "1px solid rgba(196, 138, 36, 0.54)");
            composer.setInlineStyleProperty("box-shadow", night
                    ? "0 12px 30px rgba(0, 0, 0, 0.42), 0 0 10px rgba(232, 182, 90, 0.22)"
                    : "0 12px 28px rgba(45, 36, 22, 0.16), 0 0 8px rgba(196, 138, 36, 0.18)");
            AuiDom.touch(composer);
        }

        Element add = document.getElementById(ChatReferenceUi.ADD);
        if (add != null) {
            add.setInlineStyleProperty("border-radius", "8px");
            add.setInlineStyleProperty("background", night ? "rgba(232, 182, 90, 0.12)" : "rgba(196, 138, 36, 0.12)");
            add.setInlineStyleProperty("border", night ? "1px solid rgba(232, 182, 90, 0.36)" : "1px solid rgba(196, 138, 36, 0.36)");
            add.setInlineStyleProperty("color", night ? "#F2D16B" : "#9A681C");
            AuiDom.touch(add);
        }

        Element send = document.getElementById(SEND_ID);
        if (send != null) {
            send.setInlineStyleProperty("border-radius", "8px");
            send.setInlineStyleProperty("background", night
                    ? "linear-gradient(180deg, #F0C46C 0%, #D9A441 100%)"
                    : "linear-gradient(180deg, #D9A03B 0%, #B87D1E 100%)");
            send.setInlineStyleProperty("color", night ? "#2F2B33" : "#FCFBFA");
            send.setInlineStyleProperty("border", night ? "1px solid rgba(242, 209, 107, 0.72)" : "1px solid rgba(154, 104, 28, 0.68)");
            AuiDom.touch(send);
        }

        Element input = document.getElementById(AisysChatUi.INPUT_ID);
        if (input != null) {
            input.setInlineStyleProperty("color", pal.ink);
            input.setInlineStyleProperty("background", "transparent");
            input.setInlineStyleProperty("padding", "2px 2px 2px 3px");
            input.setInlineStyleProperty("cursor", "text");
            AuiDom.touch(input);
        }

        Element hint = document.getElementById(HINT_ID);
        if (hint != null) {
            hint.setInlineStyleProperty("color", pal.inkSoft);
            AuiDom.touch(hint);
        }

        Element history = document.getElementById(HISTORY_ID);
        if (history != null) {
            history.setInlineStyleProperty("background", night
                    ? "rgba(16, 20, 32, 0.78)"
                    : "rgba(252, 249, 242, 0.88)");
            history.setInlineStyleProperty("border", night
                    ? "1px solid rgba(232, 182, 90, 0.22)"
                    : "1px solid rgba(196, 138, 36, 0.24)");
            AuiDom.touch(history);
        }
    }

    private static String speakerName() {
        // As the HUD names her: codename first, then name.
        try {
            var state = AisysMod.companion() == null ? null : AisysMod.companion().state();
            var persona = state == null ? null : com.minesystem.persona.PersonaRegistry.get(state.personaId());
            if (persona != null && persona.codename != null && !persona.codename.isBlank()) return persona.codename;
            if (persona != null && persona.name != null && !persona.name.isBlank()) return persona.name;
        } catch (RuntimeException | LinkageError unavailable) {
            // Naming is cosmetic.
        }
        return Component.translatable("minesystem.hud.compose.someone").getString();
    }

    /** Positions the quick-chat wrapper in the bottom-left native Minecraft chat zone. */
    private void place(Document document) {
        Element wrap = document.getElementById(WRAP_ID);
        if (wrap == null) return;
        double vw, vh;
        try {
            var size = document.getViewportSize();
            vw = size.width();
            vh = size.height();
        } catch (RuntimeException unavailable) {
            return;
        }
        if (!(vw > 0) || !(vh > 0)) return;
        double[] placed = quickChatPlacement(vw, vh);
        wrap.setInlineStyleProperty("left", px(placed[0]));
        wrap.setInlineStyleProperty("width", px(placed[1]));
        wrap.setInlineStyleProperty("bottom", px(placed[2]));
        wrap.setInlineStyleProperty("font-size", px(placed[3]));
        Element history = document.getElementById(HISTORY_ID);
        if (history != null) {
            history.setInlineStyleProperty("max-height",
                    Math.round(Math.max(120.0, Math.min(310.0, vh * 0.44))) + "px");
            AuiDom.touch(history);
        }
        fontPx = placed[3];
        fittedValue = null;
        placedViewportWidth = vw;
        placedViewportHeight = vh;
        AuiDom.touch(wrap);
    }

    /** Re-applies page zoom and wrapper placement if Minecraft's GUI scale or viewport changed. */
    private void syncViewportScaleAndPlacement(Document document, boolean refOpen) {
        if (document == null || document.isDisposed()) return;
        if (minecraft != null && minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(document, window.getGuiScale(), window.getWidth(), window.getHeight());
        }
        double vw, vh;
        try {
            var size = document.getViewportSize();
            vw = size.width();
            vh = size.height();
        } catch (RuntimeException unavailable) {
            return;
        }
        if (!(vw > 0) || !(vh > 0)) return;
        if (Double.isNaN(placedViewportWidth) || Double.isNaN(placedViewportHeight)
                || Math.abs(vw - placedViewportWidth) >= 0.5
                || Math.abs(vh - placedViewportHeight) >= 0.5) {
            try (Document.ContextScope ignored = Document.withContext(document)) {
                place(document);
            }
            if (hasHistoryRows && !refOpen) pendingSnapToBottom = true;
        }
    }

    /**
     * Bottom-left native Minecraft chat zone geometry: {left, width, bottom, font}. Pure, for the tests.
     */
    static double[] quickChatPlacement(double vw, double vh) {
        double left = Math.round(Math.max(10.0, Math.min(18.0, vw * 0.015)));
        double width = Math.round(Math.max(240.0, Math.min(520.0, Math.min(vw - left * 2.0, vw * 0.46))));
        double bottom = Math.round(Math.max(28.0, Math.min(44.0, vh * 0.055)));
        double font = Math.max(8.5, Math.min(11.0, Math.round((9.0 * vh / 720.0) * 2.0) / 2.0));
        return new double[]{left, width, bottom, font};
    }

    /**
     * The page box from the overlay box's fractions (left, top, width, height): {left, width, bottom, font}.
     * The font follows the box height (2.8em tall in the overlay's CSS). Pure, for the tests.
     */
    static double[] placement(double[] box, double vw, double vh) {
        double left = box[0] * vw, width = box[2] * vw, height = box[3] * vh;
        double bottom = Math.max(0.0, vh - (box[1] + box[3]) * vh);
        double font = Math.max(7.0, Math.min(16.0, height / 2.8));
        return new double[]{left, width, bottom, font};
    }

    private static String px(double value) {
        return String.format(java.util.Locale.ROOT, "%.1fpx", value);
    }

    private void loadInitialHistory(Document document) {
        if (document == null || document.isDisposed() || conversation == null) {
            hasHistoryRows = false;
            updateHistoryVisibility(document);
            return;
        }
        ChatStore.DisplayPage page = conversation.openLatestDisplayPage();
        historyBeforeOffset = page.beforeOffset();
        historyHasOlder = page.hasOlder();
        List<JsonObject> loaded = new ArrayList<>(page.messages());
        int pagesLoaded = 0;
        while (historyHasOlder && pagesLoaded < MAX_AUTO_FILL_PAGES
                && countRenderableEntries(TranscriptPlan.of(loaded)) < INITIAL_HISTORY_MIN_ENTRIES) {
            ChatStore.DisplayPage older = conversation.loadOlderDisplayPage(historyBeforeOffset);
            pagesLoaded++;
            historyBeforeOffset = older.beforeOffset();
            historyHasOlder = older.hasOlder();
            if (older.messages().isEmpty()) break;
            List<JsonObject> combined = new ArrayList<>(older.messages().size() + loaded.size());
            combined.addAll(older.messages());
            combined.addAll(loaded);
            loaded = combined;
        }
        int inserted = renderHistoryEntries(document, TranscriptPlan.of(loaded),
                speakerName(), playerName(), AisysPageTheme.isNight(document), null);
        hasHistoryRows = inserted > 0;
        updateHistoryVisibility(document);
        if (hasHistoryRows) {
            pendingSnapToBottom = !(referenceUi != null && referenceUi.isOpen());
            if (pendingSnapToBottom) snapHistoryToBottom(document);
        }
    }

    private void bindHistoryWheel(Document document) {
        if (document == null || document.isDisposed()) return;
        Element history = document.getElementById(HISTORY_ID);
        if (history == null) return;
        history.addEventListener("wheel", event -> {
            if (!(event instanceof com.sighs.apricityui.event.MouseEvent mouse)) return;
            if (!currentBinding(document) || !Double.isFinite(mouse.deltaY)) return;
            if (mouse.deltaY < 0 && Math.min(history.getTargetScrollTop(), history.getScrollTop()) <= 12.0) {
                loadOlderHistoryPage(document);
            }
        });
    }

    private void loadOlderHistoryPage(Document document) {
        if (loadingOlderHistory || !historyHasOlder || conversation == null || !currentBinding(document)) return;
        Element history = document.getElementById(HISTORY_ID);
        if (history == null) return;
        loadingOlderHistory = true;
        try {
            double prevHeight = history.scrollHeight;
            double prevTop = history.getScrollTop();
            ChatStore.DisplayPage older = conversation.loadOlderDisplayPage(historyBeforeOffset);
            historyBeforeOffset = older.beforeOffset();
            historyHasOlder = older.hasOlder();
            if (older.messages().isEmpty()) return;
            Element firstChild = history.getChildren().isEmpty() ? null : history.getChildren().get(0);
            int inserted = renderHistoryEntries(document, TranscriptPlan.of(older.messages()),
                    speakerName(), playerName(), AisysPageTheme.isNight(document), firstChild);
            if (inserted > 0) {
                hasHistoryRows = true;
                flushDocumentLayout(document);
                double delta = Math.max(0.0, history.scrollHeight - prevHeight);
                double nextTop = Math.max(0.0, prevTop + delta);
                history.setScrollTop(nextTop);
                history.targetScrollTop = nextTop;
            }
        } finally {
            loadingOlderHistory = false;
        }
    }

    private void updateHistoryVisibility(Document document) {
        if (document == null || document.isDisposed()) return;
        Element history = document.getElementById(HISTORY_ID);
        if (history == null) return;
        boolean refOpen = referenceUi != null && referenceUi.isOpen();
        boolean show = hasHistoryRows && !refOpen;
        history.setInlineStyleProperty("display", show ? "flex" : "none");
        AuiDom.touch(history);
    }

    static int countRenderableEntries(List<TranscriptPlan.Entry> entries) {
        if (entries == null || entries.isEmpty()) return 0;
        int count = 0;
        for (TranscriptPlan.Entry entry : entries) {
            if (entry instanceof TranscriptPlan.Text text) {
                String shown = "assistant".equals(text.role())
                        ? ExpressionTagStream.stripLeadingTag(text.text())
                        : text.text();
                if (!shown.isBlank() || !text.references().isEmpty()) count++;
            } else if (entry instanceof TranscriptPlan.Receipt || entry instanceof TranscriptPlan.Card) {
                count++;
            }
        }
        return count;
    }

    static int renderHistoryEntries(Document document, List<TranscriptPlan.Entry> entries,
                                    String speakerName, String playerName, boolean night, Element before) {
        if (document == null || document.isDisposed() || entries == null || entries.isEmpty()) return 0;
        Element history = document.getElementById(HISTORY_ID);
        if (history == null) return 0;
        String aiSpeaker = (speakerName == null || speakerName.isBlank()) ? "AI" : speakerName;
        String userSpeaker = (playerName == null || playerName.isBlank()) ? "You" : playerName;
        String aiColor = night ? "#F2D16B" : "#9A681C";
        String userColor = night ? "#9DB8E6" : "#3B6298";
        int count = 0;
        for (TranscriptPlan.Entry entry : entries) {
            Element row = null;
            if (entry instanceof TranscriptPlan.Text text) {
                boolean isAi = "assistant".equals(text.role());
                String shown = isAi ? ExpressionTagStream.stripLeadingTag(text.text()) : text.text();
                if (shown.isBlank() && text.references().isEmpty()) continue;
                row = AuiDom.create(document, "div", "qchat-row");
                Element who = AuiDom.create(document, "span", "qchat-who " + (isAi ? "ai" : "user"));
                who.setTextContent((isAi ? aiSpeaker : userSpeaker) + ":");
                who.setInlineStyleProperty("color", isAi ? aiColor : userColor);
                Element body = AuiDom.create(document, "div", "qchat-body");
                if (!shown.isBlank()) {
                    Element textEl = AuiDom.create(document, "div", "qchat-text");
                    textEl.setTextContent(shown);
                    Element finalBody = body;
                    Document.runWithContext(document, () -> finalBody.appendChild(textEl));
                }
                if (!text.references().isEmpty()) {
                    Element refsEl = AuiDom.create(document, "div", "qchat-refs");
                    for (ChatReference ref : text.references()) {
                        String refLabel = ref.label() == null || ref.label().isBlank() ? ref.id() : ref.label();
                        if (refLabel == null || refLabel.isBlank()) continue;
                        Element chip = AuiDom.create(document, "span", "qchat-ref-chip");
                        chip.setTextContent(refLabel);
                        Document.runWithContext(document, () -> refsEl.appendChild(chip));
                    }
                    Element finalBody = body;
                    Document.runWithContext(document, () -> finalBody.appendChild(refsEl));
                }
                Element finalRow = row;
                Element finalBody = body;
                Document.runWithContext(document, () -> {
                    finalRow.appendChild(who);
                    finalRow.appendChild(finalBody);
                });
            } else if (entry instanceof TranscriptPlan.Receipt receipt) {
                String label = receipt.label() == null || receipt.label().isBlank() ? "Planning" : receipt.label();
                row = buildMetaRow(document, "✦", label);
            } else if (entry instanceof TranscriptPlan.Card card) {
                KnowledgeCard resolved = null;
                try {
                    resolved = CardStore.get(card.cardId());
                } catch (RuntimeException | LinkageError ignored) {
                }
                String title = resolved != null && resolved.title != null && !resolved.title.isBlank()
                        ? resolved.title : card.cardId();
                row = buildCardRow(document, card.cardId(), title == null ? "" : title, night);
            }
            if (row != null) {
                AuiDom.place(history, row, before);
                AuiDom.inserted(row);
                count++;
            }
        }
        return count;
    }

    private void bindHistoryCardClicks(Document document) {
        Element history = document == null ? null : document.getElementById(HISTORY_ID);
        if (history == null) return;
        history.addEventListener("click", event -> {
            if (closed || !currentBinding(document) || !(event.target instanceof Element target)) return;
            String cardId = cardIdFrom(target);
            if (cardId == null || cardId.isBlank()) return;
            event.preventDefault();
            onClose();
            cardHandler.accept(cardId);
        });
    }

    static String cardIdFrom(Element target) {
        for (Element node = target; node != null; node = node.parentElement) {
            String id = node.getAttribute("data-card-id");
            if (id != null && !id.isBlank()) return id;
        }
        return null;
    }

    private static Element buildCardRow(Document document, String cardId, String title, boolean night) {
        Element row = AuiDom.create(document, "button", "qchat-card-row");
        row.setAttribute("type", "button");
        if (cardId != null && !cardId.isBlank()) row.setAttribute("data-card-id", cardId);
        row.setInlineStyleProperty("background", night ? "rgba(232, 182, 90, 0.14)" : "rgba(196, 138, 36, 0.12)");
        row.setInlineStyleProperty("border", night ? "1px solid rgba(232, 182, 90, 0.40)" : "1px solid rgba(196, 138, 36, 0.36)");
        row.setInlineStyleProperty("color", night ? "#ECEEF6" : "#2F2B33");
        Element markEl = AuiDom.create(document, "span", "qchat-meta-mark");
        markEl.setTextContent("◆");
        markEl.setInlineStyleProperty("color", night ? "#F2D16B" : "#9A681C");
        Element textEl = AuiDom.create(document, "span", "qchat-meta-text");
        textEl.setTextContent(title);
        Element goEl = AuiDom.create(document, "span", "qchat-card-go");
        String openText;
        try {
            openText = Component.translatable("minesystem.chat.card.open").getString();
        } catch (RuntimeException | LinkageError unavailable) {
            openText = "Open";
        }
        goEl.setTextContent(openText + " ›");
        goEl.setInlineStyleProperty("color", night ? "#F2D16B" : "#9A681C");
        Document.runWithContext(document, () -> {
            row.appendChild(markEl);
            row.appendChild(textEl);
            row.appendChild(goEl);
        });
        return row;
    }

    private static Element buildMetaRow(Document document, String mark, String label) {
        Element row = AuiDom.create(document, "div", "qchat-meta-row");
        Element markEl = AuiDom.create(document, "span", "qchat-meta-mark");
        markEl.setTextContent(mark);
        Element textEl = AuiDom.create(document, "span", "qchat-meta-text");
        textEl.setTextContent(label);
        Document.runWithContext(document, () -> {
            row.appendChild(markEl);
            row.appendChild(textEl);
        });
        return row;
    }

    static void snapHistoryToBottom(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element history = document.getElementById(HISTORY_ID);
            if (history == null) return;
            AuiDom.touch(history);
            flushDocumentLayout(document);
            double viewport = 0.0;
            try {
                viewport = com.sighs.apricityui.layout.Box.of(history).innerSize().height();
            } catch (Throwable ignoredBox) {
            }
            double bottom = Math.max(0.0, history.scrollHeight - viewport);
            AisysChatUi.scrollImmediately(history, bottom);
        }
    }

    private static void flushDocumentLayout(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
        } catch (Throwable ignoredLayout) {
            // Layout may not be ready in minimal DOM-only tests.
        }
    }

    private String playerName() {
        try {
            if (minecraft != null && minecraft.player != null) {
                return minecraft.player.getName().getString();
            }
            return Component.translatable("minesystem.chat.you").getString();
        } catch (RuntimeException | LinkageError unavailable) {
            return "You";
        }
    }

    private List<String> history() {
        return historyFor(conversation, epoch);
    }

    private void recallHistory(Element input, boolean older) {
        List<String> history = history();
        String value = input.getValue() == null ? "" : input.getValue();
        boolean showingHistory = recall >= 0 && recall < history.size() && history.get(recall).equals(value);
        if (!value.isEmpty() && !showingHistory) return;
        synchronized (HISTORY) {
            if (history.isEmpty()) return;
            int next = recall < 0 ? (older ? history.size() - 1 : -1) : recall + (older ? -1 : 1);
            if (next < 0 && older) next = 0;
            if (next >= history.size() || next < 0) {
                recall = -1;
                AuiDom.setControlValue(input, "");
            } else {
                recall = next;
                AuiDom.setControlValue(input, history.get(next));
            }
        }
        ChatDrafts.remember(conversation, input.getValue());
    }

    static List<String> historyFor(Object conversation, long epoch) {
        synchronized (HISTORY) {
            Map<Long, List<String>> byEpoch = HISTORY.get(conversation);
            List<String> history = byEpoch == null ? null : byEpoch.get(epoch);
            return history == null ? List.of() : List.copyOf(history);
        }
    }

    static void remember(Object conversation, long epoch, String text) {
        if (conversation == null || text == null || text.isBlank()) return;
        synchronized (HISTORY) {
            Map<Long, List<String>> byEpoch = HISTORY.computeIfAbsent(conversation, ignored -> new HashMap<>());
            List<String> history = byEpoch.computeIfAbsent(epoch, ignored -> new ArrayList<>());
            history.remove(text);
            history.add(text);
            while (history.size() > HISTORY_LIMIT) history.remove(0);
            while (byEpoch.size() > HISTORY_EPOCH_LIMIT) {
                Long stale = byEpoch.keySet().stream().filter(key -> key != epoch).findFirst().orElse(null);
                if (stale == null) break;
                byEpoch.remove(stale);
            }
        }
    }

    private void status(String key) {
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        Element status = document.getElementById(STATUS_ID);
        if (status == null) return;
        AuiDom.setText(status, Component.translatable(key).getString());
        status.setInlineStyleProperty("display", "block");
        AuiDom.touch(status);
    }

    /** Sends like the chat page: same conversation checks, same loop entry, a silent display (the HUD shows it). */
    private void submit() {
        Document document = getLinkedDocument();
        if (closed || document == null || document.isDisposed()) return;
        if (conversation == null || AisysMod.getChatStore() != conversation || conversation.historyEpoch() != epoch) {
            status("minesystem.hud.compose.changed");
            return;
        }
        Element input = document.getElementById(AisysChatUi.INPUT_ID);
        String text = input == null || input.getValue() == null ? "" : input.getValue().trim();
        List<ChatReference> references = referenceUi == null ? List.of() : referenceUi.references();
        if (text.isEmpty() && references.isEmpty()) return;
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) {
            status("minesystem.hud.compose.noAgent");
            return;
        }
        // Admission belongs to AgentLoop so an explicit player turn can supersede proactive work.
        if (loop.isAffinityReviewBusy()) {
            status("minesystem.hud.compose.busy");
            return;
        }
        final List<ChatReference> resolved;
        try {
            resolved = ReferenceCatalog.resolveAll(references);
        } catch (RuntimeException | LinkageError unavailable) {
            status("minesystem.hud.compose.staleReference");
            return;
        }
        AgentLoop.AgentCallback silent = new AgentLoop.AgentCallback() {
            @Override public void onChunk(String delta) { }
            @Override public void onComplete(String fullText) { }
            @Override public void onError(String error) {
                LOGGER.warn("[minesystem] HUD message failed: {}", error);
            }
        };
        var voice = AisysMod.getVoice();
        boolean accepted = loop.sendReferencedMessage(text, resolved, conversation, epoch,
                voice == null ? silent : voice.gateReply(silent));
        if (!accepted) {
            status("minesystem.hud.compose.busy");
            return;
        }
        if (!text.isEmpty()) remember(conversation, epoch, text);
        ChatDrafts.remember(conversation, "");
        if (referenceUi != null) referenceUi.accepted();
        if (input != null) AuiDom.setControlValue(input, "");
        onClose();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (referenceUi != null) referenceUi.tick();
        if (!closed && !motion.isClosingOrClosed()) markVisibleAsRead();
        HudAvatar hud = HudAvatar.instance();
        if (hud != null) hud.updateQuickChatHover();
        // The HUD first, so the subtitle and corner notices stay in view beneath the field and the picker.
        if (hud != null) hud.drawUnderComposePage(graphics);
        Document document = getLinkedDocument();
        boolean refOpen = referenceUi != null && referenceUi.isOpen();
        syncViewportScaleAndPlacement(document, refOpen);
        if (refOpen != lastReferenceOpen) {
            lastReferenceOpen = refOpen;
            updateHistoryVisibility(document);
            if (!refOpen && hasHistoryRows) pendingSnapToBottom = true;
        }
        AuiMotion.Frame frame = motion.sample(document, minecraft == null);
        if (motion.isClosingOrClosed() && frame.closeFinished()) {
            super.onClose();
            return;
        }
        fitInput(document);
        ensureInputFocus(document, initialFocusArmed && !closed, refOpen);
        Element.DOMRect wrapRect = null;
        float renderScale = 1.0f;
        if (document != null && !document.isDisposed()) {
            Element wrap = document.getElementById(WRAP_ID);
            if (wrap != null) wrapRect = wrap.getBoundingClientRect();
            try {
                renderScale = document.getViewport().renderScale();
            } catch (RuntimeException unavailable) {
                renderScale = 1.0f;
            }
        }
        float[] pivot = motionPivot(wrapRect, renderScale, width, height);
        var pose = graphics.pose();
        pose.pushPose();
        AuiMotion.applyPose(pose, pivot[0], pivot[1], frame);
        super.render(graphics, mouseX, mouseY, partialTick);
        pose.popPose();
        if (pendingSnapToBottom && !refOpen && hasHistoryRows) {
            pendingSnapToBottom = false;
            snapHistoryToBottom(document);
        }
        reportHeight(document, hud);
    }

    /** Converts the wrapper's document rect into MC GUI pose coordinates for motion scaling. */
    static float[] motionPivot(Element.DOMRect rect, float renderScale, int screenWidth, int screenHeight) {
        if (rect != null && rect.width > 0 && rect.height > 0 && Float.isFinite(renderScale) && renderScale > 0.0f) {
            return new float[]{
                    (float) ((rect.left + rect.width * 0.5) * renderScale),
                    (float) ((rect.top + rect.height) * renderScale)
            };
        }
        return new float[]{screenWidth / 2.0f, screenHeight * 0.88f};
    }

    /**
     * Restores focus to {@code #input} across the opening {@code mouseup} when the user has not
     * explicitly interacted elsewhere and the reference picker is closed.
     */
    static boolean ensureInputFocus(Document document, boolean armed, boolean referenceOpen) {
        if (!armed || referenceOpen || document == null || document.isDisposed()) return false;
        Element input = document.getElementById(AisysChatUi.INPUT_ID);
        if (input == null || Element.isElementFocusing(input)) return false;
        input.focus();
        return true;
    }

    /**
     * Sizes the text field to its wrapped lines (up to {@link #MAX_LINES}) using AUI's own Text.wrap metrics;
     * this engine does not re-lay a row when textarea content grows. Refit when value, native width, or font changes.
     */
    private void fitInput(Document document) {
        if (document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element input = document.getElementById(AisysChatUi.INPUT_ID);
            if (input == null) return;
            String value = input.getValue() == null ? "" : input.getValue();
            Element.DOMRect box = input.getBoundingClientRect();
            double width = box == null ? 0.0 : box.width;
            if (!(width > 0)) return;
            if (value.equals(fittedValue) && Math.abs(width - fittedWidth) < 0.5
                    && Math.abs(fontPx - fittedFont) < 0.01) return;
            fittedValue = value;
            fittedWidth = width;
            fittedFont = fontPx;
            sizeInput(input, document.getElementById("composer"), value);
        }
    }

    /** Applies the native AUI wrapping result to the textarea and its flex row. */
    static int sizeInput(Element input, Element composer, String value) {
        com.sighs.apricityui.style.Text text = com.sighs.apricityui.style.Text.of(input);
        text.content = value == null ? "" : value;
        double contentWidth = Math.max(0.0, com.sighs.apricityui.layout.Box.of(input).innerSize().width());
        int lines = com.sighs.apricityui.style.Text.wrap(text, contentWidth).lines().size();
        input.setInlineStyleProperty("height", px(inputHeightForLineHeight(lines, text.lineHeight)));
        // The library's caret-visibility clamp ran while the box was still one line tall and pinned scrollTop to the
        // newest line; once every line fits, drop that stale offset (beyond MAX_LINES the caret line stays in view).
        if (lines <= MAX_LINES) {
            input.scrollTop = 0;
            input.targetScrollTop = 0;
        }
        AuiDom.touch(input);
        if (composer != null) AuiDom.touch(composer);
        return lines;
    }


    /** Hands the field's height to the HUD, which lifts the subtitle above it. */
    private void reportHeight(Document document, HudAvatar hud) {
        if (hud == null || document == null || document.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element composer = document.getElementById("composer");
            Element.DOMRect box = composer == null ? null : composer.getBoundingClientRect();
            try {
                double vh = document.getViewportSize().height();
                if (box != null && box.height > 0 && vh > 0) hud.composePageHeight(box.height / vh);
            } catch (RuntimeException unavailable) {
                // Layout not ready this frame.
            }
        }
    }

    /** The field's height for {@code lines} lines (line-height 1.45, 2px padding each side), at most MAX_LINES. */
    static double inputHeight(int lines, double font) {
        return Math.max(1, Math.min(MAX_LINES, lines)) * 1.45 * font + 4.0;
    }
    static double inputHeightForLineHeight(int lines, double lineHeight) {
        return Math.max(1, Math.min(MAX_LINES, lines)) * lineHeight + 4.0;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            handleEscape();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void handleEscape() {
        if (closed) return;
        if (referenceUi != null && referenceUi.isOpen()) {
            referenceUi.close();
            updateHistoryVisibility(getLinkedDocument());
            Document document = getLinkedDocument();
            Element input = document == null || document.isDisposed() ? null : document.getElementById(AisysChatUi.INPUT_ID);
            if (input != null) input.focus();
            return;
        }
        HudAvatar hud = HudAvatar.instance();
        if (hud != null && hud.closeQuickChatNotices()) {
            Document document = getLinkedDocument();
            Element input = document == null || document.isDisposed() ? null : document.getElementById(AisysChatUi.INPUT_ID);
            if (input != null) input.focus();
            return;
        }
        onClose();
    }

    /** AUI intercepts Escape before Screen.keyPressed when a textarea is focused; catch it in DOM keydown first. */
    static void bindEscapeKey(Document document, Runnable onEscape) {
        if (document == null || document.documentElement == null || onEscape == null) return;
        document.documentElement.addEventListener("keydown", event -> {
            if (!(event instanceof com.sighs.apricityui.event.KeyEvent key)) return;
            if (key.keyCode != GLFW.GLFW_KEY_ESCAPE && !"Escape".equals(key.key)) return;
            event.preventDefault();
            event.stopPropagation();
            onEscape.run();
        });
    }

    /** AUI intercepts native clicks before Screen; outside-close must use the same DOM dispatch. */
    static void bindOutsideClick(Document document, Runnable close) {
        if (document == null || document.documentElement == null) return;
        document.documentElement.addEventListener("click", event -> {
            Element wrap = document.getElementById(WRAP_ID);
            if (wrap == null || !(event.target instanceof Element target)) return;
            for (Element node = target; node != null; node = node.parentElement) {
                if (node == wrap) return;
            }
            event.preventDefault();
            event.stopPropagation();
            close.run();
        });
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // The DOM owns the action. A non-intercepted click must still never reach the world.
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        HudAvatar hud = HudAvatar.instance();
        if (hud != null && hud.handleQuickChatScroll(delta)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    private boolean currentBinding(Document document) {
        return !closed && document != null && !document.isDisposed() && getLinkedDocument() == document
                && conversation != null && AisysMod.getChatStore() == conversation
                && conversation.historyEpoch() == epoch;
    }

    /**
     * Marks unread replies read while the quick-chat overlay is visible.
     *
     * <p>Deliberately avoids {@link ChatStore#setBeingRead(boolean)} so the HUD continues to
     * display live subtitles beneath the transparent quick-chat composer.
     */
    static boolean markVisibleAsRead(ChatStore activeStore, ChatStore boundStore) {
        if (activeStore == null || activeStore != boundStore) return false;
        if (activeStore.unreadCount() <= 0) return false;
        activeStore.markRead();
        return true;
    }

    private void markVisibleAsRead() {
        markVisibleAsRead(AisysMod.getChatStore(), conversation);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void saveDraft() {
        Document document = getLinkedDocument();
        Element input = document == null || document.isDisposed() ? null : document.getElementById(AisysChatUi.INPUT_ID);
        if (input != null && currentBinding(document))
            ChatDrafts.remember(conversation, input.getValue());
    }

    /** Keeps the draft, hands the IME back (see {@link AisysImeCompat}), and starts the HUD box's countdown. */
    @Override
    public void onClose() {
        if (!closed) {
            saveDraft();
            closed = true;
        }
        AisysImeCompat.forceImeOff();
        if (!hudNotified) {
            hudNotified = true;
            HudAvatar hud = HudAvatar.instance();
            if (hud != null) {
                hud.closeQuickChatNotices();
                hud.composeClosed();
            }
        }
        Document document = getLinkedDocument();
        motion.startClose();
        if (minecraft == null || AuiMotion.isReduced(document) || motion.phase() == AuiMotion.Phase.CLOSED
                || motion.sample(document, minecraft == null).closeFinished()) {
            super.onClose();
            return;
        }
        if (document != null && !document.isDisposed()) {
            Element wrap = document.getElementById(WRAP_ID);
            if (wrap != null) {
                String cls = wrap.getAttribute("class");
                if (cls == null || !cls.contains("is-closing")) {
                    wrap.setAttribute("class", cls == null || cls.isBlank() ? "is-closing" : cls + " is-closing");
                }
            }
        }
    }

    @Override
    public void resize(Minecraft mc, int width, int height) {
        super.resize(mc, width, height);
        refreshLayoutAfterResize(getLinkedDocument());
    }

    private void refreshLayoutAfterResize(Document document) {
        if (document == null || document.isDisposed()) return;
        if (minecraft != null && minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(document, window.getGuiScale(), window.getWidth(), window.getHeight());
        }
        placedViewportWidth = Double.NaN;
        placedViewportHeight = Double.NaN;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            place(document);
        }
    }

    @Override
    public void removed() {
        initializedDocument = null;
        if (!closed) {
            saveDraft();
            closed = true;
        }
        if (!hudNotified) {
            hudNotified = true;
            HudAvatar hud = HudAvatar.instance();
            if (hud != null) {
                hud.closeQuickChatNotices();
                hud.composeClosed();
            }
        }
        super.removed();
        AisysImeCompat.forceImeOff();
    }
}
