package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.agent.AgentLoop;
import com.minesystem.chat.ChatStore;
import com.minesystem.llm.LlmSource;
import com.minesystem.llm.LlmSources;
import com.minesystem.llm.TokenEstimator;
import com.minesystem.client.ui.AisysChatUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.ReplyAttachmentState;
import com.minesystem.client.ui.AisysPortraitStage;
import com.minesystem.client.ui.ChatReferenceUi;
import com.minesystem.chat.reference.ChatReference;
import com.minesystem.client.reference.ReferenceCatalog;
import java.util.List;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * Chat screen driver: hosts screens/chat.html, forwards the page's form submit
 * to the agent loop, and streams the reply into a bubble.
 *
 * <p>The reply arrives as many small chunks on the agent thread. Pushing each
 * chunk straight into the DOM overwhelms AUI's incremental layout (the element
 * is re-dirtied many times before a frame can commit, so it stops re-measuring
 * and the text ends up clipped to one line). Instead the agent thread only
 * appends to a buffer and the render thread applies at most one DOM update per
 * frame — which is also what gives the reply its visible streaming cadence.
 */
@OnlyIn(Dist.CLIENT)
public class AisysChatScreen extends AisysGuiScreen {

    public static final String PAGE = "screens/chat.html";
    private static final int MAX_AUTO_FILL_PAGES = 3;
    private static final Logger LOGGER = LogUtils.getLogger();

    private boolean busy;
    /** True when the user aborted; drives the status text on finalisation. */
    private boolean cancelled;
    /** True when this page is following a reply it did not start. See flushAttached. */
    private boolean attached;
    private long attachedTurnId;
    private com.minesystem.agent.AgentLoop.TurnHandle attachedTurn;
    /**
     * Index into the transcript plan where the current turn's records start.
     *
     * <p>Set when a turn begins and used when it ends to draw the tool rows and cards it
     * produced. They are drawn from the plan — the same code a replayed transcript uses —
     * rather than appended ad hoc, so a turn that just finished looks identical to the
     * same conversation reopened. That equality is what was missing: the live path kept
     * only a single transient status line, so a lookup's record vanished at the end of the
     * turn and came back only on reload.
     */
    private int turnBaseline = -1;
    /** Cursor for the oldest loaded durable display row. */
    private long displayBeforeOffset;
    private boolean displayHasOlder;
    private boolean displaySessionStarted;
    private int autoFillPagesLoaded;
    private ChatStore boundConversation;
    private long boundHistoryEpoch;
    private ChatReferenceUi referenceUi;
    private ChatStore questionConversation;
    private String pendingQuestion;
    private boolean loadingOlder;
    private Element streamingBubble;
    /** The "looking up X" line currently on screen, replaced as tools come and go. */
    private final AisysChatUi.LiveToolRow liveTool = new AisysChatUi.LiveToolRow();

    /** Streamed text not yet applied to the DOM. Guarded by {@code this}. */
    private final StringBuilder pending = new StringBuilder();

    /**
     * Where a new line she says begins, as an offset into {@link #pending}. Each line gets a
     * bubble of its own; the stream itself joins them with a newline, which the callback drops
     * and replaces with the new line's expression tag, so each bubble reads like a reply of its
     * own. Guarded by {@code this}.
     */
    private final List<LineBreak> pendingBreaks = new java.util.ArrayList<>();
    /** The newline that follows a reported line break has not arrived yet. Guarded by {@code this}. */
    private boolean skipNextNewline;
    /** Lines whose bubble has been closed, and lines she finished saying. Guarded by {@code this}. */
    private int breaksRegistered;
    private int linesEnded;
    /** The live line was closed by its end; the next line's start opens nothing more. Guarded by {@code this}. */
    private boolean awaitingNextStart;

    /**
     * Where the live bubble's line ends in {@link #pending}, and the line as she said it when
     * that is known (it is, when the break came from the line's end rather than the next start).
     */
    private record LineBreak(int offset, String line) { }
    /** Bubbles of the current turn's finished lines, oldest first; the live one is {@link #streamingBubble}. */
    private final List<Element> lineBubbles = new java.util.ArrayList<>();
    /** What those bubbles show, so a rebuilt page can draw them again. */
    private final List<String> lineTexts = new java.util.ArrayList<>();
    /** Plan size when the turn began: the turn's stored lines are the assistant rows after it. */
    private int turnTextBaseline = -1;
    /** Text currently shown, for change detection. Render thread only. */
    private String shown;

    /**
     * Pulls the leading expression tag out of the reply as it streams. Replaced (not
     * reused) when a new request starts, because resolving the tag is a one-way
     * transition and a fresh reply needs a fresh judgement.
     */
    private com.minesystem.client.ui.ExpressionTagStream tagStream =
            new com.minesystem.client.ui.ExpressionTagStream();
    private volatile boolean streamFinished;
    /** Whole-buffer state used when this page follows a reply it did not start. */
    private final ReplyAttachmentState attachedReply = new ReplyAttachmentState();
    private volatile String finishedText;
    private volatile boolean streamFailed;
    /** True when the provider cut the reply off at its output limit. */
    private volatile boolean streamTruncated;
    private volatile boolean finalized;

    // This trial changes presentation only: the original DOM and agent paths stay authoritative.
    private static boolean preferWebChat = false;
    private static boolean webLossless;
    private com.minesystem.client.webchat.WebChatTrial webChat;
    private final com.minesystem.client.webchat.WebChatMirror webMirror =
            new com.minesystem.client.webchat.WebChatMirror();
    private long webSendReceipt;
    private boolean webSendAccepted;

    private void installWebChat(Document document) {
        com.minesystem.client.ui.WebChatQualityControls.bind(document, () -> webChat != null,
                () -> webLossless, selected -> {
                    webLossless = selected;
                    if (webChat != null) webChat.setLossless(selected);
                }, () -> webChat == null ? "" : webChat.renderStatus());
        if (preferWebChat) startWebChat(document);
        updateWebToggle(document);
    }

    private void startWebChat(Document document) {
        if (webChat != null) return;
        try {
            if (!com.sighs.apricityui.spi.AuiServices.webView().isAvailable()) {
                preferWebChat = false;
                updateWebToggle(document);
                return;
            }
            ChatStore boundStore = AisysMod.getChatStore();
            webChat = new com.minesystem.client.webchat.WebChatTrial(document,
                    () -> net.minecraft.client.Minecraft.getInstance().screen == this
                            && getLinkedDocument() == document && AisysMod.getChatStore() == boundStore,
                    () -> webSnapshot(document), command -> webAction(document, command), this::disableWebChat);
            webChat.setLossless(webLossless);
        } catch (Exception | LinkageError failure) {
            // Do not log a capability URL or provider/user data from a browser exception.
            LOGGER.warn("[minesystem] web chat could not start; retaining native chat ({})",
                    failure.getClass().getSimpleName());
            preferWebChat = false;
        }
        updateWebToggle(document);
    }

    private void disableWebChat() {
        preferWebChat = false;
        closeWebChat();
        Document document = getLinkedDocument();
        updateWebToggle(document);
        refreshContext();
        AisysChatUi.focusInput(document);
    }

