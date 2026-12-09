package com.minesystem.client.ui;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.client.gui.GuiGraphics;
import java.util.ArrayList;
import java.util.List;

/** Native dashed rails: AUI's border renderer treats CSS dashed borders as solid. */
public final class ToolChainDecoration {
    private ToolChainDecoration() {}
    // Four document pixels read as a stroke at game scale, rather than a dot.
    private static final int DASH_LENGTH = 4;
    private static final int DASH_PERIOD = DASH_LENGTH + 3;
    public record Dash(int x, int top, int bottom, int alpha) {
        public Dash(int x, int top, int bottom) { this(x, top, bottom, 0x80); }
    }
    /** Clip before emitting dashes, but keep their phase anchored to the original rail. */
    public static List<Dash> dashes(double x, double start, double end,
                                    double left, double top, double right, double bottom) {
        if (!Double.isFinite(x) || !Double.isFinite(start) || !Double.isFinite(end)
                || !Double.isFinite(top) || !Double.isFinite(bottom)
                || x < left || x + 1 > right || end <= start || bottom <= top) return List.of();
        double clippedTop = Math.max(start, top), clippedBottom = Math.min(end, bottom);
        if (clippedBottom <= clippedTop) return List.of();
        List<Dash> result = new ArrayList<>();
        double first = start + Math.floor((clippedTop - start) / DASH_PERIOD) * DASH_PERIOD;
        for (double y = first; y < clippedBottom; y += DASH_PERIOD) {
            int a = (int)Math.ceil(Math.max(y, clippedTop));
            int b = (int)Math.floor(Math.min(y + DASH_LENGTH, clippedBottom));
            if (b > a) result.add(new Dash((int)Math.floor(x), a, b));
        }
        return result;
    }
    public static void render(GuiGraphics graphics, Document document) {
        List<Dash> dashes = visibleDashes(document);
        if (dashes.isEmpty()) return;
        // AUI restores its document transform before this post-screen overlay.
        // Client rects are still in document units, not Minecraft GUI units.
        float scale = document.getViewport().renderScale();
        if (!Float.isFinite(scale) || scale <= 0) return;
        graphics.flush();
        graphics.pose().pushPose();
        try {
            graphics.pose().scale(scale, scale, 1);
            // Flat documents have layer-dependent Z ranges; a fixed 200 is not
            // necessarily above chat when another document precedes it.
            graphics.pose().translate(0, 0, com.sighs.apricityui.render.Base.getFlatOverlayZ());
            for (Dash dash : dashes)
                graphics.fill(dash.x, dash.top, dash.x + 1, dash.bottom,
                        (dash.alpha << 24) | 0x007E96C2);
        } finally {
            graphics.pose().popPose();
            graphics.flush();
        }
    }
    public static List<Dash> visibleDashes(Document document) {
        if (document == null || document.isDisposed()) return List.of();
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element messages = AuiDom.byId(document, AisysChatUi.MESSAGES_ID);
            if (messages == null) return List.of();
            var viewport = messages.getBoundingClientRect();
            if (viewport.width <= 0 || viewport.height <= 0) return List.of();
            List<Dash> visible = new ArrayList<>();
            // Only durable, expanded tool groups have rails; transient status rows do not.
            for (Element group : messages.getChildren()) {
                if (!hasClass(group, "tool-group")) continue;
                Element clipElement = findDirectChildByClass(group, "disclosure-clip");
                if (clipElement != null && "none".equals(clipElement.getInlineStylePropertyValue("display"))) continue;
                Element body = findFirstByClass(clipElement != null ? clipElement : group, "tool-group-body");
                if (body == null || !"block".equals(body.getInlineStylePropertyValue("display"))) continue;
                // Overlay rails do not inherit the document's fade, transform or scissor.
                Element plane = body.parentElement;
                if (clipElement == null) {
                    clipElement = plane;
                    while (clipElement != null && !hasClass(clipElement, "disclosure-clip"))
                        clipElement = clipElement.parentElement;
                }
                var clip = clipElement == null ? body.getBoundingClientRect()
                        : clipElement.getBoundingClientRect();
                int alpha = (int) Math.round(0x80 * motionOpacity(plane));
                if (alpha <= 0) continue;
                double offset = motionOffset(plane);
                double clipTop = Math.max(viewport.top, clip.top);
                double clipBottom = Math.min(viewport.bottom, clip.bottom);
                if (clipBottom <= clipTop) continue;
                Element previous = null;
                for (Element row : body.getChildren()) {
                    Element star = findToolStar(row);
                    if (star == null) continue;
                    if (previous != null) {
                        var a = previous.getBoundingClientRect();
                        var b = star.getBoundingClientRect();
                        if (a.width > 0 && b.width > 0) {
                            double start = a.top + offset + a.height / 2 + 4;
                            double end = b.top + offset + b.height / 2 - 4;
                            for (Dash dash : dashes(a.left + a.width / 2, start, end,
                                    viewport.left, clipTop, viewport.right, clipBottom))
                                visible.add(new Dash(dash.x, dash.top, dash.bottom, alpha));
                        }
                    }
                    previous = star;
                }
            }
            return visible;
        }
    }
    private static Element findToolStar(Element row) {
        if (row == null) return null;
        Element head = findDirectChildByClass(row, "tool-head");
        if (head != null) {
            Element direct = findDirectChildByClass(head, "tool-star");
            if (direct != null) return direct;
        }
        return findFirstByClass(row, "tool-star");
    }
    private static Element findDirectChildByClass(Element parent, String name) {
        if (parent == null) return null;
        for (Element child : parent.getChildren()) {
            if (hasClass(child, name)) return child;
        }
        return null;
    }
    private static Element findFirstByClass(Element root, String name) {
        if (root == null) return null;
        for (Element child : root.getChildren()) {
            if (hasClass(child, name)) return child;
            if (!"tool-group-body".equals(name) && hasClass(child, "disclosure-clip")) continue;
            Element found = findFirstByClass(child, name);
            if (found != null) return found;
        }
        return null;
    }
    private static boolean hasClass(Element element, String name) {
        String classes = element.getAttribute("class");
        if (classes == null || classes.isEmpty()) return false;
        int len = classes.length();
        int nameLen = name.length();
        int i = 0;
        while (i < len) {
            while (i < len && classes.charAt(i) <= ' ') i++;
            int start = i;
            while (i < len && classes.charAt(i) > ' ') i++;
            if (i - start == nameLen && classes.regionMatches(start, name, 0, nameLen)) return true;
        }
        return false;
    }
    private static double motionOpacity(Element plane) {
        if (plane == null || !hasClass(plane, "disclosure-content")) return 1.0;
        try {
            double value = Double.parseDouble(plane.getInlineStylePropertyValue("opacity"));
            return Double.isFinite(value) ? Math.max(0.0, Math.min(1.0, value)) : 1.0;
        } catch (NumberFormatException ignored) { return 1.0; }
    }
    private static double motionOffset(Element plane) {
        if (plane == null || !hasClass(plane, "disclosure-content")) return 0.0;
        String transform = plane.getInlineStylePropertyValue("transform");
        if (transform == null || !transform.startsWith("translateY(") || !transform.endsWith("px)")) return 0.0;
        try {
            double value = Double.parseDouble(transform.substring(11, transform.length() - 3));
            return Double.isFinite(value) ? value : 0.0;
        } catch (NumberFormatException ignored) { return 0.0; }
    }
}
