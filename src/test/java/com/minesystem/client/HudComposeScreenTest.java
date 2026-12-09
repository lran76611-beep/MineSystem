package com.minesystem.client;

import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.ChatReferenceUi;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The HUD message box's compose page (docs/DESIGN_HUD_COMPOSER.html). */
class HudComposeScreenTest {
    private static final Path PAGE = Path.of("src/main/resources/assets/apricityui/apricity/screens/compose.html");

    @Test void thePageSitsWhereTheHudBoxIs() {
        double[] placed = HudComposeScreen.placement(new double[]{0.25, 0.8, 0.5, 0.05}, 800, 400);
        assertEquals(200, placed[0], 1e-9, "left");
        assertEquals(400, placed[1], 1e-9, "width");
        assertEquals(60, placed[2], 1e-9, "bottom: what is left below the box");
        assertEquals(20.0 / 2.8, placed[3], 1e-9, "the font follows the box height");
        assertEquals(7.0, HudComposeScreen.placement(new double[]{0, 0.99, 1, 0.001}, 800, 400)[3], 1e-9);
    }

    @Test void thePageReusesTheChatReferencePickerAndStaysTransparent() throws Exception {
        String html = Files.readString(PAGE);
        for (String id : List.of(ChatReferenceUi.ADD, ChatReferenceUi.PANEL, ChatReferenceUi.DRAFT, ChatReferenceUi.TYPE,
                ChatReferenceUi.SEARCH, ChatReferenceUi.RESULTS, ChatReferenceUi.STATUS, ChatReferenceUi.ENGINE,
                ChatReferenceUi.RANGE, ChatReferenceUi.PAGES, ChatReferenceUi.COUNT, ChatReferenceUi.PREVIOUS,
                ChatReferenceUi.NEXT, ChatReferenceUi.CLOSE, "input", HudComposeScreen.WRAP_ID, HudComposeScreen.SEND_ID,
                HudComposeScreen.HINT_ID, HudComposeScreen.STATUS_ID))
            assertTrue(html.contains("id=\"" + id + "\""), id);
        assertFalse(html.contains("/aisys/ui.css") || html.contains("/aisys/amber.css"),
                "no full-page sheets: the world shows through");
        assertTrue(html.contains("background: transparent"));
    }

    @Test void itTypesWithTheImeAndSharesTheChatDraft() throws Exception {
        String ime = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysImeCompat.java"));
        assertTrue(ime.contains("\"com.minesystem.client.HudComposeScreen\""));
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(screen.contains("ChatDrafts.remember(conversation"));
        assertTrue(screen.contains("loop.sendReferencedMessage("));
        assertTrue(screen.contains("AisysImeCompat.forceImeOff();"));
        assertFalse(screen.contains("loop.isBusy()"),
                "AgentLoop admission preserves explicit-player priority over proactive work");
        assertTrue(screen.contains("if (!currentBinding(document)) return;"));
    }


    @Test void openingTheTransparentPageDoesNotBlockHudPresentationOrProactiveHandoff() throws Exception {
        String hud = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(hud.contains("screen instanceof com.minesystem.client.HudComposeScreen"));
        assertTrue(hud.contains("composeKeepsHudVisible(minecraft.screen != null, composePageOpen())"),
                "an in-flight reply remains a presentation gate while compose is open");
        assertTrue(hud.contains("composeCoversHud(true, composePageOpen())"),
                "only the transparent compose page is exempted from screen coverage");
        assertTrue(hud.contains("if (Minecraft.getInstance().screen != null && !composePageOpen()) return false;"),
                "ordinary screens still hold the reply handoff");
    }
    @Test void sentHistoryIsBoundedAndIsolatedByConversationAndHistoryEpoch() {
        Object first = new Object();
        Object second = new Object();
        HudComposeScreen.remember(first, 4L, "first conversation");
        HudComposeScreen.remember(first, 5L, "after clear");
        HudComposeScreen.remember(second, 4L, "other conversation");
        assertEquals(List.of("first conversation"), HudComposeScreen.historyFor(first, 4L));
        assertEquals(List.of("after clear"), HudComposeScreen.historyFor(first, 5L));
        assertEquals(List.of("other conversation"), HudComposeScreen.historyFor(second, 4L));
        for (int i = 0; i < HudComposeScreen.HISTORY_LIMIT + 3; i++)
            HudComposeScreen.remember(second, 4L, "message " + i);
        assertEquals(HudComposeScreen.HISTORY_LIMIT, HudComposeScreen.historyFor(second, 4L).size());
        List<String> history = HudComposeScreen.historyFor(second, 4L);
        assertEquals("message 22", history.get(history.size() - 1));
    }

