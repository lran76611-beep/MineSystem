package com.minesystem.chat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a notice's click actually runs, and when it is allowed to run it.
 *
 * <p>Both halves of this are invisible until someone clicks: the command is a string built from an
 * id that came from a title, and the two click paths differ only in whether the server half is
 * there to relay them. A wrong command opens the wrong panel or nothing at all, and the player has
 * no way to tell a broken link from a link they mis-clicked.
 */
class PanelLinkTest {

    @Test
    void aKnownPanelWithAnIdBecomesARunnableCommand() {
        assertEquals("minesystempanel quests q_abc", PanelLink.command(PanelLink.QUESTS, "q_abc"));
        assertEquals("minesystempanel goals n_root", PanelLink.command(PanelLink.GOALS, "n_root"));
        assertEquals("minesystempanel cards card_1", PanelLink.command(PanelLink.CARDS, "card_1"));
    }

    @Test
    void aPanelOnItsOwnIsStillACommand() {
        // No id is a request to open the page at its default view, not a malformed command.
        assertEquals("minesystempanel quests", PanelLink.command(PanelLink.QUESTS, ""));
        assertEquals("minesystempanel quests", PanelLink.command(PanelLink.QUESTS, null));
        assertEquals("minesystempanel quests", PanelLink.command(PanelLink.QUESTS, "   "));
    }

    @Test
    void anIdWithASpaceIsQuotedRatherThanSplitIntoTwoArguments() {
        // An imported pack's node ids are its own; one holding a space would otherwise arrive as a
        // second argument, and the panel would look for an id that is only half of the real one.
        assertEquals("minesystempanel goals \"two words\"", PanelLink.command(PanelLink.GOALS, "two words"));
    }

    @Test
    void goalLinksCarryBothIdsWithoutBreakingQuotedImportedNames() throws Exception {
        String command = PanelLink.command(PanelLink.GOALS, "node \"one\"", "pack \\ chapter");
        var reader = new com.mojang.brigadier.StringReader(command);
        assertEquals("minesystempanel", reader.readUnquotedString()); reader.skipWhitespace();
        assertEquals("goals", reader.readUnquotedString()); reader.skipWhitespace();
        assertEquals("node \"one\"", reader.readString()); reader.skipWhitespace();
        assertEquals("pack \\ chapter", reader.readString());
        assertFalse(reader.canRead());
    }

    @Test
    void optionalGoalLineKeepsLegacyCommandsAndRefusesMisleadingOtherPanels() {
        assertEquals(PanelLink.command(PanelLink.GOALS, "n"), PanelLink.command(PanelLink.GOALS, "n", ""));
        assertEquals("minesystempanel goals n pack", PanelLink.command(PanelLink.GOALS, "n", "pack"));
        assertEquals("", PanelLink.command(PanelLink.CARDS, "n", "pack"));
        assertEquals("", PanelLink.command(PanelLink.GOALS, "", "pack"));
    }

    @Test
    void aPanelThatIsNotOursYieldsNoCommand() {
        // The command is built from a panel name that arrived as a string; an unknown one must not
        // produce a line that looks clickable.
        assertEquals("", PanelLink.command("settings", "x"));
        assertEquals("", PanelLink.command(null, "x"));
        assertFalse(PanelLink.isPanel("settings"));
        assertTrue(PanelLink.isPanel(PanelLink.CARDS));
        assertTrue(PanelLink.isPanel(PanelLink.QUESTS));
        assertTrue(PanelLink.isPanel(PanelLink.GOALS));
    }

    @Test
    void theClickPathFollowsTheServerHalf() {
        // With the server half, one click. Without it the command would be answered with "unknown
        // command", so it is offered in the chat box instead and the player's Enter runs it on the
        // client, which Forge does intercept.
        assertEquals(PanelLink.Click.DIRECT, PanelLink.click(true));
        assertEquals(PanelLink.Click.FILL, PanelLink.click(false));
    }

    @Test
    void theFirstObservationOfAWorldAnnouncesNothing() {
        // The baseline case, and the reason this is a rule rather than a set difference: an imported
        // pack starts with dozens of available nodes, and a caller that has never looked before must
        // not read them all out.
        assertTrue(PanelLink.newlyAvailable(null, List.of("a", "b", "c")).isEmpty());
    }

    @Test
    void onlyTheUnseenOnesComeBackAndInTheOrderTheyWereGiven() {
        List<String> fresh = PanelLink.newlyAvailable(List.of("a", "c"), List.of("c", "b", "a", "d"));
        // Order preserved, not sorted: the order nodes come out of the roadmap is the pack's own
        // progression, and a notice that reordered them would be describing a different one.
        assertEquals(List.of("b", "d"), fresh);
    }

    @Test
    void blankIdsAreNotSomethingToAnnounce() {
        assertTrue(PanelLink.newlyAvailable(List.of(), List.of("", "   ")).isEmpty());
        assertTrue(PanelLink.newlyAvailable(List.of(), java.util.Arrays.asList(null, "x"))
                .equals(List.of("x")));
        assertTrue(PanelLink.newlyAvailable(List.of("a"), null).isEmpty());
    }
}
