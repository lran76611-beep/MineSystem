package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.chat.CardConversationSource;
import com.minesystem.chat.ChatStore;
import com.minesystem.chat.TranscriptPlan;
import com.minesystem.client.ui.AisysChatUi;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.SourceConversationUi;
import com.minesystem.client.ui.ToolChainDecoration;
import com.sighs.apricityui.init.Document;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** The selected card's real transcript, isolated from live sends and read receipts. */
@OnlyIn(Dist.CLIENT)
public final class AisysSourceConversationScreen extends AisysGuiScreen {
    private static final ThreadPoolExecutor LOOKUPS = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                Thread thread = new Thread(task, "aisys-card-source");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());
    private final ChatStore conversation;
    private final String cardId;
    private volatile long generation;
    private CardConversationSource.Located located;
    private boolean searching;
    private boolean focusPending;
    private int focusAttempts;
    private boolean invalidated;
    private long beforeOffset;
    private boolean hasOlder;
    private final java.util.List<com.google.gson.JsonObject> rows = new ArrayList<>();

    public AisysSourceConversationScreen(ChatStore conversation, String cardId) {
        super(AisysChatScreen.PAGE);
        this.conversation = conversation;
        this.cardId = cardId;
        setPauseGame(false);
    }

    @Override protected void init() {
        if (isDocumentInitialized(getLinkedDocument())) {
            super.init();
            return;
        }
        generation++;
        searching = false;
        invalidated = false;
        focusAttempts = 0;
        super.init();
        Document document = getLinkedDocument();
        if (document == null) return;
        if (!markDocumentInitialized(document)) return;
        SourceConversationUi.prepare(document,
                () -> com.minesystem.client.ui.AuiPageTransition.navigate(AisysChatScreen::new, ""),
                this::onClose);
        AisysChatUi.bindOlderHistory(document, this::loadOlder);
        if (located != null && located.isCurrent(conversation) && AisysMod.getChatStore() == conversation) {
            AisysChatUi.renderEntries(document, TranscriptPlan.of(rows), null);
            focusPending = true;
            AisysChatUi.setStatusKey(document, "minesystem.chat.source.ready");
        } else startLookup(document);
    }

    private boolean current(Document document, long token) {
        return !invalidated && token == generation && document == getLinkedDocument() && !document.isDisposed()
                && AisysMod.getChatStore() == conversation && Minecraft.getInstance().screen == this;
    }

    private void startLookup(Document document) {
        if (searching || conversation == null || AisysMod.getChatStore() != conversation) return;
        searching = true;
        long token = generation;
        LOOKUPS.execute(() -> {
            CardConversationSource.Located found;
            try {
                found = CardConversationSource.find(conversation, cardId, () -> token != generation);
            } catch (RuntimeException failure) {
                found = null;
            }
            CardConversationSource.Located result = found;
            Minecraft.getInstance().execute(() -> {
                if (!current(document, token)) return;
                searching = false;
                if (result == null || !result.isCurrent(conversation)) {
                    AisysChatUi.setStatusKey(document, "minesystem.chat.source.missing");
                    return;
                }
                located = result;
                rows.clear();
                rows.addAll(result.page().messages());
                beforeOffset = result.page().beforeOffset();
                hasOlder = result.page().hasOlder();
                AisysChatUi.renderEntries(document, TranscriptPlan.of(rows), null);
                focusPending = true;
                AisysChatUi.setStatusKey(document, "minesystem.chat.source.ready");
            });
        });
    }

    private void loadOlder() {
        Document document = getLinkedDocument();
        if (document == null || document.isDisposed() || !hasOlder || located == null
                || !located.isCurrent(conversation) || AisysMod.getChatStore() != conversation) return;
        AisysChatUi.preserveScrollAnchor(document);
        ChatStore.DisplayPage page = conversation.readDisplayPage(beforeOffset);
        beforeOffset = page.beforeOffset();
        hasOlder = page.hasOlder();
        rows.addAll(0, page.messages());
        if (AisysChatUi.prependEntries(document, TranscriptPlan.of(page.messages())) == 0)
            AisysChatUi.releaseScrollAnchor(document);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Document document = getLinkedDocument();
        if (!invalidated && (AisysMod.getChatStore() != conversation
                || (located != null && !located.isCurrent(conversation)))) {
            generation++;
            invalidated = true;
            searching = false;
            focusPending = false;
            hasOlder = false;
            rows.clear();
            if (document != null && !document.isDisposed()) {
                var messages = document.getElementById(AisysChatUi.MESSAGES_ID);
                if (messages != null) Document.runWithContext(document, () -> {
                    messages.setTextContent(""); AuiDom.childrenChanged(messages);
                });
                AisysChatUi.setStatusKey(document, "minesystem.chat.source.missing");
            }
        } else if (!invalidated && document != null && !document.isDisposed()) {
            if (focusPending) {
                boolean focused = AisysChatUi.focusCard(document, cardId);
                focusPending = !focused && ++focusAttempts < 8;
            }
            AisysChatUi.keepScrolledToBottom(document);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        ToolChainDecoration.render(graphics, document);
    }

    @Override public void removed() {
        generation++;
        super.removed();
    }
}
