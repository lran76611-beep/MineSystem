package com.minesystem.client;

import com.minesystem.client.ui.AisysPageScale;
import com.minesystem.client.ui.AisysPageTheme;
import com.minesystem.client.ui.AuiDom;
import com.minesystem.client.ui.AuiMotion;
import com.minesystem.client.ui.AuiPageTransition;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/** Local presentation policy for this mod's pages, never a global GUI-scale override. */
@OnlyIn(Dist.CLIENT)
public abstract class AisysGuiScreen extends ApricityScreen {
    private static final Map<Document, Boolean> CLOSE_RESCUE_BOUND =
            Collections.synchronizedMap(new WeakHashMap<>());
    private AmberChatBackdrop.Layout backdrop;
    private int backdropWidth = -1, backdropHeight = -1;
    private final long skyStartedNanos = System.nanoTime();
    private final AmberSkyParallax skyParallax = new AmberSkyParallax();
    private final HitTestSettle hitTestSettle = new HitTestSettle();
    private final AuiMotion motion = new AuiMotion(AuiMotion.Profile.PAGE);
    private Document initializedBaseDocument;
    private Document initializedSubclassDocument;

    protected AisysGuiScreen(String page) {
        super(page);
    }

    /** True when this screen has already bound listeners and initial DOM state to {@code document}. */
    protected final boolean isDocumentInitialized(Document document) {
        return document != null && !document.isDisposed() && document == initializedSubclassDocument;
    }

    /**
     * Marks {@code document} initialized for the subclass and returns {@code true} only the first time
     * for a given live document instance. On ApricityUI 1.3.x window resizes, {@link ApricityScreen#init()}
     * reuses the existing document in place, so subclasses skip re-binding DOM listeners and state.
     */
    protected final boolean markDocumentInitialized(Document document) {
        if (document == null || document.isDisposed()) return false;
        if (document == initializedSubclassDocument) return false;
        initializedSubclassDocument = document;
        return true;
    }

    /** Hook invoked after a window resize applies the new viewport and page scale to a reused document. */
    protected void onDocumentResized(Document document) {
    }

    @Override
    protected void init() {
        super.init();
        hitTestSettle.restart(System.nanoTime());
        lockPageScale();
        Document linked = getLinkedDocument();
        if (linked == null || linked.isDisposed()) return;
        if (linked == initializedBaseDocument) return;
        initializedBaseDocument = linked;
        AisysPageTheme.install(getLinkedDocument());
        bindCloseHitRescue(linked, motion::isClosingOrClosed, () -> {
            if (getLinkedDocument() == linked) onClose();
        });
        if (minecraft != null && minecraft.getWindow() != null
                && !AuiPageTransition.shared().isActive()
                && !AuiMotion.isReduced(linked)) {
            AuiPageTransition.shared().startDirectHold(
                    getTitle() == null ? "" : getTitle().getString(),
                    AisysPageTheme.isNight(linked),
                    System.nanoTime());
        }
        motion.startOpen();
    }

    @Override
    public void resize(net.minecraft.client.Minecraft mc, int width, int height) {
        super.resize(mc, width, height);
        lockPageScale();
        Document linked = getLinkedDocument();
        if (linked != null && !linked.isDisposed()) {
            onDocumentResized(linked);
        }
    }

    @Override
    public void removed() {
        initializedBaseDocument = null;
        initializedSubclassDocument = null;
        super.removed();
    }

    /**
     * Keeps AUI's hit-test cache in step with the page while it is still settling.
     *
     * <p>The pointer shape comes from AUI hit-testing the mouse position against a cached list of
     * element boxes. On the larger pages (goals, settings, cards) the first layout is committed in
     * time slices while Java is still filling the DOM, and a cache built during that window keeps
     * stale or missing boxes: hovering a button then hits nothing (or its container), so the hand
     * cursor does not appear until something else - such as a click - rebuilds the cache. Marking
     * it dirty is only a flag; the rebuild happens lazily on the next mouse move. Every frame for
     * the first three seconds, then every 30 frames so later DOM rebuilds settle too.
     */
    private void settleHitTest() {
        var document = getLinkedDocument();
        if (document == null || document.isDisposed()) return;
        if (hitTestSettle.invalidate(System.nanoTime())) document.markHitTestDirtyAll();
    }

    /** Per-initialization timing, independent of the backdrop's lifetime. */
    static final class HitTestSettle {
        private long startedNanos;
        private int frame;

        void restart(long now) {
            startedNanos = now;
            frame = 0;
        }

        boolean invalidate(long now) {
            boolean periodic = frame == 0;
            frame = (frame + 1) % 30;
            long elapsed = now - startedNanos;
            return elapsed >= 0 && elapsed < 3_000_000_000L || periodic;
        }
    }

