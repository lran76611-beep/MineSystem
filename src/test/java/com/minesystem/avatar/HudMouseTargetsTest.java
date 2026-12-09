package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HudMouseTargetsTest {

    @Test
    void controlsMatchTheReferenceActionsAndAreUnique() {
        Set<String> ids = new HashSet<>();
        Set<String> subtitle = new HashSet<>();
        Set<String> pin = new HashSet<>();
        for (HudMouseTargets.Control control : HudMouseTargets.CONTROLS) {
            assertTrue(ids.add(control.id()), "duplicate id " + control.id());
            (control.inPin() ? pin : subtitle).add(control.action());
        }
        // The phone has no player buttons, only its island (fold); the subtitle strip has none.
        assertEquals(Set.of(), subtitle);
        assertEquals(Set.of("fold"), pin);
        assertTrue(HudMouseTargets.DECK_CONTROLS.isEmpty(),
                "3-column Alt Command Deck controls are retired in 0.15.194");
    }

    @Test
    void hitTestIsHalfOpenAndIgnoresUnlaidBoxes() {
        assertTrue(HudMouseTargets.contains(10, 20, 17, 17, 10, 20));
        assertTrue(HudMouseTargets.contains(10, 20, 17, 17, 26.9, 36.9));
        assertFalse(HudMouseTargets.contains(10, 20, 17, 17, 27, 30));
        assertFalse(HudMouseTargets.contains(10, 20, 17, 17, 9.9, 30));
        assertFalse(HudMouseTargets.contains(10, 20, 0, 17, 10, 20), "a display:none control measures zero");
        assertFalse(HudMouseTargets.contains(10, 20, Double.NaN, 17, 10, 20));
    }

    @Test
    void onlyAnOrdinaryReplysFirstSentenceBrightensTheHint() {
        assertTrue(HudMouseTargets.freshHintOwed(0, false));
        assertFalse(HudMouseTargets.freshHintOwed(1, false));
        assertFalse(HudMouseTargets.freshHintOwed(0, true));
        long start = 1_000L;
        long until = start + HudMouseTargets.HINT_FRESH_MS;
        assertEquals(HudMouseTargets.HINT_FRESH_OPACITY, HudMouseTargets.hintOpacity(start, until));
        assertEquals(HudMouseTargets.HINT_RESTING_OPACITY, HudMouseTargets.hintOpacity(until, until));
        assertEquals(HudMouseTargets.HINT_RESTING_OPACITY, HudMouseTargets.hintOpacity(start, 0L));
    }

    @Test
    void wheelDirectionMatchesScrollPin() {
        assertEquals(1, HudMouseTargets.scrollDirection(1.0), "wheel away from the player reads older");
        assertEquals(-1, HudMouseTargets.scrollDirection(-0.5));
        assertEquals(0, HudMouseTargets.scrollDirection(0.0));
    }

    @Test
    void theFoldedChatOpensForLayoutAndForTheComposePage() {
        assertTrue(HudAvatar.pinChatFolded(true, false, false));
        assertFalse(HudAvatar.pinChatFolded(true, true, false), "laying out shows the whole window");
        assertFalse(HudAvatar.pinChatFolded(true, false, true), "typing shows the conversation");
        assertFalse(HudAvatar.pinChatFolded(false, false, false));
    }

    @Test
    void composeLeavesTheHudVisibleAndPeeksWithoutChangingPinChoice() {
        assertFalse(HudAvatar.composeCoversHud(false, false));
        assertTrue(HudAvatar.composeCoversHud(true, false), "ordinary pages still cover the HUD");
        assertFalse(HudAvatar.composeCoversHud(true, true), "transparent compose page leaves the HUD visible");
        assertFalse(HudAvatar.composeKeepsHudVisible(true, false));
        assertTrue(HudAvatar.composeKeepsHudVisible(true, true), "compose counts as a visible HUD presentation");
        assertTrue(HudAvatar.composeKeepsHudVisible(false, false));
        assertFalse(HudAvatar.shouldPeekPin(false, false, true));
        assertTrue(HudAvatar.shouldPeekPin(false, true, true));
        assertFalse(HudAvatar.shouldPeekPin(true, true, true), "an explicit pin is not treated as a temporary peek");
        assertFalse(HudAvatar.shouldPeekPin(false, true, false), "disabled composer cannot peek");
    }

    @Test
    void foldLeavesOnlyTheStatusBarInNativeDom() throws Exception {
        String path = "test/hud-pin-fold.html";
        String html = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/assets/apricityui/apricity/overlays/avatar.html"));
        com.sighs.apricityui.parser.HTML.putTemple(path, html);
        var document = new com.sighs.apricityui.init.Document(path, false);
        try {
            var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            var body = document.getElementById("pinBody");
            assertNotNull(document.getElementById("pinHead"), "the status bar is outside the folding body");
            for (String id : new String[]{"pinTask", "pinMessages", "pinWorking"})
                assertTrue(body == document.getElementById(id).parentElement, id + " folds with the body");

            HudAvatar.applyPinFoldState(body, true);
            assertEquals("none", body.getInlineStylePropertyValue("display"));
            HudAvatar.applyPinFoldState(body, false);
            assertEquals("flex", body.getInlineStylePropertyValue("display"));
            String hud = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "src/main/java/com/minesystem/avatar/HudAvatar.java"));
            assertTrue(hud.indexOf("placePin(current, pin, layout().pin(), side);")
                    < hud.indexOf("applyPinFoldState(AuiDom.byId(current, \"pinBody\"), false);"),
                    "the phone is placed before the fold applies");
            assertTrue(hud.contains("inline(pin, \"display\", phoneVisible(pinShown(), layoutEditing, pinChatFolded()) ? \"flex\" : \"none\")"));
        } finally { document.disposeLifecycle(); }
    }
}
