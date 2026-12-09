package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.resource.Font;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class AisysPageFontTest {
    @AfterEach
    void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void shippedCssInheritsTheFontIntoActualTextControls() throws Exception {
        for (String screen : List.of("chat", "settings", "goals", "saves", "personas", "cards", "story", "quests", "affinity")) {
            Document page = ScreenThemeDomTest.page(screen, 640);
            var control = screen.equals("chat") ? page.getElementById("input") : page.body.querySelector("button");
            assertNotNull(control, screen);
            String family = control.getComputedStyle().get("font-family");
            assertNotNull(family, screen);
            assertEquals(List.of("Microsoft YaHei", "Microsoft YaHei UI", "Noto Sans SC", "sans-serif"),
                    Font.parseFontFamilies(family), screen);
        }
        String hud = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html"));
        assertFalse(hud.contains("/aisys/ui.css"));
    }

    @Test
    void actualAuiFontPlannerUsesInstalledYaheiAndRetainsFallbacks() {
        String family = "\"Microsoft YaHei\", \"Microsoft YaHei UI\", \"Noto Sans SC\", sans-serif";
        var chain = Font.resolveBaseFontChain(family);
        assertFalse(chain.isEmpty());
        boolean installed = Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ENGLISH))
                .anyMatch(name -> name.equalsIgnoreCase("Microsoft YaHei"));
        if (installed) assertEquals("Microsoft YaHei", chain.get(0).getFamily(Locale.ENGLISH));
        String text = "中文聊天 ABC 123";
        var runs = Font.planFontRuns(family, java.awt.Font.PLAIN, 14, text);
        assertEquals(text, runs.stream().map(Font.FontRun::text).reduce("", String::concat));
        assertFalse(runs.isEmpty());
        if (installed) {
            for (var run : runs) {
                assertEquals("Microsoft YaHei", run.font().getFamily(Locale.ENGLISH));
                assertEquals(-1, run.font().canDisplayUpTo(run.text()));
            }
        }
        assertFalse(Font.resolveBaseFontChain("\"NotAnInstalledAisysFont\", sans-serif").isEmpty());
        System.out.println("YaHei installed=" + installed + "; resolved=" + chain.get(0).getFamily(Locale.ENGLISH));
    }
}
