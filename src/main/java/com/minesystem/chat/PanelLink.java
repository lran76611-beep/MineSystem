package com.minesystem.chat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Where a chat-bar notice points: which panel, and which entry inside it.
 *
 * <p>Pure strings, so the mapping can be checked without a client - and it has to be checked,
 * because the click is a command line. A panel name the command does not know, or an id that
 * breaks the line, is a notice whose name does nothing when it is clicked, which is worse than
 * no link at all: the player is told there is somewhere to go and the click silently fails.
 *
 * <p><b>Why its own command root.</b> A clicked chat line is not run by the client.
 * {@code ClickEvent.Action.RUN_COMMAND} goes to {@code Screen.handleComponentClicked}, which calls
 * {@code ClientPacketListener.sendUnsignedCommand} - a command packet to the server. Forge's
 * client-command interception ({@code ClientCommandHandler.runCommand}) is patched into
 * {@code sendCommand}, the path used when a player types a command into the box and presses
 * Enter, and into that one only. So a client-side panel cannot be opened by a click unless the
 * server half passes the click back as a packet, which is what {@code /minesystempanel} exists for:
 * registered on the client (so typing it opens the panel directly) and on the server (so a click
 * is relayed back to the player who clicked).
 *
 * <p>The root is deliberately not a branch of {@code /aisys}. That command is the player's own,
 * registered client-side only, and a second registration of the same root from the server would
 * have the two halves describing one command name with different rules.
 */
public final class PanelLink {

    /** The knowledge-card library. */
    public static final String CARDS = "cards";

    /** The quest board. */
    public static final String QUESTS = "quests";
    /** The optional FTB Quests book. */
    public static final String FTB = "ftb";

    /** The goal roadmap. */
    public static final String GOALS = "goals";

    /** The command both halves register: {@code /minesystempanel <panel> [id]}. */
    public static final String COMMAND_ROOT = "minesystempanel";

    private PanelLink() {
    }

    /**
     * How a clicked name reaches the panel.
     *
     * <p>Not a style choice: it is which of the two command paths the click can take.
     * {@link Click#DIRECT} is what a link is supposed to be - one click, page opens - and it needs
     * the server half to relay the click (see this class's note). With no server half that command
     * would be answered with "unknown command", so the name instead offers the command in the chat
     * box ({@link Click#FILL}) and the player's Enter runs it on the client, which Forge does
     * intercept. One extra keypress, but a notice that names somewhere to go must not end in an
     * error message.
     */
    public enum Click {
        /** Run the command from the click itself. */
        DIRECT,
        /** Offer the command in the chat box, for the player to submit. */
        FILL
    }

    /** Which of the two paths a click takes, given whether the server half answered. */
    public static Click click(boolean serverPresent) {
        return serverPresent ? Click.DIRECT : Click.FILL;
    }

    /** True when {@code panel} names a panel this mod can open. */
    public static boolean isPanel(String panel) {
        return CARDS.equals(panel) || QUESTS.equals(panel) || GOALS.equals(panel) || FTB.equals(panel);
    }

    /**
     * The command that opens {@code panel} focused on {@code id}, without the leading slash.
     *
     * <p>The id is quoted only when it has to be
     * ({@code StringArgumentType.escapeIfRequired}): a plain id stays readable in the chat box
     * when this is offered as a suggested command, and an id holding a space or a quote is
     * escaped rather than allowed to split the line into two arguments.
     *
     * @return the command, or an empty string when the panel is not one of ours
     */
    public static String command(String panel, String id) {
        if (!isPanel(panel)) return "";
        String entry = id == null ? "" : id.trim();
        if (entry.isEmpty()) return COMMAND_ROOT + " " + panel;
        return COMMAND_ROOT + " " + panel + " "
                + com.mojang.brigadier.arguments.StringArgumentType.escapeIfRequired(entry);
    }

    /** Carries the goal line explicitly; node ids are not globally unique across imported sets. */
    public static String command(String panel, String id, String goalSetId) {
        if (goalSetId == null || goalSetId.isBlank() || FTB.equals(panel)) return command(panel, id);
        if (!GOALS.equals(panel) || id == null || id.isBlank()) return "";
        return command(panel, id) + " "
                + com.mojang.brigadier.arguments.StringArgumentType.escapeIfRequired(goalSetId.trim());
    }

    /**
     * The entries of {@code current} that {@code seen} has not been told about yet.
     *
     * <p>Written as a filter rather than a set difference so the caller's order survives: the order
     * nodes come out of the roadmap is the pack's own progression, and a notice that reordered
     * them would be describing a different one.
     *
     * <p>A null {@code seen} is the baseline case and yields nothing, not everything. That is the
     * whole reason this is a separate rule: the first observation of a world sees every node that
     * is already available - for an imported pack, dozens - and announcing those would greet the
     * player with a list of things they could already do.
     */
    public static List<String> newlyAvailable(Collection<String> seen, Collection<String> current) {
        List<String> fresh = new ArrayList<>();
        // Never looked before, or nothing to look at: both are "no change to report". The first is
        // the baseline case described above and the reason this is not a plain set difference.
        if (seen == null || current == null) return fresh;
        for (String id : current) {
            if (id == null || id.isBlank()) continue;
            if (seen.contains(id)) continue;
            fresh.add(id);
        }
        return fresh;
    }
}
