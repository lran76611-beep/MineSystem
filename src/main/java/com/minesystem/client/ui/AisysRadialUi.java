package com.minesystem.client.ui;

import com.minesystem.client.AisysRadial;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** Builds and paints only the radial page's DOM; live state and input remain owned by its screen. */
@OnlyIn(Dist.CLIENT)
public final class AisysRadialUi {

    public record Item(String id, String label) {
    }

    private static final String AMBER = "#e8b65a";
    private static final String INK_DARK = "#2f2b33";

    private final List<Item> items;
    private final Function<String, String> iconSource;
    private final Supplier<String> portraitSource;
    private final List<Element> discs = new ArrayList<>();
    private final List<Element> labels = new ArrayList<>();
    private final List<Element> badges = new ArrayList<>();
    private Element wedge;
    private Element wedgePath;
    private Element beamPath;

    /**
     * All external content is injected so this builder can be exercised against native AUI without
     * reading game state, loading files, or uploading textures.
     */
    public AisysRadialUi(List<Item> items, Function<String, String> iconSource,
                         Supplier<String> portraitSource) {
        this.items = List.copyOf(items);
        this.iconSource = iconSource;
        this.portraitSource = portraitSource;
    }

    /** Builds the same DOM used by the live screen for the requested wheel geometry. */
    public void build(Document document, AisysRadial.Wheel wheel) {
        int count = items.size();
        Element root = AuiDom.byId(document, "wheel");
        if (root == null) return;
        box(root, wheel.centerX() - wheel.size() / 2.0, wheel.centerY() - wheel.size() / 2.0,
                wheel.size(), wheel.size());

        Element rings = AuiDom.byId(document, "wheelRings");
        if (rings != null) {
            rings.setTextContent("");
            Element svg = svg(document, "wheel-rings", wheel.size());
            // Three stacked discs approximate the reference's radial veil around the wheel.
            for (int r : new int[]{100, 74, 50}) {
                svg.appendChild(circle(document, r, "#0c0e1e", "0.16", null).element());
            }
            svg.appendChild(circle(document, 20, "none", null, "#c8d8f5").withStroke("0.18", "0.3").element());
            svg.appendChild(circle(document, 76, "none", null, "#c8d8f5").withStroke("0.35", "0.35").element());
            for (int i = 0; i < count; i++) {
                double angle = Math.toRadians(AisysRadial.sliceCentreDegrees(i, count) + 180.0 / count - 90.0);
                Element star = AuiDom.create(document, "path", null);
                star.setAttribute("d", starPath(100 + Math.cos(angle) * 76, 100 + Math.sin(angle) * 76));
                star.setAttribute("fill", "#dde7ff");
                star.setAttribute("fill-opacity", "0.7");
                svg.appendChild(star);
            }
            rings.appendChild(svg);
            AuiDom.childrenChanged(rings);
        }

        Element wedges = AuiDom.byId(document, "wheelWedges");
        if (wedges != null) {
            wedges.setTextContent("");
            wedge = svg(document, null, wheel.size());
            wedgePath = AuiDom.create(document, "path", null);
            wedgePath.setAttribute("fill", AMBER);
            wedgePath.setAttribute("fill-opacity", "0.14");
            beamPath = AuiDom.create(document, "path", null);
            beamPath.setAttribute("fill", AMBER);
            beamPath.setAttribute("fill-opacity", "0.9");
            wedge.appendChild(wedgePath);
            wedge.appendChild(beamPath);
            wedge.setInlineStyleProperty("display", "none");
            wedges.appendChild(wedge);
            AuiDom.childrenChanged(wedges);
        }

        Element nodes = AuiDom.byId(document, "wheelNodes");
        discs.clear();
        labels.clear();
        badges.clear();
        if (nodes != null) {
            nodes.setTextContent("");
            double offset = wheel.size() / 2.0;
            for (int i = 0; i < count; i++) {
                Item item = items.get(i);
                double[] at = wheel.node(i, count);
                double half = wheel.nodeSize() / 2.0;
                Element node = AuiDom.create(document, "div", "node");
                node.setAttribute("data-id", item.id());
                box(node, at[0] - (wheel.centerX() - offset) - half,
                        at[1] - (wheel.centerY() - offset) - half, wheel.nodeSize(), wheel.nodeSize());
                node.setInlineStyleProperty("animation-delay", (Math.min(i, 7) * 25) + "ms");

                Element disc = AuiDom.create(document, "div", "disc");
                String icon = iconSource == null ? null : iconSource.apply(item.id());
                if (icon != null && !icon.isBlank()) {
                    Element texture = AuiDom.create(document, "texture", null);
                    texture.setAttribute("src", icon);
                    texture.setAttribute("blur", "true");
                    px(texture, "width", wheel.nodeSize() * 0.72);
                    px(texture, "height", wheel.nodeSize() * 0.72);
                    disc.appendChild(texture);
                }
                node.appendChild(disc);

                Element badge = AuiDom.create(document, "span", "badge");
                px(badge, "min-width", wheel.badgeSize());
                px(badge, "height", wheel.badgeSize());
                px(badge, "font-size", wheel.badgeFont());
                px(badge, "right", -wheel.badgeSize() * 0.15);
                px(badge, "top", -wheel.badgeSize() * 0.15);
                node.appendChild(badge);

                Element key = AuiDom.create(document, "span", "key");
                key.setTextContent(i == 9 ? "0" : Integer.toString(i + 1));
                px(key, "width", wheel.keySize());
                px(key, "height", wheel.keySize());
                px(key, "font-size", wheel.keyFont());
                px(key, "left", 0);
                px(key, "top", 0);
                node.appendChild(key);

                Element label = AuiDom.create(document, "span", "label");
                label.setTextContent(item.label() == null ? "" : item.label());
                double radians = Math.toRadians(AisysRadial.sliceCentreDegrees(i, count) - 90.0);
                // Anchor outside the node and translate by the label's own dimensions, not an
                // estimated text width; long localized captions must not cover their icons.
                double gap = wheel.size() * 0.012 + wheel.nodeSize() * 0.08;
                double dx = Math.cos(radians), dy = Math.sin(radians);
                if (Math.abs(dx) >= 0.55) {
                    px(label, "left", dx > 0 ? wheel.nodeSize() + gap : -gap);
                    px(label, "top", wheel.nodeSize() / 2.0);
                    label.setInlineStyleProperty("transform", dx > 0
                            ? "translate(0%, -50%)" : "translate(-100%, -50%)");
                } else {
                    px(label, "left", wheel.nodeSize() / 2.0);
                    px(label, "top", dy > 0 ? wheel.nodeSize() + gap : -gap);
                    label.setInlineStyleProperty("transform", dy > 0
                            ? "translate(-50%, 0%)" : "translate(-50%, -100%)");
                }
                px(label, "font-size", wheel.labelFont());
                node.appendChild(label);

                nodes.appendChild(node);
                discs.add(disc);
                labels.add(label);
                badges.add(badge);
            }
            AuiDom.childrenChanged(nodes);
        }

        Element hub = AuiDom.byId(document, "hub");
        if (hub != null) {
            box(hub, wheel.size() / 2.0 - wheel.hubSize() / 2.0,
                    wheel.size() / 2.0 - wheel.hubSize() / 2.0, wheel.hubSize(), wheel.hubSize());
            AuiDom.touch(hub);
        }
        Element avatar = AuiDom.byId(document, "hubAvatar");
        if (avatar != null) {
            px(avatar, "width", wheel.avatarSize());
            px(avatar, "height", wheel.avatarSize());
            String portrait = portraitSource == null ? null : portraitSource.get();
            if (portrait != null) avatar.setAttribute("src", portrait);
            avatar.setInlineStyleProperty("display", portrait == null ? "none" : "block");
            AuiDom.touch(avatar);
        }
        Element title = AuiDom.byId(document, "hubTitle");
        if (title != null) {
            px(title, "width", wheel.hubSize() * 0.80);
            px(title, "font-size", wheel.titleFont());
        }
        Element desc = AuiDom.byId(document, "hubDesc");
        if (desc != null) {
            // AUI wraps text against a definite width, not max-width; 0.72 * D keeps 2-line captions inside the lower circular chord.
            px(desc, "width", wheel.hubSize() * 0.72);
            px(desc, "font-size", wheel.descFont());
        }
    }

