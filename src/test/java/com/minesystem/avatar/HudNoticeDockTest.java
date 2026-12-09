package com.minesystem.avatar;

import com.minesystem.knowledge.CardStore;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
/** The notice dock's timing, queueing, placement and page contract (docs/DESIGN_HUD_NOTICE_DOCK.html). */
class HudNoticeDockTest {
    private static final Path OVERLAY = Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html");

    @Test void theToastOpensHoldsThenShrinksIntoTheDock() {
        var start = HudNoticeDock.pose(0, true, 40, 30);
        assertEquals(0, start.opacity(), 1e-9);
        assertEquals(HudNoticeDock.RISE_PX, start.dy(), 1e-9, "above the dock it rises into place");
        assertEquals(0.15, start.scaleX(), 1e-9, "and opens out sideways");
        assertTrue(HudNoticeDock.pose(0, false, 40, 30).dy() < 0, "below the dock it drops into place");
        var held = HudNoticeDock.pose(HudNoticeDock.IN_MS + 1000, true, 40, 30);
        assertEquals(1, held.opacity(), 1e-9);
        assertFalse(held.landed());
        long end = HudNoticeDock.IN_MS + HudNoticeDock.HOLD_MS + HudNoticeDock.OUT_MS;
        var leaving = HudNoticeDock.pose(end - 20, true, 40, 30);
        assertTrue(leaving.landed() && !leaving.done());
        assertTrue(leaving.dx() > 30 && leaving.scaleX() < 0.3, "it flies towards the dock and shrinks");
        assertTrue(HudNoticeDock.pose(end, true, 40, 30).done());
        assertFalse(HudNoticeDock.pose(end, HudNoticeDock.WARN_HOLD_MS, true, 40, 30).done(),
                "a reward problem stays up longer");
    }

    @Test void noticesQueueOneAtATimeAndMergeWhenMany() {
        ArrayDeque<String> waiting = new ArrayDeque<>();
        HudNoticeDock.applyCard(waiting, new CardStore.Change("a", CardStore.ReadState.NEW));
        HudNoticeDock.applyCard(waiting, new CardStore.Change("a", CardStore.ReadState.UPDATED));
        assertEquals(List.of("c:a"), List.copyOf(waiting), "a card waits once");
        HudNoticeDock.applyCard(waiting, new CardStore.Change("a", CardStore.ReadState.READ));
        assertTrue(waiting.isEmpty(), "a card read meanwhile is not announced");

        waiting.add("n:1");
        assertEquals(List.of("n:1"), HudNoticeDock.nextJob(waiting).keys());
        for (String key : List.of("n:2", "c:b", "n:3")) waiting.add(key);
        assertEquals(List.of("n:2", "c:b", "n:3"), HudNoticeDock.nextJob(waiting).keys(),
                "more than two waiting play as one notice");
        assertNull(HudNoticeDock.nextJob(waiting));
    }

    @Test void aCountStepsUpWhenItsNoticeLands() {
        assertEquals(1, HudNoticeDock.count(3, 2, false));
        assertEquals(3, HudNoticeDock.count(3, 2, true));
        assertEquals(0, HudNoticeDock.count(1, 2, false));
    }

    @Test void theToastAndListOpenTowardsTheMiddleOfTheScreen() {
        assertEquals(-1, HudNoticeDock.alignFor(100, 1000));
        assertEquals(1, HudNoticeDock.alignFor(900, 1000));
        assertEquals(0, HudNoticeDock.alignFor(500, 1000));

        var topLeft = HudNoticeDock.anchored(new HudLayoutState.Anchor(0.05, 0.95, 1.0), 60, 18, 1000, 600);
        assertTrue(topLeft.openBelow(), "a dock in the top half opens downwards");
        assertEquals(-1, topLeft.align());
        assertTrue(topLeft.left() >= HudNoticeDock.EDGE_PX && topLeft.top() >= HudNoticeDock.EDGE_PX, "kept on screen");
        var bottomRight = HudNoticeDock.anchored(new HudLayoutState.Anchor(0.95, 0.05, 1.5), 60, 18, 1000, 600);
        assertFalse(bottomRight.openBelow());
        assertEquals(1, bottomRight.align());
        assertEquals(HudNoticeDock.FONT_PX * 1.5, bottomRight.font(), 1e-9, "the player's scale sizes it");

        double width = 200;
        double left = HudNoticeDock.popupLeft(bottomRight, width, 1000);
        assertEquals(bottomRight.left() + bottomRight.width() - width, left, 1e-9, "right-aligned to the dock");
        var middle = new HudNoticeDock.Placement(490, 10, 20, 18, true, 0, 9);
        assertEquals(400, HudNoticeDock.popupLeft(middle, 200, 1000), 1e-9, "centred under a centred dock");
        var edge = new HudNoticeDock.Placement(0, 10, 20, 18, true, 0, 9);
        assertEquals(HudNoticeDock.EDGE_PX, HudNoticeDock.popupLeft(edge, 200, 1000), 1e-9, "never off screen");
    }

