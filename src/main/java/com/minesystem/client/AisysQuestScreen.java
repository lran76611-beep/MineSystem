package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysQuestUi;
import com.minesystem.client.ui.AutoPlanningUi;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import com.minesystem.client.ui.AbandonConfirmation;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Hosts the task workflow; server snapshots own lifecycle and progress. */
@OnlyIn(Dist.CLIENT)
public class AisysQuestScreen extends AisysGuiScreen {
    public static final String PAGE = "screens/quests.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static Consumer<Quest> askHandler = AisysPanels::askQuest;
    private static BiConsumer<String, String> goalHandler = AisysPanels::goal;
    private static Consumer<String> cardHandler = cardId -> AisysPanels.card(
            cardId, Component.translatable("minesystem.cards.origin.quest").getString(), false);
    private final AbandonConfirmation abandonConfirmation = new AbandonConfirmation();
    private net.minecraft.client.multiplayer.ClientLevel boundWorld;
    private QuestStore boundStore;
    private Document liveDocument;
    private boolean refreshPending;
    private String pendingRefreshId = "";

    /** Main integration callback for drafting a task follow-up; no action is sent automatically. */
    public static void setAskHandler(Consumer<Quest> handler) {
        askHandler = handler == null ? AisysPanels::askQuest : handler;
    }
    /** Main integration callback: goalSetId, goalId. */
    public static void setGoalHandler(BiConsumer<String, String> handler) {
        goalHandler = handler == null ? AisysPanels::goal : handler;
    }
    /** Main integration callback: cardId. */
    public static void setCardHandler(Consumer<String> handler) {
        cardHandler = handler == null
                ? cardId -> AisysPanels.card(cardId, Component.translatable("minesystem.cards.origin.quest").getString(), false)
                : handler;
    }

    public AisysQuestScreen() {
        super(PAGE);
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    @Override protected void init() {
        super.init();
        Document document = getLinkedDocument();
        liveDocument = document;
        if (document == null) { LOGGER.warn("[minesystem] quest page missing: {}", PAGE); return; }
        if (!markDocumentInitialized(document)) return;
        // The quest board is in front of the player: the dock's quest notices have been seen.
        NoticeFeed.seenPanel(com.minesystem.chat.PanelLink.QUESTS);
        boundWorld = net.minecraft.client.Minecraft.getInstance().level;
        boundStore = QuestStore.forCurrentWorld();
        Element title = AisysQuestUi.byId(document, AisysQuestUi.TITLE_ID);
        if (title != null) title.setTextContent(Component.translatable("minesystem.quests.title").getString());
        Element refresh = AisysQuestUi.byId(document, AisysQuestUi.REFRESH_ID);
        if (refresh != null) {
            refresh.setTextContent(Component.translatable("minesystem.quests.refresh").getString());
            refresh.addEventListener("click", event -> requestRefresh(document));
        }
        Element autoPlanToggle = AisysQuestUi.byId(document, AisysQuestUi.AUTO_PLAN_TOGGLE_ID);
        if (autoPlanToggle != null) {
            AutoPlanningUi.paintButton(autoPlanToggle, AutoPlanningUi.readStatus(companionState()));
            autoPlanToggle.addEventListener("click", event -> {
                if (!live(document)) return;
                AutoPlanningUi.Status next = AutoPlanningUi.toggle(companionState());
                AuiStatus(document, AisysQuestUi.t(switch (next) {
                    case ENABLED -> "minesystem.autoplan.status.enabled";
                    case PAUSED -> "minesystem.autoplan.status.paused";
                    case UNAVAILABLE -> "minesystem.autoplan.status.failed";
                }));
                AutoPlanningUi.paintButton(autoPlanToggle, AutoPlanningUi.readStatus(companionState()));
            });
        }
        Element close = AisysQuestUi.byId(document, AisysQuestUi.CLOSE_ID);
        if (close != null) {
            // A round "×" like every other page; the word stays as its accessible label.
            close.setTextContent("×");
            close.setAttribute("aria-label", Component.translatable("minesystem.quests.close").getString());
            close.addEventListener("click", event -> onClose());
        }
        Element list = AisysQuestUi.byId(document, AisysQuestUi.QUESTS_ID);
        if (list != null) list.addEventListener("click", event -> onListClick(document, event.target));
        render(document);
        if (!ClientQuestAuthority.canReachServer())
            AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.cached"));
    }

    @Override public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        AisysQuestUi.revealFocused(getLinkedDocument());
    }

