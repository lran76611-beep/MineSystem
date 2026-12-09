package com.minesystem.client.ui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The loading state of a transcript filled from history (chat page, HUD pinned window). */
class TranscriptSettleTest {
    @Test void itOpensOnlyOnceTheHeightHoldsStillAtTheBottom() {
        TranscriptSettle gate = new TranscriptSettle();
        gate.begin(0);
        assertTrue(gate.active());
        assertFalse(gate.observe(100, true, 10));
        assertFalse(gate.observe(400, true, 20), "still growing");
        assertFalse(gate.observe(400, true, 30));
        assertFalse(gate.observe(400, false, 40), "steady but not at the bottom yet");
        assertTrue(gate.observe(400, true, 50), "steady for three frames and now at the bottom");
        assertFalse(gate.active());
        assertFalse(gate.observe(400, true, 60), "reveals exactly once");
    }

    @Test void doesNotSettleWhenHeightIsNonFiniteWhileWaitingForInitialLayout() {
        TranscriptSettle gate = new TranscriptSettle();
        gate.begin(0);
        for (int frame = 1; frame <= 5; frame++) {
            assertFalse(gate.observe(Double.NaN, false, frame * 10L),
                    "must not falsely settle before layout computes scrollHeight");
        }
        assertTrue(gate.active());
        assertFalse(gate.observe(420, true, 60));
        assertFalse(gate.observe(420, true, 70));
        assertFalse(gate.observe(420, true, 80));
        assertTrue(gate.observe(420, true, 90), "settles once real layout stabilizes at bottom");
        assertFalse(gate.active());
    }

    @Test void itNeverHidesForLongAndDoesNotFlashForAShortHistory() {
        TranscriptSettle gate = new TranscriptSettle();
        gate.begin(1000);
        assertFalse(gate.showLoader(1000 + TranscriptSettle.LOADER_DELAY_MS - 1), "no flash for a quick settle");
        assertTrue(gate.showLoader(1000 + TranscriptSettle.LOADER_DELAY_MS));
        assertTrue(gate.observe(Double.NaN, false, 1000 + TranscriptSettle.TIMEOUT_MS), "the timeout reveals anyway");
        assertFalse(gate.showLoader(5000));
    }

    @Test void bottomAllowsAPixelAndShortContent() {
        assertTrue(TranscriptSettle.atBottom(300, 500, 200));
        assertTrue(TranscriptSettle.atBottom(299.2, 500, 200));
        assertFalse(TranscriptSettle.atBottom(250, 500, 200));
        assertTrue(TranscriptSettle.atBottom(0, 120, 200), "content shorter than the box is at its bottom");
        assertFalse(TranscriptSettle.atBottom(0, 500, Double.NaN));
    }

    @Test void theChatPageAndThePinnedWindowUseIt() throws Exception {
        String chat = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysChatUi.java"));
        int replay = chat.indexOf("public static void replayHistory(");
        assertTrue(replay > 0 && chat.indexOf("beginLoading(document);", replay) > replay);
        assertTrue(chat.contains("settleTranscript(document);"));
        String page = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/chat.html"));
        assertTrue(page.contains("id=\"messagesLoading\""));
        String hud = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(hud.contains("settlePin(current, now);"));
        String overlay = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html"));
        assertTrue(overlay.contains("id=\"pinLoading\""));
    }
}
