package com.minesystem.chat;

import com.minesystem.config.AisysConfig;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * The channel the AI reports its own progress through: one line in the chat bar when something is
 * created, finished, paid or written down.
 *
 * <p>Six events reach the player this way - a quest or a goal node appearing, either being
 * completed, a reward being handed over or refused, and a knowledge card being written - and each
 * carries the name of the thing in a clickable form that opens the panel it lives in. That is why
 * the channel exists as one class: the alternatives were a line the player cannot act on, and a
 * line that only repeats what the chat page already shows.
 *
 * <p><b>One place builds every line.</b> The wording, the click event, the hover hint and the
 * choice between the two click paths live here, so a notice cannot be added somewhere that gets
 * one of them wrong. It is deliberately not routed through the HUD: a normal Overlay is hidden
 * while a screen is open, and these are announcements about the player's own progress, which have
 * to arrive whether or not a page happens to be up.
 *
 * <p>Thread-safe by hopping: the events are raised on whichever thread noticed them - the agent
 * thread for a tool that created a quest, the client thread for a completion the engine detected -
 * and the message is handed to the client thread to send.
 */
@OnlyIn(Dist.CLIENT)
public final class Notices {

    private static final Logger LOGGER = LogUtils.getLogger();



    /** Which panel a notice's name opens. */
    public enum Board {
        /** The quest board. */
        QUESTS(PanelLink.QUESTS),
        /** The goal roadmap. */
        GOALS(PanelLink.GOALS),
        /** The optional FTB Quests book. */
        FTB(PanelLink.FTB),
        /** The knowledge-card library. */
        CARDS(PanelLink.CARDS);

        final String panel;

        Board(String panel) {
            this.panel = panel;
        }
    }

    private Notices() {
    }

    /**
     * One notice, before it is turned into a chat component.
     *
     * <p>A small value rather than a component so the wording and the target can be asserted
     * without a client. Those are the two things that go wrong invisibly: a name pointing at a
     * panel the command does not know, and a line whose name is not clickable although the player
     * was told there is somewhere to go.
     *
     * @param key    translation key of the sentence: one {@code %s} for the name, and for the two
     *               reward lines a leading {@code %s} for what was paid
     * @param detail leading text the sentence needs, or null when it takes only the name
     * @param name   the name to show and make clickable, or null for a line that names nothing
     * @param board  which panel the name opens
     * @param id     the entry to focus inside that panel, or null for the panel itself
     */
    public record Line(String key, String detail, String name, Board board, String id, String goalSetId) {
        public Line(String key, String detail, String name, Board board, String id) {
            this(key, detail, name, board, id, "");
        }

        /** The command this line's name runs, without the leading slash. */
        public String command() {
            return PanelLink.command(board.panel, id, goalSetId);
        }

        /** True when there is somewhere to go, so the name has to be clickable. */
        public boolean clickable() {
            return name != null && !name.isBlank() && !command().isEmpty();
        }

        /** A line that is just a sentence and a name. */
        static Line of(String key, String name, Board board, String id) {
            return new Line(key, null, name, board, id);
        }
    }

    // ---- the events --------------------------------------------------------

    /** A quest was created. */
    public static Line questCreated(String questId, String title) {
        return Line.of("minesystem.notice.questCreated", title, Board.QUESTS, questId);
    }

    /** A quest was finished. */
    public static Line questCompleted(String questId, String title) {
        return Line.of("minesystem.notice.questCompleted", title, Board.QUESTS, questId);
    }

    /** A goal node became available to work on. */
    public static Line goalUnlocked(String nodeId, String title) {
        return Line.of("minesystem.notice.goalUnlocked", title, Board.GOALS, nodeId);
    }

    public static Line goalUnlocked(String setId, String nodeId, String title) {
        return new Line("minesystem.notice.goalUnlocked", null, title, Board.GOALS, nodeId, setId);
    }

    /**
     * Several goal nodes unlocked at once.
     *
     * <p>One line rather than one per node: completing a node can open a whole fan of them, and a
     * wall of notices is how a notification channel gets turned off. The panel is still one click
     * away, and the count is what says there is more to look at.
     */
    public static Line goalUnlockedSummary(int count) {
        return new Line("minesystem.notice.goalUnlockedSummary", String.valueOf(count),
                null, Board.GOALS, null);
    }

    /** A goal node was completed. */
    public static Line goalCompleted(String nodeId, String title) {
        return Line.of("minesystem.notice.goalCompleted", title, Board.GOALS, nodeId);
    }

    public static Line goalCompleted(String setId, String nodeId, String title) {
        return new Line("minesystem.notice.goalCompleted", null, title, Board.GOALS, nodeId, setId);
    }

    /**
     * A reward was handed over.
     *
     * @param rewardText what was given, as the reward describes itself
     * @param board      the panel the thing that paid lives in
     * @param id         that thing's id
     * @param name       its name, which is what the click opens
     */
    public static Line rewardGranted(String rewardText, Board board, String id, String name) {
        return new Line("minesystem.notice.rewardGranted", rewardText, name, board, id);
    }

    public static Line rewardGranted(String rewardText, Board board, String id, String name, String setId) {
        return new Line("minesystem.notice.rewardGranted", rewardText, name, board, id, setId);
    }

    /**
     * A reward could not be handed over.
     *
     * <p>The reason is part of the sentence rather than appended elsewhere: a reward that neither
     * arrived nor explained itself is the one state the player cannot act on.
     */
    public static Line rewardRefused(String rewardText, String reason, Board board, String id,
                                     String name) {
        String paid = reason == null || reason.isBlank() ? rewardText : rewardText + "，" + reason;
        return new Line("minesystem.notice.rewardRefused", paid, name, board, id);
    }