    private void closeWebChat() {
        if (webChat == null) return;
        var closing = webChat;
        webChat = null;
        closing.close();
    }

    private void updateWebToggle(Document document) {
        if (document == null || document.isDisposed()) return;
        com.minesystem.client.ui.WebChatQualityControls.refresh(document, webChat != null, webLossless);
    }

    private static String webLabel(String name) {
        return Component.translatable("minesystem.chat.web." + name).getString();
    }

    private com.google.gson.JsonObject webSnapshot(Document document) {
        var state = new com.google.gson.JsonObject();
        state.addProperty("busy", busy);
        state.addProperty("hasOlder", displayHasOlder);
        state.addProperty("sendReceipt", webSendReceipt);
        state.addProperty("sendAccepted", webSendAccepted);
        Element status = document.getElementById(AisysChatUi.STATUS_ID);
        Element input = document.getElementById(AisysChatUi.INPUT_ID);
        state.addProperty("status", status == null ? "" : status.getTextContent());
        state.addProperty("placeholder", input == null ? "" : input.getPlaceholder());
        state.addProperty("draft", input == null ? "" : input.getValue());
        var referenceLabels = new com.google.gson.JsonArray();
        if (referenceUi != null) for (ChatReference reference : referenceUi.references())
            referenceLabels.add(ChatReferenceUi.label(reference));
        state.add("referenceLabels", referenceLabels);
        ChatStore store = AisysMod.getChatStore();
        LlmSource source = activeSource();
        int used = store == null ? 0 : TokenEstimator.estimate(store.history());
        int limit = source == null ? 0 : source.effectiveContextLength();
        state.addProperty("context", contextTooltip(used, limit));
        state.addProperty("used", used);
        state.addProperty("limit", limit);
        Element model = document.getElementById(AisysChatUi.MODEL_PICKER_ID);
        Element reasoning = document.getElementById(AisysChatUi.REASONING_PICKER_ID);
        state.addProperty("model", model == null ? "" : model.getValue());
        state.addProperty("reasoning", reasoning == null ? "" : reasoning.getValue());
        state.add("models", com.minesystem.client.webchat.WebChatMirror.options(model));
        state.add("reasonings", com.minesystem.client.webchat.WebChatMirror.options(reasoning));
        state.add("rows", webMirror.rows(document.getElementById(AisysChatUi.MESSAGES_ID)));
        state.addProperty("rowsRevision", webMirror.revision());
        var labels = new com.google.gson.JsonObject();
        for (String label : java.util.List.of("send", "stop", "older", "fallback", "model", "reasoning",
                "disconnected", "empty")) labels.addProperty(label, webLabel(label));
        state.add("labels", labels);
        return state;
    }

    private void webAction(Document document, com.google.gson.JsonObject command) {
        String type = command.get("type").getAsString();
        String value = command.has("value") ? command.get("value").getAsString() : "";
        switch (type) {
            case "send" -> {
                webSendReceipt++;
                webSendAccepted = false;
                // A queued send is never reinterpreted as a stop after another turn starts.
                if (!busy && (!value.isBlank() || (referenceUi != null && !referenceUi.references().isEmpty()))) {
                    Element input = document.getElementById(AisysChatUi.INPUT_ID);
                    AuiDom.setControlValue(input, AisysChatUi.singleLine(value));
                    submit();
                    webSendAccepted = busy && AisysChatUi.readInput(document).isEmpty();
                }
            }
            case "stop" -> { if (busy) stop(); }
            case "older" -> loadOlderDisplayPage();
            case "click" -> webMirror.click(command.get("target").getAsString());
            case "model" -> com.minesystem.client.webchat.WebChatMirror.select(
                    document.getElementById(AisysChatUi.MODEL_PICKER_ID), value);
            case "reasoning" -> com.minesystem.client.webchat.WebChatMirror.select(
                    document.getElementById(AisysChatUi.REASONING_PICKER_ID), value);
            case "draft" -> AuiDom.setControlValue(document.getElementById(AisysChatUi.INPUT_ID),
                    AisysChatUi.singleLine(value));
            case "references" -> {
                if (command.has("value")) AuiDom.setControlValue(document.getElementById(AisysChatUi.INPUT_ID),
                        AisysChatUi.singleLine(value));
                disableWebChat();
                if (referenceUi != null) referenceUi.open();
            }
            case "fallback" -> {
                if (command.has("value")) AuiDom.setControlValue(document.getElementById(AisysChatUi.INPUT_ID),
                        AisysChatUi.singleLine(value));
                disableWebChat();
            }
            default -> { }
        }
    }

    public AisysChatScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    /** A cross-page action only prefills; ordinary submit remains the sole send path. */
    public static AisysChatScreen withQuestion(ChatStore conversation, String question) {
        AisysChatScreen screen = new AisysChatScreen();
        screen.questionConversation = conversation;
        screen.pendingQuestion = question;
        return screen;
    }

    private void configurePortrait(Document document) {
        AisysPortraitStage.uninstall(document);
        AisysPortraitStage.updateName(document);
        for (String id : new String[]{"portraitFigure", "portraitEmpty"}) {
            Element placeholder = document.getElementById(id);
            if (placeholder != null) {
                placeholder.removeInlineStyleProperty("display");
                com.minesystem.client.ui.AuiDom.touch(placeholder);
            }
        }
        // Art failures must never prevent chat from opening.
        try {
            if (AisysPortraitStage.available()) AisysPortraitStage.install(document);
            else AisysChatUi.applyPortrait(document);
        } catch (Throwable failure) {
            AisysPortraitStage.uninstall(document);
            LOGGER.warn("[minesystem] portrait setup failed; continuing without it", failure);
        }
    }

