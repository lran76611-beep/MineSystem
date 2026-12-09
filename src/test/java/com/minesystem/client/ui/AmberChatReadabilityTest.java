package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Read the shipped cascade and dynamic rows, not just the NIGHT palette constants. */
class AmberChatReadabilityTest {
    @TempDir Path directory;

    @AfterEach void clearViewport() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test void userTextContrastsWithItsOwnNightBubble() throws Exception {
        for (int width : new int[]{320, 480, 854}) {
            var doc = ScreenThemeDomTest.page("chat", width);
            var user = AisysChatUi.appendMessage(doc, "user", "那就从暮色开始吧");
            readable(user, user, 7.0);
        }
    }

    @Test void knowledgeCardLinkTextRemainsReadable() throws Exception {
        CardStore.init(directory.resolve("cards").toFile());
        var card = new KnowledgeCard();
        card.id = "night-card";
        card.title = "暮色森林传送门（1.20.1）";
        card.summary = "传送门的准备与步骤";
        card.source = "测试资料";
        card.sections = List.of(KnowledgeCard.Section.prose("准备", "水池与植物"),
                KnowledgeCard.Section.of("材料", List.of("钻石 ×1", "minecraft:diamond")));
        CardStore.save(card);
        for (int width : new int[]{320, 480, 854}) {
            var doc = ScreenThemeDomTest.page("chat", width);
            var row = AisysChatUi.appendCard(doc, card.id);
            assertNotNull(row);
            assertEquals("link", row.getAttribute("role"));
            assertNull(row.querySelector(".card-body"));
            readable(row.querySelector(".card-title"), row, 7.0);
            readable(row.querySelector(".card-go"), row, 4.5);
        }
    }

    private static void readable(Element text, Element surface, double minimum) {
        assertNotNull(text);
        String ink = text.getComputedStyle().get("color");
        String paper = surface.getComputedStyle().get("background-color");
        double a = luminance(ink), b = luminance(paper);
        double ratio = (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
        assertTrue(ratio >= minimum, text.getAttribute("class") + " contrast " + ratio
                + " < " + minimum + " (" + ink + " on " + paper + ")");
    }

    private static double luminance(String hex) {
        assertNotNull(hex);
        assertTrue(hex.matches("#[0-9a-fA-F]{6}"), "resolved opaque colour: " + hex);
        double result = 0;
        double[] weights = {.2126, .7152, .0722};
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(hex.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            result += weights[i] * (c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4));
        }
        return result;
    }
}
