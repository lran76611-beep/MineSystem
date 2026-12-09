package com.minesystem.client.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Host-drawn, Zero-FBO Day/Night inter-page transition & loading curtain.
 *
 * <p>Choreographs a 3-stage editorial transition between AUI screens:
 * <ol>
 *   <li><b>Cover</b> (130ms default / 95ms cold open / 65ms reduced): ramps wash alpha from {@code startAlpha}
 *       (0 for page-to-page, 0.46 Night / 0.16 Day for radial-to-page) to 1.0 over the outgoing screen.</li>
 *   <li><b>Swap &amp; Hold</b> (&ge;380ms default / &ge;150ms reduced, &ge;5 rendered frames, &ge;3 stable
 *       layout frames, &le;950ms safety cap): swaps to the incoming screen underneath the opaque wash and
 *       renders the centered Amber Book-Page emblem, 112x2px progress rule, 3-dot wave, and caption.</li>
 *   <li><b>Part</b> (260ms default / 130ms reduced): fades wash 1.0 &rarr; 0.0 and emblem in the first 140ms
 *       in sync with the incoming screen's {@link AuiMotion} open rise.</li>
 * </ol>
 *
 * <p>Headless / test environments ({@code Minecraft.getInstance() == null} or {@code getWindow() == null})
 * execute the navigation target synchronously with zero delay.
 */
@OnlyIn(Dist.CLIENT)
public final class AuiPageTransition {

    public enum Phase {
        IDLE,
        COVERING,
        HOLDING,
        PARTING
    }

    public enum MotionMode {
        DEFAULT,
        REDUCED,
        OFF
    }

    public static final long COVER_MS = 130L;
    public static final long COVER_COLD_MS = 95L;
    public static final long COVER_REDUCED_MS = 65L;
    public static final long MIN_HOLD_MS = 380L;
    public static final long MIN_HOLD_REDUCED_MS = 150L;
    public static final long HOLD_CAP_MS = 950L;
    public static final int MIN_HOLD_FRAMES = 5;
    public static final int MIN_STABLE_FRAMES = 3;
    public static final long EMBLEM_DELAY_MS = 0L;
    public static final long EMBLEM_FADE_IN_MS = 130L;
    public static final long EMBLEM_FADE_OUT_MS = 140L;
    public static final long PART_MS = 260L;
    public static final long PART_REDUCED_MS = 130L;

    public static final float RADIAL_START_ALPHA_NIGHT = 0.46f;
    public static final float RADIAL_START_ALPHA_DAY = 0.16f;
    static final float OVERLAY_Z = 950.0f;

    private static final AuiPageTransition INSTANCE = new AuiPageTransition();

    private Phase phase = Phase.IDLE;
    private MotionMode mode = MotionMode.DEFAULT;
    private boolean night = true;
    private boolean coldOpen = false;
    private float startAlpha = 0.0f;
    private String caption = "";
    private Runnable pendingOpen;
    private boolean openExecuted;
    private boolean executingPendingOpen;
    private int renderedHoldFrames;
    private int stableConsecutiveFrames;
    private long phaseStartNanos;
    private float emblemAlphaAtHoldStart = 0.0f;
    private float emblemAlphaAtPartStart = 0.0f;
    private final LayoutStabilityProbe layoutProbe = new LayoutStabilityProbe();

    // Cached star field for Night wash (18 deterministic points seeded by viewport size).
    private int starWidth = -1;
    private int starHeight = -1;
    private final int[] starX = new int[18];
    private final int[] starY = new int[18];
    private final float[] starAlpha = new float[18];
    private final int[] starSize = new int[18];

    public static AuiPageTransition shared() {
        return INSTANCE;
    }

    /** Navigates to {@code factory.get()} using the shared curtain when a live AUI screen is active. */
    public static void navigate(Supplier<Screen> factory, String caption) {
        if (factory == null) return;
        navigateAction(() -> {
            Minecraft mc = safeMinecraft();
            if (mc != null) mc.setScreen(factory.get());
        }, caption, 0.0f);
    }