    @Override
    protected void init() {
        Document existing = getLinkedDocument();
        if (isDocumentInitialized(existing)) {
            super.init();
            return;
        }
        closeWebChat();
        ChatStore currentConversation = AisysMod.getChatStore();
        String draft = ChatDrafts.recall(currentConversation);
        Document previous = getLinkedDocument();
        if (previous != null && !previous.isDisposed()) {
            Element input = previous.getElementById(AisysChatUi.INPUT_ID);
            if (input != null) {
                ChatDrafts.remember(boundConversation, input.getValue());
                if (boundConversation == currentConversation) draft = input.getValue();
            }
        }
        if (boundConversation != currentConversation) {
            attached = false;
            attachedTurn = null;
            attachedTurnId = 0L;
        }
        boundConversation = currentConversation;
        boundHistoryEpoch = currentConversation == null ? -1 : currentConversation.historyEpoch();
        if (pendingQuestion != null && questionConversation == currentConversation)
            draft = ChatDrafts.appendQuestion(draft, pendingQuestion);
        pendingQuestion = null;
        questionConversation = null;
        AisysPortraitStage.forget(previous);
        super.init();
        Document document = getLinkedDocument();
        if (document == null) {
            LOGGER.warn("[minesystem] chat page missing: {}", PAGE);
            return;
        }
        if (!markDocumentInitialized(document)) return;

        try (Document.ContextScope ignored = Document.withContext(document)) {
            AisysChatUi.localize(document);
            lastChatTitle = null;
            syncChatTitle(document);
            referenceUi = new ChatReferenceUi(document, currentConversation, boundHistoryEpoch,
                    () -> getLinkedDocument() == document && AisysMod.getChatStore() == currentConversation
                            && currentConversation != null && currentConversation.historyEpoch() == boundHistoryEpoch);
            com.minesystem.client.ui.AmberSkyControls.bind(document, skyMode, mode -> {
                skyMode = mode;
                skyStartedNanos = System.nanoTime();
            });
            configurePortrait(document);
            Element form = AisysChatUi.byId(document, AisysChatUi.FORM_ID);
            if (form != null) {
                form.addEventListener("submit", event -> {
                    event.preventDefault();
                    submit();
                });
            }
            Element close = AisysChatUi.byId(document, AisysChatUi.CLOSE_ID);
            if (close != null) {
                close.addEventListener("click", event -> onClose());
            }
            wireComposer(document);
            AuiDom.setControlValue(document.getElementById(AisysChatUi.INPUT_ID), draft);

            ChatStore store = AisysMod.getChatStore();
            if (store != null) {
                boolean freshSession = !displaySessionStarted;
                if (freshSession) autoFillPagesLoaded = 0;
                ChatStore.DisplayPage page = displaySessionStarted
                        ? store.loadedDisplayPage() : store.openLatestDisplayPage();
                displayBeforeOffset = page.beforeOffset();
                displayHasOlder = page.hasOlder();
                displaySessionStarted = true;
                List<com.google.gson.JsonObject> loadedMessages = new java.util.ArrayList<>(page.messages());
                if (freshSession && displayHasOlder
                        && com.minesystem.chat.TranscriptPlan.of(loadedMessages).size() < 6) {
                    while (displayHasOlder && autoFillPagesLoaded < MAX_AUTO_FILL_PAGES
                            && com.minesystem.chat.TranscriptPlan.of(loadedMessages).size() < 6) {
                        ChatStore.DisplayPage older = store.loadOlderDisplayPage(displayBeforeOffset);
                        autoFillPagesLoaded++;
                        displayBeforeOffset = older.beforeOffset();
                        displayHasOlder = older.hasOlder();
                        if (older.messages().isEmpty()) break;
                        List<com.google.gson.JsonObject> combined =
                                new java.util.ArrayList<>(older.messages().size() + loadedMessages.size());
                        combined.addAll(older.messages());
                        combined.addAll(loadedMessages);
                        loadedMessages = combined;
                    }
                }
                AisysChatUi.replayHistory(document, loadedMessages);
                AisysChatUi.bindOlderHistory(document, this::loadOlderDisplayPage);
                // Everything on screen is delivered: the transcript is in front of the player.
                // The store tracks this so the HUD stops announcing a reply that has been seen.
                store.setBeingRead(true);
                store.markRead();
            }
            if (attached) {
                // A resize rebuilt the DOM while following someone else's reply: rebuild the
                // bubble from the loop, since there is no local buffer to redraw from.
                attached = false;
                busy = false;
                streamingBubble = null;
                attachToRunningReply(document);
            } else if (busy) {
                // A resize rebuilt the DOM mid-stream; re-attach the in-flight reply.
                synchronized (this) {
                    shown = pending.toString();
                }
                // Lines this turn already finished are not in the store yet; draw them again first.
                List<Element> redrawn = new java.util.ArrayList<>();
                for (String line : lineTexts) redrawn.add(AisysChatUi.appendMessage(document, "ai", line));
                lineBubbles.clear();
                lineBubbles.addAll(redrawn);
                tagStream = new com.minesystem.client.ui.ExpressionTagStream();
                shown = tagStream.displayText(shown);
                streamingBubble = AisysChatUi.appendMessage(document, "ai", shown);
            } else {
                // The page did not start this reply and no callback will ever reach it, so
                // without this the transcript would stay empty until the message landed and
                // the page was reopened. Attaching reads the reply off the loop instead.
                attachToRunningReply(document);
            }
            AisysChatUi.focusInput(document);
            AisysChatUi.setStopping(document, busy);
            AisysChatUi.setStatusKey(document, busy
                    ? "minesystem.chat.status.streaming" : "minesystem.chat.status.ready");
            refreshContext();
            installWebChat(document);
        }
    }
    /** Loads one bounded older page and keeps the first visible row anchored. */
    private void loadOlderDisplayPage() {
        if (loadingOlder || !displayHasOlder) return;
        Document document = getLinkedDocument();
        ChatStore store = AisysMod.getChatStore();
        if (document == null || store == null || document.isDisposed()) return;

        loadingOlder = true;
        try {
            AisysChatUi.preserveScrollAnchor(document);
            ChatStore.DisplayPage page = store.loadOlderDisplayPage(displayBeforeOffset);
            displayBeforeOffset = page.beforeOffset();
            displayHasOlder = page.hasOlder();
            List<com.minesystem.chat.TranscriptPlan.Entry> entries =
                    com.minesystem.chat.TranscriptPlan.of(page.messages());
            int inserted = AisysChatUi.prependEntries(document, entries);
            if (inserted == 0) AisysChatUi.releaseScrollAnchor(document);
        } finally {
            loadingOlder = false;
        }
    }

    /** Automatically prepends one older display page when the settled transcript is shorter than the viewport. */
    private void autoLoadOlderDisplayPage() {
        if (loadingOlder || !displayHasOlder || autoFillPagesLoaded >= MAX_AUTO_FILL_PAGES) return;
        Document document = getLinkedDocument();
        ChatStore store = AisysMod.getChatStore();
        if (document == null || store == null || document.isDisposed()) return;

        loadingOlder = true;
        try {
            autoFillPagesLoaded++;
            ChatStore.DisplayPage page = store.loadOlderDisplayPage(displayBeforeOffset);
            displayBeforeOffset = page.beforeOffset();
            displayHasOlder = page.hasOlder();
            List<com.minesystem.chat.TranscriptPlan.Entry> entries =
                    com.minesystem.chat.TranscriptPlan.of(page.messages());
            int inserted = AisysChatUi.prependEntries(document, entries);
            if (inserted > 0) AisysChatUi.scrollToBottom(document);
        } finally {
            loadingOlder = false;
        }
    }

