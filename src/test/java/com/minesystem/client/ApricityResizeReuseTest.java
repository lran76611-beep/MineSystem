package com.minesystem.client;

import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AuiDom;
import com.sighs.apricityui.element.Body;
import com.sighs.apricityui.element.Head;
import com.sighs.apricityui.element.Html;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies ApricityUI 1.3.x {@code ApricityScreen} resize {@link Document}-reuse guards so
 * resizing the Minecraft window or toggling F11 fullscreen never double-binds DOM event listeners.
 */
class ApricityResizeReuseTest {

    private static Document minimalPage(String path) {
        Document document = new Document(path, false);
        document.documentElement = new Html(document);
        document.head = new Head(document);
        document.body = new Body(document);
        document.documentElement.appendChild(document.head);
        document.documentElement.appendChild(document.body);
        document.body.setInlineStyleProperty("width", "400px");
        document.body.setInlineStyleProperty("height", "300px");
        return document;
    }

    @Test
    void closeHitRescueBindsStrictlyOncePerDocument() {
        Document document = minimalPage("test://resize-close-rescue");
        try (var ignored = Document.withContext(document)) {
            Element close = AuiDom.create(document, "button", "close");
            close.setAttribute("id", "close");
            close.setInlineStyleProperty("position", "absolute");
            close.setInlineStyleProperty("left", "10px");
            close.setInlineStyleProperty("top", "10px");
            close.setInlineStyleProperty("width", "30px");
            close.setInlineStyleProperty("height", "30px");
            document.body.appendChild(close);
            AuiDom.inserted(close);
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            AuiDom.commitLayout(document);

            AtomicInteger closes = new AtomicInteger();
            AisysGuiScreen.bindCloseHitRescue(document, () -> false, closes::incrementAndGet);
            AisysGuiScreen.bindCloseHitRescue(document, () -> false, closes::incrementAndGet);
            AisysGuiScreen.bindCloseHitRescue(document, () -> false, closes::incrementAndGet);

            var rect = close.getBoundingClientRect();
            assertTrue(rect.width > 0 && rect.height > 0);
            MouseEvent fallbackClick = new MouseEvent("click",
                    new com.sighs.apricityui.layout.Position(rect.left + rect.width / 2.0, rect.top + rect.height / 2.0),
                    0);
            fallbackClick.target = document.body;
            document.documentElement.dispatchEvent(fallbackClick);
            assertEquals(1, closes.get(), "repeated close-rescue binds on a reused Document must fire once");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test
    void pageThemeInstallBindsStrictlyOncePerDocument() {
        boolean originalNight = AisysPageTheme.isNight();
        Document document = minimalPage("test://resize-theme-once");
        try (var ignored = Document.withContext(document)) {
            Element toggle = AuiDom.create(document, "button", "theme-toggle");
            toggle.setAttribute("id", "themeToggle");
            document.body.appendChild(toggle);
            AuiDom.inserted(toggle);

            AisysPageTheme.apply(document, originalNight);
            AisysPageTheme.install(document);
            AisysPageTheme.install(document);
            AisysPageTheme.install(document);

            assertEquals(originalNight, AisysPageTheme.isNight(document));
            toggle.click();
            assertEquals(!originalNight, AisysPageTheme.isNight(document),
                    "single click must toggle theme once, not double-toggle back to its original state");
            toggle.click();
            assertEquals(originalNight, AisysPageTheme.isNight(document),
                    "second click must toggle theme back to its original state");
        } finally {
            if (AisysPageTheme.isNight() != originalNight) {
                Element toggle = document.getElementById("themeToggle");
                if (toggle != null) {
                    try (var ignored = Document.withContext(document)) {
                        toggle.click();
                    }
                }
            }
            document.disposeLifecycle();
        }
    }

    @Test
    void markDocumentInitializedTracksLiveDocumentAndResetsOnRemoved() {
        AisysGuiScreen screen = new AisysGuiScreen("screens/test.html") { };
        Document first = minimalPage("test://resize-guard-1");
        Document second = minimalPage("test://resize-guard-2");
        try {
            assertFalse(screen.isDocumentInitialized(first));
            assertTrue(screen.markDocumentInitialized(first), "first init for document succeeds");
            assertTrue(screen.isDocumentInitialized(first));
            assertFalse(screen.markDocumentInitialized(first), "reused document on resize skips re-init");

            assertTrue(screen.markDocumentInitialized(second), "a fresh document initializes cleanly");
            assertTrue(screen.isDocumentInitialized(second));
            assertFalse(screen.markDocumentInitialized(second));

            screen.removed();
            assertFalse(screen.isDocumentInitialized(second), "removed() clears initialization tracking");
            assertTrue(screen.markDocumentInitialized(second), "reopening initializes cleanly after removed()");
        } finally {
            first.disposeLifecycle();
            second.disposeLifecycle();
        }
    }

    @Test
    void everyApricityScreenSubclassGuardsAgainstResizeDocumentReuse() throws Exception {
        Path clientDir = Path.of("src/main/java/com/minesystem/client");
        List<String> unguarded = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> stream = Files.list(clientDir)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(file);
                boolean extendsAisys = src.contains("extends AisysGuiScreen");
                boolean extendsApricity = src.contains("extends ApricityScreen");
                if (!extendsAisys && !extendsApricity) continue;
                String name = file.getFileName().toString();
                if ("AisysGuiScreen.java".equals(name)) continue;
                checked++;
                boolean hasGuard = extendsAisys
                        ? src.contains("markDocumentInitialized(")
                        : src.contains("initializedDocument");
                if (!hasGuard) unguarded.add(name);
            }
        }
        assertTrue(checked >= 15, "expected at least 15 ApricityScreen subclasses, checked " + checked);
        assertTrue(unguarded.isEmpty(),
                "Every ApricityScreen subclass must guard init() against AUI 1.3.x resize Document reuse: " + unguarded);
    }
}
