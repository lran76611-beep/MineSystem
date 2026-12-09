package com.minesystem.avatar;

import com.minesystem.chat.PanelLink;
import com.minesystem.client.ClientShop;
import com.minesystem.client.NoticeFeed;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The HUD notice dock: one small, movable window for new knowledge cards, completed quests and goals,
 * and rewards that need attention (design: docs/DESIGN_HUD_NOTICE_DOCK.html).
 *
 * <p>Three parts. The dock itself is a pill with one count per kind, hidden when nothing is unread. A new
 * notice grows out of it as a toast, holds, then shrinks back in and the count steps up as it lands; more
 * than {@link #MERGE_OVER} waiting play as one merged toast. While the HUD mouse key is held the dock opens
 * into a list with kind filters, whose rows open the matching page.
 *
 * <p>Cards keep their read state in {@link CardStore}; quests, goals and reward problems come from the
 * session list in {@link NoticeFeed}. Position is the player's ({@link HudLayoutState#notice()}) or, when
 * automatic, beside the portrait / in the HUD corner as the old card tray was. The toast and the list open
 * towards the middle of the screen, so the dock can sit anywhere.
 *
 * <p>Everything is written as inline styles - a class change is not recomputed on this engine - and the
 * animation runs on the wall clock from {@code HudAvatar} (each tick and each frame). Only opacity, pixel
 * translation and scale are animated.
 */
@OnlyIn(Dist.CLIENT)
final class HudNoticeDock {
    static final long IN_MS = 350L;
    static final long HOLD_MS = 2400L;
    /** Rewards that did not arrive stay up twice as long; a finished goal line a little longer still. */
    static final long WARN_HOLD_MS = 4800L;
    static final long LINE_HOLD_MS = 4000L;
    static final long OUT_MS = 500L;
    static final long GAP_MS = 250L;
    static final int MERGE_OVER = 2;
    /** Bounds notice keys buffered between HUD ticks; overflow triggers a client-thread rescan. */
    static final int MAX_PENDING = 128;
    /** Distinct card ids coalesced by the store listener until the next client tick. */
    static final int MAX_CARD_EVENTS = 256;
    /** Rows in the hold-for-mouse list / Left Wing static pool. */
    static final int LIST_ROWS = 8;
    /** Distance the toast rises (or drops) from as it appears, in document px. */
    static final double RISE_PX = 14.0;
    static final double EDGE_PX = 8.0;
    static final double GAP_PX = 6.0;
    /** The dock's base font size; the player's scale multiplies it. */
    static final double FONT_PX = 9.0;
    /** Widths in em, matching the overlay's CSS, for placing before the first layout. */
    static final double LIST_WIDTH_EM = 18.0;
    /** Conservative height of the list with all six rows, used to fit it above the phone's foot. */
    static final double LIST_HEIGHT_EM = 22.0;
    static final double TOAST_WIDTH_EM = 15.5;

    static final String DOCK_ID = "noticeDock";
    static final String DOCK_IDLE_ID = "noticeDockIdle";
    static final String POINTS_ID = "noticePoints";
    static final String POINTS_DOT_ID = "noticePointsDot";
    static final String POINTS_LABEL_ID = "noticePointsLabel";
    static final String POINTS_NUM_ID = "noticePointsNum";
    static final long BALANCE_ROLL_MS = 480L;
    static final long RECENT_BALANCE_WINDOW_MS = 2_500L;
    static final String LATEST_PREVIEW_ID = "noticeLatestPreview";
    static final String HANDLE_ID = "noticeDockHandle";
    static final String LABEL_ID = "noticeDockLabel";
    static final String LIST_ID = "noticeList";
    static final String LIST_TITLE_ID = "noticeListTitle";
    static final String LIST_BADGE_ID = "noticeListBadge";
    static final String LIST_CLOSE_ID = "noticeListClose";
    static final String LEFT_WING_EDGE_ID = "leftWingTopEdge";
    static final String ROWS_ID = "noticeRows";
    static final String ROW_PREFIX = "noticeRow";
    static final String EMPTY_ID = "noticeEmpty";
    static final String EMPTY_TITLE_ID = "noticeEmptyTitle";
    static final String EMPTY_SUB_ID = "noticeEmptySub";
    static final String MORE_ID = "noticeListMore";
    static final String CLEAR_ID = "noticeClear";
    static final String TOAST_ID = "noticeToast";
    static final String TOAST_MARK_ID = "noticeToastMark";
    static final String TOAST_KIND_ID = "noticeToastKind";
    static final String TOAST_QUEUE_ID = "noticeToastQueue";
    static final String TOAST_ICON_ID = "noticeToastIcon";
    static final String TOAST_TITLE_ID = "noticeToastTitle";
    static final String TOAST_SUB_ID = "noticeToastSub";
    static final String TOAST_REWARDS_ID = "noticeToastRewards";

    /** The kinds, in the order the dock shows their counts, with the overlay ids and colours. */
    enum Kind {
        CARD("Card", "#e8b65a", "232,182,90", "#B47B20", "180,123,32", "0.18em",
                "minesystem.hud.notice.cap.card", "minesystem.hud.notice.cat.card"),
        QUEST("Quest", "#7fd19b", "127,209,155", "#56846A", "86,132,106", "50%",
                "minesystem.hud.notice.cap.quest", "minesystem.hud.notice.cat.quest"),
        GOAL("Goal", "#f2d16b", "242,209,107", "#9A6B12", "154,107,18", "0.1em",
                "minesystem.hud.notice.cap.goal", "minesystem.hud.notice.cat.goal"),
        WARN("Warn", "#ee8a95", "238,138,149", "#9A3442", "154,52,66", "0.18em",
                "minesystem.hud.notice.cap.warn", "minesystem.hud.notice.cat.warn");

        final String id;
        final String colour;
        final String rgb;
        final String dayColour;
        final String dayRgb;
        final String radius;
        final String capKey;
        final String catKey;

        Kind(String id, String colour, String rgb, String dayColour, String dayRgb,
             String radius, String capKey, String catKey) {
            this.id = id;
            this.colour = colour;
            this.rgb = rgb;
            this.dayColour = dayColour;
            this.dayRgb = dayRgb;
            this.radius = radius;
            this.capKey = capKey;
            this.catKey = catKey;
        }

        String colour(boolean night) { return night ? colour : dayColour; }
        String rgb(boolean night) { return night ? rgb : dayRgb; }
        String countId() { return "noticeCount" + id; }
        String capLabelId() { return "noticeCapLabel" + id; }
        String numberId() { return "noticeNum" + id; }
        String tabId() { return "noticeTab" + id; }
    }

    /** List filters: everything, or one kind (reward problems show with quests). */
    enum Filter { ALL, CARD, QUEST, GOAL }

    /** Mouse actions. */
    static final String ACTION_CARD = "card:";
    static final String ACTION_UNREAD = "cards:unread";
    static final String ACTION_NOTICE = "notice:";
    static final String ACTION_CLEAR = "notices:clear";
    static final String ACTION_CLOSE = "notices:close";
    static final String ACTION_TAB = "notices:tab:";

    /** One notice as the dock shows it. {@code key} is "c:" + card id or "n:" + feed serial. */
    record Entry(String key, Kind kind, String title, String sub, List<String> rewards, String icon,
                 String action, long at, boolean big, String stateTag, String guideHint) {
        Entry(String key, Kind kind, String title, String sub, List<String> rewards, String icon,
              String action, long at, boolean big) {
            this(key, kind, title, sub, rewards, icon, action, at, big, "", "");
        }
    }

    /** One toast: the notices it announces. */
    record Job(List<String> keys) { }

    /** Where the toast is at a moment of its run. {@code landed} once it has reached the dock. */
    record Pose(double opacity, double dx, double dy, double scaleX, double scaleY, boolean landed, boolean done) { }

    /** A clickable part under the cursor. */
    record Target(String elementId, String action) { }

    /** Where the dock sits and which way its toast and list open. */
    record Placement(double left, double top, double width, double height, boolean openBelow, int align, double font) { }

    /**
     * The phone the dock lives in (HUD phone phase 2), in document px as it is seen. {@code shown}: the phone
     * is on screen, the chips are its row and the toast drops from under its island. Otherwise the player hid
     * it with P: {@code left}/{@code width} are where it would sit and {@code top} is its bottom line, so the
     * toast rises from that corner on its own. {@code raised}: picked up with the mouse key, the list opens
     * beside it.
     */
    record Phone(double left, double top, double width, double height, boolean shown, boolean raised, int align) { }

    /** The phone's frame width plus the banner's own margin, and its status bar's height, in px. */
    static final double PHONE_INSET_PX = 0.9 * 9.0;
    static final double PHONE_HEAD_PX = 2.9 * 9.0;
    /** The list beside the picked-up phone is this much larger, to match it. */
    static final double RAISED_LIST_SCALE = 1.2;

    private final Object inboxLock = new Object();
    private final LinkedHashMap<String, CardStore.Change> inbox = new LinkedHashMap<>();
    private boolean inboxOverflow;
    private boolean needsCardRescan;
    private final Consumer<CardStore.Change> listener = this::recordCardChange;
    private volatile boolean attached;
    /** Notice keys waiting to be announced, oldest first. */
    private final ArrayDeque<String> waiting = new ArrayDeque<>();
    private List<KnowledgeCard> unread = List.of();
    private boolean unreadDirty = true;
    private long unreadVersion;
    private long feedVersion = -1L;
    private List<NoticeFeed.Item> feed = List.of();
    private Job playing;
    private Entry playingFirst;
    private long playStart;
    private long playHold = HOLD_MS;
    private long nextStartAt;
    private double flyX, flyY;
    private boolean fromBelow = true;
    private Filter filter = Filter.ALL;
    private String rowsSignature;
    private String lastDockSignature;
    private Document lastDockDoc;
    private boolean listVisible;
    private String hoveredId;
    private String pressedId;
    private long tabSwitchAt;
    private Placement placement;
    /** Null only for the old free-standing dock (kept for the tests that drive it directly). */
    private Phone phone;
    private final NoticeBeam beam = new NoticeBeam();
    private boolean shopInitialized;
    private long settledBalance;
    private long displayedBalance;
    private boolean holdingForQuestBeam;
    private boolean rollingBalance;
    private long rollFrom;
    private long rollTo;
    private long rollStartAt;
    private long lastBalanceRollRenderAt = Long.MIN_VALUE;
    private long lastRenderedBalance = Long.MIN_VALUE;
    private long lastConsumedIncreaseAt;

    /** CardStore invokes this under its own lock: only coalesce immutable event data here. */
    void recordCardChange(CardStore.Change change) {
        if (change == null || change.cardId() == null) return;
        synchronized (inboxLock) {
            if (!attached) return;
            if (inbox.containsKey(change.cardId())) inbox.put(change.cardId(), change);
            else if (inbox.size() < MAX_CARD_EVENTS) inbox.put(change.cardId(), change);
            else inboxOverflow = true;
        }
    }

    private List<CardStore.Change> drainInbox() {
        synchronized (inboxLock) {
            List<CardStore.Change> changes = List.copyOf(inbox.values());
            inbox.clear();
            if (inboxOverflow) needsCardRescan = true;
            inboxOverflow = false;
            return changes;
        }
    }

    void attach() {
        if (attached) return;
        attached = true;
        CardStore.addListener(listener);
        unreadDirty = true;
    }

    void detach() {
        if (attached) {
            attached = false;
            CardStore.removeListener(listener);
        }
        synchronized (inboxLock) {
            inbox.clear();
            inboxOverflow = false;
        }
        needsCardRescan = false;
        waiting.clear();
        unread = List.of();
        feed = List.of();
        playing = null;
        playingFirst = null;
        playStart = 0L;
        nextStartAt = 0L;
        flyX = flyY = 0.0;
        rowsSignature = null;
        lastDockSignature = null;
        lastDockDoc = null;
        listVisible = false;
        hoveredId = null;
        pressedId = null;
        tabSwitchAt = 0L;
        feedVersion = -1L;
        unreadDirty = true;
        unreadVersion++;
        filter = Filter.ALL;
        placement = null;
        shopInitialized = false;
        settledBalance = 0L;
        displayedBalance = 0L;
        holdingForQuestBeam = false;
        rollingBalance = false;
        rollFrom = 0L;
        rollTo = 0L;
        rollStartAt = 0L;
        lastBalanceRollRenderAt = Long.MIN_VALUE;
        lastRenderedBalance = Long.MIN_VALUE;
        lastConsumedIncreaseAt = 0L;
    }

    /** Overlay removal: retain feed and requeue a half-played toast for the next overlay. */
    /** Where the phone is this tick or frame; HudAvatar sets it before {@link #tick} and {@link #frame}. */
    void phone(Phone value) {
        phone = value;
    }

    /** True only when a per-render-frame animation (notice beam or points roll-up) actually needs stepping. */
    boolean needsFrame() {
        return playing != null || beam.isActive() || rollingBalance;
    }

    void reset() {
        if (playing != null) deferKeys(playing.keys(), waiting, this::stillUnread);
        playing = null;
        playingFirst = null;
        rowsSignature = null;
        lastDockSignature = null;
        lastDockDoc = null;
        listVisible = false;
        lastBalanceRollRenderAt = Long.MIN_VALUE;
        lastRenderedBalance = Long.MIN_VALUE;
        unreadDirty = true;
        unreadVersion++;
        feedVersion = -1L;
    }

    boolean hasTargets() {
        return !unread.isEmpty() || hasUnreadFeed() || playing != null || !waiting.isEmpty();
    }

    private boolean hasUnreadFeed() {
        for (NoticeFeed.Item item : feed) {
            if (item.kind() != NoticeFeed.Kind.QUEST) return true;
        }
        return false;
    }

    private void addWaiting(String key) {
        if (key != null && !waiting.contains(key) && waiting.size() < MAX_PENDING) waiting.addLast(key);
    }

    int pendingCardEventCount() {
        synchronized (inboxLock) { return inbox.size(); }
    }

    boolean attachedForTest() { return attached; }

    static double ease(double t) {
        double k = Math.max(0.0, Math.min(1.0, t));
        return 1.0 - Math.pow(1.0 - k, 3.0);
    }

    static Pose pose(long elapsed, boolean fromBelow, double flyX, double flyY) {
        return pose(elapsed, HOLD_MS, fromBelow, flyX, flyY);
    }

    /**
     * The toast at {@code elapsed} ms: it opens out (scaleX 0.15 to 1) while rising {@link #RISE_PX} into
     * place, holds for {@code hold}, then shrinks towards the dock at ({@code flyX}, {@code flyY}) and fades.
     *
     * @param fromBelow true when the toast sits above the dock (it rises), false below (it drops)
     */
    static Pose pose(long elapsed, long hold, boolean fromBelow, double flyX, double flyY) {
        long e = Math.max(0L, elapsed);
        if (e < IN_MS) {
            double k = ease(e / (double) IN_MS);
            return new Pose(k, 0.0, (fromBelow ? RISE_PX : -RISE_PX) * (1.0 - k), 0.15 + 0.85 * k, 1.0, false, false);
        }
        if (e < IN_MS + hold) return new Pose(1.0, 0.0, 0.0, 1.0, 1.0, false, false);
        if (e < IN_MS + hold + OUT_MS) {
            double k = ease((e - IN_MS - hold) / (double) OUT_MS);
            double scale = 1.0 - 0.82 * k;
            return new Pose(1.0 - 0.9 * k, flyX * k, flyY * k, scale, scale, k >= 0.7, false);
        }
        return new Pose(0.0, flyX, flyY, 0.18, 0.18, true, true);
    }

    /** One notice at a time, or every waiting notice at once when more than {@link #MERGE_OVER} wait. */
    static Job nextJob(ArrayDeque<String> waiting) {
        if (waiting.isEmpty()) return null;
        if (waiting.size() > MERGE_OVER) {
            List<String> keys = new ArrayList<>(waiting);
            waiting.clear();
            return new Job(List.copyOf(keys));
        }
        return new Job(List.of(waiting.poll()));
    }

    /** A card store change: queue a card that became unread or mentioned, retire one that was read or deleted. */
    static void applyCard(ArrayDeque<String> waiting, CardStore.Change change) {
        if (change == null || change.cardId() == null) return;
        String key = "c:" + change.cardId();
        waiting.remove(key);
        CardStore.ReadState state = change.state();
        if ((state == CardStore.ReadState.NEW || state == CardStore.ReadState.UPDATED
                || state == CardStore.ReadState.MENTIONED)
                && waiting.size() < MAX_PENDING) waiting.addLast(key);
    }

    /** A kind's count: unread notices of that kind, less those still flying in, so it steps up as each lands. */
    static int count(int unread, int inFlight, boolean landed) {
        return Math.max(0, unread - (landed ? 0 : inFlight));
    }

    /**
     * Where the toast and list open: below the dock in the top half of the screen, above it otherwise;
     * aligned to the dock's left edge in the left part, its right edge in the right part, centred between.
     *
     * @return {@code -1} left-aligned, {@code 1} right-aligned, {@code 0} centred
     */
    static int alignFor(double centerX, double viewportWidth) {
        double w = viewportWidth > 0 ? viewportWidth : 1.0;
        return centerX < w * 0.4 ? -1 : centerX > w * 0.6 ? 1 : 0;
    }

    /** The left edge of a popup of {@code width} next to the dock, kept inside the viewport. */
    static double popupLeft(Placement dock, double width, double viewportWidth) {
        double left = switch (dock.align()) {
            case -1 -> dock.left();
            case 1 -> dock.left() + dock.width() - width;
            default -> dock.left() + dock.width() / 2.0 - width / 2.0;
        };
        double max = Math.max(EDGE_PX, viewportWidth - width - EDGE_PX);
        return Math.max(EDGE_PX, Math.min(max, left));
    }

    /** A placed dock's box from the player's anchor: centred on {@code centerX}, its bottom at {@code bottom}. */
    static Placement anchored(HudLayoutState.Anchor anchor, double width, double height, double vw, double vh) {
        double font = FONT_PX * anchor.scale();
        double cx = anchor.centerX() * vw;
        double left = Math.max(EDGE_PX, Math.min(vw - width - EDGE_PX, cx - width / 2.0));
        double top = Math.max(EDGE_PX, Math.min(vh - height - EDGE_PX, vh - anchor.bottom() * vh - height));
        double centerY = top + height / 2.0;
        return new Placement(left, top, width, height, centerY < vh / 2.0, alignFor(left + width / 2.0, vw), font);
    }

    /** Time since a notice, short: "just now", minutes, hours. */
    static String ago(long now, long at) {
        if (at <= 0L) return "";
        long minutes = Math.max(0L, now - at) / 60_000L;
        if (minutes < 1) return Component.translatable("minesystem.hud.notice.agoNow").getString();
        if (minutes < 60) return Component.translatable("minesystem.hud.notice.agoMinutes", minutes).getString();
        return Component.translatable("minesystem.hud.notice.agoHours", minutes / 60).getString();
    }

    // ---- entries --------------------------------------------------------------------------------

    private static String wheelKeyLabel() {
        try {
            String key = com.minesystem.client.AisysKeyBindings.OPEN_WHEEL.getTranslatedKeyMessage().getString();
            if (key != null && !key.isBlank()) return key;
        } catch (Throwable unavailable) {
            // Headless tests have no Minecraft KeyMapping registry.
        }
        return "K";
    }

    private static Entry cardEntry(KnowledgeCard card) {
        CardStore.ReadState state = CardStore.readState(card);
        String stateKey = switch (state) {
            case UPDATED -> "minesystem.hud.notice.state.cardUpdated";
            case MENTIONED -> "minesystem.hud.notice.state.cardMentioned";
            default -> "minesystem.hud.notice.state.card";
        };
        String stateTag = Component.translatable(stateKey).getString();
        String rowHint = Component.translatable("minesystem.hud.notice.rowHint.card").getString();
        String sub = stateTag + " · " + rowHint;
        String guide = Component.translatable("minesystem.hud.notice.hint.card", wheelKeyLabel()).getString();
        return new Entry("c:" + card.id, Kind.CARD, card.title == null ? "" : card.title, sub, List.of(),
                card.icon == null ? "" : card.icon, ACTION_CARD + card.id,
                CardStore.activityAt(card), false, stateTag, guide);
    }

    private static Entry feedEntry(NoticeFeed.Item item) {
        Kind kind = switch (item.kind()) {
            case QUEST -> Kind.QUEST;
            case GOAL -> Kind.GOAL;
            case WARN -> Kind.WARN;
        };
        String title = item.title();
        String detail = item.detail();
        if (kind == Kind.GOAL && !item.unlockOnly() && detail.isBlank() && !item.goalSetId().isBlank()) {
            detail = resolveGoalChapter(item.goalSetId(), item.target(), item.owner());
        }
        boolean ftb = PanelLink.FTB.equals(item.panel());
        boolean goalPanel = PanelLink.GOALS.equals(item.panel()) || ftb;
        String wheelKey = wheelKeyLabel();
        String stateTag;
        String guide;
        String rowHint;
        if (kind == Kind.QUEST) {
            stateTag = Component.translatable("minesystem.hud.notice.state.quest").getString();
            guide = Component.translatable("minesystem.hud.notice.hint.questPoints").getString();
            rowHint = "";
        } else if (kind == Kind.WARN) {
            stateTag = Component.translatable("minesystem.hud.notice.state.warn").getString();
            guide = Component.translatable(goalPanel ? "minesystem.hud.notice.hint.warnGoal"
                    : "minesystem.hud.notice.hint.warnQuest", wheelKey).getString();
            rowHint = Component.translatable("minesystem.hud.notice.rowHint.warn").getString();
        } else if (item.unlockOnly()) {
            if (item.unlocked() > 1 || title.isBlank())
                title = Component.translatable("minesystem.hud.notice.unlockedTitle", item.unlocked()).getString();
            stateTag = Component.translatable("minesystem.hud.notice.state.unlock").getString();
            guide = Component.translatable("minesystem.hud.notice.hint.goal", wheelKey).getString();
            rowHint = Component.translatable("minesystem.hud.notice.rowHint.goal").getString();
        } else if (item.needsClaim()) {
            stateTag = Component.translatable(item.lineDone() ? "minesystem.hud.notice.state.goalLine"
                    : "minesystem.hud.notice.state.goalUnclaimed").getString();
            if (!detail.isBlank()) {
                guide = ftb
                        ? Component.translatable("minesystem.hud.notice.hint.ftbClaimChapter", detail).getString()
                        : Component.translatable("minesystem.hud.notice.hint.goalClaimChapter", detail, wheelKey).getString();
            } else {
                guide = ftb
                        ? Component.translatable("minesystem.hud.notice.hint.ftbClaim").getString()
                        : Component.translatable("minesystem.hud.notice.hint.goalClaim", wheelKey).getString();
            }
            rowHint = Component.translatable(ftb ? "minesystem.hud.notice.rowHint.ftb"
                    : "minesystem.hud.notice.rowHint.goalClaim").getString();
        } else {
            stateTag = Component.translatable(item.lineDone() ? "minesystem.hud.notice.state.goalLine"
                    : "minesystem.hud.notice.state.goal").getString();
            if (!detail.isBlank()) {
                guide = ftb
                        ? Component.translatable("minesystem.hud.notice.hint.ftbChapter", detail).getString()
                        : Component.translatable("minesystem.hud.notice.hint.goalChapter", detail, wheelKey).getString();
            } else {
                guide = ftb
                        ? Component.translatable("minesystem.hud.notice.hint.ftb").getString()
                        : Component.translatable("minesystem.hud.notice.hint.goal", wheelKey).getString();
            }
            rowHint = Component.translatable(ftb ? "minesystem.hud.notice.rowHint.ftb"
                    : "minesystem.hud.notice.rowHint.goal").getString();
        }
        StringBuilder sub = new StringBuilder();
        if (kind == Kind.WARN) {
            if (!detail.isBlank()) sub.append(detail);
            else sub.append(stateTag);
        } else {
            sub.append(stateTag);
            if (!item.unlockOnly() && !detail.isBlank()) sub.append(" · ").append(detail);
            if (!item.unlockOnly() && item.unlocked() > 0) {
                sub.append(" · ").append(Component.translatable("minesystem.hud.notice.unlocked", item.unlocked()).getString());
            }
        }
        if (!rowHint.isBlank()) sub.append(" · ").append(rowHint);
        return new Entry("n:" + item.serial(), kind, title, sub.toString(), item.rewards(), "",
                ACTION_NOTICE + item.serial(), item.at(), item.lineDone(), stateTag, guide);
    }

    /** Fallback chapter lookup when a goal notice arrived without an explicit detail chapter title. */
    private static String resolveGoalChapter(String goalSetId, String target, String owner) {
        try {
            com.minesystem.goals.GoalSet set = com.minesystem.goals.GoalRegistry.find(goalSetId);
            if (set == null || set.nodes == null) return "";
            com.minesystem.goals.BaseGoal matched = target != null && !target.isBlank() ? set.node(target) : null;
            if (matched == null) {
                for (com.minesystem.goals.BaseGoal goal : set.nodes) {
                    if (goal == null) continue;
                    if (target != null && !target.isBlank() && goal.ftbQuestId != null
                            && target.equalsIgnoreCase(goal.ftbQuestId)) {
                        matched = goal;
                        break;
                    }
                    if (owner != null && !owner.isBlank()
                            && owner.equals(PanelLink.command(PanelLink.GOALS, goal.id, set.id))) {
                        matched = goal;
                        break;
                    }
                }
            }
            if (matched == null || matched.chapter == null || matched.chapter.isBlank()) return "";
            com.minesystem.goals.GoalSet.Chapter chapter = set.chapter(matched.chapter);
            return chapter != null && chapter.title != null && !chapter.title.isBlank() ? chapter.title : "";
        } catch (RuntimeException | LinkageError unavailable) {
            return "";
        }
    }

    /** Every unread notice, newest first, reward problems on top. Completed quests are transient beams, not unread items. */
    private List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (NoticeFeed.Item item : feed) {
            if (item.kind() == NoticeFeed.Kind.QUEST) continue;
            out.add(feedEntry(item));
        }
        for (KnowledgeCard card : unread) out.add(cardEntry(card));
        out.sort((a, b) -> {
            boolean warnA = a.kind() == Kind.WARN, warnB = b.kind() == Kind.WARN;
            if (warnA != warnB) return warnA ? -1 : 1;
            return Long.compare(b.at(), a.at());
        });
        return out;
    }

    private Entry entry(String key) {
        if (key == null) return null;
        if (key.startsWith("c:")) {
            String id = key.substring(2);
            for (KnowledgeCard card : unread) if (card.id.equals(id)) return cardEntry(card);
            KnowledgeCard card = CardStore.get(id);
            return card == null ? null : cardEntry(card);
        }
        try {
            NoticeFeed.Item item = NoticeFeed.get(Long.parseLong(key.substring(2)));
            return item == null ? null : feedEntry(item);
        } catch (NumberFormatException bad) {
            return null;
        }
    }

    private boolean stillUnread(String key) {
        if (key.startsWith("c:")) {
            String id = key.substring(2);
            for (KnowledgeCard card : unread) if (card.id.equals(id)) return true;
            return false;
        }
        for (NoticeFeed.Item item : feed) if (key.equals("n:" + item.serial())) return true;
        return false;
    }

    private static boolean shows(Filter filter, Kind kind) {
        return switch (filter) {
            case ALL -> true;
            case CARD -> kind == Kind.CARD;
            case QUEST -> kind == Kind.QUEST || kind == Kind.WARN;
            case GOAL -> kind == Kind.GOAL;
        };
    }

    // ---- per tick and per frame ------------------------------------------------------------------

    /** Compatibility form: automatic placement, not editing. */
    void tick(Document document, String corner, boolean portraitShown, boolean quiet, boolean mouseMode, long now) {
        tick(document, corner, portraitShown, null, quiet, mouseMode, false, now);
    }

    /**
     * Updates the dock, the list and the queue.
     *
     * @param corner        the HUD corner class, e.g. {@code corner-bottom-right}, for automatic placement
     * @param portraitShown whether the corner portrait is on screen (the automatic dock then sits beside it)
     * @param anchor        the player's placement, or null for automatic
     * @param quiet         a page covers the HUD, a warning holds the subtitles, or the layout is being edited
     * @param mouseMode     the HUD mouse key is held: the list is open
     * @param editing       the layout editor is open: the dock shows even when empty, with its handle
     */
    void tick(Document document, String corner, boolean portraitShown, HudLayoutState.Anchor anchor,
              boolean quiet, boolean mouseMode, boolean editing, long now) {
        if (document == null || document.isDisposed()) return;
        for (CardStore.Change change : drainInbox()) {
            if (playing != null && playing.keys().contains("c:" + change.cardId())) defer(document);
            applyCard(waiting, change);
            unreadDirty = true;
        }
        for (Long serial : NoticeFeed.pollAnnouncements()) addWaiting("n:" + serial);
        long version = NoticeFeed.version();
        if (version != feedVersion) {
            feedVersion = version;
            feed = NoticeFeed.items();
            rowsSignature = null;
        }
        if (unreadDirty) {
            unreadDirty = false;
            unreadVersion++;
            try {
                unread = List.copyOf(CardStore.unreadCards());
            } catch (RuntimeException unavailable) {
                unread = List.of();
            }
        }
        if (needsCardRescan) {
            needsCardRescan = false;
            for (KnowledgeCard card : unread) addWaiting("c:" + card.id);
        }
        waiting.removeIf(key -> !stillUnread(key));
        if (playing != null && playing.keys().stream().anyMatch(key -> !stillUnread(key))) defer(document);
        waiting.removeIf(key -> !stillUnread(key));
        if (!NoticeFeed.animate()) {
            defer(document);
            waiting.clear();
            retireAllQuestFeedItems();
            feedVersion = NoticeFeed.version();
            feed = NoticeFeed.items();
        } else if (quiet) defer(document);

        syncBalanceOnTick(now);
        place(document, corner, portraitShown, anchor, editing);
        renderDock(document, editing);
        renderList(document, mouseMode && !editing);

        if (playing == null && !quiet && !editing && now >= nextStartAt) {
            Job job = nextJob(waiting);
            if (job != null) start(document, job, now);
        }
        frame(document, now);
    }


    /** Puts an interrupted toast back in the queue rather than consuming it behind a page. */
    private void defer(Document document) {
        if (playing == null) return;
        deferKeys(playing.keys(), waiting, this::stillUnread);
        playing = null;
        playingFirst = null;
        clearBeam(document);
        inline(AuiDom.byId(document, TOAST_ID), "display", "none");
    }

    static void deferKeys(List<String> keys, ArrayDeque<String> waiting, java.util.function.Predicate<String> unread) {
        List<String> reverse = new ArrayList<>(keys);
        java.util.Collections.reverse(reverse);
        for (String key : reverse) {
            if (unread.test(key) && !waiting.contains(key) && waiting.size() < MAX_PENDING) waiting.addFirst(key);
        }
    }

    /** Advances the notice beam and smooth points balance roll-up; cheap when idle. */
    void frame(Document document, long now) {
        if (document == null || document.isDisposed()) return;
        if (!needsFrame()) return;
        boolean hasStage = AuiDom.byId(document, NoticeBeam.STAGE_ID) != null;
        if (hasStage && beam.isActive()) {
            int landedBefore = beam.landedMask();
            beam.tickAt(document, phone, placement, now);
            boolean landedChanged = beam.landedMask() != landedBefore;
            if (holdingForQuestBeam && beam.hasLanded(Kind.QUEST)) {
                releaseHeldBalanceOnLanding(now);
                landedChanged = true;
            }
            if (landedChanged || !beam.isActive()) {
                renderDock(document, false);
            }
        }
        if (rollingBalance) {
            advanceBalanceRoll(document, now);
        }
        if (playing == null) return;
        boolean finished = hasStage
                ? (!beam.isActive() && now > playStart)
                : (now - playStart >= IN_MS + playHold + OUT_MS);
        if (finished) {
            List<String> doneKeys = playing.keys();
            inline(AuiDom.byId(document, TOAST_ID), "display", "none");
            playing = null;
            playingFirst = null;
            nextStartAt = now + GAP_MS;
            retireQuestFeedItems(doneKeys);
            feedVersion = NoticeFeed.version();
            feed = NoticeFeed.items();
            if (holdingForQuestBeam && !hasPendingQuestBeam()) {
                releaseHeldBalanceOnLanding(now);
            }
            renderDock(document, false);
        }
    }

    private boolean isQuestKey(String key) {
        if (key == null || !key.startsWith("n:")) return false;
        try {
            NoticeFeed.Item item = NoticeFeed.get(Long.parseLong(key.substring(2)));
            return item != null && item.kind() == NoticeFeed.Kind.QUEST;
        } catch (NumberFormatException bad) {
            return false;
        }
    }

    private boolean hasPendingQuestBeam() {
        if (playing != null && !beam.hasLanded(Kind.QUEST)) {
            for (String key : playing.keys()) if (isQuestKey(key)) return true;
        }
        for (String key : waiting) if (isQuestKey(key)) return true;
        return false;
    }

    private void retireQuestFeedItems(List<String> keys) {
        if (keys == null) return;
        for (String key : keys) {
            if (!key.startsWith("n:")) continue;
            try {
                long serial = Long.parseLong(key.substring(2));
                NoticeFeed.Item item = NoticeFeed.get(serial);
                if (item != null && item.kind() == NoticeFeed.Kind.QUEST) {
                    NoticeFeed.remove(serial);
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private void retireAllQuestFeedItems() {
        for (NoticeFeed.Item item : NoticeFeed.items()) {
            if (item.kind() == NoticeFeed.Kind.QUEST) {
                NoticeFeed.remove(item.serial());
            }
        }
    }

    private void syncBalanceOnTick(long now) {
        if (!ClientShop.available()) {
            shopInitialized = false;
            holdingForQuestBeam = false;
            rollingBalance = false;
            return;
        }
        long live = ClientShop.balance();
        boolean pendingQuest = hasPendingQuestBeam();
        if (!shopInitialized) {
            shopInitialized = true;
            long incAt = ClientShop.lastBalanceIncreaseAt();
            if (pendingQuest && incAt > 0L
                    && Math.abs(System.currentTimeMillis() - incAt) <= RECENT_BALANCE_WINDOW_MS
                    && ClientShop.previousBalance() < live) {
                settledBalance = ClientShop.previousBalance();
                displayedBalance = settledBalance;
                lastConsumedIncreaseAt = incAt;
            } else {
                settledBalance = live;
                displayedBalance = live;
            }
        }
        if (pendingQuest) {
            if (!holdingForQuestBeam) {
                long incAt = ClientShop.lastBalanceIncreaseAt();
                if (live == settledBalance && incAt > 0L && incAt != lastConsumedIncreaseAt
                        && Math.abs(System.currentTimeMillis() - incAt) <= RECENT_BALANCE_WINDOW_MS
                        && ClientShop.previousBalance() < live) {
                    settledBalance = ClientShop.previousBalance();
                    displayedBalance = settledBalance;
                    lastConsumedIncreaseAt = incAt;
                }
                holdingForQuestBeam = true;
                rollingBalance = false;
            }
            if (live < displayedBalance) {
                settledBalance = live;
                displayedBalance = live;
            }
        } else if (holdingForQuestBeam) {
            releaseHeldBalanceOnLanding(now);
        } else if (rollingBalance) {
            if (live != rollTo) {
                if (live > displayedBalance) startBalanceRoll(displayedBalance, live, now);
                else {
                    settledBalance = live;
                    displayedBalance = live;
                    rollingBalance = false;
                }
            }
        } else if (live != settledBalance) {
            if (live > settledBalance) {
                startBalanceRoll(settledBalance, live, now);
            } else {
                settledBalance = live;
                displayedBalance = live;
            }
        }
    }

    private void releaseHeldBalanceOnLanding(long now) {
        holdingForQuestBeam = false;
        if (!ClientShop.available()) return;
        long live = ClientShop.balance();
        if (live > displayedBalance) {
            startBalanceRoll(displayedBalance, live, now);
        } else {
            settledBalance = live;
            displayedBalance = live;
            rollingBalance = false;
        }
    }

    private void startBalanceRoll(long from, long to, long now) {
        rollFrom = from;
        rollTo = to;
        rollStartAt = now;
        rollingBalance = true;
        displayedBalance = from;
        lastBalanceRollRenderAt = Long.MIN_VALUE;
        lastRenderedBalance = Long.MIN_VALUE;
    }

    private void advanceBalanceRoll(Document document, long now) {
        if (!rollingBalance) return;
        long elapsed = Math.max(0L, now - rollStartAt);
        boolean done = elapsed >= BALANCE_ROLL_MS;
        if (!done && lastBalanceRollRenderAt != Long.MIN_VALUE
                && now >= lastBalanceRollRenderAt
                && now - lastBalanceRollRenderAt < NoticeBeam.FRAME_INTERVAL_MS) {
            return;
        }
        lastBalanceRollRenderAt = now;
        if (done) {
            displayedBalance = rollTo;
            settledBalance = rollTo;
            rollingBalance = false;
        } else {
            double k = ease(elapsed / (double) BALANCE_ROLL_MS);
            displayedBalance = rollFrom + Math.round((rollTo - rollFrom) * k);
        }
        if (done || displayedBalance != lastRenderedBalance) {
            lastRenderedBalance = displayedBalance;
            setText(document, POINTS_NUM_ID, Long.toString(displayedBalance));
        }
        HudPalette pal = HudPalette.current();
        inlinePaint(AuiDom.byId(document, POINTS_NUM_ID), "color",
                rollingBalance ? (pal.night ? "#7fd19b" : "#3E7A55") : (pal.night ? "#f2d16b" : "#9A6B12"));
    }

    private void start(Document document, Job job, long now) {
        if (placement == null) {
            deferKeys(job.keys(), waiting, this::stillUnread);
            return;
        }
        List<Entry> entries = new ArrayList<>();
        for (String key : job.keys()) {
            Entry entry = entry(key);
            if (entry != null) entries.add(entry);
        }
        if (entries.isEmpty()) return;
        Entry first = entries.get(0);
        boolean merged = entries.size() > 1;
        boolean big = !merged && first.big();

        playHold = merged ? HOLD_MS : first.kind() == Kind.WARN ? WARN_HOLD_MS : big ? LINE_HOLD_MS : HOLD_MS;
        playing = job;
        playingFirst = first;
        playStart = now;
        beam.start(document, entries, phone, placement, now);
        renderDock(document, false);
    }

    void clearBeam(Document document) {
        beam.clear(document);
    }

    private static String toastKind(Entry entry) {
        String key = switch (entry.kind()) {
            case CARD -> {
                if (Component.translatable("minesystem.hud.notice.state.cardMentioned").getString()
                        .equals(entry.stateTag())) {
                    yield "minesystem.hud.notice.toast.cardMentioned";
                }
                if (Component.translatable("minesystem.hud.notice.state.cardUpdated").getString()
                        .equals(entry.stateTag())) {
                    yield "minesystem.hud.notice.toast.cardUpdated";
                }
                yield entry.sub().equals(Component.translatable("minesystem.hud.notice.kind.cardUpdated").getString())
                        ? "minesystem.hud.notice.toast.cardUpdated" : "minesystem.hud.notice.toast.card";
            }
            case QUEST -> "minesystem.hud.notice.toast.quest";
            case GOAL -> entry.big() ? "minesystem.hud.notice.toast.goalLine" : "minesystem.hud.notice.toast.goal";
            case WARN -> "minesystem.hud.notice.toast.warn";
        };
        return Component.translatable(key).getString();
    }

    /** Up to three reward chips, the rest as "and N more". */
    private static void fillRewards(Document document, List<String> rewards) {
        Element box = AuiDom.byId(document, TOAST_REWARDS_ID);
        if (box == null) return;
        Document.runWithContext(document, () -> {
            box.setTextContent("");
            int shown = Math.min(3, rewards.size());
            for (int i = 0; i < shown; i++) {
                Element chip = AuiDom.create(document, "span", "notice-reward");
                chip.setTextContent(rewards.get(i));
                box.appendChild(chip);
            }
            if (rewards.size() > shown) {
                Element more = AuiDom.create(document, "span", "notice-reward");
                more.setTextContent(Component.translatable("minesystem.hud.notice.rewardsMore",
                        rewards.size() - shown).getString());
                box.appendChild(more);
            }
            AuiDom.childrenChanged(box);
        });
        inline(box, "display", rewards.isEmpty() ? "none" : "flex");
    }

    // ---- dock and list ---------------------------------------------------------------------------

    /** Places the dock: the player's anchor, or beside the portrait / in the HUD corner. */
    private void place(Document document, String corner, boolean portraitShown, HudLayoutState.Anchor anchor,
                       boolean editing) {
        Element dock = AuiDom.byId(document, DOCK_ID);
        if (dock == null) return;
        double vw = viewport(document, true), vh = viewport(document, false);
        if (phone != null) {
            placement = inPhone(dock, phone);
            return;
        }
        double font = FONT_PX * (anchor == null ? 1.0 : anchor.scale());
        inline(dock, "font-size", fmt(font) + "px");
        Element.DOMRect box = dock.getBoundingClientRect();
        double width = box != null && box.width > 0 ? box.width : 6.0 * font;
        double height = box != null && box.height > 0 ? box.height : 2.0 * font;
        if (anchor != null && vw > 0 && vh > 0) {
            placement = anchored(anchor, width, height, vw, vh);
            inline(dock, "left", fmt(placement.left()) + "px");
            inline(dock, "top", fmt(placement.top()) + "px");
            inline(dock, "right", "auto");
            inline(dock, "bottom", "auto");
            return;
        }
        boolean right = corner == null || corner.endsWith("right");
        boolean bottom = corner == null || corner.contains("bottom");
        double across = EDGE_PX, along = EDGE_PX;
        Element frame = portraitShown ? AuiDom.byId(document, "frame") : null;
        Element.DOMRect frameBox = frame == null ? null : frame.getBoundingClientRect();
        if (frameBox != null && frameBox.width > 0 && frameBox.height > 0 && vw > 0 && vh > 0) {
            across = right ? vw - frameBox.left + GAP_PX : frameBox.left + frameBox.width + GAP_PX;
            along = bottom ? vh - (frameBox.top + frameBox.height) : frameBox.top;
        }
        double left = right ? vw - across - width : across;
        double top = bottom ? vh - along - height : along;
        inline(dock, "left", fmt(left) + "px");
        inline(dock, "top", fmt(top) + "px");
        inline(dock, "right", "auto");
        inline(dock, "bottom", "auto");
        placement = new Placement(left, top, width, height, !bottom, right ? 1 : -1, font);
    }

    /**
     * The chips are laid out by the phone; only the box the toast flies back into is measured. With the phone
     * hidden, that box is a sliver on its bottom line, so the toast shrinks into the corner it would sit in.
     */
    static Placement inPhone(Element dock, Phone phone) {
        if (phone.shown()) {
            Element.DOMRect box = dock == null ? null : dock.getBoundingClientRect();
            if (box != null && box.width > 0 && box.height > 0)
                return new Placement(box.left, box.top, box.width, box.height, false, phone.align(), FONT_PX);
            return new Placement(phone.left() + PHONE_INSET_PX, phone.top() + phone.height() - 3.0 * FONT_PX,
                    4.0 * FONT_PX, 1.9 * FONT_PX, false, phone.align(), FONT_PX);
        }
        return new Placement(phone.left(), phone.top() - 2.0, phone.width(), 2.0, false, phone.align(), FONT_PX);
    }

    /** The banner's box: {left, top or bottom, width}; {@code [3]} is 1 when it is placed by its top. */
    static double[] bannerBox(Phone phone, double vh) {
        if (phone.shown()) {
            double width = Math.max(10.0 * FONT_PX, phone.width() - 2.0 * PHONE_INSET_PX);
            return new double[]{phone.left() + (phone.width() - width) / 2.0, phone.top() + PHONE_HEAD_PX, width, 1.0};
        }
        return new double[]{phone.left(), Math.max(0.0, vh - phone.top() + GAP_PX), phone.width(), 0.0};
    }

    /** Opus §3.1 Command Deck geometry: {W_D, H_D, G, X0, Y0, L, C, R, kB}. */
    static double[] deckBox(double vw, double vh) {
        double wd = vw > 0 && vw < 854.0 ? Math.max(100.0, vw - 16.0) : Math.max(760.0, Math.min(1720.0, Math.round(0.89 * vw)));
        double hd = vh > 0 && vh < 475.0 ? Math.max(100.0, vh - 16.0) : Math.max(380.0, Math.min(880.0, Math.round(0.80 * vh)));
        double g = Math.max(10.0, Math.min(18.0, Math.round(0.0117 * vw)));
        double x0 = Math.round((vw - wd) / 2.0);
        double y0 = Math.round((vh - hd) / 2.0);
        double u = wd - 2.0 * g;
        double l = Math.round(0.31 * u);
        double c = Math.round(0.36 * u);
        double r = u - l - c;
        double kb = Math.max(0.85, Math.min(1.25, Math.min(vw / 1280.0, vh / 720.0)));
        return new double[]{wd, hd, g, x0, y0, l, c, r, kb};
    }

    /** The list's box beside a raised phone (or above the hidden phone's corner): {left, bottom, font[, top, width, height]}. */
    static double[] listBox(Phone phone, double vw, double vh) {
        double edge = Math.min(EDGE_PX, Math.max(0.0, vw / 2.0));
        if (phone.raised() && vw > 0 && vh > 0) {
            double[] deck = deckBox(vw, vh);
            double x0 = deck[3], y0 = deck[4], l = deck[5], hd = deck[1], kb = deck[8];
            double bottom = Math.max(0.0, vh - (y0 + hd));
            return new double[]{x0, bottom, FONT_PX * kb, y0, l, hd};
        }
        if (phone.shown()) {
            boolean right = phone.align() >= 0;
            double nominalFont = FONT_PX * (phone.raised() ? RAISED_LIST_SCALE : 1.0);
            double bottom = Math.max(edge, vh - (phone.top() + phone.height()));
            double sideSpace = right ? phone.left() - edge - 10.0
                    : vw - edge - (phone.left() + phone.width() + 10.0);
            double maxWidth = Math.max(0.0, Math.min(vw - 2.0 * edge, sideSpace));
            double verticalSpace = Math.max(0.0, vh - bottom - edge);
            double font = Math.min(nominalFont,
                    Math.min(maxWidth / LIST_WIDTH_EM, verticalSpace / LIST_HEIGHT_EM));
            double width = LIST_WIDTH_EM * font;
            double left = right ? phone.left() - width - 10.0 : phone.left() + phone.width() + 10.0;
            left = Math.max(edge, Math.min(Math.max(edge, vw - width - edge), left));
            return new double[]{left, bottom, font};
        }
        double bottom = Math.max(0.0, vh - phone.top() + 4.0);
        double maxWidth = Math.max(0.0, vw - 2.0 * edge);
        double verticalSpace = Math.max(0.0, vh - bottom - edge);
        double font = Math.min(FONT_PX,
                Math.min(maxWidth / LIST_WIDTH_EM, verticalSpace / LIST_HEIGHT_EM));
        double width = LIST_WIDTH_EM * font;
        double left = phone.align() >= 0 ? phone.left() + phone.width() - width : phone.left();
        left = Math.max(edge, Math.min(Math.max(edge, vw - width - edge), left));
        return new double[]{left, bottom, font};
    }

    private void renderDock(Document document, boolean editing) {
        Element dock = AuiDom.byId(document, DOCK_ID);
        if (dock == null) return;
        boolean deckMode = phone != null && phone.raised();
        boolean phoneShown = phone != null && phone.shown();
        boolean showPoints = ClientShop.available() && !editing;
        HudPalette pal = HudPalette.current();
        long ageBucket = System.currentTimeMillis() / 60_000L;
        String dockSig = feedVersion + "|" + unreadVersion + "|" + unread.size()
                + "|" + (playing == null ? "" : playing.keys())
                + "|" + beam.isActive() + ":" + beam.landedMask()
                + "|" + showPoints + ":" + displayedBalance + ":" + rollingBalance
                + "|" + deckMode + ":" + editing + ":" + phoneShown + ":" + (phone == null)
                + "|" + pal.night + "|" + ageBucket;
        if (document == lastDockDoc && dockSig.equals(lastDockSignature)) return;
        lastDockDoc = document;
        lastDockSignature = dockSig;

        Map<Kind, Integer> inFlight = new LinkedHashMap<>();
        if (playing != null) for (String key : playing.keys()) {
            Entry entry = entry(key);
            if (entry != null) inFlight.merge(entry.kind(), 1, Integer::sum);
        }
        int[] unreadByKind = new int[Kind.values().length];
        unreadByKind[Kind.CARD.ordinal()] = unread.size();
        for (NoticeFeed.Item item : feed) {
            if (item.kind() == NoticeFeed.Kind.QUEST) continue;
            Kind kind = switch (item.kind()) {
                case GOAL -> Kind.GOAL;
                case WARN -> Kind.WARN;
                case QUEST -> Kind.QUEST;
            };
            unreadByKind[kind.ordinal()]++;
        }
        int total = 0;
        for (Kind kind : Kind.values()) {
            int n = kind == Kind.QUEST ? 0 : unreadByKind[kind.ordinal()];
            total += n;
            Element countElement = AuiDom.byId(document, kind.countId());
            inline(countElement, "display", n > 0 ? "flex" : "none");
            if (n > 0) {
                int flight = inFlight.getOrDefault(kind, 0);
                int shownCount = beam.isActive() && flight > 0
                        ? count(n, flight, beam.hasLanded(kind))
                        : n;
                setText(document, kind.numberId(), Integer.toString(shownCount));
                setText(document, kind.capLabelId(), Component.translatable(kind.capKey).getString());
                inline(countElement, "height", deckMode ? "22px" : "16px");
                inline(countElement, "padding", deckMode ? "0 8px" : "0 6px 0 5px");
                inline(countElement, "margin-right", deckMode ? "6px" : "4px");
            }
        }
        Element pointsEl = AuiDom.byId(document, POINTS_ID);
        inline(pointsEl, "display", showPoints ? "flex" : "none");
        if (showPoints) {
            String label = Component.translatable("minesystem.hud.notice.pointsLabel").getString();
            setText(document, POINTS_LABEL_ID, label);
            setText(document, POINTS_NUM_ID, Long.toString(displayedBalance));
            inline(pointsEl, "height", deckMode ? "22px" : "16px");
            inline(pointsEl, "padding", deckMode ? "0 8px" : "0 6px 0 5px");
            inline(pointsEl, "margin-right", deckMode ? "6px" : "4px");
            inlinePaint(pointsEl, "background", pal.night ? "rgba(242,209,107,0.14)" : "rgba(154,107,18,0.12)");
            inline(pointsEl, "border", pal.night ? "1px solid rgba(242,209,107,0.44)" : "1px solid rgba(154,107,18,0.38)");
            inline(pointsEl, "border-radius", "999px");
            inlinePaint(AuiDom.byId(document, POINTS_DOT_ID), "background", pal.night ? "#f2d16b" : "#9A6B12");
            inlinePaint(AuiDom.byId(document, POINTS_LABEL_ID), "color", pal.inkSoft);
            inlinePaint(AuiDom.byId(document, POINTS_NUM_ID), "color",
                    rollingBalance ? (pal.night ? "#7fd19b" : "#3E7A55") : (pal.night ? "#f2d16b" : "#9A6B12"));
        }
        Element idle = AuiDom.byId(document, DOCK_IDLE_ID);
        boolean showIdle = total == 0 && !showPoints && !editing && phoneShown;
        inline(idle, "display", showIdle ? "block" : "none");
        if (showIdle) setText(document, DOCK_IDLE_ID, Component.translatable("minesystem.hud.notice.dockIdle").getString());

        renderLatestPreview(document, total, deckMode);

        Element label = AuiDom.byId(document, LABEL_ID);
        boolean placeholder = total == 0 && !showPoints && editing;
        inline(label, "display", placeholder ? "block" : "none");
        if (placeholder) setText(document, LABEL_ID, Component.translatable("minesystem.hud.notice.dockLabel").getString());
        boolean movable = editing && phone == null;
        inline(AuiDom.byId(document, HANDLE_ID), "display", movable ? "block" : "none");
        inlinePaint(dock, "box-shadow", movable ? "0 0 0 2px #e8b65a" : "none");
        inline(dock, "display", total > 0 || showPoints || editing || showIdle ? "flex" : "none");
    }

    private void renderLatestPreview(Document document, int total, boolean deckMode) {
        Element preview = AuiDom.byId(document, LATEST_PREVIEW_ID);
        if (preview == null) return;
        if (total <= 0 || deckMode) {
            inline(preview, "display", "none");
            return;
        }
        List<Entry> all = entries();
        if (all.isEmpty()) {
            inline(preview, "display", "none");
            return;
        }
        Entry latest = all.get(0);
        Kind kind = latest.kind();
        HudPalette pal = HudPalette.current();
        inline(preview, "display", "flex");
        inline(preview, "background", pal.glass2);
        inline(preview, "border", "1px solid " + pal.hairSoft);
        inline(preview, "border-left", "2px solid " + kind.colour(pal.night));
        inline(preview, "border-radius", "0 8px 8px 0");
        Element pip = AuiDom.byId(document, "noticeLatestPip");
        if (pip != null) {
            boolean goal = kind == Kind.GOAL;
            inline(pip, "width", goal ? "5px" : "6px");
            inline(pip, "height", goal ? "5px" : "6px");
            inline(pip, "background", kind.colour(pal.night));
            inline(pip, "border-radius", kind == Kind.QUEST ? "3px" : goal ? "0" : "1px");
            inline(pip, "transform", goal ? "rotate(45deg)" : "none");
        }
        Element tag = AuiDom.byId(document, "noticeLatestTag");
        if (tag != null) {
            String badge = latest.stateTag() != null && !latest.stateTag().isBlank()
                    ? latest.stateTag() : Component.translatable(kind.catKey).getString();
            setText(document, "noticeLatestTag", badge);
            inline(tag, "color", kind.colour(pal.night));
        }
        setText(document, "noticeLatestTitle", latest.title());
        inline(AuiDom.byId(document, "noticeLatestTitle"), "color", pal.ink);
        setText(document, "noticeLatestAge", ago(System.currentTimeMillis(), latest.at()));
        inline(AuiDom.byId(document, "noticeLatestAge"), "color", pal.inkSoft);
        Element hintEl = AuiDom.byId(document, "noticeLatestHint");
        if (hintEl != null) {
            String hint = latest.guideHint() == null ? "" : latest.guideHint();
            setText(document, "noticeLatestHint", hint);
            inline(hintEl, "display", hint.isBlank() ? "none" : "block");
            inline(hintEl, "color", pal.inkSoft);
        }
    }

    /** Immediately renders the compact corner-beside notice popup (used by Quick Chat toggle/close). */
    void renderCompactPopup(Document document, Phone phone, boolean open) {
        if (document == null || document.isDisposed()) return;
        this.phone = phone;
        renderList(document, open);
    }

    private void renderList(Document document, boolean open) {
        Element list = AuiDom.byId(document, LIST_ID);
        if (list == null) return;
        if (!open || placement == null) {
            if (listVisible || !"none".equals(list.getInlineStylePropertyValue("display"))) {
                inline(list, "display", "none");
            }
            listVisible = false;
            if (!open) filter = Filter.ALL;
            return;
        }
        listVisible = true;
        List<Entry> all = entries();
        boolean raised = phone != null && phone.raised();
        double font = placement.font();
        double width = LIST_WIDTH_EM * font;
        double vw = viewport(document, true), vh = viewport(document, false);
        boolean narrowWing = false;
        int maxVisible = LIST_ROWS;
        if (raised && vw > 0 && vh > 0) {
            double[] deck = deckBox(vw, vh);
            double hd = deck[1], x0 = deck[3], y0 = deck[4], l = deck[5], kb = deck[8];
            narrowWing = l < 280.0;
            inline(list, "font-size", fmt(FONT_PX * kb) + "px");
            inline(list, "width", fmt(l) + "px");
            inline(list, "height", fmt(hd) + "px");
            inline(list, "left", fmt(x0) + "px");
            inline(list, "top", fmt(y0) + "px");
            inline(list, "right", "auto");
            inline(list, "bottom", "auto");
            inline(list, "padding", narrowWing ? "10px" : "12px");
            Element edge = AuiDom.byId(document, LEFT_WING_EDGE_ID);
            inline(edge, "display", "block");
            inline(edge, "margin", narrowWing ? "-10px -10px 9px" : "-12px -12px 11px");
            Element badge = AuiDom.byId(document, LIST_BADGE_ID);
            inline(badge, "display", all.isEmpty() ? "none" : "flex");
            if (!all.isEmpty()) setText(document, LIST_BADGE_ID, Integer.toString(all.size()));
            inline(AuiDom.byId(document, LIST_CLOSE_ID), "display", "flex");
            setText(document, LIST_TITLE_ID, Component.translatable("minesystem.hud.notice.deckListTitle").getString());
            double availH = Math.max(60.0, hd - 130.0);
            double rowH = narrowWing ? 48.0 : 62.0;
            maxVisible = Math.max(1, Math.min(LIST_ROWS, (int) Math.floor((availH + 6.0) / (rowH + 6.0))));
        } else {
            inline(AuiDom.byId(document, LEFT_WING_EDGE_ID), "display", "none");
            inline(AuiDom.byId(document, LIST_BADGE_ID), "display", "none");
            inline(AuiDom.byId(document, LIST_CLOSE_ID), "display", "flex");
            inline(list, "height", "auto");
            inline(list, "padding", "0.55em");
            if (phone != null) {
                double[] box = listBox(phone, vw, vh);
                font = box[2];
                width = LIST_WIDTH_EM * font;
                inline(list, "font-size", fmt(font) + "px");
                inline(list, "width", fmt(width) + "px");
                inline(list, "left", fmt(box[0]) + "px");
                inline(list, "right", "auto");
                inline(list, "bottom", fmt(box[1]) + "px");
                inline(list, "top", "auto");
            } else {
                inline(list, "font-size", fmt(font) + "px");
                inline(list, "width", fmt(width) + "px");
                inline(list, "left", fmt(popupLeft(placement, width, vw)) + "px");
                inline(list, "right", "auto");
                if (placement.openBelow()) {
                    inline(list, "top", fmt(placement.top() + placement.height() + 4.0) + "px");
                    inline(list, "bottom", "auto");
                } else {
                    inline(list, "bottom", fmt(Math.max(0.0, vh - placement.top() + 4.0)) + "px");
                    inline(list, "top", "auto");
                }
            }
            setText(document, LIST_TITLE_ID, Component.translatable("minesystem.hud.notice.listTitle", all.size()).getString());
        }

        List<Entry> shown = new ArrayList<>();
        int[] filterCounts = new int[Filter.values().length];
        for (Entry entry : all) {
            for (Filter f : Filter.values()) {
                if (shows(f, entry.kind())) filterCounts[f.ordinal()]++;
            }
            if (shows(filter, entry.kind())) shown.add(entry);
        }
        for (Filter f : Filter.values()) {
            applyTabStyles(document, f, f == filter, f.name().equals(hoveredTabFilter()), filterCounts[f.ordinal()]);
        }

        int hidden = Math.max(0, shown.size() - maxVisible);
        HudPalette pal = HudPalette.current();
        applyTheme(document, pal);
        if (raised) {
            setText(document, MORE_ID, hidden > 0
                    ? Component.translatable("minesystem.hud.notice.more", hidden).getString()
                    : Component.translatable("minesystem.hud.notice.totalUnread", shown.size()).getString());
            boolean clearable = filter == Filter.CARD ? !unread.isEmpty() : hasUnreadFeed();
            setText(document, CLEAR_ID, Component.translatable(filter == Filter.CARD
                    ? "minesystem.hud.notice.toCards" : "minesystem.hud.notice.clearAll").getString());
            Element clearEl = AuiDom.byId(document, CLEAR_ID);
            if (clearEl != null) clearEl.setAttribute("data-disabled", clearable ? "0" : "1");
            boolean clearHovered = CLEAR_ID.equals(hoveredId);
            inline(clearEl, "display", "flex");
            inline(clearEl, "opacity", "1");
            inline(clearEl, "background", clearHovered && clearable ? pal.warnHoverBg : "transparent");
            inline(clearEl, "color", clearHovered && clearable ? pal.oxblood : (clearable ? pal.inkSoft : pal.inkFaint));
            inline(clearEl, "border", clearHovered && clearable ? pal.warnHoverBorder : "1px solid " + pal.hairSoft);
            inline(clearEl, "border-radius", "7px");
        } else {
            setText(document, MORE_ID, shown.isEmpty()
                    ? Component.translatable("minesystem.hud.notice.emptyFilter").getString()
                    : hidden > 0 ? Component.translatable("minesystem.hud.notice.more", hidden).getString()
                    : Component.translatable("minesystem.hud.notice.count", shown.size()).getString());
            setText(document, CLEAR_ID, Component.translatable(filter == Filter.CARD
                    ? "minesystem.hud.notice.toCards" : "minesystem.hud.notice.clear").getString());
            boolean clearable = filter == Filter.CARD ? !unread.isEmpty() : hasUnreadFeed();
            Element clearEl = AuiDom.byId(document, CLEAR_ID);
            if (clearEl != null) clearEl.setAttribute("data-disabled", clearable ? "0" : "1");
            boolean clearHovered = CLEAR_ID.equals(hoveredId);
            inline(clearEl, "display", clearable ? "flex" : "none");
            inline(clearEl, "opacity", "1");
            inline(clearEl, "background", clearHovered && clearable ? pal.warnHoverBg : "transparent");
            inline(clearEl, "color", clearHovered && clearable ? pal.oxblood : pal.inkSoft);
            inline(clearEl, "border", clearHovered && clearable ? pal.warnHoverBorder : "1px solid " + pal.hairSoft);
        }

        List<Entry> rows = shown.subList(0, Math.min(maxVisible, shown.size()));
        long now = System.currentTimeMillis();
        StringBuilder signature = new StringBuilder(filter.name()).append('#').append(raised).append('#')
                .append(pal.night ? 'D' : 'L').append('#')
                .append(narrowWing).append('#').append(maxVisible).append('#').append(now / 60_000L).append('#');
        for (Entry entry : rows) signature.append(entry.key()).append('|').append(entry.title()).append('|')
                .append(entry.sub()).append('|').append(entry.rewards()).append(';');
        Element rowsBox = AuiDom.byId(document, ROWS_ID);
        boolean hasStaticPool = AuiDom.byId(document, ROW_PREFIX + "0") != null;
        if (hasStaticPool) {
            Element emptyEl = AuiDom.byId(document, EMPTY_ID);
            if (rows.isEmpty()) {
                for (int i = 0; i < LIST_ROWS; i++) inline(AuiDom.byId(document, ROW_PREFIX + i), "display", "none");
                inline(emptyEl, "display", "flex");
                setText(document, EMPTY_TITLE_ID, Component.translatable(all.isEmpty()
                        ? "minesystem.hud.notice.emptyTitle" : "minesystem.hud.notice.emptyFilterTitle").getString());
                setText(document, EMPTY_SUB_ID, Component.translatable("minesystem.hud.notice.emptySub").getString());
            } else {
                inline(emptyEl, "display", "none");
                if (!signature.toString().equals(rowsSignature)) {
                    rowsSignature = signature.toString();
                    for (int i = 0; i < LIST_ROWS; i++) {
                        Element row = AuiDom.byId(document, ROW_PREFIX + i);
                        if (i < rows.size()) {
                            populateStaticRow(document, row, rows.get(i), i, now, narrowWing);
                        } else {
                            inline(row, "display", "none");
                        }
                    }
                }
            }
        } else if (rowsBox != null && !signature.toString().equals(rowsSignature)) {
            rowsSignature = signature.toString();
            Document.runWithContext(document, () -> {
                rowsBox.setTextContent("");
                for (int i = 0; i < rows.size(); i++) rowsBox.appendChild(listRow(document, rows.get(i), i, now));
                AuiDom.childrenChanged(rowsBox);
            });
        }
        inline(list, "opacity", "1");
        inline(list, "transform", "none");
        inline(list, "display", "flex");
    }

    private String hoveredTabFilter() {
        if (hoveredId == null || !hoveredId.startsWith("noticeTab")) return "";
        return hoveredId.substring("noticeTab".length()).toUpperCase(Locale.ROOT);
    }

    private static void applyTabStyles(Document document, Filter f, boolean active, boolean hovered, int count) {
        String id = tabId(f);
        Element tab = AuiDom.byId(document, id);
        if (tab == null) return;
        String suffix = switch (f) {
            case ALL -> "All";
            case CARD -> "Card";
            case QUEST -> "Quest";
            case GOAL -> "Goal";
        };
        Element labelEl = AuiDom.byId(document, "noticeTabLabel" + suffix);
        String labelText = Component.translatable("minesystem.hud.notice.tab."
                + f.name().toLowerCase(Locale.ROOT)).getString();
        if (labelEl != null) {
            HudPalette pal = HudPalette.current();
            setText(document, "noticeTabLabel" + suffix, labelText);
            if (count >= 0) setText(document, "noticeTabNum" + suffix, Integer.toString(count));
            Element numEl = AuiDom.byId(document, "noticeTabNum" + suffix);
            inline(tab, "border-radius", "999px");
            if (active) {
                inline(tab, "background", pal.amberWashHot);
                inline(tab, "border", "1px solid " + pal.hairHot);
                inline(tab, "color", pal.amberAccentText);
                inline(tab, "font-weight", "bold");
                inline(tab, "box-shadow", "none");
                inline(numEl, "background", pal.track);
                inline(numEl, "color", pal.amberAccentText);
            } else {
                inline(tab, "background", hovered ? pal.amberWash : "transparent");
                inline(tab, "border", hovered ? "1px solid " + pal.hairSoft : "1px solid transparent");
                inline(tab, "color", hovered ? pal.ink : pal.inkSoft);
                inline(tab, "font-weight", "normal");
                inline(tab, "box-shadow", "none");
                inline(numEl, "background", pal.track);
                inline(numEl, "color", pal.inkSoft);
            }
        } else {
            HudPalette pal = HudPalette.current();
            setText(document, id, labelText);
            inline(tab, "background", active ? pal.amberWashHot : "transparent");
            inline(tab, "color", active ? pal.amberAccentText : pal.inkSoft);
        }
    }

    private void populateStaticRow(Document document, Element row, Entry entry, int index, long now, boolean narrow) {
        if (row == null) return;
        Kind kind = entry.kind();
        row.setAttribute("data-action", entry.action());
        row.setAttribute("data-kind", kind.name());
        boolean hovered = (ROW_PREFIX + index).equals(hoveredId);
        boolean pressed = (ROW_PREFIX + index).equals(pressedId);
        HudPalette pal = HudPalette.current();
        inline(row, "display", "flex");
        inline(row, "height", narrow ? "48px" : "62px");
        inline(row, "background", hovered ? pal.amberWash : "transparent");
        inline(row, "border", hovered ? "1px solid " + pal.hairSoft : "1px solid transparent");
        inline(row, "border-bottom", hovered ? "1px solid " + pal.hairSoft : "1px solid " + pal.hairSoft);
        inline(row, "border-left", "2px solid " + (hovered ? pal.amber : kind.colour(pal.night)));
        inline(row, "border-radius", hovered ? "6px" : "0px");
        inline(row, "transform", hovered ? (pressed ? "translateX(2px) scale(0.975)" : "translateX(2px)") : (pressed ? "scale(0.975)" : "none"));

        Element ico = AuiDom.byId(document, "noticeIco" + index);
        if (ico != null) {
            inline(ico, "background", "rgba(" + kind.rgb(pal.night) + ",0.16)");
            inline(ico, "border", "1px solid rgba(" + kind.rgb(pal.night) + ",0.50)");
            inline(ico, "width", narrow ? "22px" : "26px");
            inline(ico, "height", narrow ? "22px" : "26px");
        }
        boolean useItemIcon = kind == Kind.CARD && !entry.icon().isBlank();
        inline(AuiDom.byId(document, "noticeSvgCard" + index), "display", !useItemIcon && kind == Kind.CARD ? "block" : "none");
        inline(AuiDom.byId(document, "noticeSvgQuest" + index), "display", kind == Kind.QUEST ? "block" : "none");
        inline(AuiDom.byId(document, "noticeSvgGoal" + index), "display", kind == Kind.GOAL ? "block" : "none");
        inline(AuiDom.byId(document, "noticeSvgWarn" + index), "display", kind == Kind.WARN ? "block" : "none");
        Element itemIcon = AuiDom.byId(document, "noticeItemIcon" + index);
        if (itemIcon != null) {
            if (useItemIcon) {
                itemIcon.setAttribute("src", entry.icon());
                inline(itemIcon, "display", "block");
            } else {
                inline(itemIcon, "display", "none");
            }
        }

        String titleText = kind == Kind.WARN
                ? Component.translatable("minesystem.hud.notice.warnRow", entry.title()).getString()
                : entry.title();
        setText(document, "noticeTitle" + index, titleText);
        inline(AuiDom.byId(document, "noticeTitle" + index), "color", pal.ink);
        String subText = entry.sub().isBlank() ? toastKind(entry) : entry.sub();
        setText(document, "noticeSub" + index, subText);
        inline(AuiDom.byId(document, "noticeSub" + index), "color", pal.inkSoft);

        Element chips = AuiDom.byId(document, "noticeChips" + index);
        if (narrow) {
            inline(chips, "display", "none");
        } else {
            inline(chips, "display", "flex");
            Element catTag = AuiDom.byId(document, "noticeCatTag" + index);
            setText(document, "noticeCatTag" + index, Component.translatable(kind.catKey).getString());
            inline(catTag, "color", kind.colour(pal.night));
            inline(catTag, "background", "rgba(" + kind.rgb(pal.night) + ",0.12)");

            List<String> rws = entry.rewards();
            for (int r = 0; r < 2; r++) {
                Element rwEl = AuiDom.byId(document, "noticeRw" + r + "_" + index);
                if (r < rws.size()) {
                    setText(document, "noticeRw" + r + "_" + index, rws.get(r));
                    inline(rwEl, "display", "flex");
                    inline(rwEl, "color", pal.rwText);
                    inline(rwEl, "background", pal.rwBg);
                    inline(rwEl, "border", pal.rwBorder);
                } else {
                    inline(rwEl, "display", "none");
                }
            }
            Element rwMore = AuiDom.byId(document, "noticeRwMore_" + index);
            if (rws.size() > 2) {
                setText(document, "noticeRwMore_" + index, "+" + (rws.size() - 2));
                inline(rwMore, "display", "flex");
                inline(rwMore, "color", pal.rwText);
                inline(rwMore, "background", pal.rwBg);
                inline(rwMore, "border", pal.rwBorder);
            } else {
                inline(rwMore, "display", "none");
            }
        }

        Element dot = AuiDom.byId(document, "noticeUnreadDot" + index);
        inline(dot, "display", "block");
        inline(dot, "background", kind.colour(pal.night));
        setText(document, "noticeAge" + index, ago(now, entry.at()));
        inline(AuiDom.byId(document, "noticeAge" + index), "color", pal.inkSoft);
        inline(AuiDom.byId(document, "noticeChev" + index), "stroke", hovered ? pal.amber : pal.inkFaint);
    }

    /** Animates the Left Wing in Beat 3 (Right -> Left on open, Left -> Right on retract) and swaps State A preview visibility. */
    void applyPickup(Document document, double p, boolean goingDown) {
        applyPickupWave(document, HudAvatar.waveProgress(p, goingDown), goingDown);
    }

    void applyPickupWave(Document document, double u, boolean goingDown) {
        if (document == null || document.isDisposed()) return;
        double wL = clamp01((u - 0.42) / 0.58);
        double eL = HudAvatar.easeWave(wL, goingDown);
        Element list = AuiDom.byId(document, LIST_ID);
        if (list != null) {
            if (wL <= 0.0) {
                inline(list, "display", "none");
            } else {
                inline(list, "display", "flex");
                inline(list, "opacity", "1");
                inline(list, "transform", wL >= 1.0 ? "none" : String.format(Locale.ROOT,
                        "translateX(%.1fpx) scale(%.3f)", 150.0 * (1.0 - eL), 0.95 + 0.05 * eL));
            }
        }
        if (u >= 0.5) {
            inline(AuiDom.byId(document, LATEST_PREVIEW_ID), "display", "none");
        }
    }

    void applyTheme(Document document, HudPalette pal) {
        if (document == null || document.isDisposed() || pal == null) return;
        Element dock = AuiDom.byId(document, DOCK_ID);
        if (dock != null) {
            inline(dock, "color", pal.ink);
            Element bell = dock.querySelector(".notice-bell");
            if (bell != null) inline(bell, "background", pal.amberDeep);
        }
        inline(AuiDom.byId(document, LABEL_ID), "color", pal.inkSoft);
        inline(AuiDom.byId(document, DOCK_IDLE_ID), "color", pal.inkFaint);
        for (Kind k : Kind.values()) {
            inline(AuiDom.byId(document, k.capLabelId()), "color", pal.inkSoft);
            inline(AuiDom.byId(document, k.numberId()), "color", k.colour(pal.night));
            Element chip = AuiDom.byId(document, k.countId());
            if (chip != null) {
                inline(chip, "background", "rgba(" + k.rgb(pal.night) + ",0.12)");
                inline(chip, "border", "1px solid rgba(" + k.rgb(pal.night) + ",0.40)");
                inline(chip, "border-radius", "999px");
            }
        }
        Element pointsChip = AuiDom.byId(document, POINTS_ID);
        if (pointsChip != null) {
            inline(pointsChip, "background", pal.night ? "rgba(242,209,107,0.14)" : "rgba(154,107,18,0.12)");
            inline(pointsChip, "border", pal.night ? "1px solid rgba(242,209,107,0.44)" : "1px solid rgba(154,107,18,0.38)");
            inline(pointsChip, "border-radius", "999px");
        }
        inline(AuiDom.byId(document, POINTS_DOT_ID), "background", pal.night ? "#f2d16b" : "#9A6B12");
        inline(AuiDom.byId(document, POINTS_LABEL_ID), "color", pal.inkSoft);
        inline(AuiDom.byId(document, POINTS_NUM_ID), "color",
                rollingBalance ? (pal.night ? "#7fd19b" : "#3E7A55") : (pal.night ? "#f2d16b" : "#9A6B12"));
        Element preview = AuiDom.byId(document, LATEST_PREVIEW_ID);
        if (preview != null) {
            inline(preview, "background", pal.glass2);
            inline(preview, "border", "1px solid " + pal.hairSoft);
            inline(preview, "border-left", "2px solid " + pal.amber);
        }
        inline(AuiDom.byId(document, "noticeLatestTitle"), "color", pal.ink);
        inline(AuiDom.byId(document, "noticeLatestAge"), "color", pal.inkSoft);
        inline(AuiDom.byId(document, "noticeLatestHint"), "color", pal.inkSoft);

        Element list = AuiDom.byId(document, LIST_ID);
        if (list != null) {
            inline(list, "background", pal.glass);
            inline(list, "border", pal.hair);
            inline(list, "box-shadow", pal.shWing);
            inline(list, "color", pal.ink);
            inline(list, "border-radius", "14px");
        }
        inline(AuiDom.byId(document, LEFT_WING_EDGE_ID), "background", pal.topEdge);
        inline(AuiDom.byId(document, "noticeListHead"), "border-bottom", "1px solid " + pal.hairSoft);
        inline(AuiDom.byId(document, LIST_TITLE_ID), "color", pal.ink);
        inline(AuiDom.byId(document, LIST_CLOSE_ID), "color", pal.inkSoft);
        Element badge = AuiDom.byId(document, LIST_BADGE_ID);
        if (badge != null) {
            inline(badge, "background", pal.amberWash);
            inline(badge, "color", pal.amberAccentText);
        }
        Element foot = AuiDom.byId(document, "noticeListFoot");
        if (foot != null) {
            inline(foot, "border-top", "1px solid " + pal.hairSoft);
            inline(foot, "color", pal.inkSoft);
        }
        Element clearEl = AuiDom.byId(document, CLEAR_ID);
        if (clearEl != null) {
            inline(clearEl, "color", pal.amberAccentText);
            inline(clearEl, "border", "1px solid " + pal.hairSoft);
        }
        inline(AuiDom.byId(document, EMPTY_TITLE_ID), "color", pal.inkSoft);
        inline(AuiDom.byId(document, EMPTY_SUB_ID), "color", pal.inkFaint);
        inline(AuiDom.byId(document, MORE_ID), "color", pal.inkSoft);

        Element toast = AuiDom.byId(document, TOAST_ID);
        if (toast != null) {
            inline(toast, "background", pal.glass);
            inline(toast, "border", pal.hair);
            inline(toast, "box-shadow", pal.shWing);
            inline(toast, "color", pal.ink);
        }
        inline(AuiDom.byId(document, TOAST_TITLE_ID), "color", pal.ink);
        inline(AuiDom.byId(document, TOAST_SUB_ID), "color", pal.inkSoft);
    }

    void tickTabGlide(Document document, long now) {
        if (document == null || document.isDisposed() || tabSwitchAt <= 0L) return;
        Element rowsBox = AuiDom.byId(document, ROWS_ID);
        if (rowsBox == null) return;
        long elapsed = now - tabSwitchAt;
        if (elapsed < 0L || elapsed >= 180L) {
            tabSwitchAt = 0L;
            inline(rowsBox, "transform", "none");
            return;
        }
        double t = elapsed / 180.0;
        double u = 1.0 - Math.pow(1.0 - t, 3.0);
        double y = 4.0 * (1.0 - u);
        inline(rowsBox, "transform", String.format(Locale.ROOT, "translateY(%.2fpx)", y));
    }

    /** Applies Opus §1.5/§2.6 inline hover &amp; press styles on Left Wing interactive elements. */
    void hover(Document document, String elementId) {
        hover(document, elementId, pressedId);
    }

    void hover(Document document, String elementId, String nextPressedId) {
        if (document == null || document.isDisposed()) return;
        String next = elementId == null ? "" : elementId;
        String nextPress = nextPressedId == null ? "" : nextPressedId;
        String curHover = hoveredId == null ? "" : hoveredId;
        String curPress = pressedId == null ? "" : pressedId;
        if (next.equals(curHover) && nextPress.equals(curPress)) return;
        String prevHover = hoveredId;
        String prevPress = pressedId;
        hoveredId = next.isEmpty() ? null : next;
        pressedId = nextPress.isEmpty() ? null : nextPress;
        if (prevHover != null && !prevHover.equals(hoveredId)) applyElementHover(document, prevHover, false, false);
        if (prevPress != null && !prevPress.equals(pressedId) && !prevPress.equals(hoveredId)) {
            applyElementHover(document, prevPress, false, false);
        }
        if (hoveredId != null) applyElementHover(document, hoveredId, true, hoveredId.equals(pressedId));
    }

    private void applyElementHover(Document document, String id, boolean hovered, boolean pressed) {
        Element el = AuiDom.byId(document, id);
        if (el == null) return;
        HudPalette pal = HudPalette.current();
        if (id.startsWith(ROW_PREFIX)) {
            String kindName = el.getAttribute("data-kind");
            String colour = Kind.CARD.colour;
            for (Kind k : Kind.values()) {
                if (k.name().equals(kindName)) {
                    colour = k.colour;
                    break;
                }
            }
            inline(el, "background", hovered ? pal.amberWash : "transparent");
            inline(el, "border", hovered ? "1px solid " + pal.hairSoft : "1px solid transparent");
            inline(el, "border-bottom", "1px solid " + pal.hairSoft);
            inline(el, "border-left", "2px solid " + (hovered ? pal.amber : colour));
            inline(el, "border-radius", hovered ? "6px" : "0px");
            inline(el, "transform", hovered ? (pressed ? "translateX(2px) scale(0.975)" : "translateX(2px)") : "none");
            String idx = id.substring(ROW_PREFIX.length());
            inline(AuiDom.byId(document, "noticeChev" + idx), "stroke", hovered ? pal.amber : pal.inkFaint);
        } else if (id.startsWith("noticeTab")) {
            for (Filter f : Filter.values()) {
                if (tabId(f).equals(id)) {
                    applyTabStyles(document, f, f == filter, hovered, -1);
                    break;
                }
            }
            inline(el, "transform", hovered ? (pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)") : "none");
        } else if (CLEAR_ID.equals(id)) {
            boolean enabled = !"1".equals(el.getAttribute("data-disabled"));
            inline(el, "background", hovered && enabled ? pal.warnHoverBg : "transparent");
            inline(el, "color", hovered && enabled ? pal.oxblood : (enabled ? pal.inkSoft : pal.inkFaint));
            inline(el, "border", hovered && enabled ? pal.warnHoverBorder : "1px solid " + pal.hairSoft);
            inline(el, "transform", hovered && enabled ? (pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)") : "none");
        } else if (LIST_CLOSE_ID.equals(id)) {
            inline(el, "background", hovered ? pal.amberWash : "transparent");
            inline(el, "color", hovered ? pal.amberAccentText : pal.inkSoft);
            inline(el, "transform", hovered ? (pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)") : "none");
        }
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static String tabId(Filter filter) {
        return switch (filter) {
            case ALL -> "noticeTabAll";
            case CARD -> Kind.CARD.tabId();
            case QUEST -> Kind.QUEST.tabId();
            case GOAL -> Kind.GOAL.tabId();
        };
    }

    private static Element listRow(Document document, Entry entry, int index, long now) {
        Element row = AuiDom.create(document, "div", "notice-row");
        row.setAttribute("id", ROW_PREFIX + index);
        row.setAttribute("data-action", entry.action());
        Element mark = AuiDom.create(document, "span", "notice-row-icon");
        if (entry.kind() == Kind.CARD && !entry.icon().isBlank()) {
            Element icon = AuiDom.create(document, "item-icon", "card-item-icon");
            icon.setAttribute("src", entry.icon());
            mark.appendChild(icon);
        } else {
            Element dot = AuiDom.create(document, "span", "notice-dot");
            dot.setInlineStyleProperty("background", entry.kind().colour);
            dot.setInlineStyleProperty("border-radius", entry.kind().radius);
            if (entry.kind() == Kind.GOAL) dot.setInlineStyleProperty("transform", "rotate(45deg)");
            mark.appendChild(dot);
        }
        row.appendChild(mark);
        Element text = AuiDom.create(document, "span", "notice-row-text");
        Element title = AuiDom.create(document, "span", "notice-row-title");
        title.setTextContent(entry.kind() == Kind.WARN
                ? Component.translatable("minesystem.hud.notice.warnRow", entry.title()).getString() : entry.title());
        text.appendChild(title);
        String subText = entry.sub();
        if (!entry.rewards().isEmpty()) subText = (subText.isBlank() ? "" : subText + " · ") + String.join("、", entry.rewards());
        if (subText.isBlank()) subText = toastKind(entry);
        Element sub = AuiDom.create(document, "span", "notice-row-sub");
        sub.setTextContent(subText);
        text.appendChild(sub);
        row.appendChild(text);
        Element age = AuiDom.create(document, "span", "notice-row-age");
        age.setTextContent(ago(now, entry.at()));
        row.appendChild(age);
        return row;
    }

    /** The item icon for a card, or an amber diamond when it has none. */
    private static void fillIcon(Document document, Element slot, String iconId) {
        Document.runWithContext(document, () -> {
            slot.setTextContent("");
            Element icon;
            if (iconId != null && !iconId.isBlank()) {
                icon = AuiDom.create(document, "item-icon", "card-item-icon");
                icon.setAttribute("src", iconId);
            } else {
                icon = AuiDom.create(document, "span", "card-icon-fallback");
            }
            slot.appendChild(icon);
            AuiDom.childrenChanged(slot);
        });
    }

    // ---- hold-for-mouse --------------------------------------------------------------------------

    /** The list row, filter tab, close button or clear button under ({@code x}, {@code y}); only while the list is open. */
    Target targetAt(Document document, double x, double y) {
        if (document == null || document.isDisposed()) return null;
        Element list = AuiDom.byId(document, LIST_ID);
        if (list == null || !"flex".equals(list.getInlineStylePropertyValue("display"))) return null;
        Element close = AuiDom.byId(document, LIST_CLOSE_ID);
        if (close != null && "flex".equals(close.getInlineStylePropertyValue("display")) && hit(close, x, y))
            return new Target(LIST_CLOSE_ID, ACTION_CLOSE);
        for (int i = 0; i < LIST_ROWS; i++) {
            Element row = AuiDom.byId(document, ROW_PREFIX + i);
            if (row == null) break;
            if (!"none".equals(row.getInlineStylePropertyValue("display")) && hit(row, x, y)) {
                return new Target(row.getAttribute("id"), row.getAttribute("data-action"));
            }
        }
        for (Filter f : Filter.values()) {
            Element tab = AuiDom.byId(document, tabId(f));
            if (tab != null && hit(tab, x, y)) return new Target(tabId(f), ACTION_TAB + f.name());
        }
        Element clear = AuiDom.byId(document, CLEAR_ID);
        if (clear != null && !"none".equals(clear.getInlineStylePropertyValue("display"))
                && !"1".equals(clear.getAttribute("data-disabled")) && hit(clear, x, y))
            return new Target(CLEAR_ID, filter == Filter.CARD ? ACTION_UNREAD : ACTION_CLEAR);
        return null;
    }

    /**
     * Runs a dock action that stays inside the HUD (a filter tab, clearing).
     *
     * @return true when it was such an action; the page-opening ones are for the caller after the hold ends
     */
    boolean runLocal(Document document, String action) {
        if (action == null) return false;
        if (action.startsWith(ACTION_TAB)) {
            try {
                filter = Filter.valueOf(action.substring(ACTION_TAB.length()));
            } catch (IllegalArgumentException unknown) {
                filter = Filter.ALL;
            }
            rowsSignature = null;
            tabSwitchAt = System.currentTimeMillis();
            renderList(document, true);
            tickTabGlide(document, tabSwitchAt);
            return true;
        }
        if (ACTION_CLEAR.equals(action)) {
            NoticeFeed.clear();
            return true;
        }
        return false;
    }

    /** Whether an action opens a page, to run with {@link #open} once the hold has ended. */
    static boolean opensPage(String action) {
        return action != null && (action.equals(ACTION_UNREAD) || action.startsWith(ACTION_CARD)
                || action.startsWith(ACTION_NOTICE));
    }

    /** Opens the page for a dock action: a card, the unread cards, or a quest or goal (which it then retires). */
    static void open(String action) {
        String origin = Component.translatable("minesystem.cards.origin.hud").getString();
        if (ACTION_UNREAD.equals(action)) {
            com.minesystem.client.AisysPanels.unreadCards(origin);
        } else if (action.startsWith(ACTION_CARD)) {
            com.minesystem.client.AisysPanels.card(action.substring(ACTION_CARD.length()), origin, false);
        } else if (action.startsWith(ACTION_NOTICE)) {
            NoticeFeed.Item item;
            try {
                item = NoticeFeed.get(Long.parseLong(action.substring(ACTION_NOTICE.length())));
            } catch (NumberFormatException bad) {
                return;
            }
            if (item == null) return;
            if (!item.needsClaim()) NoticeFeed.remove(item.serial());
            String panel = item.panel().isBlank() ? PanelLink.QUESTS : item.panel();
            com.minesystem.client.AisysPanels.open(panel, item.target(),
                    PanelLink.GOALS.equals(panel) ? item.goalSetId() : "");
        }
    }

    private static boolean hit(Element element, double x, double y) {
        Element.DOMRect box = element.getBoundingClientRect();
        return box != null && HudMouseTargets.contains(box.left, box.top, box.width, box.height, x, y);
    }

    private static String holdKeyName() {
        try {
            return com.minesystem.client.AisysKeyBindings.QUICK_CHAT.getTranslatedKeyMessage().getString();
        } catch (RuntimeException | LinkageError unavailable) {
            return "Y";
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static double viewport(Document document, boolean width) {
        try {
            var size = document.getViewportSize();
            double v = width ? size.width() : size.height();
            if (v > 2.0) return v;
            if (document.body != null) {
                double body = width ? document.body.getOffsetWidth() : document.body.getOffsetHeight();
                if (body > 2.0) return body;
            }
            return v;
        } catch (RuntimeException unavailable) {
            return 0.0;
        }
    }

    static String fmt(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static void setText(Document document, String id, String value) {
        Element element = AuiDom.byId(document, id);
        if (element == null || value.equals(element.getTextContent())) return;
        AuiDom.setText(element, value);
    }

    private static void inline(Element element, String property, String value) {
        if (element == null || value.equals(element.getInlineStylePropertyValue(property))) return;
        element.setInlineStyleProperty(property, value);
        AuiDom.touch(element);
    }

    private static void inlinePaint(Element element, String property, String value) {
        if (element == null || value.equals(element.getInlineStylePropertyValue(property))) return;
        element.setInlineStyleProperty(property, value);
        AuiDom.repaint(element);
    }

    /** For tests: whether a notice is currently playing. */
    boolean isPlayingForTest() {
        return playing != null;
    }

    /** For tests: what is waiting to be announced. */
    List<String> waitingKeys() {
        return List.copyOf(waiting);
    }

    /** For tests and the layout editor: the dock's last placement. */
    Placement placement() {
        return placement;
    }
}