    /** Model + reasoning pickers, tooltip, and Enter-to-send on the input. */
    private void wireComposer(Document document) {
        LlmSources sources = AisysMod.getSources();
        LlmSource source = sources == null ? null : sources.active();
        if (source != null) {
            AisysChatUi.fillModelPicker(document, modelIds(source), source.currentModel);
            AisysChatUi.fillReasoningPicker(document, source.reasoningEffort);
        } else {
            AisysChatUi.fillModelPicker(document, java.util.List.of(), "");
            AisysChatUi.fillReasoningPicker(document, null);
        }

        Element modelPicker = AisysChatUi.byId(document, AisysChatUi.MODEL_PICKER_ID);
        if (modelPicker != null) {
            modelPicker.addEventListener("change", event -> {
                LlmSource active = activeSource();
                if (active == null) return;
                String model = AisysChatUi.selectedModel(document);
                if (model.isBlank()) return;
                active.currentModel = model;
                active.addSavedModel(model);
                AisysMod.getSources().update(active);
                refreshContext();
            });
        }
        Element reasoningPicker = AisysChatUi.byId(document, AisysChatUi.REASONING_PICKER_ID);
        if (reasoningPicker != null) {
            reasoningPicker.addEventListener("change", event -> {
                LlmSource active = activeSource();
                if (active == null) return;
                active.reasoningEffort = AisysChatUi.selectedReasoning(document);
                AisysMod.getSources().update(active);
            });
        }

        AisysChatUi.bindContextTooltip(document, this::contextTooltip);

        Element input = AisysChatUi.byId(document, AisysChatUi.INPUT_ID);
        if (input != null) {
            // Enter sends.
            //
            // The framework still inserts a newline of its own, and no key listener can stop
            // it: AUI consults preventDefault only for `beforeinput`, and this path inserts
            // through an internal helper that never raises it. The newline is therefore
            // removed from the value — see the `input` listener below — rather than
            // prevented.
            input.addEventListener("keydown", event -> {
                if (!(event instanceof com.sighs.apricityui.event.KeyEvent key)) return;
                if (!"Enter".equals(key.key)) return;
                event.preventDefault();
                submit();
            });

            // Keeps the field single-line in effect: any newline that reaches the value is
            // stripped. This is where the guarantee lives, since the insertion cannot be
            // prevented. It rewrites only when a newline is actually present, so ordinary
            // typing is untouched — and that moment is right after Enter, when the field is
            // being emptied anyway.
            input.addEventListener("input", event -> {
                String value = input.getValue();
                if (value == null) return;
                String single = AisysChatUi.singleLine(value);
                if (!single.equals(value)) AuiDom.setControlValue(input, single);
            });
        }
    }

    /**
     * The models the chat picker offers: the source's kept list.
     *
     * <p>Read from the same field the management page edits, so the two surfaces cannot disagree
     * about which models exist. It used to read the fetched cache instead, which meant a model added
     * by hand on the management page was invisible here, and a model removed there was still
     * selectable in the chat.
     */
    private static java.util.List<String> modelIds(LlmSource source) {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (com.minesystem.llm.ModelInfo model : source.models()) {
            if (model.id != null && !model.id.isBlank()) ids.add(model.id);
        }
        // The selection is offered even when it is not in the list - a source whose model was set
        // before any list existed would otherwise render as "nothing selected".
        if (source.currentModel != null && !source.currentModel.isBlank()
                && !ids.contains(source.currentModel)) {
            ids.add(0, source.currentModel);
        }
        return ids;
    }

    private static LlmSource activeSource() {
        LlmSources sources = AisysMod.getSources();
        return sources == null ? null : sources.active();
    }

    /** Repaints the usage ring for the current conversation. */
    private void refreshContext() {
        if (webChat != null && webChat.activated()) return;
        Document document = getLinkedDocument();
        if (document == null) return;
        ChatStore store = AisysMod.getChatStore();
        int used = store == null ? 0 : TokenEstimator.estimate(store.history());
        LlmSource source = activeSource();
        int limit = source == null ? 0 : source.effectiveContextLength();
        AisysChatUi.drawContextRing(document, used, limit);
    }

    /**
     * The hover over the usage ring: how full the window is, and what the provider's cache has done.
     *
     * <p>The cache line is here rather than in the log because it is the one number that says whether
     * the prompt is being reused - and reuse is a property of how the request is assembled, which is
     * otherwise invisible from inside the game. One decimal, because 89% and 89.3% are the same
     * picture and the difference between 89.3% and 91.0% is the one worth noticing.
     */
    private String contextTooltip() {
        ChatStore store = AisysMod.getChatStore();
        int used = store == null ? 0 : TokenEstimator.estimate(store.history());
        LlmSource source = activeSource();
        int limit = source == null ? 0 : source.effectiveContextLength();
        return contextTooltip(used, limit);
    }

    private String contextTooltip(int used, int limit) {

        String context = limit > 0
                ? Component.translatable("minesystem.chat.context.full",
                        TokenEstimator.format(used), TokenEstimator.format(limit),
                        (int) Math.round(used * 100.0 / limit)).getString()
                : Component.translatable("minesystem.chat.context.used",
                        TokenEstimator.format(used)).getString();

        com.minesystem.agent.AgentLoop loop = AisysMod.getAgentLoop();
        com.minesystem.llm.CacheStats stats = loop == null ? null : loop.cacheStats();
        String cache;
        if (stats == null || !stats.cacheReported()) {
            cache = Component.translatable("minesystem.chat.cache.unknown").getString();
        } else {
            cache = Component.translatable("minesystem.chat.cache.hit",
                    com.minesystem.llm.CacheStats.percent(stats.hitRate()),
                    TokenEstimator.format(stats.cached()),
                    TokenEstimator.format(stats.miss()),
                    com.minesystem.llm.CacheStats.percent(stats.lastHitRate())).getString();
        }
        return context + "\n" + cache;
    }

    private AmberChatBackdrop.Layout amberBackdrop;
    private int backdropWidth = -1;
    private int backdropHeight = -1;
    private String lastChatTitle;

    private static String activeChatTitle() {
        try {
            var context = AisysMod.companion();
            var state = context == null ? null : context.state();
            com.minesystem.persona.Persona persona = state != null && state.personaId() != null
                    ? com.minesystem.persona.PersonaRegistry.get(state.personaId())
                    : com.minesystem.persona.PersonaRegistry.active();
            if (persona == null) persona = com.minesystem.persona.PersonaRegistry.active();
            if (persona == null) return "AI 系统";
            java.util.List<String> known = state != null
                    ? state.knownNames(persona) : persona.knownNames(java.util.Map.of());
            return AisysChatUi.personaTitle(persona, known);
        } catch (RuntimeException | LinkageError unavailable) {
            return "AI 系统";
        }
    }

    private void syncChatTitle(Document document) {
        if (document == null || document.isDisposed()) return;
        String title = activeChatTitle();
        if (title.equals(lastChatTitle)) return;
        lastChatTitle = title;
        AisysChatUi.setTitle(document, title);
    }
    // A session-only visual preference, independent of world/provider data.
    private static AmberChatBackdrop.Mode skyMode = AmberChatBackdrop.Mode.FLOW;
    static AmberChatBackdrop.Mode skyModeForPages() { return skyMode; }
    private long skyStartedNanos = System.nanoTime();
    private final AmberSkyParallax skyParallax = new AmberSkyParallax();

