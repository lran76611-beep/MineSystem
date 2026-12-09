package com.minesystem.avatar;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the shipped AUI dependency, without Forge startup, player stores or GPU upload. */
class HudStartupLifecycleTest {
    @Test
    void enablingBeforeTheTemplateScanRemainsPendingWithoutThrowing() {
        String previous = HTML.getTemple(HudAvatar.PAGE);
        HTML.putTemple(HudAvatar.PAGE, null);
        try {
            HudAvatar hud = new HudAvatar();
            assertDoesNotThrow(() -> hud.setEnabled(true));
            assertTrue(hud.isEnabled(), "waiting for resources must not turn the HUD off");
            for (int retry = 0; retry < 3; retry++) assertDoesNotThrow(hud::show);
            assertTrue(Document.get(HudAvatar.PAGE).isEmpty(), "missing templates register no documents");
        } finally {
            HTML.putTemple(HudAvatar.PAGE, previous);
        }
    }

    @Test
    void theProductionFactoryWaitsThenRegistersAndRecreatesARealDocument() {
        String path = "tests/hud-startup-ready.html";
        String previous = HTML.getTemple(path);
        java.util.List<Document> created = new java.util.ArrayList<>();
        try {
            HTML.putTemple(path, null);
            assertNull(HudAvatar.createOverlayWhenReady(true, path));
            assertTrue(Document.get(path).isEmpty());
            HTML.putTemple(path, "<html><head></head><body><div id=\"ready\">Ready</div></body></html>");
            Document first = HudAvatar.createOverlayWhenReady(true, path);
            assertNotNull(first);
            created.add(first);
            assertTrue(first.isActive());
            assertFalse(first.isReloadPersistent(), "ordinary screens must still cover the HUD");
            assertNotNull(first.getElementById("ready"), "the real AUI registry parses the template");
            assertEquals(java.util.List.of(first), Document.get(path));
            first.remove();
            assertTrue(first.isDisposed());
            Document second = HudAvatar.createOverlayWhenReady(true, path);
            assertNotNull(second);
            created.add(second);
            assertNotSame(first, second);
            assertEquals(java.util.List.of(second), Document.get(path));
        } finally {
            created.forEach(Document::remove);
            HTML.putTemple(path, previous);
        }
    }

    @Test
    void aManualDisabledChoiceNeverCreatesEvenWhenTheTemplateIsReady() {
        String path = "tests/hud-startup-disabled.html";
        String previous = HTML.getTemple(path);
        try {
            HTML.putTemple(path, "<html><head></head><body>Not requested</body></html>");
            for (int retry = 0; retry < 3; retry++)
                assertNull(HudAvatar.createOverlayWhenReady(false, path));
            assertTrue(Document.get(path).isEmpty());
        } finally {
            HTML.putTemple(path, previous);
        }
    }

    @Test
    void initializationDefersCreationAndProductionRetriesWithoutDuplicatingActiveDocuments() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/avatar/HudAvatar.java")).replace("\r\n", "\n");
        String init = source.substring(source.indexOf("public void init(ChatStore"),
                source.indexOf("private static void migratePresentation()"));
        assertFalse(init.contains("show();"), "Forge setup must not create native UI on its worker thread");
        assertTrue(init.contains("enabled = AisysConfig.HUD_ENABLED.get();"));
        String show = source.substring(source.indexOf("public void show()"), source.indexOf("private boolean pendingShow()"));
        assertTrue(show.indexOf("document.isActive()") < show.indexOf("createOverlayWhenReady(enabled, PAGE)"));
        assertFalse(show.contains("ApricityUI.createDocument("));
        assertTrue(source.contains("if (pendingShow()) {\n            show();\n            if (document == null) return;"));
    }

    @Test
    void unactivatedCompanionNeverCreatesOrThrashesOverlayDocument() throws Exception {
        assertFalse(HudAvatar.shouldCreateOverlay(true, true),
                "unactivated world must never request overlay creation");
        assertTrue(HudAvatar.shouldCreateOverlay(true, false));
        assertFalse(HudAvatar.shouldCreateOverlay(false, false));

        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/minesystem/avatar/HudAvatar.java")).replace("\r\n", "\n");
        String show = source.substring(source.indexOf("public void show()"), source.indexOf("static Document createOverlayWhenReady"));
        assertTrue(show.indexOf("if (unactivatedCompanion()) return;") >= 0
                        && show.indexOf("if (unactivatedCompanion()) return;") < show.indexOf("createOverlayWhenReady"),
                "show() must refuse overlay creation while companion is unactivated");

        int tickStart = source.indexOf("public void tick() {");
        String tickHead = source.substring(tickStart, tickStart + 900);
        int unactivatedGuard = tickHead.indexOf("if (unactivatedCompanion())");
        int pendingShowCall = tickHead.indexOf("if (pendingShow())");
        assertTrue(unactivatedGuard >= 0 && pendingShowCall > unactivatedGuard,
                "tick() must guard unactivated worlds BEFORE pendingShow()/show() to prevent create/hide thrashing");
    }
}
