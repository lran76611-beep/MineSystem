package com.minesystem.client;

import com.minesystem.avatar.HudLayout;
import com.minesystem.client.ui.AisysPageScale;
import com.minesystem.client.ui.AuiDom;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.HTML;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

/**
 * The terminal's call as a subtitle, before the HUD exists (docs/HANDOFF_FIRST_LINK.md).
 *
 * <p>The HUD overlay stays closed until the link, so a call gets a page of its own: one strip with the HUD
 * subtitle's look, placed where the HUD puts its subtitle (a fixed share of the viewport, centred). Each
 * call creates the page and the next tick past its end removes it. The fade is the page's own keyframes,
 * which start when the page is created; nothing is written per frame.
 */
@OnlyIn(Dist.CLIENT)
final class TerminalSummonsOverlay {

    static final String PAGE = "overlays/summons.html";
    private static final Logger LOGGER = LogUtils.getLogger();
    /** The strip's font, as the HUD subtitle's default; the line is 1.6em of it. */
    static final double FONT = 9.0;
    /** What AUI adds per character for the text outline when it measures a line. */
    static final double STROKE_PER_CHAR = 2.5;

    private Document document;
    private long removeAt;

    void show(String line, boolean fromBag, long now) {
        hide();
        if (HTML.getTemple(PAGE) == null) return;
        Document created;
        try {
            created = Document.create(PAGE);
        } catch (RuntimeException e) {
            LOGGER.warn("[minesystem] summons overlay unavailable: {}", e.toString());
            return;
        }
        if (created == null) return;
        created.setReloadPersistent(false);
        document = created;
        removeAt = now + TerminalSummons.CALL_MS;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getWindow() != null) {
            var window = minecraft.getWindow();
            AisysPageScale.apply(created, window.getGuiScale(), window.getWidth(), window.getHeight());
        }
        String name = Component.translatable("minesystem.terminal.unknownCaller").getString();
        String source = fromBag ? Component.translatable("minesystem.terminal.fromBag",
                minecraft.options.keyInventory.getTranslatedKeyMessage().getString()).getString() : "";
        try (Document.ContextScope scope = Document.withContext(created)) {
            AuiDom.setText(AuiDom.byId(created, "tsName"), name);
            AuiDom.setText(AuiDom.byId(created, "tsText"), line);
            Element src = AuiDom.byId(created, "tsSrc");
            if (src != null) {
                AuiDom.setText(src, source);
                src.setInlineStyleProperty("display", source.isEmpty() ? "none" : "block");
                AuiDom.touch(src);
            }
            place(created, line, source);
        }
    }

    /** Explicit width and left, as the HUD subtitle does: a centring transform is not reliable here. */
    private static void place(Document page, String line, String source) {
        Element strip = AuiDom.byId(page, "ts");
        if (strip == null) return;
        double viewportWidth, viewportHeight;
        try {
            viewportWidth = page.getViewportSize().width();
            viewportHeight = page.getViewportSize().height();
        } catch (RuntimeException unavailable) {
            return;
        }
        double width = stripWidth(line, source, viewportWidth);
        strip.setInlineStyleProperty("width", Math.round(width) + "px");
        strip.setInlineStyleProperty("left", Math.round(Math.max(0, (viewportWidth - width) / 2.0)) + "px");
        strip.setInlineStyleProperty("bottom", HudLayout.subtitleBottom(viewportHeight) + "px");
        AuiDom.touch(strip);
    }

    /** The strip's outer width in document pixels: its widest row plus padding, within the HUD's cap. */
    static double stripWidth(String line, String source, double viewportWidth) {
        double text = HudLayout.estimateTextWidth(line, FONT * 1.6) + STROKE_PER_CHAR * length(line);
        double note = source == null || source.isEmpty() ? 0 : HudLayout.estimateTextWidth(source, FONT) + STROKE_PER_CHAR * length(source);
        double padding = FONT * 1.8 * 2 + 10;
        double cap = HudLayout.subtitleWidth(viewportWidth, FONT);
        return Math.min(cap > 0 ? cap : Double.MAX_VALUE, Math.max(text, note) + padding);
    }

    private static int length(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }

    /** Removes the strip once its call is over, or at once while a screen or F1 hides the HUD. */
    void tick(long now, boolean hidden) {
        if (document == null) return;
        if (hidden || now >= removeAt || document.isDisposed()) hide();
    }

    void hide() {
        Document current = document;
        document = null;
        if (current != null && !current.isDisposed()) current.remove();
    }
}
