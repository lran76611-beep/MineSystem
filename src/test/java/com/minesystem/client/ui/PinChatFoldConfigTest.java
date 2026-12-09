package com.minesystem.client.ui;

import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PinChatFoldConfigTest {
    @Test void defaultIsExpandedAndChoiceSurvivesConfigRebinding() {
        assertFalse(AisysConfig.SPEC.isLoaded(), "never replace a real loaded configuration");
        assertFalse(AisysConfig.HUD_PIN_CHAT_FOLDED.getDefault());
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        try {
            AisysConfig.SPEC.setConfig(config);
            assertFalse(AisysConfig.HUD_PIN_CHAT_FOLDED.get());
            AisysConfig.HUD_PIN_CHAT_FOLDED.set(true);
            assertEquals(Boolean.TRUE, config.get("hud.pin_chat_folded"));
            AisysConfig.SPEC.setConfig(null);
            AisysConfig.SPEC.setConfig(config);
            assertTrue(AisysConfig.HUD_PIN_CHAT_FOLDED.get());
        } finally {
            AisysConfig.SPEC.setConfig(null);
        }
    }
}
