package com.minesystem.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The composer must stay a working text field, and must not keep newlines.
 *
 * <p>An <input> was tried as the fix and broke the page: no caret on click, and the value
 * never reached the send path, so messages stopped being sent at all. AUI's Input element is
 * not usable as a text field here, so the composer keeps the textarea it has always used.
 *
 * <p>The newline is removed from the value instead of prevented. That distinction matters:
 * AUI consults {@code defaultPrevented} only for {@code beforeinput}, and the Enter path
 * inserts through an internal helper that never raises it, so no key listener can stop it —
 * stripping it afterwards is the only reliable place.
 */
class ChatComposerFieldTest {

    private static final Path PAGE =
            Path.of("src", "main", "resources", "assets", "apricityui", "apricity",
                    "screens", "chat.html");

    private static String page() throws Exception {
        return Files.readString(PAGE, StandardCharsets.UTF_8);
    }

    @Test
    void theComposerIsStillATextarea() throws Exception {
        // The control AUI actually supports for editing. Swapping it broke input entirely.
        String html = page().replaceAll("(?s)<!--.*?-->", "");
        assertTrue(html.contains("id=\"input\""), "the composer field must keep its id");
        assertTrue(html.contains("<textarea"), "the composer must be a textarea");
        assertFalse(html.contains("<input class=\"input\""),
                "an <input> here loses the caret and stops the value reaching submit()");
    }

    @Test
    void newlinesAreStrippedFromTheValue() {
        assertEquals("你好世界", AisysChatUi.singleLine("你好\n世界"));
        assertEquals("你好世界", AisysChatUi.singleLine("你好\r\n世界"));
        assertEquals("你好世界", AisysChatUi.singleLine("你好\r世界"));
        assertEquals("你好世界", AisysChatUi.singleLine("你好\n\n世界"));
        assertEquals("你好世界", AisysChatUi.singleLine("\n你好\n世界\n"));
    }

    @Test
    void strippedNewlinesDoNotJoinWordsWithASpace() {
        // Removing rather than replacing keeps this predictable: an accidental Enter cannot
        // insert a space the player did not type.
        String input = "把木头\n做成木板";
        assertEquals("把木头做成木板", AisysChatUi.singleLine(input));
        assertFalse(AisysChatUi.singleLine(input).contains(" "));
    }

    @Test
    void ordinaryTextIsUntouched() {
        // The listener only rewrites when a newline is present, so normal typing is safe.
        for (String value : new String[]{"hello", "你好，世界！", "minecraft:diamond_sword",
                "1 + 2 = 3", "a\tb"}) {
            assertEquals(value, AisysChatUi.singleLine(value), "changed: " + value);
        }
        assertEquals("", AisysChatUi.singleLine(null));
        assertEquals("", AisysChatUi.singleLine(""));
    }

    @Test
    void nothingPromisesANewlineKey() throws Exception {
        String html = page();
        assertFalse(html.contains("Shift+Enter"),
                "the placeholder must not advertise a newline shortcut");
        for (String lang : new String[]{"en_us", "zh_cn"}) {
            Path file = Path.of("src", "main", "resources", "assets", "minesystem",
                    "lang", lang + ".json");
            assertFalse(Files.readString(file, StandardCharsets.UTF_8).contains("Shift+Enter"),
                    lang + " still advertises Shift+Enter for a newline");
        }
    }
}
