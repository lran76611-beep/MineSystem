package com.minesystem.compat.ftb;

import com.minesystem.chat.PanelLink;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FtbNavigationTest {
    @Test void optionalClientWithoutFtbCannotOpenOrClaim() {
        if (!FtbNavigation.installed()) assertFalse(FtbNavigation.canOpen("1234ABCD"));
        assertFalse(FtbNavigation.open(null));
        assertFalse(FtbNavigation.open("invalid quest"));
    }
    @Test void linkUsesExistingPanelRelay() {
        assertTrue(PanelLink.isPanel(PanelLink.FTB));
        assertEquals("minesystempanel ftb 1234ABCD", PanelLink.command(PanelLink.FTB, "1234ABCD"));
    }
    @Test void mappedCompletionAndRewardResultsKeepFtbOwnershipRegardlessOfRewardReadiness() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientGoalMirror.java"));
        assertTrue(source.contains("String panel = imported ? PanelLink.FTB : PanelLink.GOALS;"));
        assertFalse(source.contains("status(set.id, goal, reward) == FtbRewardAccess.Status.READY"));
        String mirror = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientQuestMirror.java"));
        assertTrue(mirror.contains("mappedToFtb ? Notices.Board.FTB"));
        assertTrue(mirror.contains("if (mappedToFtb) target = goal.ftbQuestId;"));
        assertTrue(mirror.contains("packet.granted() && notice.board() != Notices.Board.FTB"));
        String adapter = Files.readString(Path.of("src/main/java/com/minesystem/compat/ftb/FtbNavigation.java"));
        assertTrue(adapter.contains("ClientQuestFile.openBookToQuestObject"));
        assertFalse(adapter.contains("claimReward("));
        String ui = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysGoalsUi.java"));
        assertTrue(ui.contains("minesystem.goals.ftbUnavailableReward"));
        assertTrue(ui.contains("if (imported) {"));
        assertFalse(ui.contains("if (done && imported) {"));
    }
}
