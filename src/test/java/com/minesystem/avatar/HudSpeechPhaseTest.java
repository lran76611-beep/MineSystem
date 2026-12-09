package com.minesystem.avatar;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudSpeechPhaseTest {
    @Test void speechCannotKeepModelWorkingAfterCompletion() {
        assertEquals(HudAvatar.Phase.WORKING, HudAvatar.phaseFor(true, false, true));
        assertEquals(HudAvatar.Phase.SPEAKING, HudAvatar.phaseFor(false, false, true));
        assertEquals(HudAvatar.Phase.SPEAKING, HudAvatar.phaseFor(false, true, true));
        assertEquals(HudAvatar.Phase.IDLE, HudAvatar.phaseFor(false, false, false));
    }

    @Test void failedSpeechStillOwesTextPreview() {
        assertTrue(HudAvatar.previewOwedAtTurnEnd(HudAvatar.Phase.SPEAKING, HudAvatar.Phase.IDLE, false));
        assertFalse(HudAvatar.previewOwedAtTurnEnd(HudAvatar.Phase.SPEAKING, HudAvatar.Phase.IDLE, true));
    }
}