    @Test void multilineInputIsNoLongerFlattenedByLaterEdits() throws Exception {
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(screen.contains("ChatDrafts.remember(conversation, value);"));
        assertFalse(screen.contains("AisysChatUi.singleLine(value)"));
    }
    @Test void domClicksKeepControlsOpenAndCloseOnlyOutsideTheComposer() throws Exception {
        String path = "test/compose-clicks.html";
        com.sighs.apricityui.parser.HTML.putTemple(path, Files.readString(PAGE));
        var document = new com.sighs.apricityui.init.Document(path, false);
        try {
            var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            var closes = new java.util.concurrent.atomic.AtomicInteger();
            var sends = new java.util.concurrent.atomic.AtomicInteger();
            HudComposeScreen.bindOutsideClick(document, closes::incrementAndGet);
            var send = document.getElementById(HudComposeScreen.SEND_ID);
            send.addEventListener("click", event -> sends.incrementAndGet());
            com.sighs.apricityui.event.Event.tiggerEvent(new com.sighs.apricityui.event.Event(send, "click"));
            assertEquals(1, sends.get());
            assertEquals(0, closes.get());
            document.getElementById(ChatReferenceUi.PANEL).setInlineStyleProperty("display", "flex");
            com.sighs.apricityui.event.Event.tiggerEvent(new com.sighs.apricityui.event.Event(
                    document.getElementById(ChatReferenceUi.SEARCH), "click"));
            assertEquals(0, closes.get(), "reference controls are inside the same compose wrapper");
            var outside = new com.sighs.apricityui.event.Event(document.body, "click");
            outside.cancelable = true;
            com.sighs.apricityui.event.Event.tiggerEvent(outside);
            assertEquals(1, closes.get());
            assertTrue(outside.defaultPrevented);
            assertTrue(outside.isPropagationStopped());
        } finally { document.disposeLifecycle(); }
    }

    @Test void multilineHeightIncludesPaddingAndCapsAtFourLines() {
        assertEquals(1.45 * 9 + 4, HudComposeScreen.inputHeight(1, 9), 1e-9);
        assertEquals(HudComposeScreen.inputHeight(HudComposeScreen.MAX_LINES, 9), HudComposeScreen.inputHeight(9, 9), 1e-9);
    }

    @Test void theHudIsDrawnBeneathThePageWhileTyping() throws Exception {
        String hud = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(hud.contains("boolean covered = overlayManuallyRendered(minecraftScreenOpen(), composePageOpen());"),
                "compose participates in the manual-render gate and ordinary screens remain covered");
        assertTrue(hud.contains("if (current.isManuallyRendered() != covered) current.setManuallyRendered(covered);"));
        assertTrue(hud.contains("Base.drawOverlayDocument(graphics.pose(), current);"));
        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        int under = screen.indexOf("hud.drawUnderComposePage(graphics);");
        assertTrue(under > 0 && under < screen.indexOf("super.render(graphics, mouseX, mouseY, partialTick);", under),
                "the HUD goes down first, the field and picker over it");
        String page = Files.readString(PAGE);
        assertTrue(page.contains(".compose-row { display: flex; flex-direction: row; align-items: flex-end;"));
    }
    @Test void underlayGateExcludesEveryHiddenOrStaleState() {
        assertTrue(com.minesystem.avatar.HudAvatar.shouldDrawUnderCompose(true, false, true, false));
        assertFalse(com.minesystem.avatar.HudAvatar.shouldDrawUnderCompose(false, false, true, false), "disabled");
        assertFalse(com.minesystem.avatar.HudAvatar.shouldDrawUnderCompose(true, true, true, false), "disposed");
        assertFalse(com.minesystem.avatar.HudAvatar.shouldDrawUnderCompose(true, false, false, false), "page closed");
        assertFalse(com.minesystem.avatar.HudAvatar.shouldDrawUnderCompose(true, false, true, true), "F1 hideGui");
        assertTrue(com.minesystem.avatar.HudAvatar.overlayManuallyRendered(false, true), "compose excludes the overlay from input and cursor passes");
        assertFalse(com.minesystem.avatar.HudAvatar.overlayManuallyRendered(false, false), "closing restores ordinary overlay passes");
        assertTrue(com.minesystem.avatar.HudAvatar.overlayManuallyRendered(true, false), "other screens remain covered");
    }