    /** Navigates via {@code openNext} using the shared curtain when a live AUI screen is active. */
    public static void navigateAction(Runnable openNext, String caption) {
        navigateAction(openNext, caption, 0.0f);
    }

    /** Navigates from the radial wheel, bridging from its Day/Night veil alpha without a clear gap. */
    public static void navigateFromRadial(Runnable openNext, String caption, boolean night) {
        float start = night ? RADIAL_START_ALPHA_NIGHT : RADIAL_START_ALPHA_DAY;
        navigateAction(openNext, caption, start);
    }

    private static void navigateAction(Runnable openNext, String caption, float startAlpha) {
        if (openNext == null) return;
        if (INSTANCE.executingPendingOpen) {
            openNext.run();
            return;
        }
        Minecraft mc = safeMinecraft();
        if (mc == null || mc.getWindow() == null) {
            openNext.run();
            return;
        }
        Document doc = mc.screen instanceof ApricityScreen active ? active.getLinkedDocument() : null;
        MotionMode mode = motionMode(doc);
        if (mode == MotionMode.OFF) {
            openNext.run();
            return;
        }
        boolean night = doc != null ? AisysPageTheme.isNight(doc) : INSTANCE.night;
        boolean coldOpen = mc.screen == null;
        INSTANCE.start(openNext, caption, startAlpha, night, mode, coldOpen, System.nanoTime());
    }

    /** Returns true while the curtain is covering or holding, so duplicate clicks are ignored. */
    public static boolean isBlockingInput() {
        return INSTANCE.isCoveringOrHolding();
    }

    /** Returns the session night theme last observed by the shared curtain. */
    public static boolean currentNight() {
        return INSTANCE.night;
    }

    /** Notifies the shared curtain that an {@link AisysGuiScreen} rendered a frame; returns true if Part just began. */
    public static boolean onGuiScreenFrame(Document document) {
        return onGuiScreenFrame(null, document);
    }

    /** Notifies the shared curtain that {@code screen} rendered a frame; returns true if Part just began. */
    public static boolean onGuiScreenFrame(Screen screen, Document document) {
        return INSTANCE.onScreenFrame(screen, document, System.nanoTime());
    }

    /** Renders the shared curtain overlay if active. */
    public static void renderSharedOverlay(GuiGraphics graphics, int width, int height, boolean night, boolean reduced) {
        INSTANCE.renderOverlay(graphics, width, height, night, reduced, System.nanoTime());
    }

    // ---- instance state machine (unit-testable) ---------------------------------------------------

    public void start(Runnable openNext, String caption, float startAlpha, boolean night, MotionMode mode, long nowNanos) {
        start(openNext, caption, startAlpha, night, mode, false, nowNanos);
    }

    public void start(Runnable openNext, String caption, float startAlpha, boolean night, MotionMode mode,
                      boolean coldOpen, long nowNanos) {
        this.pendingOpen = openNext;
        this.caption = truncateCaption(caption);
        this.startAlpha = clamp01(startAlpha);
        this.night = night;
        this.mode = mode == null ? MotionMode.DEFAULT : mode;
        this.coldOpen = coldOpen;
        this.openExecuted = false;
        this.executingPendingOpen = false;
        this.renderedHoldFrames = 0;
        this.stableConsecutiveFrames = 0;
        this.emblemAlphaAtHoldStart = 0.0f;
        this.emblemAlphaAtPartStart = 0.0f;
        this.layoutProbe.reset();
        this.phaseStartNanos = nowNanos;
        this.phase = Phase.COVERING;
        if (coverDurationMs() <= 0L) {
            enterHold(nowNanos);
        }
    }

