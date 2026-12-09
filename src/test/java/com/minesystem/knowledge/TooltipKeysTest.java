package com.minesystem.knowledge;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TooltipKeysTest {
    @Test
    void normalizesAliasesAndDeduplicatesEquivalentKeysImmutably() {
        TooltipKeys.Selection keys = TooltipKeys.parse(JsonParser.parseString(
                "[\"SHIFT\",\"left_shift\",\"control\",\"C\",\"c\",\"F2\",\"kp_1\"]"));

        assertEquals(List.of("shift", "ctrl", "c", "f2", "kp_1"), keys.names());
        assertEquals(List.of(340, 344, 341, 345, 67, 291, 321), List.copyOf(keys.keyCodes()));
        assertTrue(keys.shiftDown());
        assertTrue(keys.ctrlDown());
        assertFalse(keys.altDown());
        assertTrue(keys.contains(67));
        assertThrows(UnsupportedOperationException.class, () -> keys.names().add("v"));
        assertThrows(UnsupportedOperationException.class, () -> keys.keyCodes().add(86));
    }

    @Test
    void omittedEmptyAndLeftRightModifiersHaveExplicitKeyboardSemantics() {
        assertTrue(TooltipKeys.empty().names().isEmpty());
        assertTrue(TooltipKeys.parse(JsonParser.parseString("[]")).names().isEmpty());
        TooltipKeys.Selection left = TooltipKeys.parseNames(List.of("left_shift", "right_ctrl", "alt", "super"));
        assertEquals(List.of("left_shift", "right_ctrl", "alt", "super"), left.names());
        assertTrue(left.contains(340));
        assertFalse(left.contains(344));
        assertTrue(left.shiftDown());
        assertTrue(left.ctrlDown());
        assertTrue(left.altDown());
        assertTrue(left.superDown());
    }

    @Test
    void commonKeyboardVocabularyMapsToBoundedGlfwKeyCodes() {
        TooltipKeys.Selection keys = TooltipKeys.parseNames(List.of("a", "0", "space", "escape", "page_up", "up", "f25"));
        for (int code : new int[]{65, 48, 32, 256, 266, 265, 314}) {
            assertTrue(keys.contains(code), "key code " + code);
            assertTrue(TooltipKeys.isSupportedKeyCode(code));
        }
        assertFalse(TooltipKeys.isSupportedKeyCode(400), "unlisted GLFW codes remain outside the override whitelist");
        assertFalse(TooltipKeys.isSupportedKeyCode(0), "mouse button codes are not keyboard states");
    }

    @Test
    void invalidShapeValuesAndUnsupportedMouseOrArbitraryCodesFailClearly() {
        for (String json : List.of("null", "\"shift\"", "[null]", "[1]", "[true]", "[\"mouse1\"]",
                "[\"key_9876\"]", "[\"\"]")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> TooltipKeys.parse(JsonParser.parseString(json)), json);
            assertTrue(failure.getMessage().contains("keys"), failure.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> TooltipKeys.parseNames(null));
    }

    @Test
    void listAndNameBoundsAreCheckedBeforeResolution() {
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> TooltipKeys.parseNames(List.of("a", "b", "c", "d", "e", "f", "g", "h", "i")))
                .getMessage().contains("at most 8"));
        IllegalArgumentException longName = assertThrows(IllegalArgumentException.class,
                () -> TooltipKeys.parseNames(List.of("x".repeat(33))));
        assertTrue(longName.getMessage().contains("too long"));
    }
}