    /**
     * Applies buffered chunks once per frame, before AUI draws. This is the only
     * place the reply touches the DOM, so each frame commits one clean text
     * length and AUI re-measures properly.
     */
    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (amberBackdrop == null || backdropWidth != width || backdropHeight != height) {
            amberBackdrop = AmberChatBackdrop.skyLayout(width, height);
            backdropWidth = width;
            backdropHeight = height;
        }
        long nowNanos = System.nanoTime();
        var skyOffset = skyParallax.update(width, height, mouseX, mouseY, nowNanos,
                skyMode != AmberChatBackdrop.Mode.STATIC);
        Document skyDocument = getLinkedDocument();
        AmberChatBackdrop.render(graphics, width, height, amberBackdrop, skyMode,
                (nowNanos - skyStartedNanos) / 1_000_000_000.0, skyOffset,
                skyDocument == null || com.minesystem.client.ui.AisysPageTheme.isNight(skyDocument));
        lockPageScale();
        flushStream();
        Document chatDocument = getLinkedDocument();
        if (referenceUi != null) {
            if (chatDocument != null && !chatDocument.isDisposed()) {
                try (Document.ContextScope ignored = Document.withContext(chatDocument)) {
                    referenceUi.tick();
                }
            } else {
                referenceUi.tick();
            }
        }
        if (webChat != null) {
            try { webChat.tick(); }
            catch (Exception | LinkageError failure) { disableWebChat(); }
        }
        // A reply that arrives while this page is up is on screen, so it is delivered. Wrong
        // to count it as unseen — the HUD would announce something the player is watching.
        markVisibleAsRead();
        // Settle transcript layout and bottom-follow before fitting the portrait frame so
        // streaming speaks never leave the transcript behind or measure stale geometry.
        syncChatTitle(chatDocument);
        AisysChatUi.keepScrolledToBottom(chatDocument);
        // Advances every playing portrait: draws its current frame, drives smooth opacity
        // cross-fades, and keeps the decoder ahead of the playhead.
        AisysPortraitStage.tick(chatDocument);
        if (displayHasOlder && !loadingOlder && autoFillPagesLoaded < MAX_AUTO_FILL_PAGES
                && !AisysChatUi.loading(chatDocument) && AisysChatUi.needsOlderHistoryFill(chatDocument)) {
            autoLoadOlderDisplayPage();
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    protected void renderScreenDecorations(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (com.minesystem.client.ui.AuiPageTransition.shared().isOpaqueHold()) return;
        if (webChat == null || !webChat.activated())
            com.minesystem.client.ui.ToolChainDecoration.render(graphics, getLinkedDocument());
    }

    @Override
    public void removed() {
        closeWebChat();
        // The transcript is no longer in front of the player, so a reply arriving from here
        // on is genuinely unseen and the HUD should say so.
        ChatStore store = boundConversation;
        Document document = getLinkedDocument();
        Element input = document == null || document.isDisposed() ? null
                : document.getElementById(AisysChatUi.INPUT_ID);
        if (input != null) ChatDrafts.remember(store, input.getValue());
        if (store != null) store.setBeingRead(false);
        AisysPortraitStage.forget(getLinkedDocument());
        super.removed();
    }

    /**
     * Keeps the read watermark current while the page is open.
     *
     * <p>A reply can land while the page is up — a different surface may have started it, or
     * the turn may finish a tool round after the page opened. Those are visible on screen, so
     * they are marked read rather than counted as unseen. Cheap: one comparison per frame.
     */
    private void markVisibleAsRead() {
        ChatStore store = AisysMod.getChatStore();
        if (store == null || store != boundConversation) return;
        if (store.unreadCount() > 0) store.markRead();
    }

    /** Creates the initial row for an attached reply, including the pre-token thinking state. */
    static Element appendAttachedReply(Document document, String visible) {
        return visible == null || visible.isEmpty()
                ? AisysChatUi.appendThinkingMessage(document, "ai")
                : AisysChatUi.appendMessage(document, "ai", visible);
    }
    /**
     * Attaches this page to a reply it did not start, showing it and following it.
     *
     * <p>Opening the chat page while a reply is already running used to leave the
     * transcript empty: the chunks go to the callback of whoever called
     * sendUserMessage, and that is not this screen. Reading the reply off the loop
     * makes the page a viewer of any in-flight answer.
     *
     * <p>Nothing to do when no reply is running — the reply is then in the store and
     * {@code replayHistory} has already drawn it.
     */
    private void attachToRunningReply(Document document) {
        com.minesystem.agent.AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null || !loop.isBusy() || loop.isAffinityReviewBusy()) return;

        attached = true;
        // Marked busy so the composer shows stop rather than send: a second request
        // while one runs would queue on the loop's single thread, which is not what
        // pressing send appears to do.
        busy = true;
        attachedTurn = loop.currentTurnHandle();
        if (attachedTurn == null) { attached = false; busy = false; return; }
        com.minesystem.agent.AgentLoop.TurnSnapshot snapshot = attachedTurn.snapshot();
        if (snapshot == null) { attached = false; busy = false; attachedTurn = null; return; }
        attachedTurnId = snapshot.id();
        lineBubbles.clear();
        lineTexts.clear();
        turnTextBaseline = planSize();
        String raw = snapshot.streamingText();
        ReplyAttachmentState.Frame frame = attachedReply.begin(raw);
        if (frame.expression() != null) {
            com.minesystem.client.ui.AisysPortraitStage.play(document, frame.expression());
        }
        String visible = frame.visible();
        // Lines already finished get their own bubbles; the live one is the last.
        String[] parts = visible.split("\n", -1);
        for (int i = 0; i < parts.length - 1; i++) {
            lineBubbles.add(AisysChatUi.appendMessage(document, "ai", parts[i]));
            lineTexts.add(parts[i]);
        }
        visible = parts[parts.length - 1];
        shown = visible;
        // The baseline follows the reply as it streams. The turn's own tool rows are not
        // drawn yet (they are drawn when it ends), so the baseline is one past the reply
        // until then — and streamingBubble takes any newly produced rows above it.
        turnBaseline = planSize();
        // An external turn has no local submit path to create its placeholder. Keep a
        // thinking row visible even before the first model token arrives; it is replaced
        // by setMessageText when the attached stream becomes readable.
        streamingBubble = appendAttachedReply(document, shown);
        AisysChatUi.setStopping(document, true);
        AisysChatUi.setStatusKey(document, "minesystem.chat.status.streaming");

    }
    /** {@code text} without its first {@code lines} lines - those already shown in bubbles of their own. */
    static String afterLines(String text, int lines) {
        if (text == null || lines <= 0) return text;
        int at = 0;
        for (int i = 0; i < lines; i++) {
            int next = text.indexOf('\n', at);
            if (next < 0) return text.substring(at);
            at = next + 1;
        }
        return text.substring(at);
    }

    /** The current turn's lines as stored, oldest first, each with its own expression tag. */
    private List<String> turnLines() {
        List<String> lines = new java.util.ArrayList<>();
        ChatStore store = AisysMod.getChatStore();
        if (store == null || turnTextBaseline < 0) return lines;
        List<com.minesystem.chat.TranscriptPlan.Entry> plan =
                com.minesystem.chat.TranscriptPlan.of(store.displayHistory());
        for (int i = Math.min(turnTextBaseline, plan.size()); i < plan.size(); i++) {
            if (plan.get(i) instanceof com.minesystem.chat.TranscriptPlan.Text line
                    && "assistant".equals(line.role())) lines.add(line.text());
        }
        return lines;
    }

