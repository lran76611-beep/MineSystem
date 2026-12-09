package com.minesystem.avatar;

import com.minesystem.AisysMod;
import com.minesystem.chat.ChatStore;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.ExpressionTagStream;
import com.minesystem.config.AisysConfig;
import com.minesystem.tasks.Quest;
import com.minesystem.tasks.QuestStore;
import com.minesystem.tasks.TaskHudProjection;
import com.minesystem.voice.VoiceController;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.List;
import java.util.ArrayList;
import java.util.Objects;

/**
 * The companion's HUD portrait: an AUI Overlay showing a portrait frame plus a
 * speech bubble that surfaces the latest reply.
 *
 * <p>An Overlay (not a Screen) so it draws during normal play without taking
 * input; it is intentionally not reload-persistent, which is what makes it hide
 * while a Screen is open.
 *
 * <p>It is also <em>not permanent</em>. The portrait appears while the companion is
 * answering and while a reply is on screen, and is hidden otherwise: it is a
 * notification, and something that is always there cannot signal that anything
 * happened. The document itself stays alive between appearances so nothing has to be
 * rebuilt.
 *
 * <p>Every piece of this overlay's visibility is set through inline styles rather
 * than state classes. That is not a style preference — measured on this engine,
 * adding or removing a class does not recompute the element's style, so a class that
 * hides something never stops hiding it, and one that reveals something never
 * reveals it. Inline values are applied directly and have no cascade to lose.
 */
@OnlyIn(Dist.CLIENT)
public final class HudAvatar {

    public static final String PAGE = "overlays/avatar.html";
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final String[] CORNERS = {
            "corner-bottom-right", "corner-bottom-left", "corner-top-right", "corner-top-left"};

    /**
     * The thinking indicator, one step per second.
     *
     * <p>Spaced with a thin space between marks: the dots carry the waiting on their
     * own, and packed together they read as a single smudge rather than as a beat.
     */
    private static final String[] DOTS = {"·", "· ·", "· · ·"};

    /** One indicator step per second. */
    private static final long DOT_STEP_MS = 1000L;

    private Document document;
    private boolean enabled;
    private long bubbleHideAt;
    private String lastPresentedReply;
    private long lastPresentedAt;

    /**
     * What the bubble is showing. Derived every tick from the agent loop and the voice
     * ({@link #phaseOf}), never set by a caller for its own patch of the turn: with the
     * phases driven separately, the slice between "reply stored" and "first sentence
     * playing" belonged to no one and a truncated preview appeared there.
     */
    enum Phase {
        /** Nothing in flight; the ordinary bubble rules apply. */
        IDLE,
        /** Thinking, generating, or waiting for the voice - the gaps included. */
        WORKING,
        /** A sentence is being read out; the bubble is that sentence. */
        SPEAKING
    }

    private Phase phase = Phase.IDLE;
    /** The sentence being spoken, set by the voice thread and consumed by {@link #tick}. */
    private volatile String speakingSentence;
    /** The sentence currently painted in the HUD, compared on the client tick. */
    private String shownSpeechSentence;
    /** Index into {@link #DOTS}, advanced by {@link #tick}. */
    private int dotFrame;
    /** When the indicator next advances; see {@link #advanceDots}. */
    private long dotStepAt;
    /** The mic state last drawn, so the inline write happens on changes only. */
    private String shownMic;
    /** Until when a mic activity may keep a switched-off HUD on screen (ms). */
    private long micPeekUntil;

    /** The tool label currently shown in the bubble, so the write is not repeated. */
    private String shownDoing;
    /**
     * True while the bubble holds the in-flight placeholder ("观测者：· · ·").
     *
     * <p>Tracked because a turn can end with nothing to show — a tool-only round, or a
     * reply the player is reading in the chat page — and the placeholder would then stay
     * on screen until the bubble's own timeout, claiming work that had finished.
     */
    private boolean dotsShown;

    /*
     * One bubble per line she says. The lines of a turn are stored as separate replies; the
     * corner bubble shows them one after another rather than only the newest, and a line she
     * finished while she is still working (looking something up) is shown at once in place of
     * the dots.
     */
    /** Lines of the presented turn still waiting for the bubble, oldest first. Client thread. */
    private final java.util.ArrayDeque<String> bubbleQueue = new java.util.ArrayDeque<>();
    private long bubbleQueueNextAt;
    /** Lines of the current turn already shown while it ran, so the turn's end does not repeat them. */
    private int liveShownLines;
    /**
     * True once any of this turn's audio actually played.
     *
     * <p>What the ending needs to know: a turn whose voice was heard ends holding its last
     * sentence, while a turn that produced no audio at all (voice off, or synthesis
     * failing) has told the player nothing and owes them the reply's preview.
     */
    private volatile boolean spokenThisTurn;

    /**
     * The reply text last offered to the bubble.
     *
     * <p>Keeps {@code tick}'s unread check from re-offering the same reply every frame: the
     * bubble has its own timeout, and re-showing would reset it forever.
     */
    private String announced;

    /** The badge's current label, so the write is skipped when nothing changed. */
    private String shownBadge;

    /** Above this, the badge reads "9+" — a wider tag would sit over the art. */
    private static final int MAX_BADGE_DIGITS = 9;

    /** The store currently listened to, so re-binding does not stack listeners. */
    private ChatStore boundStore;
    private ChatStore.Listener messageListener;
    private final HudSentenceTimeline sentenceTimeline = new HudSentenceTimeline();
    private long activeTimelineReplyId = Long.MIN_VALUE;
    private long endedTimelineReplyId = Long.MIN_VALUE;
    /**
     * The pinned window is the HUD (docs/DESIGN_HUD_TRACKER.html): always on while the overlay is, with
     * only its chat folding away. Kept as a name so the rules written against "pinned" still read.
     */
    private final boolean pinned = true;
    /** The pinned window shown for the compose page's lifetime, so earlier messages stay readable while typing. */
    private boolean pinPeek;
    /** Whether the pinned window was last laid out with its chat folded away. */
    private boolean pinFoldApplied;
    private List<HudPinData.Message> pinSnapshot;
    /** Last pinned working-row label, so follow time is restarted only when its visible state changes. */
    private String shownPinWorking;
    /** How long the pin follows its newest edge after a content or working-row change. */
    private static final long PIN_FOLLOW_MS = 400L;
    private long pinScrollUntil;
    /** The width used to size player bubbles, so a resized pin rebuilds the rows. */
    private double pinViewportWidth = -1.0;

    private QuestStore pinnedTaskStore;
    private String pinnedTaskText;
    private long pinnedTaskRevision = Long.MIN_VALUE;
    /** The pin width the step rows were laid out for. */
    private double pinTaskWidth = -1.0;
    private long lastAppliedTimelineId = Long.MIN_VALUE;
    private int lastAppliedTimelineIndex = -1;
    private final StringBuilder timelineRawText = new StringBuilder();
    private ExpressionTagStream timelineTagStream = new ExpressionTagStream();
    private int timelineVisibleChars;
    private boolean ordinarySubtitlesHeld;
    private boolean speechHoldApplied;
    /**
     * True while the HUD mouse key is held and {@link com.minesystem.client.HudMouseScreen} owns the
     * cursor. The overlay is made reload-persistent for exactly that window, because a normal Overlay is
     * not drawn while any Screen is open - and that screen is the one thing that must not hide it.
     */
    private boolean mouseMode;
    /** The control element currently painted as hovered, so the inline write happens on changes only. */
    private String hoveredControlId;
    private String pressedControlId;
    private boolean pointerPressed;
    private Boolean appliedNight;
    /** Until when the subtitle's pin hint stays at full brightness (ms); a new reply re-arms it. */
    private long hintFreshUntil;
    /** The waveform under the subtitle and the island's small one (docs/DESIGN_HUD_PHONE.html). */
    private final HudWave subtitleWave = new HudWave(SUBTITLE_BARS);
    private final HudWave islandWave = new HudWave(ISLAND_BARS);
    private final double[] subtitleWaveTarget = new double[SUBTITLE_BARS];
    private final double[] subtitleWaveDisplay = new double[SUBTITLE_BARS];
    private final double[] islandWaveTarget = new double[ISLAND_BARS];
    private final double[] islandWaveDisplay = new double[ISLAND_BARS];
    private boolean waveSettling;
    private long lastWaveFrameAt = Long.MIN_VALUE;
    /** The line being typed out on the subtitle: which one, since when, and how much of it is showing. */
    private long revealReplyId = Long.MIN_VALUE;
    private int revealIndex = Integer.MIN_VALUE;
    private String revealText;
    /** {@link #revealText} as drawn: broken into lines by {@link #subtitleLines}, which is what is typed out. */
    private String revealDisplay;
    private int revealTotalPoints;
    private boolean revealInstant;
    private long revealStartedAt;
    private int revealedPoints = -1;
    private Document cachedSubNameDoc;
    private String cachedSubNameSpeaker;
    private double cachedSubNameFont = -1.0;
    private double cachedSubNameWidth;
    private Document lastSubPlaceDoc;
    private double lastSubPlaceVw = -1.0;
    private double lastSubPlaceVh = -1.0;
    private double lastSubPlaceLift = Double.NaN;
    private HudLayoutState.Anchor lastSubPlaceAnchor;
    private Document lastPhoneBarDoc;
    private IslandState lastPhoneBarIsland;
    private String lastPhoneBarClock;
    private String lastPhoneBarLabel;
    private boolean lastPhoneBarBusy;
    private boolean lastPhoneBarRaised;
    private String lastPhoneBarSide;
    private HudLayoutState.Box lastPhoneBarSavedPin;
    private double lastPhoneBarVw = -1.0;
    private double lastPhoneBarVh = -1.0;
    private String lastPhoneBarPalette;
    /** How far the wheel has stepped the phone's log back from its newest line. */
    private int pinLogOffset;
    /** The offset the log was last drawn at, so a wheel step redraws it. */
    private int pinLogShownOffset;
    static final int SUBTITLE_BARS = 20;
    static final int ISLAND_BARS = 9;
    /** Characters per second the subtitle types at; the dwell that follows still comes from the timeline. */
    static final double REVEAL_CPS = 16.0;
    /** Minimum interval between smooth GPU scaleY waveform glide frames (~60 Hz, zero relayout). */
    static final long WAVE_FRAME_INTERVAL_MS = 16L;
    /** Lines the phone's log keeps on screen; the wheel steps back through the rest. */
    static final int LOG_ROWS_COMPACT = 3;
    static final int LOG_ROWS_DECK = 8;
    static final int LOG_ROWS = LOG_ROWS_COMPACT;
    /** The task card's inset inside the phone, compared with the old window its widths were measured for. */
    static final double PHONE_TASK_INSET = 24.4;

    /** The notice dock: new cards, completed quests and goals, reward problems (HudNoticeDock). */
    private final HudNoticeDock noticeDock = new HudNoticeDock();
    /**
     * The floating message box (docs/DESIGN_HUD_COMPOSER.html): when it last stopped being in use, for its
     * countdown and fade; 0 when there is nothing to count down.
     */
    private long composeFadeFrom;
    /** Whether the message box is on screen this tick, so the subtitle above it makes room. */
    private boolean composeVisible;
    /** The message box's last laid-out height, kept for the lift while the compose page replaces it. */
    private double composeHeight;
    /** The last laid-out composer box, used when the compose page hides it while the phone is in hand. */
    private Document composeBoxDocument;
    private double[] lastComposeBoxFraction;
    private double composeBoxViewportWidth, composeBoxViewportHeight;
    /** Hidden notices keep the content-sized rest foot, never the temporary raised/slot height. */
    private Document restPhoneDocument;
    private double restPhoneHeight;
    /** The compose page's field height over its viewport height, reported each frame while it is open. */
    private volatile double composePageFraction;
    static final long COMPOSE_LINGER_MS = 3000L;
    static final long COMPOSE_FADE_MS = 1200L;
    static final String COMPOSE_PARKED_OPACITY = "0.78";

    /*
     * Picking up the phone: while the mouse key is held the phone moves to the middle of the screen and grows
     * to fill most of it; the message box sits in it, the subtitle fades out (the phone's log carries her
     * lines) and the screen dims. Letting go plays it backwards.
     *
     * The motion is written from Java on the wall clock, each frame, as the notice banner's is: AUI does not
     * run CSS transitions for inline style changes, so the earlier transition legs never moved the phone.
     * A frame only writes the transform and two opacities - it never measures or commits. The scale moves in
     * steps of PICKUP_SCALE_STEP so the text is drawn at a handful of sizes rather than a new one every frame
     * (the suspected cause of the first version's freeze, whose log was full of glyphs being rasterised).
     */
    enum Pick { REST, UP, HELD, DOWN }

    static final long PICKUP_UP_MS = 460L;
    static final long PICKUP_DOWN_MS = 380L;
    /** In hand the phone takes up to this share of the screen's height and of its width, whichever is less. */
    static final double PICKUP_HEIGHT_SHARE = 0.8;
    static final double PICKUP_WIDTH_SHARE = 0.42;
    static final double PICKUP_MAX_SCALE = 3.0;
    /** Scales the phone is drawn at, in between as well as in hand: multiples of this. */
    static final double PICKUP_SCALE_STEP = 0.125;
    /** The dim's max opacity with the phone in hand (Night; Day is 0.34 via HudPalette). */
    static final double PICKUP_DIM = 0.48;
    /** Letting go keeps the phone up this long, so a click that opens the compose page does not drop it. */
    static final long PICKUP_HOLD_MS = 60L;
    private Pick pick = Pick.REST;
    private long pickAt;
    private long pickCheckAt;
    private long pickupHoldUntil;
    private boolean pickupSlotShown;
    private boolean deckContentActive;
    private boolean quickChatNoticeOpen;
    private boolean quickChatDockHovered;
    private double lastDrawnPinW = -1.0;
    private double lastDrawnPinH = -1.0;
    private String lastGoalSignature;
    /** The phone's scale and box in hand; the box is {left, top, width, height}. */
    private double pickupScale = 1.0;
    private double[] pickupBox;
    private double[] pickComposeBox;
    /** The running leg's start and end: {dx, dy, scale, lift}; lift is 0 at rest and 1 in hand. */
    private double[] pickFrom = restPose();
    private double[] pickTo = restPose();
    /** The pose last drawn, which a leg that turns round mid-way starts from. */
    private double[] pickNow = restPose();
    private double pickWaveFrom, pickWaveTo, pickWaveNow;
    /** The phone at rest when it was picked up: its left, its top and its foot, its size, and how it is placed. */
    private double pickLeft, pickTop, pickFoot, pickWidth, pickHeight;
    private double pickViewportWidth, pickViewportHeight;
    private boolean pickByFoot;

    /**
     * Applies config and begins mirroring replies into the bubble.
     *
     * <p>Called again every time the bound world changes, so it has to be idempotent:
     * the listener is moved from the old store to the new one rather than added
     * again. Without that, each world entry left another listener on the old store and
     * every message was handled one more time.
     */
    public void init(ChatStore chatStore) {
        migratePresentation();
        enabled = AisysConfig.HUD_ENABLED.get();
        rebind(chatStore);
        noticeDock.attach();
        // Client setup precedes AUI's template scan and may run on a Forge worker.
        // Keep the requested state; tick() creates the overlay on the client thread.
    }

    /**
     * Moves a configuration written before the Opus amber HUD onto the new defaults, once per step.
     *
     * <p>Forge writes every default into the file, so a stored "bubble" or "enabled = false" cannot tell a
     * deliberate choice from the old default. Step 1 moves the presentation to subtitle, step 2 switches
     * the HUD on; the revision records which steps this file has seen, so a player who later picks the
     * bubble or turns the HUD off keeps that choice.
     */
    private static void migratePresentation() {
        try {
            int revision = AisysConfig.HUD_PRESENTATION_REVISION.get();
            if (revision >= HudSettings.PRESENTATION_REVISION) return;
            if (revision < 1) AisysConfig.HUD_MODE.set("subtitle");
            if (revision < 2) AisysConfig.HUD_ENABLED.set(true);
            AisysConfig.HUD_PRESENTATION_REVISION.set(HudSettings.PRESENTATION_REVISION);
            AisysConfig.SPEC.save();
        } catch (RuntimeException unavailable) {
            // Config not loaded yet (or unwritable): leave the stored choice alone rather than fail the HUD.
            LOGGER.debug("[minesystem] HUD presentation migration skipped: {}", unavailable.toString());
        }
    }

