package com.minesystem.client;

import com.minesystem.AisysMod;
import com.minesystem.client.ui.AisysGoalsUi;
import com.minesystem.client.ui.AutoPlanningUi;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalPresentation;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.function.BiConsumer;

/** Read-only goal-line browser; activation is a separate, explicit action. */
@OnlyIn(Dist.CLIENT)
public class AisysGoalsScreen extends AisysGuiScreen {
    public static final String PAGE = "screens/goals.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static BiConsumer<String, String> assignHandler = AisysPanels::askGoal;
    private net.minecraft.client.multiplayer.ClientLevel boundWorld;
    private Document liveDocument;
    private String pendingActivation = "";
    private CompanionState routeOwner;
    private boolean routeVisible;
    private boolean autoJumpPending;

    /** Integration callback: goalSetId, goalId. The host decides how to open a chat draft. */
    public static void setAssignHandler(BiConsumer<String, String> handler) {
        assignHandler = handler == null ? AisysPanels::askGoal : handler;
    }

    public AisysGoalsScreen() {
        super(PAGE);
        autoJumpPending = AisysGoalsUi.focusedNodeId() == null;
        AisysGoalsUi.resetDefaultTab();
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    public static void open() {
        net.minecraft.client.Minecraft.getInstance().execute(() ->
                com.minesystem.client.ui.AuiPageTransition.navigate(AisysGoalsScreen::new, ""));
    }

    private int routeTicks;

    /** While the route panel is open its analysis line counts the seconds; once a second is enough. */
    @Override
    public void tick() {
        super.tick();
        if (!routeVisible || ++routeTicks % 20 != 0) return;
        Document document = getLinkedDocument();
        if (live(document)) renderPackRoute(document);
    }

    public void refreshProgress() {
        Document document = getLinkedDocument();
        if (document != null && document == liveDocument && !document.isDisposed()) render(document);
    }

    @Override protected void init() {
        super.init();
        Document document = getLinkedDocument();
        liveDocument = document;
        if (document == null) { LOGGER.warn("[minesystem] goals page missing: {}", PAGE); return; }
        if (!markDocumentInitialized(document)) return;
        // The roadmap is in front of the player: the dock's goal notices have been seen.
        NoticeFeed.seenPanel(com.minesystem.chat.PanelLink.GOALS);
        boundWorld = net.minecraft.client.Minecraft.getInstance().level;
        routeOwner = state();
        AisysGoalsUi.localize(document);
        AisysGoalsUi.showPackRoute(document, routeVisible);
        Element close = AisysGoalsUi.byId(document, AisysGoalsUi.CLOSE_ID);
        if (close != null) close.addEventListener("click", event -> onClose());
        Element route = AisysGoalsUi.byId(document, AisysGoalsUi.PACK_ROUTE_ID);
        if (route != null) route.addEventListener("click", event -> {
            if (!live(document)) return;
            routeVisible = !routeVisible;
            AisysGoalsUi.showPackRoute(document, routeVisible);
            if (routeVisible) renderPackRoute(document);
        });
        Element autoPlanToggle = AisysGoalsUi.byId(document, AisysGoalsUi.AUTO_PLAN_TOGGLE_ID);
        if (autoPlanToggle != null) autoPlanToggle.addEventListener("click", event -> {
            if (!live(document)) return;
            AutoPlanningUi.Status next = AutoPlanningUi.toggle(state());
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t(switch (next) {
                case ENABLED -> "minesystem.autoplan.status.enabled";
                case PAUSED -> "minesystem.autoplan.status.paused";
                case UNAVAILABLE -> "minesystem.autoplan.status.failed";
            }));
            render(document);
            if (routeVisible) renderPackRoute(document);
        });
        for (GoalPresentation.Tab tab : GoalPresentation.Tab.values()) {
            Element button = AisysGoalsUi.byId(document, AisysGoalsUi.tabButtonId(tab));
            if (button != null) button.addEventListener("click", event -> {
                if (live(document)) {
                    autoJumpPending = false;
                    AisysGoalsUi.focusNode(null);
                    AisysGoalsUi.selectTab(tab);
                    render(document);
                }
            });
        }
        Element jumpRecent = AisysGoalsUi.byId(document, AisysGoalsUi.JUMP_RECENT_ID);
        if (jumpRecent != null) jumpRecent.addEventListener("click", event -> {
            if (!live(document)) return;
            autoJumpPending = false;
            GoalSet currentSet = GoalRegistry.find(AisysGoalsUi.selectedSetId());
            GoalProgress progress = currentSet == null ? null : ClientGoalMirror.viewProgress(currentSet.id, state());
            if (currentSet != null && progress != null && AisysGoalsUi.jumpToLatestCompleted(currentSet, progress)) {
                render(document);
            }
        });
        Element sets = AisysGoalsUi.byId(document, AisysGoalsUi.SETS_ID);
        if (sets != null) sets.addEventListener("click", event -> {
            if (!live(document) || !(event.target instanceof Element target)) return;
            String chapterId = AisysGoalsUi.pickedChapter(target);
            if (chapterId != null) {
                autoJumpPending = false;
                AisysGoalsUi.selectChapter(chapterId);
                AisysGoalsUi.focusNode(null);
                AisysGoalsUi.resetDefaultTab();
                render(document);
                return;
            }
            String setId = AisysGoalsUi.pickedSet(target);
            if (setId != null) {
                autoJumpPending = false;
                selectSet(document, setId);
            }
        });
        Element activate = AisysGoalsUi.byId(document, AisysGoalsUi.ACTIVATE_ID);
        if (activate != null) activate.addEventListener("click", event -> {
            if (!live(document) || !pendingActivation.isEmpty()) return;
            String id = AisysGoalsUi.selectedSetId();
            CompanionState state = state();
            if (state == null || id == null || id.isBlank() || id.equals(state.goals().goalSetId)) return;
            if (!ClientQuestAuthority.canReachServer()) {
                AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.switchOffline"));
                return;
            }
            pendingActivation = id;
            if (!ClientGoalMirror.send(id, "", "activate", "", 0)) {
                pendingActivation = "";
                AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.switchNotSent"));
                return;
            }
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.switching"));
            render(document);
        });
        Element graph = AisysGoalsUi.byId(document, AisysGoalsUi.GRAPH_ID);
        if (graph != null) graph.addEventListener("click", event -> {
            if (!live(document) || !(event.target instanceof Element target)) return;
            String nodeId = AisysGoalsUi.pickedNode(target);
            if (nodeId != null) focusNode(document, nodeId);
        });
        Element detail = AisysGoalsUi.byId(document, AisysGoalsUi.DETAIL_ID);
        if (detail != null) detail.addEventListener("click", event -> {
            if (!live(document) || !(event.target instanceof Element target)) return;
            String nodeId = AisysGoalsUi.pickedNode(target);
            String branch = AisysGoalsUi.pickedBranch(target);
            if (branch != null && nodeId != null) { chooseBranch(document, branch, nodeId); return; }
            String claimNode = AisysGoalsUi.attribute(target, "data-claim-node");
            String reward = AisysGoalsUi.attribute(target, "data-reward");
            if (claimNode != null && reward != null) {
                ClientGoalMirror.claim(AisysGoalsUi.selectedSetId(), claimNode, reward);
                return;
            }
            String ftbId = AisysGoalsUi.attribute(target, "data-ftb");
            if (ftbId != null) {
                if (!com.minesystem.compat.ftb.FtbNavigation.open(ftbId))
                    AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.ftbClosed"));
                return;
            }
            String assign = AisysGoalsUi.attribute(target, "data-assign");
            if (assign != null) {
                assignHandler.accept(AisysGoalsUi.selectedSetId(), assign);
                return;
            }
            if (nodeId != null) focusNode(document, nodeId);
        });
        render(document);
        String selectedId = AisysGoalsUi.selectedSetId();
        GoalSet initial = selectedId == null || selectedId.isBlank()
                ? GoalRegistry.find(state() == null || state().goals() == null ? "" : state().goals().goalSetId)
                : GoalRegistry.find(selectedId);
        if (initial == null) initial = GoalRegistry.available().values().stream().findFirst().orElse(null);
        if (initial != null) selectSet(document, initial.id);
    }