    /** Selection paint is DOM-only; the screen retains selection authority and supplies its index. */
    public void paintSelection(Document document, int highlighted) {
        int count = items.size();
        boolean night = AisysPageTheme.isNight(document);
        String discBg = night ? "rgba(36, 42, 60, 0.82)" : "rgba(252, 248, 238, 0.84)";
        String discHotBg = night ? "rgba(217, 164, 65, 0.24)" : "rgba(240, 206, 140, 0.62)";
        String discBorder = night ? "1px solid rgba(200, 208, 230, 0.20)" : "1px solid rgba(120, 96, 60, 0.20)";
        String discHotBorder = night ? "1px solid rgba(232, 186, 98, 0.78)" : "1px solid rgba(186, 128, 34, 0.80)";
        String discShadow = night ? "0 6px 18px rgba(6, 8, 20, 0.45)" : "0 6px 16px rgba(74, 52, 20, 0.18)";
        String discHotShadow = night ? "0 6px 18px rgba(217, 164, 65, 0.30)" : "0 6px 16px rgba(186, 128, 34, 0.26)";
        String labelBg = night ? "rgba(23, 28, 51, 0.84)" : "rgba(252, 248, 238, 0.88)";
        String labelHotBg = night ? "rgba(36, 42, 60, 0.94)" : "rgba(255, 250, 236, 0.96)";
        String labelBorder = night ? "1px solid rgba(200, 208, 230, 0.16)" : "1px solid rgba(120, 96, 60, 0.18)";
        String labelInk = night ? "#C3BEB3" : "#4E4740";
        String labelHotInk = night ? "#ECE7DC" : "#2F2B33";
        for (int i = 0; i < discs.size(); i++) {
            boolean selected = i == highlighted;
            Element disc = discs.get(i);
            disc.setInlineStyleProperty("transform", selected ? "scale(1.08)" : "scale(1)");
            disc.setInlineStyleProperty("background", selected ? discHotBg : discBg);
            disc.setInlineStyleProperty("border", selected ? discHotBorder : discBorder);
            disc.setInlineStyleProperty("box-shadow", selected ? discHotShadow : discShadow);
            AuiDom.touch(disc);
            Element label = labels.get(i);
            label.setInlineStyleProperty("background", selected ? labelHotBg : labelBg);
            label.setInlineStyleProperty("border", selected ? discHotBorder : labelBorder);
            label.setInlineStyleProperty("color", selected ? labelHotInk : labelInk);
            AuiDom.touch(label);
        }
        if (wedge != null) {
            if (highlighted >= 0 && highlighted < count) {
                wedgePath.setAttribute("d", AisysRadial.wedgePath(highlighted, count));
                beamPath.setAttribute("d", AisysRadial.beamPath(highlighted, count));
                AuiDom.touch(wedgePath);
                AuiDom.touch(beamPath);
            }
            wedge.setInlineStyleProperty("display", highlighted >= 0 ? "block" : "none");
            AuiDom.touch(wedge);
        }
        Element avatar = AuiDom.byId(document, "hubAvatar");
        if (avatar != null) {
            avatar.setInlineStyleProperty("transform", highlighted >= 0 ? "scale(0.85)" : "scale(1)");
            AuiDom.touch(avatar);
        }
    }