    /** Starts directly in {@link Phase#HOLDING} at full wash opacity for screens opened without {@code navigate}. */
    public void startDirectHold(String caption, boolean night, long nowNanos) {
        this.pendingOpen = null;
        this.caption = truncateCaption(caption);
        this.startAlpha = 1.0f;
        this.night = night;
        this.mode = MotionMode.DEFAULT;
        this.coldOpen = false;
        this.openExecuted = true;
        this.executingPendingOpen = false;
        this.renderedHoldFrames = 0;
        this.stableConsecutiveFrames = 0;
        this.emblemAlphaAtHoldStart = 0.0f;
        this.emblemAlphaAtPartStart = 0.0f;
        this.layoutProbe.reset();
        this.phaseStartNanos = nowNanos;
        this.phase = Phase.HOLDING;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public boolean isCoveringOrHolding() {
        return phase == Phase.COVERING || phase == Phase.HOLDING;
    }

    public boolean isOpaqueHold() {
        return phase == Phase.HOLDING;
    }

    public Phase phase() {
        return phase;
    }

    public String caption() {
        return caption;
    }

    /** Advances state by {@code nowNanos} and returns true if {@code HOLDING -> PARTING} occurred. */
    public boolean tick(long nowNanos, boolean incomingReady) {
        if (phase == Phase.IDLE) return false;
        if (phase == Phase.COVERING) {
            long dur = coverDurationMs();
            if (dur <= 0L || elapsedMs(nowNanos) >= dur) {
                enterHold(nowNanos);
            }
            return false;
        }
        if (phase == Phase.HOLDING) {
            renderedHoldFrames++;
            if (incomingReady) {
                stableConsecutiveFrames++;
            } else {
                stableConsecutiveFrames = 0;
            }
            long elapsed = elapsedMs(nowNanos);
            if (elapsed >= HOLD_CAP_MS) {
                enterPart(nowNanos);
                return true;
            }
            if (elapsed >= minHoldDurationMs()
                    && renderedHoldFrames >= minHoldFrames()
                    && stableConsecutiveFrames >= minStableFrames()) {
                enterPart(nowNanos);
                return true;
            }
            return false;
        }
        if (phase == Phase.PARTING) {
            long dur = partDurationMs();
            if (dur <= 0L || elapsedMs(nowNanos) >= dur) {
                reset();
            }
        }
        return false;
    }

    public boolean onScreenFrame(Document document, long nowNanos) {
        return onScreenFrame(null, document, nowNanos);
    }

    public boolean onScreenFrame(Screen screen, Document document, long nowNanos) {
        if (phase != Phase.HOLDING) {
            return tick(nowNanos, false);
        }
        resolveFallbackCaption(screen);
        long elapsed = elapsedMs(nowNanos);
        boolean dataReady = isDataSyncReady(screen, elapsed);
        boolean layoutReady = isDocumentLayoutReady(document) && layoutProbe.sampleAndCheckStable(document);
        return tick(nowNanos, dataReady && layoutReady);
    }

    public float washAlpha(long nowNanos) {
        return switch (phase) {
            case IDLE -> 0.0f;
            case COVERING -> {
                long dur = coverDurationMs();
                if (dur <= 0L) yield 1.0f;
                double t = Math.min(1.0, Math.max(0.0, elapsedMs(nowNanos) / (double) dur));
                double eased = mode == MotionMode.REDUCED ? t : easeSettle(t);
                yield (float) (startAlpha + (1.0f - startAlpha) * eased);
            }
            case HOLDING -> 1.0f;
            case PARTING -> {
                long dur = partDurationMs();
                if (dur <= 0L) yield 0.0f;
                double t = Math.min(1.0, Math.max(0.0, elapsedMs(nowNanos) / (double) dur));
                double eased = mode == MotionMode.REDUCED ? t : AuiMotion.easeGentle(t);
                yield (float) (1.0 - eased);
            }
        };
    }

    public float emblemAlpha(long nowNanos) {
        if (phase == Phase.COVERING) {
            long dur = coverDurationMs();
            if (dur <= 0L) return 0.0f;
            if (washAlpha(nowNanos) < 0.82f) return 0.0f;
            long remaining = Math.max(0L, dur - elapsedMs(nowNanos));
            if (remaining > 50L) return 0.0f;
            if (mode == MotionMode.REDUCED) return 1.0f;
            double t = Math.min(1.0, Math.max(0.0, (50L - remaining) / (double) EMBLEM_FADE_IN_MS));
            return (float) AuiMotion.easeGentle(t);
        }
        if (phase == Phase.HOLDING) {
            long elapsed = elapsedMs(nowNanos);
            if (elapsed < EMBLEM_DELAY_MS) return emblemAlphaAtHoldStart;
            if (mode == MotionMode.REDUCED) return 1.0f;
            double t = Math.min(1.0, Math.max(0.0, (elapsed - EMBLEM_DELAY_MS) / (double) EMBLEM_FADE_IN_MS));
            float eased = (float) AuiMotion.easeGentle(t);
            return emblemAlphaAtHoldStart + (1.0f - emblemAlphaAtHoldStart) * eased;
        }
        if (phase == Phase.PARTING) {
            if (emblemAlphaAtPartStart <= 0.001f) return 0.0f;
            long fadeOutMs = Math.min(EMBLEM_FADE_OUT_MS, Math.max(1L, partDurationMs()));
            double t = Math.min(1.0, Math.max(0.0, elapsedMs(nowNanos) / (double) fadeOutMs));
            return (float) (emblemAlphaAtPartStart * (1.0 - t));
        }
        return 0.0f;
    }

    public float progressRatio(long nowNanos) {
        if (phase == Phase.HOLDING) {
            if (mode == MotionMode.REDUCED) return 1.0f;
            long minHold = minHoldDurationMs();
            double t = minHold <= 0L ? 1.0 : Math.min(1.0, Math.max(0.0, elapsedMs(nowNanos) / (double) minHold));
            double eased = AuiMotion.easeGentle(t);
            return (float) (0.08 + 0.92 * eased);
        }
        if (phase == Phase.PARTING) return 1.0f;
        return 0.0f;
    }

    public void reset() {
        phase = Phase.IDLE;
        coldOpen = false;
        pendingOpen = null;
        openExecuted = false;
        executingPendingOpen = false;
        renderedHoldFrames = 0;
        stableConsecutiveFrames = 0;
        emblemAlphaAtHoldStart = 0.0f;
        emblemAlphaAtPartStart = 0.0f;
        layoutProbe.reset();
        caption = "";
    }

    public void renderOverlay(GuiGraphics graphics, int width, int height, boolean night, boolean reduced, long nowNanos) {
        if (graphics == null || width <= 0 || height <= 0 || phase == Phase.IDLE) return;
        // Advance cover/part smoothly even when only renderOverlay is called (e.g. outgoing screen).
        if (phase == Phase.COVERING || phase == Phase.PARTING) {
            tick(nowNanos, false);
        } else if (phase == Phase.HOLDING && elapsedMs(nowNanos) >= HOLD_CAP_MS) {
            enterPart(nowNanos);
        }
        if (phase == Phase.IDLE) return;

        boolean useNight = this.night;
        float wAlpha = washAlpha(nowNanos);
        float eAlpha = emblemAlpha(nowNanos);

        boolean onRenderThread = RenderSystem.isOnRenderThread();
        graphics.flush();
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(0.0f, 0.0f, OVERLAY_Z);
        if (onRenderThread) {
            RenderSystem.disableDepthTest();
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        }
        try {
            if (wAlpha > 0.004f) {
                int topRgb = useNight ? 0x1B2140 : 0xF7F4EE;
                int botRgb = useNight ? 0x141829 : 0xEFEADF;
                int a = Math.min(255, Math.max(0, Math.round(wAlpha * 255.0f)));
                graphics.fillGradient(0, 0, width, height, (a << 24) | topRgb, (a << 24) | botRgb);
                if (useNight) {
                    renderNightStars(graphics, width, height, wAlpha);
                }
            }

            if (eAlpha > 0.01f) {
                renderEmblemAndProgress(graphics, width, height, useNight, reduced || mode == MotionMode.REDUCED, eAlpha, nowNanos);
            }
        } finally {
            // Flush buffered draws (including drawCenteredString's MultiBufferSource) before restoring depth test and PoseStack.
            graphics.flush();
            if (onRenderThread) {
                RenderSystem.enableDepthTest();
            }
            pose.popPose();
        }
    }

    private void renderNightStars(GuiGraphics graphics, int width, int height, float washAlpha) {
        if (starWidth != width || starHeight != height) {
            starWidth = width;
            starHeight = height;
            long seed = width * 31L + height * 17L + 0x9E3779B97F4A7C15L;
            for (int i = 0; i < starX.length; i++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                starX[i] = (int) (Math.abs((seed >>> 32) % Math.max(1, width - 8)) + 4);
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                starY[i] = (int) (Math.abs((seed >>> 32) % Math.max(1, height - 8)) + 4);
                starAlpha[i] = 0.10f + ((seed >>> 16) & 0xFF) / 255.0f * 0.18f;
                starSize[i] = ((seed >>> 8) & 3L) == 0L ? 2 : 1;
            }
        }
        for (int i = 0; i < starX.length; i++) {
            int a = Math.min(255, Math.max(0, Math.round(starAlpha[i] * washAlpha * 255.0f)));
            if (a > 0) {
                int s = starSize[i];
                graphics.fill(starX[i], starY[i], starX[i] + s, starY[i] + s, (a << 24) | 0xC8D0E6);
            }
        }
    }

    private void renderEmblemAndProgress(GuiGraphics graphics, int width, int height, boolean useNight,
                                         boolean reduced, float eAlpha, long nowNanos) {
        int cx = width / 2;
        int cy = height / 2 - 14;
        int emblemRgb = useNight ? 0xE8BA62 : 0xC48A2C;
        int ruleRgb = useNight ? 0xE8BA62 : 0xB07C26;
        int captionRgb = useNight ? 0xC3BEB3 : 0x6B6258;

        int ea = Math.min(255, Math.max(0, Math.round(eAlpha * 255.0f)));
        int emblemColor = (ea << 24) | emblemRgb;

        // 4-point star above open-page mark (28x28px centered at (cx, cy)).
        graphics.fill(cx - 1, cy - 12, cx + 1, cy - 2, emblemColor);
        graphics.fill(cx - 5, cy - 8, cx + 5, cy - 6, emblemColor);
        graphics.fill(cx - 2, cy - 9, cx + 2, cy - 5, emblemColor);
        // Open book-page mark (left & right page wings + center spine).
        graphics.fill(cx - 12, cy + 2, cx - 1, cy + 3, emblemColor);
        graphics.fill(cx + 1, cy + 2, cx + 12, cy + 3, emblemColor);
        graphics.fill(cx - 12, cy + 3, cx - 11, cy + 11, emblemColor);
        graphics.fill(cx + 11, cy + 3, cx + 12, cy + 11, emblemColor);
        graphics.fill(cx - 1, cy + 3, cx + 1, cy + 12, emblemColor);
        graphics.fill(cx - 11, cy + 11, cx - 1, cy + 12, emblemColor);
        graphics.fill(cx + 1, cy + 11, cx + 11, cy + 12, emblemColor);

        // 112x2px hairline rule + progress fill at y = cy + 26.
        int ruleY = cy + 26;
        int ruleLeft = cx - 56;
        float trackBaseAlpha = useNight ? 0.55f : 0.50f;
        int trackAlpha = Math.min(255, Math.max(0, Math.round(trackBaseAlpha * eAlpha * 255.0f)));
        graphics.fill(ruleLeft, ruleY, ruleLeft + 112, ruleY + 2, (trackAlpha << 24) | ruleRgb);
        int fillW = Math.round(112.0f * progressRatio(nowNanos));
        if (fillW > 0) {
            graphics.fill(ruleLeft, ruleY, ruleLeft + fillW, ruleY + 2, (ea << 24) | ruleRgb);
        }

        // 3-dot wave at y = ruleY + 14, gap 10px.
        int dotY = ruleY + 14;
        long elapsed = elapsedMs(nowNanos);
        for (int i = 0; i < 3; i++) {
            float dotAlpha;
            int dyOffset = 0;
            if (reduced) {
                dotAlpha = 0.70f;
            } else {
                double phaseRad = ((elapsed + i * 200L) % 1200L) / 1200.0 * Math.PI * 2.0;
                double wave = 0.5 - 0.5 * Math.cos(phaseRad);
                dotAlpha = (float) (0.35 + 0.65 * wave);
                dyOffset = Math.round((float) (Math.sin(phaseRad) * -1.5f));
            }
            int da = Math.min(255, Math.max(0, Math.round(dotAlpha * eAlpha * 255.0f)));
            int dx = cx + (i - 1) * 10;
            int dy = dotY + dyOffset;
            graphics.fill(dx - 2, dy - 2, dx + 2, dy + 2, (da << 24) | emblemRgb);
        }

        // Optional caption at y = dotY + 12.
        if (caption != null && !caption.isEmpty()) {
            Minecraft mc = safeMinecraft();
            Font font = mc == null ? null : mc.font;
            if (font != null) {
                int ca = Math.min(255, Math.max(4, Math.round(eAlpha * 255.0f)));
                graphics.drawCenteredString(font, caption, cx, dotY + 12, (ca << 24) | captionRgb);
            }
        }
    }

    private void enterHold(long nowNanos) {
        emblemAlphaAtHoldStart = phase == Phase.COVERING ? emblemAlpha(nowNanos) : 0.0f;
        phase = Phase.HOLDING;
        phaseStartNanos = nowNanos;
        renderedHoldFrames = 0;
        stableConsecutiveFrames = 0;
        layoutProbe.reset();
        if (!openExecuted) {
            openExecuted = true;
            if (pendingOpen != null) {
                Runnable task = pendingOpen;
                pendingOpen = null;
                executingPendingOpen = true;
                try {
                    task.run();
                } finally {
                    executingPendingOpen = false;
                }
            }
        }
    }

    private void enterPart(long nowNanos) {
        emblemAlphaAtPartStart = emblemAlpha(nowNanos);
        phase = Phase.PARTING;
        phaseStartNanos = nowNanos;
        if (partDurationMs() <= 0L) {
            reset();
        }
    }

    private long coverDurationMs() {
        return switch (mode) {
            case DEFAULT -> coldOpen ? COVER_COLD_MS : COVER_MS;
            case REDUCED -> coldOpen ? Math.min(COVER_COLD_MS, COVER_REDUCED_MS) : COVER_REDUCED_MS;
            case OFF -> 0L;
        };
    }

    private long minHoldDurationMs() {
        return switch (mode) {
            case DEFAULT -> MIN_HOLD_MS;
            case REDUCED -> MIN_HOLD_REDUCED_MS;
            case OFF -> 0L;
        };
    }

    private int minHoldFrames() {
        return mode == MotionMode.OFF ? 2 : MIN_HOLD_FRAMES;
    }

    private int minStableFrames() {
        return mode == MotionMode.OFF ? 2 : MIN_STABLE_FRAMES;
    }

    private long partDurationMs() {
        return switch (mode) {
            case DEFAULT -> PART_MS;
            case REDUCED -> PART_REDUCED_MS;
            case OFF -> 0L;
        };
    }

    private long elapsedMs(long nowNanos) {
        return Math.max(0L, (nowNanos - phaseStartNanos) / 1_000_000L);
    }

    private void resolveFallbackCaption(Screen screen) {
        if (caption != null && !caption.isEmpty()) return;
        Screen target = screen;
        if (target == null) {
            Minecraft mc = safeMinecraft();
            target = mc == null ? null : mc.screen;
        }
        if (target == null) return;
        Component title = target.getTitle();
        if (title == null) return;
        String text = title.getString();
        if (text != null && !text.isBlank()) {
            this.caption = truncateCaption(text);
        }
    }

    private static boolean isDataSyncReady(Screen screen, long elapsedMs) {
        if (screen instanceof com.minesystem.client.AisysShopScreen
                && !com.minesystem.client.ClientShop.available()
                && elapsedMs < 600L) {
            return false;
        }
        return true;
    }

    private static boolean isDocumentLayoutReady(Document document) {
        if (document == null || document.isDisposed()) return false;
        try {
            var size = document.getViewportSize();
            return size != null && size.width() > 0 && size.height() > 0;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Samples AUI layout geometry across frames so the curtain never parts before DOM layout settles. */
    private static final class LayoutStabilityProbe {
        private static final String[] KEY_SELECTORS = {
                ".shop-side", "#detail", ".goal-side", "#graph", "#quests",
                ".side", ".main", ".gallery", ".toc", ".chart-wrap"
        };
        private double[] lastSignature;

        void reset() {
            lastSignature = null;
        }

        boolean sampleAndCheckStable(Document document) {
            if (document == null || document.isDisposed()) return false;
            final double[][] holder = new double[1][];
            try {
                Document.runWithContext(document, () -> {
                    document.flushPendingStyleUpdates();
                    document.commitRenderState();
                    com.minesystem.client.ui.AuiDom.commitLayout(document);
                    holder[0] = captureSignature(document);
                });
            } catch (RuntimeException | LinkageError unavailable) {
                return false;
            }
            double[] sig = holder[0];
            if (sig == null) {
                lastSignature = null;
                return false;
            }
            boolean stable = lastSignature != null
                    && lastSignature.length == sig.length
                    && Double.compare(lastSignature[2], sig[2]) == 0;
            if (stable) {
                for (int i = 0; i < sig.length; i++) {
                    if (Math.abs(sig[i] - lastSignature[i]) >= 0.5) {
                        stable = false;
                        break;
                    }
                }
            }
            lastSignature = sig;
            return stable;
        }

        private static double[] captureSignature(Document document) {
            var size = document.getViewportSize();
            Element body = document.body;
            if (size == null || size.width() <= 0 || size.height() <= 0 || body == null) return null;
            List<Double> values = new ArrayList<>(35);
            values.add((double) size.width());
            values.add((double) size.height());
            values.add((double) countElements(body, 2000));
            appendRect(values, body.querySelector(".app"));
            appendRect(values, body.querySelector(".bar"));
            int keyFound = 0;
            for (String selector : KEY_SELECTORS) {
                if (keyFound >= 6) break;
                Element match = body.querySelector(selector);
                if (match != null && appendRect(values, match)) {
                    keyFound++;
                }
            }
            double[] out = new double[values.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = values.get(i);
            }
            return out;
        }

        private static boolean appendRect(List<Double> values, Element element) {
            if (element == null) return false;
            Element.DOMRect rect = element.getBoundingClientRect();
            if (rect == null) return false;
            if (!Double.isFinite(rect.left) || !Double.isFinite(rect.top)
                    || !Double.isFinite(rect.width) || !Double.isFinite(rect.height)) {
                return false;
            }
            values.add(rect.left);
            values.add(rect.top);
            values.add(rect.width);
            values.add(rect.height);
            return true;
        }

        private static int countElements(Element root, int cap) {
            if (root == null) return 0;
            List<Element> stack = new ArrayList<>();
            stack.add(root);
            int count = 0;
            while (!stack.isEmpty() && count < cap) {
                Element current = stack.remove(stack.size() - 1);
                count++;
                List<Element> children = current.getChildren();
                if (children != null) {
                    for (int i = children.size() - 1; i >= 0; i--) {
                        Element child = children.get(i);
                        if (child != null) stack.add(child);
                    }
                }
            }
            return count;
        }
    }

    public static MotionMode motionMode(Document document) {
        if (document == null || document.isDisposed() || document.documentElement == null) {
            return MotionMode.DEFAULT;
        }
        String classes = document.documentElement.getAttribute("class");
        if (classes == null || classes.isBlank()) return MotionMode.DEFAULT;
        for (String token : classes.trim().split("\\s+")) {
            if ("motion-off".equals(token)) return MotionMode.OFF;
            if ("motion-reduced".equals(token)) return MotionMode.REDUCED;
        }
        return MotionMode.DEFAULT;
    }

    static double easeSettle(double t) {
        return AuiMotion.cubicBezier(0.33, 0.0, 0.2, 1.0, t);
    }

    private static String truncateCaption(String raw) {
        if (raw == null) return "";
        String trimmed = raw.strip();
        if (trimmed.length() <= 28) return trimmed;
        return trimmed.substring(0, 27) + "…";
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static Minecraft safeMinecraft() {
        try {
            return Minecraft.getInstance();
        } catch (Throwable t) {
            return null;
        }
    }
}