    private boolean live(Document document) {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        return document != null && document == liveDocument && !document.isDisposed()
                && minecraft != null && minecraft.screen == this
                && minecraft.level == boundWorld && boundWorld != null && boundStore != null
                && boundStore == QuestStore.forCurrentWorld();
    }

    static boolean currentOwner(Object boundWorld, Object activeWorld,
                                QuestStore boundStore, QuestStore activeStore) {
        return boundWorld != null && boundWorld == activeWorld
                && boundStore != null && boundStore == activeStore;
    }

    static boolean taskActionCurrent(Object boundWorld, Object activeWorld,
                                     QuestStore boundStore, QuestStore activeStore,
                                     String taskId, long token) {
        return currentOwner(boundWorld, activeWorld, boundStore, activeStore)
                && boundStore.matchesTask(taskId, token);
    }

    private void onListClick(Document document, Object eventTarget) {
        if (!live(document) || !(eventTarget instanceof Element target)) return;
        if (AisysQuestUi.attribute(target, "data-done-toggle") != null) {
            AisysQuestUi.toggleCompleted(); render(document); return;
        }
        String taskId = AisysQuestUi.attribute(target, "data-task-id");
        String tokenText = AisysQuestUi.attribute(target, "data-task-token");
        long taskToken;
        try { taskToken = tokenText == null ? -1L : Long.parseLong(tokenText); }
        catch (NumberFormatException invalid) { taskToken = -1L; }
        if (taskId == null && tokenText == null) return;
        if (taskId == null || !taskActionCurrent(boundWorld,
                net.minecraft.client.Minecraft.getInstance().level, boundStore,
                QuestStore.forCurrentWorld(), taskId, taskToken)) {
            AuiStatus(document, Component.translatable("minesystem.quests.trackStale").getString());
            return;
        }

        String trackId = AisysQuestUi.attribute(target, "data-track");
        if (trackId != null) {
            QuestStore.TrackingResult result = trackId.equals(taskId)
                    ? boundStore.toggleTrackedTask(trackId, taskToken) : QuestStore.TrackingResult.STALE;
            String key = switch (result) {
                case TRACKED -> "minesystem.quests.trackSaved";
                case UNTRACKED -> "minesystem.quests.untrackSaved";
                case NOT_TRACKABLE -> "minesystem.quests.trackUnavailable";
                case PERSISTENCE_FAILED -> "minesystem.quests.trackPersistenceFailed";
                case STALE -> "minesystem.quests.trackStale";
            };
            AuiStatus(document, Component.translatable(key).getString());
            render(document);
            return;
        }

        String goalId = AisysQuestUi.attribute(target, "data-goal");
        if (goalId != null) {
            String setId = AisysQuestUi.attribute(target, "data-goal-set");
            GoalSet set = GoalRegistry.find(setId);
            BaseGoal goal = set == null ? null : set.node(goalId);
            if (goal == null) { AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.goalMissing", setId + " / " + goalId)); return; }
            goalHandler.accept(setId, goalId);
            return;
        }
        String cardId = AisysQuestUi.attribute(target, "data-card-id");
        if (cardId != null && !cardId.isBlank()) {
            cardHandler.accept(cardId);
            return;
        }
        String askId = AisysQuestUi.attribute(target, "data-ask");
        if (askId != null) {
            Quest quest = boundStore.get(askId);
            if (!askId.equals(taskId) || quest == null || quest.isAbandoned()) {
                AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.taskMissing", askId)); return;
            }
            askHandler.accept(quest);
            return;
        }
        String abandonId = AisysQuestUi.attribute(target, "data-abandon");
        if (abandonId != null) abandon(document, abandonId, taskToken);
    }

    private void abandon(Document document, String questId, long taskToken) {
        if (!live(document) || !taskActionCurrent(boundWorld,
                net.minecraft.client.Minecraft.getInstance().level, boundStore,
                QuestStore.forCurrentWorld(), questId, taskToken)) {
            AuiStatus(document, Component.translatable("minesystem.quests.trackStale").getString());
            return;
        }
        Quest quest = boundStore.get(questId);
        if (quest == null || quest.isAbandoned()) { AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.taskMissing", questId)); return; }
        if (quest.doneAt > 0L) { AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonDone")); return; }
        long now = System.currentTimeMillis();
        String confirmKey = abandonConfirmationKey(questId, taskToken);
        if (!abandonConfirmation.confirmOrArm(confirmKey, now)) {
            ClientQuestMirror.markAbandonConfirm(questId);
            AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonConfirm"));
            render(document);
            return;
        }
        if (!ClientQuestAuthority.canReachServer()) {
            ClientQuestMirror.setAbandonError(questId, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.offline"));
            AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonOffline"));
            render(document);
            return;
        }
        ClientQuestMirror.markAbandonPending(questId);
        if (!ClientQuestAuthority.abandonQuest(questId))
            ClientQuestMirror.setAbandonError(questId, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonNotSent"));
        else AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonSent"));
        render(document);
    }

    private static String abandonConfirmationKey(String questId, long taskToken) {
        return questId + "::" + taskToken;
    }

    private void requestRefresh(Document document) {
        if (!live(document) || refreshPending) return;
        if (!ClientQuestAuthority.canReachServer()) {
            AuiStatus(document, ClientQuestMirror.absentReason());
            return;
        }
        String requestId = java.util.UUID.randomUUID().toString();
        refreshPending = ClientQuestAuthority.requestRefresh(requestId);
        pendingRefreshId = refreshPending ? requestId : "";
        if (refreshPending) AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.refreshing"));
        else AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.refreshNotSent"));
        render(document);
    }

    private void render(Document document) {
        if (!live(document)) return;
        try { AisysQuestUi.render(document, boundStore); }
        catch (Exception e) { LOGGER.error("[minesystem] failed to render quests", e); }
        Element refresh = AisysQuestUi.byId(document, AisysQuestUi.REFRESH_ID);
        if (refresh != null) {
            refresh.setTextContent(refreshPending ? com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.refreshWaiting") : Component.translatable("minesystem.quests.refresh").getString());
            if (refreshPending) refresh.setAttribute("disabled", "disabled"); else refresh.removeAttribute("disabled");
        }
        AutoPlanningUi.paintButton(
                AisysQuestUi.byId(document, AisysQuestUi.AUTO_PLAN_TOGGLE_ID),
                AutoPlanningUi.readStatus(companionState()));
    }

    private static com.minesystem.state.CompanionState companionState() {
        return AisysMod.companion() == null ? null : AisysMod.companion().state();
    }

    /** Called after a complete authoritative snapshot has replaced the local cache. */
    public void onServerSnapshot(String responseId) {
        Document document = getLinkedDocument();
        if (!live(document)) return;
        if (refreshPending && pendingRefreshId.equals(responseId)) {
            refreshPending = false;
            pendingRefreshId = "";
            AuiStatus(document, com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.refreshed"));
        }
        abandonConfirmation.retain(key -> {
            int separator = key.lastIndexOf("::");
            if (separator <= 0 || boundStore == null) return false;
            String id = key.substring(0, separator);
            long token;
            try { token = Long.parseLong(key.substring(separator + 2)); }
            catch (NumberFormatException invalid) { return false; }
            Quest quest = boundStore.get(id);
            return boundStore.matchesTask(id, token) && quest != null
                    && !quest.isAbandoned() && quest.doneAt == 0L;
        });
        render(document);
    }

    /** Called for operation results; only pending task requests update lifecycle state. */
    public void onOperationResult(com.minesystem.net.QuestOperationResultPacket packet) {
        if (packet == null) return;
        Document document = getLinkedDocument();
        if (!live(document)) return;
        if ("abandon".equals(packet.operation())) {
            if (ClientQuestMirror.abandonState(packet.questId()).equals("success")
                    || ClientQuestMirror.abandonState(packet.questId()).startsWith("error:")) {
                AuiStatus(document, packet.success() ? com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonConfirmed")
                        : com.minesystem.client.ui.AisysQuestUi.t("minesystem.task.page.abandonFailed", packet.reason()));
            }
        } else if (!packet.success()) AuiStatus(document, packet.reason());
        render(document);
    }

    private static void AuiStatus(Document document, String message) {
        Element status = AisysQuestUi.byId(document, AisysQuestUi.STATUS_ID);
        if (status != null) com.minesystem.client.ui.AuiDom.setText(status, message);
    }
}
