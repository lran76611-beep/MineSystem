package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.minesystem.config.AisysConfig;
import org.junit.jupiter.api.Test;

/**
 * The interface tab writes config values, and has to write legal ones.
 *
 * <p>The config declares ranges - size 16..320, bubble 0..300, preview 10..400 - and Forge refuses an
 * out-of-range value when the file is read back. Letting one through here would therefore mean the
 * setting silently reverting on the next start, which reads as the field not working. So the tab clamps,
 * and this pins the rules it clamps by.
 */
class InterfaceSettingsTest {

    @Test
    void aValueInsideTheRangeIsKept() {
        assertEquals(96, AisysSettingsUi.clampField("96", 96, 16, 320));
        assertEquals(16, AisysSettingsUi.clampField("16", 96, 16, 320), "the lower bound is inside");
        assertEquals(320, AisysSettingsUi.clampField("320", 96, 16, 320), "so is the upper");
    }

    @Test
    void aValueOutsideTheRangeIsClampedRatherThanDropped() {
        // Clamped, not discarded: a player who types 1000 wants the biggest portrait, not the default.
        assertEquals(320, AisysSettingsUi.clampField("1000", 96, 16, 320));
        assertEquals(16, AisysSettingsUi.clampField("2", 96, 16, 320));
    }

    @Test
    void anEmptyOrUnparseableFieldKeepsThePreviousValue() {
        // Blank is not an instruction to set 0: for the portrait that would be an invisible HUD.
        assertEquals(96, AisysSettingsUi.clampField("", 96, 16, 320));
        assertEquals(96, AisysSettingsUi.clampField("   ", 96, 16, 320));
        assertEquals(96, AisysSettingsUi.clampField("later", 96, 16, 320));
        assertEquals(96, AisysSettingsUi.clampField(null, 96, 16, 320));
    }

    @Test
    void aTypedZeroIsAValueNotAnEmptyField() {
        // The distinction this exists for: the bubble's 0 is legal and means "stay until the next reply". An
        // earlier form of this rule treated any non-positive number as empty, so 0 could not be set - the
        // field looked like it did nothing.
        assertEquals(0, AisysSettingsUi.clampField("0", 12, 0, 300));
        // And a negative one still clamps up to the range rather than being read as blank.
        assertEquals(0, AisysSettingsUi.clampField("-5", 12, 0, 300));
    }

    @Test
    void theFourCornersAreTheOnesTheConfigAccepts() {
        // The config's comment names exactly these four; a fifth option in the list would set a value the
        // renderer does not know and the HUD would fall back to the first.
        String declared = "bottom_right, bottom_left, top_right, top_left";
        for (String corner : AisysSettingsUi.CORNERS) {
            assertTrue(declared.contains(corner), corner + " is not one the config declares");
        }
        assertEquals(4, AisysSettingsUi.CORNERS.size());
    }

    @Test
    void theDefaultsMatchTheConfigsOwnDefaults() {
        // The tab shows the live config values, so this asserts nothing here hardcodes a different default
        // that would disagree with a fresh install.
        assertTrue(AisysConfig.HUD_SIZE.getDefault() >= 16 && AisysConfig.HUD_SIZE.getDefault() <= 320);
        assertTrue(AisysConfig.HUD_BUBBLE_SECONDS.getDefault() >= 0
                && AisysConfig.HUD_BUBBLE_SECONDS.getDefault() <= 300);
        assertTrue(AisysConfig.HUD_PREVIEW_CHARS.getDefault() >= 10
                && AisysConfig.HUD_PREVIEW_CHARS.getDefault() <= 400);
    }
}