package com.minesystem.client.ui;

import com.minesystem.affinity.Affinity;
import com.minesystem.affinity.AffinityLog;
import com.minesystem.persona.Persona;
import com.minesystem.state.CompanionState;
import com.sighs.apricityui.canvas.CanvasRenderingContext2D;
import com.sighs.apricityui.element.Canvas;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * DOM bridge for the shared relationship page's header and impression tab, built to the Opus 5.5
 * reference: the persona's voice line, a five-axis chart, the five dimensions on two-way scales, recent
 * stored changes and the next chapter's conditions. Every figure comes from this slot's persisted state.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysAffinityUi {
    public static final String ROWS_ID = "rows";
    public static final String HISTORY_ID = "history";
    public static final String STATUS_ID = "status";
    public static final String CLOSE_ID = "close";
    public static final String HINT_ID = "hint";
    public static final String CHART_ID = "impressionChart";
    public static final String CHART_BOX_ID = "chartBox";
    public static final String CHART_STAGE_ID = "chartStage";
    public static final String CHART_LABELS_ID = "chartLabels";
    public static final String NEXT_BOX_ID = "nextBox";
    public static final String NEXT_LINK_ID = "nextLink";
    /** @deprecated the reference bar carries the persona identity instead of a page title. */
    @Deprecated public static final String TITLE_ID = "pageTitle";

    /** Chart geometry in the reference's SVG units: a 420 box, centre raised by 10, radius 150. */
    static final double CHART_BOX = 420, CHART_CX = 210, CHART_CY = 200, CHART_R = 150;
    /** Where the axis labels sit, as a value on the same scale (the reference's pt(i, 128)). */
    static final int LABEL_VALUE = 114;
    /** Tier edges on the 0-100 scale (Affinity.tierOf): grid rings and scale ticks sit on these. */
    static final int[] TIER_EDGES = {10, 30, 55, 80};
    /** Where "一般" begins; the chart draws this ring dashed. */
    static final int NEUTRAL_EDGE = 30;
    private static final int HISTORY_LIMIT = 6;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private AisysAffinityUi() { }

    public static Element byId(Document document, String id) { return AuiDom.byId(document, id); }

    public static void localize(Document document) {
        setText(document, "tabImpression", "minesystem.relationship.tab.impression");
        setText(document, "tabStory", "minesystem.relationship.tab.story");
        setText(document, "dimsTitle", "minesystem.affinity.dimsTitle");
        Element close = byId(document, CLOSE_ID);
        if (close != null) close.setAttribute("aria-label", Component.translatable("minesystem.saves.close").getString());
        heading(document, "changesHead", "minesystem.affinity.changesTitle");
        heading(document, "nextHead", "minesystem.affinity.nextTitle");
    }

    private static void setText(Document document, String id, String key) {
        Element element = byId(document, id);
        if (element != null) AuiDom.setText(element, Component.translatable(key).getString());
    }

    /** A section heading led by a small sky-ink star, as in the reference's h3::before. */
    private static void heading(Document document, String id, String key) {
        Element head = byId(document, id);
        if (head == null) return;
        Document.runWithContext(document, () -> {
            head.setTextContent("");
            head.appendChild(RelationshipPaint.star(document, "sec-mark", RelationshipPaint.palette(document).skyInk()));
            Element text = AuiDom.create(document, "span", "sec-text");
            text.setTextContent(Component.translatable(key).getString());
            head.appendChild(text);
            AuiDom.childrenChanged(head);
        });
    }

    /** Updates both tab semantics and actual hit-test gating for the shared shell. */
    public static void setTab(Document document, boolean story) {
        if (document == null || document.isDisposed()) return;
        setPanel(byId(document, "impressionPanel"), !story);
        setPanel(byId(document, "storyPanel"), story);
        paintTab(byId(document, "tabImpression"), !story);
        paintTab(byId(document, "tabStory"), story);
    }

    /** The segmented control's lifted tab: paper on silver, like the reference's .tab.on. */
    private static void paintTab(Element tab, boolean on) {
        if (tab == null) return;
        tab.setAttribute("aria-selected", String.valueOf(on));
        tab.setInlineStyleProperty("background", on ? "var(--paper)" : "transparent");
        tab.setInlineStyleProperty("color", on ? "var(--ink)" : "var(--ink-soft)");
        tab.setInlineStyleProperty("box-shadow", on ? "var(--aisys-shadow-paper)" : "none");
        AuiDom.touch(tab);
    }

    private static void setPanel(Element panel, boolean visible) {
        if (panel == null) return;
        if (visible) {
            panel.removeAttribute("hidden");
            panel.setInlineStyleProperty("display", "flex");
            panel.setInlineStyleProperty("pointer-events", "auto");
        } else {
            panel.setAttribute("hidden", "hidden");
            panel.setInlineStyleProperty("display", "none");
            panel.setInlineStyleProperty("pointer-events", "none");
        }
    }

    /** Header identity: the chibi avatar and the slot. Separate from render because it loads a texture. */
    public static void setWho(Document document, Persona persona, String slotName, String avatarSource, double aspect) {
        if (document == null || document.isDisposed()) return;
        AuiDom.setText(byId(document, "whoName"), persona == null ? "" : PublicPersonaText.name(persona));
        AuiDom.setText(byId(document, "whoSlot"), slotName == null || slotName.isBlank() ? ""
                : Component.translatable("minesystem.relationship.slot", slotName).getString());
        Element avatar = byId(document, "whoAvatar");
        if (avatar == null) return;
        String key = avatarSource == null ? "" : avatarSource + "@" + aspect;
        if (key.equals(avatar.getAttribute("data-src"))) return;
        avatar.setAttribute("data-src", key);
        Document.runWithContext(document, () -> {
            avatar.setTextContent("");
            if (avatarSource != null && Double.isFinite(aspect) && aspect > 0) {
                double well = 22;
                Element texture = AuiDom.create(document, "texture", null);
                texture.setAttribute("src", avatarSource);
                double width = well * Math.max(1, aspect), height = well * Math.max(1, 1 / aspect);
                texture.setInlineStyleProperty("width", width + "px");
                texture.setInlineStyleProperty("height", height + "px");
                texture.setInlineStyleProperty("margin-left", ((well - width) / 2) + "px");
                texture.setInlineStyleProperty("margin-top", ((well - height) * .35) + "px");
                avatar.appendChild(texture);
            }
            AuiDom.childrenChanged(avatar);
        });
    }

    public static void render(Document document, CompanionState state) {
        render(document, state, state == null ? null
                : com.minesystem.persona.PersonaRegistry.all().get(state.personaId()));
    }

    public static void render(Document document, CompanionState state, Persona persona) {
        if (document == null || document.isDisposed()) return;
        Element rows = byId(document, ROWS_ID);
        Element history = byId(document, HISTORY_ID);
        if (state == null || persona == null || !state.personaId().equals(persona.id)) {
            if (rows != null) AuiDom.setText(rows, Component.translatable("minesystem.affinity.none").getString());
            if (history != null) AuiDom.setText(history, "");
            AuiDom.setText(byId(document, STATUS_ID), "");
            AuiDom.setText(byId(document, "voiceName"), "");
            AuiDom.setText(byId(document, "voiceLine"), "");
            AuiDom.setText(byId(document, "chartNote"), "");
            AuiDom.setText(byId(document, HINT_ID), "");
            clearChart(document);
            show(byId(document, NEXT_BOX_ID), false);
            return;
        }
        String name = PublicPersonaText.name(persona);
        Map<String, Integer> effective = state.effectiveAffinity().snapshot();
        Map<String, Integer> caps = state.affinityCaps();
        RelationshipPaint.Palette palette = RelationshipPaint.palette(document);
        AuiDom.setText(byId(document, "whoName"), name);
        AuiDom.setText(byId(document, STATUS_ID), "");
        AuiDom.setText(byId(document, "voiceName"), name);
        AuiDom.setText(byId(document, "voiceLine"),
                Component.translatable("minesystem.affinity.voice."
                        + voiceKey(effective, state.affinityLog().recent(AffinityLog.MAX_ENTRIES))).getString());
        AuiDom.setText(byId(document, "chartNote"), Component.translatable("minesystem.affinity.chartNote", name).getString());
        AuiDom.setText(byId(document, HINT_ID), Component.translatable("minesystem.affinity.footnote", name).getString());
        renderChart(document, effective, palette);
        // Section stars are canvases too, so they are repainted with the rest after a theme switch.
        heading(document, "changesHead", "minesystem.affinity.changesTitle");
        heading(document, "nextHead", "minesystem.affinity.nextTitle");
        if (rows != null) Document.runWithContext(document, () -> {
            rows.setTextContent("");
            for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
                String dimension = Affinity.DIMENSIONS[i];
                Element dim = row(document, dimension, state.affinity().get(dimension),
                        effective.getOrDefault(dimension, 0), caps.getOrDefault(dimension, Affinity.MAX),
                        i == Affinity.DIMENSIONS.length - 1, palette);
                dim.setInlineStyleProperty("animation-delay", (40 + 30 * Math.min(i, 8)) + "ms");
                rows.appendChild(dim);
            }
            AuiDom.childrenChanged(rows);
        });
        if (history != null) renderHistory(document, history, state, persona);
        renderNext(document, state, persona);
    }

    /**
     * Which of the persona-neutral voice lines fits the current standing on the 0-100 scale. Values no
     * longer go negative, so 0 is "just met": a short record reads as "formal", and real closeness as
     * "close". Wariness and distance come from the direction of the latest change instead (see the
     * overload that takes the log), since a low value alone is no longer a bad judgment.
     */
    public static String voiceKey(Map<String, Integer> effective) {
        int closeness = effective.getOrDefault(Affinity.CLOSENESS, 0);
        int familiarity = effective.getOrDefault(Affinity.FAMILIARITY, 0);
        if (closeness >= 55) return "close";
        if (familiarity < 10) return "formal";
        return "neutral";
    }

    /** The log is append-ordered by AffinityLog.recent; reverse traversal preserves same-ms order. */
    public static String voiceKey(Map<String, Integer> effective, List<AffinityLog.Entry> recent) {
        if (recent != null) for (int i = recent.size() - 1; i >= 0; i--) {
            AffinityLog.Entry entry = recent.get(i);
            if (!isActualChange(entry)) continue;
            if (entry.delta < 0 && Affinity.TRUST.equals(entry.dimension)) return "wary";
            if (entry.delta < 0 && Affinity.CLOSENESS.equals(entry.dimension)) return "distant";
            // A later unrelated or positive change supersedes an earlier loss.
            break;
        }
        return voiceKey(effective);
    }

    private static boolean isActualChange(AffinityLog.Entry entry) {
        return entry != null && entry.delta != 0 && entry.migrationBefore == null
                && entry.source != null && !entry.source.isBlank() && !"legacy".equals(entry.source);
    }

    /** The per-dimension word for a value, on the same five tiers as {@link Affinity#tierOf}. */
    static String level(String dimension, int value) {
        return Component.translatable("minesystem.affinity.level." + dimension + "." + Affinity.tierOf(value)).getString();
    }

    private static Element row(Document document, String dimension, int raw, int effective, int cap,
                               boolean last, RelationshipPaint.Palette palette) {
        Element group = AuiDom.create(document, "div", last ? "dimension last aisys-row-in" : "dimension aisys-row-in");
        group.setAttribute("data-dimension", dimension);
        Element line = AuiDom.create(document, "div", "dim-line");
        Element name = AuiDom.create(document, "span", "dim-name");
        name.setTextContent(label(dimension));
        line.appendChild(name);
        line.appendChild(scale(document, effective, palette));
        Element level = AuiDom.create(document, "span", "dim-level");
        Element word = AuiDom.create(document, "span", "dim-word");
        word.setTextContent(level(dimension, effective));
        Element number = AuiDom.create(document, "small", "dim-value");
        number.setTextContent(signed(effective));
        level.appendChild(word);
        level.appendChild(number);
        line.appendChild(level);
        group.appendChild(line);
        Element desc = AuiDom.create(document, "span", "dim-desc");
        String meaning = Component.translatable("minesystem.affinity.meaning." + dimension).getString();
        // The stage cap is real state: when it holds the value back, say so rather than hide the raw figure.
        desc.setTextContent(raw == effective ? meaning
                : meaning + Component.translatable("minesystem.affinity.capped", signed(raw), cap).getString());
        group.appendChild(desc);
        return group;
    }

    /**
     * The one-way scale from 0: a hairline with faint ticks at the tier edges, a run from the left
     * and a star at the value. Not a slider - nothing here can be dragged.
     */
    private static Element scale(Document document, int value, RelationshipPaint.Palette palette) {
        int v = Math.max(Affinity.MIN, Math.min(Affinity.MAX, value));
        double pos = v;
        Element scale = AuiDom.create(document, "span", "scale");
        scale.setAttribute("aria-hidden", "true");
        scale.appendChild(AuiDom.create(document, "span", "scale-line"));
        for (int edge : TIER_EDGES) {
            Element tick = AuiDom.create(document, "span", edge == NEUTRAL_EDGE ? "scale-tick mid" : "scale-tick");
            tick.setInlineStyleProperty("left", percent(edge));
            scale.appendChild(tick);
        }
        if (v > 0) {
            Element run = AuiDom.create(document, "span", "scale-run");
            run.setInlineStyleProperty("left", "0%");
            run.setInlineStyleProperty("width", percent(v));
            scale.appendChild(run);
        }
        Element point = RelationshipPaint.star(document, "scale-pt", palette.amber());
        point.setInlineStyleProperty("left", percent(pos));
        scale.appendChild(point);
        return scale;
    }

    private static void renderHistory(Document document, Element history, CompanionState state, Persona persona) {
        Document.runWithContext(document, () -> {
            history.setTextContent("");
            List<AffinityLog.Entry> entries = state.affinityLog().recent(HISTORY_LIMIT);
            if (entries.isEmpty()) {
                Element empty = AuiDom.create(document, "div", "empty");
                empty.setTextContent(Component.translatable("minesystem.affinity.history.empty").getString());
                history.appendChild(empty);
            } else for (AffinityLog.Entry entry : entries) {
                Element item = AuiDom.create(document, "div", "history-entry");
                Element delta = AuiDom.create(document, "span", entry.delta < 0 ? "chg-d down" : "chg-d");
                delta.setTextContent(label(entry.dimension) + " " + signed(entry.delta));
                Element reason = AuiDom.create(document, "span", "chg-r");
                reason.setTextContent(PublicPersonaText.redact(AffinityLog.displayReason(entry), persona));
                Element time = AuiDom.create(document, "small", "chg-t");
                time.setTextContent(entry.at <= 0 ? Component.translatable("minesystem.relationship.unknown").getString()
                        : TIME.format(Instant.ofEpochMilli(entry.at).atZone(ZoneId.systemDefault())));
                item.appendChild(delta);
                item.appendChild(reason);
                item.appendChild(time);
                history.appendChild(item);
            }
            AuiDom.childrenChanged(history);
        });
    }

    /** "Familiarity reaches 30 (now 14), which unlocks «Beyond the book»." with the title as a link. */
    private static void renderNext(Document document, CompanionState state, Persona persona) {
        Element box = byId(document, NEXT_BOX_ID);
        Element text = byId(document, "nextText");
        if (box == null || text == null) return;
        AisysStoryUi.NextChapter next = AisysStoryUi.nextChapter(state, persona);
        if (next == null) { show(box, false); return; }
        show(box, true);
        Document.runWithContext(document, () -> {
            text.setTextContent("");
            if (next.complete()) {
                Element done = AuiDom.create(document, "span", "next-lead");
                done.setTextContent(Component.translatable("minesystem.story.guidance.complete").getString());
                done.setInlineStyleProperty("width", "100%");
                text.appendChild(done);
            } else {
                String lead;
                if (next.eligible()) {
                    lead = Component.translatable("minesystem.affinity.next.ready").getString();
                } else {
                    List<String> needs = new ArrayList<>();
                    for (AisysStoryUi.Condition condition : next.missing())
                        needs.add(Component.translatable("minesystem.affinity.next.need",
                                label(condition.dimension()), condition.minimum(), condition.current()).getString());
                    lead = String.join(Component.translatable("minesystem.affinity.next.join").getString(), needs)
                            + Component.translatable("minesystem.affinity.next.unlocks").getString();
                }
                Element leadText = AuiDom.create(document, "span", "next-lead");
                leadText.setTextContent(lead);
                // AUI wraps only against a definite width; a long requirement list takes its own line.
                if (lead.codePointCount(0, lead.length()) > 22) leadText.setInlineStyleProperty("width", "100%");
                Element link = AuiDom.create(document, "button", "next-link");
                link.setAttribute("id", NEXT_LINK_ID);
                link.setAttribute("type", "button");
                link.setAttribute("data-id", next.id());
                link.setTextContent(Component.translatable("minesystem.affinity.next.title", next.title()).getString());
                Element tail = AuiDom.create(document, "span", "next-tail");
                tail.setTextContent(Component.translatable("minesystem.affinity.next.end").getString());
                text.appendChild(leadText);
                text.appendChild(link);
                text.appendChild(tail);
            }
            AuiDom.childrenChanged(text);
        });
    }

    // ---- the five-axis chart ------------------------------------------------------------------------

    /** Polar point for axis i at a value on [0, 100]: 0 at the centre, 100 on the outer ring. */
    static double[] chartPoint(int axis, double value) {
        double angle = -Math.PI / 2 + axis * 2 * Math.PI / Affinity.DIMENSIONS.length;
        double r = CHART_R * value / 100.0;
        return new double[]{CHART_CX + Math.cos(angle) * r, CHART_CY + Math.sin(angle) * r};
    }

    private static void renderChart(Document document, Map<String, Integer> effective, RelationshipPaint.Palette palette) {
        Element chart = byId(document, CHART_ID);
        int[] values = new int[Affinity.DIMENSIONS.length];
        StringBuilder accessible = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            String dimension = Affinity.DIMENSIONS[i];
            values[i] = Math.max(Affinity.MIN, Math.min(Affinity.MAX, effective.getOrDefault(dimension, 0)));
            if (i > 0) accessible.append("; ");
            accessible.append(label(dimension)).append(": ").append(level(dimension, values[i]));
        }
        if (chart != null) {
            chart.setAttribute("role", "img");
            chart.setAttribute("aria-label", accessible.toString());
            chart.setAttribute("data-values", java.util.Arrays.toString(values));
            drawChart(chart, values, palette);
            AuiDom.touch(chart);
        }
        Element labels = byId(document, CHART_LABELS_ID);
        if (labels == null) return;
        Document.runWithContext(document, () -> {
            labels.setTextContent("");
            for (int i = 0; i < values.length; i++) {
                double[] at = chartPoint(i, LABEL_VALUE);
                Element label = AuiDom.create(document, "div", "chart-label");
                label.setInlineStyleProperty("left", percent(at[0] / CHART_BOX * 100));
                label.setInlineStyleProperty("top", percent((at[1] - 15) / CHART_BOX * 100));
                Element name = AuiDom.create(document, "b", null);
                name.setTextContent(label(Affinity.DIMENSIONS[i]));
                Element word = AuiDom.create(document, "small", null);
                word.setTextContent(level(Affinity.DIMENSIONS[i], values[i]));
                label.appendChild(name);
                label.appendChild(word);
                labels.appendChild(label);
            }
            // "Neutral" sits at the middle of the first edge of the dashed ring, clear of the vertices.
            double[] a = chartPoint(0, NEUTRAL_EDGE), b = chartPoint(1, NEUTRAL_EDGE);
            Element zero = AuiDom.create(document, "span", "chart-zero");
            zero.setTextContent(Component.translatable("minesystem.affinity.chartZero").getString());
            zero.setInlineStyleProperty("left", percent(((a[0] + b[0]) / 2 + 4) / CHART_BOX * 100));
            zero.setInlineStyleProperty("top", percent(((a[1] + b[1]) / 2 - 6) / CHART_BOX * 100));
            labels.appendChild(zero);
            AuiDom.childrenChanged(labels);
        });
    }

    private static void clearChart(Document document) {
        Element chart = byId(document, CHART_ID);
        if (chart instanceof Canvas canvas) {
            CanvasRenderingContext2D ctx = canvas.getContext("2d");
            if (ctx != null) ctx.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
            AuiDom.touch(chart);
        }
        Element labels = byId(document, CHART_LABELS_ID);
        if (labels != null) AuiDom.setText(labels, "");
    }

    /** Grid rings at tier edges 10 / 55 / 80 and outer 100, a dashed 30 ring, axes and value shape. */
    static void drawChart(Element element, int[] values, RelationshipPaint.Palette palette) {
        if (!(element instanceof Canvas canvas)) return;
        CanvasRenderingContext2D ctx = canvas.getContext("2d");
        if (ctx == null) return;
        ctx.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        ctx.save();
        ctx.scale(canvas.getWidth() / CHART_BOX, canvas.getHeight() / CHART_BOX);
        ctx.setLineJoin("round");
        ctx.setLineCap("round");
        ctx.setLineWidth(1.4);
        ctx.setStrokeStyle(palette.line());
        // Rings at the tier edges and the outer 100; the "一般" edge is drawn dashed below.
        for (int ring : new int[]{100, 80, 55, 10}) {
            tracePolygon(ctx, ring);
            ctx.stroke();
        }
        for (int i = 0; i < values.length; i++) {
            double[] end = chartPoint(i, 100);
            ctx.beginPath();
            ctx.moveTo(CHART_CX, CHART_CY);
            ctx.lineTo(end[0], end[1]);
            ctx.stroke();
        }
        ctx.setStrokeStyle(palette.skyInk());
        ctx.setGlobalAlpha(0.7);
        dashedRing(ctx, NEUTRAL_EDGE, 3, 4);
        ctx.setGlobalAlpha(1.0);

        ctx.beginPath();
        for (int i = 0; i < values.length; i++) {
            double[] p = chartPoint(i, values[i]);
            if (i == 0) ctx.moveTo(p[0], p[1]); else ctx.lineTo(p[0], p[1]);
        }
        ctx.closePath();
        ctx.setFillStyle(palette.sky());
        ctx.setGlobalAlpha(0.55);
        ctx.fill();
        ctx.setGlobalAlpha(1.0);
        ctx.setStrokeStyle(palette.skyInk());
        ctx.setLineWidth(1.8);
        ctx.stroke();

        ctx.setFillStyle(palette.amber());
        for (int i = 0; i < values.length; i++) {
            double[] p = chartPoint(i, values[i]);
            RelationshipPaint.traceStar(ctx, p[0], p[1], 7);
            ctx.fill();
        }
        ctx.restore();
    }

    private static void tracePolygon(CanvasRenderingContext2D ctx, int value) {
        ctx.beginPath();
        for (int i = 0; i < Affinity.DIMENSIONS.length; i++) {
            double[] p = chartPoint(i, value);
            if (i == 0) ctx.moveTo(p[0], p[1]); else ctx.lineTo(p[0], p[1]);
        }
        ctx.closePath();
    }

    /** Dashes walked along each edge by hand, so the ring does not depend on canvas line-dash support. */
    private static void dashedRing(CanvasRenderingContext2D ctx, int value, double dash, double gap) {
        int n = Affinity.DIMENSIONS.length;
        for (int i = 0; i < n; i++) {
            double[] a = chartPoint(i, value), b = chartPoint((i + 1) % n, value);
            double dx = b[0] - a[0], dy = b[1] - a[1], length = Math.hypot(dx, dy);
            for (double t = 0; t < length; t += dash + gap) {
                double end = Math.min(length, t + dash);
                ctx.beginPath();
                ctx.moveTo(a[0] + dx * t / length, a[1] + dy * t / length);
                ctx.lineTo(a[0] + dx * end / length, a[1] + dy * end / length);
                ctx.stroke();
            }
        }
    }

    /**
     * Keeps the chart square and bounded to the visible box; zero-sized pending layouts wait a frame.
     * Called on every screen render and writes only when the box size changed.
     */
    public static void fitChart(Document document) {
        Element box = byId(document, CHART_BOX_ID);
        Element stage = byId(document, CHART_STAGE_ID);
        if (box == null || stage == null) return;
        var rect = box.getBoundingClientRect();
        if (rect == null || rect.width <= 0 || rect.height <= 0) return;
        int size = (int) Math.floor(Math.min(420, Math.min(rect.width, rect.height)));
        String px = size + "px";
        if (px.equals(stage.getAttribute("data-size"))) return;
        stage.setAttribute("data-size", px);
        stage.setInlineStyleProperty("width", px);
        stage.setInlineStyleProperty("height", px);
        Element chart = byId(document, CHART_ID);
        if (chart != null) {
            chart.setInlineStyleProperty("width", px);
            chart.setInlineStyleProperty("height", px);
        }
        AuiDom.touch(stage);
    }

    // ---- helpers -------------------------------------------------------------------------------

    static String label(String dimension) {
        return Component.translatable("minesystem.affinity.dimension." + dimension).getString();
    }

    private static String signed(int value) { return value > 0 ? "+" + value : String.valueOf(value); }

    private static String percent(double value) {
        return String.format(java.util.Locale.ROOT, "%.3f%%", value);
    }

    private static void show(Element element, boolean visible) {
        if (element == null) return;
        element.setInlineStyleProperty("display", visible ? "flex" : "none");
        AuiDom.touch(element);
    }
}
