package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.parser.CSS;
import com.sighs.apricityui.layout.Size;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class AmberChatDomTest {
    @AfterEach void clear() {
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }
    @Test void amberCoversNativePagesWithoutReplayingChatHistory() throws Exception {
        var doc = ScreenThemeDomTest.page("chat", 854);
        var ai = AisysChatUi.appendMessage(doc, "ai", "观测者的书页消息");
        var user = AisysChatUi.appendMessage(doc, "user", "玩家消息");
        assertEquals("#242a3c", ai.getComputedStyle().get("background-color").toLowerCase());
        assertEquals("#2e3b58", user.getComputedStyle().get("background-color").toLowerCase());
        assertEquals("none", ai.getComputedStyle().get("animation"));
        assertEquals("transparent", doc.documentElement.getComputedStyle().get("background-color"));
        assertEquals("none", doc.body.querySelector(".aisys-particles").getComputedStyle().get("display"));
        assertEquals("none", doc.body.querySelector(".portrait-ribbon").getComputedStyle().get("pointer-events"));
        Path pages = Path.of("src/main/resources/assets/apricityui/apricity/screens");
        for (String page : new String[]{"settings", "goals", "personas", "saves", "cards", "quests", "story", "affinity"})
            assertTrue(Files.readString(pages.resolve(page + ".html")).contains("/aisys/amber.css"));
    }
    @Test void chatUsesNightPaletteAndCircleRingLayoutAcrossSmallWidths() throws Exception {
        for (int width : new int[]{320, 480, 854}) {
            var doc = ScreenThemeDomTest.page("chat", width);
            var input = doc.getElementById("input");
            var ai = AisysChatUi.appendMessage(doc, "ai", "night palette");
            var ring = doc.getElementById("ctxRing");
            assertNotNull(ring);
            assertTrue(ring.getBoundingClientRect().width > 0);
            assertEquals("#eceef6", input.getComputedStyle().get("color").toLowerCase(),
                    "NIGHT override targets the actual textarea.input selector");
            assertEquals("rgba(36,42,60,0.90)", doc.body.querySelector(".composer").getComputedStyle()
                    .get("background-color").toLowerCase().replace(" ", ""));
            assertEquals("#242a3c", ai.getComputedStyle().get("background-color").toLowerCase());
            assertEquals("#eceef6", ai.getComputedStyle().get("color").toLowerCase());
            assertTrue(Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/amber.css"))
                    .contains("textarea.input::placeholder, .app input.input::placeholder { color: var(--ink-soft); }"));
            assertTrue(doc.body.querySelector("#ctxRing").getBoundingClientRect().width > 0);
        }
    }

    @Test void contextRingFractionsStayBounded() {
        assertEquals(0.0, AisysChatUi.contextRingDrawFraction(0, 0));
        assertEquals(0.0, AisysChatUi.contextRingDrawFraction(-1, 0));
        assertEquals(0.35, AisysChatUi.contextRingDrawFraction(1, 0));
        assertEquals(0.0, AisysChatUi.contextRingDrawFraction(-1, 100));
        assertEquals(1.0, AisysChatUi.contextRingDrawFraction(200, 100));
    }
    @Test void composerAndControlsFitActualSmallGuiViewports() throws Exception {
        for (int[] viewport : new int[][]{{320,180},{480,270},{854,480}}) {
            int w=viewport[0], h=viewport[1];
            Document doc = ScreenThemeDomTest.page("chat", w);
            try (var context = Document.withContext(doc)) {
            System.setProperty("aui.test.viewport.height", Integer.toString(h));
            doc.body.setInlineStyleProperty("height", h+"px");
            doc.body.getChildren().get(0).setInlineStyleProperty("height", h+"px");
            AisysChatUi.appendMessage(doc, "ai", "这是较长的中文回复，用来检查纸页气泡与输入框在小尺寸界面中的布局。");
            doc.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(doc);
            for (String id : new String[]{"input","send","close","messages"}) {
                var box=doc.getElementById(id).getBoundingClientRect();
                assertTrue(box.width>0 && box.height>0,id+" must remain usable at "+w+"x"+h);
                assertTrue(box.left>=-1 && box.right<=w+1,id+" horizontal bounds "+box.left+".."+box.right);
                assertTrue(box.top>=-1 && box.bottom<=h+1,id+" vertical bounds "+box.top+".."+box.bottom+" at "+h);
            }
            }
        }
    }
}