    /**
     * Gives every stored line of the turn its bubble: earlier bubbles take their final text, lines
     * that never streamed get new bubbles, and the last line is returned for the live bubble.
     */
    private String settleLines(Document document, List<String> lines) {
        int n = lines.size();
        if (lineBubbles.size() >= n) {
            // Every line already has its bubble, so the placeholder opened for a next line that
            // never came goes, and the last line's bubble becomes the live one again.
            if (streamingBubble != null) AisysChatUi.removeEntry(document, streamingBubble);
            while (lineBubbles.size() > n) {
                AisysChatUi.removeEntry(document, lineBubbles.remove(lineBubbles.size() - 1));
                lineTexts.remove(lineTexts.size() - 1);
            }
            streamingBubble = lineBubbles.remove(n - 1);
            lineTexts.remove(n - 1);
            shown = null;
        }
        int i = 0;
        for (; i < lineBubbles.size() && i < lines.size() - 1; i++) {
            AisysChatUi.setMessageText(document, lineBubbles.get(i),
                    com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(lines.get(i)));
        }
        for (; i < lines.size() - 1; i++) {
            String line = com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(lines.get(i));
            if (streamingBubble == null) streamingBubble = AisysChatUi.appendMessage(document, "ai", line);
            else AisysChatUi.setMessageText(document, streamingBubble, line);
            lineBubbles.add(streamingBubble);
            lineTexts.add(line);
            streamingBubble = AisysChatUi.appendMessage(document, "ai", "");
            shown = "";
        }
        return lines.get(lines.size() - 1);
    }

    /** How many bounded display entries exist right now. */
    private static int planSize() {
        ChatStore store = AisysMod.getChatStore();
        return store == null ? 0
                : com.minesystem.chat.TranscriptPlan.of(store.displayHistory()).size();
    }

    /**
     * Draws the part of the current turn that the transcript is missing.
     *
     * <p>Called at the end of a turn, to add the records the live view does not render:
     * tool rows and cards. <b>Spoken text is deliberately skipped.</b> Those turns are
     * already on screen by their own route — the player's own message was appended when
     * they sent it, and the reply is the bubble being streamed into — so drawing them
     * again here is what produced a doubled message. The plan is still the source of
     * truth for <em>which</em> records belong to this turn and in what order.
     *
     * @return true when anything was drawn
     */
    private boolean renderTurnRecords(Document document) {
        if (turnBaseline < 0) return false;
        ChatStore store = AisysMod.getChatStore();
        if (store == null) return false;

        List<com.minesystem.chat.TranscriptPlan.Entry> plan =
                com.minesystem.chat.TranscriptPlan.of(store.displayHistory());
        int from = Math.min(turnBaseline, plan.size());
        if (from >= plan.size()) return false;

        List<com.minesystem.chat.TranscriptPlan.Entry> records =
                com.minesystem.chat.TranscriptPlan.recordsOnly(plan.subList(from, plan.size()));
        if (records.isEmpty()) return false;

        // The reply bubble is the anchor so records land above the answer, as a replayed
        // transcript orders them. With no reply text there is no anchor, and the records
        // are simply appended — better than dropping them, which is what happened when a
        // page attached mid-turn before any text had arrived.
        com.minesystem.client.ui.AisysChatUi.renderEntries(
                document, records, streamingBubble);

        // The live status line and the record just drawn are the same lookup; the record
        // is the durable one.
        liveTool.clear(document);
        return true;
    }

    /**
     * Follows the attached turn's own snapshot, even after another turn starts.
     *
     * <p>Polling is necessary because this page is not the request's callback owner.
     * A retained handle keeps text and terminal outcome together until binding changes.
     *
     * @return true when this screen is attached and handled the reply, so the normal
     * callback-driven path should be left alone
     */

    private boolean flushAttached(Document document) {
        if (!attached) return false;
        AgentLoop.TurnSnapshot snapshot = attachedTurn == null ? null : attachedTurn.snapshot();
        if (snapshot == null) {
            attached = false;
            busy = false;
            attachedTurn = null;
            attachedTurnId = 0L;
            AisysChatUi.setStopping(document, false);
            return true;
        }
        String raw = snapshot.streamingText();
        ReplyAttachmentState.Frame frame = attachedReply.update(raw);
        if (frame.expression() != null) {
            com.minesystem.client.ui.AisysPortraitStage.play(document, frame.expression());
        }
        String visible = frame.visible();
        String[] parts = visible.split("\n", -1);
        if (parts.length - 1 > lineBubbles.size()) {
            // A new line began since the last frame: the one before it is finished and keeps its
            // bubble, and the new line gets the next, wearing its own expression.
            for (int i = lineBubbles.size(); i < parts.length - 1; i++) {
                if (streamingBubble == null) streamingBubble = appendAttachedReply(document, parts[i]);
                else AisysChatUi.setMessageText(document, streamingBubble, parts[i]);
                lineBubbles.add(streamingBubble);
                lineTexts.add(parts[i]);
                streamingBubble = AisysChatUi.appendThinkingMessage(document, "ai");
                List<String> expressions = snapshot.lineExpressions();
                if (i < expressions.size() && !expressions.get(i).isBlank())
                    com.minesystem.client.ui.AisysPortraitStage.play(document, expressions.get(i));
                shown = "";
            }
        }
        visible = parts[parts.length - 1];
        if ((frame.changed() || !visible.equals(shown)) && !(visible.isEmpty() && streamingBubble != null)) {
            if (streamingBubble == null) {
                // The turn had produced no text when this page attached — a lookup was
                // still running — so the bubble could not be created then. It is created
                // now, on the first text, or the reply would never appear at all: nothing
                // else on this path creates it, which is why the answer only showed up
                // after reopening the page.
                streamingBubble = appendAttachedReply(document, visible);
            } else {
                AisysChatUi.setMessageText(document, streamingBubble, visible);
            }
            // The lookup row is deliberately kept as the answer arrives: it is the turn's
            // permanent record, and dropping it here is what made it vanish.
            shown = visible;
        }

        if (snapshot.outcome().status() == AgentLoop.TurnStatus.RUNNING) return true;

        // The turn is over. The reply is now in the store, so the next open replays it;
        // here it only has to settle.
        attachedTurn = null;
        attachedTurnId = 0L;
        attached = false;
        finalized = true;
        busy = false;
        AgentLoop.TurnOutcome outcome = snapshot.outcome();
        boolean stopped = cancelled || outcome.status() == AgentLoop.TurnStatus.CANCELLED;
        boolean truncated = outcome.status() == AgentLoop.TurnStatus.TRUNCATED;
        String error = outcome.status() == AgentLoop.TurnStatus.ERROR ? outcome.reason() : null;
        String finalText = afterLines(
                com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(outcome.text()), lineBubbles.size());
        if (error == null && !stopped && !truncated) {
            List<String> lines = turnLines();
            if (!lines.isEmpty()) finalText = com.minesystem.client.ui.ExpressionTagStream.stripLeadingTag(
                    settleLines(document, lines));
        }
        if (error != null) finalText = AisysChatUi.formatError(error);
        else if ((stopped || truncated) && finalText.isBlank()) finalText = outcome.reason();
        if (finalText != null) {
            if (streamingBubble == null) streamingBubble = AisysChatUi.appendMessage(document, "ai", finalText);
            else AisysChatUi.setMessageText(document, streamingBubble, finalText);
            shown = finalText;
        }
        if (error != null) {
            AisysChatUi.markError(streamingBubble);
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.error");
        } else if (stopped) {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.stopped");
        } else if (truncated) {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.truncated");
        } else {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.ready");
        }
        cancelled = false;
        // Drawn while the bubble is still the anchor, so the records land above the reply
        // rather than after it.
        renderTurnRecords(document);
        streamingBubble = null;
        AisysChatUi.setStopping(document, false);
        refreshContext();
        return true;
    }

