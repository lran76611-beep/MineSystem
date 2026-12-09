package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import com.minesystem.compat.ftb.FtbNavigation;
import com.minesystem.client.ui.AisysCardsUi;
import com.minesystem.client.ui.AisysGoalsUi;
import com.minesystem.client.ui.AisysQuestUi;
import com.minesystem.client.ui.AuiPageTransition;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * Opens one of the mod's panels, focused on an entry.
 *
 * <p>The single place that knows which panel name is which screen, so the three ways in - a typed
 * command, a relayed click, and the notice channel's own links - cannot disagree about where
 * {@code cards} goes.
 *
 * <p>Called on the client thread: the packet handler enqueues, and commands already run there. A
 * panel name that is not ours is logged and ignored rather than thrown - it arrives from a
 * string, and a bad one must not be able to crash a client.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysPanels {

    private static final Logger LOGGER = LogUtils.getLogger();

    private AisysPanels() {
    }

    public static boolean sourceConversation(String cardId) {
        Minecraft minecraft = Minecraft.getInstance();
        var conversation = com.minesystem.AisysMod.getChatStore();
        if (minecraft == null || conversation == null || cardId == null || cardId.isBlank()) return false;
        AuiPageTransition.navigate(() -> new AisysSourceConversationScreen(conversation, cardId), "");
        return true;
    }

    /**
     * Opens the card library on one card, clearing filters so it is listed.
     *
     * @param origin shown above the card ("来自：…"), or null
     * @param returnToChat whether closing the library reopens the chat page (opened from the transcript)
     */
    public static boolean card(String cardId, String origin, boolean returnToChat) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || cardId == null || cardId.isBlank()
                || com.minesystem.knowledge.CardStore.get(cardId) == null) return false;
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.select(cardId);
        AuiPageTransition.navigate(() -> new AisysCardsScreen(returnToChat, origin, false), "");
        return true;
    }

    /** Opens the card library filtered to unread cards, on the most recent one. */
    public static boolean unreadCards(String origin) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return false;
        var unread = com.minesystem.knowledge.CardStore.unreadCards();
        AisysCardsUi.setQuery("");
        AisysCardsUi.clearTags();
        AisysCardsUi.select(unread.isEmpty() ? null : unread.get(0).id);
        AuiPageTransition.navigate(() -> new AisysCardsScreen(false, origin, !unread.isEmpty()), "");
        return true;
    }

    /** Explicit navigation adds real selected-entry context without issuing a model request. */
    public static boolean ask(String question) {
        Minecraft minecraft = Minecraft.getInstance();
        var conversation = com.minesystem.AisysMod.getChatStore();
        if (minecraft == null || conversation == null || question == null || question.isBlank()) return false;
        AuiPageTransition.navigate(() -> AisysChatScreen.withQuestion(conversation, question), "");
        return true;
    }

    public static boolean askGoal(String goalSetId, String goalId) {
        var set = com.minesystem.goals.GoalRegistry.find(goalSetId);
        var goal = set == null ? null : set.node(goalId);
        if (goal == null) {
            ClientGoalMirror.tell(net.minecraft.network.chat.Component.translatable("minesystem.panels.goal.missing").getString());
            return false;
        }
        return ask(net.minecraft.network.chat.Component.translatable("minesystem.chat.question.goal",
                set.title, set.id, goal.title, goal.id, goal.desc).getString());
    }

    public static boolean askQuest(com.minesystem.tasks.Quest selected) {
        var current = selected == null ? null : com.minesystem.tasks.QuestStore.forCurrentWorld().get(selected.id);
        if (current == null || current != selected || current.isAbandoned()) {
            ClientGoalMirror.tell(net.minecraft.network.chat.Component.translatable("minesystem.panels.quest.missing").getString());
            return false;
        }
        return ask(net.minecraft.network.chat.Component.translatable("minesystem.chat.question.quest",
                current.title, current.id, current.desc).getString());
    }

    /** A task's goal link inspects the named saved line, never activates it. */
    public static boolean goal(String goalSetId, String goalId) {
        Minecraft minecraft = Minecraft.getInstance();
        var set = com.minesystem.goals.GoalRegistry.find(goalSetId);
        if (minecraft == null) return false;
        if (set == null || goalId == null || set.node(goalId) == null) {
            ClientGoalMirror.tell(net.minecraft.network.chat.Component.translatable("minesystem.panels.goal.missing").getString());
            return false;
        }
        AisysGoalsUi.selectSet(set);
        AisysGoalsUi.focusNode(goalId);
        AuiPageTransition.navigate(AisysGoalsScreen::new, "");
        return true;
    }

    /**
     * Shows {@code panel}, at entry {@code id} when it names one.
     *
     * <p>The focus is handed to the panel's own UI class before the screen is built, because the
     * screen renders from that state during {@code init} - setting it afterwards would show the
     * page and then a moment later move it, which reads as a glitch rather than as a link.
     */
    public static void open(String panel, String id) {
        open(panel, id, "");
    }

    public static void open(String panel, String id, String goalSetId) {
        if (goalSetId != null && !goalSetId.isBlank()) {
            if (PanelLink.GOALS.equals(panel)) goal(goalSetId, id);
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        String entry = id == null || id.isBlank() ? null : id;

        if (PanelLink.QUESTS.equals(panel)) {
            AisysQuestUi.focus(entry);
            AuiPageTransition.navigate(AisysQuestScreen::new, "");
        } else if (PanelLink.GOALS.equals(panel)) {
            if (entry != null) {
                var context = com.minesystem.AisysMod.companion();
                var state = context == null ? null : context.state();
                goal(state == null || state.goals() == null ? "" : state.goals().goalSetId, entry);
                return;
            }
            AisysGoalsUi.focusNode(entry);
            AuiPageTransition.navigate(AisysGoalsScreen::new, "");
        } else if (PanelLink.CARDS.equals(panel)) {
            // Explicit entry links bypass both filters so the target can be selected.
            if (entry != null) {
                AisysCardsUi.setQuery("");
                AisysCardsUi.clearTags();
            }
            AisysCardsUi.select(entry);
            AuiPageTransition.navigate(() -> new AisysCardsScreen(), "");
        } else if (PanelLink.FTB.equals(panel)) {
            if (!FtbNavigation.open(entry))
                ClientGoalMirror.tell("暂时无法定位 FTB 任务，请打开任务书查看；奖励仍需在 FTB 中领取。");
        } else {
            LOGGER.debug("[minesystem] no panel named '{}'; ignored", panel);
        }
    }
}