    /** Updates badge text and visibility with the screen's authoritative, refreshed counts. */
    public void paintBadges(Map<String, Integer> counts, Function<Integer, String> labelForCount) {
        paintBadges(null, counts, labelForCount, 0);
    }

    /**
     * Updates badge text, visibility, and mentioned-card accent. When {@code "cards"} has only
     * mentioned cards (no new or updated unread cards), its pill switches to the sage "提及" tint
     * so the player can tell at a glance that the companion recently pointed to an existing card.
     */
    public void paintBadges(Document document, Map<String, Integer> counts,
                            Function<Integer, String> labelForCount, int mentionedCards) {
        boolean night = document == null || AisysPageTheme.isNight(document);
        String defaultBg = night ? "#D9A441" : "#C48A2C";
        String defaultInk = night ? "#1A1D2B" : "#FFFFFF";
        String mentionedBg = night ? "#5FA886" : "#3E8866";
        String mentionedInk = "#FFFFFF";
        for (int i = 0; i < badges.size() && i < items.size(); i++) {
            String id = items.get(i).id();
            int count = counts.getOrDefault(id, 0);
            String label = labelForCount.apply(count);
            Element badge = badges.get(i);
            badge.setTextContent(label);
            badge.setInlineStyleProperty("display", label.isEmpty() ? "none" : "flex");
            boolean mentionedOnly = "cards".equals(id) && count > 0 && mentionedCards >= count;
            if (label.isEmpty()) {
                badge.removeAttribute("data-badge-kind");
            } else if (mentionedOnly) {
                badge.setAttribute("data-badge-kind", "mentioned");
                badge.setInlineStyleProperty("background", mentionedBg);
                badge.setInlineStyleProperty("color", mentionedInk);
            } else {
                badge.setAttribute("data-badge-kind", "unread");
                badge.setInlineStyleProperty("background", defaultBg);
                badge.setInlineStyleProperty("color", defaultInk);
            }
            AuiDom.touch(badge);
        }
    }