    @Override public void render(net.minecraft.client.gui.GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (routeVisible && state() != routeOwner)
            AisysGoalsUi.renderPackRoute(getLinkedDocument(), null, null);
        if (live(getLinkedDocument())) {
            // Panel height first (it takes effect at the next layout), then canvas storage and star positions.
            AisysGoalsUi.fitGraphHeight(getLinkedDocument());
            AisysGoalsUi.fitGraph(getLinkedDocument());
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        AisysGoalsUi.revealFocused(getLinkedDocument());
    }

    private boolean live(Document document) {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        return document != null && document == liveDocument && !document.isDisposed()
                && minecraft != null && minecraft.screen == this && minecraft.level == boundWorld;
    }
    private static CompanionState state() { return AisysMod.companion() == null ? null : AisysMod.companion().state(); }

    private void renderPackRoute(Document document) {
        CompanionState owner = state() == routeOwner ? routeOwner : null;
        AisysGoalsUi.renderPackRoute(document, owner, owner == null || owner.goals() == null
                ? null : GoalRegistry.find(owner.goals().goalSetId));
    }

    private void selectSet(Document document, String setId) {
        GoalSet set = GoalRegistry.find(setId);
        if (set == null) { AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.unknownLine", setId)); return; }
        if (!setId.equals(AisysGoalsUi.selectedSetId())) AisysGoalsUi.selectSet(set);
        boolean requested = ClientGoalMirror.requestView(setId);
        render(document);
        if (!requested && !ClientGoalMirror.hasView(setId, state()))
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.noProjection"));
    }

    private void focusNode(Document document, String nodeId) {
        autoJumpPending = false;
        GoalSet set = GoalRegistry.find(AisysGoalsUi.selectedSetId());
        if (set == null || set.node(nodeId) == null) {
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.unknownGoal", nodeId));
            return;
        }
        BaseGoal goal = set.node(nodeId);
        AisysGoalsUi.selectChapter(goal.chapter);
        GoalProgress progress = ClientGoalMirror.viewProgress(set.id, state());
        AisysGoalsUi.selectTab(GoalPresentation.tabFor(goal, progress,
                reward -> ClientGoalMirror.status(set.id, goal, reward),
                ClientGoalMirror.ftbUnclaimed(set.id, goal.id)));
        AisysGoalsUi.focusNode(nodeId);
        render(document);
    }

    private void chooseBranch(Document document, String group, String nodeId) {
        GoalSet set = GoalRegistry.find(AisysGoalsUi.selectedSetId());
        GoalProgress progress = set == null ? null : ClientGoalMirror.viewProgress(set.id, state());
        BaseGoal goal = set == null ? null : set.node(nodeId);
        if (goal == null || !group.equals(goal.branch) || progress == null
                || !progress.branchOptions(set, group).contains(goal)) {
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.branchStale"));
            return;
        }
        if (!ClientQuestAuthority.canReachServer()) {
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.branchOffline"));
            return;
        }
        if (!ClientGoalMirror.send(set.id, nodeId, "branch", group, 0)) {
            AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.branchNotSent"));
            return;
        }
        AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.branchSaving"));
    }

    private void render(Document document) {
        if (!live(document)) return;
        if (routeVisible) renderPackRoute(document);
        CompanionState state = state();
        AutoPlanningUi.paintButton(
                AisysGoalsUi.byId(document, AisysGoalsUi.AUTO_PLAN_TOGGLE_ID),
                AutoPlanningUi.readStatus(state));
        String selectedId = AisysGoalsUi.selectedSetId();
        GoalSet set = selectedId == null || selectedId.isBlank() ? null : GoalRegistry.find(selectedId);
        if (set == null && (selectedId == null || selectedId.isBlank())) {
            if (state != null && state.goals() != null) set = GoalRegistry.find(state.goals().goalSetId);
            if (set == null) set = GoalRegistry.available().values().stream().findFirst().orElse(null);
        }
        if (set != null && (selectedId == null || selectedId.isBlank())) AisysGoalsUi.selectSet(set);
        if (set == null) {
            AisysGoalsUi.renderSetList(document, state, null, null);
            if (selectedId != null && !selectedId.isBlank())
                AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.unknownLine", selectedId));
            AisysGoalsUi.renderDetail(document, null, null);
            return;
        }
        if (AisysGoalsUi.selectedChapter() == null && !set.chaptersInOrder().isEmpty())
            AisysGoalsUi.selectChapter(set.chaptersInOrder().get(0).id);
        GoalProgress progress = ClientGoalMirror.viewProgress(set.id, state);
        if (!ClientGoalMirror.hasView(set.id, state)) progress = null;
        if (autoJumpPending && progress != null) {
            if (AisysGoalsUi.focusedNodeId() == null) {
                AisysGoalsUi.jumpToLatestCompleted(set, progress);
            }
            BaseGoal focused = AisysGoalsUi.focusedNodeId() == null ? null : set.node(AisysGoalsUi.focusedNodeId());
            boolean focusedUnclaimed = focused != null && ClientGoalMirror.hasUnclaimedRewards(set.id, focused, progress);
            if (focusedUnclaimed || !AisysGoalsUi.hasSyncingCompletedGoals(set, progress)) {
                autoJumpPending = false;
            } else {
                // FTB reward states are still arriving: stay armed so the incoming snapshot can jump
                // directly to an unclaimed goal if one turns out to be waiting for collection.
                AisysGoalsUi.focusNode(null);
            }
        }
        AisysGoalsUi.renderSetList(document, state, set, progress);
        AisysGoalsUi.renderJumpRecentButton(document, set, progress);
        AisysGoalsUi.renderDetail(document, set, progress);
        Element activate = AisysGoalsUi.byId(document, AisysGoalsUi.ACTIVATE_ID);
        if (activate != null) {
            boolean active = state != null && state.goals() != null && set.id.equals(state.goals().goalSetId);
            if (active || !pendingActivation.isEmpty()) activate.setAttribute("disabled", "disabled");
            else activate.removeAttribute("disabled");
            activate.setTextContent(AisysGoalsUi.t(active ? "minesystem.goals.screen.isCurrent"
                    : pendingActivation.equals(set.id) ? "minesystem.goals.screen.verifying" : "minesystem.goals.screen.makeCurrent"));
        }
        AisysGoalsUi.revealFocused(document);
    }

    /** Called by the existing goal-operation result packet; stale documents are ignored. */
    public void onOperationResult(com.minesystem.net.QuestOperationResultPacket packet) {
        if (packet == null) return;
        Document document = getLinkedDocument();
        if (!live(document)) return;
        if ("activate".equals(packet.operation()) && !pendingActivation.isEmpty()
                && pendingActivation.equals(packet.questId())) {
            String activating = pendingActivation;
            pendingActivation = "";
            if (packet.success()) {
                CompanionState state = state();
                GoalProgress progress = ClientGoalMirror.viewProgress(activating, state);
                if (state != null && progress != null && activating.equals(progress.goalSetId)) {
                    state.setGoals(progress);
                    state.saveWorld();
                    AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.switched"));
                } else AisysGoalsUi.setStatus(document, AisysGoalsUi.t("minesystem.goals.screen.switchedNoSnapshot"));
            } else AisysGoalsUi.setStatus(document, packet.reason());
            render(document);
            return;
        }
        if (AisysGoalsUi.selectedSetId().equals(packet.questId())) AisysGoalsUi.setStatus(document, packet.reason());
        refreshProgress();
    }
}