    protected void lockPageScale() {
        if (minecraft != null && minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(getLinkedDocument(), window.getGuiScale(), window.getWidth(), window.getHeight());
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Recalibrate after GUI-scale/viewport changes, without rebuilding an existing document.
        lockPageScale();
        settleHitTest();
        var document = getLinkedDocument();
        AuiMotion.Frame frame = motion.sample(document, minecraft == null);
        if (motion.isClosingOrClosed() && frame.closeFinished()) {
            super.onClose();
            return;
        }
        boolean night = document == null || AisysPageTheme.isNight(document);
        // Chat already paints its sky before flushing streamed text. Other pages share
        // the same bounded geometry without a DOM canvas or a second background pass.
        if (!(this instanceof AisysChatScreen)) {
            if (backdrop == null || backdropWidth != width || backdropHeight != height) {
                backdrop = AmberChatBackdrop.skyLayout(width, height);
                backdropWidth = width;
                backdropHeight = height;
            }
            long now = System.nanoTime();
            String classes = document == null || document.documentElement == null ? ""
                    : document.documentElement.getAttribute("class");
            boolean reduced = classes != null && (classes.contains("motion-reduced") || classes.contains("motion-off"));
            var mode = reduced ? AmberChatBackdrop.Mode.STATIC : AisysChatScreen.skyModeForPages();
            var offset = skyParallax.update(width, height, mouseX, mouseY, now, mode != AmberChatBackdrop.Mode.STATIC);
            AmberChatBackdrop.render(graphics, width, height, backdrop, mode,
                    (now - skyStartedNanos) / 1_000_000_000.0, offset, night);
        }
        if (frame.backdropFactor() < 0.999f) {
            int alpha = Math.round((1.0f - frame.backdropFactor()) * 88.0f);
            if (alpha > 0) {
                graphics.fill(0, 0, width, height, (alpha << 24) | (night ? 0x0B0E1A : 0xE9E8F2));
            }
        }
        var pose = graphics.pose();
        pose.pushPose();
        AuiMotion.applyPose(pose, width / 2.0f, height / 2.0f, frame);
        super.render(graphics, mouseX, mouseY, partialTick);
        pose.popPose();
        renderScreenDecorations(graphics, mouseX, mouseY, partialTick);
        if (AuiPageTransition.onGuiScreenFrame(this, document)) {
            if (document != null && !document.isDisposed()) document.markHitTestDirtyAll();
            if (shouldRestartOpenAfterPart(motion)) motion.startOpen();
        }
        String classes = document == null || document.documentElement == null ? ""
                : document.documentElement.getAttribute("class");
        boolean reduced = classes != null && (classes.contains("motion-reduced") || classes.contains("motion-off"));
        AuiPageTransition.renderSharedOverlay(graphics, width, height, night, reduced);
    }

    /** Hook for subclasses to draw screen-specific overlays before the page transition curtain. */
    protected void renderScreenDecorations(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (AuiPageTransition.isBlockingInput()) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (AuiPageTransition.isBlockingInput()) return true;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (AuiPageTransition.isBlockingInput()) return true;
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (AuiPageTransition.isBlockingInput()) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (AuiPageTransition.shared().isActive()) {
            AuiPageTransition.shared().reset();
        }
        if (minecraft == null || AuiMotion.isReduced(getLinkedDocument()) || motion.phase() == AuiMotion.Phase.CLOSED) {
            super.onClose();
            return;
        }
        if (!motion.isClosingOrClosed()) {
            motion.startClose();
        }
    }

    /** Returns true only if parting should restart the open rise (never override an active close). */
    static boolean shouldRestartOpenAfterPart(AuiMotion motion) {
        return motion != null && !motion.isClosingOrClosed();
    }

    /**
     * Rescues a primary-button click whose DOM target fell back to an ancestor (e.g. {@code .bar})
     * during first-open hit-test settling while the pointer coordinates lie inside {@code #close}.
     */
    static void bindCloseHitRescue(Document document, BooleanSupplier isClosingOrClosed, Runnable onClose) {
        if (document == null || document.isDisposed() || document.documentElement == null
                || isClosingOrClosed == null || onClose == null) {
            return;
        }
        if (CLOSE_RESCUE_BOUND.put(document, Boolean.TRUE) != null) return;
        document.documentElement.addEventListener("click", event -> {
            if (!(event instanceof MouseEvent me) || me.button != 0) return;
            if (isClosingOrClosed.getAsBoolean()) return;
            Element close = AuiDom.byId(document, "close");
            if (close == null || close.isDisabled()) return;
            if ("none".equalsIgnoreCase(close.getInlineStylePropertyValue("display"))) return;
            if (event.target instanceof Element target) {
                for (Element node = target; node != null; node = node.parentElement) {
                    if (node == close) return;
                }
            }
            Element.DOMRect rect = close.getBoundingClientRect();
            if (rect != null && rect.width > 0 && rect.height > 0
                    && me.clientX >= rect.left && me.clientX <= rect.left + rect.width
                    && me.clientY >= rect.top && me.clientY <= rect.top + rect.height) {
                onClose.run();
            }
        });
    }
}
