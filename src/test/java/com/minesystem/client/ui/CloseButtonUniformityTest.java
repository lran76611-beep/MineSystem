package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every native page closes with the same round "×" at the far right of its top bar, never a "关闭" word. */
class CloseButtonUniformityTest {
    private static final Path SCREENS = Path.of("src/main/resources/assets/apricityui/apricity/screens");
    private static final Pattern CLOSE = Pattern.compile("<button[^>]*id=\"close\"[^>]*>([^<]*)</button>");

    @Test
    void everyPageClosesWithACrossAtTheRightOfItsBar() throws Exception {
        for (String page : List.of("chat", "cards", "goals", "quests", "settings", "personas", "saves", "affinity", "story")) {
            String html = Files.readString(SCREENS.resolve(page + ".html"));
            Matcher close = CLOSE.matcher(html);
            assertTrue(close.find(), page + " has a close button");
            assertTrue(close.group(1).trim().equals("×"), page + " shows a cross, not a word: " + close.group(1));
            assertTrue(close.group(0).contains("close") && (close.group(0).contains("class=\"close\"")
                    || close.group(0).contains(" close\"") || close.group(0).contains("icon-btn")), page + " uses the round close style");
            String bar = html.substring(0, close.start());
            int spacer = Math.max(bar.lastIndexOf("bar-spacer"), bar.lastIndexOf("class=\"spacer\""));
            int barStart = Math.max(bar.lastIndexOf("class=\"bar"), bar.lastIndexOf("class=\"head bar"));
            assertTrue(spacer > barStart, page + ": a spacer pushes the cross to the right end of the bar");
            int barEnd = html.indexOf("</", close.end());
            String after = html.substring(close.end(), barEnd < 0 ? html.length() : barEnd);
            assertFalse(after.contains("<button"), page + ": the cross is the last control in the bar");
        }
        String goals = Files.readString(Path.of("src/main/java/com/minesystem/client/ui/AisysGoalsUi.java"));
        assertFalse(goals.contains("setText(document, CLOSE_ID, \"minesystem.sources.close\")"),
                "the goals page no longer writes the word over its cross");
        for (String screen : List.of("AisysCardsScreen", "AisysQuestScreen")) {
            String source = Files.readString(Path.of("src/main/java/com/minesystem/client/" + screen + ".java"));
            assertFalse(source.matches("(?s).*setTextContent\\(Component\\.translatable\\(\"minesystem\\.(cards|quests)\\.close\"\\).*"),
                    screen + " no longer writes the word over its cross");
            assertTrue(source.contains("close.setTextContent(\"×\")"), screen + " keeps the cross");
        }
    }

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void changedPageControlsAreRoundAtTheRightAfterNativeLayout() throws Exception {
        for (String page : List.of("chat", "cards", "goals", "quests")) {
            for (int width : new int[]{512, 960}) {
                Document document = ScreenThemeDomTest.page(page, width, 540);
                try (var context = Document.withContext(document)) {
                    verifyCloseGeometry(document, page);
                    if (page.equals("goals")) {
                        document.getElementById("activate").setInlineStyleProperty("display", "none");
                        verifyCloseGeometry(document, page + " without activation");
                    }
                } finally { document.disposeLifecycle(); }
            }
        }
    }

    private static void verifyCloseGeometry(Document document, String label) {
        document.commitRenderState();
        com.minesystem.client.ui.AuiDom.commitLayout(document);
        Element close = document.getElementById("close");
        assertNotNull(close);
        assertEquals("关闭", close.getAttribute("aria-label"));
        var rect = close.getBoundingClientRect();
        var bar = close.parentElement.getBoundingClientRect();
        assertTrue(rect.width > 0 && rect.height > 0, label + " visible close geometry");
        assertEquals(rect.width, rect.height, 1.0, label + " circular control");
        assertTrue(rect.x + rect.width <= bar.x + bar.width + 1, label + " within right edge");
        assertTrue(bar.x + bar.width - rect.x - rect.width < 36, label + " at right edge, not after preceding text");
        assertTrue(rect.y >= bar.y - 1 && rect.y + rect.height <= bar.y + bar.height + 1,
                label + " within top bar");
        // Exercise AUI's real lazy query after invalidation; no click is dispatched.
        document.markHitTestDirtyAll();
        Element hit = document.hitTest(new Position(rect.x + rect.width / 2, rect.y + rect.height / 2));
        while (hit != null && hit != close) hit = hit.parentElement;
        assertEquals(close, hit, label + " close is hit on first query without clicking");
    }
}
