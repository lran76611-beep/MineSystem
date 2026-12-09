package com.minesystem.client.ui;

import com.sighs.apricityui.canvas.CanvasRenderingContext2D;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Canvas painting shared by the impression and story tabs: the reference's four-point star (its CSS
 * clip-path has no AUI equivalent) and the theme colours canvases need, since a canvas cannot read
 * CSS variables. Keep the colours in step with {@code aisys/amber.css}.
 */
@OnlyIn(Dist.CLIENT)
final class RelationshipPaint {
    /** Bitmap pixels per star; stars are at most ~1.2rem, so this stays crisp at GUI scale 4. */
    private static final int STAR_BITMAP = 48;
    /** Inner corner of the star as a fraction of its radius: the reference's 61% / 39% polygon. */
    static final double STAR_WAIST = 0.22;

    record Palette(String amber, String line, String skyInk, String sky, String error, String ink, String inkSoft) { }

    static final Palette NIGHT = new Palette("#d9a441", "#3f4862", "#9db8e6", "#2e3b58", "#e58c97", "#eceef6", "#a3aac2");
    static final Palette DAY = new Palette("#d9a441", "#d5d4e0", "#6f8fbf", "#dfe9f6", "#9a3442", "#2f2b33", "#76748a");

    private RelationshipPaint() { }

    static Palette palette(Document document) {
        return AisysPageTheme.isNight(document) ? NIGHT : DAY;
    }

    /** A detached star canvas with the given classes, already painted. */
    static Element star(Document document, String classes, String color) {
        Element canvas = AuiDom.create(document, "canvas", classes);
        canvas.setAttribute("width", String.valueOf(STAR_BITMAP));
        canvas.setAttribute("height", String.valueOf(STAR_BITMAP));
        canvas.setAttribute("aria-hidden", "true");
        canvas.setAttribute("data-color", color);
        paintStar(canvas, color);
        return canvas;
    }

    static void paintStar(Element element, String color) {
        if (!(element instanceof Canvas canvas)) return;
        CanvasRenderingContext2D ctx = canvas.getContext("2d");
        if (ctx == null) return;
        double size = Math.min(canvas.getWidth(), canvas.getHeight());
        ctx.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        ctx.setFillStyle(color);
        traceStar(ctx, size / 2.0, size / 2.0, size / 2.0 - 0.5);
        ctx.fill();
    }

    /** The star outline centred on (x, y): tips at the radius, waist corners at STAR_WAIST of it. */
    static void traceStar(CanvasRenderingContext2D ctx, double x, double y, double radius) {
        double w = radius * STAR_WAIST;
        ctx.beginPath();
        ctx.moveTo(x, y - radius);
        ctx.lineTo(x + w, y - w);
        ctx.lineTo(x + radius, y);
        ctx.lineTo(x + w, y + w);
        ctx.lineTo(x, y + radius);
        ctx.lineTo(x - w, y + w);
        ctx.lineTo(x - radius, y);
        ctx.lineTo(x - w, y - w);
        ctx.closePath();
    }
}