    @Test void multilineFitChangesTheCommittedNativeTextareaBox() throws Exception {
        String html = Files.readString(PAGE);
        String css = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        System.setProperty("aui.test.viewport.width", "640");
        System.setProperty("aui.test.viewport.height", "360");
        var document = new com.sighs.apricityui.init.Document("test/compose-fit.html", false);
        try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
            com.sighs.apricityui.init.Element.register("textarea",
                    (owner, tag) -> new com.sighs.apricityui.element.TextArea(owner));
            document.applyViewport(false);
            com.sighs.apricityui.parser.HTML.putTemple("test/compose-fit.html", html);
            var parsed = com.sighs.apricityui.parser.HTML.create(document, "test/compose-fit.html");
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.body.setInlineStyleProperty("width", "640px");
            document.body.setInlineStyleProperty("height", "360px");
            com.sighs.apricityui.parser.CSS.readCSS(css, document.CSSCache, "test://compose-fit.css",
                    new com.sighs.apricityui.layout.Size(640, 360));
            document.rebuildSelectorIndex();
            document.documentElement.invalidateStyle();
            document.body.invalidateStyle();
            document.flushPendingStyleUpdates();
            document.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(document);
            var input = assertInstanceOf(com.sighs.apricityui.element.TextArea.class,
                    document.getElementById(com.minesystem.client.ui.AisysChatUi.INPUT_ID));
            var composer = document.getElementById("composer");
            var row = input.parentElement;
            var wrap = document.getElementById(HudComposeScreen.WRAP_ID);
            wrap.setInlineStyleProperty("width", "220px");
            com.minesystem.client.ui.AuiDom.touch(row);
            com.minesystem.client.ui.AuiDom.touch(wrap);
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            double width = input.getBoundingClientRect().width;
            assertTrue(width > 0, "native AUI layout supplies the field width");
            input.setValue("a");
            input.setSelectionRange(1, 1);
            assertEquals(1, HudComposeScreen.sizeInput(input, composer, input.getValue()));
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            double oneLine = input.getBoundingClientRect().height;
            var rowBox = row.getBoundingClientRect();
            var composerBox = composer.getBoundingClientRect();
            assertTrue(input.getBoundingClientRect().top >= rowBox.top - .1);
            assertTrue(input.getBoundingClientRect().top + oneLine <= rowBox.top + rowBox.height + .1);
            assertTrue(rowBox.top >= composerBox.top - .1 && rowBox.top + rowBox.height <= composerBox.top + composerBox.height + .1);

            for (int wantedLines : new int[]{2, 3}) {
                String text = null;
                for (int chars = 1; chars <= 200; chars++) {
                    String candidate = "一".repeat(chars);
                    com.sighs.apricityui.style.Text measured = com.sighs.apricityui.style.Text.of(input);
                    measured.content = candidate;
                    if (com.sighs.apricityui.style.Text.wrap(measured,
                            com.sighs.apricityui.layout.Box.of(input).innerSize().width()).lines().size() == wantedLines) {
                        text = candidate;
                        break;
                    }
                }
                assertNotNull(text, "native metrics can produce exactly " + wantedLines + " lines");
                input.setValue(text);
                input.setSelectionRange(text.length(), text.length());
                int actualLines = HudComposeScreen.sizeInput(input, composer, input.getValue());
                assertEquals(wantedLines, actualLines, "native AUI wrapping for " + wantedLines + " lines");
                document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
                double height = input.getBoundingClientRect().height;
                assertEquals(HudComposeScreen.inputHeightForLineHeight(wantedLines,
                        com.sighs.apricityui.style.Text.of(input).lineHeight), height, 0.1);
                var currentRow = row.getBoundingClientRect();
                assertTrue(input.getBoundingClientRect().top >= currentRow.top - .1
                        && input.getBoundingClientRect().top + height <= currentRow.top + currentRow.height + .1,
                        "textarea content box fits its committed " + wantedLines + " line row");
            }

            String longText = "一".repeat(80);
            input.setValue(longText);
            input.setSelectionRange(longText.length(), longText.length());
            int wrappedLines = com.sighs.apricityui.style.Text.wrap(
                    com.sighs.apricityui.style.Text.of(input),
                    com.sighs.apricityui.layout.Box.of(input).innerSize().width()).lines().size();
            assertTrue(wrappedLines > HudComposeScreen.MAX_LINES, "native AUI wrapping exceeds the growth cap");
            assertEquals(wrappedLines, HudComposeScreen.sizeInput(input, composer, input.getValue()));
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            double capped = input.getBoundingClientRect().height;
            assertEquals(HudComposeScreen.inputHeightForLineHeight(HudComposeScreen.MAX_LINES,
                    com.sighs.apricityui.style.Text.of(input).lineHeight), capped, 0.1);
            assertTrue(capped > oneLine, "native textarea grows to four lines");
            assertTrue(input.scrollHeight > capped, "native input/caret lifecycle records wrapped overflow");
            var cappedRow = row.getBoundingClientRect();
            assertTrue(input.getBoundingClientRect().top >= cappedRow.top - .1
                    && input.getBoundingClientRect().top + capped <= cappedRow.top + cappedRow.height + .1,
                    "four-line textarea stays within the bottom-aligned row");
            // First wrap: the library's caret clamp runs against the still-one-line box and pins the newest line.
            input.setValue("a");
            input.setSelectionRange(1, 1);
            HudComposeScreen.sizeInput(input, composer, "a");
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            assertEquals(oneLine, input.getBoundingClientRect().height, 0.1, "back to a one-line box");
            String wrapped = null;
            for (int chars = 1; chars <= 200 && wrapped == null; chars++) {
                com.sighs.apricityui.style.Text measured = com.sighs.apricityui.style.Text.of(input);
                measured.content = "一".repeat(chars);
                if (com.sighs.apricityui.style.Text.wrap(measured,
                        com.sighs.apricityui.layout.Box.of(input).innerSize().width()).lines().size() == 2) wrapped = measured.content;
            }
            assertNotNull(wrapped);
            input.setValue(wrapped);
            input.setSelectionRange(wrapped.length(), wrapped.length());
            var clamp = com.sighs.apricityui.element.AbstractText.class.getDeclaredMethod("clampScroll");
            clamp.setAccessible(true);
            clamp.invoke(input);
            assertTrue(input.scrollTop > 0, "precondition: caret clamp pins the newest line in the one-line box");
            assertEquals(2, HudComposeScreen.sizeInput(input, composer, wrapped));
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            assertEquals(0.0, input.scrollTop, 1e-9, "first line visible after the first wrap grows the box");
            assertEquals(0.0, input.targetScrollTop, 1e-9, "no pending animated scroll back to the last line");

            input.setValue("short");
            input.setSelectionRange(5, 5);
            assertEquals(1, HudComposeScreen.sizeInput(input, composer, input.getValue()));
            document.flushPendingStyleUpdates(); document.commitRenderState(); com.minesystem.client.ui.AuiDom.commitLayout(document);
            assertEquals(oneLine, input.getBoundingClientRect().height, 0.1, "native textarea shrinks again");

        } finally {
            document.disposeLifecycle();
            com.sighs.apricityui.init.Element.register("textarea", com.sighs.apricityui.init.Element::new);
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test void amberCompanionSlateStyleUsesPrivateTokensAndTransformOnlyTransitions() throws Exception {
        String html = Files.readString(PAGE);
        assertTrue(html.contains("border-radius: 12px;"), "composer uses crisp 12px slate radius");
        assertTrue(html.contains("border-radius: 8px;"), "action buttons use crisp 8px slate radius");
        for (String token : List.of("--cmp-surface:", "--cmp-border:", "--cmp-shadow:",
                "--cmp-add-bg:", "--cmp-add-bg-hover:", "--cmp-add-border:", "--cmp-add-ink:",
                "--cmp-send-bg:", "--cmp-send-ink:", "--cmp-send-border:")) {
            assertTrue(html.contains(token), "missing page-private token " + token);
        }
        assertFalse(html.contains("--aisys-shadow-paper"), "must not use --aisys-shadow-paper overwritten by tokens.css");
        assertFalse(html.contains("--aisys-shadow-glow"), "must not use --aisys-shadow-glow overwritten by tokens.css");
        assertFalse(html.contains("--aisys-ink-on-accent"), "must not use --aisys-ink-on-accent overwritten by tokens.css");
        assertFalse(html.contains("background-color var(--dur-hover"), "transition must only animate transform");
        assertFalse(html.contains("color var(--dur-hover"), "transition must only animate transform");
        assertFalse(html.contains("border-color"), "no border-color in transitions or rules");
        assertFalse(html.contains("animation: aisys-unfold"), "compose-wrap must not bounce away from #pinComposeSlot");
        assertFalse(html.contains("backdrop-filter:"), "AUI 1.2.7 Zero-FBO hygiene");
        assertFalse(html.contains("filter:"), "AUI 1.2.7 Zero-FBO hygiene");
        assertFalse(html.contains(":empty"), "AUI 1.2.7 hygiene");
        assertTrue(html.contains("rgba(254, 251, 246, 0.98)") && html.contains("rgba(36, 42, 60, 0.96)"),
                "distinct Day and Night slate surface tokens");
    }

    @Test void nightAndDayThemesRenderSlateSurfaceAndBorderWithoutPinkGlowLeakage() throws Exception {
        String html = Files.readString(PAGE);
        String inlineCss = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        String tokensCss = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/tokens.css"));
        System.setProperty("aui.test.viewport.width", "640");
        System.setProperty("aui.test.viewport.height", "360");
        try {
            for (boolean night : new boolean[]{true, false}) {
                String path = "test/compose-theme-" + (night ? "night" : "day") + ".html";
                var document = new com.sighs.apricityui.init.Document(path, false);
                try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                    document.applyViewport(false);
                    com.sighs.apricityui.parser.HTML.putTemple(path, html);
                    var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
                    assertNotNull(parsed);
                    document.documentElement = parsed.documentElement();
                    document.head = parsed.head();
                    document.body = parsed.body();
                    com.sighs.apricityui.parser.CSS.readCSS(inlineCss, document.CSSCache, "test://compose-inline.css",
                            new com.sighs.apricityui.layout.Size(640, 360));
                    com.sighs.apricityui.parser.CSS.readCSS(tokensCss, document.CSSCache, "test://tokens.css",
                            new com.sighs.apricityui.layout.Size(640, 360));
                    document.rebuildSelectorIndex();
                    AisysPageTheme.apply(document, night);
                    HudComposeScreen.applyThemeStyles(document);
                    document.flushPendingStyleUpdates();

                    assertEquals("transparent", document.documentElement.getComputedStyle().get("background-color"));
                    var composer = document.getElementById("composer");
                    assertNotNull(composer);
                    assertEquals("12px", composer.getInlineStylePropertyValue("border-radius"));
                    String bg = composer.getInlineStylePropertyValue("background");
                    String border = composer.getInlineStylePropertyValue("border");
                    String shadow = composer.getInlineStylePropertyValue("box-shadow");
                    assertFalse(shadow.contains("231, 155, 164") || shadow.contains("231,155,164"),
                            "no pink rose glow leakage in " + (night ? "Night" : "Day"));
                    if (night) {
                        assertTrue(bg.contains("rgba(36, 42, 60, 0.96)"), bg);
                        assertTrue(border.contains("rgba(232, 182, 90, 0.56)"), border);
                        assertTrue(shadow.contains("rgba(232, 182, 90, 0.22)"), shadow);
                    } else {
                        assertTrue(bg.contains("rgba(254, 251, 246, 0.98)"), bg);
                        assertTrue(border.contains("rgba(196, 138, 36, 0.54)"), border);
                        assertTrue(shadow.contains("rgba(196, 138, 36, 0.18)"), shadow);
                    }
                    assertEquals("8px", document.getElementById(ChatReferenceUi.ADD).getInlineStylePropertyValue("border-radius"));
                    assertEquals("8px", document.getElementById(HudComposeScreen.SEND_ID).getInlineStylePropertyValue("border-radius"));
                } finally {
                    document.disposeLifecycle();
                }
            }
        } finally {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test void domEscapeClosesEvenWhenInputOrReferenceSearchIsFocused() throws Exception {
        String path = "test/compose-escape.html";
        com.sighs.apricityui.parser.HTML.putTemple(path, Files.readString(PAGE));
        var document = new com.sighs.apricityui.init.Document(path, false);
        try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
            var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            var escapes = new java.util.concurrent.atomic.AtomicInteger();
            HudComposeScreen.bindEscapeKey(document, escapes::incrementAndGet);

            var input = document.getElementById(com.minesystem.client.ui.AisysChatUi.INPUT_ID);
            assertNotNull(input);
            input.focus();
            var inputEsc = com.sighs.apricityui.event.KeyEvent.triggerEvent(
                    document, "keydown", org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0, false,
                    com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
            assertEquals(1, escapes.get(), "Escape bubbles from focused #input to documentElement");
            assertTrue(inputEsc.defaultPrevented, "DOM Escape prevents AUI from swallowing the key");

            var search = document.getElementById(ChatReferenceUi.SEARCH);
            assertNotNull(search);
            document.getElementById(ChatReferenceUi.PANEL).setInlineStyleProperty("display", "flex");
            search.focus();
            var searchEsc = com.sighs.apricityui.event.KeyEvent.triggerEvent(
                    document, "keydown", org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0, false,
                    com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
            assertEquals(2, escapes.get(), "Escape bubbles from focused #referenceSearch to documentElement");
            assertTrue(searchEsc.defaultPrevented);

            document.clearFocus();
            var bodyEsc = com.sighs.apricityui.event.KeyEvent.triggerEvent(
                    document, "keydown", org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0, false,
                    com.sighs.apricityui.event.KeyEvent.Source.INPUT_EVENT);
            assertEquals(3, escapes.get(), "Escape still fires when no element is focused");
            assertTrue(bodyEsc.defaultPrevented);
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test void quickChatKeyIsUnboundByDefaultAndChatMentionOpensComposeWithDomEscape() throws Exception {
        String keys = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java"));
        assertTrue(keys.contains("QUICK_CHAT = unbound(\"key.minesystem.quick_chat\")"),
                "QUICK_CHAT is unbound by default so no extra hotkey is occupied");
        assertTrue(keys.contains("event.register(QUICK_CHAT);"),
                "QUICK_CHAT remains optionally bindable in RegisterKeyMappingsEvent");
        assertFalse(keys.contains("event.register(HUD_MOUSE);"),
                "HUD_MOUSE is no longer registered so Left Alt is freed");
        assertFalse(keys.contains("new HudMouseScreen("),
                "AisysKeyBindings must open HudComposeScreen directly without HudMouseScreen");
        assertTrue(keys.contains("minecraft.setScreen(new HudComposeScreen(false))"),
                "QUICK_CHAT opens HudComposeScreen directly if bound");

        String chatAddress = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysChatAddress.java"));
        assertTrue(chatAddress.contains("knownNames()")
                        && chatAddress.contains("shouldOpenQuickChatOnComplete()")
                        && chatAddress.contains("Minecraft.getInstance().setScreen(new HudComposeScreen(false))"),
                "vanilla chat @ codename/real-name completion hands off directly to HudComposeScreen");

        String composeScreen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        int initStart = composeScreen.indexOf("protected void init()");
        int initEnd = composeScreen.indexOf("private void localize(");
        assertTrue(initStart > 0 && initEnd > initStart);
        String initBody = composeScreen.substring(initStart, initEnd);
        assertTrue(initBody.contains("bindEscapeKey(document,"),
                "HudComposeScreen.init() wires DOM Escape handling");
    }

    @Test void quickChatPlacementTargetsBottomLeftNativeMcChatZone() {
        double[] small = HudComposeScreen.quickChatPlacement(640, 360);
        assertEquals(10.0, small[0], 1e-9, "left 640x360");
        assertEquals(294.0, small[1], 1e-9, "width 640x360");
        assertEquals(28.0, small[2], 1e-9, "bottom 640x360");
        assertEquals(8.5, small[3], 1e-9, "font 640x360");

        double[] hd = HudComposeScreen.quickChatPlacement(1280, 720);
        assertEquals(18.0, hd[0], 1e-9, "left 1280x720");
        assertEquals(520.0, hd[1], 1e-9, "width 1280x720");
        assertEquals(40.0, hd[2], 1e-9, "bottom 1280x720");
        assertEquals(9.0, hd[3], 1e-9, "font 1280x720");

        double[] fhd = HudComposeScreen.quickChatPlacement(1920, 1080);
        assertEquals(18.0, fhd[0], 1e-9, "left 1920x1080");
        assertEquals(520.0, fhd[1], 1e-9, "width 1920x1080");
        assertEquals(44.0, fhd[2], 1e-9, "bottom 1920x1080");
        assertEquals(11.0, fhd[3], 1e-9, "font 1920x1080");
    }

    @Test void historyFeedRendersTextReceiptAndCardInDayAndNightAndSnapsToBottom() throws Exception {
        String html = Files.readString(PAGE);
        String inlineCss = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        try {
            for (boolean night : new boolean[]{true, false}) {
                String path = "test/compose-history-" + (night ? "night" : "day") + ".html";
                var document = new com.sighs.apricityui.init.Document(path, false);
                try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                    document.applyViewport(false);
                    com.sighs.apricityui.parser.HTML.putTemple(path, html);
                    var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
                    assertNotNull(parsed);
                    document.documentElement = parsed.documentElement();
                    document.head = parsed.head();
                    document.body = parsed.body();
                    document.body.setInlineStyleProperty("width", "1280px");
                    document.body.setInlineStyleProperty("height", "720px");
                    com.sighs.apricityui.parser.CSS.readCSS(inlineCss, document.CSSCache, "test://compose-history.css",
                            new com.sighs.apricityui.layout.Size(1280, 720));
                    document.rebuildSelectorIndex();
                    AisysPageTheme.apply(document, night);
                    HudComposeScreen.applyThemeStyles(document);

                    var history = document.getElementById(HudComposeScreen.HISTORY_ID);
                    assertNotNull(history);
                    assertEquals("none", history.getInlineStylePropertyValue("display"),
                            "empty #composeHistory stays hidden");

                    List<com.minesystem.chat.TranscriptPlan.Entry> entries = new java.util.ArrayList<>();
                    entries.add(new com.minesystem.chat.TranscriptPlan.Text("user", "Where is the nether portal?"));
                    entries.add(new com.minesystem.chat.TranscriptPlan.Receipt("Checked nearby beacons", "done"));
                    entries.add(new com.minesystem.chat.TranscriptPlan.Card("nether_portal"));
                    entries.add(new com.minesystem.chat.TranscriptPlan.Text("assistant", "[e:happy] Right behind the hill!"));
                    for (int i = 0; i < 12; i++) {
                        entries.add(new com.minesystem.chat.TranscriptPlan.Text(i % 2 == 0 ? "user" : "assistant",
                                "Line " + i + " with enough text to scroll the quick chat history feed."));
                    }

                    var wrap = document.getElementById(HudComposeScreen.WRAP_ID);
                    assertNotNull(wrap);
                    wrap.setInlineStyleProperty("width", "420px");
                    com.minesystem.client.ui.AuiDom.touch(wrap);

                    int inserted = HudComposeScreen.renderHistoryEntries(document, entries, "Aisys", "Steve", night, null);
                    assertEquals(entries.size(), inserted);
                    history.setInlineStyleProperty("display", "flex");
                    history.setInlineStyleProperty("max-height", "120px");
                    com.minesystem.client.ui.AuiDom.touch(history);
                    HudComposeScreen.snapHistoryToBottom(document);

                    assertEquals(entries.size(), history.getChildren().size());
                    var userWho = history.getChildren().get(0).getChildren().get(0);
                    assertEquals(night ? "#9DB8E6" : "#3B6298", userWho.getInlineStylePropertyValue("color"));
                    var aiRow = history.getChildren().get(3);
                    var aiWho = aiRow.getChildren().get(0);
                    assertEquals(night ? "#F2D16B" : "#9A681C", aiWho.getInlineStylePropertyValue("color"));
                    assertEquals("Right behind the hill!",
                            aiRow.getChildren().get(1).getChildren().get(0).getTextContent(),
                            "leading expression tag is stripped from assistant quick chat lines");
                    assertEquals("✦", history.getChildren().get(1).getChildren().get(0).getTextContent());
                    assertEquals("◆", history.getChildren().get(2).getChildren().get(0).getTextContent());
                    assertTrue(history.getScrollTop() > 0.0, "overflowing history snaps to bottom");
                } finally {
                    document.disposeLifecycle();
                }
            }
        } finally {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
        }
    }

    @Test void composeWrapHistoryAndComposerStayAnchoredAtBottomLeftWithoutClippingOrHidingComposer() throws Exception {
        String html = Files.readString(PAGE);
        assertFalse(html.contains("overflow-wrap:"),
                "compose.html must not emit unsupported overflow-wrap CSS diagnostics");
        assertTrue(html.contains("html, body") && !html.substring(html.indexOf("html, body"), html.indexOf(".compose-wrap")).contains("overflow: hidden"),
                "html, body must not clip #composeWrap with overflow: hidden");

        String inlineCss = html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        String refsCss = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/references.css"));
        com.sighs.apricityui.layout.Size.setViewportOverride(1280, 720);
        try {
            String path = "test/compose-geometry-probe.html";
            var document = new com.sighs.apricityui.init.Document(path, false);
            try {
                try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                    document.applyViewport(false);
                    com.sighs.apricityui.parser.HTML.putTemple(path, html);
                    var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
                    assertNotNull(parsed);
                    document.documentElement = parsed.documentElement();
                    document.head = parsed.head();
                    document.body = parsed.body();
                    com.sighs.apricityui.parser.CSS.readCSS(inlineCss, document.CSSCache, "test://inline.css",
                            new com.sighs.apricityui.layout.Size(1280, 720));
                    com.sighs.apricityui.parser.CSS.readCSS(refsCss, document.CSSCache, "test://references.css",
                            new com.sighs.apricityui.layout.Size(1280, 720));
                    document.rebuildSelectorIndex();
                    AisysPageTheme.apply(document, true);
                    HudComposeScreen.applyThemeStyles(document);

                    var wrap = document.getElementById(HudComposeScreen.WRAP_ID);
                    var history = document.getElementById(HudComposeScreen.HISTORY_ID);
                    double[] placed = HudComposeScreen.quickChatPlacement(1280, 720);
                    wrap.setInlineStyleProperty("left", String.format(java.util.Locale.ROOT, "%.1fpx", placed[0]));
                    wrap.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.1fpx", placed[1]));
                    wrap.setInlineStyleProperty("bottom", String.format(java.util.Locale.ROOT, "%.1fpx", placed[2]));
                    wrap.setInlineStyleProperty("font-size", String.format(java.util.Locale.ROOT, "%.1fpx", placed[3]));
                    history.setInlineStyleProperty("max-height", "310px");

                    List<com.minesystem.chat.TranscriptPlan.Entry> entries = new java.util.ArrayList<>();
                    for (int i = 0; i < 6; i++) {
                        entries.add(new com.minesystem.chat.TranscriptPlan.Text("user", "测试消息 " + i));
                        entries.add(new com.minesystem.chat.TranscriptPlan.Text("assistant",
                                "先歇着一下。遮雨棚能挡雨可挡不住刮过来的冷风，腿要是站麻了就挪两步，我可不想到时候扛着一尊石雕去搭焦炉。"));
                    }
                    HudComposeScreen.renderHistoryEntries(document, entries, "露希娅", "fatdog", true, null);
                    history.setInlineStyleProperty("display", "flex");
                }

                // Call snapHistoryToBottom OUTSIDE any outer withContext scope, mirroring HudComposeScreen.init().
                HudComposeScreen.snapHistoryToBottom(document);

                try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                    var wrap = document.getElementById(HudComposeScreen.WRAP_ID);
                    var history = document.getElementById(HudComposeScreen.HISTORY_ID);
                    var composer = document.getElementById("composer");
                    var input = document.getElementById(com.minesystem.client.ui.AisysChatUi.INPUT_ID);
                    var vp = document.getViewport();
                    var htmlBox = document.documentElement.getBoundingClientRect();
                    var docBodyBox = document.body.getBoundingClientRect();
                    var wrapBox = wrap.getBoundingClientRect();
                    var histBox = history.getBoundingClientRect();
                    var cmpBox = composer.getBoundingClientRect();
                    var inBox = input.getBoundingClientRect();
                    var prevRow = history.getChildren().get(history.getChildren().size() - 2);
                    var lastRow = history.getChildren().get(history.getChildren().size() - 1);
                    var prevRowBox = prevRow.getBoundingClientRect();
                    var lastRowBox = lastRow.getBoundingClientRect();
                    var lastBodyBox = lastRow.getChildren().get(1).getBoundingClientRect();
                    var lastTextBox = lastRow.getChildren().get(1).getChildren().get(0).getBoundingClientRect();
                    var fmt = (java.util.function.Function<com.sighs.apricityui.init.Element.DOMRect, String>) r ->
                            String.format(java.util.Locale.ROOT, "[l=%.1f t=%.1f w=%.1f h=%.1f r=%.1f b=%.1f]",
                                    r.left, r.top, r.width, r.height, r.right, r.bottom);

                    double expectedBottom = vp.layoutHeight() - 40.0;
                    assertEquals(1280.0, docBodyBox.width, 1.0, "body width must match viewport");
                    assertEquals(720.0, docBodyBox.height, 1.0, "body height must match viewport");
                    assertTrue(cmpBox.height >= 20.0 && Math.abs(cmpBox.bottom - expectedBottom) <= 2.0,
                            "composer must stay anchored at bottom-left: " + fmt.apply(cmpBox) + " expectedBottom=" + expectedBottom);
                    assertEquals(520.0, cmpBox.width, 1.0, "composer keeps full wrapper width");
                    assertTrue(histBox.height >= 200.0 && histBox.height <= 311.0 && histBox.bottom <= cmpBox.top + 1.0,
                            "history sits cleanly above composer within max-height: hist=" + fmt.apply(histBox) + " cmp=" + fmt.apply(cmpBox));
                    assertTrue(lastRowBox.height >= lastBodyBox.height + 10.0,
                            "multi-line qchat-row must never collapse below its wrapped body: row="
                                    + fmt.apply(lastRowBox) + " body=" + fmt.apply(lastBodyBox));
                    assertTrue(lastRowBox.top >= prevRowBox.bottom - 0.5,
                            "consecutive history rows must not overlap: prev=" + fmt.apply(prevRowBox) + " last=" + fmt.apply(lastRowBox));
                    assertTrue(lastTextBox.width <= histBox.width - 16.0 && lastTextBox.height >= 24.0,
                            "long Chinese history line wraps inside history box: text=" + fmt.apply(lastTextBox) + " hist=" + fmt.apply(histBox));
                    assertTrue(history.scrollHeight > histBox.height && history.getScrollTop() > 0.0,
                            "overflowing multi-line history reports full scrollHeight and snaps to bottom: scrollH="
                                    + history.scrollHeight + " histH=" + histBox.height + " scrollT=" + history.getScrollTop());
                }
            } finally {
                document.disposeLifecycle();
            }
        } finally {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
        }
    }

    @Test void motionPivotConvertsDocumentRectToGuiScale() {
        var rect = new com.sighs.apricityui.init.Element.DOMRect(18.0, 340.0, 520.0, 340.0);
        float[] zoomed = HudComposeScreen.motionPivot(rect, 0.5f, 640, 360);
        assertEquals(139.0f, zoomed[0], 0.01f);
        assertEquals(340.0f, zoomed[1], 0.01f);

        float[] fallback = HudComposeScreen.motionPivot(null, 0.5f, 640, 360);
        assertEquals(320.0f, fallback[0], 0.01f);
        assertEquals(360 * 0.88f, fallback[1], 0.01f);
    }

    @Test void composeAndChatInputsReserveLeftCaretPaddingAndTextCursor() throws Exception {
        String composeHtml = Files.readString(PAGE);
        assertTrue(composeHtml.contains("padding: 2px 2px 2px 3px; cursor: text;"),
                "compose .input reserves 3px left padding for the 0.7px caret overhang and uses text cursor");
        String chatHtml = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/screens/chat.html"));
        assertTrue(chatHtml.contains("padding: 2px 2px 2px 3px;"),
                "chat .input reserves 3px left padding for the 0.7px caret overhang");
    }

    @Test void applyThemeStylesPreservesInputCaretPaddingAndTextCursor() throws Exception {
        String path = "test/compose-input-style.html";
        com.sighs.apricityui.parser.HTML.putTemple(path, Files.readString(PAGE));
        var document = new com.sighs.apricityui.init.Document(path, false);
        try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
            var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            AisysPageTheme.apply(document, true);
            HudComposeScreen.applyThemeStyles(document);
            var input = document.getElementById(com.minesystem.client.ui.AisysChatUi.INPUT_ID);
            assertNotNull(input);
            assertEquals("2px 2px 2px 3px", input.getInlineStylePropertyValue("padding"));
            assertEquals("text", input.getInlineStylePropertyValue("cursor"));
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test void ensureInputFocusRestoresFocusOnlyWhenArmedAndPickerClosed() throws Exception {
        String path = "test/compose-focus.html";
        com.sighs.apricityui.parser.HTML.putTemple(path, Files.readString(PAGE));
        var document = new com.sighs.apricityui.init.Document(path, false);
        try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
            var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
            assertNotNull(parsed);
            document.documentElement = parsed.documentElement();
            document.head = parsed.head();
            document.body = parsed.body();
            document.rebuildSelectorIndex();
            var input = document.getElementById(com.minesystem.client.ui.AisysChatUi.INPUT_ID);
            var search = document.getElementById(ChatReferenceUi.SEARCH);
            assertNotNull(input);
            assertNotNull(search);

            document.clearFocus();
            assertFalse(com.sighs.apricityui.init.Element.isElementFocusing(input));
            assertFalse(HudComposeScreen.ensureInputFocus(document, false, false),
                    "does not steal focus when not armed");
            assertFalse(com.sighs.apricityui.init.Element.isElementFocusing(input));

            search.focus();
            assertFalse(HudComposeScreen.ensureInputFocus(document, true, true),
                    "does not steal focus while reference picker is open");
            assertTrue(com.sighs.apricityui.init.Element.isElementFocusing(search));

            document.clearFocus();
            assertTrue(HudComposeScreen.ensureInputFocus(document, true, false),
                    "restores focus to #input when armed and picker is closed");
            assertTrue(com.sighs.apricityui.init.Element.isElementFocusing(input));
            assertFalse(HudComposeScreen.ensureInputFocus(document, true, false),
                    "no-op when #input is already focused");
        } finally {
            document.disposeLifecycle();
        }
    }

    @Test void markVisibleAsReadClearsActiveBoundStoreUnreadWithoutSettingBeingRead() throws Exception {
        com.minesystem.chat.ChatStore store = com.minesystem.chat.ChatStore.memoryOnly();
        com.minesystem.chat.ChatStore other = com.minesystem.chat.ChatStore.memoryOnly();
        store.add(com.minesystem.llm.LlmClient.assistantMsg("初见第一句"));
        store.add(com.minesystem.llm.LlmClient.assistantMsg("初见第二句"));
        assertEquals(2, store.unreadCount());

        assertFalse(HudComposeScreen.markVisibleAsRead(store, other),
                "stale bound store must not mark a different active conversation read");
        assertEquals(2, store.unreadCount());

        assertTrue(HudComposeScreen.markVisibleAsRead(store, store),
                "viewing quick-chat clears unread messages on the active bound store");
        assertEquals(0, store.unreadCount());
        assertFalse(store.isBeingRead(),
                "quick-chat must keep beingRead=false so HUD live subtitles still render beneath it");
        assertFalse(HudComposeScreen.markVisibleAsRead(store, store),
                "no-op once unread count is already zero");

        String screen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(screen.contains("markVisibleAsRead();"));
        assertFalse(screen.contains(".setBeingRead("));
    }

    @Test void quickChatRendersClickableCardButtonAndResolvesChildClickToCardId(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        com.minesystem.knowledge.CardStore.init(dir.toFile());
        com.minesystem.knowledge.KnowledgeCard card = new com.minesystem.knowledge.KnowledgeCard();
        card.id = "card-qc-1";
        card.title = "安山合金锭与安山机壳";
        com.minesystem.knowledge.CardStore.save(card);

        String html = Files.readString(PAGE);
        String vpath = "test/compose-card-row.html";
        com.sighs.apricityui.parser.HTML.putTemple(vpath, html);
        com.sighs.apricityui.init.Document doc = new com.sighs.apricityui.init.Document(vpath, false);
        try (var ignored = com.sighs.apricityui.init.Document.withContext(doc)) {
            var parsed = com.sighs.apricityui.parser.HTML.create(doc, vpath);
            assertNotNull(parsed);
            doc.documentElement = parsed.documentElement();
            doc.head = parsed.head();
            doc.body = parsed.body();
            int rendered = HudComposeScreen.renderHistoryEntries(doc,
                    List.of(new com.minesystem.chat.TranscriptPlan.Card("card-qc-1")),
                    "观测者", "你", true, null);
            assertEquals(1, rendered);
            var history = doc.getElementById(HudComposeScreen.HISTORY_ID);
            assertNotNull(history);
            var button = history.querySelector("button.qchat-card-row");
            assertNotNull(button, "Quick Chat card row must be a clickable button");
            assertEquals("card-qc-1", button.getAttribute("data-card-id"));
            assertTrue(button.getTextContent().contains("安山合金锭与安山机壳"));
            var inner = button.querySelector(".qchat-meta-text");
            assertNotNull(inner);
            assertEquals("card-qc-1", HudComposeScreen.cardIdFrom(inner),
                    "clicking any child span inside the card row resolves its data-card-id");
        }
    }
}
