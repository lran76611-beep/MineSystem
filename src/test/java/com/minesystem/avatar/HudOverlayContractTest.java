package com.minesystem.avatar;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies the delivered native overlay and its Java-side bindings as one contract. */
class HudOverlayContractTest {
    private static final Path OVERLAY = Path.of(
            "src/main/resources/assets/apricityui/apricity/overlays/avatar.html");

    /** The closing line of a method body at class-member indentation. */
    private static final String METHOD_END = "\n    }\n";

    private static String read(Path path) throws Exception {
        return Files.readString(path, java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void shippedNativeDomContainsSubtitleAndPinnedChatTargets() throws Exception {
        String html = read(OVERLAY);
        var ids = Pattern.compile("\\bid=\"([^\"]+)\"").matcher(html);
        java.util.Set<String> found = new java.util.HashSet<>();
        while (ids.find()) found.add(ids.group(1));
        assertTrue(found.containsAll(java.util.Set.of("hud", "bubble", "portrait", "hudSubtitle",
                "hudSubtitleWave", "hudSubtitleSpeech", "hudSubtitleName", "hudSubtitleCount", "hudSubtitleText",
                "hudSubtitleTool", "hudSubtitleToolTag", "hudSubtitleToolText",
                "hudPin", "pinHead", "pinClock", "pinDot", "pinIsland", "pinIslandWave", "pinIslandText", "pinBody",
                "pinTask", "pinMessages", "pinWorking", "pinWorkingTag", "pinWorkingText", "pinHome",
                "pinTaskHeading", "pinTaskCount", "pinTaskTitle", "pinTaskBar", "pinTaskBarFill",
                "pinTaskSteps", "pinTaskMore", "pinTaskStatus", "pinTaskEmpty", "hudChip", "hudChipText",
                "pinTaskRail", "pinTaskEmptyHint")));
        // The phone has no player buttons and the subtitle no controls (docs/DESIGN_HUD_PHONE.html).
        for (String gone : new String[]{"pinCtlPause", "pinCtlNext", "pinCtlOpen", "pinFold", "pinFlash", "pinPortrait",
                "pinName", "pinHint", "pinControls", "hudSubtitleControls", "hudSubtitleHint", "hudSubtitleProg"})
            assertFalse(found.contains(gone), gone + " is retired");
        int bars = html.split("class=\"sub-bar\"", -1).length - 1;
        int islandBars = html.split("class=\"ph-ibar\"", -1).length - 1;
        assertEquals(HudAvatar.SUBTITLE_BARS, bars, "one bar per waveform level");
        assertEquals(HudAvatar.ISLAND_BARS, islandBars);
        for (int i = 0; i < HudAvatar.TASK_ROWS; i++)
            for (String part : new String[]{"ptRow", "ptV", "ptTx", "ptC", "ptMeta", "ptField", "ptNeed", "ptMini", "ptMiniFill"})
                assertTrue(found.contains(part + i), "fixed step row part " + part + i);
        for (HudMouseTargets.Control control : HudMouseTargets.CONTROLS)
            assertTrue(found.contains(control.id()), "every hit-tested control exists: " + control.id());
        assertFalse(found.contains("hudSubtitleKeys") || found.contains("pinFooter"),
                "the per-action key legends were replaced by a single pin hint");
        assertTrue(html.contains("pointer-events: none"), "native overlay must not steal game focus");
        assertTrue(html.contains("background: transparent"), "native overlay must leave the world visible");
        assertFalse(html.substring(html.indexOf(".hud-pin-list"), html.indexOf("}", html.indexOf(".hud-pin-list")))
                .contains("overflow"), "the log never scrolls: the overlay has no stencil to clip it");
        assertTrue(html.contains("content=\"mode=gui,zoom=1,min-zoom=0.25,max-zoom=4,user-scalable=false\""),
                "the overlay accepts adaptive local-scale zoom (including 4K at GUI scale 1) and ignores Ctrl+wheel");
        assertTrue(html.contains("html { font-size: 9px; }"), "the reference rem maps to the pages' 9px");
        assertTrue(html.contains("font-family: \"Microsoft YaHei\", \"Microsoft YaHei UI\", \"Noto Sans SC\", sans-serif;"),
                "subtitle and phone use the installed YaHei chain");
        assertFalse(html.contains(":empty"), "an :empty rule is evaluated once here and hid the task card for good");
        assertTrue(html.contains(".hud-pin-task {"), "selected-task projection has a dedicated readable region");
        assertTrue(html.contains("white-space: pre-wrap;"), "projection step rows retain their line breaks");
        assertTrue(html.contains("overflow-wrap: anywhere;"), "long task labels remain inside the transparent HUD panel");
        int subtitleStart = html.indexOf("<div class=\"subtitle\" id=\"hudSubtitle\">");
        int subtitleEnd = html.indexOf("\n", subtitleStart);
        String subtitleLine = html.substring(subtitleStart, subtitleEnd);
        assertTrue(subtitleLine.contains("id=\"hudSubtitleHandle\"></div></div>"),
                "the whole pre-wrap subtitle sits on one line, so no whitespace text node renders as a blank line");
        assertFalse(html.contains("pointer-events: auto"), "the overlay never takes pointer events; Java hit-tests");
        assertTrue(html.contains("<div class=\"nb-stage\" id=\"nbStage\""),
                "the native AUI overlay embeds the static Notice Beam stage pool");
        assertFalse(html.contains("<script id=\"aui-notice-beam\">"),
                "the native AUI overlay must not embed the old Rhino Notice Beam script");
        assertFalse(html.toLowerCase(java.util.Locale.ROOT).contains("<iframe"),
                "the native AUI overlay must not add a web-overlay dependency");
    }

    @Test
    void legacyDefaultsAndNewHudControlsStayBoundToMinecraftMappings() throws Exception {
        String config = read(Path.of("src/main/java/com/minesystem/config/AisysConfig.java"));
        String keys = read(Path.of("src/main/java/com/minesystem/client/AisysKeyBindings.java"));
        String hud = read(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(config.contains(".define(\"mode\", \"subtitle\")"), "the Opus subtitle HUD is the default");
        assertTrue(config.contains(".defineInRange(\"presentation_revision\", 0, 0, Integer.MAX_VALUE)"));
        assertEquals(2, HudSettings.PRESENTATION_REVISION);
        assertTrue(config.contains(".define(\"enabled\", true)"), "the HUD is on by default");
        assertTrue(hud.contains("if (revision < 2) AisysConfig.HUD_ENABLED.set(true);"),
                "files written with the old HUD-off default are switched on once");
        assertTrue(hud.contains("if (current.isManuallyRendered() != covered) current.setManuallyRendered(covered);"),
                "a covered overlay leaves AUI's cursor and input passes");
        assertTrue(hud.contains("if (revision < 1) AisysConfig.HUD_MODE.set(\"subtitle\")")
                        && hud.contains("AisysConfig.HUD_PRESENTATION_REVISION.set(HudSettings.PRESENTATION_REVISION)"),
                "files written with the old bubble default move to subtitle once; a later choice is kept");
        assertTrue(hud.contains("!subtitleMode() && (phase != Phase.IDLE"), "subtitle mode has no corner portrait");
        assertTrue(hud.contains("sentenceTimeline.presentedAll(activeTimelineReplyId)")
                        && hud.contains("if (latest != null && latest != readBaseline) store.markReplyRead(latest);"),
                "a subtitle reply played to the end is acknowledged by identity, never by watermark");
        assertTrue(hud.contains("if (subtitleMissed || store == null) return;"),
                "lines that came due behind a page do not count as read");
        assertTrue(hud.contains("double width = logTextWidth(pinWidth, label, font);"),
                "log rows are measured against the phone's saved or automatic width");
        assertTrue(hud.contains("HudLayout.automaticPinWidth(vw)"));
        assertTrue(config.contains(".defineInRange(\"subtitle_speed\", 8, 4, 16)"));
        assertTrue(config.contains(".define(\"pin_side\", \"right\")"));
        assertEquals("bubble", HudSettings.mode(null));
        assertEquals("bubble", HudSettings.mode("unknown"));
        assertEquals(4, HudSettings.subtitleSpeed(Integer.MIN_VALUE));
        assertEquals(16, HudSettings.subtitleSpeed(Integer.MAX_VALUE));
        assertEquals("right", HudSettings.pinSide("unknown"));

        assertTrue(keys.contains("HUD_PIN = hudKey(\"key.minesystem.hud_pin\", GLFW.GLFW_KEY_P)"));
        assertTrue(keys.contains("QUICK_CHAT = unbound(\"key.minesystem.quick_chat\")"));
        assertTrue(keys.contains("HUD_MOUSE = unbound(\"key.minesystem.hud_mouse\")"));
        assertTrue(keys.contains("event.register(QUICK_CHAT);"));
        assertFalse(keys.contains("event.register(HUD_MOUSE);"), "Left Alt hold is retired and must not be registered");
        for (String removed : new String[]{"HUD_NEXT", "HUD_PAUSE", "HUD_OPEN_CHAT", "HUD_SCROLL_UP", "HUD_SCROLL_DOWN"})
            assertFalse(keys.contains(removed), removed + " was retired");
        assertTrue(keys.contains("hudActions.togglePin()"));
        assertTrue(keys.contains("new HudComposeScreen(false)"), "optional Quick Chat key still opens HudComposeScreen directly");
        assertFalse(keys.contains("new HudMouseScreen("), "HudMouseScreen is retired and never opened");
        String chatAddress = read(Path.of("src/main/java/com/minesystem/client/AisysChatAddress.java"));
        assertTrue(chatAddress.contains("knownNames()")
                        && chatAddress.contains("shouldOpenQuickChatOnComplete()")
                        && chatAddress.contains("new HudComposeScreen(false)"),
                "vanilla chat @ codename/real-name completion opens Quick Chat without occupying a default key");
        for (String lang : new String[]{"zh_cn", "en_us"}) {
            String json = read(Path.of("src/main/resources/assets/minesystem/lang/" + lang + ".json"));
            assertTrue(json.contains("\"key.minesystem.quick_chat\""));
            assertTrue(json.contains("\"minesystem.hud.hint.pin\"") && json.contains("\"minesystem.hud.hint.unpin\""));
            assertFalse(json.contains("hud_next") || json.contains("hud_scroll_up") || json.contains("minesystem.hud.keys."),
                    lang + " drops the removed key labels");
        }

        String composeScreen = read(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(composeScreen.contains("public boolean isPauseScreen() {\n        return false;"),
                "Quick Chat never pauses the game");
        assertTrue(composeScreen.contains("hud.handleQuickChatClick()")
                        && composeScreen.contains("hud.closeQuickChatNotices()")
                        && composeScreen.contains("hud.openCardTarget(hudAction)"),
                "Quick Chat wires corner notice dock & compact popup interactions");
        assertTrue(hud.contains("private boolean phonePickable() {\n        return false;\n    }"),
                "3-column Alt Command Deck pickup is retired");
        assertTrue(hud.contains("com.minesystem.client.ui.AisysPageScale.apply(current, window.getGuiScale(),"),
                "the overlay follows the pages' adaptive physical scale");
        assertTrue(hud.contains("inline(subtitle, \"bottom\", subtitleBottom(current) + \"px\")"),
                "the subtitle clears the vanilla HUD at every GUI scale");
        assertTrue(hud.contains("inline(subtitle, \"display\", \"flex\");")
                        && hud.contains("SubtitleState raw = subtitleState(!said.isEmpty(), phase == Phase.WORKING, covered, layoutEditing);")
                        && hud.contains("SubtitleState state = holdSubtitleState(raw, shownSubtitleState,"),
                "speech/tool priority is preserved and short-gap smoothing is wired into the displayed strip");
        assertFalse(hud.contains("(pinned && (line == null || !line.alert()))"));
        assertTrue(hud.contains("if (!pinShown() && !minecraftScreenOpen()) {"),
                "the status chip stands in only without the pinned window, which has its own working line");
        assertTrue(hud.contains("inline(chip, \"left\", px(center - width / 2.0));")
                        && hud.contains("inline(chip, \"transform\", \"none\");"),
                "the chip is centered from its measured width, not a stale percentage transform");
        assertTrue(hud.contains("inline(words, \"width\", px(lines.width()));"),
                "the line box is sized from the whole sentence, so the centred line does not slide as it types");
        assertTrue(read(OVERLAY).contains("white-space: pre;"), "the subtitle's lines are broken by the mod, never by AUI");
        assertTrue(hud.contains("subtitleWave.kick(codePoint, revealed)") && hud.contains("subtitleWave.rest()"),
                "the waveform moves with each revealed character and goes flat when the line is out");
        assertTrue(hud.contains("renderPinWorking();") && hud.contains("followPinBottom();"),
                "the phone shows a live tool line"); 
        assertTrue(hud.contains("minecraftScreenOpen()"), "subtitles stay out of open screens");
    }

    @Test
    void pinProjectionAndReplyCallbacksUseRealBoundedAndCurrentState() throws Exception {
        String hud = read(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        String voice = read(Path.of("src/main/java/com/minesystem/voice/VoiceController.java"));
        String speech = read(Path.of("src/main/java/com/minesystem/voice/ReplySpeech.java"));
        String composeScreen = read(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(composeScreen.contains("TranscriptPlan.of(") && hud.contains("inline(list, \"display\", \"none\");"),
                "conversation history lives in Quick Chat while #pinMessages stays hidden in the corner HUD");
        assertTrue(hud.contains("minesystem.hud.noTrackedTask"),
                "without an authoritative tracked-task identity the panel stays honest");
        assertTrue(hud.contains("owner.taskRevision()"), "task projection uses a constant-time invalidation stamp");
        assertTrue(hud.contains("revision == pinnedTaskRevision"), "unchanged task state skips projection rescans");
        String onMessage = hud.substring(hud.indexOf("private void onMessage("),
                hud.indexOf("private void updateMicIndicator(", hud.indexOf("private void onMessage(")));
        String tick = hud.substring(hud.indexOf("public void tick()"),
                hud.indexOf("static String thinkingPrefix(", hud.indexOf("public void tick()")));
        assertFalse(onMessage.contains("renderPinnedTask()"),
                "chat history changes cannot invalidate or fabricate the independent task projection");
        assertTrue(tick.contains("renderPinnedMessages();") && tick.contains("renderPinnedTask();"),
                "messages and authoritative task projection refresh independently on the client tick");
        assertTrue(hud.contains("TaskHudProjection.fromGoalSet(") && hud.contains("owner.isServerSettled(selected)"),
                "the HUD projects only its selection and gates settlement on server evidence");
        assertTrue(hud.contains("static final long PIN_FOLLOW_MS = 400L"));
        assertTrue(hud.contains("static void followPinBottom(Element list, boolean pinned, long followUntil, long now)"),
                "following is bounded and tests exercise the same post-layout production hook");
        assertTrue(hud.contains("double target = Math.max(0.0, list.scrollHeight);")
                        && hud.contains("list.setScrollTop(target);"),
                "the post-layout follow moves to the actual bottom rather than an old animated target");
        assertTrue(hud.contains("if (Math.abs(list.getScrollTop() - target) < 0.5) return;"),
                "an already-bottomed list is not written again every tick");
        assertTrue(hud.contains("pinLogOffset = stepLogOffset(pinLogOffset, direction"),
                "the wheel steps the log back through older lines instead of scrolling it");
        assertTrue(hud.contains("static long cancelPinFollow(long followUntil)"));
        String tickBody = hud.substring(hud.indexOf("renderPinWorking();\n            pinScrollUntil"));
        assertTrue(tickBody.indexOf("holdPinFollowWhileCovered(pinScrollUntil, minecraftScreenOpen(), now)")
                        < tickBody.indexOf("followPinBottom();"),
                "a follow window started while a screen covers the HUD is held until the overlay lays out again");
        assertFalse(hud.contains("list.scrollTo(list.getScrollLeft(), Math.max(0.0, list.scrollHeight));"),
                "new rows are not scrolled against stale pre-layout geometry");
        String overlay = read(OVERLAY);
        assertTrue(overlay.contains("align-items: center; box-sizing: border-box; height: 2.4rem;"),
                "the status bar is one fixed-height row");
        assertTrue(hud.contains("now > followUntil"), "manual scrolling is no longer overridden after the follow window");
        assertTrue(voice.contains("AisysMod.getChatStore() == replyStore"));
        assertTrue(hud.contains("fullText.startsWith(streamed)"),
                "matching terminal text appends only the missing suffix");
        assertTrue(hud.contains("replaceTimelineWithAuthoritativeText(replyId, ttsDriven, fullText)"),
                "a cleaned terminal reply replaces mismatched interim streamed text");
        assertTrue(voice.contains("AisysMod.getHudAvatar() == replyHud"));
        assertTrue(voice.contains("replySpeech.cancelReplies()"));
        assertTrue(voice.contains("onReplySpeechSentenceEnd(replyId, text)"));
        assertTrue(voice.contains("@Override public void onSentence(String text)"));
        assertTrue(voice.contains("replyHud.onReplySpeechSentence(replyId, text)"));
        assertTrue(voice.contains("replyHud.onReplySpeechSentenceEnd(replyId, text)"));
        assertTrue(hud.contains("generation != storeGeneration"), "queued callbacks are invalidated on rebind/teardown");
        assertTrue(hud.contains("replyId <= staleTimelineReplyThrough"), "stale reply ids cannot reclaim the timeline");
        assertTrue(hud.contains("replyId != activeTimelineReplyId || !replyContextActive()"),
                "late voice callbacks cannot paint a replaced reply");
        int speechStart = hud.indexOf("public void onReplySpeechSentence(");
        int speechEnd = hud.indexOf("public void onReplySpeechSentenceEnd(", speechStart);
        assertFalse(hud.substring(speechStart, speechEnd).contains("endedTimelineReplyId"),
                "voice can start before the model-terminal task is painted");
        int replacement = hud.indexOf("private void replaceTimelineWithAuthoritativeText");
        int append = hud.indexOf("appendReplyText(fullText)", replacement);
        assertTrue(hud.substring(replacement, append).contains("lastAppliedTimelineId = Long.MIN_VALUE"),
                "authoritative terminal replacement invalidates same-index DOM text");
        assertTrue(hud.contains("if (!replyContextActive()) return;"), "alerts are ignored outside the active world");
        assertTrue(hud.contains("if (hold && !replyContextActive()) return;"), "stale holds cannot cross a world switch");
        assertTrue(hud.contains("sentenceTimeline.tick(now, subtitleSpeed(), 1600L);\n            syncSpeechHold();"),
                "automatic alert expiry must release the actual voice hold");
        assertTrue(speech.indexOf("player.awaitEnd(CLIP_TIMEOUT_MS)")
                < speech.indexOf("job.owner.listener.onSentenceEnd(job.text.stripLeading())"),
                "subtitle completion must follow the real playback-end wait");
        assertTrue(voice.contains("playback.awaitEnd(Math.max(1L, Math.min(10L,"),
                "playback completion waits in bounded slices so conversion formats are polled promptly");
        assertTrue(voice.contains("while (playback.isPlaying())"),
                "converted playback without a STOP latch must still wait for the actual clip to stop");
    }

    @Test
    void mouseControlsHaveDistinctCommittedNativeBoxes() throws Exception {
        var assets = Path.of("src/main/resources/assets/apricityui/apricity");
        String html = read(OVERLAY);
        String css = read(assets.resolve("aisys/tokens.css"))
                + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
        com.sighs.apricityui.init.Element.register(com.sighs.apricityui.element.Svg.TAG_NAME,
                (document, tag) -> new com.sighs.apricityui.element.Svg(document));
        for (int width : new int[]{360, 640, 1280}) {
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.setProperty("aui.test.viewport.width", Integer.toString(width));
            System.setProperty("aui.test.viewport.height", "720");
            String path = "test/hud-mouse-" + width + ".html";
            com.sighs.apricityui.parser.HTML.putTemple(path, html);
            var document = new com.sighs.apricityui.init.Document(path, false);
            try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
                document.applyViewport(false);
                var parsed = com.sighs.apricityui.parser.HTML.create(document, path);
                assertNotNull(parsed);
                document.documentElement = parsed.documentElement();
                document.head = parsed.head();
                document.body = parsed.body();
                document.body.setInlineStyleProperty("width", width + "px");
                document.body.setInlineStyleProperty("height", "720px");
                com.sighs.apricityui.parser.CSS.readCSS(css, document.CSSCache,
                        "test://hud.css", new com.sighs.apricityui.layout.Size(width, 720));
                document.rebuildSelectorIndex();
                document.documentElement.invalidateStyle();
                document.body.invalidateStyle();
                var subtitle = com.minesystem.client.ui.AuiDom.byId(document, "hudSubtitle");
                subtitle.setInlineStyleProperty("display", "flex");
                com.minesystem.client.ui.AuiDom.setText(
                        com.minesystem.client.ui.AuiDom.byId(document, "hudSubtitleText"), "A synthetic reply.");
                var pin = com.minesystem.client.ui.AuiDom.byId(document, "hudPin");
                pin.setInlineStyleProperty("display", "flex");
                pin.setInlineStyleProperty("right", "12px");
                pin.setInlineStyleProperty("bottom", "12px");
                pin.setInlineStyleProperty("width", "216px");
                com.minesystem.client.ui.AuiDom.setText(
                        com.minesystem.client.ui.AuiDom.byId(document, "pinIslandText"), "Companion");
                com.minesystem.client.ui.AuiDom.touch(document.body);
                document.flushPendingStyleUpdates();
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);
                for (boolean inPin : new boolean[]{false, true}) {
                    var parent = (inPin ? pin : subtitle).getBoundingClientRect();
                    assertTrue(parent.left >= -.01 && parent.top >= -.01
                            && parent.left + parent.width <= width + .01 && parent.top + parent.height <= 720.01,
                            "the actual HUD panel stays in the viewport at " + width);
                    double previousRight = Double.NEGATIVE_INFINITY;
                    for (HudMouseTargets.Control control : HudMouseTargets.CONTROLS) {
                        if (control.inPin() != inPin) continue;
                        var box = com.minesystem.client.ui.AuiDom.byId(document, control.id()).getBoundingClientRect();
                        assertTrue(box.width >= 16 && box.height >= 16, control.id() + " has a real control box at " + width);
                        assertTrue(box.left >= previousRight - .01, control.id() + " does not overlap another control");
                        assertTrue(box.left >= parent.left - .01 && box.left + box.width <= parent.left + parent.width + .01
                                && box.top >= parent.top - .01 && box.top + box.height <= parent.top + parent.height + .01,
                                control.id() + " stays inside its visible panel at " + width);
                        assertTrue(HudMouseTargets.contains(box.left, box.top, box.width, box.height,
                                box.left + box.width / 2, box.top + box.height / 2));
                        previousRight = box.left + box.width;
                    }
                }
            } finally {
                document.disposeLifecycle();
                com.sighs.apricityui.layout.Size.clearViewportOverride();
                System.clearProperty("aui.test.viewport.width");
                System.clearProperty("aui.test.viewport.height");
            }
        }
    }

    @Test
    void alertBorderUsesTheActualNativeBoxParser() throws Exception {
        var document = new com.sighs.apricityui.init.Document("test://hud-border", false);
        var subtitle = new com.sighs.apricityui.init.Element(document, "div");
        document.documentElement = new com.sighs.apricityui.element.Html(document);
        document.body = new com.sighs.apricityui.element.Body(document);
        document.documentElement.appendChild(document.body);
        document.body.appendChild(subtitle);
        try (var context = com.sighs.apricityui.init.Document.withContext(document)) {
            for (boolean alert : new boolean[]{false, true, false}) {
                subtitle.setInlineStyleProperty("border-left", HudSettings.subtitleBorder(alert));
                com.minesystem.client.ui.AuiDom.touch(subtitle);
                document.flushPendingStyleUpdates();
                document.commitRenderState();
                com.minesystem.client.ui.AuiDom.commitLayout(document);
                assertEquals(alert ? 0xFFE05B63 : 0xFFE3C77A,
                        com.sighs.apricityui.layout.Box.of(subtitle).getBorderLeftSide().color().getValue());
            }
        } finally { document.disposeLifecycle(); }
        String hud = read(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(hud.contains("inline(words, \"color\", alert ? \"rgba(255, 178, 186, 0.98)\" : \"rgba(255, 255, 255, 0.97)\");"),
                "an alert line is told apart by its colour on the strip");
        assertFalse(hud.contains("\"border-left-color\""));
    }

    @Test
    void inGameLayoutEditingIsWiredEndToEnd() throws Exception {
        String html = read(OVERLAY);
        String hud = read(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        String screen = read(Path.of("src/main/java/com/minesystem/client/HudLayoutScreen.java"));
        String config = read(Path.of("src/main/java/com/minesystem/config/AisysConfig.java"));
        String settings = read(Path.of("src/main/java/com/minesystem/client/AisysSettingsScreen.java"));
        for (String id : new String[]{"hudSubtitleHandle", "hudPinHandle", "hudChipHandle", "hudEditBar",
                "hudEditDone", "hudEditCancel", "hudEditReset"})
            assertTrue(html.contains("id=\"" + id + "\""), id);
        assertTrue(html.contains("width: min(66vw, 80em); font-size: 9px;"),
                "the subtitle scales as a whole from its own font-size");
        assertTrue(config.contains(".define(\"layout\", \"\")"), "an empty layout is the automatic one");
        assertTrue(hud.contains("HudLayoutState.parse(text)") && hud.contains("layoutDraft.serialize()"));
        assertTrue(hud.contains("&& !(screen instanceof com.minesystem.client.HudLayoutScreen)"),
                "the editing screen does not hide the HUD it edits");
        assertTrue(hud.contains("inline(pin, \"display\", phoneVisible(pinShown(), layoutEditing, pinChatFolded()) ? \"flex\" : \"none\")"));
        assertTrue(hud.contains("boolean peek = shouldPeekPin(pinned, composePageOpen(), composerEnabled());"),
                "typing on the compose page shows the conversation so far without pinning it");
        assertTrue(screen.contains("public boolean isPauseScreen() {\n        return false;"));
        assertTrue(screen.contains("hud.endLayoutEdit(save)") && screen.contains("hud.endLayoutEdit(false)"),
                "every exit leaves editing; only Done saves");
        assertTrue(settings.contains("new HudLayoutScreen(true)"), "the Interface tab opens the editor");
        assertTrue(screen.contains("AisysSettingsScreen.openOnInterface()"), "Done returns to the Interface tab");
    }

    @Test
    void closingTheRadialMenuReleasesThePhoneHeightTakenWhileItWasCovered() throws Exception {
        // User report 2026-11-14: after the K wheel the right-hand phone stayed taller. The hold only grows, and
        // a height read while a page covered the overlay carried that page's root font size.
        assertTrue(HudAvatar.pinHoldMayGrow(false, false, true));
        assertFalse(HudAvatar.pinHoldMayGrow(true, false, true), "no height is learned behind a covering page");
        // 0.15.154: nor while the message page is open over it or the phone is lifted / carries the slot.
        assertFalse(HudAvatar.pinHoldMayGrow(false, true, true), "no height is learned under the message page");
        assertFalse(HudAvatar.pinHoldMayGrow(false, false, false), "no height is learned while lifted");
        assertTrue(HudAvatar.releasesPinHoldOnReturn(true, false), "closing the page drops the held height");
        assertFalse(HudAvatar.releasesPinHoldOnReturn(false, false));
        assertFalse(HudAvatar.releasesPinHoldOnReturn(true, true));
        assertFalse(HudAvatar.releasesPinHoldOnReturn(false, true));
        // 0.15.154 field report: a hold learned from a one-tick layout (329 -> 842 with four rows) stayed.
        assertArrayEquals(new double[]{0, 329}, HudAvatar.pinHoldStep(0, 329, 0), "first sight is only a candidate");
        assertArrayEquals(new double[]{329, 0}, HudAvatar.pinHoldStep(0, 329, 329), "a second sight is learned");
        assertArrayEquals(new double[]{329, 842}, HudAvatar.pinHoldStep(329, 842, 0), "a spike waits for a second tick");
        assertArrayEquals(new double[]{329, 0}, HudAvatar.pinHoldStep(842, 329, 0), "a hold far above the content lets go");
        assertArrayEquals(new double[]{343, 0}, HudAvatar.pinHoldStep(343, 329, 0), "a small drop stays held");
        assertArrayEquals(new double[]{343, 0}, HudAvatar.pinHoldStep(343, Double.NaN, 0));

        String hud = read(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        String hold = hud.substring(hud.indexOf("private void holdPinHeight(Document current)"));
        hold = hold.substring(0, hold.indexOf(METHOD_END));
        String guard = "pinHoldMayGrow(minecraftScreenOpen(), composePageOpen(), pick == Pick.REST && !pickupSlotShown)";
        assertTrue(hold.indexOf(guard) >= 0 && hold.indexOf(guard) < hold.indexOf("getBoundingClientRect()"),
                "the covered / composing / lifted guard runs before any measurement");
        String land = hud.substring(hud.indexOf("private void landPickup(Document current, long now)"));
        land = land.substring(0, land.indexOf(METHOD_END));
        assertTrue(land.contains("releasePinHold(current);"), "landing drops the held height");
        String tick = hud.substring(hud.indexOf("releasesPinHoldOnReturn(screenWasOpen, screenOpen)"));
        tick = tick.substring(0, tick.indexOf("screenWasOpen = screenOpen;"));
        assertTrue(tick.contains("releasePinHold(document);"),
                "the held height is released on the tick the page closes");
        String release = hud.substring(hud.indexOf("private void releasePinHold(Document current)"));
        release = release.substring(0, release.indexOf(METHOD_END));
        assertTrue(release.contains("pinHeldHeight = 0;") && release.contains("pinHeldWidth = -1;")
                && release.contains("inline(pin, \"min-height\", \"0px\")"),
                "the inline min-height is cleared and the next pass re-baselines instead of measuring stale layout");
    }
}
