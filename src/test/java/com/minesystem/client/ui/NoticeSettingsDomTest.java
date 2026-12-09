package com.minesystem.client.ui;

import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.sighs.apricityui.init.Document;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NoticeSettingsDomTest {
    private static final String[] IDS = {"ifaceNoticeDock", "ifaceNoticeCards", "ifaceNoticeQuests",
            "ifaceNoticeGoals", "ifaceNoticeUnlocks", "ifaceNoticeWarnings", "ifaceNoticeAnimate",
            "ifaceNoticeAlsoChat", "ifaceComposer"};
    private static final ForgeConfigSpec.BooleanValue[] VALUES = {AisysConfig.NOTICE_DOCK,
            AisysConfig.NOTICE_CARDS, AisysConfig.NOTICE_QUESTS, AisysConfig.NOTICE_GOALS,
            AisysConfig.NOTICE_UNLOCKS, AisysConfig.NOTICE_WARNINGS, AisysConfig.NOTICE_ANIMATE,
            AisysConfig.NOTICE_ALSO_CHAT, AisysConfig.HUD_COMPOSER};

    @BeforeEach void memoryOnlyConfig() {
        assertFalse(AisysConfig.SPEC.isLoaded(), "never replace an externally loaded config");
        CommentedConfig config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);
    }

    @AfterEach void cleanup() {
        AisysConfig.SPEC.setConfig(null);
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void everyShippedCheckboxRoundTripsItsOwnSetting() throws Exception {
        Document document = ScreenThemeDomTest.parsedPage("settings", 640);
        try {
            assertEquals(IDS.length, AisysSettingsUi.IFACE_NOTICE_FIELDS.length);
            AisysSettingsUi.fillNoticeSettings(document);
            for (int i = 0; i < IDS.length; i++) {
                assertNotNull(document.getElementById(IDS[i]));
                assertEquals(i != 4 && i != 7, document.getElementById(IDS[i]).isChecked(), IDS[i]);
            }
            // A one-hot pattern catches crossed wires as well as forgotten controls.
            for (int selected = 0; selected < IDS.length; selected++) {
                for (int i = 0; i < IDS.length; i++) document.getElementById(IDS[i]).setChecked(i == selected);
                AisysSettingsUi.applyNoticeSettings(document);
                for (int i = 0; i < IDS.length; i++) {
                    assertEquals(i == selected, VALUES[i].get(), IDS[i]);
                    document.getElementById(IDS[i]).setChecked(false);
                }
                AisysSettingsUi.fillNoticeSettings(document);
                for (int i = 0; i < IDS.length; i++)
                    assertEquals(i == selected, document.getElementById(IDS[i]).isChecked(), IDS[i]);
            }
        } finally { document.disposeLifecycle(); }
    }

    @Test void absentControlDoesNotSilentlyDisableItsSetting() throws Exception {
        Document document = ScreenThemeDomTest.parsedPage("settings", 640);
        try {
            AisysConfig.HUD_COMPOSER.set(true);
            AisysSettingsUi.fillNoticeSettings(document);
            document.getElementById("ifaceComposer").remove();
            AisysSettingsUi.applyNoticeSettings(document);
            assertTrue(AisysConfig.HUD_COMPOSER.get());
        } finally { document.disposeLifecycle(); }
    }
}