    @Test void theOverlayCarriesTheDockListAndToastHiddenUntilJavaShowsThem() throws Exception {
        String html = Files.readString(OVERLAY);
        for (String id : List.of(HudNoticeDock.DOCK_ID, HudNoticeDock.HANDLE_ID, HudNoticeDock.LABEL_ID,
                HudNoticeDock.POINTS_ID, HudNoticeDock.POINTS_DOT_ID, HudNoticeDock.POINTS_LABEL_ID, HudNoticeDock.POINTS_NUM_ID,
                HudNoticeDock.LIST_ID, HudNoticeDock.LIST_TITLE_ID, HudNoticeDock.ROWS_ID, HudNoticeDock.MORE_ID,
                HudNoticeDock.CLEAR_ID, HudNoticeDock.TOAST_ID, HudNoticeDock.TOAST_MARK_ID, HudNoticeDock.TOAST_KIND_ID,
                HudNoticeDock.TOAST_QUEUE_ID, HudNoticeDock.TOAST_ICON_ID, HudNoticeDock.TOAST_TITLE_ID,
                HudNoticeDock.TOAST_SUB_ID, HudNoticeDock.TOAST_REWARDS_ID, "noticeTabAll"))
            assertTrue(html.contains("id=\"" + id + "\""), id);
        for (HudNoticeDock.Kind kind : HudNoticeDock.Kind.values()) {
            assertTrue(html.contains("id=\"" + kind.countId() + "\""), kind.name());
            assertTrue(html.contains("id=\"" + kind.numberId() + "\""), kind.name());
        }
        for (HudNoticeDock.Kind kind : List.of(HudNoticeDock.Kind.CARD, HudNoticeDock.Kind.QUEST, HudNoticeDock.Kind.GOAL))
            assertTrue(html.contains("id=\"" + kind.tabId() + "\""), kind.name());
        assertTrue(html.contains(".notice-dock, .notice-list, .notice-toast {") && html.contains("position: fixed; display: none;"));
        assertFalse(html.contains("cardTray") || html.contains("cardToast"), "the card-only tray is gone");
        assertFalse(html.contains(".notice-dock.show") || html.contains(".notice-toast.play"),
                "no state classes: a class change is not recomputed");
    }

    @Test void theHudWiresTheDockIntoTheHoldAndTheLayoutEditor() throws Exception {
        String avatar = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(avatar.contains("return pinned || subtitleShown(current) || noticeDock.hasTargets() || composerEnabled();"));
        assertFalse(avatar.contains("{\"notice\", HudNoticeDock.DOCK_ID, HudNoticeDock.HANDLE_ID}"),
                "the dock is the phone's chip row now, not a widget of its own in the layout editor");
        assertTrue(avatar.contains("com.minesystem.client.NoticeFeed.heartbeat(!hidden);"),
                "F1-hidden HUD must withdraw dock routing");
        assertTrue(avatar.contains("com.minesystem.client.NoticeFeed.heartbeat(false);"));
        assertTrue(HudAvatar.isCardAction(HudNoticeDock.ACTION_UNREAD));
        assertTrue(HudAvatar.isCardAction(HudNoticeDock.ACTION_CARD + "x"));
        assertTrue(HudAvatar.isCardAction(HudNoticeDock.ACTION_NOTICE + "3"));
        assertFalse(HudAvatar.isCardAction(HudNoticeDock.ACTION_CLEAR), "clearing stays inside the HUD");
        assertFalse(HudAvatar.isCardAction("open"));
        String composeScreen = Files.readString(Path.of("src/main/java/com/minesystem/client/HudComposeScreen.java"));
        assertTrue(composeScreen.contains("hud.handleQuickChatClick()"),
                "Quick Chat forwards clicks to HudAvatar's corner notice dock & compact popup");
        assertTrue(composeScreen.contains("hud.openCardTarget(hudAction)"),
                "card/quest/goal row clicks close Quick Chat and open the target screen");
        assertTrue(composeScreen.contains("hud.closeQuickChatNotices()"),
                "closing Quick Chat or pressing Escape closes an open compact notice popup");
        assertTrue(composeScreen.contains("hud.updateQuickChatHover()")
                        && composeScreen.contains("hud.handleQuickChatScroll(delta)"),
                "Quick Chat forwards hover and wheel scroll to the compact notice popup");
    }