    /**
     * Points the HUD at a different conversation log - used when the player
     * switches slots, where the whole transcript is replaced underneath it.
     */
    public void rebindStore(ChatStore chatStore) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            rebind(chatStore);
            announced = null;
            shownBadge = null;
            shownDoing = null;
            speakingSentence = null;
            phase = Phase.IDLE;
            ordinarySubtitlesHeld = false;
            pinSnapshot = null;
            pinnedTaskStore = null;
            pinnedTaskText = null;
            pinnedTaskRevision = Long.MIN_VALUE;
            clearPinnedTask();
            resetTimeline();
            hideBubbleNow();
        }
    }

    /** Re-reads the visible state after the persona or slot changed. */
    public void refresh() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
            if (voice != null) voice.invalidateHudReplies();
            ordinarySubtitlesHeld = false;
            resetTimeline();
            pinSnapshot = null;
            announced = null;
            show();
            applyVisibility();
        }
    }

    private void hideBubbleNow() {
        bubbleHideAt = 0L;
        lastPresentedReply = null;
        lastPresentedAt = 0L;
        dotsShown = false;
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element bubble = AuiDom.byId(current, "bubble");
        if (bubble != null) {
            bubble.setInlineStyleProperty("display", "none");
            AuiDom.touch(bubble);
        }
    }
    private void hideBubbleVisual() {
        bubbleHideAt = 0L;
        Document current = document;
        Element bubble = AuiDom.byId(current, "bubble");
        if (bubble != null) {
            bubble.setInlineStyleProperty("display", "none");
            AuiDom.touch(bubble);
        }
    }


    private volatile long storeGeneration;

    /** Points the bubble at a different conversation log, without stacking listeners. */
    private void rebind(ChatStore chatStore) {
        if (chatStore == boundStore) return;
        long generation = ++storeGeneration;
        if (boundStore != null && messageListener != null) {
            boundStore.removeListener(messageListener);
        }
        boundStore = chatStore;
        if (chatStore == null) return;
        messageListener = message -> Minecraft.getInstance().execute(() -> {
            if (generation == storeGeneration && boundStore == chatStore) onMessage(message);
        });
        chatStore.addListener(messageListener);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** True only while an enabled, visible HUD owns an unfinished reply presentation. */
    public boolean hasPendingReplyPresentation() {
        Minecraft minecraft = Minecraft.getInstance();
        boolean visible = minecraft != null && composeKeepsHudVisible(minecraft.screen != null, composePageOpen())
                && document != null && !document.isDisposed();
        return HudReplyPresentationGate.blocksOrdinaryProactive(enabled, visible,
                activeTimelineReplyId, sentenceTimeline.presentedAll(activeTimelineReplyId));
    }
    public boolean canAdvanceAfterReply(String reply) {
        ChatStore store = boundStore;
        if (store == null || store.isBeingRead() || !enabled) return true;
        List<JsonObject> unread = store.unread();
        if (unread.isEmpty()) return true;
        String text = ExpressionTagStream.stripLeadingTag(reply).trim();
        String lastLine = lastNonBlankLine(text);
        // Reading the greeting, or continuing the conversation, must not strand the handoff.
        String newest = ExpressionTagStream.stripLeadingTag(textOf(unread.get(unread.size() - 1))).trim();
        if (!text.equals(newest) && !lastLine.equals(newest)) return true;
        if (Minecraft.getInstance().screen != null && !composePageOpen()) return false;
        if (document == null || document.isDisposed()) return true;
        // The subtitle never sets lastPresentedReply (that is the retired corner bubble's), and a line that came
        // due behind a page is not replayed and stays unread: either way the first-meeting follow-up - and the
        // first route analysis behind it - waited for ever. On the subtitle the reply has been presented once
        // none of it is still on screen or still arriving.
        if (subtitleMode()) return subtitleReplyPresented(hasPendingReplyPresentation(),
                sentenceTimeline.current() != null, sentenceTimeline.streaming());
        long dwell = HudBubbleLifetime.presentationDwellMillis(AisysConfig.HUD_BUBBLE_SECONDS.get());
        return replyPresentationFinished(text, lastPresentedReply, lastPresentedAt,
                System.currentTimeMillis(), dwell);
    }

    static boolean subtitleReplyPresented(boolean pendingPresentation, boolean lineOnScreen, boolean streaming) {
        return !pendingPresentation && !lineOnScreen && !streaming;
    }

    private static String lastNonBlankLine(String text) {
        if (text == null || text.isEmpty()) return "";
        String[] lines = text.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String trimmed = lines[i].trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return text;
    }

    static boolean replyPresentationFinished(String expected, String shown, long shownAt, long now, long dwell) {
        return expected != null && expected.equals(shown) && shownAt > 0 && now - shownAt >= dwell;
    }

    public boolean toggle() {
        setEnabled(!enabled);
        return enabled;
    }

    public void setEnabled(boolean value) {
        enabled = value;
        if (enabled) {
            show();
        } else {
            hide();
        }
    }

    /** Creates the overlay if the page is available. Client thread only. */
    public void show() {
        if (unactivatedCompanion()) return;
        if (document != null && document.isActive()) return;
        document = createOverlayWhenReady(enabled, PAGE);
        if (document == null) return;
        try (Document.ContextScope overlayScope = overlayContext()) {
            clearPhoneHolds();
            // A fresh document starts blank, so the "already written" caches must be dropped.
            // They compare against what is on screen, and a stale value would make the next
            // write look redundant and be skipped — leaving the badge hidden while replies are
            // waiting, or a bubble showing text that is no longer there.
            shownBadge = null;
            shownDoing = null;
            announced = null;
            speakingSentence = null;
            pinSnapshot = null;
            pinRows.clear();
            readingRow = null;
            pinnedTaskStore = null;
            pinnedTaskText = null;
            pinnedTaskRevision = Long.MIN_VALUE;
            phase = Phase.IDLE;
            mouseMode = false;
            hoveredControlId = null;
            pressedControlId = null;
            pointerPressed = false;
            appliedNight = null;
            hintFreshUntil = 0L;
            applyPageScale();
            applyLayout();
            applyVisibility();
        }
    }

    /** Missing templates are normal before AUI's resource scan, not a reason to disable the HUD. */
    static Document createOverlayWhenReady(boolean requested, String path) {
        if (!requested || HTML.getTemple(path) == null) return null;
        // AUI 1.2.7's facade dereferences a null result before its caller can check it.
        // Use the nullable registry API and preserve this overlay's non-persistent default.
        Document created = Document.create(path);
        if (created != null) created.setReloadPersistent(false);
        return created;
    }

    /** True when a bound world has not activated a companion yet, so no HUD overlay should exist. */
    private static boolean unactivatedCompanion() {
        try {
            com.minesystem.state.CompanionContext context = AisysMod.companion();
            return context != null && !context.isActivated();
        } catch (Throwable unavailable) {
            return false;
        }
    }

    static boolean shouldCreateOverlay(boolean requested, boolean unactivated) {
        return requested && !unactivated;
    }

    /** True while the overlay is wanted but its page cannot be created yet. */
    private boolean pendingShow() {
        return shouldCreateOverlay(enabled, unactivatedCompanion()) && (document == null || document.isDisposed());
    }

    /** Removes the overlay. Client thread only. */
    public void hide() {
        com.minesystem.client.NoticeFeed.heartbeat(false);
        storeGeneration++;
        ordinarySubtitlesHeld = false;
        resetTimeline();
        pinPeek = false;
        pinSnapshot = null;
        mouseMode = false;
        layoutEditing = false;
        layoutDraft = null;
        dragTarget = null;
        subtitleSampleShown = false;
        hoveredControlId = null;
        pressedControlId = null;
        pointerPressed = false;
        appliedNight = null;
        noticeDock.reset();
        composeVisible = false;
        composeFadeFrom = 0L;
        pick = Pick.REST;
        pickupHoldUntil = 0L;
        pickupSlotShown = false;
        pickupBox = null;
        pickComposeBox = null;
        pickupScale = 1.0;
        pickFrom = restPose();
        pickTo = restPose();
        pickNow = restPose();
        pickWaveFrom = 0.0;
        pickWaveTo = 0.0;
        pickWaveNow = 0.0;
        Document current = document;
        document = null;
        if (current != null) current.remove();
        com.minesystem.state.CompanionContext context = AisysMod.companion();
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (context != null && !context.isActivated() && voice != null) voice.invalidateHudReplies();
    }

    public void shutdown() {
        noticeDock.detach();
        rebind(null);
        enabled = false;
        hide();
    }

    /** Re-reads config-driven layout (corner, size, portrait art). */
    public void applyLayout() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (current == null || current.isDisposed()) return;

            Element hud = AuiDom.byId(current, "hud");
            if (hud != null) {
                String wanted = normalisedCorner();
                for (String corner : CORNERS) {
                    hud.getClassList().toggle(corner, corner.equals(wanted));
                }
                AuiDom.touch(hud);
            }

            int size = Math.max(16, AisysConfig.HUD_SIZE.get());
            Element frame = AuiDom.byId(current, "frame");
            if (frame != null) {
                frame.setInlineStyleProperty("width", size + "px");
                frame.setInlineStyleProperty("height", size + "px");
                // The corner radius is declared here for the *glow*, not for clipping.
                // Clipping a box to a curve needs a mask, and a non-rectangular mask needs
                // a stencil this render target cannot be relied on to have — so a radius
                // would round nothing. The art is rounded in its pixels instead (see
                // AisysPortrait), and this radius exists so the thinking glow, which the
                // renderer shapes with the box's own radii, traces the same curve.
                int radius = Math.max(3, Math.round(size * 0.15f));
                frame.setInlineStyleProperty("border-radius", radius + "px");
                // Transparent so the art's own rounded corners show the world through
                // rather than a square panel behind them.
                frame.setInlineStyleProperty("background", "transparent");
                AuiDom.touch(frame);
            }
            Element bubble = AuiDom.byId(current, "bubble");
            if (bubble != null) {
                // Explicit width so the text wraps rather than overflows.
                bubble.setInlineStyleProperty("width", bubbleWidth(size) + "px");
                AuiDom.touch(bubble);
            }

            applyPortrait();
            applyPresentationLayout();
        }
    }

    /**
     * Takes the overlay out of AUI's input and cursor passes while another page covers it.
     *
     * <p>A normal Overlay is not drawn under a Screen, but AUI still hit-tests every live document for the
     * cursor and for input. The pinned window and the subtitle keep their inline layout while hidden, so
     * with the inventory open the cursor turned into a text caret over where they would be - and over an
     * AUI page it could override that page's own cursor. Marking the document manually rendered removes
     * it from both passes (it is not being drawn then anyway); it rejoins as soon as no page covers it.
     * The hold-for-mouse screen is not a covering page.
     */
    private void syncInputParticipation() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        // The compose page draws this overlay itself, beneath its own field (see drawUnderComposePage):
        // AUI draws no overlay while a page is open, and a page's own pass would put it on top.
        boolean covered = overlayManuallyRendered(minecraftScreenOpen(), composePageOpen());
        if (current.isManuallyRendered() != covered) current.setManuallyRendered(covered);
    }

    /**
     * Holds the overlay at the pages' fixed physical scale (about two framebuffer pixels per document
     * pixel) instead of letting it grow with Minecraft's GUI scale. Same policy and helper as the
     * full-screen pages; AUI then owns layout, hit testing and document/GUI conversion together, so the
     * hold-for-mouse hit test needs no change. Cheap when the zoom already matches, so it runs per tick
     * to follow a GUI-scale change.
     */
    private void applyPageScale() {
        Document current = document;
        Minecraft minecraft = Minecraft.getInstance();
        if (current == null || current.isDisposed() || minecraft.getWindow() == null) return;
        var window = minecraft.getWindow();
        com.minesystem.client.ui.AisysPageScale.apply(current, window.getGuiScale(),
                window.getWidth(), window.getHeight());
    }

    /**
     * Points the frame at the portrait art when it exists. The art is expected at
     * {@code images/avatar.png} next to this page; without it the placeholder stays, so
     * the HUD never renders an empty box.
     */
    private void applyPortrait() {
        Document current = document;
        if (current == null) return;
        Element portrait = AuiDom.byId(current, "portrait");
        Element empty = AuiDom.byId(current, "empty");
        if (portrait == null) return;
        Element parent = portrait.parentElement;

        // The still is the fallback: with no animation to draw (or frames not yet
        // exported) the HUD shows the static picture rather than an empty frame.
        java.awt.image.BufferedImage art = AisysPortrait.available()
                ? AisysPortrait.load(AisysPortrait.Rounded.YES)
                : (AisysPortrait.stillAvailable() ? AisysPortrait.loadStill(AisysPortrait.Rounded.YES) : null);

        if (art != null && portrait instanceof com.sighs.apricityui.element.Canvas canvas) {
            // The art is rasterised into the canvas rather than pointed at by src,
            // which is what lets the framework round the corners: a runtime image can
            // be clipped when it is drawn, whereas an <img> can only be clipped by the
            // renderer's box masking. See AisysPortrait.roundCorners.
            int px = Math.max(64, Math.min(512, Math.round(Math.max(16, AisysConfig.HUD_SIZE.get()) * 4f)));
            if (canvas.getWidth() != px || canvas.getHeight() != px) {
                canvas.setWidth(px);
                canvas.setHeight(px);
            }
            final int target = px;
            canvas.renderOperation(g -> g.drawImage(art, 0, 0, target, target, null));
        }
        Element subtitlePortrait = AuiDom.byId(current, "subtitlePortrait");
        if (art != null && subtitlePortrait instanceof com.sighs.apricityui.element.Canvas canvas) {
            // Rasterised at the 2.6rem box's physical size (about 47 framebuffer pixels at the fixed scale).
            if (canvas.getWidth() != 48 || canvas.getHeight() != 48) {
                canvas.setWidth(48);
                canvas.setHeight(48);
            }
            canvas.renderOperation(g -> g.drawImage(art, 0, 0, 48, 48, null));
        }
        if (subtitlePortrait != null) {
            subtitlePortrait.setInlineStyleProperty("display", art != null ? "block" : "none");
            AuiDom.touch(subtitlePortrait);
        }

        portrait.setInlineStyleProperty("display", art != null ? "block" : "none");
        if (empty != null) {
            empty.setInlineStyleProperty("display", art != null ? "none" : "block");
        }
        if (parent != null) AuiDom.touch(parent);
    }

    /**
     * Bubble width, tied to the portrait size so shrinking the portrait does not leave
     * a full-width bubble floating over a tiny frame. The floor keeps a sentence
     * readable; the ceiling keeps it from covering the play area.
     */
    private static int bubbleWidth(int portraitSize) {
        return Math.max(120, Math.min(320, Math.round(portraitSize * 2.5f)));
    }

    /**
     * The bubble's width while thinking: just wide enough for the name and the widest
     * dot frame. Kept small on purpose so the indicator does not sit in a panel sized
     * for a sentence it has not written yet.
     */
    private static int thinkingBubbleWidth() {
        // Reserve a stable line for the speaker name and the three-dot frame. The
        // inline nowrap below prevents the renderer from splitting the frame.
        return 156;
    }

    /**
     * Always the timeline path now: the corner bubble is retired and the subtitle bar is no longer drawn,
     * but the sentence timeline still paces her lines, the read receipts and the voice. The old
     * {@code hud.mode} setting is read nowhere.
     */
    private static boolean subtitleMode() {
        return true;
    }

    private static int subtitleSpeed() {
        return HudSettings.subtitleSpeed(AisysConfig.HUD_SUBTITLE_SPEED.get());
    }

    private void resetTimeline() {
        clearPhoneHolds();
        if (activeTimelineReplyId != Long.MIN_VALUE)
            staleTimelineReplyThrough = Math.max(staleTimelineReplyThrough, activeTimelineReplyId);
        sentenceTimeline.clear();
        visibleReplyIds.clear();
        activeTimelineReplyId = Long.MIN_VALUE;
        endedTimelineReplyId = Long.MIN_VALUE;
        activeTimelineHasChunks = false;
        timelineRawText.setLength(0);
        timelineTagStream = new ExpressionTagStream();
        timelineVisibleChars = 0;
        lastAppliedTimelineId = Long.MIN_VALUE;
        lastAppliedTimelineIndex = -1;
        if (ordinarySubtitlesHeld) sentenceTimeline.hold(true, System.currentTimeMillis());
        syncSpeechHold();
        Document current = document;
        Element subtitle = AuiDom.byId(current, "hudSubtitle");
        if (subtitle != null) {
            subtitle.setInlineStyleProperty("display", "none");
            AuiDom.touch(subtitle);
        }
    }

    /** Clears only ephemeral phone/subtitle presentation holds; timeline, read and voice authority is untouched. */
    private void clearPhoneHolds() {
        clearPinWorkingHold();
        lastBusyAt = NO_BUSY_AT;
        shownSubtitleState = SubtitleState.HIDDEN;
        lastSpeechAt = 0L;
        lastLiveAt = 0L;
        composeBoxDocument = null;
        lastComposeBoxFraction = null;
        composeBoxViewportWidth = composeBoxViewportHeight = 0.0;
        restPhoneDocument = null;
        restPhoneHeight = 0.0;
        revealTotalPoints = 0;
        revealInstant = false;
        waveSettling = false;
        lastWaveFrameAt = Long.MIN_VALUE;
        java.util.Arrays.fill(subtitleWaveTarget, 0.0);
        java.util.Arrays.fill(subtitleWaveDisplay, 0.0);
        java.util.Arrays.fill(islandWaveTarget, 0.0);
        java.util.Arrays.fill(islandWaveDisplay, 0.0);
        cachedSubNameDoc = null;
        cachedSubNameSpeaker = null;
        cachedSubNameFont = -1.0;
        lastSubPlaceDoc = null;
        lastSubPlaceVw = -1.0;
        lastSubPlaceVh = -1.0;
        lastSubPlaceLift = Double.NaN;
        lastSubPlaceAnchor = null;
        lastPhoneBarDoc = null;
        lastPhoneBarIsland = null;
        lastPhoneBarClock = null;
        lastPhoneBarLabel = null;
        lastPhoneBarSide = null;
        lastPhoneBarSavedPin = null;
        lastPhoneBarPalette = null;
    }

    private boolean replyContextActive() {
        if (!enabled) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) return false;
        com.minesystem.state.CompanionContext context = AisysMod.companion();
        return context != null && context.isActivated();
    }

    /** Begins one uniquely identified reply before its first streamed chunk is applied. */
    public void onReplyBegin(long replyId, boolean ttsDriven) {
        onReplyBegin(replyId, ttsDriven, false);
    }

    /** Begins one uniquely identified reply, optionally protecting it from screen-pause backlog drops. */
    public void onReplyBegin(long replyId, boolean ttsDriven, boolean mustFinish) {
        long generation = storeGeneration;
        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration || replyId <= staleTimelineReplyThrough
                    || !replyContextActive() || replyId < activeTimelineReplyId) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                ensureTimeline(replyId, ttsDriven, mustFinish);
                renderSubtitle();
            }
        });
    }

    /** Streamed model callbacks enter here once; stale world/slot replies are ignored by their owner. */
    public void onReplyChunk(long replyId, String delta, boolean ttsDriven) {
        onReplyChunk(replyId, delta, ttsDriven, false);
    }

    public void onReplyChunk(long replyId, String delta, boolean ttsDriven, boolean mustFinish) {
        if (delta == null || delta.isEmpty()) return;
        long generation = storeGeneration;
        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration || replyId <= staleTimelineReplyThrough
                    || !replyContextActive() || replyId < activeTimelineReplyId) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                ensureTimeline(replyId, ttsDriven, mustFinish);
                if (replyId == endedTimelineReplyId) return;
                activeTimelineHasChunks = true;
                appendReplyText(delta);
                renderSubtitle();
            }
        });
    }

    /**
     * A line she said is finished - its speak call has run - and is shown in the corner bubble
     * at once, while she may go on working, instead of the dots - and with the voice on, it is
     * being read out at the same moment. The subtitle needs nothing: the newline in the stream
     * already ends a sentence.
     */
    public void onReplyLineEnd(long replyId, String finishedLine, boolean ttsDriven) {
        long generation = storeGeneration;
        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration || replyId <= staleTimelineReplyThrough || !replyContextActive()) return;
            String line = ExpressionTagStream.stripLeadingTag(finishedLine == null ? "" : finishedLine).strip();
            if (line.isEmpty() || subtitleMode() || phase != Phase.WORKING) return;
            if (boundStore != null && boundStore.isBeingRead()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                presentBubble(previewOf(line), line, 0L);
                liveShownLines++;
            }
        });
    }

    /** Ends once, reconciling authoritative final text without duplicating a matching stream. */
    public void onReplyEnd(long replyId, String fullText, boolean ttsDriven) {
        onReplyEnd(replyId, fullText, ttsDriven, false);
    }

    public void onReplyEnd(long replyId, String fullText, boolean ttsDriven, boolean mustFinish) {
        long generation = storeGeneration;
        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration || replyId <= staleTimelineReplyThrough
                    || !replyContextActive() || replyId < activeTimelineReplyId
                    || replyId == endedTimelineReplyId) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                ensureTimeline(replyId, ttsDriven, mustFinish);
                if (fullText != null && !fullText.isBlank()) {
                    String streamed = timelineRawText.toString();
                    String visibleTail = timelineTagStream.isResolved() ? authoritativeVisibleTail(
                            timelineTagStream.displayText(streamed), ExpressionTagStream.stripLeadingTag(fullText)) : null;
                    if (!activeTimelineHasChunks) {
                        appendReplyText(fullText);
                    } else if (fullText.startsWith(streamed)) {
                        appendReplyText(fullText.substring(streamed.length()));
                    } else if (visibleTail != null) {
                        // Same words, different tag: the speak call's expression can arrive after its text has
                        // started streaming, so the stream has no tag and the final text has one. Rebuilding the
                        // timeline for that replayed the line already on screen from its first character.
                        appendReplyText(visibleTail);
                    } else {
                        replaceTimelineWithAuthoritativeText(replyId, ttsDriven, fullText);
                    }
                }
                sentenceTimeline.end(System.currentTimeMillis(), subtitleSpeed(), 1600L);
                if (sentenceTimeline.speechDriven() && sentenceTimeline.current() == null && speakingSentence != null) {
                    sentenceTimeline.speechSentence(speakingSentence);
                }
                endedTimelineReplyId = replyId;
                renderSubtitle();
            }
        });
    }

    /**
     * What the final text adds to the words already streamed, compared as shown (expression tag removed,
     * trailing spaces of the stream ignored); null when the shown words themselves differ.
     */
    static String authoritativeVisibleTail(String streamedVisible, String finalVisible) {
        if (streamedVisible == null || finalVisible == null) return null;
        String shown = streamedVisible.stripTrailing();
        if (finalVisible.startsWith(shown)) return finalVisible.substring(shown.length());
        // SpeakStream preserves raw newlines inside a speak argument while SpeakTool.read collapses
        // them to single spaces; treat that formatting normalization as the same spoken text so the
        // terminal callback does not force a needless timeline rebuild.
        String collapsed = shown.replaceAll("\\s*\\R\\s*", " ").stripTrailing();
        return finalVisible.startsWith(collapsed) ? finalVisible.substring(collapsed.length()) : null;
    }

    /** Rebuilds streamed text when the terminal callback supplies authoritative cleaned text. */
    private void replaceTimelineWithAuthoritativeText(long replyId, boolean ttsDriven, String fullText) {
        boolean wasPaused = sentenceTimeline.paused();
        boolean wasFallback = replyId == activeTimelineReplyId && sentenceTimeline.speechFallback();
        long now = System.currentTimeMillis();
        // Rebuilding used to start the reply over: the line on screen was typed out again from its first
        // character, then every line before it came back. Also, if an earlier reply is still playing
        // ahead of this one in FIFO order, only replace lines belonging to replyId so the second reply
        // never cuts off the first reply's subtitle playback.
        HudSentenceTimeline.Position onScreen = sentenceTimeline.position();
        boolean earlierReplyOnScreen = onScreen != null && onScreen.line() != null
                && onScreen.line().replyId() != replyId;
        sentenceTimeline.replaceReply(replyId, ttsDriven && !wasFallback);
        if (wasFallback) sentenceTimeline.markSpeechFallback();
        activeTimelineReplyId = replyId;
        endedTimelineReplyId = Long.MIN_VALUE;
        activeTimelineHasChunks = false;
        timelineRawText.setLength(0);
        timelineTagStream = new ExpressionTagStream();
        timelineVisibleChars = 0;
        // The authoritative terminal can reuse the same reply id and first line index;
        // invalidate the DOM cache so a cleaned replacement cannot leave stale text painted.
        if (!earlierReplyOnScreen) {
            lastAppliedTimelineId = Long.MIN_VALUE;
            lastAppliedTimelineIndex = -1;
        }
        appendReplyText(fullText);
        if (!earlierReplyOnScreen) sentenceTimeline.resumeAt(onScreen);
        activeTimelineHasChunks = true;
        if (ordinarySubtitlesHeld) sentenceTimeline.hold(true, now);
        if (wasPaused && !sentenceTimeline.paused()) sentenceTimeline.togglePause(now);
    }


    private void appendReplyText(String delta) {
        if (delta == null || delta.isEmpty()) return;
        timelineRawText.append(delta);
        String raw = timelineRawText.toString();
        timelineTagStream.accept(raw);
        if (!timelineTagStream.isResolved()) return;
        String visible = timelineTagStream.displayText(raw);
        timelineVisibleChars = Math.min(timelineVisibleChars, visible.length());
        if (visible.length() > timelineVisibleChars) {
            sentenceTimeline.append(visible.substring(timelineVisibleChars),
                    System.currentTimeMillis(), subtitleSpeed(), 1600L);
            timelineVisibleChars = visible.length();
        }
    }

    public void onReplyCancelled(long replyId) {
        long generation = storeGeneration;
        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration || replyId != activeTimelineReplyId) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                if (sentenceTimeline.hasProtectedContent() && !sentenceTimeline.isProtectedReply(replyId)) {
                    sentenceTimeline.cancelReply(replyId);
                    endedTimelineReplyId = replyId;
                    renderSubtitle();
                    return;
                }
                resetTimeline();
                renderSubtitle();
            }
        });
    }

    public void onReplySpeechSentence(long replyId, String sentence) {
        Minecraft.getInstance().execute(() -> {
            // TTS callbacks are queued independently of the model-terminal UI task. A clip
            // can start before onReplyEnd is applied on the client thread; the active reply
            // id and world/store guards are sufficient, and rejecting it here would lose
            // the only notification that audio actually began.
            if (replyId != activeTimelineReplyId || !replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                speakingSentence = sentence;
                sentenceTimeline.speechSentence(sentence);
                renderSubtitle();
            }
        });
    }

    public void onReplySpeechSentenceEnd(long replyId, String sentence) {
        Minecraft.getInstance().execute(() -> {
            if (replyId != activeTimelineReplyId || !replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                sentenceTimeline.speechSentenceEnd(sentence, System.currentTimeMillis(), subtitleSpeed(), 1600L);
                if (Objects.equals(speakingSentence, sentence)) speakingSentence = null;
                renderSubtitle();
            }
        });
    }

    public void onReplySpeechEnd(long replyId, boolean spokeAudio) {
        Minecraft.getInstance().execute(() -> {
            if (replyId != activeTimelineReplyId || !replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                sentenceTimeline.speechEnd(spokeAudio);
                speakingSentence = null;
                if (spokeAudio) spokenThisTurn = true;
                renderSubtitle();
            }
        });
    }

    public void onReplySpeechFailure(long replyId) {
        Minecraft.getInstance().execute(() -> {
            if (replyId != activeTimelineReplyId || !replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                speakingSentence = null;
                sentenceTimeline.speechFailure(System.currentTimeMillis(), subtitleSpeed(), 1600L);
                renderSubtitle();
            }
        });
    }

    private boolean activeTimelineHasChunks;
    private long staleTimelineReplyThrough = Long.MIN_VALUE;

    private void ensureTimeline(long replyId, boolean ttsDriven, boolean mustFinish) {
        if (mustFinish) sentenceTimeline.protectReply(replyId);
        if (replyId == activeTimelineReplyId) return;
        boolean carryingEarlier = !ttsDriven && !sentenceTimeline.speechDriven()
                && (sentenceTimeline.current() != null || sentenceTimeline.queuedCount() > 0);
        boolean chatOpen = boundStore != null && boundStore.isBeingRead();
        if (!ttsDriven && !chatOpen && sentenceTimeline.setScreenPaused(minecraftScreenOpen(), System.currentTimeMillis())) {
            subtitleMissed = true;
            visibleReplyIds.removeIf(id -> !sentenceTimeline.isProtectedReply(id));
        }
        if (!carryingEarlier) {
            // Taken before this reply is stored, so the reply it produces is the first one after it.
            readBaseline = boundStore == null ? null : boundStore.latestSpokenReply();
            subtitleMissed = false;
            visibleReplyIds.clear();
        }
        readAckPending = true;
        sentenceTimeline.begin(replyId, ttsDriven);
        if (chatOpen && !ttsDriven) {
            sentenceTimeline.clearOrdinary();
            visibleReplyIds.removeIf(id -> !sentenceTimeline.isProtectedReply(id));
            if (!sentenceTimeline.hasProtectedContent()) readAckPending = false;
        }
        activeTimelineReplyId = replyId;
        endedTimelineReplyId = Long.MIN_VALUE;
        activeTimelineHasChunks = false;
        timelineRawText.setLength(0);
        timelineTagStream = new ExpressionTagStream();
        timelineVisibleChars = 0;
        if (ordinarySubtitlesHeld) sentenceTimeline.hold(true, System.currentTimeMillis());
        syncSpeechHold();
    }


    /** Public integration point for supported game alerts; no combat detector is fabricated here. */
    public void showSubtitleAlert(String text) {
        Minecraft.getInstance().execute(() -> {
            if (!replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                sentenceTimeline.alert(text, System.currentTimeMillis(), subtitleSpeed(), 1600L);
                syncSpeechHold();
                renderSubtitle();
            }
        });
    }

    /** Public hold hook for an authoritative state provider; no combat detector is inferred here. */
    public void holdOrdinarySubtitles(boolean hold) {
        Minecraft.getInstance().execute(() -> {
            if (hold && !replyContextActive()) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                ordinarySubtitlesHeld = hold;
                sentenceTimeline.hold(hold, System.currentTimeMillis());
                syncSpeechHold();
                renderSubtitle();
            }
        });
    }

    private void syncSpeechHold() {
        boolean wanted = ordinarySubtitlesHeld || sentenceTimeline.alerting()
                || (sentenceTimeline.paused() && sentenceTimeline.speechDriven());
        if (wanted == speechHoldApplied) return;
        speechHoldApplied = wanted;
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        if (voice != null) voice.holdReplySpeech(wanted);
    }

    public void nextSubtitle() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (sentenceTimeline.current() != null && sentenceTimeline.current().alert()) {
                sentenceTimeline.next(System.currentTimeMillis(), subtitleSpeed(), 1600L);
            } else if (sentenceTimeline.speechDriven()) {
                sentenceTimeline.skipSpeechSentence();
                com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
                if (voice != null) voice.skipCurrentReplySentence();
            } else {
                sentenceTimeline.next(System.currentTimeMillis(), subtitleSpeed(), 1600L);
            }
            syncSpeechHold();
            renderSubtitle();
        }
    }

    public boolean toggleSubtitlePause() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            boolean paused = sentenceTimeline.togglePause(System.currentTimeMillis());
            syncSpeechHold();
            renderSubtitle();
            return paused;
        }
    }
    /**
     * Hides the phone (or shows it again): P, or a click on its island while the mouse key is held. The
     * subtitle strip is not affected. Remembered in the config (the old "chat folded" key, now meaning hidden).
     * Never hidden while laying the HUD out, nor while the compose page shows the conversation.
     */
    public boolean togglePinChat() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            boolean folded = !AisysConfig.HUD_PIN_CHAT_FOLDED.get();
            try {
                AisysConfig.HUD_PIN_CHAT_FOLDED.set(folded);
                AisysConfig.SPEC.save();
            } catch (RuntimeException failed) {
                LOGGER.warn("[minesystem] pinned window fold could not be saved: {}", failed.toString());
            }
            hoverControl(null);
            if (!folded) pinScrollUntil = System.currentTimeMillis() + PIN_FOLLOW_MS;
            if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
            return folded;
        }
    }

    /** The chat part is folded away now: the player's choice, unless laying out or typing on the compose page. */
    private boolean pinChatFolded() {
        boolean folded;
        try {
            folded = AisysConfig.HUD_PIN_CHAT_FOLDED.get();
        } catch (RuntimeException notLoaded) {
            folded = false;
        }
        return pinChatFolded(folded, layoutEditing, composePageOpen());
    }

    static boolean pinChatFolded(boolean chosen, boolean layoutEditing, boolean composing) {
        return chosen && !layoutEditing && !composing;
    }

    /**
     * The P key: folds the chat away or brings it back. The window itself stays; it used to open and close
     * here, before it became the whole HUD.
     *
     * @return whether the chat is now shown
     */
    public boolean togglePin() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            boolean folded = togglePinChat();
            renderSubtitle();
            return !folded;
        }
    }

    /** The wheel steps the phone's log back through older lines; the log itself never scrolls. */
    public void scrollPin(int direction) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (!pinned || direction == 0) return;
            pinLogOffset = stepLogOffset(pinLogOffset, direction, pinSnapshot == null ? 0 : pinSnapshot.size(), LOG_ROWS);
            renderPinnedMessages();
        }
    }

    /** Away from the player (positive) reads older; never past the oldest line or before the newest. */
    static int stepLogOffset(int offset, int direction, int lines, int rows) {
        int available = Math.max(0, lines - rows);
        return Math.max(0, Math.min(available, offset + Integer.signum(direction)));
    }

    /** Manual navigation always owns the viewport until new content is explicitly followed. */
    static long cancelPinFollow(long followUntil) {
        return 0L;
    }

    public void openPinnedChat() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == null)
            minecraft.setScreen(new com.minesystem.client.AisysChatScreen());
    }

    // ---- in-game layout editing ---------------------------------------------

    /**
     * Starts editing the subtitle, pinned window and chip in place over the world. The overlay is kept
     * drawn above the editing screen (reload-persistent, as for the hold-for-mouse state) and every widget
     * shows, with sample content where there is nothing real to show.
     *
     * @return false when the HUD is switched off or its page cannot be created
     */
    public boolean beginLayoutEdit() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (!enabled) return false;
            if (document == null || document.isDisposed()) show();
            Document current = document;
            if (current == null || current.isDisposed()) return false;
            layoutDraft = layout();
            layoutEditing = true;
            dragTarget = null;
            current.setReloadPersistent(true);
            syncInputParticipation();
            refreshLayoutVisuals();
            return true;
        }
    }

    public boolean isLayoutEditing() {
        return layoutEditing;
    }

    /** Ends editing, saving the draft to the config when asked; cancelling leaves the saved layout alone. */
    public void endLayoutEdit(boolean save) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (!layoutEditing) return;
            if (save && layoutDraft != null) {
                try {
                    AisysConfig.HUD_LAYOUT.set(layoutDraft.serialize());
                    AisysConfig.SPEC.save();
                } catch (RuntimeException failed) {
                    LOGGER.warn("[minesystem] HUD layout could not be saved: {}", failed.toString());
                }
            }
            layoutEditing = false;
            layoutDraft = null;
            dragTarget = null;
            subtitleSampleShown = false;
            lastAppliedTimelineId = Long.MIN_VALUE;
            lastAppliedTimelineIndex = -1;
            Document current = document;
            if (current != null && !current.isDisposed()) current.setReloadPersistent(mouseMode);
            syncInputParticipation();
            refreshLayoutVisuals();
        }
    }

    /** Forgets the player's layout (the saved one too, outside editing). */
    public void resetLayout() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (layoutEditing) {
                layoutDraft = HudLayoutState.AUTOMATIC;
            } else {
                try {
                    AisysConfig.HUD_LAYOUT.set("");
                    AisysConfig.SPEC.save();
                } catch (RuntimeException failed) {
                    LOGGER.warn("[minesystem] HUD layout could not be reset: {}", failed.toString());
                }
            }
            refreshLayoutVisuals();
        }
    }

    private void refreshLayoutVisuals() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        paintLayoutEditor(current, layoutEditing);
        renderSubtitle();
        if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
        renderPinnedGoal();
        renderPinnedMessages();
        renderPinnedTask();
        renderChip();
        tickNoticeDock(System.currentTimeMillis());
    }

    /** Shared native editor chrome, independent of world data and device state. */
    static void paintLayoutEditor(Document current, boolean layoutEditing) {
        String handle = layoutEditing ? "block" : "none";
        for (String id : new String[]{"hudSubtitleHandle", "hudPinHandle", "hudChipHandle"})
            inline(AuiDom.byId(current, id), "display", handle);
        for (String id : new String[]{"hudSubtitle", "hudPin", "hudChip"}) {
            Element widget = AuiDom.byId(current, id);
            if (widget == null) continue;
            if (layoutEditing) inline(widget, "box-shadow", "0 0 0 2px #e8b65a");
            else if (widget.getInlineStylePropertyValue("box-shadow") != null) {
                widget.removeInlineStyleProperty("box-shadow");
                AuiDom.touch(widget);
            }
        }
        Element bar = AuiDom.byId(current, "hudEditBar");
        if (layoutEditing) {
            text(AuiDom.byId(current, "hudEditTitle"), Component.translatable("minesystem.hud.layout.title").getString());
            text(AuiDom.byId(current, "hudEditHint"), Component.translatable("minesystem.hud.layout.hint").getString());
            text(AuiDom.byId(current, "hudEditReset"), Component.translatable("minesystem.hud.layout.reset").getString());
            text(AuiDom.byId(current, "hudEditCancel"), Component.translatable("minesystem.hud.layout.cancel").getString());
            text(AuiDom.byId(current, "hudEditDone"), Component.translatable("minesystem.hud.layout.done").getString());
        }
        inline(bar, "display", layoutEditing ? "flex" : "none");
    }

    private static boolean hitExpanded(Element element, com.sighs.apricityui.layout.Position at, double grow) {
        if (element == null || at == null) return false;
        Element.DOMRect box = element.getBoundingClientRect();
        if (!(box.width > 0) || !(box.height > 0)) return false;
        return HudMouseTargets.contains(box.left - grow, box.top - grow, box.width + 2 * grow,
                box.height + 2 * grow, at.x, at.y);
    }

    /**
     * A press while editing: a toolbar button, a corner handle (resize/scale) or a widget body (move).
     *
     * @return "done", "cancel" or "reset" for a toolbar button the caller acts on, otherwise null
     */
    public String layoutPress() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!layoutEditing || current == null || current.isDisposed()) return null;
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (at == null) return null;
            if (hitExpanded(AuiDom.byId(current, "hudEditDone"), at, 0)) return "done";
            if (hitExpanded(AuiDom.byId(current, "hudEditCancel"), at, 0)) return "cancel";
            if (hitExpanded(AuiDom.byId(current, "hudEditReset"), at, 0)) {
                resetLayout();
                return "reset";
            }
            // The notice chips are a row of the phone now (phase 2): dragging them drags the phone.
            String[][] widgets = {{"chip", "hudChip", "hudChipHandle"}, {"subtitle", "hudSubtitle", "hudSubtitleHandle"},
                    {"pin", "hudPin", "hudPinHandle"}};
            for (String[] w : widgets) {
                if (hitExpanded(AuiDom.byId(current, w[2]), at, 4)) return startDrag(current, w[0], w[1], true, at);
            }
            for (String[] w : widgets) {
                if (hitExpanded(AuiDom.byId(current, w[1]), at, 0)) return startDrag(current, w[0], w[1], false, at);
            }
            return null;
        }
    }

    private String startDrag(Document current, String target, String elementId, boolean resize,
                             com.sighs.apricityui.layout.Position at) {
        Element element = AuiDom.byId(current, elementId);
        if (element == null) return null;
        Element.DOMRect box = element.getBoundingClientRect();
        double vw = Math.max(1.0, viewportWidth(current)), vh = Math.max(1.0, viewportHeight(current));
        HudLayoutState state = layoutDraft == null ? HudLayoutState.AUTOMATIC : layoutDraft;
        // An automatic part becomes explicit at exactly where it is now, so the first drag does not jump.
        double centerX = (box.left + box.width / 2.0) / vw;
        double bottom = (vh - (box.top + box.height)) / vh;
        switch (target) {
            case "subtitle" -> {
                if (state.subtitle() == null) state = state.withSubtitle(new HudLayoutState.Anchor(centerX, bottom, 1.0));
            }
            case "chip" -> {
                if (state.chip() == null) state = state.withChip(new HudLayoutState.Anchor(centerX, bottom,
                        state.subtitle() == null ? 1.0 : state.subtitle().scale()));
            }
            case "notice" -> {
                if (state.notice() == null) state = state.withNotice(new HudLayoutState.Anchor(centerX, bottom, 1.0));
            }
            default -> {
                if (state.pin() == null) state = state.withPin(new HudLayoutState.Box(box.left / vw, box.top / vh,
                        box.width / vw, box.height / vh));
            }
        }
        layoutDraft = state;
        dragStartLayout = state;
        dragTarget = target;
        dragResize = resize;
        dragStartX = at.x;
        dragStartY = at.y;
        dragStartWidth = box.width;
        dragStartHeight = box.height;
        lastDragLayoutAt = 0L;
        return null;
    }

    /** Follows the pointer while a widget is held; snaps a moved anchor to the screen's centre line. */
    public void layoutDrag() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!layoutEditing || dragTarget == null || current == null || current.isDisposed()) return;
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (at == null) return;
            double dx = at.x - dragStartX, dy = at.y - dragStartY;
            double vw = Math.max(1.0, viewportWidth(current)), vh = Math.max(1.0, viewportHeight(current));
            HudLayoutState start = dragStartLayout;
            switch (dragTarget) {
                case "subtitle" -> {
                    layoutDraft = layoutDraft.withSubtitle(dragAnchor(start.subtitle(), dx, dy, vw, vh));
                    if (!dragResize) {
                        Element sub = AuiDom.byId(current, "hudSubtitle");
                        if (sub != null) placeSubtitle(current, sub);
                    } else {
                        long now = System.currentTimeMillis();
                        if (now - lastDragLayoutAt >= 16L) {
                            lastDragLayoutAt = now;
                            renderSubtitle();
                        }
                    }
                }
                case "chip" -> {
                    layoutDraft = layoutDraft.withChip(dragAnchor(start.chip(), dx, dy, vw, vh));
                    renderChip();
                }
                case "notice" -> {
                    layoutDraft = layoutDraft.withNotice(dragAnchor(start.notice(), dx, dy, vw, vh));
                    tickNoticeDock(System.currentTimeMillis());
                }
                default -> {
                    HudLayoutState.Box nextBox = dragResize
                            ? HudLayoutState.resized(start.pin(), dx, dy, vw, vh)
                            : HudLayoutState.moved(start.pin(), dx, dy, vw, vh);
                    layoutDraft = layoutDraft.withPin(nextBox);
                    Element pin = AuiDom.byId(current, "hudPin");
                    if (pin != null && !deckContentActive) {
                        if (!dragResize) {
                            double left = Math.max(0.0, Math.min(Math.max(0.0, vw - dragStartWidth), nextBox.left() * vw));
                            double top = Math.max(0.0, Math.min(Math.max(0.0, vh - dragStartHeight), nextBox.top() * vh));
                            inline(pin, "left", px(left));
                            inline(pin, "top", px(top));
                            inline(pin, "right", "auto");
                            inline(pin, "bottom", "auto");
                        } else {
                            long now = System.currentTimeMillis();
                            if (now - lastDragLayoutAt >= 16L) {
                                lastDragLayoutAt = now;
                                String side = HudSettings.pinSide(AisysConfig.HUD_PIN_SIDE.get()).toLowerCase(java.util.Locale.ROOT);
                                placePinGeometry(current, pin, nextBox, side, pinIslandWidth(current), true);
                                fitPinToViewport(current, pin, nextBox, false);
                            }
                        }
                    }
                }
            }
        }
    }

    private HudLayoutState.Anchor dragAnchor(HudLayoutState.Anchor start, double dx, double dy, double vw, double vh) {
        HudLayoutState.Anchor next = dragResize ? HudLayoutState.scaled(start, dragStartWidth, dx)
                : HudLayoutState.snappedToCentre(HudLayoutState.moved(start, dx, dy, vw, vh), vw, 8.0);
        double ratio = next.scale() / Math.max(1e-6, start.scale());
        return HudLayoutState.contained(next, dragStartWidth * ratio, dragStartHeight * ratio, vw, vh);
    }

    public void layoutRelease() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            String released = dragTarget;
            dragTarget = null;
            lastDragLayoutAt = 0L;
            if (!layoutEditing || released == null) return;
            switch (released) {
                case "subtitle" -> renderSubtitle();
                case "chip" -> renderChip();
                case "notice" -> tickNoticeDock(System.currentTimeMillis());
                default -> { if (!deckContentActive) applyPinVisibility(); }
            }
        }
    }

    // ---- hold-for-mouse ------------------------------------------------------

    /** True when holding the mouse key would give the player something to click. */
    public boolean hasMouseTargets() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!enabled || current == null || current.isDisposed()) return false;
            return pinned || subtitleShown(current) || noticeDock.hasTargets() || composerEnabled();
        }
    }

    private static boolean subtitleShown(Document current) {
        Element subtitle = AuiDom.byId(current, "hudSubtitle");
        return subtitle != null && "flex".equals(subtitle.getInlineStylePropertyValue("display"));
    }

    /**
     * Enters or leaves the hold-for-mouse state. Entering keeps the overlay drawn above the cursor screen
     * (reload-persistent for the hold only) and swaps the hints for the controls; leaving restores both.
     *
     * @return whether the state is now the one asked for
     */
    public boolean setMouseMode(boolean on) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (on && (current == null || current.isDisposed())) return false;
            if (mouseMode == on) return true;
            mouseMode = on;
            hoverControl(null);
            if (current != null && !current.isDisposed()) current.setReloadPersistent(on);
            syncInputParticipation();
            renderSubtitle();
            if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
            // The unread list and the message box open with the hold, not a tick later; letting go starts the
            // empty box's countdown.
            if (!on) composeFadeFrom = System.currentTimeMillis();
            if (!on && pick == Pick.HELD) pickupHoldUntil = System.currentTimeMillis() + PICKUP_HOLD_MS;
            stepPickup(System.currentTimeMillis(), false);
            renderCompose(System.currentTimeMillis());
            renderSubtitle();
            tickNoticeDock(System.currentTimeMillis());
            return true;
        }
    }

    public boolean isMouseMode() {
        return mouseMode;
    }

    /** The control under the cursor, or null. Hit-tested here because the page keeps pointer-events off. */
    private HudMouseTargets.Control controlUnderMouse() {
        Document current = document;
        if (!mouseMode || current == null || current.isDisposed()) return null;
        com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
        if (at == null) return null;
        if (pick == Pick.HELD || deckContentActive) {
            for (HudMouseTargets.Control control : HudMouseTargets.DECK_CONTROLS) {
                Element element = AuiDom.byId(current, control.id());
                if (element == null) continue;
                Element.DOMRect box = element.getBoundingClientRect();
                if (HudMouseTargets.contains(box.left, box.top, box.width, box.height, at.x, at.y)) return control;
            }
            Element ribbon = AuiDom.byId(current, "pinDeckRibbon");
            if (ribbon != null) {
                Element.DOMRect rbox = ribbon.getBoundingClientRect();
                if (HudMouseTargets.contains(rbox.left, rbox.top, rbox.width, rbox.height, at.x, at.y)) {
                    boolean leftHalf = at.x < rbox.left + rbox.width / 2.0;
                    return new HudMouseTargets.Control("pinDeckRibbon",
                            leftHalf ? ACTION_OPEN_GOALS : ACTION_OPEN_TASKS, true);
                }
            }
        }
        boolean subtitleShown = subtitleShown(current);
        for (HudMouseTargets.Control control : HudMouseTargets.CONTROLS) {
            if (control.inPin() ? !pinned : !subtitleShown) continue;
            Element element = AuiDom.byId(current, control.id());
            if (element == null) continue;
            Element.DOMRect box = element.getBoundingClientRect();
            if (HudMouseTargets.contains(box.left, box.top, box.width, box.height, at.x, at.y)) return control;
        }
        return null;
    }

    /** The notice list's row, filter tab or clear button under the cursor, while the mouse key is held. */
    private HudNoticeDock.Target noticeTargetUnderMouse() {
        Document current = document;
        if (!mouseMode || current == null || current.isDisposed()) return null;
        com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
        return at == null ? null : noticeDock.targetAt(current, at.x, at.y);
    }

    /** The message box's "+" ("compose:refs") or the box itself ("compose"), while the mouse key is held. */
    private String composeTargetUnderMouse() {
        Document current = document;
        if (!mouseMode || !composeVisible || current == null || current.isDisposed()) return null;
        com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
        if (at == null) return null;
        if (hitExpanded(AuiDom.byId(current, "hudComposeAdd"), at, 2)) return ACTION_COMPOSE_REFS;
        if (hitExpanded(AuiDom.byId(current, "hudCompose"), at, 0)) return ACTION_COMPOSE;
        return null;
    }

    /** Mouse actions of the message box, run by the hold screen once it has closed. */
    public static final String ACTION_COMPOSE = "compose";
    public static final String ACTION_COMPOSE_REFS = "compose:refs";
    public static final String ACTION_OPEN_GOALS = "open:goals";
    public static final String ACTION_OPEN_TASKS = "open:tasks";

    /** Forwards left-mouse press state from {@link com.minesystem.client.HudMouseScreen}. */
    public void setPressed(boolean pressed) {
        if (this.pointerPressed == pressed) return;
        this.pointerPressed = pressed;
        try (Document.ContextScope overlayScope = overlayContext()) {
            hoverUnderMouse();
        }
    }

    /** Repaints the hovered control; called from the hold screen's render. */
    public void hoverUnderMouse() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            HudNoticeDock.Target notice = noticeTargetUnderMouse();
            String noticeId = notice == null ? null : notice.elementId();
            noticeDock.hover(document, noticeId, pointerPressed ? noticeId : null);
            if (notice != null) {
                hoverControl(null);
                return;
            }
            String compose = composeTargetUnderMouse();
            if (ACTION_COMPOSE_REFS.equals(compose)) {
                hoverControl("hudComposeAdd");
                return;
            }
            if (ACTION_COMPOSE.equals(compose) && pick == Pick.HELD) {
                hoverControl("hudCompose");
                return;
            }
            HudMouseTargets.Control control = controlUnderMouse();
            hoverControl(control == null ? null : control.id());
        }
    }

    private void hoverControl(String id) {
        String nextPressed = pointerPressed ? id : null;
        if (java.util.Objects.equals(id, hoveredControlId)
                && java.util.Objects.equals(nextPressed, pressedControlId)) return;
        Document current = document;
        boolean wasDeck = hoveredControlId != null && isDeckControlId(hoveredControlId);
        boolean wasCompose = "hudCompose".equals(hoveredControlId) || "hudComposeAdd".equals(hoveredControlId);
        Element previous = hoveredControlId == null ? null : AuiDom.byId(current, hoveredControlId);
        if (previous != null && !wasDeck && !wasCompose) {
            previous.removeInlineStyleProperty("background");
            previous.removeInlineStyleProperty("color");
            previous.removeInlineStyleProperty("border");
            AuiDom.touch(previous);
        }
        if (previous != null && wasCompose) {
            inline(previous, "transform", "none");
        }
        hoveredControlId = id;
        pressedControlId = nextPressed;
        boolean nowDeck = id != null && isDeckControlId(id);
        boolean nowCompose = "hudCompose".equals(id) || "hudComposeAdd".equals(id);
        Element next = id == null ? null : AuiDom.byId(current, id);
        if (next != null && !nowDeck && !nowCompose) {
            next.setInlineStyleProperty("background", HudMouseTargets.HOVER_FILL);
            next.setInlineStyleProperty("color", HudMouseTargets.HOVER_INK);
            next.setInlineStyleProperty("border", "1px solid " + HudMouseTargets.HOVER_FILL);
            AuiDom.touch(next);
        }
        if (next != null && nowCompose) {
            boolean pressed = id.equals(pressedControlId);
            if ("hudCompose".equals(id)) {
                HudPalette pal = HudPalette.current();
                inline(next, "border", "1px solid " + pal.hairHot);
            }
            inline(next, "transform", pressed ? "translateY(-1px) scale(0.975)" : "translateY(-1px)");
        }
        if ((wasDeck || nowDeck) && deckContentActive && current != null && !current.isDisposed()) {
            HudCommandDeck.renderCornerToggles(current, pinShowGoal(), pinShowTask(), pinShowChat(),
                    hoveredControlId, pressedControlId);
            renderDeckRightWing(current);
        }
    }

    private static boolean isDeckControlId(String id) {
        for (HudMouseTargets.Control c : HudMouseTargets.DECK_CONTROLS) {
            if (c.id().equals(id)) return true;
        }
        return false;
    }

    /**
     * Runs the control under the cursor.
     *
     * @return the action that ran, {@code "open"} for the caller to perform after it has closed its
     *         screen (a chat page cannot open over the hold screen), or null when nothing was hit
     */
    public String clickUnderMouse() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            HudNoticeDock.Target notice = noticeTargetUnderMouse();
            if (notice != null) {
                // A filter tab or "clear" stays inside the HUD; a row opens its page once the hold screen has closed.
                if (noticeDock.runLocal(document, notice.action())) return NOTICE_LOCAL;
                return notice.action();
            }
            // Like "open", performed by the caller once the hold screen has closed.
            String compose = composeTargetUnderMouse();
            if (compose != null) return compose;
            HudMouseTargets.Control control = controlUnderMouse();
            if (control == null) return null;
            switch (control.action()) {
                case "pause" -> toggleSubtitlePause();
                case "next" -> nextSubtitle();
                case "pin" -> togglePin();
                case "fold" -> togglePinChat();
                case "toggle:pin_goal" -> togglePinSection("goal");
                case "toggle:pin_task" -> togglePinSection("task");
                case "toggle:pin_chat" -> togglePinSection("chat");
                default -> { }
            }
            return control.action();
        }
    }

    private void togglePinSection(String section) {
        switch (section) {
            case "goal" -> {
                boolean next = !pinShowGoal();
                pinShowGoalFallback = next;
                persistPinToggle(AisysConfig.HUD_PIN_SHOW_GOAL, next);
            }
            case "task" -> {
                boolean next = !pinShowTask();
                pinShowTaskFallback = next;
                persistPinToggle(AisysConfig.HUD_PIN_SHOW_TASK, next);
            }
            case "chat" -> {
                boolean next = !pinShowChat();
                pinShowChatFallback = next;
                persistPinToggle(AisysConfig.HUD_PIN_SHOW_CHAT, next);
            }
            default -> { return; }
        }
        lastDeckWingSignature = null;
        Document current = document;
        if (current != null && !current.isDisposed()) {
            HudCommandDeck.renderCornerToggles(current, pinShowGoal(), pinShowTask(), pinShowChat(),
                    hoveredControlId, pressedControlId);
            if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
        }
    }

    private static void persistPinToggle(net.minecraftforge.common.ForgeConfigSpec.BooleanValue value, boolean next) {
        try {
            if (AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded() && value != null) {
                value.set(next);
                AisysConfig.SPEC.save();
            }
        } catch (RuntimeException ignored) { }
    }

    static boolean pinShowGoal() {
        try {
            return AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()
                    ? AisysConfig.HUD_PIN_SHOW_GOAL.get() : pinShowGoalFallback;
        } catch (RuntimeException ignored) {
            return pinShowGoalFallback;
        }
    }

    static boolean pinShowTask() {
        try {
            return AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()
                    ? AisysConfig.HUD_PIN_SHOW_TASK.get() : pinShowTaskFallback;
        } catch (RuntimeException ignored) {
            return pinShowTaskFallback;
        }
    }

    static boolean pinShowChat() {
        try {
            return AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()
                    ? AisysConfig.HUD_PIN_SHOW_CHAT.get() : pinShowChatFallback;
        } catch (RuntimeException ignored) {
            return pinShowChatFallback;
        }
    }

    /** A dock click handled inside the HUD (filter tab, clear): the hold stays open. */
    public static final String NOTICE_LOCAL = "notices:local";

    /** Whether {@link #clickUnderMouse} returned a dock action that opens a page, to run with {@link #openCardTarget}. */
    public static boolean isCardAction(String action) {
        return HudNoticeDock.opensPage(action);
    }

    /** Whether {@link #clickUnderMouse} returned a message-box action. */
    public static boolean isComposeAction(String action) {
        return ACTION_COMPOSE.equals(action) || ACTION_COMPOSE_REFS.equals(action);
    }

    /** Updates hover highlights on the corner HUD notice dock & compact popup while Quick Chat is open. */
    public void updateQuickChatHover() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!enabled || current == null || current.isDisposed()) return;
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (at == null) {
                noticeDock.hover(current, null, null);
                setQuickChatDockHovered(current, false);
                return;
            }
            String hoveredNoticeId = null;
            if (quickChatNoticeOpen) {
                HudNoticeDock.Target target = noticeDock.targetAt(current, at.x, at.y);
                if (target != null) hoveredNoticeId = target.elementId();
            }
            noticeDock.hover(current, hoveredNoticeId, null);
            boolean dockHover = hoveredNoticeId == null
                    && (hitExpanded(AuiDom.byId(current, "noticeDock"), at, 4)
                    || hitExpanded(AuiDom.byId(current, "noticeLatestPreview"), at, 4));
            setQuickChatDockHovered(current, dockHover);
        }
    }

    private void setQuickChatDockHovered(Document current, boolean hovered) {
        if (quickChatDockHovered == hovered) return;
        quickChatDockHovered = hovered;
        Element preview = AuiDom.byId(current, "noticeLatestPreview");
        if (preview != null && "flex".equals(preview.getInlineStylePropertyValue("display"))) {
            HudPalette pal = HudPalette.current();
            inline(preview, "border", "1px solid " + (hovered ? pal.hairHot : pal.hairSoft));
            inline(preview, "border-left", "2px solid " + pal.amber);
        }
    }

    /**
     * Handles a left-click from Quick Chat against the corner HUD notice dock & compact popup.
     *
     * @return {@code ""} if consumed inside the HUD, a card/quest/goal action string if Quick Chat should
     *         close and open that target via {@link #openCardTarget(String)}, or {@code null} if outside
     */
    public String handleQuickChatClick() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!enabled || current == null || current.isDisposed()) return null;
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (at == null) return null;
            if (quickChatNoticeOpen) {
                HudNoticeDock.Target target = noticeDock.targetAt(current, at.x, at.y);
                if (target != null) {
                    if (noticeDock.runLocal(current, target.action())) {
                        noticeDock.renderCompactPopup(current, noticePhone(current), true);
                        tickNoticeDock(System.currentTimeMillis());
                        return "";
                    }
                    if (HudNoticeDock.ACTION_CLOSE.equals(target.action())) {
                        quickChatNoticeOpen = false;
                        noticeDock.hover(current, null, null);
                        noticeDock.renderCompactPopup(current, noticePhone(current), false);
                        return "";
                    }
                    if (isCardAction(target.action())) {
                        quickChatNoticeOpen = false;
                        noticeDock.hover(current, null, null);
                        noticeDock.renderCompactPopup(current, noticePhone(current), false);
                        return target.action();
                    }
                }
                Element list = AuiDom.byId(current, "noticeList");
                if (list != null && "flex".equals(list.getInlineStylePropertyValue("display"))
                        && hitExpanded(list, at, 0)) {
                    return "";
                }
            }
            if (hitExpanded(AuiDom.byId(current, "noticeDock"), at, 4)
                    || hitExpanded(AuiDom.byId(current, "noticeLatestPreview"), at, 4)) {
                quickChatNoticeOpen = !quickChatNoticeOpen;
                if (!quickChatNoticeOpen) noticeDock.hover(current, null, null);
                noticeDock.renderCompactPopup(current, noticePhone(current), quickChatNoticeOpen);
                return "";
            }
            return null;
        }
    }

    /** Scrolls the compact notice popup when the mouse wheel turns over {@code #noticeList}. */
    public boolean handleQuickChatScroll(double delta) {
        if (!quickChatNoticeOpen) return false;
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!enabled || current == null || current.isDisposed()) return false;
            Element list = AuiDom.byId(current, "noticeList");
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (list == null || at == null || !"flex".equals(list.getInlineStylePropertyValue("display"))) return false;
            Element.DOMRect box = list.getBoundingClientRect();
            if (box == null || !HudMouseTargets.contains(box.left, box.top, box.width, box.height, at.x, at.y)) {
                return false;
            }
            Element rows = AuiDom.byId(current, "noticeRows");
            Element target = rows != null ? rows : list;
            double next = Math.max(0.0, target.getScrollTop() - delta * 24.0);
            target.setScrollTop(next);
            return true;
        }
    }

    /** Closes the compact notice popup if open (e.g. on Escape in Quick Chat). */
    public boolean closeQuickChatNotices() {
        if (!quickChatNoticeOpen) return false;
        quickChatNoticeOpen = false;
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (current != null && !current.isDisposed()) {
                noticeDock.hover(current, null, null);
                noticeDock.renderCompactPopup(current, noticePhone(current), false);
            }
        }
        return true;
    }

    /** Opens the page for a dock row: a card, the unread cards, or a completed quest or goal. */
    public void openCardTarget(String action) {
        if (HudNoticeDock.opensPage(action)) HudNoticeDock.open(action);
    }

    /** Opens the Goals panel focused on the active goal route node (Opus Right Wing). */
    public void openDeckGoals() {
        HudCommandDeck.GoalSnapshot g = HudCommandDeck.GoalSnapshot.current();
        if (g.active() && !g.setId().isEmpty() && !g.goalId().isEmpty()) {
            com.minesystem.client.AisysPanels.open(com.minesystem.chat.PanelLink.GOALS, g.goalId(), g.setId());
        } else {
            com.minesystem.client.AisysPanels.open(com.minesystem.chat.PanelLink.GOALS, "", "");
        }
    }

    /** Opens the Quests panel focused on the tracked task (Opus Right Wing). */
    public void openDeckTasks() {
        Minecraft minecraft = Minecraft.getInstance();
        QuestStore owner = minecraft == null || minecraft.level == null ? null : QuestStore.forCurrentWorld();
        Quest selected = owner == null ? null : owner.trackedTask();
        com.minesystem.client.AisysPanels.open(
                com.minesystem.chat.PanelLink.QUESTS, selected != null ? selected.id : "", "");
    }

    /** Keep phone-mode banners queued for the whole raised/moving interval; release only at rest. */
    static boolean noticeToastDeferred(boolean otherwiseQuiet, boolean pickupActive) {
        return noticeToastDeferred(otherwiseQuiet, pickupActive, false, false);
    }

    static boolean noticeToastDeferred(boolean otherwiseQuiet, boolean pickupActive,
                                       boolean mouseHeld, boolean pickable) {
        // The hold event runs before the pick-up's first leg starts (that waits for the tick).
        return otherwiseQuiet || pickupActive || (mouseHeld && pickable);
    }

    /**
     * Runs the notice dock for this tick. A toast waits while a page covers the HUD, while a warning holds
     * the subtitles, and during layout editing; the counts still follow their stores. The heartbeat tells
     * the notice feed the dock is on screen, so completions come here instead of the chat bar.
     */
    private void tickNoticeDock(long now) {
        Document current = document;
        if (!enabled || current == null || current.isDisposed()) {
            com.minesystem.client.NoticeFeed.heartbeat(false);
            return;
        }
        Minecraft client = Minecraft.getInstance();
        boolean hidden = client != null && client.options != null && client.options.hideGui;
        com.minesystem.client.NoticeFeed.heartbeat(!hidden);
        Element hud = AuiDom.byId(current, "hud");
        boolean portraitShown = !subtitleMode() && hud != null && "1".equals(hud.getInlineStylePropertyValue("opacity"));
        boolean quiet = hidden || minecraftScreenOpen() || ordinarySubtitlesHeld || sentenceTimeline.alerting() || layoutEditing;
        if (!composePageOpen() && quickChatNoticeOpen) quickChatNoticeOpen = false;
        noticeDock.phone(noticePhone(current));
        // Compact corner-beside notice popup opens only when toggled inside Quick Chat.
        boolean listOpen = quickChatNoticeOpen && composePageOpen() && !layoutEditing;
        noticeDock.tick(current, normalisedCorner(), portraitShown, layout().notice(),
                noticeToastDeferred(quiet, false, false, false), listOpen, layoutEditing, now);
    }

    /** The phone as the notice dock needs it: on screen (in hand or at rest), or where the hidden one sits. */
    private HudNoticeDock.Phone noticePhone(Document current) {
        double vw = viewportWidth(current), vh = viewportHeight(current);
        Element pin = AuiDom.byId(current, "hudPin");
        boolean shown = pin != null && "flex".equals(pin.getInlineStylePropertyValue("display"));
        if (shown && pick == Pick.HELD && pickupBox != null) {
            // In Command Deck mode the Left Wing (#noticeList) always opens on the left of the Center Column.
            return new HudNoticeDock.Phone(pickupBox[0], pickupBox[1], pickupBox[2], pickupBox[3], true, true, 1);
        }
        if (shown) {
            Element.DOMRect box = pin.getBoundingClientRect();
            rememberRestPhone(current, pin, box);
            if (box != null && box.width > 0 && box.height > 0) {
                boolean right = box.left + box.width / 2.0 >= vw / 2.0;
                return new HudNoticeDock.Phone(box.left, box.top, box.width, box.height, true, false, right ? 1 : -1);
            }
        }
        HudLayoutState.Box saved = layout().pin();
        boolean right = saved == null ? !"left".equals(HudSettings.pinSide(AisysConfig.HUD_PIN_SIDE.get())
                .toLowerCase(java.util.Locale.ROOT)) : saved.left() + saved.width() / 2.0 >= 0.5;
        double width = effectivePinWidth(current, saved, pinIslandWidth(current));
        double left = saved == null ? (right ? vw - 12.0 - width : 12.0)
                : Math.max(0.0, Math.min(vw - width, saved.left() * vw));
        double height = restPhoneDocument == current ? restPhoneHeight : saved == null ? 0.0 : saved.height() * vh;
        double foot = saved == null ? vh - 12.0
                : Math.min(vh, Math.min(saved.top() * vh, Math.max(0.0, vh - height)) + height);
        return new HudNoticeDock.Phone(left, foot, width, 0.0, false, false, right ? 1 : -1);
    }

    private void rememberRestPhone(Document current, Element pin) {
        if (pin == null || pick != Pick.REST || "1".equals(pin.getAttribute("data-raised"))
                || !"flex".equals(pin.getInlineStylePropertyValue("display"))) return;
        rememberRestPhone(current, pin, pin.getBoundingClientRect());
    }

    private void rememberRestPhone(Document current, Element pin, Element.DOMRect rect) {
        if (pin == null || pick != Pick.REST || "1".equals(pin.getAttribute("data-raised"))) return;
        if (rect != null && Double.isFinite(rect.height) && rect.height > 0.0) {
            restPhoneDocument = current;
            restPhoneHeight = rect.height;
        }
    }

    /** True only while a subtitle line is actively revealing characters or its waveform is gliding to rest. */
    private boolean needsSubtitleFrame() {
        return shownSubtitleState == SubtitleState.SPEAKING && !revealInstant
                && ((revealDisplay != null && revealedPoints >= 0 && revealedPoints < revealTotalPoints) || waveSettling);
    }

    /** Advances the notice toast, active subtitle reveal/waveform and message box fade; zero work when idle. */
    public void frame() {
        Document current = document;
        if (!enabled || current == null || current.isDisposed()) return;
        boolean subFrame = needsSubtitleFrame();
        if (pick == Pick.REST && !noticeDock.needsFrame() && composeFadeFrom == 0L && !subFrame) return;
        try (Document.ContextScope overlayScope = overlayContext()) {
            current = document;
            if (!enabled || current == null || current.isDisposed()) return;
            long now = System.currentTimeMillis();
            if (pick != Pick.REST) stepPickup(now, false);
            if (subFrame) advanceSubtitleReveal(current, now);
            noticeDock.frame(current, now);
            // While the phone is up the box sits in it and is placed from the tick (it measures the slot).
            if (composeFadeFrom != 0L && pick == Pick.REST) renderCompose(now);
            settlePin(current, now);
        }
    }

    // ---- picking up the phone -----------------------------------------------------------------------------

    /** The 3-column Command Deck pickup is retired; the corner HUD stays parked at rest. */
    private boolean phonePickable() {
        return false;
    }

    /**
     * The phone's scale in hand: as large as fits {@link #PICKUP_HEIGHT_SHARE} of the height and
     * {@link #PICKUP_WIDTH_SHARE} of the width, at most {@link #PICKUP_MAX_SCALE}, rounded down to a step, and
     * never below its size at rest.
     */
    static double heldScale(double width, double height, double vw, double vh) {
        if (!(width > 0) || !(height > 0) || !(vw > 0) || !(vh > 0)) return 1.0;
        double fit = Math.min(PICKUP_MAX_SCALE, Math.min(PICKUP_HEIGHT_SHARE * vh / height, PICKUP_WIDTH_SHARE * vw / width));
        // Never smaller than at rest: the message box in its slot does not shrink below its rest size.
        return Math.max(1.0, Math.floor(fit / PICKUP_SCALE_STEP + 1e-9) * PICKUP_SCALE_STEP);
    }

    /** The phone's box in hand, {left, top, width, height}: Center Column of the 3-column Command Deck. */
    static double[] heldBox(double width, double height, double vw, double vh) {
        HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);
        return new double[]{m.xC(), m.y0(), m.centerW(), m.hD()};
    }

    /** The phone's transform (origin top-left): moved by ({@code dx}, {@code dy}) and scaled. */
    static String moveTransform(double dx, double dy, double scale) {
        return String.format(java.util.Locale.ROOT, "translate(%.1fpx, %.1fpx) scale(%.4f, %.4f)", dx, dy, scale, scale);
    }

    /** The phone at rest, written as a transform. */
    static final String REST_TRANSFORM = moveTransform(0.0, 0.0, 1.0);

    /** In hand: {@link #heldBox}, from its laid-out box ({@code left}, {@code top}, {@code width}, {@code height}). */
    static String heldTransform(double left, double top, double width, double height, double vw, double vh) {
        double[] box = heldBox(width, height, vw, vh);
        return String.format(java.util.Locale.ROOT, "translate(%.1fpx, %.1fpx) scale(%.4f, %.4f)",
                box[0] - left, box[1] - top, box[2] / width, box[3] / height);
    }

    /** {dx, dy, scale, lift} in hand. */
    static double[] heldPose(double left, double top, double width, double height, double vw, double vh) {
        double[] box = heldBox(width, height, vw, vh);
        return new double[]{box[0] - left, box[1] - top, 1.0, 1.0};
    }

    static double[] restPose() {
        return new double[]{0.0, 0.0, 1.0, 0.0};
    }

    /** Ease-out: quick to leave, gentle to arrive. */
    static double pickEase(double t) {
        double u = 1.0 - Math.max(0.0, Math.min(1.0, t));
        return 1.0 - u * u * u;
    }

    /**
     * The pose {@code t} of the way (0..1, eased) from {@code from} to {@code to}. Position and lift move
     * smoothly; the scale snaps to the nearest {@link #PICKUP_SCALE_STEP}, ending exactly on {@code to}'s.
     */
    static double[] pickPose(double[] from, double[] to, double t) {
        double e = pickEase(t);
        double[] pose = new double[4];
        for (int i = 0; i < 4; i++) pose[i] = from[i] + (to[i] - from[i]) * e;
        pose[2] = t >= 1.0 ? to[2] : Math.max(PICKUP_SCALE_STEP, Math.round(pose[2] / PICKUP_SCALE_STEP) * PICKUP_SCALE_STEP);
        return pose;
    }

    /** The phone's measured laid-out top while raised, retaining its rest anchoring. */
    private double pickLayoutTop(double height) {
        return pickByFoot ? pickFoot - height : pickTop;
    }

    private double[] pickHeldPose(Document current) {
        double height = pickHeight;
        return heldPose(pickLeft, pickLayoutTop(height), pickWidth, height, viewportWidth(current), viewportHeight(current));
    }

    /**
     * Moves the pick-up on: starts it, draws the running leg's pose for this moment, turns round when the key
     * is pressed or let go mid-way, and lands it. Called each frame and each tick. From a frame
     * ({@code fromTick} false) it only writes the transform and two opacities: everything that measures the
     * overlay or re-lays it out (starting, keeping the phone fitted in hand, landing, the message box and the
     * notice list) waits for the client tick, at most 50 ms later.
     */
    private void stepPickup(long now, boolean fromTick) {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        boolean pickable = phonePickable();
        boolean want = false;
        if (pick == Pick.REST) {
            if (want && fromTick) beginPickup(current, now);
            return;
        }
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin == null || !pickable) {
            if (fromTick) landPickup(current, now);
            return;
        }
        long in = now - pickAt;
        switch (pick) {
            case UP -> {
                if (!want) {
                    pickLeg(current, Pick.DOWN, now, fromTick);
                } else if (fromTick && in >= PICKUP_UP_MS) {
                    drawPick(current, pin, 1.0);
                    pick = Pick.HELD;
                    pickCheckAt = now;
                    // In hand: the message box and the notice list come up (from the tick, which measures).
                    renderCompose(now);
                    tickNoticeDock(now);
                } else {
                    // Frames may draw the endpoint, but the tick owns the UP -> HELD settle and its layout work.
                    drawPick(current, pin, in / (double) PICKUP_UP_MS);
                }
            }
            case HELD -> {
                if (!want) pickLeg(current, Pick.DOWN, now, fromTick);
                else if (fromTick && now - pickCheckAt >= 250L) {
                    pickCheckAt = now;
                    keepHeld(current, pin);
                }
            }
            case DOWN -> {
                if (want) {
                    pickLeg(current, Pick.UP, now, fromTick);
                } else if (in >= PICKUP_DOWN_MS) {
                    drawPick(current, pin, 1.0);
                    if (fromTick) landPickup(current, now);
                } else {
                    drawPick(current, pin, in / (double) PICKUP_DOWN_MS);
                }
            }
            default -> { }
        }
    }

    /** Starts a leg from wherever the phone is drawn now: up into the hand, or down to its place. */
    private void pickLeg(Document current, Pick next, long now, boolean fromTick) {
        pickFrom = pickNow.clone();
        pickTo = next == Pick.UP ? pickHeldPose(current) : restPose();
        pickWaveFrom = pickWaveNow;
        pickWaveTo = next == Pick.UP ? 1.0 : 0.0;
        pick = next;
        pickAt = now;
        if (next != Pick.DOWN) return;
        // An empty box goes with the phone rather than lingering under the subtitle.
        if (!mouseMode && composeDraft().isEmpty() && composeReferences() == 0) composeFadeFrom = 0L;
        if (!composerEnabled() || composePageOpen()) {
            Element box = AuiDom.byId(current, "hudCompose");
            composeVisible = false;
            inline(box, "display", "none");
        }
        if (fromTick) tickNoticeDock(now);
    }

    /** Maps eased pickup progress {@code p} back to linear wave progress {@code u} in [0, 1]. */
    static double waveProgress(double p) {
        return waveProgress(p, false);
    }

    /** Maps eased pickup progress {@code p} back to linear wave progress {@code u} in [0, 1] for open or retract. */
    static double waveProgress(double p, boolean goingDown) {
        double cp = Math.max(0.0, Math.min(1.0, p));
        if (goingDown) {
            return Math.max(0.0, Math.min(1.0, Math.cbrt(cp)));
        }
        return Math.max(0.0, Math.min(1.0, 1.0 - Math.cbrt(Math.max(0.0, 1.0 - cp))));
    }

    /** Smooth deceleration curve for each panel's Right-to-Left open wave. */
    static double easeWave(double w) {
        return easeWave(w, false);
    }

    /** Smooth curve for each panel's wave: out-cubic on open, smoothstep on retract. */
    static double easeWave(double w, boolean goingDown) {
        double c = Math.max(0.0, Math.min(1.0, w));
        return goingDown ? c * c * (3.0 - 2.0 * c) : 1.0 - Math.pow(1.0 - c, 3.0);
    }

    /** Draws the running leg {@code t} of the way: pure GPU transform on Deck pose, rgba dim & wings. */
    private void drawPick(Document current, Element pin, double t) {
        double[] pose = pickPose(pickFrom, pickTo, t);
        pickNow = pose;
        double p = pose[3];
        boolean goingDown = pick == Pick.DOWN;
        double u;
        if (pickWaveFrom != pickWaveTo) {
            u = Math.max(0.0, Math.min(1.0, pickWaveFrom + (pickWaveTo - pickWaveFrom) * Math.max(0.0, Math.min(1.0, t))));
            pickWaveNow = u;
        } else {
            u = waveProgress(p, goingDown);
        }
        double vw = pickViewportWidth > 0 ? pickViewportWidth : viewportWidth(current);
        double vh = pickViewportHeight > 0 ? pickViewportHeight : viewportHeight(current);
        HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);

        double wC = Math.max(0.0, Math.min(1.0, (u - 0.20) / 0.54));
        double eC = easeWave(wC, goingDown);
        inline(pin, "display", wC > 0.0 ? "flex" : "none");
        if (wC >= 1.0) {
            inline(pin, "transform", "none");
        } else {
            double dx = 150.0 * (1.0 - eC);
            double curS = 0.95 + 0.05 * eC;
            inline(pin, "transform", String.format(java.util.Locale.ROOT,
                    "translate(%.1fpx, 0.0px) scale(%.4f, %.4f)", dx, curS, curS));
        }

        HudPalette pal = HudPalette.current();
        Element dim = AuiDom.byId(current, "hudDim");
        inline(dim, "display", u > 0.0 || pick == Pick.UP ? "block" : "none");
        inline(dim, "opacity", "1");
        inline(dim, "background", pal.dimRgba(u));
        Element subtitle = AuiDom.byId(current, "hudSubtitle");
        if (subtitle != null) {
            inline(subtitle, "opacity", "1");
            if (u > 0.15) inline(subtitle, "display", "none");
        }
        noticeDock.applyPickupWave(current, u, goingDown);
        HudCommandDeck.applyRightWingPickupWave(current, m, u, goingDown);
        applyComposePickup(current, wC, eC, pal);
    }

    private void applyComposePickup(Document current, double wC, double eC, HudPalette pal) {
        Element box = AuiDom.byId(current, "hudCompose");
        if (box == null) return;
        if (!composerEnabled() || composePageOpen() || minecraftScreenOpen() || layoutEditing) {
            composeVisible = false;
            inline(box, "display", "none");
            return;
        }
        if (wC <= 0.0) {
            composeVisible = false;
            inline(box, "display", "none");
            return;
        }
        if (pickComposeBox != null) {
            inline(box, "font-size", px(pickComposeBox[0]));
            inline(box, "width", px(pickComposeBox[1]));
            inline(box, "left", px(pickComposeBox[2]));
            inline(box, "top", px(pickComposeBox[3]));
            inline(box, "bottom", "auto");
        }
        inline(box, "background", pal.glass);
        inline(box, "border", pal.hair);
        inline(box, "box-shadow", pal.shWing);
        inline(box, "opacity", "1");
        inline(box, "display", "flex");
        composeVisible = true;
        if (wC < 1.0) {
            double dx = 150.0 * (1.0 - eC);
            double curS = 0.95 + 0.05 * eC;
            inline(box, "transform", String.format(java.util.Locale.ROOT,
                    "translate(%.1fpx, 0.0px) scale(%.4f, %.4f)", dx, curS, curS));
        } else {
            inline(box, "transform", "none");
        }
    }

    private static String opacity(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", Math.max(0.0, Math.min(1.0, value)));
    }

    private void showPickupSlot(Document current, boolean shown) {
        if (shown == pickupSlotShown) return;
        pickupSlotShown = shown;
        inline(AuiDom.byId(current, "pinComposeSlot"), "display", shown ? "block" : "none");
    }

    /** Measures the phone once, at rest, and starts it towards the middle. */
    private void beginPickup(Document current, long now) {
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin == null || !"flex".equals(pin.getInlineStylePropertyValue("display"))) return;
        double vw = viewportWidth(current), vh = viewportHeight(current);
        if (!(vw > 0) || !(vh > 0)) return;
        String top = pin.getInlineStylePropertyValue("top");

        // Measure with the composer slot already in the phone: its actual native height, not a guessed
        // addition, determines the start pose and the held scale.
        showPickupSlot(current, true);
        try {
            current.flushPendingStyleUpdates();
            if (current.hasPendingRenderState()) current.commitRenderState();
        } catch (RuntimeException unavailable) {
            showPickupSlot(current, false);
            return;
        }
        Element.DOMRect rect = pin.getBoundingClientRect();
        if (rect == null || !(rect.width > 0) || !(rect.height > 0)) {
            showPickupSlot(current, false);
            return;
        }
        pickLeft = rect.left;
        pickTop = rect.top;
        pickWidth = rect.width;
        pickHeight = rect.height;
        pickFoot = rect.top + rect.height;
        pickByFoot = top == null || top.isBlank() || "auto".equals(top.trim());
        pickViewportWidth = vw;
        pickViewportHeight = vh;
        pickupBox = heldBox(pickWidth, pickHeight, vw, vh);
        pickupScale = pickupBox[2] / pickWidth;
        HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);
        lastDrawnPinW = m.centerW();
        lastDrawnPinH = m.hD();
        lastDeckWingSignature = null;
        deckContentActive = true;

        pin.setAttribute("data-raised", "1");
        inline(pin, "transition", "none");
        inline(pin, "transform-origin", "0px 0px");
        inline(pin, "left", px(m.xC()));
        inline(pin, "top", px(m.y0()));
        inline(pin, "right", "auto");
        inline(pin, "bottom", "auto");
        inline(pin, "width", px(m.centerW()));
        inline(pin, "height", px(m.hD()));
        inline(pin, "border-radius", "14px");
        applyDeckContentMode(current, true);
        pickComposeBox = null;
        Element slotEl = AuiDom.byId(current, "pinComposeSlot");
        if (slotEl != null) {
            try {
                current.flushPendingStyleUpdates();
                if (current.hasPendingRenderState()) current.commitRenderState();
                Element.DOMRect slot = slotEl.getBoundingClientRect();
                if (slot != null && slot.width > 0 && slot.height > 0) {
                    pickComposeBox = composeSlotBox(slot.left, slot.top, slot.width, slot.height, 1.0);
                }
            } catch (RuntimeException ignored) { }
        }

        Element dim = AuiDom.byId(current, "hudDim");
        inline(dim, "transition", "none");
        inline(dim, "opacity", "1");
        inline(dim, "background", "rgba(4, 6, 14, 0.000)");
        inline(dim, "display", "block");
        inline(AuiDom.byId(current, "hudSubtitle"), "transition", "none");
        pickNow = restPose();
        pickWaveNow = 0.0;
        pickLeg(current, Pick.UP, now, true);
        drawPick(current, pin, 0.0);
    }

    /** Refit only on the tick's bounded check: viewport changes matter even when content height is stable. */
    private void keepHeld(Document current, Element pin) {
        double width = pin.getOffsetWidth(), height = pin.getOffsetHeight();
        double vw = viewportWidth(current), vh = viewportHeight(current);
        if (!(width > 0.0) || !(height > 0.0) || !(vw > 0.0) || !(vh > 0.0)) return;
        boolean sameViewport = pickViewportWidth == vw && pickViewportHeight == vh;
        if (deckContentActive) {
            if (sameViewport) return;
            refitHeldGeometry(current, pin, pickWidth, pickHeight, vw, vh);
            return;
        }
        if (sameViewport && Math.abs(width - pickWidth) < 0.5
                && Math.abs(height - pickHeight) < 0.5) return;
        if (Math.abs(width - pickWidth) >= 0.5 || Math.abs(height - pickHeight) >= 0.5) {
            // Re-measure authoritatively in current's context before refitting: DevTools or another
            // 16px document inspecting #hudPin outside avatar.html's context can poison RenderElement/Box caches.
            remeasurePinInContext(current, pin);
            width = pin.getOffsetWidth();
            height = pin.getOffsetHeight();
            if (!(width > 0.0) || !(height > 0.0)) return;
            if (pickViewportWidth == vw && pickViewportHeight == vh && Math.abs(width - pickWidth) < 0.5
                    && Math.abs(height - pickHeight) < 0.5) return;
        }
        refitHeldGeometry(current, pin, width, height, vw, vh);
    }

    /** Back at rest: every inline the pick-up wrote is cleared, and the phone is fitted again. */
    private void landPickup(Document current, long now) {
        pick = Pick.REST;
        pickupBox = null;
        pickComposeBox = null;
        pickupScale = 1.0;
        lastDrawnPinW = -1.0;
        lastDrawnPinH = -1.0;
        lastDeckWingSignature = null;
        deckContentActive = false;
        pickFrom = restPose();
        pickTo = restPose();
        pickNow = restPose();
        pickWaveFrom = 0.0;
        pickWaveTo = 0.0;
        pickWaveNow = 0.0;
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin != null) {
            inline(pin, "transition", "none");
            inline(pin, "transform", "none");
            inline(pin, "border-radius", "12px");
            pin.setAttribute("data-raised", "0");
        }
        applyDeckContentMode(current, false);
        for (String id : new String[]{"pinGoal", "pinTask", "pinMessages", "pinDeckRibbon", "noticeDock"}) {
            inline(AuiDom.byId(current, id), "opacity", "1");
        }
        noticeDock.applyPickup(current, 0.0, true);
        HudCommandDeck.applyRightWingPickup(current, null, 0.0, true);
        // Whatever the hold learned before it was lifted is dropped; the next rest layout re-baselines it.
        releasePinHold(current);
        showPickupSlot(current, false);
        Element dim = AuiDom.byId(current, "hudDim");
        inline(dim, "transition", "none");
        inline(dim, "opacity", "1");
        inline(dim, "background", "rgba(4, 6, 14, 0.000)");
        inline(dim, "display", "none");
        Element subtitle = AuiDom.byId(current, "hudSubtitle");
        if (subtitle != null) {
            inline(subtitle, "transition", "none");
            inline(subtitle, "opacity", "1");
            placeSubtitle(current, subtitle);
        }
        if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
        renderCompose(now);
        tickNoticeDock(now);
    }

    /** Recent messages live in Quick Chat; keep #pinMessages hidden in the corner HUD. */
    private void settlePin(Document current, long now) {
        inline(AuiDom.byId(current, "pinMessages"), "display", "none");
    }

    // ---- floating message box -----------------------------------------------------------------------

    /** Whether the message box / Quick Chat is available at all: switched on, and a conversation to send into. */
    public boolean composerEnabled() {
        boolean on;
        try {
            on = AisysConfig.HUD_COMPOSER.get();
        } catch (RuntimeException notLoaded) {
            on = true;
        }
        return on && enabled && boundStore != null;
    }

    /** The draft shared with the chat page: its text and how many references it holds. */
    private String composeDraft() {
        String text = com.minesystem.client.ChatDrafts.recall(boundStore);
        return text == null ? "" : text.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private int composeReferences() {
        ChatStore store = boundStore;
        if (store == null) return 0;
        try {
            return com.minesystem.chat.reference.ReferenceDrafts.recall(store, store.historyEpoch()).size();
        } catch (RuntimeException unavailable) {
            return 0;
        }
    }

    /** The compose page closed (sent, Escape, or a click outside): an empty box counts down from here. */
    public void composeClosed() {
        composeFadeFrom = System.currentTimeMillis();
        composePageFraction = 0.0;
    }

    /** The compose page's field height as a fraction of its viewport, so the subtitle clears it as it grows. */
    public void composePageHeight(double fraction) {
        composePageFraction = Double.isFinite(fraction) && fraction > 0 ? fraction : 0.0;
    }

    /**
     * Draws this overlay under the compose page. AUI's overlay pass skips every overlay while a page is
     * open, so without this the subtitle and pinned window vanished the moment the player started typing.
     * The document is manually rendered meanwhile, which also keeps it out of the page's cursor and input.
     */
    public void drawUnderComposePage(net.minecraft.client.gui.GuiGraphics graphics) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            Minecraft client = Minecraft.getInstance();
            if (!shouldDrawUnderCompose(enabled, current == null || current.isDisposed(), composePageOpen(),
                    client != null && client.options != null && client.options.hideGui) || graphics == null) return;
            syncInputParticipation();
            com.sighs.apricityui.render.Base.drawOverlayDocument(graphics.pose(), current);
            graphics.flush();
        }
    }

    public static boolean shouldDrawUnderCompose(boolean enabled, boolean disposed, boolean composing, boolean hideGui) {
        return enabled && !disposed && composing && !hideGui;
    }
    public static boolean overlayManuallyRendered(boolean screenOpen, boolean composing) {
        return screenOpen || composing;
    }
    /** The message box's opacity now, or null when it is hidden. Pure, for the tests. */
    static String composeOpacity(boolean mouseMode, boolean hasDraft, long fadeFrom, long now) {
        if (mouseMode) return "1";
        if (hasDraft) return COMPOSE_PARKED_OPACITY;
        if (fadeFrom == 0L) return null;
        long t = now - fadeFrom;
        if (t < COMPOSE_LINGER_MS) return "1";
        if (t < COMPOSE_LINGER_MS + COMPOSE_FADE_MS)
            return String.format(java.util.Locale.ROOT, "%.2f", 1.0 - (t - COMPOSE_LINGER_MS) / (double) COMPOSE_FADE_MS);
        return null;
    }

    /**
     * Shows, parks, counts down or hides the message box. Held mouse key: fully shown. A draft (text or
     * references): parked, 78% and a sky border, until it is sent or cleared. Otherwise it lingers three
     * seconds (the line along its foot shrinks) and fades. Hidden under pages - the compose page draws its own
     * box in the same place - and while the layout is edited.
     */
    private void renderCompose(long now) {
        Document current = document;
        Element box = current == null || current.isDisposed() ? null : AuiDom.byId(current, "hudCompose");
        if (box == null) return;
        // Quick Chat opens directly via Y (HudComposeScreen); #hudCompose stays permanently hidden.
        composeFadeFrom = 0L;
        composeVisible = false;
        inline(box, "display", "none");
    }

    /** How far the subtitle (and the chip that follows it) moves up to clear the message box. */
    private double composeLift(Document current) {
        // In the picked-up phone the box (and the compose page over it) is nowhere near the subtitle.
        if (pick != Pick.REST) return 0.0;
        // The compose page's field sits where the box was, so the lift holds while it is open.
        if (composePageOpen()) {
            double page = composePageFraction * viewportHeight(current);
            double height = page > 0 ? page : composeHeight;
            if (height > 0) return height + 6.0;
        }
        if (!composeVisible) return 0.0;
        Element box = AuiDom.byId(current, "hudCompose");
        Element.DOMRect rect = box == null ? null : box.getBoundingClientRect();
        HudLayoutState.Anchor anchor = layout().subtitle();
        double height = rect != null && rect.height > 0 ? rect.height : 2.8 * 9.0 * (anchor == null ? 1.0 : anchor.scale()) + 2.0;
        return height + 6.0;
    }

    /** Fits the floating composer within its measured phone slot, including unusually narrow viewports. */
    static double[] composeSlotBox(double left, double top, double width, double height, double scale) {
        if (!(width > 0.0) || !(height > 0.0) || !(scale > 0.0)) return new double[]{0.0, 0.0, left, top};
        double font = Math.min(9.0 * scale, height / 2.8);
        double inset = Math.min(0.9 * font, width / 2.0);
        double boxHeight = Math.min(height, 2.8 * font);
        return new double[]{font, Math.max(0.0, width - 2.0 * inset), left + inset,
                top + Math.max(0.0, (height - boxHeight) / 2.0)};
    }

    private void rememberComposeBoxFraction(Document current, Element.DOMRect rect, double vw, double vh) {
        if (current == null || rect == null || !(rect.width > 0.0) || !(rect.height > 0.0)
                || !(vw > 0.0) || !(vh > 0.0)) return;
        composeBoxDocument = current;
        composeBoxViewportWidth = vw;
        composeBoxViewportHeight = vh;
        lastComposeBoxFraction = new double[]{rect.left / vw, rect.top / vh, rect.width / vw, rect.height / vh};
    }

    /**
     * The message box's box as fractions of the overlay viewport (left, top, width, height), for the compose
     * page to draw its text field in the same place; while the phone is in hand, retain the last visible box
     * after the overlay composer has been hidden.
     */
    public double[] composeBoxFraction() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            Element box = current == null || current.isDisposed() ? null : AuiDom.byId(current, "hudCompose");
            Element.DOMRect rect = box == null ? null : box.getBoundingClientRect();
            double vw = viewportWidth(current), vh = viewportHeight(current);
            if (rect != null && rect.width > 0 && rect.height > 0 && vw > 0 && vh > 0) {
                rememberComposeBoxFraction(current, rect, vw, vh);
                return lastComposeBoxFraction.clone();
            }
            if (pick == Pick.HELD && pickupBox != null && composeBoxDocument == current
                    && lastComposeBoxFraction != null) {
                if (composeBoxViewportWidth != vw || composeBoxViewportHeight != vh)
                    return resizedComposeBoxFraction(current, vw, vh);
                return lastComposeBoxFraction.clone();
            }
            return null;
        }
    }

    /** Resize may reach the compose page before the next HUD frame; update only the raised geometry. */
    private double[] resizedComposeBoxFraction(Document current, double vw, double vh) {
        if (current == null || current.isDisposed() || !(vw > 0.0) || !(vh > 0.0)) return null;
        Element pin = AuiDom.byId(current, "hudPin"), slot = AuiDom.byId(current, "pinComposeSlot");
        if (pin == null || slot == null) return null;
        double width = pin.getOffsetWidth(), height = pin.getOffsetHeight();
        if (!(width > 0.0) || !(height > 0.0)) return null;
        if (pickWidth > 0.0 && pickHeight > 0.0
                && (Math.abs(width - pickWidth) >= 0.5 || Math.abs(height - pickHeight) >= 0.5)) {
            remeasurePinInContext(current, pin);
            width = pin.getOffsetWidth();
            height = pin.getOffsetHeight();
            if (!(width > 0.0) || !(height > 0.0)) return null;
        }
        refitHeldGeometry(current, pin, width, height, vw, vh);
        Element.DOMRect rect = slot.getBoundingClientRect();
        if (rect == null || !(rect.width > 0.0) || !(rect.height > 0.0)) return null;
        double[] fitted = composeSlotBox(rect.left, rect.top, rect.width, rect.height, 1.0);
        lastComposeBoxFraction = new double[]{fitted[2] / vw, fitted[3] / vh, fitted[1] / vw,
                Math.min(rect.height, 2.8 * fitted[0]) / vh};
        composeBoxViewportWidth = vw;
        composeBoxViewportHeight = vh;
        return lastComposeBoxFraction.clone();
    }

    /** Shared by held ticks and compose-page resize; never publishes the whole overlay or saves preferences. */
    private void refitHeldGeometry(Document current, Element pin, double width, double height, double vw, double vh) {
        if (!deckContentActive) {
            String left = pin.getInlineStylePropertyValue("left"), top = pin.getInlineStylePropertyValue("top");
            double x = left == null || left.isBlank() || "auto".equals(left.trim())
                    ? vw - parsePx(pin.getInlineStylePropertyValue("right")) - width : parsePx(left);
            pickByFoot = top == null || top.isBlank() || "auto".equals(top.trim());
            double y = pickByFoot ? vh - parsePx(pin.getInlineStylePropertyValue("bottom")) - height : parsePx(top);
            pickLeft = x;
            pickTop = y;
            pickFoot = y + height;
            pickWidth = width;
            pickHeight = height;
        }
        pickupBox = heldBox(pickWidth, pickHeight, vw, vh);
        pickupScale = pickupBox[2] / Math.max(1.0, pickWidth);
        pickViewportWidth = vw;
        pickViewportHeight = vh;
        if (deckContentActive) {
            HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);
            inline(pin, "left", px(m.xC()));
            inline(pin, "top", px(m.y0()));
            inline(pin, "width", px(m.centerW()));
            inline(pin, "height", px(m.hD()));
        }
        double[] held = heldPose(pickLeft, pickLayoutTop(pickHeight), pickWidth, pickHeight, vw, vh);
        pickFrom = held;
        pickTo = held;
        pickNow = held;
        inline(pin, "transition", "none");
        drawPick(current, pin, 1.0);
    }

    /** Scrolls the pinned window when the wheel turns over it. */
    public boolean scrollUnderMouse(double delta) {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            if (!mouseMode || !pinned || current == null || current.isDisposed()) return false;
            int direction = HudMouseTargets.scrollDirection(delta);
            Element pin = AuiDom.byId(current, "hudPin");
            com.sighs.apricityui.layout.Position at = current.getMouseDocumentPosition();
            if (direction == 0 || pin == null || at == null) return false;
            Element.DOMRect box = pin.getBoundingClientRect();
            if (!HudMouseTargets.contains(box.left, box.top, box.width, box.height, at.x, at.y)) return false;
            scrollPin(direction);
            return true;
        }
    }

    /**
     * Marks a reply read once the subtitle has played it to the end.
     *
     * <p>In subtitle mode the reply has then been presented in full on the HUD (or in the pinned window,
     * which lists it), so an unread count would only repeat what the player just read. Not acknowledged:
     * bubble mode (it shows a truncated preview), a reply any of whose lines came due behind a page, a held,
     * interrupted or cleared timeline, and turns that stored no spoken reply. Spoken replies are still
     * acknowledged by the voice after real audio; acknowledging the same object again is harmless.
     */
    private void acknowledgePresentedReply() {
        if (!readAckPending || !subtitleMode() || activeTimelineReplyId == Long.MIN_VALUE
                || activeTimelineReplyId != endedTimelineReplyId
                || !sentenceTimeline.presentedAll(activeTimelineReplyId)) return;
        readAckPending = false;
        int displayedReplies = visibleReplyIds.size();
        visibleReplyIds.clear();
        ChatStore store = boundStore;
        if (subtitleMissed || store == null) return;
        if (displayedReplies > 0) {
            store.markRecentSpokenRepliesRead(displayedReplies);
            return;
        }
        JsonObject latest = store.latestSpokenReply();
        if (latest != null && latest != readBaseline) store.markReplyRead(latest);
    }

    /**
     * name-plus-dots frame the bubble used), or that the microphone is hearing the player. Subtitle mode
     * only; it remains visible while the pinned window is open and is hidden behind pages. It sits above
     * the subtitle when one is showing.
     */
    private void renderChip() {
        Document current = document;
        Element chip = AuiDom.byId(current, "hudChip");
        if (chip == null) return;
        String text = null;
        // Only without the pinned window, which has its own working line; with the window always on, the
        // chip no longer shows.
        if (!pinShown() && !minecraftScreenOpen()) {
            if (phase == Phase.WORKING) {
                String name = speakerName();
                String frame = indicatorFrame(shownDoing, dotFrame);
                text = name.isBlank() ? frame : name + "：" + frame;
            } else if (System.currentTimeMillis() < chipListeningUntil) {
                text = Component.translatable("minesystem.voice.listeningShort").getString();
            }
        }
        if (text == null && layoutEditing && !pinShown()) {
            String name = speakerName();
            String frame = indicatorFrame(null, 2);
            text = name.isBlank() ? frame : name + "：" + frame;
        }
        if (text == null) {
            inline(chip, "display", "none");
            inlinePaint(AuiDom.byId(current, "hudChipIcon"), "animation", "none");
            shownChip = null;
            return;
        }
        if (!text.equals(shownChip)) {
            text(AuiDom.byId(current, "hudChipText"), text);
            shownChip = text;
        }
        placeChip(current, chip, layout(), composeLift(current));
        inlinePaint(AuiDom.byId(current, "hudChipIcon"), "animation", "hud-chip-twirl 1.6s ease-in-out infinite");
        inline(chip, "display", "flex");
    }

    /**
     * The phone's live terminal line while a turn is in flight: a spinner, the tool (or "thinking") and its
     * dots; or the listening label. Hidden while folded and behind a page.
     */
    private void renderPinWorking() {
        Document current = document;
        boolean covered = minecraftScreenOpen();
        boolean folded = pinChatFolded();
        boolean eligible = pinShown() && !folded && !covered;
        long now = System.currentTimeMillis();
        boolean listening = now < chipListeningUntil;
        String value = pinWorkingText(eligible, covered, phase, listening,
                speakerName(), shownDoing, dotFrame,
                Component.translatable("minesystem.voice.listeningShort").getString());
        String bgWork = eligible && phase != Phase.WORKING ? currentBackgroundWorkLabel() : null;
        if (!eligible) clearPinWorkingHold();
        if (value != null) {
            lastPinWorkingAt = now;
            pinWorkingTag = phase == Phase.WORKING ? workingLabel() : value;
            pinWorkingDots = phase == Phase.WORKING ? DOTS[Math.floorMod(dotFrame, DOTS.length)] : "";
        } else if (bgWork != null) {
            if (!bgWork.equals(shownBgWork)) {
                shownBgWork = bgWork;
                bgDotFrame = 0;
                bgDotStepAt = now + DOT_STEP_MS;
            } else if (now >= bgDotStepAt) {
                bgDotFrame = (bgDotFrame + 1) % DOTS.length;
                bgDotStepAt = now + DOT_STEP_MS;
            }
            lastPinWorkingAt = now;
            pinWorkingTag = bgWork;
            pinWorkingDots = DOTS[Math.floorMod(bgDotFrame, DOTS.length)];
            value = indicatorFrame(bgWork, bgDotFrame);
        } else {
            shownBgWork = null;
        }
        // Keep ordinary transient gaps smooth, but never carry a row across a fold or covering page.
        boolean held = shouldHoldPinWorking(shownPinWorking != null, lastPinWorkingAt, now, eligible);
        if (!held) shownPinWorking = value;
        renderPinWorkingState(current, value != null || held, pinWorkingTag, pinWorkingDots);
        holdPinHeight(current);
    }

    /**
     * The phone sizes to its content, so every row that comes and goes - the working line, the notice dock, a
     * two-line message - moved its free edge: the phone jumped. It now keeps a slightly taller height it has had
     * (as min-height) until its width or the tracked task changes, but never more than
     * {@link #PIN_HOLD_SLACK_PX} above its content, and only a height seen on two ticks in a row.
     * Reads the last layout only; nothing is committed here (this runs every tick).
     */
    private void holdPinHeight(Document current) {
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin == null || "1".equals(pin.getAttribute("data-raised"))) return;
        if (!pinShown() || layoutEditing) {
            if (pinHeldHeight > 0 || pinHoldCandidate > 0) {
                inline(pin, "min-height", "0px");
                pinHeldHeight = 0;
                pinHoldCandidate = 0;
            }
            return;
        }
        // Behind a page the overlay is not laid out by itself, and its rem sizes may have been resolved against
        // the covering page's root: a height read then is not the phone's. Never ratchet the hold from it, nor
        // while the phone is (or is on its way) in hand or the message page is open over it: those layouts carry
        // the composer slot and another page's sizes, and a height learned there was kept for good.
        if (!pinHoldMayGrow(minecraftScreenOpen(), composePageOpen(), pick == Pick.REST && !pickupSlotShown)) return;
        double width = pinWidth(current);
        String structure = pinHoldStructureSignature(current);
        if (Math.abs(width - pinHeldWidth) >= 0.5
                || pinnedTaskRevision != pinHeldTaskRevision
                || !Objects.equals(pinnedTaskText, pinHeldTaskText)
                || !Objects.equals(lastGoalSignature, pinHeldGoalSignature)
                || !structure.equals(pinHeldStructure)) {
            pinHeldWidth = width;
            pinHeldTaskRevision = pinnedTaskRevision;
            pinHeldTaskText = pinnedTaskText;
            pinHeldGoalSignature = lastGoalSignature;
            pinHeldStructure = structure;
            pinHeldHeight = 0;
            pinHoldCandidate = 0;
            inline(pin, "min-height", "0px");
            return;
        }
        // The phone's own content, read from the body's foot: the held min-height stretches the phone's frame
        // but not its body (native layout), so this is the natural height whatever is held.
        Element body = AuiDom.byId(current, "pinBody");
        Element.DOMRect rect = pin.getBoundingClientRect();
        Element.DOMRect inner = body == null ? null : body.getBoundingClientRect();
        if (rect == null || inner == null) return;
        double content = inner.top + inner.height - rect.top;
        if (!Double.isFinite(content) || !(content > 0.0) || !Double.isFinite(rect.height)) return;
        if (pinHeldHeight <= 0.0) pinHoldFoot = Math.min(16.0, Math.max(0.0, rect.height - content));
        double natural = content + pinHoldFoot;
        double[] next = pinHoldStep(pinHeldHeight, natural, pinHoldCandidate);
        if (next[0] != pinHeldHeight) {
            // Re-measure authoritatively in current's context before ratcheting pinHeldHeight,
            // so a foreign 16px DevTools cache cannot inflate min-height to 600+px.
            remeasurePinInContext(current, pin);
            rect = pin.getBoundingClientRect();
            inner = body == null ? null : body.getBoundingClientRect();
            if (rect == null || inner == null) return;
            content = inner.top + inner.height - rect.top;
            if (!Double.isFinite(content) || !(content > 0.0) || !Double.isFinite(rect.height)) return;
            if (pinHeldHeight <= 0.0) pinHoldFoot = Math.min(16.0, Math.max(0.0, rect.height - content));
            natural = content + pinHoldFoot;
            next = pinHoldStep(pinHeldHeight, natural, pinHoldCandidate);
        }
        pinHoldCandidate = next[1];
        if (next[0] == pinHeldHeight) return;
        if (pinHeldHeight > 0 && Math.abs(next[0] - pinHeldHeight) > PIN_HOLD_JUMP_LOG_PX) {
            // A step this large is not a row coming or going; leave a trace for the next field report.
            Minecraft minecraft = Minecraft.getInstance();
            LOGGER.info("[minesystem] phone height hold {} -> {} (frame {}, viewport {}, screen {}, phase {}, rows {})",
                    Math.round(pinHeldHeight), Math.round(next[0]), Math.round(rect.height), Math.round(viewportHeight(current)),
                    minecraft == null || minecraft.screen == null ? "-" : minecraft.screen.getClass().getSimpleName(),
                    phase, pinSnapshot == null ? 0 : pinSnapshot.size());
        }
        pinHeldHeight = next[0];
        inline(pin, "min-height", pinHeldHeight > 0 ? px(pinHeldHeight) : "0px");
    }

    /** A held-height step larger than this is logged: more than a couple of log lines at once. */
    static final double PIN_HOLD_JUMP_LOG_PX = 60.0;
    /**
     * How much taller than its content the held phone may stay: the live tool line, the notice row, the newest
     * message folding from six lines to three. Anything more is not jitter, and the hold lets go of it.
     */
    static final double PIN_HOLD_SLACK_PX = 48.0;

    /**
     * One step of the phone's height hold, {held, candidate}, from the content's {@code natural} height now.
     * Growth is learned only once the same height is seen on two ticks in a row, so a one-tick layout (field
     * report 2026-11-15: 329 -> 842 with four rows) is never kept; a hold more than {@link #PIN_HOLD_SLACK_PX}
     * above the content is dropped to it at once, so a wrong height cannot stay. Small drops stay held.
     */
    static double[] pinHoldStep(double held, double natural, double candidate) {
        if (!Double.isFinite(natural) || natural <= 0.0) return new double[]{held, 0.0};
        if (held > 0.0 && held - natural > PIN_HOLD_SLACK_PX) return new double[]{Math.ceil(natural), 0.0};
        if (natural <= held + 0.5) return new double[]{held, 0.0};
        if (candidate > 0.0 && Math.abs(natural - candidate) <= 1.0) return new double[]{Math.ceil(natural), 0.0};
        return new double[]{held, natural};
    }

    /**
     * The hold only learns from layouts the overlay made for itself at rest: never while a page covers it,
     * the message page is open over it, or the phone is lifted (or still carries the composer slot).
     */
    static boolean pinHoldMayGrow(boolean covered, boolean composing, boolean atRest) {
        return !covered && !composing && atRest;
    }

    /**
     * Forgets the held height when a covering page (the radial menu, the shop) closes, and each time the phone
     * lands back in place. The hold only grows, so a height taken from a layout made under another page, or
     * one that still carried the composer slot, stayed as the phone's min-height: the phone grew a step with
     * each message sent and never came back. Forcing the width mismatch makes the next pass re-baseline
     * without measuring the stale layout.
     */
    private void releasePinHold(Document current) {
        pinHeldHeight = 0;
        pinHoldCandidate = 0;
        pinHeldWidth = -1;
        pinHeldStructure = null;
        pinHeldTaskText = null;
        pinHeldGoalSignature = null;
        Element pin = current == null || current.isDisposed() ? null : AuiDom.byId(current, "hudPin");
        if (pin != null && !"1".equals(pin.getAttribute("data-raised"))) inline(pin, "min-height", "0px");
    }

    /**
     * Releases any held min-height on the same tick when phone rows (goal card, task card, working/planning
     * status line, unread notice/reward guide preview, or dock row) appear, disappear, or change content,
     * so finishing background planning or claiming a reward reclaims vertical space immediately.
     */
    private void syncPinHoldStructure(Document current) {
        if (current == null || current.isDisposed()) return;
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin == null || "1".equals(pin.getAttribute("data-raised")) || !pinShown() || layoutEditing) return;
        String structure = pinHoldStructureSignature(current);
        if (pinHeldStructure != null && (!structure.equals(pinHeldStructure)
                || !Objects.equals(pinnedTaskText, pinHeldTaskText)
                || !Objects.equals(lastGoalSignature, pinHeldGoalSignature))) {
            pinHeldStructure = structure;
            pinHeldTaskText = pinnedTaskText;
            pinHeldGoalSignature = lastGoalSignature;
            pinHeldHeight = 0;
            pinHoldCandidate = 0;
            inline(pin, "min-height", "0px");
        }
    }

    /** Structural visibility signature of every flow row inside #pinBody. */
    static String pinHoldStructureSignature(Document current) {
        if (current == null || current.isDisposed()) return "";
        boolean goal = isPinRowShown(AuiDom.byId(current, "pinGoal"), false);
        boolean goalEmpty = goal && isPinRowShown(AuiDom.byId(current, "pinGoalEmpty"), false);
        boolean task = isPinRowShown(AuiDom.byId(current, "pinTask"), false);
        boolean working = isPinRowShown(AuiDom.byId(current, "pinWorking"), false);
        boolean preview = isPinRowShown(AuiDom.byId(current, "noticeLatestPreview"), false);
        boolean previewHint = preview && isPinRowShown(AuiDom.byId(current, "noticeLatestHint"), true);
        boolean dock = isPinRowShown(AuiDom.byId(current, "noticeDock"), false);
        return (goal ? "1:" : "0:") + (goalEmpty ? '1' : '0')
                + '|' + (task ? '1' : '0')
                + '|' + (working ? '1' : '0')
                + '|' + (preview ? "1:" : "0:") + (previewHint ? '1' : '0')
                + '|' + (dock ? '1' : '0');
    }

    private static boolean isPinRowShown(Element element, boolean defaultVisible) {
        if (element == null) return false;
        String display = element.getInlineStylePropertyValue("display");
        if (display == null || display.isBlank()) return defaultVisible;
        return !"none".equalsIgnoreCase(display.trim());
    }

    /** Whether the held phone height must be dropped this tick: exactly when a covering page has just closed. */
    static boolean releasesPinHoldOnReturn(boolean screenWasOpen, boolean screenOpen) {
        return screenWasOpen && !screenOpen;
    }

    private double pinHeldHeight;
    /** A taller content height seen once and waiting for a second tick before the hold learns it. */
    private double pinHoldCandidate;
    /** The frame below the body (border and rounding), measured while nothing is held. */
    private double pinHoldFoot;
    private double pinHeldWidth = -1;
    private long pinHeldTaskRevision = Long.MIN_VALUE;
    private String pinHeldStructure;
    private String pinHeldTaskText;
    private String pinHeldGoalSignature;

    private void clearPinWorkingHold() {
        shownPinWorking = null;
        shownBgWork = null;
        lastPinWorkingAt = 0L;
        pinWorkingTag = "";
        pinWorkingDots = "";
    }

    private long lastPinWorkingAt;
    private String pinWorkingTag = "";
    private String pinWorkingDots = "";
    private String shownBgWork;
    private int bgDotFrame;
    private long bgDotStepAt;

    /** Safe lookup of background work label; returns null in headless tests without AisysMod. */
    private static String currentBackgroundWorkLabel() {
        try {
            return backgroundWorkLabel(AisysMod.getAgentLoop());
        } catch (Throwable unavailable) {
            return null;
        }
    }

    /** Background planning / route analysis status shown strictly inside the sidebar, never on subtitles. */
    static String backgroundWorkLabel(com.minesystem.agent.AgentLoop loop) {
        if (loop == null) return null;
        com.minesystem.agent.AgentLoop.PlanningActivity planning = loop.planningActivity();
        if (planning != null) return planningLabel(planning);
        if (loop.isPackAnalysisBusy()) {
            return Component.translatable("minesystem.hud.planning.analyzing").getString();
        }
        return null;
    }

    static boolean shouldHoldPinWorking(boolean hasShownValue, long lastShownAt, long now, boolean eligible) {
        return eligible && hasShownValue && now >= lastShownAt && now - lastShownAt < HIDE_HOLD_MS;
    }

    static String pinWorkingText(boolean pinned, boolean covered, Phase phase, boolean listening,
                                String speaker, String doing, int frame, String listeningLabel) {
        if (!pinned || covered) return null;
        if (phase == Phase.WORKING) {
            String status = indicatorFrame(doing, frame);
            return speaker == null || speaker.isBlank() ? status : speaker + "：" + status;
        }
        return listening ? listeningLabel : null;
    }

    /** Applies the working line through native inline styles for deterministic AUI rendering. */
    static boolean renderPinWorkingState(Document current, boolean visible, String tag, String dots) {
        Element row = AuiDom.byId(current, "pinWorking");
        if (row == null) return false;
        if (!visible) {
            inline(row, "display", "none");
            inlinePaint(AuiDom.byId(current, "workDot0"), "animation", "none");
            return false;
        }
        text(AuiDom.byId(current, "pinWorkingTag"), tag == null ? "" : tag);
        text(AuiDom.byId(current, "pinWorkingText"), dots == null ? "" : dots);
        inlinePaint(AuiDom.byId(current, "workDot0"), "animation", "hud-chip-twirl 1.6s ease-in-out infinite");
        inline(row, "display", "flex");
        return true;
    }

    /**
     * Keeps a still-live follow window open while a screen covers the HUD.
     *
     * <p>A normal overlay is not drawn - and so not laid out - while a Screen is open. A message sent
     * from the chat page rebuilt the pinned list right then, but its 400ms follow window ran out before
     * the overlay was laid out again, so after closing the page the list stayed at its old bottom and
     * the newest multi-line row showed only its first line above the window's edge. A live window is
     * pushed forward each covered tick, so the 400ms are counted from the first uncovered frames. A
     * window the player cancelled (0) or one that already ended is left alone.
     */
    static long holdPinFollowWhileCovered(long followUntil, boolean covered, long now) {
        if (!covered || followUntil <= 0L || now > followUntil) return followUntil;
        return Math.max(followUntil, now + PIN_FOLLOW_MS);
    }

    /** Re-follows the actual post-layout bottom only during the bounded response to a content change. */
    private void followPinBottom() {
        followPinBottom(AuiDom.byId(document, "pinMessages"), pinShown(), pinScrollUntil,
                System.currentTimeMillis());
    }

    static void followPinBottom(Element list, boolean pinned, long followUntil, long now) {
        if (!pinned || list == null || now > followUntil) return;
        double target = Math.max(0.0, list.scrollHeight);
        // Already there (AUI clamps to the real bottom): writing again only re-dirties the layout.
        if (Math.abs(list.getScrollTop() - target) < 0.5) return;
        list.setScrollTop(target);
    }

    /**
     * Places the chip from its current text width. AUI resolves translateX percentages against stale
     * initial geometry, so the width and left edge are explicit for every saved/automatic layout.
     */
    static void placeChip(Document current, Element chip, HudLayoutState state) {
        placeChip(current, chip, state, 0.0);
    }

    /** As above, with the automatic chip raised by {@code lift} px to clear the message box. */
    static void placeChip(Document current, Element chip, HudLayoutState state, double lift) {
        HudLayoutState.Anchor own = state.chip();
        HudLayoutState.Anchor subtitleAnchor = state.subtitle();
        double font = CHIP_FONT * (own != null ? own.scale()
                : subtitleAnchor == null ? 1.0 : subtitleAnchor.scale());
        double vw = viewportWidth(current);
        double center = own != null ? own.centerX() * vw
                : subtitleAnchor != null ? subtitleAnchor.centerX() * vw : vw / 2.0;
        inline(chip, "font-size", px(font));
        Element chipText = AuiDom.byId(current, "hudChipText");
        inline(chipText, "font-size", px(font));
        double textWidth = chipTextWidth(chipText, font);
        inline(chipText, "box-sizing", "border-box");
        inline(chipText, "width", px(textWidth));
        inline(chipText, "max-width", "none");
        inline(chipText, "flex", "0 0 auto");
        inline(chipText, "white-space", "nowrap");
        double width = chipOuterWidth(textWidth, font);
        inline(chip, "transform", "none");
        inline(chip, "box-sizing", "border-box");
        inline(chip, "width", px(width));
        inline(chip, "left", px(center - width / 2.0));
        if (own != null) {
            inline(chip, "bottom", px(own.bottom() * viewportHeight(current)));
        } else {
            Element subtitle = AuiDom.byId(current, "hudSubtitle");
            double above = 0.0;
            if (subtitle != null && "flex".equals(subtitle.getInlineStylePropertyValue("display"))) {
                Element.DOMRect box = subtitle.getBoundingClientRect();
                if (box.height > 0) above = box.height + 6.0;
            }
            double bottom = subtitleAnchor == null ? subtitleBottom(current)
                    : subtitleAnchor.bottom() * viewportHeight(current);
            inline(chip, "bottom", (int) Math.ceil(bottom + above + lift) + "px");
        }
    }

    /** Outer chip width: native/estimated glyph run, icon, gap, padding, border and drawing slack. */
    static double chipWidth(Element text, double font) {
        return chipOuterWidth(chipTextWidth(text, font), font);
    }

    /** Width of the non-shrinking text item, measured with AUI's own glyph metrics. */
    private static double chipTextWidth(Element text, double font) {
        String value = text == null || text.getTextContent() == null ? "" : text.getTextContent();
        double measured = HudLayout.estimateTextWidth(value, font);
        if (text != null) {
            double sourceFont = 0.0;
            try {
                com.sighs.apricityui.style.Text glyphs = com.sighs.apricityui.style.Text.of(text);
                if (glyphs != null && glyphs.fontSize > 0) {
                    sourceFont = glyphs.fontSize;
                    measured = Math.max(measured, com.sighs.apricityui.style.Text.measureLine(glyphs, value)
                            * font / sourceFont);
                }
            } catch (RuntimeException unavailable) {
                // Retain the conservative glyph estimate when native measurement is unavailable.
            }
            try {
                double nativeWidth = com.sighs.apricityui.layout.Size.measureText(text, value);
                double resolved = sourceFont;
                if (!(resolved > 0)) {
                    resolved = text.getComputedStyle() == null ? 0.0
                            : parsePx(text.getComputedStyle().get("font-size"));
                }
                if (nativeWidth > 0 && resolved > 0)
                    measured = Math.max(measured, nativeWidth * font / resolved);
            } catch (RuntimeException unavailable) {
                // The estimate and Text metrics remain available.
            }
        }
        return Math.ceil(measured + 2.0);
    }

    /** Outer width: text, icon, gap, padding, border and drawing slack. */
    private static double chipOuterWidth(double textWidth, double font) {
        double extras = 0.732 + 0.61 + 2 * 1.098 + 0.9;
        return Math.ceil(textWidth + font * extras + 2.0);
    }

    private static double parsePx(String value) {
        if (value == null) return 0.0;
        try { return Double.parseDouble(value.trim().replace("px", "")); }
        catch (NumberFormatException notPixels) { return 0.0; }
    }


    /** The chip's own base size: the reference's 0.82 of the 9px rem. */
    private static final double CHIP_FONT = 7.38;

    /**
     * Her current line on the subtitle strip, centre-bottom over the world (docs/DESIGN_HUD_PHONE.html):
     * the name and "n / total" on a row above, the words typed out underneath at {@link #REVEAL_CPS} into a
     * box sized from the whole sentence (so the centred line never slides), and a waveform under the words
     * that moves with each revealed character and goes flat once the line is out. With no line but a turn
     * in flight, the same strip shows the spinner, the tool and its dots. It also drives the phone's status
     * bar, which follows the same states. Nothing is drawn behind a page.
     */
    private void renderSubtitle() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            Document current = document;
            Element subtitle = AuiDom.byId(current, "hudSubtitle");
            HudSentenceTimeline.Line line = sentenceTimeline.current();
            // Timed lines pause cleanly while covered by a screen; only speech-driven lines
            // that played behind a page (or AFK-dropped backlogs) count as missed.
            if (line != null && !line.alert() && minecraftScreenOpen() && sentenceTimeline.speechDriven()) {
                subtitleMissed = true;
            }
            if (current == null || current.isDisposed() || subtitle == null) return;
            boolean covered = minecraftScreenOpen();
            long now = System.currentTimeMillis();
            String said = line == null || line.text() == null ? "" : line.text().strip();
            SubtitleState raw = subtitleState(!said.isEmpty(), phase == Phase.WORKING, covered, layoutEditing);
            if (raw == SubtitleState.SPEAKING) lastSpeechAt = now;
            if (raw != SubtitleState.HIDDEN) lastLiveAt = now;
            // The gaps between her sentences (the turn is still generating, or the voice is between clips) must
            // not flip the strip to the tool row or off and back: that was the flicker.
            SubtitleState state = holdSubtitleState(raw, shownSubtitleState, now - lastSpeechAt, now - lastLiveAt, covered);
            shownSubtitleState = state;
            if (state == SubtitleState.SPEAKING && said.isEmpty()) {
                holdLastLine(current);
                renderPhoneBar(current, IslandState.SPEAKING);
                return;
            }
            if (state == SubtitleState.WORKING && raw == SubtitleState.HIDDEN) {
                renderPhoneBar(current, IslandState.WORKING);
                return;
            }
            if (state == SubtitleState.HIDDEN) {
                inline(subtitle, "display", "none");
                inlinePaint(AuiDom.byId(current, "hudSubtitleToolIcon"), "animation", "none");
                endReveal(current);
                renderPhoneBar(current, IslandState.IDLE);
                return;
            }
            placeSubtitle(current, subtitle);
            inline(subtitle, "display", "flex");
            Element speech = AuiDom.byId(current, "hudSubtitleSpeech");
            Element tool = AuiDom.byId(current, "hudSubtitleTool");
            if (state == SubtitleState.WORKING) {
                inline(speech, "display", "none");
                inline(tool, "display", "flex");
                inlinePaint(AuiDom.byId(current, "hudSubtitleToolIcon"), "animation",
                        "hud-chip-twirl 1.6s ease-in-out infinite");
                text(AuiDom.byId(current, "hudSubtitleToolTag"), workingLabel());
                text(AuiDom.byId(current, "hudSubtitleToolText"), DOTS[Math.floorMod(dotFrame, DOTS.length)]);
                endReveal(current);
                renderPhoneBar(current, IslandState.WORKING);
                return;
            }
            inlinePaint(AuiDom.byId(current, "hudSubtitleToolIcon"), "animation", "none");
            inline(tool, "display", "none");
            inline(speech, "display", "flex");
            boolean sample = state == SubtitleState.SAMPLE;
            boolean alert = !sample && line.alert();
            if (!sample && !alert && !said.isEmpty()) visibleReplyIds.add(line.replyId());
            String shown = sample ? Component.translatable("minesystem.hud.layout.sample").getString() : said;
            Element name = AuiDom.byId(current, "hudSubtitleName");
            String speaker = alert ? "" : speakerName();
            text(name, speaker);
            if (speaker.isEmpty()) {
                inline(name, "display", "none");
            } else {
                HudLayoutState.Anchor subtitleAnchor = layout().subtitle();
                double subtitleFont = 9.0 * (subtitleAnchor == null ? 1.0 : subtitleAnchor.scale());
                inline(name, "box-sizing", "border-box");
                inline(name, "width", px(cachedSubtitleNameWidth(current, name, speaker, subtitleFont)));
                inline(name, "max-width", "none");
                inline(name, "flex", "0 0 auto");
                inline(name, "flex-shrink", "0");
                inline(name, "white-space", "nowrap");
                inline(name, "display", "block");
            }
            Element count = AuiDom.byId(current, "hudSubtitleCount");
            String counted = sample ? "1 / 2" : alert ? ""
                    : HudLayout.sentenceCount(line.index(), sentenceTimeline.queuedCount(), sentenceTimeline.streaming());
            text(count, counted);
            if (!counted.isEmpty()) {
                inline(count, "flex", "0 0 auto");
                inline(count, "flex-shrink", "0");
                inline(count, "white-space", "nowrap");
            }
            inline(count, "display", counted.isEmpty() ? "none" : "block");
            Element words = AuiDom.byId(current, "hudSubtitleText");
            inline(words, "color", alert ? "rgba(255, 178, 186, 0.98)" : "rgba(255, 255, 255, 0.97)");

            long replyId = sample ? Long.MIN_VALUE + 1 : line.replyId();
            int index = sample ? -1 : line.index();
            revealInstant = sample || alert;
            if (replyId != revealReplyId || index != revealIndex || !shown.equals(revealText)) {
                revealReplyId = replyId;
                revealIndex = index;
                revealText = shown;
                revealStartedAt = now;
                revealedPoints = -1;
                lastWaveFrameAt = Long.MIN_VALUE;
                SubtitleLines lines = subtitleLines(current, shown);
                revealDisplay = lines.text();
                revealTotalPoints = revealDisplay.codePointCount(0, revealDisplay.length());
                inline(words, "width", px(lines.width()));
                inline(words, "margin-left", "0px");
                if (!sample && HudMouseTargets.freshHintOwed(line.index(), line.alert()))
                    hintFreshUntil = now + HudMouseTargets.HINT_FRESH_MS;
            }
            advanceSubtitleReveal(current, now);
            renderPhoneBar(current, alert ? IslandState.IDLE : IslandState.SPEAKING);
        }
    }

    /**
     * Steps the subtitle typewriter at exact {@link #REVEAL_CPS} cadence (1 char per ~62.5ms, zero 20 TPS tick jitter)
     * and smoothly glides the 20+9 waveform bars at ~60 Hz via pure GPU {@code scaleY} (zero {@code RELAYOUT}).
     */
    private void advanceSubtitleReveal(Document current, long now) {
        if (current == null || current.isDisposed()) return;
        String drawn = revealDisplay == null ? revealText : revealDisplay;
        if (drawn == null) return;
        int total = revealTotalPoints > 0 || drawn.isEmpty()
                ? revealTotalPoints : drawn.codePointCount(0, drawn.length());
        revealTotalPoints = total;
        int revealed = revealInstant ? total : revealedCount(total, now - revealStartedAt, REVEAL_CPS);
        boolean charAdvanced = revealed != revealedPoints;
        if (charAdvanced) {
            Element words = AuiDom.byId(current, "hudSubtitleText");
            text(words, drawn.substring(0, drawn.offsetByCodePoints(0, revealed)));
            if (revealed > 0 && revealed < total) {
                int codePoint = drawn.codePointAt(drawn.offsetByCodePoints(0, revealed - 1));
                copyLevels(subtitleWave.kick(codePoint, revealed), subtitleWaveTarget);
                copyLevels(islandWave.kick(codePoint, revealed + 3), islandWaveTarget);
                if (revealedPoints < 0) {
                    // First glyph of a sentence: seed immediately so wave appears without a blank frame.
                    copyLevels(subtitleWaveTarget, subtitleWaveDisplay);
                    copyLevels(islandWaveTarget, islandWaveDisplay);
                }
                waveSettling = true;
            } else {
                copyLevels(subtitleWave.rest(), subtitleWaveTarget);
                copyLevels(islandWave.rest(), islandWaveTarget);
                if (revealInstant || revealedPoints < 0) {
                    copyLevels(subtitleWaveTarget, subtitleWaveDisplay);
                    copyLevels(islandWaveTarget, islandWaveDisplay);
                    waveSettling = false;
                } else {
                    waveSettling = true;
                }
            }
            revealedPoints = revealed;
        }
        boolean waveDue = charAdvanced || (waveSettling && (lastWaveFrameAt == Long.MIN_VALUE
                || now < lastWaveFrameAt || now - lastWaveFrameAt >= WAVE_FRAME_INTERVAL_MS));
        if (!waveDue) return;
        lastWaveFrameAt = now;
        if (waveSettling) {
            boolean subMoving = easeWaveLevels(subtitleWaveDisplay, subtitleWaveTarget, 0.36);
            boolean islMoving = easeWaveLevels(islandWaveDisplay, islandWaveTarget, 0.36);
            if (!subMoving && !islMoving && revealedPoints >= total) {
                waveSettling = false;
            }
        }
        paintBars(AuiDom.byId(current, "hudSubtitleWave"), subtitleWaveDisplay, 0.0, subtitleWaveHeight());
        paintBars(AuiDom.byId(current, "pinIslandWave"), islandWaveDisplay, 2.0, 8.0);
    }

    private static void copyLevels(double[] src, double[] dst) {
        if (src == null || dst == null) return;
        System.arraycopy(src, 0, dst, 0, Math.min(src.length, dst.length));
    }

    private static boolean easeWaveLevels(double[] display, double[] target, double alpha) {
        boolean moving = false;
        for (int i = 0; i < display.length && i < target.length; i++) {
            double diff = target[i] - display[i];
            if (Math.abs(diff) <= 0.008) {
                display[i] = target[i];
            } else {
                display[i] += diff * alpha;
                moving = true;
            }
        }
        return moving;
    }

    private double cachedSubtitleNameWidth(Document current, Element name, String speaker, double subtitleFont) {
        if (current == cachedSubNameDoc && speaker.equals(cachedSubNameSpeaker)
                && Math.abs(subtitleFont - cachedSubNameFont) < 0.001) {
            return cachedSubNameWidth;
        }
        double width = subtitleNameWidth(name, speaker, subtitleFont);
        cachedSubNameDoc = current;
        cachedSubNameSpeaker = speaker;
        cachedSubNameFont = subtitleFont;
        cachedSubNameWidth = width;
        return width;
    }

    /**
     * Explicit width for {@code #hudSubtitleName} ({@code font-size: 1.05em; letter-spacing: 0.14em; text-stroke: 1px}):
     * AUI's flex row otherwise shrinks or auto-measures without the 0.14em letter-spacing and 1px outline slack,
     * wrapping the last glyph onto a second line that collides with {@code #hudSubtitleText}.
     */
    static double subtitleNameWidth(Element name, String speaker, double subtitleFont) {
        if (speaker == null || speaker.isEmpty()) return 0.0;
        double nameFont = 1.05 * subtitleFont;
        int glyphs = speaker.codePointCount(0, speaker.length());
        double measured = HudLayout.estimateTextWidth(speaker, nameFont)
                + glyphs * (0.14 * nameFont + SUBTITLE_STROKE_PER_CHAR);
        if (name != null) {
            try {
                com.sighs.apricityui.style.Text textStyle = com.sighs.apricityui.style.Text.of(name);
                if (textStyle != null && textStyle.fontSize > 0) {
                    double scale = nameFont / textStyle.fontSize;
                    double line = com.sighs.apricityui.style.Text.measureLine(textStyle, speaker) * scale;
                    double perChar = sumOfCodePoints(speaker,
                            cp -> com.sighs.apricityui.style.Text.measureLine(textStyle, cp)) * scale;
                    double extraSpacing = textStyle.letterSpacing > 0 ? 0.0 : glyphs * 0.14 * nameFont;
                    measured = Math.max(measured, Math.max(line, perChar) + extraSpacing);
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // Retain the conservative glyph + letter-spacing + outline estimate.
            }
        }
        return Math.ceil(measured + 2.0);
    }

    /** A sentence as the strip draws it: its lines joined by newlines, and the width of the widest. */
    record SubtitleLines(String text, double width) { }

    /** Of the strip's inner width, how much a line may fill: room for the measurement to be a little off. */
    static final double SUBTITLE_LINE_FILL = 0.94;

    /**
     * Breaks the sentence into lines here, and AUI never breaks it (avatar.html: {@code white-space: pre}).
     *
     * <p>Every earlier fix sized the line box so that AUI's own wrapping would land where we wanted, and each
     * one was off by a few characters, because the box had to agree with AUI's measurement to the pixel. With
     * wrapping off, the measurement only decides where a long sentence is split; if it is a little off, a line
     * is a few pixels wider or narrower than its box, and nothing moves to another line.
     */
    private SubtitleLines subtitleLines(Document current, String text) {
        HudLayoutState.Anchor anchor = layout().subtitle();
        double font = 9.0 * (anchor == null ? 1.0 : anchor.scale());
        double max = HudLayout.subtitleWidth(viewportWidth(current), font) - 3.6 * font - 2.0;
        double fontPx = SUBTITLE_TEXT_EM * font;
        java.util.function.ToDoubleFunction<String> width = subtitleMeasure(AuiDom.byId(current, "hudSubtitleText"), fontPx);
        return subtitleLines(text, width, max, fontPx);
    }

    /** {@link #subtitleLines(Document, String)} with the measurement given, for tests. */
    static SubtitleLines subtitleLines(String text, java.util.function.ToDoubleFunction<String> width, double max, double fontPx) {
        List<String> lines = breakSubtitle(text == null ? "" : text, width, Math.max(fontPx, max) * SUBTITLE_LINE_FILL);
        double widest = 0;
        for (String line : lines) widest = Math.max(widest, width.applyAsDouble(line));
        return new SubtitleLines(String.join("\n", lines), Math.max(fontPx, Math.ceil(widest + 2.0)));
    }

    /** AUI's own measurement of a run of text at the line's font; the estimate when it cannot be had. */
    static java.util.function.ToDoubleFunction<String> subtitleMeasure(Element words, double fontPx) {
        java.util.function.ToDoubleFunction<String> estimate = run -> HudLayout.estimateTextWidth(run, fontPx)
                + SUBTITLE_STROKE_PER_CHAR * run.codePointCount(0, run.length());
        if (words == null) return estimate;
        try {
            com.sighs.apricityui.style.Text glyphs = com.sighs.apricityui.style.Text.of(words);
            if (glyphs == null || !(glyphs.fontSize > 0)) return estimate;
            double scale = fontPx / glyphs.fontSize;
            return run -> {
                if (run.isEmpty()) return 0.0;
                try {
                    double measured = com.sighs.apricityui.style.Text.measureLine(glyphs, run) * scale;
                    return Double.isFinite(measured) && measured > 0 ? measured : estimate.applyAsDouble(run);
                } catch (RuntimeException | LinkageError unavailable) {
                    return estimate.applyAsDouble(run);
                }
            };
        } catch (RuntimeException | LinkageError unavailable) {
            return estimate;
        }
    }

    private static final String SUBTITLE_BREAK_AFTER = "，。、；：！？…—,.;:!?）」』”》";
    private static final String SUBTITLE_NO_LINE_START = "，。、；：！？…）」』”》,.;:!?)";
    private static final String SUBTITLE_NO_LINE_END = "（「『“《(";

    /**
     * The sentence in as few lines as fit {@code max}, of about even length, each break after punctuation
     * when there is one near the even point; never a line that starts with closing punctuation or ends with
     * an opening bracket. Newlines in the text are kept.
     */
    static List<String> breakSubtitle(String text, java.util.function.ToDoubleFunction<String> width, double max) {
        List<String> out = new ArrayList<>();
        for (String hard : text.split("\n", -1)) {
            int[] points = hard.codePoints().toArray();
            if (points.length == 0 || width.applyAsDouble(hard) <= max) { out.add(hard); continue; }
            double[] each = new double[points.length];
            double total = 0;
            for (int i = 0; i < points.length; i++) total += each[i] = width.applyAsDouble(new String(points, i, 1));
            int lines = (int) Math.ceil(total / max);
            int start = 0;
            while (start < points.length) {
                double rest = 0;
                for (int i = start; i < points.length; i++) rest += each[i];
                if (rest <= max) { out.add(new String(points, start, points.length - start)); break; }
                double target = lines > 1 ? rest / lines : max;
                int end = -1, closest = -1, punct = -1;
                double acc = 0, best = Double.MAX_VALUE;
                for (int i = start; i < points.length; i++) {
                    acc += each[i];
                    if (acc > max && i > start) break;
                    int candidate = i + 1;
                    if (Math.abs(acc - target) < best) { best = Math.abs(acc - target); closest = candidate; }
                    if (acc >= target * 0.75 && acc <= Math.min(max, target * 1.15)
                            && SUBTITLE_BREAK_AFTER.indexOf(points[i]) >= 0) punct = candidate;
                }
                end = punct > 0 ? punct : closest;
                if (end <= start) end = start + 1;
                // Closing punctuation stays with the line before it; an opening bracket goes with the line after.
                while (end < points.length && SUBTITLE_NO_LINE_START.indexOf(points[end]) >= 0) {
                    double with = 0;
                    for (int i = start; i <= end; i++) with += each[i];
                    if (with > max) break;
                    end++;
                }
                while (end - 1 > start && SUBTITLE_NO_LINE_END.indexOf(points[end - 1]) >= 0) end--;
                out.add(new String(points, start, end - start));
                start = end;
                lines = Math.max(1, lines - 1);
            }
        }
        return out;
    }

    /** The line's size against the strip's font (avatar.html .subtitle-text); larger for reading over the world. */
    static final double SUBTITLE_TEXT_EM = 1.6;

    /** What the subtitle strip shows. */
    enum SubtitleState { HIDDEN, SPEAKING, WORKING, SAMPLE }

    /** How long her last line stays up through a gap before the tool row may replace it. */
    static final long SPEECH_HOLD_MS = 1500L;
    /** How long the strip stays up after the last line or tool before it goes. */
    static final long HIDE_HOLD_MS = 800L;
    private SubtitleState shownSubtitleState = SubtitleState.HIDDEN;
    private long lastSpeechAt;
    private long lastLiveAt;

    /**
     * Smooths the strip over short gaps: between two of her sentences it keeps the last line rather than
     * showing the tool row, and it does not vanish for a moment between a tool and her line.
     */
    static SubtitleState holdSubtitleState(SubtitleState wanted, SubtitleState shown, long sinceSpeech, long sinceLive,
                                           boolean covered) {
        if (covered) return SubtitleState.HIDDEN;
        if (wanted == SubtitleState.WORKING && shown == SubtitleState.SPEAKING && sinceSpeech < SPEECH_HOLD_MS)
            return SubtitleState.SPEAKING;
        if (wanted == SubtitleState.HIDDEN && shown != SubtitleState.HIDDEN && shown != SubtitleState.SAMPLE
                && sinceLive < HIDE_HOLD_MS)
            return shown;
        return wanted;
    }

    /** Keeps the last line up through a gap: typed out in full, the waveform at rest. */
    private void holdLastLine(Document current) {
        if (revealText == null) return;
        String drawn = revealDisplay == null ? revealText : revealDisplay;
        int total = drawn.codePointCount(0, drawn.length());
        revealTotalPoints = total;
        if (revealedPoints == total && !waveSettling) return;
        text(AuiDom.byId(current, "hudSubtitleText"), drawn);
        copyLevels(subtitleWave.rest(), subtitleWaveTarget);
        copyLevels(subtitleWaveTarget, subtitleWaveDisplay);
        copyLevels(islandWave.rest(), islandWaveTarget);
        copyLevels(islandWaveTarget, islandWaveDisplay);
        waveSettling = false;
        paintBars(AuiDom.byId(current, "hudSubtitleWave"), subtitleWaveDisplay, 0.0, subtitleWaveHeight());
        paintBars(AuiDom.byId(current, "pinIslandWave"), islandWaveDisplay, 2.0, 8.0);
        revealedPoints = total;
    }

    /** Her line wins over the tool row; nothing behind a page; a sample line while laying out. */
    static SubtitleState subtitleState(boolean hasLine, boolean working, boolean covered, boolean layoutEditing) {
        if (covered) return SubtitleState.HIDDEN;
        if (hasLine) return SubtitleState.SPEAKING;
        if (working) return SubtitleState.WORKING;
        return layoutEditing ? SubtitleState.SAMPLE : SubtitleState.HIDDEN;
    }

    /** How many code points are typed after {@code elapsed} ms at {@code cps}: at least one, at most all. */
    static int revealedCount(int total, long elapsed, double cps) {
        if (total <= 0) return 0;
        long typed = 1L + (long) Math.floor(Math.max(0L, elapsed) * cps / 1000.0);
        return (int) Math.min(total, typed);
    }

    /** The line box's width: the whole sentence at the line's font, at most the strip's inner width. */
    private double subtitleTextWidth(Document current, String text) {
        HudLayoutState.Anchor anchor = layout().subtitle();
        double font = 9.0 * (anchor == null ? 1.0 : anchor.scale());
        double max = HudLayout.subtitleWidth(viewportWidth(current), font) - 3.6 * font - 2.0;
        double fontPx = SUBTITLE_TEXT_EM * font;
        double measured = nativeLineWidth(AuiDom.byId(current, "hudSubtitleText"), text, fontPx);
        return measured > 0 ? subtitleTextWidthMeasured(text, measured, fontPx, max) : subtitleTextWidth(text, fontPx, max);
    }

    /**
     * The sentence's width as AUI adds it up when it breaks a line. AUI's wrapper ({@code Text.wrapHardLine})
     * measures every character on its own and sums them, so each character carries its own outline and
     * edge allowance; measuring the sentence in one piece counts the outline once and came out about 14%
     * short, which split "...的东西，就" / "是我。" in a strip with room to spare. -1 when the glyphs cannot be
     * resolved.
     */
    static double nativeLineWidth(Element words, String text, double fontPx) {
        if (words == null || text == null || text.isEmpty()) return -1;
        try {
            com.sighs.apricityui.style.Text glyphs = com.sighs.apricityui.style.Text.of(words);
            if (glyphs == null || !(glyphs.fontSize > 0)) return -1;
            double width = sumOfCodePoints(text, point -> com.sighs.apricityui.style.Text.measureLine(glyphs, point))
                    * fontPx / glyphs.fontSize;
            return Double.isFinite(width) && width > 0 ? width : -1;
        } catch (RuntimeException | LinkageError unavailable) {
            return -1;
        }
    }

    /** The widths of the text's code points one by one, added up the way AUI's line breaking adds them. */
    static double sumOfCodePoints(String text, java.util.function.ToDoubleFunction<String> measure) {
        double sum = 0;
        for (int i = 0; i < text.length();) {
            int point = text.codePointAt(i);
            int next = i + Character.charCount(point);
            sum += measure.applyAsDouble(text.substring(i, next));
            i = next;
        }
        return sum;
    }

    /**
     * {@link #subtitleTextWidth(String, double, double)} from AUI's own measurement: one line whenever the
     * sentence fits, otherwise even lines with about one and a half characters of slack.
     */
    static double subtitleTextWidthMeasured(String text, double measured, double fontPx, double maxWidth) {
        String value = text == null ? "" : text;
        int total = Math.max(1, value.codePointCount(0, value.length()));
        double width = Math.ceil(measured + 2.0);
        double max = Math.max(fontPx, maxWidth);
        if (width > max) {
            double lines = Math.ceil(width / max);
            width = Math.ceil(measured / lines + 1.5 * measured / total + 2.0);
        }
        return Math.max(fontPx, Math.min(max, width));
    }

    /** See {@link #subtitleTextShift(String, double, double)}, at the line's font and the strip's inner width. */
    private double subtitleTextShift(Document current, String text) {
        HudLayoutState.Anchor anchor = layout().subtitle();
        double font = 9.0 * (anchor == null ? 1.0 : anchor.scale());
        double max = HudLayout.subtitleWidth(viewportWidth(current), font) - 3.6 * font - 2.0;
        double fontPx = SUBTITLE_TEXT_EM * font;
        double measured = nativeLineWidth(AuiDom.byId(current, "hudSubtitleText"), text, fontPx);
        if (measured <= 0) return subtitleTextShift(text, fontPx, max);
        return subtitleTextShiftMeasured(text, measured, subtitleTextWidthMeasured(text, measured, fontPx, max), fontPx);
    }

    /** {@link #subtitleTextShift(String, double, double)} for a box sized from AUI's measurement. */
    static double subtitleTextShiftMeasured(String text, double measured, double box, double fontPx) {
        String value = text == null ? "" : text;
        int total = value.codePointCount(0, value.length());
        if (total == 0 || !(box > 0)) return 0.0;
        double drawn = HudLayout.estimateTextWidth(value, fontPx);
        int lines = (int) Math.max(1, Math.ceil((measured + 2.0) / box));
        double longest = lines == 1 ? drawn : Math.min(drawn, drawn * Math.ceil((double) total / lines) / total);
        return Math.max(0.0, Math.floor(box - longest));
    }

    /**
     * A left margin that puts the drawn words in the middle of the strip.
     *
     * <p>The line box is wider than its drawn words: it carries the outline allowance AUI breaks against, and
     * for a split sentence a character of slack. The words fill the box from the left (so a typing line does
     * not slide), which left the empty part on the right. The box is centred by its margin box, so a left
     * margin of the unused width moves the box right by half of it and the drawn words land in the middle.
     */
    static double subtitleTextShift(String text, double fontPx, double maxWidth) {
        String value = text == null ? "" : text;
        int total = value.codePointCount(0, value.length());
        if (total == 0) return 0.0;
        double box = subtitleTextWidth(value, fontPx, maxWidth);
        double drawn = HudLayout.estimateTextWidth(value, fontPx);
        double full = drawn + SUBTITLE_STROKE_PER_CHAR * total + 2.0;
        int lines = (int) Math.max(1, Math.ceil(full / Math.max(1.0, box)));
        double longest = drawn / lines;
        if (lines > 1) longest = Math.min(drawn, drawn * Math.ceil((double) total / lines) / total);
        return Math.max(0.0, Math.floor(box - longest));
    }

    /**
     * AUI breaks a line against glyph widths that include the outline (the line's {@code text-stroke: 1px}),
     * about this much wider per character than they are drawn. Without it a line sized from its drawn
     * width broke one or two characters early: "...晚上冷，" / "路还长。".
     */
    static final double SUBTITLE_STROKE_PER_CHAR = 2.5;

    /**
     * The line box's width: the whole sentence when it fits; otherwise the same number of lines it needs
     * anyway, but of even length, so a long sentence does not leave its last two or three characters alone
     * on a second line ("...你走到哪" / "儿我跟到哪儿。"). One character of slack keeps the break granularity
     * from adding a line.
     */
    static double subtitleTextWidth(String text, double fontPx, double maxWidth) {
        String value = text == null ? "" : text;
        double width = Math.ceil(HudLayout.estimateTextWidth(value, fontPx)
                + SUBTITLE_STROKE_PER_CHAR * value.codePointCount(0, value.length()) + 2.0);
        double max = Math.max(fontPx, maxWidth);
        if (width > max) {
            double lines = Math.ceil(width / max);
            width = Math.ceil(width / lines + fontPx + SUBTITLE_STROKE_PER_CHAR);
        }
        return Math.max(fontPx, Math.min(max, width));
    }

    private double subtitleWaveHeight() {
        HudLayoutState.Anchor anchor = layout().subtitle();
        return 2.8 * 9.0 * (anchor == null ? 1.0 : anchor.scale());
    }

    /** Back to a flat waveform and an untyped line, for the next one to start from. */
    private void endReveal(Document current) {
        if (revealedPoints == -2 && !waveSettling) return;
        revealReplyId = Long.MIN_VALUE;
        revealIndex = Integer.MIN_VALUE;
        revealText = null;
        revealDisplay = null;
        revealTotalPoints = 0;
        revealInstant = false;
        revealedPoints = -2;
        waveSettling = false;
        lastWaveFrameAt = Long.MIN_VALUE;
        copyLevels(subtitleWave.rest(), subtitleWaveTarget);
        copyLevels(subtitleWaveTarget, subtitleWaveDisplay);
        copyLevels(islandWave.rest(), islandWaveTarget);
        copyLevels(islandWaveTarget, islandWaveDisplay);
        paintBars(AuiDom.byId(current, "hudSubtitleWave"), subtitleWaveDisplay, 0.0, subtitleWaveHeight());
        paintBars(AuiDom.byId(current, "pinIslandWave"), islandWaveDisplay, 2.0, 8.0);
    }

    /**
     * Paints each waveform bar from {@code min} (level 0) to {@code max} (level 1).
     * Sets each bar's layout height once per scale change and animates every frame purely via
     * GPU {@code transform: scaleY(...)} ({@link AuiDom#repaint}) so ApricityUI runs zero {@code RELAYOUT}.
     */
    static void paintBars(Element container, double[] levels, double min, double max) {
        if (container == null || levels == null) return;
        List<Element> bars = container.getChildren();
        double span = Math.max(0.0, max);
        String maxPx = px(span);
        for (int i = 0; i < bars.size() && i < levels.length; i++) {
            Element bar = bars.get(i);
            double level = Math.max(0.0, Math.min(1.0, levels[i]));
            double height = min + level * (span - min);
            if (span <= 0.0) {
                inline(bar, "height", "0.0px");
                inlinePaint(bar, "transform", "scaleY(0.000)");
                continue;
            }
            inline(bar, "height", maxPx);
            double ratio = Math.max(0.0, Math.min(1.0, height / span));
            double quantized = Math.round(ratio * 200.0) / 200.0;
            inlinePaint(bar, "transform", String.format(java.util.Locale.ROOT, "scaleY(%.3f)", quantized));
        }
    }

    /** The tool being run, or "thinking" before one has named itself. */
    private String workingLabel() {
        return shownDoing == null || shownDoing.isBlank()
                ? Component.translatable("minesystem.chat.thinking").getString() : shownDoing;
    }

    /** What the phone's island shows. */
    enum IslandState { IDLE, SPEAKING, WORKING }

    /**
     * The phone's status bar: the game clock, the island (her name and a small waveform while she speaks,
     * "looking" while a tool runs, a small pill otherwise) and the connection dot, which turns blue and
     * breathes while a turn is in flight.
     */
    private void renderPhoneBar(Document current, IslandState island) {
        renderPhoneBar(current, island, System.currentTimeMillis(), !minecraftScreenOpen() && !pinChatFolded());
    }

    /** Time/eligibility overload keeps busy-dot transitions deterministic in headless tests. */
    private void renderPhoneBar(Document current, IslandState island, long now, boolean busyEligible) {
        if (current == null || current.isDisposed()) return;
        Phase effectiveDotPhase = phase == Phase.WORKING
                || currentBackgroundWorkLabel() != null ? Phase.WORKING : phase;
        lastBusyAt = updateBusyAt(effectiveDotPhase, lastBusyAt, now, busyEligible);
        boolean busy = busyDotVisible(lastBusyAt, now, busyEligible);
        String clock = gameClock();
        String label = switch (island) {
            case SPEAKING -> speakerName();
            case WORKING -> Component.translatable("minesystem.hud.island.working").getString();
            case IDLE -> "";
        };
        Element pin = AuiDom.byId(current, "hudPin");
        boolean raised = pin != null && (pick != Pick.REST || "1".equals(pin.getAttribute("data-raised")));
        String side = pin == null ? "right" : pin.getAttribute("data-side");
        if (side == null) side = "right";
        HudLayoutState.Box savedPin = layout().pin();
        double vw = viewportWidth(current), vh = viewportHeight(current);
        HudPalette pal = HudPalette.current();
        if (current == lastPhoneBarDoc
                && island == lastPhoneBarIsland
                && busy == lastPhoneBarBusy
                && raised == lastPhoneBarRaised
                && Objects.equals(clock, lastPhoneBarClock)
                && Objects.equals(label, lastPhoneBarLabel)
                && Objects.equals(side, lastPhoneBarSide)
                && Objects.equals(savedPin, lastPhoneBarSavedPin)
                && Objects.equals(pal.rootClass, lastPhoneBarPalette)
                && Math.abs(vw - lastPhoneBarVw) < 0.1
                && Math.abs(vh - lastPhoneBarVh) < 0.1) {
            return;
        }
        lastPhoneBarDoc = current;
        lastPhoneBarIsland = island;
        lastPhoneBarBusy = busy;
        lastPhoneBarRaised = raised;
        lastPhoneBarClock = clock;
        lastPhoneBarLabel = label;
        lastPhoneBarSide = side;
        lastPhoneBarSavedPin = savedPin;
        lastPhoneBarPalette = pal.rootClass;
        lastPhoneBarVw = vw;
        lastPhoneBarVh = vh;

        text(AuiDom.byId(current, "pinClock"), clock);
        Element box = AuiDom.byId(current, "pinIsland");
        if (box != null) {
            double width = islandWidth(island, label);
            double lane = pinIslandWidth(width);
            if (pin != null && !raised) {
                placePinGeometry(current, pin, savedPin, side, lane, false);
            }
            double inner = (raised
                    ? HudCommandDeck.DeckMetrics.compute(vw, vh).centerW()
                    : effectivePinWidth(current, savedPin, lane)) - 9.0;
            inline(box, "width", px(width));
            inline(box, "margin-left", "0");
            inline(box, "left", px(Math.max(0.0, (inner - width) / 2.0)));
            Element words = AuiDom.byId(current, "pinIslandText");
            text(words, label);
            inline(words, "display", label.isEmpty() ? "none" : "block");
            inline(AuiDom.byId(current, "pinIslandWave"), "display", island == IslandState.SPEAKING ? "flex" : "none");
        }
        Element dot = AuiDom.byId(current, "pinDot");
        inlinePaint(dot, "background", busy ? pal.sky : pal.sage);
        // The whole shorthand: an animation-name alone would run with a zero duration on this engine.
        inlinePaint(dot, "animation", busy ? "ph-busy 0.9s ease-in-out infinite" : "none");
    }

    private static final long NO_BUSY_AT = Long.MIN_VALUE;
    private long lastBusyAt = NO_BUSY_AT;

    static long updateBusyAt(Phase phase, long lastBusyAt, long now, boolean eligible) {
        if (!eligible) return NO_BUSY_AT;
        return phase == Phase.WORKING ? now : lastBusyAt;
    }

    static boolean busyDotVisible(long lastBusyAt, long now, boolean eligible) {
        return eligible && lastBusyAt != NO_BUSY_AT && now >= lastBusyAt && now - lastBusyAt < HIDE_HOLD_MS;
    }

    /** The island's width (9px rem): a pill when idle; otherwise its words, plus the waveform while speaking. */
    static double islandWidth(IslandState state, String label) {
        double rem = 9.0;
        if (state == IslandState.IDLE) return 4.6 * rem;
        double words = label == null || label.isEmpty() ? 0.0 : HudLayout.estimateTextWidth(label, 0.75 * rem);
        double wave = state == IslandState.SPEAKING ? ISLAND_BARS * 0.31 * rem + 0.45 * rem : 0.0;
        return Math.max(4.6 * rem, Math.ceil(words + wave + 1.2 * rem + 2.0));
    }

    /** The world's time of day as HH:MM (tick 0 is 06:00). */
    private static String gameClock() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) return "--:--";
        return gameClock(minecraft.level.getDayTime());
    }

    static String gameClock(long dayTime) {
        long ticks = Math.floorMod(dayTime, 24000L);
        int hours = (int) ((ticks / 1000L + 6L) % 24L);
        int minutes = (int) ((ticks % 1000L) * 60L / 1000L);
        return String.format(java.util.Locale.ROOT, "%02d:%02d", hours, minutes);
    }

    // ---- player layout ------------------------------------------------------------------------------

    /** The layout in force: the editing draft while editing, otherwise the saved one (parsed once per change). */
    private HudLayoutState layout() {
        if (layoutEditing && layoutDraft != null) return layoutDraft;
        String text;
        try {
            text = AisysConfig.HUD_LAYOUT.get();
        } catch (RuntimeException unavailable) {
            text = "";
        }
        if (!Objects.equals(text, savedLayoutText)) {
            savedLayoutText = text;
            savedLayout = HudLayoutState.parse(text);
        }
        return savedLayout;
    }

    private static String px(double value) {
        return String.format(java.util.Locale.ROOT, "%.1fpx", value);
    }

    private static double viewportHeight(Document current) {
        try {
            return current == null ? 0.0 : current.getViewportSize().height();
        } catch (RuntimeException unavailable) {
            return 0.0;
        }
    }

    /** Automatic: centred above the vanilla HUD. Placed: the player's bottom-centre anchor and scale. */
    private void placeSubtitle(Document current, Element subtitle) {
        HudLayoutState.Anchor anchor = layout().subtitle();
        double lift = composeLift(current);
        double vw = viewportWidth(current), vh = viewportHeight(current);
        if (current == lastSubPlaceDoc
                && Objects.equals(anchor, lastSubPlaceAnchor)
                && Math.abs(vw - lastSubPlaceVw) < 0.1
                && Math.abs(vh - lastSubPlaceVh) < 0.1
                && Math.abs(lift - lastSubPlaceLift) < 0.1) {
            return;
        }
        lastSubPlaceDoc = current;
        lastSubPlaceAnchor = anchor;
        lastSubPlaceVw = vw;
        lastSubPlaceVh = vh;
        lastSubPlaceLift = lift;
        placeSubtitle(current, subtitle, anchor, lift, null);
    }

    static void placeSubtitle(Document current, Element subtitle, HudLayoutState.Anchor anchor) {
        placeSubtitle(current, subtitle, anchor, 0.0);
    }

    /** As above, raised by {@code lift} px while the message box sits in the subtitle's place. */
    static void placeSubtitle(Document current, Element subtitle, HudLayoutState.Anchor anchor, double lift) {
        placeSubtitle(current, subtitle, anchor, lift, null);
    }

    /**
     * As above, centred on {@code center} px (when not null) in place of the placement's own centre.
     * The width and left edge are explicit, like the chip's: AUI resolved the stylesheet's
     * {@code translateX(-50%)} against stale geometry and the strip came out off centre.
     */
    static void placeSubtitle(Document current, Element subtitle, HudLayoutState.Anchor anchor, double lift, Double center) {
        double font = 9.0 * (anchor == null ? 1.0 : anchor.scale());
        double vw = viewportWidth(current);
        double width = HudLayout.subtitleWidth(vw, font);
        double middle = center != null ? center : anchor == null ? vw / 2.0 : anchor.centerX() * vw;
        inline(subtitle, "font-size", px(font));
        inline(subtitle, "transform", "none");
        inline(subtitle, "width", px(width));
        inline(subtitle, "left", px(middle - width / 2.0));
        if (anchor == null) {
            if (lift <= 0.0) inline(subtitle, "bottom", subtitleBottom(current) + "px");
            else inline(subtitle, "bottom", (int) Math.ceil(subtitleBottom(current) + lift) + "px");
        } else {
            inline(subtitle, "bottom", px(anchor.bottom() * viewportHeight(current) + lift));
        }
    }

    /** The subtitle's bottom offset as currently placed, for the chip that follows it. */
    private double placedSubtitleBottom(Document current) {
        HudLayoutState.Anchor anchor = layout().subtitle();
        return anchor == null ? subtitleBottom(current) : anchor.bottom() * viewportHeight(current);
    }

    /** A fixed share of the viewport height, whatever the GUI scale; see {@link HudLayout#subtitleBottom}. */
    private static int subtitleBottom(Document current) {
        return HudLayout.subtitleBottom(viewportHeight(current));
    }

    private static String keyName(net.minecraft.client.KeyMapping mapping) {
        return mapping.getTranslatedKeyMessage().getString();
    }

    /** Writes text only when it differs, so the per-tick chrome pass does not repaint for nothing. */
    private static void text(Element element, String value) {
        if (element == null || value.equals(element.getTextContent())) return;
        AuiDom.setText(element, value);
    }

    /** Writes an inline declaration only when it differs, and marks just that element. */
    private static void inline(Element element, String property, String value) {
        if (element == null || value.equals(element.getInlineStylePropertyValue(property))) return;
        element.setInlineStyleProperty(property, value);
        AuiDom.touch(element);
    }

    /** Writes a paint-only inline declaration only when it differs, skipping document relayout. */
    private static void inlinePaint(Element element, String property, String value) {
        if (element == null || value.equals(element.getInlineStylePropertyValue(property))) return;
        element.setInlineStyleProperty(property, value);
        AuiDom.repaint(element);
    }

    /**
     * Whether a page covers the HUD. The hold-for-mouse screen does not count: it draws nothing, and
     * exists only to free the cursor while the player clicks this overlay.
     */
    /**
     * Resolves this overlay's styles against its own document while the HUD works from a tick, a frame or an
     * input event. Outside a document context AUI takes the root font size from another live document (a
     * page that is open, or 16px), so every rem in the phone - the task card, the log - came out about 1.8
     * times too large after the radial menu or the shop had been open, and stayed so until that text changed.
     * Null (nothing to bind) is allowed by try-with-resources.
     */
    private boolean screenWasOpen;

    /** Drops every element's resolved style, inside this overlay's context, so rem sizes come from its own root. */
    static void restyleOverlay(Document current) {
        if (current == null || current.isDisposed() || current.documentElement == null) return;
        try (Document.ContextScope scope = Document.withContext(current)) {
            restyleTree(current.documentElement);
        }
        if (current.body != null) AuiDom.touch(current.body);
    }

    private static void restyleTree(Element element) {
        element.invalidateStyle();
        for (Element child : element.getChildren()) restyleTree(child);
    }

    /**
     * Re-measures {@code pin} inside {@code current}'s own document context after invalidating
     * its subtree styles, so foreign-context (e.g. 16px DevTools) RenderElement/Box caches cannot
     * masquerade as a genuine phone size change.
     */
    private static void remeasurePinInContext(Document current, Element pin) {
        if (current == null || current.isDisposed() || pin == null) return;
        try (Document.ContextScope scope = Document.withContext(current)) {
            restyleTree(pin);
            AuiDom.touch(pin);
            current.flushPendingStyleUpdates();
            current.commitRenderState();
            com.minesystem.client.ui.AuiDom.commitLayout(current);
        }
    }

    private Document.ContextScope overlayContext() {
        Document current = document;
        return current == null || current.isDisposed() ? null : Document.withContext(current);
    }

    /** Package-private seam so headless DOM layout tests can toggle covering screens without Unsafe Minecraft instances. */
    static Boolean testCoveredOverride;

    private static boolean minecraftScreenOpen() {
        if (testCoveredOverride != null) return testCoveredOverride;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return false;
        net.minecraft.client.gui.screens.Screen screen = minecraft.screen;
        return screen != null
                && !(screen instanceof com.minesystem.client.HudLayoutScreen)
                && composeCoversHud(true, composePageOpen());
    }

    static boolean composeCoversHud(boolean screenOpen, boolean composing) {
        return screenOpen && !composing;
    }

    static boolean composeKeepsHudVisible(boolean screenOpen, boolean composing) {
        return !screenOpen || composing;
    }
    /** Package-private seam so headless DOM tests can toggle compose-page state without Unsafe Minecraft instances. */
    static Boolean testComposePageOpenOverride;

    /** Whether the compose page is open; it is transparent and leaves the HUD readable. */
    static boolean composePageOpen() {
        if (testComposePageOpenOverride != null) return testComposePageOpenOverride;
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.screen instanceof com.minesystem.client.HudComposeScreen;
    }

    /** The pinned window is open, or shown for the compose page (see {@link #syncPinPeek}). */
    private boolean pinShown() {
        return pinned || pinPeek;
    }

    static boolean shouldPeekPin(boolean pinned, boolean composing, boolean composerEnabled) {
        return !pinned && composing && composerEnabled;
    }

    /** Opens the conversation during compose without changing the player's actual pin choice. */
    private void syncPinPeek(long now) {
        boolean peek = shouldPeekPin(pinned, composePageOpen(), composerEnabled());
        boolean folded = pinChatFolded();
        if (peek == pinPeek && folded == pinFoldApplied) return;
        if ((peek && !pinPeek) || (!folded && pinFoldApplied)) pinScrollUntil = now + PIN_FOLLOW_MS;
        pinPeek = peek;
        pinFoldApplied = folded;
        if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
    }

    private void applyPinVisibility() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin != null) {
            if (pick != Pick.REST || "1".equals(pin.getAttribute("data-raised"))) return;
            rememberRestPhone(current, pin);
            String side = HudSettings.pinSide(AisysConfig.HUD_PIN_SIDE.get()).toLowerCase(java.util.Locale.ROOT);
            pin.setAttribute("data-side", side);
            placePinGeometry(current, pin, layout().pin(), side, pinIslandWidth(current), true);
            // P hides the whole phone now; its body no longer folds on its own.
            applyPinFoldState(AuiDom.byId(current, "pinBody"), false);
            inline(AuiDom.byId(current, "pinCornerToggles"), "display", "none");
            inline(AuiDom.byId(current, "pinDeckRibbon"), "display", "none");
            inline(AuiDom.byId(current, "pinDeckTopEdge"), "display", "none");
            inline(AuiDom.byId(current, "deckRightWing"), "display", "none");
            inline(AuiDom.byId(current, "hudDim"), "display", "none");
            inline(AuiDom.byId(current, "hudCompose"), "display", "none");
            inline(AuiDom.byId(current, "pinComposeSlot"), "display", "none");
            inline(AuiDom.byId(current, "pinGoal"), "display", pinShowGoal() ? "flex" : "none");
            inline(AuiDom.byId(current, "pinTask"), "display", pinShowTask() ? "flex" : "none");
            inline(AuiDom.byId(current, "pinMessages"), "display", "none");
            inline(pin, "display", phoneVisible(pinShown(), layoutEditing, pinChatFolded()) ? "flex" : "none");
            fitPinToViewport(current, pin, layout().pin());
            rememberRestPhone(current, pin);
        }
    }

    /** Shown unless the player hid it with P; laying out always shows it (pinChatFolded is already false then). */
    static boolean phoneVisible(boolean shown, boolean layoutEditing, boolean hidden) {
        return (shown || layoutEditing) && !hidden;
    }

    /** Folds the phone's body away, leaving the status bar (no longer used by P, which hides the phone). */
    static void applyPinFoldState(Element body, boolean folded) {
        inline(body, "display", folded ? "none" : "flex");
    }

    /**
     * The phone sizes to its content. Automatic: the configured bottom corner. A saved box keeps its
     * preference unless the header needs a wider effective box; height remains content-driven.
     */
    static void placePin(Document current, Element pin, HudLayoutState.Box box, String side) {
        placePinGeometry(current, pin, box, side, pinIslandWidth(current), true);
        fitPinToViewport(current, pin, box);
    }

    /** Applies geometry without measuring height; the complete tick fits the final populated layout once. */
    private static void placePinGeometry(Document current, Element pin, HudLayoutState.Box box, String side,
                                         double islandWidth, boolean restoreSavedTop) {
        if (restoreSavedTop) inline(pin, "height", "auto");
        double vw = viewportWidth(current);
        if (vw <= 0.0) {
            if (box == null) {
                inline(pin, "left", "left".equals(side) ? "12px" : "auto");
                inline(pin, "right", "right".equals(side) ? "12px" : "auto");
                if (restoreSavedTop) inline(pin, "top", "auto");
                inline(pin, "bottom", "12px");
                inline(pin, "width", "min(20.5vw, 20rem)");
            }
            return;
        }
        double width = effectivePinWidth(current, box, islandWidth);
        inline(pin, "width", px(width));
        if (box == null) {
            inline(pin, "left", "left".equals(side) ? "12px" : "auto");
            inline(pin, "right", "right".equals(side) ? "12px" : "auto");
            if (restoreSavedTop) inline(pin, "top", "auto");
            inline(pin, "bottom", "12px");
        } else {
            double left = Math.max(0.0, Math.min(vw - width, box.left() * vw));
            inline(pin, "left", px(left));
            inline(pin, "right", "auto");
            if (restoreSavedTop) inline(pin, "top", px(box.top() * viewportHeight(current)));
            inline(pin, "bottom", "auto");
        }
    }

    /** The island, clock and dot all retain their own horizontal lane at the smallest phone width. */
    private static double effectivePinWidth(Document current, HudLayoutState.Box box, double islandWidth) {
        double vw = viewportWidth(current);
        double requested = box == null ? HudLayout.automaticPinWidth(vw) : box.width() * vw;
        if (vw <= 0.0) return requested;
        double maximum = box == null ? Math.max(0.0, vw - 24.0) : vw;
        double minComfortable = vw > 640.0 ? 180.0 : 0.0;
        double fitting = Math.max(pinHeaderMinimumWidth(current, islandWidth), minComfortable);
        return Math.min(maximum, Math.max(requested, fitting));
    }

    private static double pinHeaderMinimumWidth(Document current, double islandWidth) {
        Element clock = AuiDom.byId(current, "pinClock");
        String clockText = clock == null || clock.getTextContent().isBlank() ? "--:--" : clock.getTextContent();
        double clockWidth = HudLayout.estimateTextWidth(clockText, 0.92 * 9.0) + 2.0;
        double dotWidth = 0.6 * 9.0;
        double sideOccupant = Math.max(clockWidth, dotWidth) + 4.0;
        // Border and padding on both sides plus one centre lane; slack covers native font rounding.
        return Math.ceil(9.0 + Math.max(4.6 * 9.0, islandWidth)
                + 2.0 * (1.2 * 9.0 + sideOccupant) + 2.0);
    }

    private static double pinIslandWidth(Document current) {
        Element island = AuiDom.byId(current, "pinIsland");
        double width = island == null ? 0.0 : parsePx(island.getInlineStylePropertyValue("width"));
        return pinIslandWidth(width);
    }

    /** The speaking island's room in the header: whatever it shows now, never less than the reserve. */
    static double pinIslandWidth(double islandWidth) {
        return Math.max(islandWidth > 0.0 ? islandWidth : 4.6 * 9.0, ISLAND_RESERVE);
    }

    /** The speaking island with an eight-character name: the widest the phone keeps room for. */
    static final double ISLAND_RESERVE = islandWidth(IslandState.SPEAKING, "观测者观测者观测");

    /** Clamps against actual post-layout height; event measurements commit first, while ticks may reuse it. */
    static void fitPinToViewport(Document current, Element pin, HudLayoutState.Box box) {
        fitPinToViewport(current, pin, box, true);
    }

    /** Fits a saved phone to the viewport, optionally committing pending layout before measuring. */
    static void fitPinToViewport(Document current, Element pin, HudLayoutState.Box box, boolean commit) {
        if (current == null || pin == null || box == null || current.isDisposed()) return;
        // Picked up, the measured box is the transformed one; the box at rest is fitted again on landing.
        if ("1".equals(pin.getAttribute("data-raised"))) return;
        double vh = viewportHeight(current);
        if (vh <= 0.0) return;
        double rectTop;
        double height;
        if (commit) {
            try {
                current.flushPendingStyleUpdates();
                if (current.hasPendingRenderState()) current.commitRenderState();
            } catch (RuntimeException unavailable) {
                return;
            }
            Element.DOMRect rect = pin.getBoundingClientRect();
            if (rect == null) return;
            rectTop = rect.top;
            height = rect.height;
        } else {
            // In ApricityUI 1.3.x, getBoundingClientRect() synchronizes geometry and flushes pending
            // style/render updates. Per-tick settling reads the last committed rect directly so
            // queued render work stays untouched for the render pass.
            com.sighs.apricityui.render.Rect committed = pin.getLayout() == null
                    ? null : pin.getLayout().getCommittedRect();
            if (committed == null || !committed.isDisplayed()
                    || "none".equalsIgnoreCase(pin.getInlineStylePropertyValue("display"))) {
                return;
            }
            var size = committed.getElementSize();
            if (size == null || committed.position == null) return;
            rectTop = committed.position.y + (committed.box == null ? 0.0 : committed.box.getMarginTop());
            height = size.height();
        }
        if (!Double.isFinite(height) || height <= 0.0) return;
        double top = Math.min(box.top() * vh, Math.max(0.0, Math.floor(vh - height)));
        if (Math.abs(top - rectTop) < 0.5) return;
        inline(pin, "top", px(top));
    }

    private void renderPinnedGoal() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        HudCommandDeck.GoalSnapshot goal = HudCommandDeck.GoalSnapshot.current();
        double vw = viewportWidth(current), vh = viewportHeight(current);
        double innerW = Math.max(120.0, (deckContentActive ? HudCommandDeck.DeckMetrics.compute(vw, vh).centerW() : pinWidth(current)) - 32.0);
        String sig = deckContentActive + ":" + goal.active() + ":" + goal.setId() + ":" + goal.goalId() + ":"
                + goal.doneCount() + "/" + goal.totalCount() + ":" + Math.round(innerW);
        if (sig.equals(lastGoalSignature)) return;
        lastGoalSignature = sig;
        if (!deckContentActive) {
            HudCommandDeck.renderCornerGoal(current, goal, innerW);
        } else {
            renderDeckRightWing(current);
        }
    }

    private void applyDeckContentMode(Document current, boolean deckMode) {
        if (current == null || current.isDisposed()) return;
        inline(AuiDom.byId(current, "pinDeckTopEdge"), "display", deckMode ? "block" : "none");
        inline(AuiDom.byId(current, "pinCornerToggles"), "display", deckMode ? "flex" : "none");
        inline(AuiDom.byId(current, "pinDeckRibbon"), "display", deckMode ? "flex" : "none");
        inline(AuiDom.byId(current, "pinGoal"), "display", deckMode || !pinShowGoal() ? "none" : "flex");
        inline(AuiDom.byId(current, "pinTask"), "display", deckMode || !pinShowTask() ? "none" : "flex");
        inline(AuiDom.byId(current, "pinMessages"), "display", deckMode || pinShowChat() ? "flex" : "none");
        if (deckMode) {
            inline(AuiDom.byId(current, "noticeLatestPreview"), "display", "none");
            HudCommandDeck.renderCornerToggles(current, pinShowGoal(), pinShowTask(), pinShowChat(), hoveredControlId);
            renderDeckRightWing(current);
        } else {
            lastDeckWingSignature = null;
            lastGoalSignature = null;
            renderPinnedGoal();
            pinnedTaskText = null;
            renderPinnedTask();
        }
        pinViewportWidth = -1.0;
        renderPinnedMessages();
    }

    private void renderDeckRightWing(Document current) {
        if (current == null || current.isDisposed()) return;
        double vw = viewportWidth(current), vh = viewportHeight(current);
        HudCommandDeck.DeckMetrics m = HudCommandDeck.DeckMetrics.compute(vw, vh);
        HudCommandDeck.GoalSnapshot goal = HudCommandDeck.GoalSnapshot.current();
        Quest selected = null;
        boolean settled = false;
        long revision = -1L;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            QuestStore owner = minecraft == null || minecraft.level == null ? null : QuestStore.forCurrentWorld();
            if (owner != null) {
                selected = owner.trackedTask();
                settled = owner.isServerSettled(selected);
                revision = owner.taskRevision();
            }
        } catch (Throwable unavailable) {
            selected = null;
        }
        String wingSig = Math.round(vw) + "x" + Math.round(vh) + "|"
                + (com.minesystem.client.ui.AisysPageTheme.isNight() ? "D" : "L") + "|"
                + goal.active() + ":" + goal.setId() + ":" + goal.goalId() + ":" + goal.doneCount() + "/" + goal.totalCount() + "|"
                + (selected == null ? "" : selected.id) + ":" + revision + ":" + settled + "|"
                + (hoveredControlId == null ? "" : hoveredControlId) + "|"
                + (pressedControlId == null ? "" : pressedControlId) + "|"
                + pinShowGoal() + ":" + pinShowTask() + ":" + pinShowChat();
        if (wingSig.equals(lastDeckWingSignature)) return;
        lastDeckWingSignature = wingSig;
        TaskHudProjection fullTask = TaskHudProjection.fromDeckGoalSet(
                selected, settled, com.minesystem.goals.GoalRegistry::find,
                HudCommandDeck.RIGHT_TASK_STEP_SLOTS);
        List<String> taskRewards = fullTask != null ? fullTask.rewards() : List.of();
        HudCommandDeck.renderDeckRibbon(current, goal, fullTask, m.centerW(), m.kB());
        HudCommandDeck.renderRightWing(current, m, goal, fullTask, taskRewards, hoveredControlId, pressedControlId);
    }

    private void clearPinnedTask() {
        Document current = document;
        if (AuiDom.byId(current, "pinTask") == null) return;
        renderTaskProjection(current, null);
        pinnedTaskRevision = Long.MIN_VALUE;
    }

    /** Refreshes independently of chat-history revisions; the store supplies only the selected quest. */
    private void renderPinnedTask() {
        Document current = document;
        Element taskElement = AuiDom.byId(current, "pinTask");
        if (taskElement == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        QuestStore owner = minecraft == null || minecraft.level == null ? null : QuestStore.forCurrentWorld();
        long revision = owner == null ? -1L : owner.taskRevision();
        // A layout-editor resize changes the step text width, so it re-lays the rows too.
        double width = pinWidth(current);
        if (owner == pinnedTaskStore && revision == pinnedTaskRevision && Math.abs(width - pinTaskWidth) < 0.5) return;
        if (Math.abs(width - pinTaskWidth) >= 0.5) pinnedTaskText = null;
        pinTaskWidth = width;

        Quest selected = owner == null ? null : owner.trackedTask();
        // An FTB step's fixed chapter/quest field and conditions resolve from its GoalSet.
        TaskHudProjection projection = TaskHudProjection.fromGoalSet(
                selected, owner != null && owner.isServerSettled(selected),
                com.minesystem.goals.GoalRegistry::find);
        renderTaskProjection(current, projection);
        pinnedTaskStore = owner;
        pinnedTaskRevision = revision;
    }

    /** The three step rows fixed in avatar.html (previous, current, next). */
    static final int TASK_ROWS = 3;

    /**
     * Draws the tracked-task card: heading and done/total, title, the whole task's progress line, then the
     * previous / current / next step and how many lie beyond them. With no tracked task it says so in one
     * line rather than vanishing.
     *
     * <p>The rows are fixed in the markup and only filled here, their state written inline (a class change
     * is not recomputed on this engine): a four-pointed star - amber done, blue current, grey later - on a
     * thin rail. The current step is written in full, with its action word, count and a fine progress line;
     * the others are cut to one line.
     */
    private void renderTaskProjection(Document current, TaskHudProjection task) {
        Element box = AuiDom.byId(current, "pinTask");
        if (box == null) return;
        String signature = taskSignature(task);
        if (Objects.equals(signature, pinnedTaskText)) return;
        pinnedTaskText = signature;

        HudPalette pal = HudPalette.current();
        inline(box, "display", !deckContentActive && pinShowTask() ? "flex" : "none");
        if (deckContentActive) renderDeckRightWing(current);
        Element heading = AuiDom.byId(current, "pinTaskHeading");
        text(heading, Component.translatable("minesystem.hud.task.tracking").getString());
        inline(heading, "color", pal.amberAccentText);
        boolean has = task != null;
        Element countEl = AuiDom.byId(current, "pinTaskCount");
        text(countEl, has ? task.doneCount() + " / " + task.totalCount() : "");
        inline(countEl, "color", pal.inkSoft);
        Element title = AuiDom.byId(current, "pinTaskTitle");
        text(title, has ? task.title() : "");
        inline(title, "display", has ? "block" : "none");
        inline(title, "color", pal.ink);
        Element bar = AuiDom.byId(current, "pinTaskBar");
        inline(bar, "display", has ? "block" : "none");
        inline(bar, "background", pal.track);
        Element barFill = AuiDom.byId(current, "pinTaskBarFill");
        inline(barFill, "background", has && task.settled() ? pal.sage : pal.amberGrad);
        inline(barFill, "width",
                (has ? HudLayout.progressPercent(task.doneCount(), task.totalCount()) : 0) + "%");
        // A finished, server-settled task gets a sage wash; ordinary tasks use GLASS_2.
        inline(box, "background", has && task.settled() ? pal.sageWash : pal.glass2);
        inline(box, "border", has && task.settled() ? pal.settledBorder : "1px solid " + pal.hairSoft);
        inline(box, "border-left", has && task.settled() ? "2px solid " + pal.sage : "2px solid " + pal.amber);
        inline(box, "border-radius", "10px");
        inline(box, "box-shadow", "none");

        List<TaskHudProjection.StepView> views = has ? task.steps() : List.of();
        double pinWidth = pinWidth(current) - PHONE_TASK_INSET;
        for (int i = 0; i < TASK_ROWS; i++) {
            TaskHudProjection.StepView step = i < views.size() ? views.get(i) : null;
            renderTaskRow(current, i, step, step != null && step.index() == task.currentIndex(), pinWidth + PHONE_TASK_INSET);
        }
        Element steps = AuiDom.byId(current, "pinTaskSteps");
        inline(steps, "display", !views.isEmpty() ? "flex" : "none");
        Element rail = AuiDom.byId(current, "pinTaskRail");
        inline(rail, "display", views.size() > 1 ? "block" : "none");
        inline(rail, "background", pal.hairSoft);

        Element more = AuiDom.byId(current, "pinTaskMore");
        int rest = has ? task.remainingAfterWindow() : 0;
        text(more, rest > 0 ? Component.translatable("minesystem.hud.task.more", rest).getString() : "");
        inline(more, "display", rest > 0 ? "block" : "none");
        inline(more, "color", pal.inkFaint);

        Element status = AuiDom.byId(current, "pinTaskStatus");
        String statusText = !has ? "" : task.settled()
                ? Component.translatable("minesystem.hud.task.settled").getString()
                : task.progressComplete()
                ? Component.translatable("minesystem.hud.task.awaitingSettlement").getString() : "";
        text(status, statusText);
        inline(status, "display", statusText.isEmpty() ? "none" : "block");
        inline(status, "color", pal.sage);

        Element empty = AuiDom.byId(current, "pinTaskEmpty");
        text(empty, has ? "" : Component.translatable("minesystem.hud.noTrackedTask").getString());
        inline(empty, "display", has ? "none" : "block");
        inline(empty, "color", pal.ink);
        Element emptyHint = AuiDom.byId(current, "pinTaskEmptyHint");
        text(emptyHint, has ? "" : Component.translatable("minesystem.hud.noTrackedTask.hint").getString());
        inline(emptyHint, "display", has ? "none" : "block");
        inline(emptyHint, "color", pal.inkSoft);
        AuiDom.touch(box);
    }

    /** One fixed step row: hidden without a step, otherwise its star, words, count and (current) progress. */
    private void renderTaskRow(Document current, int i, TaskHudProjection.StepView step, boolean now, double pinWidth) {
        Element row = AuiDom.byId(current, "ptRow" + i);
        if (row == null) return;
        if (step == null) {
            inline(row, "display", "none");
            return;
        }
        HudPalette pal = HudPalette.current();
        String state = step.done() ? "done" : now ? "now" : "later";
        inline(row, "display", "flex");
        inline(row, "background", now ? pal.amberWash : "transparent");
        inline(row, "border", now ? "1px solid " + pal.hairSoft : "1px solid transparent");
        inline(row, "color", now ? pal.ink : step.done() ? pal.inkFaint : pal.inkSoft);
        Element mkDone = AuiDom.byId(current, "ptMk" + i + "Done");
        inline(mkDone, "display", "done".equals(state) ? "flex" : "none");
        inline(mkDone, "color", pal.amberDeep);
        Element mkNow = AuiDom.byId(current, "ptMk" + i + "Now");
        inline(mkNow, "display", "now".equals(state) ? "flex" : "none");
        inline(mkNow, "color", pal.sky);
        Element mkLater = AuiDom.byId(current, "ptMk" + i + "Later");
        inline(mkLater, "display", "later".equals(state) ? "flex" : "none");
        inline(mkLater, "color", pal.inkFaint);

        boolean confirmStep = step.requiresConfirm();
        String counted = confirmStep
                ? com.minesystem.tasks.StepText.confirmBadge(step.done())
                : (step.hasProgress() && step.count() > 1 ? step.progress() + "/" + step.count() : "");
        String baseText = step.description();
        String[] split = now ? splitStepVerb(step.type(), baseText) : new String[]{"", baseText};
        Element verb = AuiDom.byId(current, "ptV" + i);
        text(verb, split[0]);
        inline(verb, "display", split[0].isEmpty() ? "none" : "block");
        inline(verb, "background", pal.skyWash);
        inline(verb, "color", pal.sky);
        double width = taskStepTextWidthForLayout(pinWidth, counted, split[0]);
        // Line 1: clean step description only (structured objective / FTB chapter-quest badges live on Line 2).
        String body = split[1];
        Element label = AuiDom.byId(current, "ptTx" + i);
        text(label, now ? body : oneLine(body, width, 0.95 * 9.0));
        inline(label, "width", px(width));
        inline(label, "white-space", now ? "normal" : "nowrap");
        inline(label, "color", now ? pal.ink : step.done() ? pal.inkFaint : pal.inkSoft);
        // Safety net: the engine's own wrap height can disagree with its line breaking for some glyphs (the
        // subscript in "FeS₂", full-width brackets), clipping the last lines. Reserve the lines we count.
        inline(label, "min-height", now ? px(wrappedLines(body, width, 0.95 * 9.0) * TASK_LABEL_LINE_HEIGHT_PX) : "0px");
        Element count = AuiDom.byId(current, "ptC" + i);
        text(count, counted);
        inline(count, "display", counted.isEmpty() ? "none" : "block");
        if (step.done()) {
            inline(count, "color", pal.sage);
            inline(count, "background", pal.sageWash);
            inline(count, "border", pal.settledBorder);
        } else if (confirmStep) {
            inline(count, "color", pal.amberAccentText);
            inline(count, "background", pal.amberWashHot);
            inline(count, "border", "1px solid " + pal.hairHot);
        } else {
            inline(count, "color", pal.sky);
            inline(count, "background", pal.skyWash);
            inline(count, "border", pal.workingBorder);
        }

        // Line 2: colored structured objective / FTB confirmation location fields.
        double metaWidth = Math.max(48.0, taskStepTextWidthForLayout(pinWidth, "", ""));
        String primaryField = "";
        boolean primaryAmber = false;
        String secondaryField = "";
        if (confirmStep) {
            if (!step.done() && !step.ftbLocation().isEmpty()) {
                primaryField = now ? step.ftbLocation() : oneLine(step.ftbLocation(), Math.max(24.0, metaWidth - 8.0), 0.78 * 9.0);
                primaryAmber = true;
            }
            if (now && !step.need().isEmpty()) {
                secondaryField = step.need();
            }
        } else if (now && !step.need().isEmpty()) {
            primaryField = step.need();
        }
        Element fieldEl = AuiDom.byId(current, "ptField" + i);
        if (fieldEl != null) {
            text(fieldEl, primaryField);
            inline(fieldEl, "display", primaryField.isEmpty() ? "none" : "block");
            if (!primaryField.isEmpty()) {
                inline(fieldEl, "width", px(metaWidth));
                inline(fieldEl, "white-space", now ? "normal" : "nowrap");
                inline(fieldEl, "min-height", now
                        ? px(wrappedLines(primaryField, Math.max(24.0, metaWidth - 8.0), 0.78 * 9.0) * TASK_FIELD_LINE_HEIGHT_PX + 2.0)
                        : "0px");
                inline(fieldEl, "color", primaryAmber ? pal.amberAccentText : pal.sky);
                inline(fieldEl, "background", primaryAmber ? pal.amberWashHot : pal.skyWash);
                inline(fieldEl, "border", primaryAmber ? "1px solid " + pal.hairHot : pal.workingBorder);
            } else {
                inline(fieldEl, "min-height", "0px");
            }
        }
        Element needEl = AuiDom.byId(current, "ptNeed" + i);
        if (needEl != null) {
            text(needEl, secondaryField);
            inline(needEl, "display", secondaryField.isEmpty() ? "none" : "block");
            if (!secondaryField.isEmpty()) {
                inline(needEl, "width", px(metaWidth));
                inline(needEl, "white-space", "normal");
                inline(needEl, "min-height",
                        px(wrappedLines(secondaryField, Math.max(24.0, metaWidth - 8.0), 0.78 * 9.0) * TASK_FIELD_LINE_HEIGHT_PX + 2.0));
                inline(needEl, "color", pal.sky);
                inline(needEl, "background", pal.skyWash);
                inline(needEl, "border", pal.workingBorder);
            } else {
                inline(needEl, "min-height", "0px");
            }
        }
        Element metaEl = AuiDom.byId(current, "ptMeta" + i);
        inline(metaEl, "display", (!primaryField.isEmpty() || !secondaryField.isEmpty()) ? "flex" : "none");

        boolean bar = now && step.hasProgress() && step.count() > 1;
        Element mini = AuiDom.byId(current, "ptMini" + i);
        inline(mini, "display", bar ? "block" : "none");
        inline(mini, "background", pal.track);
        Element miniFill = AuiDom.byId(current, "ptMiniFill" + i);
        inline(miniFill, "background", pal.sky);
        inline(miniFill, "width",
                (bar ? HudLayout.progressPercent((int) Math.min(Integer.MAX_VALUE, step.progress()), step.count()) : 0) + "%");
    }
    /** The step label's line box: font 0.95rem x line-height 1.45 at the 9px rem (avatar.html .pt-step). */
    static final double TASK_LABEL_LINE_HEIGHT_PX = 0.95 * 9.0 * 1.45;
    /** The structured field pill line box: font 0.78rem x line-height 1.38 at 9px rem (avatar.html .pt-field). */
    static final double TASK_FIELD_LINE_HEIGHT_PX = 0.78 * 9.0 * 1.38;

    /** Lines a greedy per-character wrap of {@code text} needs in {@code width} px at {@code font} px (at least 1). */
    static int wrappedLines(String text, double width, double font) {
        if (text == null || text.isEmpty()) return 1;
        double limit = Math.max(font, width);
        int lines = 1;
        double used = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            double w = HudLayout.estimateTextWidth(new String(Character.toChars(cp)), font);
            if (used + w > limit + 0.01 && used > 0) { lines++; used = 0; }
            used += w;
        }
        return lines;
    }


    /**
     * The current step's action word, shown as its own small tag, and the rest: only when the step kind has
     * a word and the label opens with it ("收集 熔炼出的铁锭" -> "收集", "熔炼出的铁锭"). Otherwise no tag.
     */
    static String[] splitStepVerb(String type, String label) {
        String text = label == null ? "" : label;
        if (!com.minesystem.tasks.StepText.hasAction(type)) return new String[]{"", text};
        String verb = com.minesystem.tasks.StepText.action(type);
        if (verb == null || verb.isBlank() || !text.startsWith(verb + " ")) return new String[]{"", text};
        String rest = text.substring(verb.length() + 1).strip();
        return rest.isEmpty() ? new String[]{"", text} : new String[]{verb, rest};
    }

    /** {@code text} cut to fit {@code width} px at {@code fontPx} on one line, with "…" when cut. */
    static String oneLine(String text, double width, double fontPx) {
        if (text == null) return "";
        String flat = text.replace('\n', ' ').strip();
        if (HudLayout.estimateTextWidth(flat, fontPx) <= width) return flat;
        double ellipsis = HudLayout.estimateTextWidth("…", fontPx);
        int end = flat.length();
        while (end > 0 && HudLayout.estimateTextWidth(flat.substring(0, end), fontPx) + ellipsis > width) {
            end = flat.offsetByCodePoints(end, -1);
        }
        return flat.substring(0, end).stripTrailing() + "…";
    }

    /**
     * The step label's width inside a pin {@code pinWidth} px wide (9px rem, see avatar.html): the window's
     * border, the task card's side padding, the row's padding, the star with the row gap, and the count with
     * its gap when there is one, less a pixel of slack.
     */
    static double taskStepTextWidth(double pinWidth, String count) {
        double rem = 9.0;
        double used = 2.0 + 2 * 0.9 * rem + (0.25 + 0.4) * rem + (1.0 + 0.5) * rem + 1.0;
        if (count != null && !count.isEmpty()) used += HudLayout.estimateTextWidth(count, 0.72 * rem) + 0.35 * rem;
        return Math.max(3.0 * rem, pinWidth - used);
    }

    /** Exact step-label width inside {@code #hudPin} of outer width {@code pinWidth}, accounting for all CSS insets. */
    static double taskStepTextWidthForLayout(double pinWidth, String count, String verb) {
        double rem = 9.0;
        // #hudPin border (2) + padding (1.3rem) + #pinTask border (3) + padding (1.6rem)
        // + .pt-step border (2) + padding (0.65rem) + gap (0.5rem) + .pt-mk (1rem) + 8px safety
        double used = 2.0 + 1.3 * rem + 3.0 + 1.6 * rem + 2.0 + 0.65 * rem + 0.5 * rem + 1.0 * rem + 8.0;
        if (verb != null && !verb.isEmpty()) {
            used += HudLayout.estimateTextWidth(verb, 0.78 * rem) + 0.8 * rem + 0.35 * rem + 2.0;
        }
        if (count != null && !count.isEmpty()) {
            used += HudLayout.estimateTextWidth(count, 0.85 * rem) + 0.72 * rem + 2.0 + 0.35 * rem;
        }
        return Math.max(3.0 * rem, pinWidth - used);
    }

    /** Everything the card shows, so an unchanged projection does not rebuild its rows. */
    private static String taskSignature(TaskHudProjection task) {
        if (task == null) return "none";
        StringBuilder text = new StringBuilder(task.id()).append('\u0000').append(task.title())
                .append('\u0000').append(task.doneCount()).append('/').append(task.totalCount())
                .append('\u0000').append(task.currentIndex()).append('\u0000').append(task.settled())
                .append('\u0000').append(task.remainingAfterWindow());
        for (TaskHudProjection.StepView step : task.steps()) {
            text.append('\u0000').append(step.index()).append(':').append(step.type()).append(':')
                    .append(step.label()).append(':').append(step.description()).append(':')
                    .append(step.progress()).append('/').append(step.count())
                    .append(':').append(step.done()).append(':').append(step.hasProgress())
                    .append(':').append(step.need()).append(':').append(step.ftbLocation())
                    .append(':').append(step.requiresConfirm());
        }
        return text.toString();
    }

    private void renderPinnedMessages() {
        Document current = document;
        Element list = AuiDom.byId(current, "pinMessages");
        if (list == null) return;
        // Conversation history now lives in Quick Chat (HudComposeScreen); keep #pinMessages hidden.
        inline(list, "display", "none");
    }

    private void renderStaticMessagePool(Document current, List<HudPinData.Message> window,
                                         double pinWidth, boolean deckMode, HudCommandDeck.DeckMetrics m) {
        double innerW = Math.max(80.0, pinWidth - (deckMode ? 44.0 : 36.0));
        double fontPx = deckMode ? m.fs(11.5) : 0.95 * m.rem();
        for (int i = 0; i < LOG_ROWS_DECK; i++) {
            Element row = AuiDom.byId(current, "msgRow" + i);
            if (row == null) continue;
            if (i >= window.size()) {
                inline(row, "display", "none");
                continue;
            }
            HudPinData.Message message = window.get(i);
            boolean user = "user".equals(message.role());
            String rawText = user ? message.text() : ExpressionTagStream.stripLeadingTag(message.text());
            int maxLines = deckMode ? 5 : (i == window.size() - 1 ? NEWEST_LOG_LINES : OLDER_LOG_LINES);
            String clamped = HudCommandDeck.clampLines(rawText, innerW, fontPx, maxLines);

            HudPalette pal = HudPalette.current();
            inline(row, "display", "flex");
            inline(row, "flex-direction", "column");
            inline(row, "padding", deckMode ? "5px 8px" : "2px 5px");
            inline(row, "margin-bottom", deckMode ? "4px" : "3px");
            inline(row, "border-radius", deckMode ? "6px" : "4px");
            inline(row, "background", deckMode && user ? pal.skyWash : "transparent");
            inline(row, "border-top", i > 0 ? "1px solid " + pal.hairSoft : "none");
            inline(row, "border-left", "2px solid transparent");
            inline(row, "opacity", "1");
            boolean oldestDimmed = i == 0 && window.size() >= (deckMode ? 6 : LOG_ROWS_COMPACT);

            Element who = AuiDom.byId(current, "msgWho" + i);
            if (who != null) {
                text(who, logWho(message.role()) + " ›");
                inline(who, "color", user ? pal.amberAccentText : pal.sage);
                inline(who, "font-size", px(deckMode ? m.fs(10.0) : 0.88 * m.rem()));
            }
            Element time = AuiDom.byId(current, "msgTime" + i);
            if (time != null) {
                inline(time, "display", deckMode ? "block" : "none");
                if (deckMode) text(time, "");
            }
            Element txt = AuiDom.byId(current, "msgText" + i);
            if (txt != null) {
                text(txt, clamped);
                inline(txt, "width", px(innerW));
                inline(txt, "font-size", px(fontPx));
                inline(txt, "line-height", deckMode ? "1.5" : "1.33");
                inline(txt, "color", oldestDimmed ? pal.inkSoft : (user ? pal.inkSoft : pal.ink));
            }
            if (!user) pinRows.add(new PinRow(row, rawText));
        }
    }

    static int deckVisibleMessageCount(List<HudPinData.Message> recent, int offset, HudCommandDeck.DeckMetrics m) {
        if (recent == null || recent.isEmpty()) return 0;
        double availH = Math.max(120.0, m.hD() - 218.0);
        double textW = Math.max(80.0, m.centerW() - 44.0);
        double fontPx = m.fs(11.5);
        double lineH = fontPx * 1.5;
        int end = Math.max(Math.min(LOG_ROWS_DECK, recent.size()), recent.size() - Math.max(0, offset));
        double used = 0.0;
        int count = 0;
        for (int idx = end - 1; idx >= 0 && count < LOG_ROWS_DECK; idx--) {
            String t = recent.get(idx).text();
            String clamped = HudCommandDeck.clampLines(t, textW, fontPx, 5);
            int lines = Math.min(5, Math.max(1, wrappedLines(clamped, textW, fontPx)));
            double rowH = lines * lineH + 22.0;
            if (count >= 2 && used + rowH > availH) break;
            used += rowH;
            count++;
        }
        return Math.max(Math.min(2, recent.size()), count);
    }

    /** The {@code rows} lines ending {@code offset} lines before the newest. */
    static List<HudPinData.Message> logWindow(List<HudPinData.Message> recent, int rows, int offset) {
        if (recent == null || recent.isEmpty() || rows <= 0) return List.of();
        int end = Math.max(Math.min(rows, recent.size()), recent.size() - Math.max(0, offset));
        return List.copyOf(recent.subList(Math.max(0, end - rows), end));
    }

    /** "你" for the player's lines, her name for hers. */
    private String logWho(String role) {
        return "user".equals(role) ? Component.translatable("minesystem.hud.log.you").getString() : speakerName();
    }

    /** Her rows in the pinned list with their text, newest last, for the read-aloud highlight. */
    private record PinRow(Element row, String text) { }
    private final List<PinRow> pinRows = new java.util.ArrayList<>();
    private Element readingRow;

    /**
     * Marks the row holding the line being read with an amber wash, as the subtitle used to show it: the
     * newest of her rows that contains the line. Nothing while folded (the flash line shows it), behind a
     * page, or between lines.
     */
    private void highlightReadingRow(HudSentenceTimeline.Line line, boolean folded) {
        Element wanted = null;
        if (line != null && !line.alert() && !folded && !minecraftScreenOpen()) {
            String said = line.text() == null ? "" : line.text().strip();
            for (int i = pinRows.size() - 1; i >= 0 && !said.isEmpty(); i--) {
                if (pinRows.get(i).text() != null && pinRows.get(i).text().contains(said)) {
                    wanted = pinRows.get(i).row();
                    break;
                }
            }
        }
        if (wanted == readingRow) return;
        if (readingRow != null) {
            inline(readingRow, "background", "transparent");
            inline(readingRow, "border-left", "2px solid transparent");
        }
        if (wanted != null) {
            HudPalette pal = HudPalette.current();
            inline(wanted, "background", pal.amberWash);
            if (deckContentActive) inline(wanted, "border-left", "2px solid " + pal.amber);
        }
        readingRow = wanted;
    }

    /** The pin's effective width after fitting the status-bar island, clock and dot into the viewport. */
    private double pinWidth(Document current) {
        return effectivePinWidth(current, layout().pin(), pinIslandWidth(current));
    }

    /** Uses automatic sizing for standalone callers such as the native layout fixture. */
    static Element createPinnedMessage(Document current, String role, String text) {
        return createPinnedMessage(current, role, text, HudLayout.automaticPinWidth(viewportWidth(current)));
    }

    static Element createPinnedMessage(Document current, String role, String text, double pinWidth) {
        return createPinnedMessage(current, role, "user".equals(role) ? "you" : "", text, pinWidth);
    }

    /**
     * One line of the phone's log: who ("你 ›" or her name "›") and the words, cut to two lines so the log
     * never needs to scroll. The words sit in their own child with a numeric width, as in the chat page:
     * text set straight on a padded row was laid out against one width and painted against another.
     */
    static Element createPinnedMessage(Document current, String role, String who, String text, double pinWidth) {
        return createPinnedMessage(current, role, who, text, pinWidth, 2);
    }

    /** Lines a log row may take: the newest, and each older one. */
    static final int NEWEST_LOG_LINES = 6;
    static final int OLDER_LOG_LINES = 3;

    static Element createPinnedMessage(Document current, String role, String who, String text, double pinWidth,
                                       int lines) {
        Element row = AuiDom.create(current, "div", "hud-pin-message " + role);
        String label = (who == null || who.isBlank() ? "" : who + " ") + "›";
        Element whoElement = AuiDom.create(current, "span", "hud-pin-message-who");
        whoElement.setTextContent(label);
        double font = 0.85 * 9.0;
        double width = logTextWidth(pinWidth, label, font);
        Element body = AuiDom.create(current, "div", "hud-pin-message-text");
        body.setInlineStyleProperty("width", String.format(java.util.Locale.ROOT, "%.1fpx", width));
        body.setInlineStyleProperty("box-sizing", "border-box");
        body.setTextContent(clampLines(text == null ? "" : text.strip(), width, font, Math.max(1, lines)));
        Document.runWithContext(current, () -> {
            row.appendChild(whoElement);
            row.appendChild(body);
        });
        return row;
    }

    /** The words' width in a log row: the phone less its frame and padding, the label and the gap. */
    static double logTextWidth(double pinWidth, String label, double font) {
        double rem = 9.0;
        double used = 2 * 0.5 * rem + 2 * 1.1 * rem + HudLayout.estimateTextWidth(label, font) + 0.35 * rem + 3.0;
        return Math.max(4.0 * rem, pinWidth - used);
    }

    /** {@code text} on one line, cut to fit {@code lines} lines of {@code width} at {@code font}, "…" when cut. */
    static String clampLines(String text, double width, double font, int lines) {
        if (text == null || text.isEmpty()) return "";
        String flat = text.replaceAll("\\s*\\n\\s*", " ");
        // A font's width of slack per line, for where a wrap breaks short of the edge.
        double room = lines * (width - font);
        if (HudLayout.estimateTextWidth(flat, font) <= room) return flat;
        double budget = room - HudLayout.estimateTextWidth("…", font);
        int end = 0;
        while (end < flat.length()) {
            int next = flat.offsetByCodePoints(end, 1);
            if (HudLayout.estimateTextWidth(flat.substring(0, next), font) > budget) break;
            end = next;
        }
        return flat.substring(0, end).stripTrailing() + "…";
    }

    private static double viewportWidth(Document current) {
        try {
            return current == null ? 0.0 : current.getViewportSize().width();
        } catch (RuntimeException unavailable) {
            return 0.0;
        }
    }

    private void applyPresentationLayout() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin != null) {
            String side = AisysConfig.HUD_PIN_SIDE.get();
            if (side == null || !(side.equalsIgnoreCase("left") || side.equalsIgnoreCase("right"))) side = "right";
            pin.setAttribute("data-side", side.toLowerCase(java.util.Locale.ROOT));
        }
        if (!deckContentActive && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) applyPinVisibility();
        renderPinnedMessages();
        renderPinnedTask();
        settlePinPlacement();
    }

    /** Reapply geometry without resetting the last clamp, then fit the final native content height. */
    private void settlePinPlacement() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin == null) return;
        if (pick != Pick.REST || "1".equals(pin.getAttribute("data-raised"))) return;
        String side = pin.getAttribute("data-side");
        placePinGeometry(current, pin, layout().pin(), side == null ? "right" : side, pinIslandWidth(current), false);
        fitPinToViewport(current, pin, layout().pin(), false);
    }

    private static String normalisedCorner() {
        String raw = AisysConfig.HUD_CORNER.get();
        if (raw == null) return CORNERS[0];
        String normalised = raw.trim().toLowerCase().replace('-', '_');
        for (String corner : CORNERS) {
            if (corner.equals("corner-" + normalised.replace('_', '-'))) return corner;
        }
        return CORNERS[0];
    }

    // ---- state -------------------------------------------------------------

    /** True while a turn is in flight (generating or being spoken). */
    public boolean isThinking() {
        return phase != Phase.IDLE;
    }

    /**
     * The phase the current facts imply.
     *
     * <p>Read from the two things that actually know: the agent loop is busy while a
     * turn is generated, and the voice reports a reply in progress from the first held
     * sentence until the last one has finished playing - which covers the synthesis
     * gaps that used to fall through. A sentence counts as being read only while audio
     * is really playing, so the bubble returns to dots between sentences rather than
     * standing on the previous line.
     */
    private static Phase phaseOf() {
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        boolean speaking = voice != null && voice.isSpeakingPlayback();
        boolean voiceBusy = voice != null && voice.isReplying();
        com.minesystem.agent.AgentLoop loop = AisysMod.getAgentLoop();
        boolean generating = loop != null && loop.isBusy() && !loop.isAffinityReviewBusy();
        return phaseFor(generating, speaking, voiceBusy);
    }

    static Phase phaseFor(boolean generating, boolean playing, boolean speechPending) {
        if (generating) return Phase.WORKING;
        if (playing || speechPending) return Phase.SPEAKING;
        return Phase.IDLE;
    }

    /** Recomputes the phase and applies it when the phase or spoken sentence changes. Client thread. */
    private void refreshPhase() {
        try (Document.ContextScope overlayScope = overlayContext()) {
            if (!enabled) return;
        Phase wanted = phaseOf();
        if (wanted == phase) {
            // Voice callbacks only publish data; repaint a subtitle when the
            // sentence changes without re-running the whole phase transition.
            if (phase == Phase.SPEAKING
                    && !java.util.Objects.equals(shownSpeechSentence, speakingSentence)) {
                applyPhase();
            }
            return;
        }
        Phase previous = phase;
        phase = wanted;
        // A new turn clears the record of what the last one did. Set before the phase is
        // drawn, because drawing SPEAKING is what marks the turn as having been heard.
        if (previous == Phase.IDLE) {
            spokenThisTurn = false;
            // A new turn: lines left over from the last one are no longer what she is saying.
            bubbleQueue.clear();
            liveShownLines = 0;
        }
        applyPhase();

        // The end of a turn used to be handled by the store listener alone, and that is
        // not enough: the assistant message is stored while the loop is still busy, so
        // the listener saw the reply in the WORKING phase and deliberately said nothing.
        // The tick's poller was no better - it ran before this method, read a phase that
        // had not been recomputed yet, and skipped the very reply it was looking at. So
        // the ending is handled here, where the transition is known.
        if (!previewOwedAtTurnEnd(previous, phase, spokenThisTurn)) return;
        // The count is already right: the reply was stored before the loop went idle, so
        // the badge - drawn later in this same tick - carries it. This is the preview.
        // Presented unconditionally rather than through the poller's de-duplication: a
        // reply that happens to repeat the previous one still has to appear.
        if (subtitleMode()) {
            hideBubbleVisual();
            renderSubtitle();
        } else if (!presentNewestUnread(false) && dotsShown) hideBubbleNow();
        }
    }

    /**
     * Whether a turn's ending owes the player the reply's preview.
     *
     * <p>The question is not "is the voice on" but "did any audio actually play". With the
     * voice off nothing ever plays, so the stream finishing is the moment the unread count
     * and the truncated preview go up - there is no audio to announce the reply otherwise,
     * which is exactly what was asked for.
     *
     * <p>With the voice on, a spoken turn ends by having been read out: its last sentence
     * is in the bubble, and a truncated preview there would replace what the player was
     * just listening to. But a turn that never produced audio - synthesis failed, or the
     * adapter was unreachable - has said nothing at all, and the preview is then the only
     * way the reply gets seen. Asking whether audio played covers both without needing to
     * know why it did not.
     *
     * <p>A pure function so the rule is checkable without a client, which is the only way
     * an ordering bug like the one above stays fixed.
     */
    static boolean previewOwedAtTurnEnd(Phase previous, Phase now, boolean spokenThisTurn) {
        if (previous == Phase.IDLE || now != Phase.IDLE) return false;
        return !spokenThisTurn;
    }

    /**
     * Applies the phase-specific geometry and text wrapping to a HUD bubble.
     *
     * <p>This is kept separate from the phase content writes so the fixed thinking line
     * and the ordinary prose layout share one DOM contract. It is also intentionally
     * package-visible: the AUI element path can be checked without a running client.
     */
    static void applyBubbleLayout(Element bubble, Phase phase, int portraitSize) {
        if (bubble == null || phase == null) return;
        switch (phase) {
            case WORKING -> {
                bubble.setInlineStyleProperty("width", thinkingBubbleWidth() + "px");
                bubble.setInlineStyleProperty("white-space", "nowrap");
                bubble.setInlineStyleProperty("overflow", "hidden");
            }
            case SPEAKING -> {
                bubble.setInlineStyleProperty("width", bubbleWidth(Math.max(16, portraitSize)) + "px");
                bubble.setInlineStyleProperty("white-space", "pre-wrap");
                bubble.setInlineStyleProperty("overflow", "visible");
            }
            case IDLE -> {
                bubble.setInlineStyleProperty("white-space", "pre-wrap");
                bubble.setInlineStyleProperty("overflow", "visible");
            }
        }
    }
    /** Draws whatever the current phase calls for. Client thread, idempotent. */
    private void applyPhase() {
        Document current = document;
        if (current == null || current.isDisposed()) {
            if (phase != Phase.IDLE) {
                show();
                current = document;
            }
            if (current == null) return;
        }
        Element bubble = AuiDom.byId(current, "bubble");
        if (bubble == null) return;

        applyBubbleLayout(bubble, phase, AisysConfig.HUD_SIZE.get());
        switch (phase) {
            case WORKING -> {
                setBubbleParts(current, speakerName() + "：", DOTS[0]);
                // In subtitle mode the same indicator frame is drawn by the status chip instead.
                bubble.setInlineStyleProperty("display", subtitleMode() ? "none" : "block");
                bubbleHideAt = 0L;   // an in-flight turn does not time out
                dotFrame = 0;
                dotStepAt = System.currentTimeMillis();
                shownDoing = null;
                dotsShown = true;
                AuiDom.touch(bubble);
            }
            case SPEAKING -> {
                if (subtitleMode()) {
                    shownSpeechSentence = speakingSentence;
                    bubble.setInlineStyleProperty("display", "none");
                    bubbleHideAt = 0L;
                    dotsShown = false;
                    renderSubtitle();
                } else {
                    String sentence = speakingSentence == null ? "正在准备朗读…" : speakingSentence;
                    shownSpeechSentence = speakingSentence;
                    setBubbleParts(current, speakerName() + "：", sentence);
                    bubble.setInlineStyleProperty("display", "block");
                    bubbleHideAt = 0L;
                    dotsShown = false;
                    AuiDom.touch(bubble);
                }
            }
            case IDLE -> {
                if (subtitleMode()) {
                    bubble.setInlineStyleProperty("display", "none");
                    bubbleHideAt = 0L;
                } else {
                    int seconds = AisysConfig.HUD_BUBBLE_SECONDS.get();
                    bubbleHideAt = HudBubbleLifetime.deadline(System.currentTimeMillis(), seconds);
                }
            }
        }
        applyVisibility();
    }

    /**
     * The companion's name, as shown before its messages. Read from the bound persona
     * so the HUD follows it, with a fallback for the window before any world state
     * exists.
     */
    /** Package-private seam so headless DOM layout tests can supply speaker names even when AisysMod is unbootstrapped. */
    String testSpeakerOverride;

    private String speakerName() {
        if (testSpeakerOverride != null) return testSpeakerOverride;
        try {
            var state = AisysMod.companion() == null ? null : AisysMod.companion().state();
            if (state != null) {
                var persona = com.minesystem.persona.PersonaRegistry.get(state.personaId());
                if (persona != null && persona.codename != null && !persona.codename.isBlank()) return persona.codename;
                if (persona != null && persona.name != null && !persona.name.isBlank()) return persona.name;
            }
        } catch (Throwable t) {
            // Naming is cosmetic; never let it break the overlay.
        }
        return "";
    }

    /** Writes the speaker prefix and the message body into the bubble. */
    private void setBubbleParts(Document current, String who, String body) {
        Element whoEl = AuiDom.byId(current, "who");
        Element lineEl = AuiDom.byId(current, "line");

        // Older page without the split markup: fall back to the whole bubble.
        if (whoEl == null || lineEl == null) {
            Element bubble = AuiDom.byId(current, "bubble");
            if (bubble == null) return;
            bubble.setTextContent((who == null ? "" : who) + (body == null ? "" : body));
            AuiDom.touch(bubble);
            return;
        }

        String prefix = who == null ? "" : who;
        whoEl.setTextContent(prefix);
        lineEl.setTextContent(body == null ? "" : body);
        AuiDom.touch(whoEl);
        AuiDom.touch(lineEl);
    }

    /**
     * Shows the HUD only while there is something to show.
     *
     * <p>Set inline rather than by toggling a class, because a class change does not
     * recompute the element here (see the class note). Must run on the client thread.
     *
     * <p>Idempotent and cheap when nothing changed, so {@link #tick} can call it every
     * frame. That is what keeps the HUD honest: it is a *state* mirror, and AUI only
     * re-draws a normal Overlay once no Screen is open — so if the visibility was settled
     * while a Screen was up (a reply arrived behind the chat page and its bubble expired),
     * the inline value was already "hidden" and the HUD stayed invisible after the player
     * left the page. Re-evaluating every tick makes the drawn state follow the real one.
     */
    private void applyVisibility() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element hud = AuiDom.byId(current, "hud");
        if (hud == null) return;

        // Unread keeps the HUD up on its own. The bubble times out, but an unseen reply is
        // still something to say, and the badge is what carries that — so the frame stays
        // instead of hiding and taking the badge with it.
        if (System.currentTimeMillis() >= micPeekUntil) micPeekUntil = 0L;
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        boolean replying = voice != null && voice.isReplying();
        // A reply holds the HUD up through its own synthesis gaps, and the bubble
        // does not expire in that window: it is being read out, not resting.
        if (replying) bubbleHideAt = System.currentTimeMillis() + 5000L;
        // A turn in flight keeps the HUD up for its whole length, synthesis gaps
        // included: it is being read out, not resting.
        // The subtitle presentation has no corner portrait (as in the reference): replies go to the
        // subtitle, and work in flight to the status chip above it.
        String wanted = !subtitleMode() && (phase != Phase.IDLE || bubbleHideAt != 0L || unreadCount() > 0
                || micPeekUntil != 0L) ? "1" : "0";
        // Writing an unchanged value would still mark the element dirty, which at twenty
        // ticks a second is a repaint per tick for nothing.
        if (wanted.equals(hud.getInlineStylePropertyValue("opacity"))) return;
        hud.setInlineStyleProperty("opacity", wanted);
        AuiDom.touch(hud);
    }

    /** Unseen replies, or 0 when there is no store to ask. Safe from any thread. */
    private int unreadCount() {
        ChatStore store = boundStore;
        return store == null ? 0 : store.unreadCount();
    }

    /**
     * Keeps the unread badge in step with the store.
     *
     * <p>Written inline for the same reason as everything else here: a class change does not
     * recompute an element's style on this engine, so a state class would never show or hide
     * it. Only rewritten when the value changes — it runs every tick.
     *
     * <p>The count is capped in the label but not in the log: past a couple of digits the
     * tag would grow wide enough to sit over the art, and the exact number stops mattering
     * once it is more than a handful.
     */
    private void applyBadge() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element badge = AuiDom.byId(current, "badge");
        if (badge == null) return;

        int count = unreadCount();
        String label = badgeLabel(count);
        if (label.equals(shownBadge)) return;
        shownBadge = label;

        if (label.isEmpty()) {
            badge.setInlineStyleProperty("display", "none");
        } else {
            badge.setTextContent(label);
            // `flex` rather than `block`: the badge centres its digit with align/justify,
            // because line-height does not centre a glyph on this engine. Written inline so
            // the value that makes the box a flex container travels with the one that shows
            // it — a class could not, as a class change does not recompute the element.
            badge.setInlineStyleProperty("display", "flex");
        }
        AuiDom.touch(badge);
    }

    /**
     * The badge's text: empty when nothing is unread, "9+" past the cap.
     *
     * <p>Separated so the rule is testable without a document. The cap is the point — the
     * tag sits on the art, and a two-digit count would grow wide enough to cover it, while
     * the exact number stops carrying information past a handful.
     */
    static String badgeLabel(int unread) {
        if (unread <= 0) return "";
        return unread > MAX_BADGE_DIGITS ? MAX_BADGE_DIGITS + "+" : Integer.toString(unread);
    }

    // ---- bubble ------------------------------------------------------------

    /**
     * Drives the bubble from the conversation log.
     *
     * <p>The log is the right place to watch, because it sees every send and every
     * reply regardless of which surface started them (chat page, voice, or being
     * addressed by name). A player message means the companion has started thinking;
     * an assistant message means the reply has landed. That pair is exactly the
     * notification lifecycle the HUD needs, so no other plumbing is.
     */
    private void onMessage(JsonObject message) {
        if (!enabled || message == null || !message.has("role")) return;
        if (!message.has("content") || message.get("content").isJsonNull()) return;
        try (Document.ContextScope overlayScope = overlayContext()) {
            renderPinnedMessages();

        String role = message.get("role").getAsString();
        if ("user".equals(role)) {
            // The phase follows from the loop being busy; re-evaluating now rather than
            // waiting a tick keeps the dots from lagging the keypress.
            Minecraft.getInstance().execute(this::refreshPhase);
            return;
        }
        if (!"assistant".equals(role)) return;

        // Stripped to test whether there is anything to say: a tool round is an assistant
        // message with no content. The display copy is stripped again by showBubble, which
        // every path goes through.
        String text = ExpressionTagStream.stripLeadingTag(message.get("content").getAsString());
        if (text.isBlank()) return;
        // Only when nothing is in flight. While a turn is being generated or spoken the
        // phase owns the bubble (dots, then one sentence at a time), and this full-text
        // preview would jump ahead of the voice - which is what it did in the window
        // before the first sentence started.
        if (phase != Phase.IDLE || subtitleMode()) return;
        showBubble(text);
        }
    }

    /**
     * The microphone state as a coloured dot on the frame's corner: green while
     * the always-on listener is open, red while a voice is actually being
     * captured, hidden when the microphone is closed. Written inline per state
     * change, exactly like the badge.
     */
    private void updateMicIndicator() {
        com.minesystem.voice.VoiceController voice = AisysMod.getVoice();
        boolean capturing = voice != null && (voice.isRecording() || voice.isCapturingSpeech());
        boolean listening = voice != null && voice.isListening();
        // A reply - spoken or still being synthesized between sentences - owns the
        // state: the dot stays red for its whole length, so the gaps read as "she
        // is still answering" instead of looking like an open microphone.
        boolean replying = voice != null && voice.isReplying();
        boolean micOpen = (capturing || listening) && !replying;

        // A peek, not a switch: the HUD comes up to show the state and goes away
        // again on its own, so a player who keeps the portrait hidden does not
        // have it silently turned on for the session by speaking once.
        if (micOpen) {
            micPeekUntil = System.currentTimeMillis() + 3000L;
        }
        if (!micOpen && !enabled) {
            shownMic = "off";
            return;
        }
        if (!enabled) {
            // Only the peek keeps it on screen while it is switched off.
            if (System.currentTimeMillis() < micPeekUntil) {
                if (document == null || document.isDisposed()) show();
            } else {
                shownMic = "off";
                return;
            }
        }

        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element mic = AuiDom.byId(current, "mic");
        if (mic == null) return;

        String state = replying ? "reply"
                : capturing ? "listen"
                : listening ? "ready"
                : "off";
        if (!state.equals(shownMic)) {
            shownMic = state;
            if (state.equals("off")) {
                mic.setInlineStyleProperty("display", "none");
                mic.setInlineStyleProperty("animation", "none");
                AuiDom.touch(mic);
            } else {
                mic.setInlineStyleProperty("display", "block");
                if (state.equals("listen")) {
                    // Yellow, breathing: sound detected, listening.
                    mic.setInlineStyleProperty("background", "#e3c04a");
                    mic.setInlineStyleProperty("animation", "micBreath 1.6s ease-in-out infinite");
                } else {
                    // Green steady: ready and will hear you. Red steady: a reply is
                    // in progress, so the microphone is not taking input.
                    mic.setInlineStyleProperty("background",
                            state.equals("reply") ? "#c94f43" : "#57a65a");
                    mic.setInlineStyleProperty("animation", "none");
                }
                mic.setInlineStyleProperty("box-shadow", "0 0 0 1px rgba(0,0,0,0.45)");
                AuiDom.touch(mic);
            }
        }

        // The reply state is carried by the red mic dot, which already stays lit for the
        // reply's whole length - the synthesis gaps included - so a player reading the
        // silence between sentences sees that she is still answering rather than finished.
        // The bubble itself stays out of it: the name is the name, and the line under it
        // is the sentence being read.

        // The listening caption rides in the bubble while a voice is actually
        // being captured - a short cue, renewed only for the seconds it lasts.
        // Renewing on mere readiness kept the bubble (and the whole HUD) on
        // screen forever whenever the microphone was left always-on.
        if (capturing) chipListeningUntil = System.currentTimeMillis() + 1500L;
        if (capturing && System.currentTimeMillis() >= lastMicCaptionAt + 1000L) {
            lastMicCaptionAt = System.currentTimeMillis();
            bubbleHideAt = System.currentTimeMillis() + 2500L;
            Element lineEl = AuiDom.byId(current, "line");
            if (lineEl != null) {
                lineEl.setTextContent(Component.translatable(
                        "minesystem.voice.listeningShort").getString());
                AuiDom.touch(lineEl);
            }
            applyVisibility();
        }
    }

    private long lastMicCaptionAt;
    /** The newest spoken reply before the active timeline began; its successor is the one being shown. */
    private JsonObject readBaseline;
    /** True until the active timeline's reply has been acknowledged (or ruled out). */
    private boolean readAckPending;
    /** True when an ordinary line of the active reply was missed (speech behind a page or AFK drop). */
    private boolean subtitleMissed;
    /** Distinct reply ids whose subtitle lines actually appeared visibly on screen. */
    private final java.util.Set<Long> visibleReplyIds = new java.util.LinkedHashSet<>();
    /** Until when the subtitle chip says the microphone is hearing the player (ms). */
    private long chipListeningUntil;
    /** The chip text last written, so the per-tick pass does not repaint for nothing. */
    private String shownChip;
    /** In-game layout editing ({@link com.minesystem.client.HudLayoutScreen}). */
    private boolean layoutEditing;
    private HudLayoutState layoutDraft;
    private String savedLayoutText;
    private HudLayoutState savedLayout = HudLayoutState.AUTOMATIC;
    private boolean subtitleSampleShown;
    /** The widget being dragged ("subtitle", "pin", "chip"), or null. */
    private String dragTarget;
    private boolean dragResize;
    private double dragStartX, dragStartY, dragStartWidth, dragStartHeight;
    private HudLayoutState dragStartLayout;
    private long lastDragLayoutAt;
    private String lastDeckWingSignature;
    private static boolean pinShowGoalFallback = true;
    private static boolean pinShowTaskFallback = true;
    private static boolean pinShowChatFallback = true;

    /**
     * One sentence has begun to be spoken. Recorded only: the client thread draws it
     * when it next looks at the phase, so this stays safe to call from the voice worker
     * and the bubble and the audio cannot disagree about which sentence is current.
     */
    public void onSpeechSentence(String sentence) {
        speakingSentence = sentence;
    }

    /** Records speech presentation only; the reply owner advances its own read receipt. */
    public void onSpeechEnd(boolean spokeAudio) {
        speakingSentence = null;
        spokenThisTurn = spokeAudio;
    }

    /**
     * Offers the newest unseen reply to the bubble, when one should be shown. This is the
     * tick's poller, so it keeps its de-duplication: the same reply is offered once, and
     * re-offering never resets the bubble's timeout.
     */
    private void announceUnread() {
        presentNewestUnread(true);
    }

    /**
     * Puts the newest unseen reply in the bubble.
     *
     * <p>Driven by the store's read watermark rather than by "a message arrived", because
     * the two differ in the case that matters: a reply landing while the chat page is open
     * is seen, and one landing while it is closed is not — and only the watermark knows
     * which happened. It also survives the page closing, so a reply that arrived behind the
     * page is announced once the page is gone.
     *
     * <p>Re-offering the same reply is how it stays up until read: after the bubble's own
     * timeout the notice would otherwise be gone even though the reply was never seen.
     * {@link #announced} prevents the re-offer from resetting the timeout, so the bubble
     * still retires on schedule — it just comes back rather than vanishing for good.
     *
     * @param onceOnly true for the poller, which runs every tick and must not re-present a
     *                 reply and so keep resetting the timeout; false for the end of a turn,
     *                 where presenting IS the point and a reply identical to the last one
     *                 still has to appear
     * @return true when a reply was handed to the bubble; false when there was nothing to
     *         offer (nothing unseen, or the player is looking at it), which the end-of-turn
     *         check needs in order to clear a placeholder that has nothing to become
     */
    private boolean presentNewestUnread(boolean onceOnly) {
        if (subtitleMode()) return false;
        ChatStore store = boundStore;
        if (store == null) return false;
        // While a page is open the reply is on screen; a corner bubble would repeat it over
        // the page, which is the reason this HUD hides behind Screens at all.
        if (store.isBeingRead()) return false;

        // The same gate the store listener applies. Without it this poller - which
        // runs every tick - put the whole reply's truncated preview over the first
        // sentence the subtitle had just displayed.
        // The same single rule: while a turn is in flight the phase draws the bubble.
        if (phase != Phase.IDLE) return false;

        List<JsonObject> unseen = store.unread();
        if (unseen.isEmpty()) {
            announced = null;
            return false;
        }
        JsonObject newest = unseen.get(unseen.size() - 1);
        // Stripped for the same-as-last comparison: the check must use the text that will
        // actually be displayed, or the same reply would be re-offered every tick. The
        // display copy is stripped again by showBubble.
        String text = ExpressionTagStream.stripLeadingTag(textOf(newest));
        if (text.isBlank()) return false;
        // Already offered; let the timeout run. Skipped at a turn's end, whose whole
        // purpose is to present the reply that just finished.
        if (onceOnly && text.equals(announced)) return false;

        announced = text;
        // The newest turn's lines, one bubble each, in order. Lines the bubble already showed
        // while the turn ran are not shown again at its end.
        List<String> lines = turnLines(unseen, newest);
        int skip = onceOnly ? 0 : Math.min(liveShownLines, lines.size() - 1);
        liveShownLines = 0;
        lines = lines.subList(skip, lines.size());
        bubbleQueue.clear();
        for (int i = 1; i < lines.size(); i++) bubbleQueue.add(lines.get(i));
        bubbleQueueNextAt = System.currentTimeMillis() + lineDwell(lines.get(0));
        showBubble(lines.get(0));
        return true;
    }

    /** The unseen lines that belong to the same turn as {@code newest}, oldest first, tags stripped. */
    static List<String> turnLines(List<JsonObject> unseen, JsonObject newest) {
        List<String> lines = new java.util.ArrayList<>();
        String turn = ChatStore.turnOf(newest);
        for (JsonObject message : unseen) {
            if (message != newest && (turn == null || !turn.equals(ChatStore.turnOf(message)))) continue;
            String line = ExpressionTagStream.stripLeadingTag(textOf(message)).strip();
            if (!line.isEmpty()) lines.add(line);
        }
        if (lines.isEmpty()) lines.add(ExpressionTagStream.stripLeadingTag(textOf(newest)).strip());
        return lines;
    }

    /** How long a line stays before the next takes the bubble: its reading time, never under two seconds. */
    private static long lineDwell(String line) {
        int points = line == null ? 0 : line.codePointCount(0, line.length());
        return Math.max(2000L, HudSentenceTimeline.dwellMillis(points, subtitleSpeed(), 1600L));
    }

    /** Moves the bubble to the turn's next line when the current one has had its time. Client thread. */
    private void advanceBubbleQueue(long now) {
        if (bubbleQueue.isEmpty()) return;
        if (subtitleMode() || phase != Phase.IDLE || (boundStore != null && boundStore.isBeingRead())) {
            bubbleQueue.clear();
            return;
        }
        if (now < bubbleQueueNextAt) return;
        String next = bubbleQueue.pollFirst();
        bubbleQueueNextAt = now + lineDwell(next);
        showBubble(next);
    }

    private static String textOf(JsonObject message) {
        if (message == null || !message.has("content") || message.get("content").isJsonNull()) {
            return "";
        }
        try {
            return message.get("content").getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * Displays a reply in the bubble, cut to the configured preview length. Runs on the
     * client thread.
     *
     * <p>The cut is deliberate rather than a fallback: the bubble is a "you have a
     * message" notice, and a full reply read out of the corner of the screen is worse
     * than a short one plus the chat page. It also keeps the bubble from growing over
     * the world.
     *
     * <p>The leading expression tag is stripped here rather than by each caller. There are
     * two ways into this method — the message listener and the tick's unread check — and
     * the tag was already showing as literal "[e:smile]" in the bubble because only one of
     * them remembered. Stripping at the choke point means a third caller cannot forget.
     *
     * <p>Nothing is shown while a chat page is open: the reply is on screen there, and a
     * bubble in the corner would repeat it over the page. It still records that a reply
     * exists — the unseen set is driven by the store's watermark, not by this bubble — so
     * closing the page with an unseen reply brings the notice back.
     */
    public void showBubble(String text) {
        showBubble(text, true);
    }

    /**
     * @param preview when true the bubble keeps its compact preview length;
     *                false shows the whole text - the speech subtitle uses
     *                this, because a half-shown sentence is not the sentence
     */
    public void showBubble(String text, boolean preview) {
        if (!enabled) return;
        String trimmed = ExpressionTagStream.stripLeadingTag(text).trim();
        if (trimmed.isEmpty()) return;
        final String fullReply = trimmed;
        if (preview) {
            int limit = Math.max(10, AisysConfig.HUD_PREVIEW_CHARS.get());
            if (trimmed.length() > limit) {
                trimmed = trimmed.substring(0, limit).trim() + "…";
            }
        }
        final String shown = trimmed;
        long generation = storeGeneration;

        Minecraft.getInstance().execute(() -> {
            if (generation != storeGeneration) return;
            try (Document.ContextScope overlayScope = overlayContext()) {
                int seconds = AisysConfig.HUD_BUBBLE_SECONDS.get();
                presentBubble(shown, fullReply, HudBubbleLifetime.deadline(System.currentTimeMillis(), seconds));
            }
        });
    }

    /** A line cut to the configured preview length, as {@link #showBubble(String)} cuts it. */
    private static String previewOf(String text) {
        int limit = Math.max(10, AisysConfig.HUD_PREVIEW_CHARS.get());
        return text.length() > limit ? text.substring(0, limit).trim() + "…" : text;
    }

    /**
     * Puts a line in the bubble. Client thread.
     *
     * @param hideAt when the bubble retires, or 0 to keep it while a turn is still running
     */
    private void presentBubble(String shown, String fullReply, long hideAt) {
        try (Document.ContextScope overlayScope = overlayContext()) {   // one block, kept from when this ran inside showBubble's client-thread task
            Document current = document;
            if (current == null || current.isDisposed()) {
                show();
                current = document;
                if (current == null) return;
            }
            Element bubble = AuiDom.byId(current, "bubble");
            if (bubble == null) return;
            setBubbleParts(current, speakerName() + "：", shown);
            // A real line is on screen; the in-flight placeholder is gone.
            dotsShown = false;
            // Back to the sentence width; the thinking state had narrowed it.
            int size = Math.max(16, AisysConfig.HUD_SIZE.get());
            bubble.setInlineStyleProperty("width", bubbleWidth(size) + "px");
            bubble.setInlineStyleProperty("white-space", "pre-wrap");
            bubble.setInlineStyleProperty("overflow", "visible");
            bubble.setInlineStyleProperty("display", "block");
            AuiDom.touch(bubble);
            lastPresentedReply = fullReply;
            lastPresentedAt = System.currentTimeMillis();

            bubbleHideAt = hideAt;
            applyVisibility();
        }
    }

    /** Called each client tick: advances the dots, retires an expired bubble, syncs visibility. */
    public void tick() {
        // Un-activated: no persona, no portrait, nothing to draw. Check BEFORE pendingShow()
        // so an unactivated new world never thrashes Document.create() + hide() every tick.
        if (unactivatedCompanion()) {
            if (document != null) hide();
            return;
        }
        if (!enabled) return;
        // The overlay may not have been creatable when it was first asked for, because
        // AUI scans its pages during a resource reload that happens after client setup.
        // Retry until it lands; until then the HUD simply is not there.
        if (pendingShow()) {
            show();
            if (document == null) return;
        }
        try (Document.ContextScope overlayScope = overlayContext()) {

            // The reply may have arrived while this HUD was not the thing on screen, so the
            // bubble is offered here as well as from the message listener. The listener alone is
            // not enough: a reply landing while a chat page is open is delivered to a bubble that
            // deliberately shows nothing, and nothing would retry once the page closed.
            announceUnread();
            advanceBubbleQueue(System.currentTimeMillis());
            updateMicIndicator();

            // The phase is recomputed every tick from the loop and the voice, and it is the
            // only thing that writes the bubble while a turn is in flight. A failed or
            // aborted request never writes an assistant message, so the loop's own busy flag
            // is what ends the waiting; deriving it here means such a turn cannot leave the
            // HUD stuck.
            refreshPhase();
            applyPageScale();
            applyHudTheme(document);
            // A page (the radial menu, the shop) was open: whatever was restyled meanwhile outside a context
            // may carry that page's root font size. Re-resolve once on the way back.
            boolean screenOpen = minecraftScreenOpen();
            if (releasesPinHoldOnReturn(screenWasOpen, screenOpen)) {
                restyleOverlay(document);
                releasePinHold(document);
            }
            screenWasOpen = screenOpen;
            syncInputParticipation();
            long now = System.currentTimeMillis();
            boolean chatOpen = boundStore != null && boundStore.isBeingRead();
            if (chatOpen && !sentenceTimeline.speechDriven()) {
                sentenceTimeline.clearOrdinary();
                visibleReplyIds.removeIf(id -> !sentenceTimeline.isProtectedReply(id));
                if (!sentenceTimeline.hasProtectedContent()) readAckPending = false;
            } else if (sentenceTimeline.setScreenPaused(screenOpen, now)) {
                subtitleMissed = true;
                visibleReplyIds.removeIf(id -> !sentenceTimeline.isProtectedReply(id));
            }
            sentenceTimeline.tick(now, subtitleSpeed(), 1600L);
            syncSpeechHold();
            // Before the subtitle: it makes room above the message box when that is showing.
            renderCompose(now);
            syncPinPeek(now);
            renderSubtitle();
            acknowledgePresentedReply();
            renderPinnedGoal();
            renderPinnedMessages();
            renderPinnedTask();
            if (deckContentActive) renderDeckRightWing(document);
            if (subtitleMode()) hideBubbleVisual();
            renderChip();
            renderPinWorking();
            pinScrollUntil = holdPinFollowWhileCovered(pinScrollUntil, minecraftScreenOpen(), now);
            followPinBottom();

            // Re-evaluated every tick rather than only on a state change: a normal Overlay is
            // not drawn while a Screen is open, so a visibility settled during that time stayed
            // hidden after the player left the page — which is how "sent a message, left the
            // chat page, no HUD" happened. Cheap when nothing changed.
            applyBadge();
            applyVisibility();
            tickNoticeDock(now);
            syncPinHoldStructure(document);
            noticeDock.tickTabGlide(document, now);
            settlePinPlacement();
            stepPickup(now, true);

            if (phase == Phase.WORKING) advanceDots();
            if (phase != Phase.IDLE) return;

            if (bubbleHideAt == 0L) return;
            if (System.currentTimeMillis() < bubbleHideAt) return;
            bubbleHideAt = 0L;

            Document current = document;
            if (current == null || current.isDisposed()) return;
            Element bubble = AuiDom.byId(current, "bubble");
            if (bubble != null) {
                bubble.setInlineStyleProperty("display", "none");
                AuiDom.touch(bubble);
            }
            // Nothing left to say, so the portrait steps out of the way.
            applyVisibility();
        }
    }

    /**
     * The name the thinking bubble shows: the latest lookup's, kept after it has returned.
     *
     * <p>Two questions, one line. "What is she doing" is answered by the name, and "is she still
     * going" by the dots that keep stepping after it — so the name stays once a lookup has named
     * itself, and only a newer lookup replaces it. Falling back to plain dots when the call
     * returned was the earlier rule, and it threw the name away at exactly the wrong moment: the
     * stretch after the last lookup is the reasoning gap, the longest part of a turn, where a
     * thinking model emits nothing at all.
     *
     * <p>The latch lives in the caller ({@code shownDoing}), because a new turn has to clear it —
     * that is what {@code applyPhase}'s WORKING branch does. This function only decides which of the
     * two names wins.
     *
     * <p>A pure function so the rule is checkable without a client, following
     * {@link #previewOwedAtTurnEnd}.
     */
    /** "规划任务 · 第 3 轮 · 查配方…": automatic planning names its round and the tool it is running. */
    private static String planningLabel(com.minesystem.agent.AgentLoop.PlanningActivity planning) {
        return planning.tool() == null || planning.tool().isBlank()
                ? Component.translatable("minesystem.hud.planning.thinking", planning.round()).getString()
                : Component.translatable("minesystem.hud.planning.tool", planning.round(),
                        clipLabel(planning.tool(), PLANNING_TOOL_LABEL_MAX)).getString();
    }

    /** How much of the latest tool's label the planning status shows; the pinned window's row is narrow. */
    static final int PLANNING_TOOL_LABEL_MAX = 12;

    static String clipLabel(String text, int max) {
        if (text == null) return "";
        String flat = text.replace('\n', ' ').strip();
        return flat.codePointCount(0, flat.length()) <= max ? flat : flat.substring(0, flat.offsetByCodePoints(0, max)) + "…";
    }

    static String thinkingPrefix(String toolLabel, String lastNamed) {
        return toolLabel == null || toolLabel.isBlank() ? lastNamed : toolLabel;
    }

    /**
     * One frame of the thinking indicator: the name when there is one, then the stepping dots.
     *
     * <p>The dots are never dropped for the name's sake. A still line reads as a companion that has
     * stopped, whatever it says — that is what a frozen name looked like over the whole reasoning gap.
     *
     * @param name the lookup's name, or null before any lookup has run
     * @param frame index into {@link #DOTS}; wrapped, so callers may pass any value
     */
    static String indicatorFrame(String name, int frame) {
        String dots = DOTS[Math.floorMod(frame, DOTS.length)];
        return name == null || name.isBlank() ? dots : name + " " + dots;
    }

    /**
     * Advances the thinking indicator if its second is up.
     *
     * <p>Paced by the clock rather than by tick count: the client tick runs at twenty
     * per second, and stepping on every tick made the cycle finish before a player
     * could read it. One step per second also matches how a person would tap a table
     * while waiting, which is what the indicator is imitating.
     */
    private void advanceDots() {
        Document current = document;
        if (current == null || current.isDisposed()) return;
        Element hud = AuiDom.byId(current, "hud");
        if (!subtitleMode() && hud != null && "0".equals(hud.getInlineStylePropertyValue("opacity"))) {
            return;   // not on screen; nothing to animate (the subtitle chip reads the same frame)
        }
        Element lineEl = AuiDom.byId(current, "line");
        if (lineEl == null) return;

        // Read from the loop, so a reply addressed from the ordinary chat box - where no chat
        // page is open - is named here too. Background planning never enters main-chat subtitles.
        com.minesystem.agent.AgentLoop loop = AisysMod.getAgentLoop();
        String named = thinkingPrefix(loop == null ? null : loop.currentToolLabel(), shownDoing);

        long now = System.currentTimeMillis();
        if (!java.util.Objects.equals(named, shownDoing)) {
            // A new name goes up at once rather than on the next step, and its dots start over:
            // the name is the answer to "what is she doing", so a second of lag would be a
            // second of showing the wrong one.
            shownDoing = named;
            dotFrame = 0;
            dotStepAt = now + DOT_STEP_MS;
        } else if (now < dotStepAt) {
            return;
        } else {
            dotFrame = (dotFrame + 1) % DOTS.length;
            dotStepAt = now + DOT_STEP_MS;
        }

        lineEl.setTextContent(indicatorFrame(shownDoing, dotFrame));
        AuiDom.touch(lineEl);
    }

    /** Syncs Day/Night Amber Companion Slate tokens across the HUD overlay whenever theme changes. */
    void applyHudTheme(Document current) {
        if (current == null || current.isDisposed()) return;
        boolean night = com.minesystem.client.ui.AisysPageTheme.isNight();
        if (appliedNight != null && appliedNight == night) return;
        appliedNight = night;
        HudPalette pal = HudPalette.forTheme(night);
        if (current.documentElement != null) {
            current.documentElement.setAttribute("class", pal.rootClass);
        }
        Element pin = AuiDom.byId(current, "hudPin");
        if (pin != null) {
            inline(pin, "background", pal.glass);
            inline(pin, "border", pal.hair);
            inline(pin, "box-shadow", pal.shSlate);
            inline(pin, "color", pal.ink);
            inline(pin, "border-radius", "14px");
            inline(pin, "padding", "0.4rem 0.5rem 0.3rem");
        }
        inline(AuiDom.byId(current, "pinDeckTopEdge"), "background", pal.topEdge);
        inline(AuiDom.byId(current, "pinHead"), "border-bottom", "1px solid " + pal.hairSoft);
        inline(AuiDom.byId(current, "pinClock"), "color", pal.inkSoft);
        Element island = AuiDom.byId(current, "pinIsland");
        if (island != null) {
            inline(island, "background", pal.amberWash);
            inline(island, "border", "1px solid " + pal.hairSoft);
            inline(island, "border-radius", "999px");
        }
        inline(AuiDom.byId(current, "pinIslandText"), "color", pal.amberAccentText);
        Element home = AuiDom.byId(current, "pinHome");
        if (home != null) {
            Element bar = home.querySelector(".ph-home-bar");
            if (bar != null) inline(bar, "background", pal.homeBar);
        }
        Element working = AuiDom.byId(current, "pinWorking");
        if (working != null) {
            inline(working, "background", pal.skyWash);
            inline(working, "border", pal.workingBorder);
            inline(working, "border-radius", "999px");
        }
        inline(AuiDom.byId(current, "workDot0"), "background", pal.sky);
        inline(AuiDom.byId(current, "pinWorkingTag"), "color", pal.sky);
        inline(AuiDom.byId(current, "pinWorkingText"), "color", pal.inkSoft);
        Element compose = AuiDom.byId(current, "hudCompose");
        if (compose != null) {
            inline(compose, "background", pal.glass);
            inline(compose, "border", pal.hair);
            inline(compose, "box-shadow", pal.shWing);
            inline(compose, "color", pal.ink);
            inline(compose, "border-radius", "12px");
        }
        Element composeAdd = AuiDom.byId(current, "hudComposeAdd");
        if (composeAdd != null) {
            inline(composeAdd, "background", pal.amberWash);
            inline(composeAdd, "color", pal.amberAccentText);
            inline(composeAdd, "border", "1px solid " + pal.hairHot);
            inline(composeAdd, "border-radius", "8px");
        }
        Element composeRefs = AuiDom.byId(current, "hudComposeRefs");
        if (composeRefs != null) {
            inline(composeRefs, "background", pal.skyWash);
            inline(composeRefs, "color", pal.sky);
        }
        inline(AuiDom.byId(current, "hudComposeHint"), "color", pal.inkFaint);
        inline(AuiDom.byId(current, "hudComposeTimer"), "background", pal.amberAccentText);
        Element chip = AuiDom.byId(current, "hudChip");
        if (chip != null) {
            inline(chip, "background", pal.glass2);
            inline(chip, "border", pal.hair);
            inline(chip, "color", pal.inkSoft);
            Element chipIcon = chip.querySelector(".hud-chip-icon");
            if (chipIcon != null) inline(chipIcon, "background", pal.amber);
        }
        Element editBar = AuiDom.byId(current, "hudEditBar");
        if (editBar != null) {
            inline(editBar, "background", pal.glass);
            inline(editBar, "border", pal.hair);
            inline(editBar, "box-shadow", pal.shWing);
            inline(editBar, "color", pal.inkSoft);
        }
        inline(AuiDom.byId(current, "hudEditTitle"), "color", pal.amberAccentText);
        for (String btnId : new String[]{"hudEditReset", "hudEditCancel"}) {
            Element btn = AuiDom.byId(current, btnId);
            if (btn != null) {
                inline(btn, "color", pal.ink);
                inline(btn, "background", pal.track);
                inline(btn, "border", "1px solid " + pal.hairSoft);
            }
        }
        Element editDone = AuiDom.byId(current, "hudEditDone");
        if (editDone != null) {
            inline(editDone, "color", pal.glyphOnAccent);
            inline(editDone, "background", pal.amberDeep);
            inline(editDone, "border", "1px solid " + pal.amberDeep);
        }
        noticeDock.applyTheme(current, pal);

        pinnedTaskText = null;
        pinnedTaskRevision = Long.MIN_VALUE;
        pinSnapshot = null;
        lastGoalSignature = null;
        lastDeckWingSignature = null;
        HudCommandDeck.renderCornerToggles(current, pinShowGoal(), pinShowTask(), pinShowChat(),
                hoveredControlId, pressedControlId);
        if (current == document && AisysConfig.SPEC != null && AisysConfig.SPEC.isLoaded()) {
            renderPinnedGoal();
            renderPinnedTask();
            renderPinnedMessages();
        }
        renderDeckRightWing(current);
    }

    /** The shared instance, so commands, keys and the chat screen all reach it. */
    public static HudAvatar instance() {
        return AisysMod.getHudAvatar();
    }
}
