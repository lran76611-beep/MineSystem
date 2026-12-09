package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The phone HUD's task-card rules: one-line step cuts, the step text width and the fold. */
class HudPinTrackerTest {

    @Test
    void otherStepsAreCutToOneMeasuredLine() {
        double font = 0.84 * 9.0;
        assertEquals("做一座熔炉", HudAvatar.oneLine("做一座熔炉", 200, font));
        String cut = HudAvatar.oneLine("拿到 余烬之灯：去暮色高原地下巨魔洞窟，找黑曜石房间里的战利品箱", 80, font);
        assertTrue(cut.endsWith("…"));
        assertTrue(HudLayout.estimateTextWidth(cut, font) <= 80 + 1e-9, cut);
        assertEquals("a b", HudAvatar.oneLine("a\nb", 200, font), "one line, newlines flattened");
        assertEquals("", HudAvatar.oneLine(null, 50, font));
    }

    @Test
    void stepTextWidthLeavesRoomForTheCountAndNeverCollapses() {
        double plain = HudAvatar.taskStepTextWidth(216, "");
        double counted = HudAvatar.taskStepTextWidth(216, "1/3");
        assertTrue(counted < plain);
        assertEquals(27.0, HudAvatar.taskStepTextWidth(10, "12/64"), 1e-9);
    }

    @Test
    void stepsWithoutAnActionWordKeepTheirWholeLabel() {
        assertEquals(java.util.List.of("", "无尽之链留在包里"), java.util.List.of(HudAvatar.splitStepVerb("custom", "无尽之链留在包里")));
        assertEquals(java.util.List.of("", ""), java.util.List.of(HudAvatar.splitStepVerb(null, null)));
    }

    @Test
    void theFoldLeavesOnlyTheStatusBar() throws Exception {
        String hud = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(hud.contains("private final boolean pinned = true;"), "the window is always on");
        assertTrue(hud.contains("boolean folded = togglePinChat();"), "P toggles the phone instead of closing a window for good");
        assertTrue(hud.contains("inline(pin, \"display\", phoneVisible(pinShown(), layoutEditing, pinChatFolded()) ? \"flex\" : \"none\");"),
                "P hides the whole phone and brings it back; the subtitle strip is separate");
        assertTrue(hud.contains("double pinWidth = pinWidth(current) - PHONE_TASK_INSET;"),
                "the step rows are measured for the card's inset inside the phone");
    }
}