    private static void box(Element element, double left, double top, double width, double height) {
        px(element, "left", left);
        px(element, "top", top);
        px(element, "width", width);
        px(element, "height", height);
    }

    private static void px(Element element, String property, double value) {
        element.setInlineStyleProperty(property, String.format(Locale.ROOT, "%.2fpx", value));
    }

    private static Element svg(Document document, String classes, double size) {
        Element svg = AuiDom.create(document, "svg", classes);
        // AUI translates viewBox minima before raster scaling; a zero origin avoids that offset bug.
        // All wheel vectors share the (100,100) center, independently of the final bitmap size.
        svg.setAttribute("viewBox", "0 0 200 200");
        String edge = String.format(Locale.ROOT, "%.0f", Math.max(1.0, size));
        svg.setAttribute("width", edge);
        svg.setAttribute("height", edge);
        svg.setAttribute("aria-hidden", "true");
        svg.setInlineStyleProperty("position", "absolute");
        svg.setInlineStyleProperty("left", "0px");
        svg.setInlineStyleProperty("top", "0px");
        svg.setInlineStyleProperty("width", "100%");
        svg.setInlineStyleProperty("height", "100%");
        return svg;
    }

    private static SvgCircle circle(Document document, int radius, String fill,
                                    String fillOpacity, String stroke) {
        Element circle = AuiDom.create(document, "circle", null);
        circle.setAttribute("cx", "100");
        circle.setAttribute("cy", "100");
        circle.setAttribute("r", Integer.toString(radius));
        circle.setAttribute("fill", fill);
        if (fillOpacity != null) circle.setAttribute("fill-opacity", fillOpacity);
        if (stroke != null) circle.setAttribute("stroke", stroke);
        return new SvgCircle(circle);
    }

    private record SvgCircle(Element element) {
        SvgCircle withStroke(String opacity, String width) {
            element.setAttribute("stroke-opacity", opacity);
            element.setAttribute("stroke-width", width);
            return this;
        }
    }

    private static String starPath(double x, double y) {
        double[][] points = {{0, -2}, {0.45, -0.45}, {2, 0}, {0.45, 0.45},
                {0, 2}, {-0.45, 0.45}, {-2, 0}, {-0.45, -0.45}};
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < points.length; i++) {
            path.append(i == 0 ? "M " : " L ")
                    .append(String.format(Locale.ROOT, "%.2f %.2f", x + points[i][0], y + points[i][1]));
        }
        return path.append(" Z").toString();
    }
}