    /**
     * Shows or replaces the "looking up X" line, on the render thread.
     *
     * <p>Read from the loop each frame rather than pushed through a callback. A reply
     * addressed from the ordinary chat box runs with no chat page open, so a callback
     * carrying tool activity had nowhere to land; polling the loop means the line appears
     * for every reply regardless of which surface started it.
     *
     * <p>The row itself — when it is replaced, and that it stays above the reply row so the
     * thinking placeholder is never pushed out of view — is {@link AisysChatUi.LiveToolRow},
     * which is where that rule can be driven without a client. This method is only the polling.
     */
    private void applyToolStatus(Document document) {
        if (document == null || document.isDisposed()) return;
        com.minesystem.agent.AgentLoop loop = AisysMod.getAgentLoop();
        // Only while a turn is in flight. The row is the *live* record, and the turn's durable
        // records replace it at finalisation; polling after that would put the last lookup back,
        // this time below the reply it belongs above, because the anchor is gone by then.
        if (loop == null || !loop.isBusy() || loop.isAffinityReviewBusy()) return;
        liveTool.update(document, loop.currentToolLabel(), loop.toolRunning(), streamingBubble);
    }

    private void flushStream() {
        Document statusDocument = getLinkedDocument();
        if (statusDocument == null || statusDocument.isDisposed()) return;
        try (Document.ContextScope ignored = Document.withContext(statusDocument)) {
        applyToolStatus(statusDocument);
        // A reply this page did not start is followed from the loop; it has no callbacks
        // to reach here, so it takes its own path.
        if (flushAttached(statusDocument)) return;
        // A turn this page did not start has no callback that reaches here - unprompted
        // speech, or a reply another surface asked for - so the page has to notice it
        // running and follow it. Without this the line was spoken and recorded while the
        // transcript in front of the player stayed empty.
        if (!attached && !busy) {
            com.minesystem.agent.AgentLoop running = AisysMod.getAgentLoop();
            if (running != null && running.isBusy() && !running.isAffinityReviewBusy()) {
                attachToRunningReply(statusDocument);
                if (attached) return;
            }
        }
        if (streamingBubble == null) return;
        Document document = statusDocument;

        List<String> finishedLines = new java.util.ArrayList<>();
        String text;
        synchronized (this) {
            int consumed = 0;
            for (LineBreak lineBreak : pendingBreaks) {
                int at = Math.max(0, Math.min(pending.length(), lineBreak.offset() - consumed));
                String streamedLine = pending.substring(0, at);
                // The line as she said it, when known, wins over what happened to stream.
                finishedLines.add(lineBreak.line() != null ? lineBreak.line() : streamedLine);
                pending.delete(0, at);
                consumed += at;
            }
            pendingBreaks.clear();
            text = pending.toString();
        }
        for (String line : finishedLines) {
            // The line is done: its bubble keeps it, and the next line starts a bubble of its own.
            com.minesystem.client.ui.ExpressionTagStream lineTags = new com.minesystem.client.ui.ExpressionTagStream();
            String lineExpression = lineTags.accept(line);
            if (lineExpression != null && !tagStream.isResolved())
                com.minesystem.client.ui.AisysPortraitStage.play(document, lineExpression);
            String lineVisible = lineTags.isResolved() ? lineTags.displayText(line) : line;
            if (!lineVisible.isBlank()) AisysChatUi.setMessageText(document, streamingBubble, lineVisible);
            lineBubbles.add(streamingBubble);
            lineTexts.add(lineVisible);
            streamingBubble = AisysChatUi.appendThinkingMessage(document, "ai");
            tagStream = new com.minesystem.client.ui.ExpressionTagStream();
            shown = "";
            // Lookups that ran between the two lines belong above the new one.
            if (renderTurnRecords(document)) turnBaseline = planSize();
        }
        // Once the turn is over, the final text wins outright. This used to prefer the
        // stream buffer whenever it was LONGER - but the store's copy is the cleaned one,
        // so cleaning a reply made it shorter and the raw version (with the model's
        // planning in it) was kept on screen.
        if (streamFinished && !streamFailed && finishedText != null) {
            tagStream = new com.minesystem.client.ui.ExpressionTagStream();
            // The terminal text is the whole turn; lines already in their own bubbles are not repeated.
            text = afterLines(finishedText, lineBubbles.size());
            if (!streamTruncated && !cancelled) {
                // The stored lines are the authoritative ones, one per bubble - including any that
                // never streamed, and the advice line the turn may have appended to the last.
                List<String> lines = turnLines();
                if (!lines.isEmpty()) text = settleLines(document, lines);
            }
        }

        // A leading [e:name] sets the portrait's expression. The parser also decides
        // how much of the reply is safe to show: while a tag could still be forming
        // it withholds the text, so a half-arrived tag never appears in the bubble.
        String expression = tagStream.accept(text);
        if (expression != null) {
            com.minesystem.client.ui.AisysPortraitStage.play(document, expression);
        }
        String visible = tagStream.displayText(text);
        boolean holding = tagStream.isHoldingBack(text);
        // While a tag may still be forming there is nothing safe to show, so the
        // thinking placeholder stays. Note this only skips the *display*: falling
        // through to finalisation below is what ends the turn, and returning here
        // would leave the request stuck as busy with the stop button showing.
        if (!(holding && visible.isEmpty()) && !visible.equals(shown)) {
            // The lookup row is deliberately not removed as the answer arrives: it is the
            // turn's permanent record, and dropping it here is what made it vanish at the
            // end of a turn. It is replaced by its recorded form at finalisation.
            shown = visible;
            AisysChatUi.setMessageText(document, streamingBubble, visible);
        }

        if (streamFinished && !finalized) {
            finalized = true;
            if (streamFailed) {
                // The reason belongs in the bubble: on this path the bubble is still the "thinking"
                // placeholder, so marking it and stopping there put the failure on screen as a red
                // 思考中 - the HTTP status or the broken connection was computed and then dropped.
                String reason = AisysChatUi.failureText(finishedText);
                if (streamingBubble == null) {
                    // A turn this page attached to may not have produced a bubble yet.
                    streamingBubble = AisysChatUi.appendMessage(document, "ai", reason);
                } else {
                    AisysChatUi.setMessageText(document, streamingBubble, reason);
                }
                AisysChatUi.markError(streamingBubble);
                AisysChatUi.setStatusKey(document, "minesystem.chat.status.error");
            } else if (streamTruncated) {
                if (visible.isBlank()) AisysChatUi.setMessageText(document, streamingBubble,
                        "回复达到模型输出上限，尚未完成。");
                AisysChatUi.setStatusKey(document, "minesystem.chat.status.truncated");
            } else if (cancelled) {
                if (visible.isBlank()) AisysChatUi.setMessageText(document, streamingBubble,
                        "回复已停止，尚未完成。");
                AisysChatUi.setStatusKey(document, "minesystem.chat.status.stopped");
            } else {
                AisysChatUi.setStatusKey(document, "minesystem.chat.status.ready");
            }
            // Every record this turn produced — tool rows and cards alike — drawn from the
            // transcript plan, above the reply that concluded it. Same code as a replayed
            // transcript, so the live view and the reopened view cannot drift.
            renderTurnRecords(document);
            streamingBubble = null;
            busy = false;
            cancelled = false;
            AisysChatUi.setStopping(document, false);
            refreshContext();
        }
        // The transcript grows as the reply streams, so keep the ring current.
        if (streamingBubble != null) refreshContext();
        }
    }