    @Test void quickChatCompactNoticePopupTogglesTabsRowsCloseAndOutsideClick() throws Exception {
        assertFalse(com.minesystem.config.AisysConfig.SPEC.isLoaded(), "test configuration must start unloaded");
        var config = com.electronwill.nightconfig.core.CommentedConfig.inMemory();
        com.minesystem.config.AisysConfig.SPEC.correct(config);
        com.minesystem.config.AisysConfig.SPEC.setConfig(config);
        HudAvatar.testComposePageOpenOverride = true;
        com.minesystem.client.NoticeFeed.reset();
        com.sighs.apricityui.layout.Size.clearViewportOverride();
        System.setProperty("aui.test.viewport.width", "1280");
        System.setProperty("aui.test.viewport.height", "720");
        com.sighs.apricityui.init.Element.register(com.sighs.apricityui.element.Svg.TAG_NAME,
                (d, t) -> new com.sighs.apricityui.element.Svg(d));
        final double[] mousePos = {0.0, 0.0};
        String html = Files.readString(OVERLAY);
        String path = "test/notice-quickchat-popup.html";
        com.sighs.apricityui.parser.HTML.putTemple(path, html);
        var doc = new com.sighs.apricityui.init.Document(path, false) {
            @Override public com.sighs.apricityui.layout.Position getMouseDocumentPosition() {
                return new com.sighs.apricityui.layout.Position(mousePos[0], mousePos[1]);
            }
        };
        try (var ctx = com.sighs.apricityui.init.Document.withContext(doc)) {
            doc.applyViewport(false);
            var parsed = com.sighs.apricityui.parser.HTML.create(doc, path);
            assertNotNull(parsed);
            doc.documentElement = parsed.documentElement();
            doc.head = parsed.head();
            doc.body = parsed.body();
            doc.body.setInlineStyleProperty("width", "1280px");
            doc.body.setInlineStyleProperty("height", "720px");
            String css = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/tokens.css"))
                    + html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
            com.sighs.apricityui.parser.CSS.readCSS(css, doc.CSSCache, "test://notice-qc.css",
                    new com.sighs.apricityui.layout.Size(1280, 720));
            doc.rebuildSelectorIndex();
            doc.documentElement.invalidateStyle();
            doc.body.invalidateStyle();

            var pin = com.minesystem.client.ui.AuiDom.byId(doc, "hudPin");
            pin.setInlineStyleProperty("display", "flex");
            HudAvatar.placePin(doc, pin, null, "right");

            com.minesystem.client.NoticeFeed.heartbeat(true);
            assertTrue(com.minesystem.client.NoticeFeed.goal("qc-g1", "Quick Chat Goal", "", "goals", "goals",
                    "qc-g1", "set-1", false));

            HudAvatar hud = new HudAvatar();
            Field docField = HudAvatar.class.getDeclaredField("document");
            docField.setAccessible(true);
            docField.set(hud, doc);
            Field enabledField = HudAvatar.class.getDeclaredField("enabled");
            enabledField.setAccessible(true);
            enabledField.set(hud, true);
            Field dockField = HudAvatar.class.getDeclaredField("noticeDock");
            dockField.setAccessible(true);
            HudNoticeDock dock = (HudNoticeDock) dockField.get(hud);
            dock.attach();
            dock.phone(new HudNoticeDock.Phone(1018, 360, 250, 348, true, false, 1));
            dock.tick(doc, "corner-bottom-right", false, null, false, false, false, 1000L);
            com.minesystem.client.ui.AuiDom.touch(doc.body);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);

            // 1. Clicking empty space returns null
            mousePos[0] = 50; mousePos[1] = 50;
            assertNull(hud.handleQuickChatClick());

            // 2. Clicking #noticeDock opens compact #noticeList beside #hudPin and returns ""
            var dockRect = com.minesystem.client.ui.AuiDom.byId(doc, HudNoticeDock.DOCK_ID).getBoundingClientRect();
            mousePos[0] = dockRect.left + dockRect.width / 2.0;
            mousePos[1] = dockRect.top + dockRect.height / 2.0;
            assertEquals("", hud.handleQuickChatClick());
            com.minesystem.client.ui.AuiDom.touch(doc.body);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var listEl = com.minesystem.client.ui.AuiDom.byId(doc, HudNoticeDock.LIST_ID);
            assertEquals("flex", listEl.getInlineStylePropertyValue("display"));
            assertEquals("none", com.minesystem.client.ui.AuiDom.byId(doc, HudNoticeDock.LEFT_WING_EDGE_ID)
                    .getInlineStylePropertyValue("display"), "compact popup hides deck Left Wing edge");
            var listRect = listEl.getBoundingClientRect();
            assertTrue(listRect.left + listRect.width <= pin.getBoundingClientRect().left,
                    "compact #noticeList opens beside #hudPin");

            // 3. Clicking a filter tab returns "" and keeps popup open
            var tabRect = com.minesystem.client.ui.AuiDom.byId(doc, "noticeTabAll").getBoundingClientRect();
            mousePos[0] = tabRect.left + tabRect.width / 2.0;
            mousePos[1] = tabRect.top + tabRect.height / 2.0;
            assertEquals("", hud.handleQuickChatClick());
            assertEquals("flex", listEl.getInlineStylePropertyValue("display"));

            // 4. Clicking #noticeListClose closes popup and returns ""
            var closeRect = com.minesystem.client.ui.AuiDom.byId(doc, HudNoticeDock.LIST_CLOSE_ID).getBoundingClientRect();
            mousePos[0] = closeRect.left + closeRect.width / 2.0;
            mousePos[1] = closeRect.top + closeRect.height / 2.0;
            assertEquals("", hud.handleQuickChatClick());
            assertEquals("none", listEl.getInlineStylePropertyValue("display"));

            // 5. Re-open via #noticeDock and close via closeQuickChatNotices()
            mousePos[0] = dockRect.left + dockRect.width / 2.0;
            mousePos[1] = dockRect.top + dockRect.height / 2.0;
            assertEquals("", hud.handleQuickChatClick());
            assertEquals("flex", listEl.getInlineStylePropertyValue("display"));
            assertTrue(hud.closeQuickChatNotices());
            assertEquals("none", listEl.getInlineStylePropertyValue("display"));
            assertFalse(hud.closeQuickChatNotices());

            // 6. Re-open and click #noticeRow0 -> returns card/quest action and closes popup
            assertEquals("", hud.handleQuickChatClick());
            com.minesystem.client.ui.AuiDom.touch(doc.body);
            doc.flushPendingStyleUpdates();
            doc.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(doc);
            var rowRect = com.minesystem.client.ui.AuiDom.byId(doc, HudNoticeDock.ROW_PREFIX + "0").getBoundingClientRect();
            mousePos[0] = rowRect.left + rowRect.width / 2.0;
            mousePos[1] = rowRect.top + rowRect.height / 2.0;
            String action = hud.handleQuickChatClick();
            assertNotNull(action);
            assertTrue(HudAvatar.isCardAction(action), "row click returns card/quest action: " + action);
            assertEquals("none", listEl.getInlineStylePropertyValue("display"));
        } finally {
            HudAvatar.testComposePageOpenOverride = null;
            com.minesystem.config.AisysConfig.SPEC.setConfig(null);
            com.minesystem.client.NoticeFeed.reset();
            com.sighs.apricityui.layout.Size.clearViewportOverride();
            System.clearProperty("aui.test.viewport.width");
            System.clearProperty("aui.test.viewport.height");
            doc.disposeLifecycle();
        }
    }

    @Test void deckGeometryMatchesOpusSpecAndOverlayCarriesCommandDeckPool() throws Exception {
        double[] deck = HudNoticeDock.deckBox(1280.0, 720.0);
        assertEquals(1139.0, deck[0], 1e-9, "W_D");
        assertEquals(576.0, deck[1], 1e-9, "H_D");
        assertEquals(15.0, deck[2], 1e-9, "G");
        assertEquals(71.0, deck[3], 1e-9, "X0");
        assertEquals(72.0, deck[4], 1e-9, "Y0");
        assertEquals(344.0, deck[5], 1e-9, "L");
        assertEquals(399.0, deck[6], 1e-9, "C");
        assertEquals(366.0, deck[7], 1e-9, "R");
        assertEquals(1.0, deck[8], 1e-9, "kB");

        double[] list = HudNoticeDock.listBox(new HudNoticeDock.Phone(0, 0, 250, 355, true, true, 1), 1280.0, 720.0);
        assertEquals(71.0, list[0], 1e-9, "Left Wing X0");
        assertEquals(72.0, list[3], 1e-9, "Left Wing Y0");
        assertEquals(344.0, list[4], 1e-9, "Left Wing L");
        assertEquals(576.0, list[5], 1e-9, "Left Wing H_D");

        String html = Files.readString(OVERLAY);
        for (String id : List.of("pinDeckRibbon", "pinGoal", "msgRow0", "msgRow7", "noticeLatestPreview",
                "noticeDockIdle", "noticeRow0", "noticeRow7", "noticeEmpty", "noticeListBadge", "noticeListClose",
                "deckRightWing", "deckGoalSection", "deckTaskSection", "btnOpenGoals", "btnOpenTasks",
                "goalNode0", "goalNode3", "deckTaskStep0", "deckTaskStep6")) {
            assertTrue(html.contains("id=\"" + id + "\""), id);
        }
    }

    @Test void theMessageBoxShowsParksCountsDownAndFades() {
        assertEquals("1", HudAvatar.composeOpacity(true, false, 0L, 0L), "held: fully shown");
        assertEquals(HudAvatar.COMPOSE_PARKED_OPACITY, HudAvatar.composeOpacity(false, true, 0L, 99_999L),
                "a draft parks it");
        assertNull(HudAvatar.composeOpacity(false, false, 0L, 5L), "nothing to count down: hidden");
        assertEquals("1", HudAvatar.composeOpacity(false, false, 1000L, 1000L + HudAvatar.COMPOSE_LINGER_MS - 1));
        String fading = HudAvatar.composeOpacity(false, false, 1000L,
                1000L + HudAvatar.COMPOSE_LINGER_MS + HudAvatar.COMPOSE_FADE_MS / 2);
        assertEquals("0.50", fading);
        assertNull(HudAvatar.composeOpacity(false, false, 1000L,
                1000L + HudAvatar.COMPOSE_LINGER_MS + HudAvatar.COMPOSE_FADE_MS));
    }

    @Test void theOverlayCarriesTheMessageBox() throws Exception {
        String html = Files.readString(OVERLAY);
        for (String id : List.of("hudCompose", "hudComposeAdd", "hudComposeRefs", "hudComposeText", "hudComposeHint",
                "hudComposeTimer"))
            assertTrue(html.contains("id=\"" + id + "\""), id);
        assertTrue(html.contains(".hud-compose {") && html.contains("position: fixed; display: none;"));
    }

    @Test void coverOrDangerDeferralKeepsOnlyStillUnreadWorkInOrder() {
        ArrayDeque<String> waiting = new ArrayDeque<>(List.of("n:existing"));
        HudNoticeDock.deferKeys(List.of("c:read", "c:danger", "n:still"), waiting,
                key -> !key.equals("c:read"));
        assertEquals(List.of("c:danger", "n:still", "n:existing"), List.copyOf(waiting));
        HudNoticeDock.deferKeys(List.of("c:danger"), waiting, key -> true);
        assertEquals(1, waiting.stream().filter("c:danger"::equals).count(), "deferred key is not duplicated");
    }

    @Test void readAndDeletedCardEventsRetireQueuedAnnouncements() {
        ArrayDeque<String> waiting = new ArrayDeque<>();
        HudNoticeDock.applyCard(waiting, new CardStore.Change("read", CardStore.ReadState.NEW));
        HudNoticeDock.applyCard(waiting, new CardStore.Change("deleted", CardStore.ReadState.UPDATED));
        HudNoticeDock.applyCard(waiting, new CardStore.Change("read", CardStore.ReadState.READ));
        HudNoticeDock.applyCard(waiting, new CardStore.Change("deleted", null));
        assertTrue(waiting.isEmpty());
    }

    @Test void cardEventsAreCoalescedBoundedAndIgnoredAfterDetach() {
        HudNoticeDock dock = new HudNoticeDock();
        dock.attach();
        dock.recordCardChange(new CardStore.Change("same", CardStore.ReadState.NEW));
        dock.recordCardChange(new CardStore.Change("same", CardStore.ReadState.READ));
        assertEquals(1, dock.pendingCardEventCount());
        for (int i = 0; i < HudNoticeDock.MAX_CARD_EVENTS + 10; i++)
            dock.recordCardChange(new CardStore.Change("card-" + i, CardStore.ReadState.NEW));
        assertEquals(HudNoticeDock.MAX_CARD_EVENTS, dock.pendingCardEventCount(), "distinct card events are capped");
        set(dock, "waiting", new ArrayDeque<>(List.of("c:queued")));
        set(dock, "feed", List.of(sampleNotice()));
        set(dock, "playing", new HudNoticeDock.Job(List.of("n:1")));
        assertTrue(dock.hasTargets(), "detach must clear an active feed target");
        dock.detach();
        assertFalse(dock.attachedForTest());
        assertEquals(0, dock.pendingCardEventCount());
        assertTrue(dock.waitingKeys().isEmpty());
        assertFalse(dock.hasTargets());
        assertTrue(((List<?>) get(dock, "unread")).isEmpty());
        assertTrue(((List<?>) get(dock, "feed")).isEmpty());
        dock.recordCardChange(new CardStore.Change("late", CardStore.ReadState.NEW));
        assertEquals(0, dock.pendingCardEventCount());
        assertNull(get(dock, "playing"));
        assertNull(get(dock, "playingFirst"));
        assertFalse((Boolean) get(dock, "inboxOverflow"));
    }
    @Test void overlayResetKeepsFeedAndRequeuesInterruptedWork() throws Exception {
        com.minesystem.client.NoticeFeed.reset();
        try {
            com.minesystem.client.NoticeFeed.heartbeat(true);
            assertTrue(com.minesystem.client.NoticeFeed.quest("q", "title", "", "owner", "quests"));
            var notices = com.minesystem.client.NoticeFeed.items();
            String interrupted = "n:" + notices.get(0).serial();
            HudNoticeDock dock = new HudNoticeDock();
            set(dock, "waiting", new ArrayDeque<>(List.of("n:existing")));
            set(dock, "feed", notices);
            set(dock, "playing", new HudNoticeDock.Job(List.of(interrupted)));
            dock.reset();
            assertEquals(List.of(interrupted, "n:existing"), dock.waitingKeys());
            assertTrue(dock.hasTargets());
            assertNull(get(dock, "playing"));
        } finally {
            com.minesystem.client.NoticeFeed.reset();
        }
    }

    @Test void feedEntriesCarryExplicitStateTagsAndDestinationHints() throws Exception {
        var feedEntryMethod = HudNoticeDock.class.getDeclaredMethod("feedEntry", com.minesystem.client.NoticeFeed.Item.class);
        feedEntryMethod.setAccessible(true);

        var questItem = new com.minesystem.client.NoticeFeed.Item(1L,
                com.minesystem.client.NoticeFeed.Kind.QUEST, "owner", com.minesystem.chat.PanelLink.QUESTS,
                "q1", "", "木镐任务", "第一章", List.of("20 积分"), 0, false, false, 100L);
        var questEntry = (HudNoticeDock.Entry) feedEntryMethod.invoke(null, questItem);
        assertFalse(questEntry.stateTag().isBlank(), "quest notice carries an explicit state badge");
        assertFalse(questEntry.guideHint().isBlank(), "quest notice carries a page-open guide hint");
        assertTrue(questEntry.sub().contains(questEntry.stateTag()) && questEntry.sub().contains("第一章"), questEntry.sub());

        var ftbGoalItem = new com.minesystem.client.NoticeFeed.Item(2L,
                com.minesystem.client.NoticeFeed.Kind.GOAL, "owner-g", com.minesystem.chat.PanelLink.FTB,
                "ftb1", "ftb", "圆石 ×16", "", List.of(), 0, false, false, 200L);
        var ftbEntry = (HudNoticeDock.Entry) feedEntryMethod.invoke(null, ftbGoalItem);
        assertFalse(ftbEntry.stateTag().isBlank());
        assertTrue(ftbEntry.guideHint().contains("FTB") || ftbEntry.guideHint().contains("hint.ftb"), ftbEntry.guideHint());
        assertTrue(ftbEntry.sub().contains(ftbEntry.stateTag()), ftbEntry.sub());

        var unclaimedFtbItem = new com.minesystem.client.NoticeFeed.Item(3L,
                com.minesystem.client.NoticeFeed.Kind.GOAL, "owner-g2", com.minesystem.chat.PanelLink.FTB,
                "ftb2", "ftb", "木镐", "", List.of(), 0, false, false, 300L, true);
        var unclaimedEntry = (HudNoticeDock.Entry) feedEntryMethod.invoke(null, unclaimedFtbItem);
        assertTrue(unclaimedEntry.stateTag().contains("goalUnclaimed") || unclaimedEntry.stateTag().contains("待领奖")
                || unclaimedEntry.stateTag().contains("unclaimed"), unclaimedEntry.stateTag());
        assertTrue(unclaimedEntry.guideHint().contains("ftbClaim") || unclaimedEntry.guideHint().contains("FTB"),
                unclaimedEntry.guideHint());

        String dockSource = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudNoticeDock.java"));
        assertTrue(dockSource.contains("if (!item.needsClaim()) NoticeFeed.remove(item.serial());"),
                "clicking a claim-gated goal notice must not retire it before rewards are actually claimed");
        assertTrue(Files.readString(OVERLAY).contains("id=\"noticeLatestHint\""));
    }

    @Test void unclaimedGoalGuideHintShowsChapterAndNeedsFrameReflectsActiveAnimations() throws Exception {
        var feedEntryMethod = HudNoticeDock.class.getDeclaredMethod("feedEntry", com.minesystem.client.NoticeFeed.Item.class);
        feedEntryMethod.setAccessible(true);

        var ftbWithChapter = new com.minesystem.client.NoticeFeed.Item(10L,
                com.minesystem.client.NoticeFeed.Kind.GOAL, "owner-c1", com.minesystem.chat.PanelLink.FTB,
                "ftb-ch", "ftb", "背起行囊", "原始人，起洞！！", List.of("金背包"), 0, false, false, 400L, true);
        var ftbEntry = (HudNoticeDock.Entry) feedEntryMethod.invoke(null, ftbWithChapter);
        assertTrue(ftbEntry.guideHint().contains("原始人，起洞！！") || ftbEntry.guideHint().contains("ftbClaimChapter"),
                "unclaimed FTB goal guide hint must name its chapter: " + ftbEntry.guideHint());

        var goalWithChapter = new com.minesystem.client.NoticeFeed.Item(11L,
                com.minesystem.client.NoticeFeed.Kind.GOAL, "owner-c2", com.minesystem.chat.PanelLink.GOALS,
                "goal-ch", "pack", "第一台冲压机", "机械起步", List.of("铁板 ×4"), 0, false, false, 500L, true);
        var goalEntry = (HudNoticeDock.Entry) feedEntryMethod.invoke(null, goalWithChapter);
        assertTrue(goalEntry.guideHint().contains("机械起步") || goalEntry.guideHint().contains("goalClaimChapter"),
                "unclaimed goal guide hint must name its chapter: " + goalEntry.guideHint());

        HudNoticeDock dock = new HudNoticeDock();
        assertFalse(dock.needsFrame(), "idle notice dock requires no per-frame DOM work");
        set(dock, "playing", new HudNoticeDock.Job(List.of("n:1")));
        assertTrue(dock.needsFrame(), "active notice playback requests per-frame updates");
    }

    private static com.minesystem.client.NoticeFeed.Item sampleNotice() {
        return new com.minesystem.client.NoticeFeed.Item(1L,
                com.minesystem.client.NoticeFeed.Kind.QUEST, "owner", "quests", "q", "", "title", "",
                List.of(), 0, false, false, 1L);
    }

    private static void set(Object target, String name, Object value) {
        try {
            Field field = HudNoticeDock.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Object get(Object target, String name) {
        try {
            Field field = HudNoticeDock.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
