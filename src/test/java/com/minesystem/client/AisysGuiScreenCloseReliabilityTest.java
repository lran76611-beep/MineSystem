package com.minesystem.client;

import com.minesystem.client.ui.AuiMotion;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies first-click close reliability guards on {@link AisysGuiScreen}. */
class AisysGuiScreenCloseReliabilityTest {
    private static final String PAGE_HTML = """
            <html>
              <body style="width:400px;height:200px;margin:0;padding:0;">
                <div id="bar" class="bar" style="width:400px;height:40px;display:flex;justify-content:flex-end;">
                  <button id="close" style="width:32px;height:32px;"><span>X</span></button>
                </div>
              </body>
            </html>
            """;

    @AfterEach
    void clearViewport() {
        Size.clearViewportOverride();
        System.clearProperty("aui.test.viewport.width");
        System.clearProperty("aui.test.viewport.height");
    }

    @Test
    void shouldRestartOpenAfterPartNeverOverridesActiveClose() {
        AuiMotion motion = new AuiMotion(AuiMotion.Profile.PAGE);
        assertEquals(AuiMotion.Phase.OPENING, motion.phase());
        assertTrue(AisysGuiScreen.shouldRestartOpenAfterPart(motion), "OPENING can restart on part");

        motion.sample(System.nanoTime() + 1_000_000_000L, false);
        assertEquals(AuiMotion.Phase.OPEN, motion.phase());
        assertTrue(AisysGuiScreen.shouldRestartOpenAfterPart(motion), "OPEN can restart on part");

        assertTrue(motion.startClose(1_000L));
        assertEquals(AuiMotion.Phase.CLOSING, motion.phase());
        assertFalse(AisysGuiScreen.shouldRestartOpenAfterPart(motion), "CLOSING must not be overwritten");

        motion.sample(1_000L + 500_000_000L, false);
        assertEquals(AuiMotion.Phase.CLOSED, motion.phase());
        assertFalse(AisysGuiScreen.shouldRestartOpenAfterPart(motion), "CLOSED must not be overwritten");
        assertFalse(AisysGuiScreen.shouldRestartOpenAfterPart(null));
    }

    @Test
    void bindCloseHitRescueRecoversFallbackTargetClickWithoutDoubleFiring() throws Exception {
        Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", "400");
        System.setProperty("aui.test.viewport.height", "200");
        String path = "test/close-rescue.html";
        HTML.putTemple(path, PAGE_HTML);
        Document document = new Document(path, false);
        document.applyViewport(false);
        try (var ignored = Document.withContext(document)) {
            HTML.DocumentRoot parsed = HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);

            Element bar = document.getElementById("bar");
            Element close = document.getElementById("close");
            Element closeSpan = close.querySelector("span");
            assertNotNull(bar);
            assertNotNull(close);
            assertNotNull(closeSpan);

            Element.DOMRect rect = close.getBoundingClientRect();
            assertTrue(rect.width > 0 && rect.height > 0, "#close has laid-out geometry");
            double insideX = rect.left + rect.width / 2.0;
            double insideY = rect.top + rect.height / 2.0;

            AtomicBoolean closing = new AtomicBoolean(false);
            AtomicInteger rescues = new AtomicInteger(0);
            AisysGuiScreen.bindCloseHitRescue(document, closing::get, rescues::incrementAndGet);

            // 1. Fallback target (.bar) inside #close rect -> rescued!
            dispatchClick(document, bar, insideX, insideY, 0);
            assertEquals(1, rescues.get(), "click falling back to .bar inside #close rect must rescue");

            // 2. Click outside #close rect -> ignored.
            dispatchClick(document, bar, Math.max(0.0, rect.left - 20.0), insideY, 0);
            assertEquals(1, rescues.get(), "click outside #close rect must not rescue");

            // 3. Direct #close target or descendant -> must NOT double-fire.
            dispatchClick(document, close, insideX, insideY, 0);
            dispatchClick(document, closeSpan, insideX, insideY, 0);
            assertEquals(1, rescues.get(), "direct #close click must not double-fire");

            // 4. Secondary button -> ignored.
            dispatchClick(document, bar, insideX, insideY, 1);
            assertEquals(1, rescues.get(), "non-primary button must not rescue");

            // 5. Already closing/closed -> ignored.
            closing.set(true);
            dispatchClick(document, bar, insideX, insideY, 0);
            assertEquals(1, rescues.get(), "already closing screen must not rescue again");
        } finally {
            document.disposeLifecycle();
        }
    }

    private static void dispatchClick(Document document, Element target, double x, double y, int button) {
        MouseEvent event = new MouseEvent("click", new Position(x, y), button);
        event.clientX = x;
        event.clientY = y;
        event.button = button;
        MouseEvent.dispatchToTarget(event, document, target);
    }
}