    private static int lengthOf(String value) {
        return value == null ? 0 : value.length();
    }

    /** Aborts the in-flight reply; the stream ends and the partial text stays. */
    private void stop() {
        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) return;
        cancelled = true;
        loop.cancel();
    }

    private void submit() {
        Document document = getLinkedDocument();
        if (document == null) return;
        if (AisysMod.getChatStore() != boundConversation || boundConversation == null
                || boundConversation.historyEpoch() != boundHistoryEpoch) {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.changed");
            return;
        }

        // Checked before reading the input: a submit while a reply is in flight
        // must stop it, and by then the input box is already empty.
        if (busy) {
            stop();
            return;
        }

        String text = AisysChatUi.readInput(document);
        List<ChatReference> references = referenceUi == null ? List.of() : referenceUi.references();
        if (text.isEmpty() && references.isEmpty()) return;

        AgentLoop loop = AisysMod.getAgentLoop();
        if (loop == null) {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.noagent");
            return;
        }
        if (loop.isAffinityReviewBusy()) {
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.thinking");
            return;
        }

        final List<ChatReference> resolved;
        try { resolved = ReferenceCatalog.resolveAll(references); }
        catch (RuntimeException | LinkageError unavailable) {
            AuiDom.setText(document.getElementById(AisysChatUi.STATUS_ID),
                    "引用对象已失效或暂不可用，请移除后重新选择；草稿已保留。");
            return;
        }

        busy = true;
        synchronized (this) {
            pending.setLength(0);
            pendingBreaks.clear();
            skipNextNewline = false;
            breaksRegistered = 0;
            linesEnded = 0;
            awaitingNextStart = false;
        }
        lineBubbles.clear();
        lineTexts.clear();
        shown = "";
        tagStream = new com.minesystem.client.ui.ExpressionTagStream();
        streamFinished = false;
        finishedText = null;
        streamFailed = false;
        streamTruncated = false;
        finalized = false;
        liveTool.clear(document);
        // Recorded before the bubble exists: the turn's own records are drawn from here
        // when it ends, so anything already on screen stays put.
        turnBaseline = planSize();
        turnTextBaseline = turnBaseline;

        // Speech-out: with TTS on, the reply's sentences are held until their
        // audio plays, so the bubble fills at speaking pace; stop cuts both.
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        AgentLoop.AgentCallback display = new AgentLoop.AgentCallback() {
            @Override
            public void onChunk(String delta) {
                if (delta == null || delta.isEmpty()) return;
                synchronized (AisysChatScreen.this) {
                    if (skipNextNewline && delta.startsWith("\n")) delta = delta.substring(1);
                    skipNextNewline = false;
                    pending.append(delta);
                }
            }

            @Override
            public void onLineEnd(String line) {
                synchronized (AisysChatScreen.this) {
                    linesEnded++;
                    // The live line is the one that ended: its bubble closes now, while she may still
                    // be looking something up, and a placeholder waits for whatever she says next.
                    // A line that ends after the next one already began was closed by that start.
                    if (linesEnded - 1 == breaksRegistered) {
                        pendingBreaks.add(new LineBreak(pending.length(), line));
                        breaksRegistered++;
                        awaitingNextStart = true;
                    }
                }
            }

            @Override
            public void onLineBreak(String expression) {
                synchronized (AisysChatScreen.this) {
                    if (awaitingNextStart) {
                        awaitingNextStart = false;
                    } else {
                        pendingBreaks.add(new LineBreak(pending.length(), null));
                        breaksRegistered++;
                    }
                    // The new line opens like a reply of its own, so the bubble's tag handling
                    // plays its expression and keeps the tag out of the text.
                    if (expression != null && !expression.isBlank()) pending.append("[e:").append(expression).append("] ");
                    skipNextNewline = true;
                }
            }

            @Override
            public void onComplete(String fullText) {
                finishedText = fullText;
                streamFinished = true;
            }

            @Override
            public void onError(String error) {
                finishedText = AisysChatUi.formatError(error);
                streamFailed = true;
                streamFinished = true;
            }

            @Override
            public void onCancelled(String partial) {
                cancelled = true;
                // Keep whatever the model had produced; flushStream finalises it.
                finishedText = partial;
                streamFinished = true;
            }

            @Override
            public void onTruncated(String partial) {
                // Real text, unfinished thought: kept and shown, but marked so the
                // player knows the answer was cut off rather than being that short.
                finishedText = partial;
                streamTruncated = true;
                streamFinished = true;
            }
        };
        boolean accepted = loop.sendReferencedMessage(text, resolved, boundConversation, boundHistoryEpoch,
                voice == null ? display : voice.gateReply(display));
        if (!accepted) {
            busy = false;
            AuiDom.setText(document.getElementById(AisysChatUi.STATUS_ID),
                    "当前无法发送（对话已变化或正在处理其他请求）；草稿已保留。");
            return;
        }
        try (Document.ContextScope ignored = Document.withContext(document)) {
            AisysChatUi.clearInput(document);
            ChatDrafts.remember(boundConversation, "");
            if (referenceUi != null) referenceUi.accepted();
            Element userBubble = AisysChatUi.appendMessage(document, "user", text);
            ChatReferenceUi.appendToMessage(document, userBubble, resolved);
            AisysChatUi.scrollToBottom(document);
            streamingBubble = AisysChatUi.appendThinkingMessage(document, "ai");
            AisysChatUi.setStatusKey(document, "minesystem.chat.status.thinking");
            AisysChatUi.setStopping(document, true);
        }
    }

    /**
     * Hands the IME back to IMBlocker explicitly: this screen is whitelisted
     * there (it has a text field), and IMBlocker's screen-close bookkeeping
     * does not see AUI's fields, so without this the IME can stay on into
     * gameplay and eat the movement keys.
     */
    @Override
    protected void onDocumentResized(Document document) {
        AisysPortraitStage.tick(document);
    }

    @Override
    public void onClose() {
        closeWebChat();
        super.onClose();
        com.minesystem.client.AisysImeCompat.forceImeOff();
    }
}
