package com.minesystem.client;

import com.minesystem.chat.PanelLink;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompletionActorNoticeTest {
    @BeforeEach @AfterEach void reset() { CompletionBatch.reset(); }

    @Test void unknownFtbTeamActorIsReportedWithoutGuessingTheViewer() throws Exception {
        String mirror = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientGoalMirror.java"));
        assertTrue(mirror.contains("String actor = state.goals().completionActor(goal.id);"));
        assertTrue(mirror.contains("actor = imported ? \"队伍完成者未记录\" : \"未记录\";"));
        assertFalse(mirror.contains("mc.player.getGameProfile()"));

        CompletionBatch.addGoal("mapped", "外部目标", "队伍完成者未记录", "章节",
                PanelLink.FTB, "A1B2", "set", 0);
        assertEquals("已完成：队伍完成者未记录 · 章节 · 「外部目标」", CompletionBatch.drain(5000));
    }
}