    public static Line rewardRefused(String rewardText, String reason, Board board, String id,
                                     String name, String setId) {
        String paid = reason == null || reason.isBlank() ? rewardText : rewardText + "，" + reason;
        return new Line("minesystem.notice.rewardRefused", paid, name, board, id, setId);
    }

    /** A knowledge card was written. */
    public static Line cardCreated(String cardId, String title) {
        return Line.of("minesystem.notice.cardCreated", title, Board.CARDS, cardId);
    }

    /** An existing knowledge card was updated in place. */
    public static Line cardUpdated(String cardId, String title) {
        return Line.of("minesystem.notice.cardUpdated", title, Board.CARDS, cardId);
    }

    /** An existing knowledge card was resurfaced for the player. */
    public static Line cardShown(String cardId, String title) {
        return Line.of("minesystem.notice.cardShown", title, Board.CARDS, cardId);
    }

    // ---- rendering and sending ---------------------------------------------

    /**
     * Turns a notice into the chat line the player reads.
     *
     * <p>The name is the only clickable part, and its colour and underline are what say so. What
     * the click does depends on whether the server half is there to relay it - see
     * {@link PanelLink#click(boolean)} - so the hover text states which of the two it is rather
     * than leaving the player to find out by clicking.
     */
    public static MutableComponent render(Line line) {
        // Read per line rather than held in a constant: the player can switch personas while the
        // game runs, and a cached tag would keep announcing the one that left.
        return Component.literal(CompanionTag.prefix())
                .append(Component.translatable(line.key(), argsOf(line)));
    }

    /**
     * The arguments the sentence takes, in the order the lang entries expect them: the detail when
     * there is one, then the name when there is one.
     *
     * <p>Its own method so the count can be checked against the translation files without a client:
     * a language entry with one more {@code %s} than it is given renders as a literal {@code %s} in
     * the chat bar, and nothing about the line looks wrong otherwise.
     */
    static Object[] argsOf(Line line) {
        if (line.detail() == null) {
            return line.name() == null ? new Object[0] : new Object[]{nameOf(line)};
        }
        return line.name() == null
                ? new Object[]{line.detail()}
                : new Object[]{line.detail(), nameOf(line)};
    }

    /**
     * The name as it is drawn: green, underlined and clickable when there is somewhere to go.
     *
     * <p>Coloured because the rest of the line is not: the sentence around it is a report and the
     * name is the one part that can be acted on, and a link the player has to hunt for inside a
     * sentence is a link they will not find. Green rather than the mod's lavender because chat
     * already uses colour to mean something - a link has to look like a link in every other
     * context the player has ever seen one in.
     *
     * <p>Weight is left alone on purpose. Bold was tried here and taken out again: at this size,
     * surrounded by prose, it reads as shouting rather than as emphasis - and in the card the
     * reader's attention is earned by how dark the colour is, which is a number a test can hold.
     *
     * <p>Package-private so the styling can be asserted without a client: a colour that is set
     * nowhere looks exactly like a colour that was never asked for.
     */
    static Component nameOf(Line line) {
        String text = line.name() == null || line.name().isBlank()
                ? Component.translatable("minesystem.notice.untitled").getString()
                : line.name();
        String command = line.command();
        if (!line.clickable()) return Component.literal(text);

        PanelLink.Click path = PanelLink.click(com.minesystem.client.ClientQuestMirror.serverPresent());
        boolean direct = path == PanelLink.Click.DIRECT;
        return Component.literal(text)
                .withStyle(style -> style
                        .withColor(ChatFormatting.GREEN)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent(actionFor(path), "/" + command))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.translatable(direct
                                        ? "minesystem.notice.clickOpen"
                                        : "minesystem.notice.clickFill"))));
    }

    /**
     * The click action a name carries, given which of the two paths a click takes.
     *
     * <p>Separated from the rendering because it is the one part that cannot be checked by looking
     * at the result: a suggested command where a run-command belongs still reads as a link, and only
     * fails the moment someone clicks it.
     */
    static ClickEvent.Action actionFor(PanelLink.Click path) {
        return path == PanelLink.Click.DIRECT
                ? ClickEvent.Action.RUN_COMMAND : ClickEvent.Action.SUGGEST_COMMAND;
    }


    /** Sends one notice to the player's chat bar. */
    public static void send(Line line) {
        if (line == null) return;
        withClient(client -> client.player.sendSystemMessage(render(line)));
    }

    /**
     * Runs {@code action} on the client thread, with a client that has a player.
     *
     * <p>Three guards, each for a real case. The hop: a caller may be the agent thread, and the
     * chat bar belongs to the client thread. The null client: there is no game, which is the
     * normal state of the unit tests these same code paths run under. And the switch: the channel
     * can be turned off, because a notification that cannot be silenced gets resented rather than
     * read.
     */
    private static void withClient(java.util.function.Consumer<Minecraft> action) {
        Minecraft minecraft = clientOrNull();
        if (minecraft == null) return;
        minecraft.execute(() -> {
            try {
                if (!AisysConfig.NOTICE_ALSO_CHAT.get()) return;
                Minecraft client = clientOrNull();
                if (client == null || client.player == null) return;
                action.accept(client);
            } catch (Throwable t) {
                // A notice is a courtesy; it must never be the reason something failed. The one
                // case that reaches here in practice is a test JVM with no config loaded.
                LOGGER.debug("[minesystem] notice dropped: {}", t.toString());
            }
        });
    }

    /** The client, or null when there is not one - including when its class refuses to load. */
    private static Minecraft clientOrNull() {
        try {
            return Minecraft.getInstance();
        } catch (Throwable t) {
            // Unit tests run these paths with no game at all, where touching the client class can
            // fail during initialisation rather than returning null.
            return null;
        }
    }
}
