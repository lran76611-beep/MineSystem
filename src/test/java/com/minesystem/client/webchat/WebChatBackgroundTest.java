package com.minesystem.client.webchat;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class WebChatBackgroundTest {
    @Test void rootAndBodyUseTheSameOpaqueSolidBackgroundForTheComparison() throws Exception {
        String css;
        try (var stream = getClass().getResourceAsStream("/assets/minesystem/webchat/chat.css")) {
            assertNotNull(stream);
            css = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Check only the page background: gradients in the usage ring are not part of this diagnostic.
        for (String selector : new String[]{":root", "body"}) {
            var rule = Pattern.compile("(?m)^" + Pattern.quote(selector) + "\\s*\\{([^}]*)}", Pattern.DOTALL).matcher(css);
            assertTrue(rule.find(), selector);
            var background = Pattern.compile("(?:^|;)\\s*background\\s*:\\s*([^;]+);").matcher(rule.group(1));
            assertTrue(background.find(), selector);
            assertEquals("var(--paper)", background.group(1).trim(), selector + " must not be transparent or a gradient");
            assertFalse(background.find(), selector + " must not override its solid fill");
        }
        var paper = Pattern.compile("--paper\\s*:\\s*(#[0-9a-fA-F]{6})\\s*;").matcher(css);
        assertTrue(paper.find());
        assertEquals("#242a3c", paper.group(1), "night fill stays in the current palette");
        assertTrue(paper.find());
        assertEquals("#fcfbfa", paper.group(1), "the existing light palette is opaque too");
        assertFalse(paper.find());
    }
}
