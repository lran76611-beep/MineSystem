package com.minesystem.avatar;

import com.minesystem.client.ui.AuiDom;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java notice beam choreographer driving the pre-parsed static {@code #nbStage}
 * HTML/SVG pool in {@code overlays/avatar.html} directly via {@code Element.setInlineStyleProperty}
 * and {@link AuiDom#touch(Element)} / {@link AuiDom#repaint(Element)}.
 *
 * <p>Avoids Rhino {@code evalJs}, runtime {@code createElement}/{@code innerHTML}, {@code z-index},
 * negative-offset {@code AABB} traps, and {@code filter}/{@code mix-blend-mode} offscreen FBOs.
 * Frame-paced (~30 Hz) with cached DOM element references, change-checked inline writes, and
 * paint-only dirty marking whenever geometry is unchanged.
 */
@OnlyIn(Dist.CLIENT)
final class NoticeBeam {
    static final String STAGE_ID = "nbStage";
    static final int MAX_BEAMS = 4;
    static final int SEGMENTS = 9;
    static final int GLINTS = 9;
    static final int CHIME_DOTS = 6;
    static final int MAX_REWARDS = 4;

    /** Minimum wall-clock interval between DOM animation commits (~60+ Hz; avoids 60 Hz frame-skip beats and caps 240 Hz). */
    static final long FRAME_INTERVAL_MS = 14L;
    /** Base layout width (px) for beam segments/cores scaled dynamically via zero-relayout scaleX. */
    private static final double SEG_BASE_W = 10.0;
    /** Full layout radius (px) for arrival ripples scaled dynamically via zero-relayout scale(). */
    private static final double RIPPLE_MAX_RAD = 28.0;
    /** Interval between target chip DOMRect refreshes during flight. */
    private static final long TARGET_REFRESH_MS = 150L;

    private static final long MAT_MS = 360L;
    private static final long MAT_BIG_MS = 460L;
    private static final long WOBBLE_MS = 850L;
    private static final long HOLD_MS = 420L;
    private static final long HOLD_WARN_MS = 680L;
    private static final long HOLD_BIG_MS = 900L;
    private static final long CONDENSE_MS = 320L;
    private static final long ARRIVE_MS = 520L;

    private static final class BeamRun {
        final HudNoticeDock.Kind kind;
        final double ctrlX;
        final double ctrlY;
        final long flightMs;
        double targetX;
        double targetY;
        long targetResolvedAt;
        boolean flightHidden;
        boolean landed;
        long landAt;
        boolean cleanedPop;

        BeamRun(HudNoticeDock.Kind kind, double ctrlX, double ctrlY, long flightMs,
                double targetX, double targetY, long now) {
            this.kind = kind;
            this.ctrlX = ctrlX;
            this.ctrlY = ctrlY;
            this.flightMs = flightMs;
            this.targetX = targetX;
            this.targetY = targetY;
            this.targetResolvedAt = now;
        }
    }

    private boolean active;
    private boolean merged;
    private boolean big;
    private HudNoticeDock.Kind primaryKind = HudNoticeDock.Kind.CARD;
    private long startAt;
    private long matMs = MAT_MS;
    private long holdMs = HOLD_MS;
    private long launchAt;
    private double ox;
    private double oy;
    private long lastRenderAt = Long.MIN_VALUE;
    private int lastStage = -1;
    private boolean preFlightHidden;
    private int landedMask;
    private Document cachedDoc;
    private final Map<String, Element> cachedElements = new HashMap<>();
    private final List<BeamRun> beams = new ArrayList<>();
    private final Map<HudNoticeDock.Kind, Boolean> landedKinds = new EnumMap<>(HudNoticeDock.Kind.class);

    boolean isActive() {
        return active;
    }

    boolean hasLanded(HudNoticeDock.Kind kind) {
        return Boolean.TRUE.equals(landedKinds.get(kind));
    }

    int landedMask() {
        return landedMask;
    }

    private Element el(Document document, String id) {
        if (document == null || document.isDisposed()) return null;
        if (document != cachedDoc) {
            cachedDoc = document;
            cachedElements.clear();
        }
        return cachedElements.computeIfAbsent(id, k -> AuiDom.byId(document, k));
    }

    void start(Document document, List<HudNoticeDock.Entry> entries, HudNoticeDock.Phone phone,
               HudNoticeDock.Placement placement, long now) {
        if (document == null || document.isDisposed() || entries == null || entries.isEmpty()) return;
        Element stage = el(document, STAGE_ID);
        if (stage == null) return;

        clear(document);

        HudNoticeDock.Entry first = entries.get(0);
        this.merged = entries.size() > 1;
        this.primaryKind = first.kind();
        this.big = !merged && first.big();
        this.startAt = now;
        this.matMs = big ? MAT_BIG_MS : MAT_MS;
        this.holdMs = merged ? HOLD_MS : first.kind() == HudNoticeDock.Kind.WARN ? HOLD_WARN_MS : big ? HOLD_BIG_MS : HOLD_MS;
        this.launchAt = now + matMs + WOBBLE_MS + holdMs + CONDENSE_MS;
        this.active = true;
        this.lastRenderAt = Long.MIN_VALUE;
        this.lastStage = -1;
        this.preFlightHidden = false;
        this.landedMask = 0;

        double[] vp = viewport(document);
        double vw = vp[0];
        double vh = vp[1];
        this.ox = vw * 0.50;
        this.oy = clamp(vh * 0.24, 84.0, vh * 0.36);

        setupStaticContent(document, entries);
        buildBeams(document, entries, phone, placement, vw, vh, now);

        commitDirty(stage, setProp(stage, "display", "block"), false);
        tickAt(document, phone, placement, now);
    }

    void tickAt(Document document, HudNoticeDock.Phone phone, HudNoticeDock.Placement placement, long now) {
        if (!active || document == null || document.isDisposed()) return;
        Element stage = el(document, STAGE_ID);
        if (stage == null) {
            active = false;
            return;
        }

        long elapsed = Math.max(0L, now - startAt);
        long wobbleStart = matMs;
        long holdStart = wobbleStart + WOBBLE_MS;
        long condenseStart = holdStart + holdMs;
        long flightStart = condenseStart + CONDENSE_MS;

        int stageIdx = elapsed < wobbleStart ? 0
                : elapsed < holdStart ? 1
                : elapsed < condenseStart ? 2
                : elapsed < flightStart ? 3
                : 4;
        boolean crossingTransition = stageIdx != lastStage || anyBeamTransitionDue(elapsed, flightStart, now);
        if (!crossingTransition && lastRenderAt != Long.MIN_VALUE
                && now >= lastRenderAt && now - lastRenderAt < FRAME_INTERVAL_MS) {
            return;
        }
        lastRenderAt = now;
        lastStage = stageIdx;

        double[] vp = viewport(document);
        double vw = vp[0];
        double vh = vp[1];
        this.ox = vw * 0.50;
        this.oy = clamp(vh * 0.24, 84.0, vh * 0.36);

        String hex = hex(primaryKind);
        String rgb = rgb(primaryKind);

        if (elapsed < flightStart) {
            preFlightHidden = false;
            renderStage1To3PreFlight(document, elapsed, wobbleStart, holdStart, condenseStart, hex, rgb);
        } else if (!preFlightHidden) {
            preFlightHidden = true;
            hidePreFlightElements(document);
        }

        // Stage 3 & 4: Curved Bézier Beams & Arrival
        boolean anyBeamAlive = false;
        if (elapsed >= flightStart) {
            for (int b = 0; b < beams.size(); b++) {
                BeamRun run = beams.get(b);
                if (!run.landed && (now < run.targetResolvedAt || now - run.targetResolvedAt >= TARGET_REFRESH_MS)) {
                    double[] tgt = resolveTarget(document, run.kind, phone, placement, vw, vh);
                    run.targetX = tgt[0];
                    run.targetY = tgt[1];
                    run.targetResolvedAt = now;
                }

                long beamElapsed = elapsed - flightStart;
                if (beamElapsed < run.flightMs) {
                    anyBeamAlive = true;
                    double p = clamp((double) beamElapsed / run.flightMs, 0.0, 1.0);
                    renderBeamFlight(document, b, run, p);
                } else {
                    if (!run.flightHidden) {
                        run.flightHidden = true;
                        hideBeamFlight(document, b);
                    }
                    if (!run.landed) {
                        run.landed = true;
                        run.landAt = now;
                        landedKinds.put(run.kind, Boolean.TRUE);
                        landedMask |= (1 << run.kind.ordinal());
                    }
                    long arrElapsed = now - run.landAt;
                    if (arrElapsed < ARRIVE_MS) {
                        anyBeamAlive = true;
                        double ap = clamp((double) arrElapsed / ARRIVE_MS, 0.0, 1.0);
                        renderArrival(document, b, run, ap);
                    } else {
                        hideArrival(document, b, run);
                    }
                }
            }
        } else {
            anyBeamAlive = true;
        }

        if (elapsed >= flightStart && !anyBeamAlive) {
            clear(document);
        }
    }

    private boolean anyBeamTransitionDue(long elapsed, long flightStart, long now) {
        if (elapsed < flightStart) return false;
        long beamElapsed = elapsed - flightStart;
        for (BeamRun run : beams) {
            if (!run.landed && beamElapsed >= run.flightMs) return true;
            if (run.landed && !run.cleanedPop && now - run.landAt >= ARRIVE_MS) return true;
        }
        return false;
    }

    void clear(Document document) {
        active = false;
        lastRenderAt = Long.MIN_VALUE;
        lastStage = -1;
        preFlightHidden = false;
        landedMask = 0;
        beams.clear();
        landedKinds.clear();
        if (document == null || document.isDisposed()) {
            cachedDoc = null;
            cachedElements.clear();
            return;
        }

        for (String id : List.of("nbUmbra", "nbHalo", "nbRing0", "nbRing1", "nbOrbit",
                "nbEmblem", "nbFlareH", "nbFlareV", "nbPhoton", "nbCapWrap")) {
            hide(el(document, id));
        }
        for (int i = 0; i < CHIME_DOTS; i++) hide(el(document, "nbDot" + i));
        for (int g = 0; g < GLINTS; g++) hide(el(document, "nbGlint" + g));
        for (int b = 0; b < MAX_BEAMS; b++) {
            for (int s = 0; s < SEGMENTS; s++) hide(el(document, "nbSeg" + b + "_" + s));
            hide(el(document, "nbCore" + b));
            hide(el(document, "nbHead" + b));
            hide(el(document, "nbRip" + b + "_0"));
            hide(el(document, "nbRip" + b + "_1"));
            hide(el(document, "nbFlash" + b));
        }
        for (HudNoticeDock.Kind k : HudNoticeDock.Kind.values()) {
            Element chip = el(document, k.countId());
            if (chip != null) {
                boolean p = setProp(chip, "transform", "none");
                p |= setProp(chip, "box-shadow", "none");
                commitDirty(chip, false, p);
            }
        }
        Element points = el(document, HudNoticeDock.POINTS_ID);
        if (points != null) {
            boolean p = setProp(points, "transform", "none");
            p |= setProp(points, "box-shadow", "none");
            commitDirty(points, false, p);
        }
        Element stage = el(document, STAGE_ID);
        if (stage != null) {
            commitDirty(stage, setProp(stage, "display", "none"), false);
        }
    }

    private void setupStaticContent(Document document, List<HudNoticeDock.Entry> entries) {
        HudNoticeDock.Entry first = entries.get(0);
        String hex = hex(primaryKind);
        String rgb = rgb(primaryKind);

        // Select pre-parsed SVG icon
        for (String svgId : List.of("nbSvgCard", "nbSvgQuest", "nbSvgGoal", "nbSvgWarn", "nbSvgMerged", "nbItemIcon")) {
            hide(AuiDom.byId(document, svgId));
        }
        String activeSvg = merged ? "nbSvgMerged" : switch (primaryKind) {
            case CARD -> "nbSvgCard";
            case QUEST -> "nbSvgQuest";
            case GOAL -> "nbSvgGoal";
            case WARN -> "nbSvgWarn";
        };
        Element svgEl = AuiDom.byId(document, activeSvg);
        if (svgEl != null) {
            setStyle(svgEl, "display", "block");
            AuiDom.touch(svgEl);
        }

        Element orbit = AuiDom.byId(document, "nbOrbit");
        if (orbit != null) {
            setStyle(orbit, "color", hex);
        }

        // Tag & Caption
        Element pip = AuiDom.byId(document, "nbPip");
        if (pip != null) {
            setStyle(pip, "background-color", hex);
            setStyle(pip, "border-radius", primaryKind == HudNoticeDock.Kind.QUEST ? "50%" : "1px");
            AuiDom.touch(pip);
        }
        Element tagLabel = AuiDom.byId(document, "nbTagLabel");
        if (tagLabel != null) {
            setStyle(tagLabel, "color", hex);
            tagLabel.setTextContent(merged ? "多项通知" : kindLabel(primaryKind));
            AuiDom.touch(tagLabel);
        }
        Element tagCode = AuiDom.byId(document, "nbTagCode");
        if (tagCode != null) {
            setStyle(tagCode, "color", hex);
            tagCode.setTextContent(merged ? ("×" + entries.size()) : primaryKind.name());
            AuiDom.touch(tagCode);
        }
        Element title = AuiDom.byId(document, "nbTitle");
        if (title != null) {
            title.setTextContent(merged ? "" : first.title());
            setStyle(title, "display", merged || first.title().isEmpty() ? "none" : "flex");
            AuiDom.touch(title);
        }
        Element sub = AuiDom.byId(document, "nbSub");
        if (sub != null) {
            sub.setTextContent(merged ? "" : first.sub());
            setStyle(sub, "display", merged || first.sub().isEmpty() ? "none" : "flex");
            AuiDom.touch(sub);
        }

        // Rewards
        Element rwBox = AuiDom.byId(document, "nbRewards");
        List<String> rewards = merged ? List.of() : first.rewards();
        if (rwBox != null) {
            int rwCount = Math.min(MAX_REWARDS, rewards.size());
            setStyle(rwBox, "display", rwCount > 0 ? "flex" : "none");
            for (int i = 0; i < MAX_REWARDS; i++) {
                Element rw = AuiDom.byId(document, "nbRw" + i);
                if (rw == null) continue;
                if (i < rwCount) {
                    rw.setTextContent(rewards.get(i));
                    setStyle(rw, "display", "flex");
                } else {
                    setStyle(rw, "display", "none");
                }
                AuiDom.touch(rw);
            }
            AuiDom.touch(rwBox);
        }

        // Merged summary chips
        Element mixBox = AuiDom.byId(document, "nbMix");
        if (mixBox != null) {
            if (merged) {
                Map<HudNoticeDock.Kind, Integer> counts = new EnumMap<>(HudNoticeDock.Kind.class);
                for (HudNoticeDock.Entry e : entries) counts.merge(e.kind(), 1, Integer::sum);
                setStyle(mixBox, "display", "flex");
                int idx = 0;
                for (HudNoticeDock.Kind k : HudNoticeDock.Kind.values()) {
                    Integer c = counts.get(k);
                    if (c == null || c <= 0 || idx >= MAX_BEAMS) continue;
                    Element item = AuiDom.byId(document, "nbMix" + idx);
                    Element mPip = AuiDom.byId(document, "nbMixPip" + idx);
                    Element mTxt = AuiDom.byId(document, "nbMixText" + idx);
                    if (item != null && mPip != null && mTxt != null) {
                        setStyle(mPip, "background-color", hex(k));
                        setStyle(mPip, "border-radius", k == HudNoticeDock.Kind.QUEST ? "50%" : "1px");
                        setStyle(mTxt, "color", hex(k));
                        mTxt.setTextContent(kindLabel(k) + " ×" + c);
                        setStyle(item, "display", "flex");
                        AuiDom.touch(mPip);
                        AuiDom.touch(mTxt);
                        AuiDom.touch(item);
                    }
                    idx++;
                }
                for (int i = idx; i < MAX_BEAMS; i++) hide(AuiDom.byId(document, "nbMix" + i));
            } else {
                setStyle(mixBox, "display", "none");
                for (int i = 0; i < MAX_BEAMS; i++) hide(AuiDom.byId(document, "nbMix" + i));
            }
            AuiDom.touch(mixBox);
        }

        Element cap = AuiDom.byId(document, "nbCap");
        if (cap != null) {
            setStyle(cap, "border-color", "rgba(" + rgb + ", 0.35)");
            AuiDom.touch(cap);
        }
    }

    private void buildBeams(Document document, List<HudNoticeDock.Entry> entries,
                            HudNoticeDock.Phone phone, HudNoticeDock.Placement placement,
                            double vw, double vh, long now) {
        beams.clear();
        List<HudNoticeDock.Kind> kinds = new ArrayList<>();
        for (HudNoticeDock.Entry e : entries) {
            if (!kinds.contains(e.kind())) kinds.add(e.kind());
            if (kinds.size() >= MAX_BEAMS) break;
        }
        int count = kinds.size();
        for (int i = 0; i < count; i++) {
            HudNoticeDock.Kind kind = kinds.get(i);
            double[] tgt = resolveTarget(document, kind, phone, placement, vw, vh);
            double tx = tgt[0];
            double ty = tgt[1];
            double dx = tx - ox;
            double dy = ty - oy;
            double dist = Math.hypot(dx, dy);
            long flightMs = Math.round(clamp(420.0 + dist * 0.25, 420.0, 620.0));
            // Quadratic Bézier control point: perpendicular arc offset
            double nx = dist > 1.0 ? -dy / dist : 0.0;
            double ny = dist > 1.0 ? dx / dist : -1.0;
            double fan = count > 1 ? (i - (count - 1) * 0.5) * 44.0 : 0.0;
            double arch = clamp(dist * 0.22, 48.0, 150.0) + fan;
            double cx = (ox + tx) * 0.5 + nx * arch;
            double cy = (oy + ty) * 0.5 + ny * arch - 24.0;
            beams.add(new BeamRun(kind, cx, cy, flightMs, tx, ty, now));
        }
    }

    private void renderStage1To3PreFlight(Document document, long elapsed, long wobbleStart,
                                           long holdStart, long condenseStart, String hex, String rgb) {
        double scale = 1.0;
        double embOp = 1.0;
        double embDy = 0.0;
        double swingDeg = 0.0;
        double spinDeg = 0.0;
        double capOp = 1.0;
        double capDy = 0.0;

        if (elapsed < wobbleStart) {
            double p = clamp((double) elapsed / wobbleStart, 0.0, 1.0);
            scale = matScale(p);
            embOp = clamp(p / 0.35, 0.0, 1.0);
            capOp = clamp((p - 0.15) / 0.55, 0.0, 1.0);
            capDy = (1.0 - easeOutCubic(p)) * 10.0;
        } else if (elapsed < holdStart) {
            double p = clamp((double) (elapsed - wobbleStart) / WOBBLE_MS, 0.0, 1.0);
            double amp = big ? 17.0 : 13.0;
            double tau = 0.42;
            double freq = 3.2;
            swingDeg = amp * Math.exp(-Math.pow(p / tau, 2.0)) * Math.sin(2.0 * Math.PI * freq * p);
        } else if (elapsed < condenseStart) {
            // Hold
            scale = 1.0;
        } else {
            double p = clamp((double) (elapsed - condenseStart) / CONDENSE_MS, 0.0, 1.0);
            scale = Math.max(0.08, 1.0 - 0.92 * easeInCubic(p));
            embOp = 1.0 - easeInCubic(p);
            spinDeg = p * 180.0;
            capOp = Math.max(0.0, 1.0 - p * 1.8);
            capDy = p * 8.0;
            // Anticipation wind-up (last 35% of condense)
            if (p > 0.65 && !beams.isEmpty()) {
                double wp = (p - 0.65) / 0.35;
                BeamRun first = beams.get(0);
                double dx = first.targetX - ox;
                double dy = first.targetY - oy;
                double d = Math.max(1.0, Math.hypot(dx, dy));
                embDy = -(dy / d) * 6.0 * Math.sin(wp * Math.PI);
            }
        }

        // Umbra & Halo: geometry set once; subsequent frames touch paint-only opacity/transform.
        Element umbra = el(document, "nbUmbra");
        if (umbra != null) {
            boolean layout = setProp(umbra, "display", "block");
            layout |= setProp(umbra, "left", fmt(ox - 48.0) + "px");
            layout |= setProp(umbra, "top", fmt(oy - 48.0) + "px");
            boolean paint = setProp(umbra, "opacity", fmt(embOp * 0.85));
            commitDirty(umbra, layout, paint);
        }
        Element halo = el(document, "nbHalo");
        if (halo != null) {
            boolean layout = setProp(halo, "display", "block");
            layout |= setProp(halo, "left", fmt(ox - 34.0) + "px");
            layout |= setProp(halo, "top", fmt(oy - 34.0) + "px");
            boolean paint = setProp(halo, "background-color", "rgba(" + rgb + ", 0.16)");
            paint |= setProp(halo, "box-shadow", "0 0 24px 8px rgba(" + rgb + ", 0.28)");
            paint |= setProp(halo, "opacity", fmt(embOp));
            paint |= setProp(halo, "transform", "scale(" + fmt(scale) + ")");
            commitDirty(halo, layout, paint);
        }

        // Expanding rings during Stage 1
        for (int r = 0; r < 2; r++) {
            Element ring = el(document, "nbRing" + r);
            if (ring == null) continue;
            long delay = r * 90L;
            if (elapsed >= delay && elapsed < wobbleStart + 180L) {
                double rp = clamp((double) (elapsed - delay) / (wobbleStart + 180L - delay), 0.0, 1.0);
                double rScale = 0.55 + rp * 1.15;
                boolean layout = setProp(ring, "display", "block");
                layout |= setProp(ring, "left", fmt(ox - 30.0) + "px");
                layout |= setProp(ring, "top", fmt(oy - 30.0) + "px");
                layout |= setProp(ring, "border", "1.5px solid " + hex);
                boolean paint = setProp(ring, "opacity", fmt((1.0 - rp) * 0.72));
                paint |= setProp(ring, "transform", "scale(" + fmt(rScale) + ")");
                commitDirty(ring, layout, paint);
            } else {
                hide(ring);
            }
        }

        // Orbit ring
        Element orbit = el(document, "nbOrbit");
        if (orbit != null) {
            boolean layout = setProp(orbit, "display", "block");
            layout |= setProp(orbit, "left", fmt(ox - 58.0) + "px");
            layout |= setProp(orbit, "top", fmt(oy - 58.0) + "px");
            boolean paint = setProp(orbit, "opacity", fmt(embOp * 0.65));
            paint |= setProp(orbit, "transform", "rotate(" + fmt((elapsed * 0.045) % 360.0) + "deg) scale(" + fmt(scale) + ")");
            commitDirty(orbit, layout, paint);
        }

        // Chime spark dots during Stage 2 wobble (fixed origin + GPU translate: zero per-frame relayout)
        if (elapsed >= wobbleStart && elapsed < holdStart) {
            double wp = clamp((double) (elapsed - wobbleStart) / WOBBLE_MS, 0.0, 1.0);
            for (int i = 0; i < CHIME_DOTS; i++) {
                Element dot = el(document, "nbDot" + i);
                if (dot == null) continue;
                double ang = (Math.PI * 2.0 * i) / CHIME_DOTS + 0.3;
                double rad = 26.0 + wp * 34.0;
                double dx = ox + Math.cos(ang) * rad - 1.5;
                double dy = oy + Math.sin(ang) * rad - 1.5;
                boolean layout = setProp(dot, "display", "block");
                layout |= setProp(dot, "left", "0px");
                layout |= setProp(dot, "top", "0px");
                boolean paint = setProp(dot, "background-color", hex);
                paint |= setProp(dot, "opacity", fmt((1.0 - wp) * 0.85));
                paint |= setProp(dot, "transform", "translate(" + fmt(dx) + "px, " + fmt(dy) + "px)");
                commitDirty(dot, layout, paint);
            }
        } else {
            for (int i = 0; i < CHIME_DOTS; i++) hide(el(document, "nbDot" + i));
        }

        // Emblem + Swing (fixed anchor + GPU translateY/scale/rotate: zero per-frame relayout)
        Element emblem = el(document, "nbEmblem");
        if (emblem != null) {
            boolean layout = setProp(emblem, "display", "block");
            layout |= setProp(emblem, "left", fmt(ox - 28.0) + "px");
            layout |= setProp(emblem, "top", fmt(oy - 28.0) + "px");
            boolean paint = setProp(emblem, "opacity", fmt(embOp));
            paint |= setProp(emblem, "transform",
                    "translateY(" + fmt(embDy) + "px) scale(" + fmt(scale) + ") rotate(" + fmt(spinDeg) + "deg)");
            commitDirty(emblem, layout, paint);
        }
        Element swing = el(document, "nbSwing");
        if (swing != null) {
            commitDirty(swing, false, setProp(swing, "transform", "rotate(" + fmt(swingDeg) + "deg)"));
        }

        // Cross flare during Materialize & Condense
        Element flareH = el(document, "nbFlareH");
        Element flareV = el(document, "nbFlareV");
        double flareOp = elapsed < wobbleStart ? Math.sin(clamp((double) elapsed / wobbleStart, 0.0, 1.0) * Math.PI) * 0.85
                : elapsed >= condenseStart ? Math.sin(clamp((double) (elapsed - condenseStart) / CONDENSE_MS, 0.0, 1.0) * Math.PI) * 0.9
                : 0.0;
        if (flareH != null && flareV != null) {
            if (flareOp > 0.02) {
                boolean lH = setProp(flareH, "display", "block");
                lH |= setProp(flareH, "left", fmt(ox - 24.0) + "px");
                lH |= setProp(flareH, "top", fmt(oy - 0.75) + "px");
                boolean pH = setProp(flareH, "background-color", hex);
                pH |= setProp(flareH, "opacity", fmt(flareOp));
                commitDirty(flareH, lH, pH);

                boolean lV = setProp(flareV, "display", "block");
                lV |= setProp(flareV, "left", fmt(ox - 24.0) + "px");
                lV |= setProp(flareV, "top", fmt(oy - 0.75) + "px");
                boolean pV = setProp(flareV, "background-color", hex);
                pV |= setProp(flareV, "opacity", fmt(flareOp));
                pV |= setProp(flareV, "transform", "rotate(90deg)");
                commitDirty(flareV, lV, pV);
            } else {
                hide(flareH);
                hide(flareV);
            }
        }

        // Photon core during Condense (fixed anchor + GPU translateY: zero per-frame relayout)
        Element photon = el(document, "nbPhoton");
        if (photon != null) {
            if (elapsed >= condenseStart) {
                double cp = clamp((double) (elapsed - condenseStart) / CONDENSE_MS, 0.0, 1.0);
                boolean layout = setProp(photon, "display", "block");
                layout |= setProp(photon, "left", fmt(ox - 6.0) + "px");
                layout |= setProp(photon, "top", fmt(oy - 6.0) + "px");
                boolean paint = setProp(photon, "background-color", "#ffffff");
                paint |= setProp(photon, "box-shadow", "0 0 12px 4px rgba(" + rgb + ", 0.85)");
                paint |= setProp(photon, "opacity", fmt(clamp(cp * 1.4, 0.0, 1.0)));
                paint |= setProp(photon, "transform", "translateY(" + fmt(embDy) + "px)");
                commitDirty(photon, layout, paint);
            } else {
                hide(photon);
            }
        }

        // Caption pill (fixed anchor + GPU translateY: zero per-frame relayout)
        Element capWrap = el(document, "nbCapWrap");
        if (capWrap != null) {
            if (capOp > 0.02) {
                boolean layout = setProp(capWrap, "display", "flex");
                layout |= setProp(capWrap, "left", fmt(ox - 210.0) + "px");
                layout |= setProp(capWrap, "top", fmt(oy + 36.0) + "px");
                boolean paint = setProp(capWrap, "opacity", fmt(capOp));
                paint |= setProp(capWrap, "transform", "translateY(" + fmt(capDy) + "px)");
                commitDirty(capWrap, layout, paint);
            } else {
                hide(capWrap);
            }
        }
    }

    private void hidePreFlightElements(Document document) {
        for (String id : List.of("nbUmbra", "nbHalo", "nbRing0", "nbRing1", "nbOrbit",
                "nbEmblem", "nbFlareH", "nbFlareV", "nbPhoton", "nbCapWrap")) {
            hide(el(document, id));
        }
        for (int i = 0; i < CHIME_DOTS; i++) hide(el(document, "nbDot" + i));
    }

    private void renderBeamFlight(Document document, int b, BeamRun run, double p) {
        String hex = hex(run.kind);
        String rgb = rgb(run.kind);
        double headT = easeInOutCubic(p);
        double tailT = Math.max(0.0, headT - 0.34);

        double prevX = bezier(ox, run.ctrlX, run.targetX, tailT);
        double prevY = bezier(oy, run.ctrlY, run.targetY, tailT);
        for (int s = 0; s < SEGMENTS; s++) {
            double st = tailT + (headT - tailT) * ((double) (s + 1) / SEGMENTS);
            double curX = bezier(ox, run.ctrlX, run.targetX, st);
            double curY = bezier(oy, run.ctrlY, run.targetY, st);
            double dx = curX - prevX;
            double dy = curY - prevY;
            double len = Math.max(2.0, Math.hypot(dx, dy));
            double angDeg = Math.toDegrees(Math.atan2(dy, dx));
            double frac = (double) (s + 1) / SEGMENTS;
            double h = 2.0 + frac * 4.5;

            Element seg = el(document, "nbSeg" + b + "_" + s);
            if (seg != null) {
                boolean layout = setProp(seg, "display", "block");
                layout |= setProp(seg, "left", "0px");
                layout |= setProp(seg, "top", "0px");
                layout |= setProp(seg, "width", fmt(SEG_BASE_W) + "px");
                layout |= setProp(seg, "height", fmt(h) + "px");
                layout |= setProp(seg, "border-radius", fmt(h * 0.5) + "px");
                boolean paint = setProp(seg, "background-color", hex);
                paint |= setProp(seg, "opacity", fmt(0.25 + frac * 0.7));
                paint |= setProp(seg, "transform",
                        "translate(" + fmt(prevX) + "px, " + fmt(prevY - h * 0.5) + "px) rotate(" + fmt(angDeg)
                                + "deg) scaleX(" + fmt((len + 1.5) / SEG_BASE_W) + ")");
                commitDirty(seg, layout, paint);
            }
            prevX = curX;
            prevY = curY;
        }

        // White-hot inner core near head (fixed box + GPU translate/rotate/scaleX: zero per-frame relayout)
        double coreStartT = Math.max(tailT, headT - 0.16);
        double csx = bezier(ox, run.ctrlX, run.targetX, coreStartT);
        double csy = bezier(oy, run.ctrlY, run.targetY, coreStartT);
        double hx = bezier(ox, run.ctrlX, run.targetX, headT);
        double hy = bezier(oy, run.ctrlY, run.targetY, headT);
        double cdx = hx - csx;
        double cdy = hy - csy;
        double clen = Math.max(2.0, Math.hypot(cdx, cdy));
        double cang = Math.toDegrees(Math.atan2(cdy, cdx));

        Element core = el(document, "nbCore" + b);
        if (core != null) {
            boolean layout = setProp(core, "display", "block");
            layout |= setProp(core, "left", "0px");
            layout |= setProp(core, "top", "0px");
            layout |= setProp(core, "width", fmt(SEG_BASE_W) + "px");
            boolean paint = setProp(core, "background-color", "#ffffff");
            paint |= setProp(core, "opacity", "0.95");
            paint |= setProp(core, "transform",
                    "translate(" + fmt(csx) + "px, " + fmt(csy - 1.0) + "px) rotate(" + fmt(cang)
                            + "deg) scaleX(" + fmt(clen / SEG_BASE_W) + ")");
            commitDirty(core, layout, paint);
        }

        Element head = el(document, "nbHead" + b);
        if (head != null) {
            boolean layout = setProp(head, "display", "block");
            layout |= setProp(head, "left", "0px");
            layout |= setProp(head, "top", "0px");
            boolean paint = setProp(head, "background-color", "#ffffff");
            paint |= setProp(head, "box-shadow", "0 0 12px 4px rgba(" + rgb + ", 0.9)");
            paint |= setProp(head, "opacity", "1");
            paint |= setProp(head, "transform", "translate(" + fmt(hx - 5.0) + "px, " + fmt(hy - 5.0) + "px)");
            commitDirty(head, layout, paint);
        }

        // Glints for primary beam (fixed origin + GPU translate/rotate: zero per-frame relayout)
        if (b == 0) {
            for (int g = 0; g < GLINTS; g++) {
                Element glint = el(document, "nbGlint" + g);
                if (glint == null) continue;
                double gt = clamp(headT - (g + 1) * 0.032, 0.0, 1.0);
                if (gt > 0.02 && gt < 0.98) {
                    double gx = bezier(ox, run.ctrlX, run.targetX, gt);
                    double gy = bezier(oy, run.ctrlY, run.targetY, gt);
                    boolean layout = setProp(glint, "display", "block");
                    layout |= setProp(glint, "left", "0px");
                    layout |= setProp(glint, "top", "0px");
                    boolean paint = setProp(glint, "background-color", hex);
                    paint |= setProp(glint, "opacity", fmt(0.65 * (1.0 - (double) g / GLINTS)));
                    paint |= setProp(glint, "transform",
                            "translate(" + fmt(gx - 7.0) + "px, " + fmt(gy - 0.75) + "px) rotate("
                                    + fmt((g * 37) % 180) + "deg)");
                    commitDirty(glint, layout, paint);
                } else {
                    hide(glint);
                }
            }
        }
    }

    private void hideBeamFlight(Document document, int b) {
        for (int s = 0; s < SEGMENTS; s++) hide(el(document, "nbSeg" + b + "_" + s));
        hide(el(document, "nbCore" + b));
        hide(el(document, "nbHead" + b));
        if (b == 0) {
            for (int g = 0; g < GLINTS; g++) hide(el(document, "nbGlint" + g));
        }
    }

    private void renderArrival(Document document, int b, BeamRun run, double ap) {
        String hex = hex(run.kind);
        String rgb = rgb(run.kind);
        for (int r = 0; r < 2; r++) {
            Element rip = el(document, "nbRip" + b + "_" + r);
            if (rip == null) continue;
            double rp = clamp((ap - r * 0.16) / 0.84, 0.0, 1.0);
            if (rp > 0.0 && rp < 1.0) {
                double rad = 6.0 + rp * (RIPPLE_MAX_RAD - 6.0);
                boolean layout = setProp(rip, "display", "block");
                layout |= setProp(rip, "left", fmt(run.targetX - RIPPLE_MAX_RAD) + "px");
                layout |= setProp(rip, "top", fmt(run.targetY - RIPPLE_MAX_RAD) + "px");
                layout |= setProp(rip, "width", fmt(RIPPLE_MAX_RAD * 2.0) + "px");
                layout |= setProp(rip, "height", fmt(RIPPLE_MAX_RAD * 2.0) + "px");
                layout |= setProp(rip, "border-radius", fmt(RIPPLE_MAX_RAD) + "px");
                layout |= setProp(rip, "border", "1.5px solid " + hex);
                boolean paint = setProp(rip, "opacity", fmt((1.0 - rp) * 0.85));
                paint |= setProp(rip, "transform", "scale(" + fmt(rad / RIPPLE_MAX_RAD) + ")");
                commitDirty(rip, layout, paint);
            } else {
                hide(rip);
            }
        }
        Element flash = el(document, "nbFlash" + b);
        if (flash != null) {
            double fp = Math.max(0.0, 1.0 - ap * 2.4);
            if (fp > 0.02) {
                boolean layout = setProp(flash, "display", "block");
                layout |= setProp(flash, "left", fmt(run.targetX - 15.0) + "px");
                layout |= setProp(flash, "top", fmt(run.targetY - 15.0) + "px");
                boolean paint = setProp(flash, "background-color", "rgba(" + rgb + ", 0.45)");
                paint |= setProp(flash, "box-shadow", "0 0 18px 6px rgba(" + rgb + ", 0.7)");
                paint |= setProp(flash, "opacity", fmt(fp));
                commitDirty(flash, layout, paint);
            } else {
                hide(flash);
            }
        }

        // Counter chip / points pill pop (paint-only transform + glow, zero relayout)
        Element chip = targetChip(document, run.kind);
        if (chip != null) {
            double pop = Math.sin(clamp(ap * 2.0, 0.0, 1.0) * Math.PI);
            double sc = 1.0 + pop * 0.28;
            boolean paint = setProp(chip, "transform", "scale(" + fmt(sc) + ")");
            paint |= setProp(chip, "box-shadow", "0 0 " + fmt(10.0 + pop * 12.0) + "px rgba(" + rgb + ", " + fmt(0.35 + pop * 0.55) + ")");
            commitDirty(chip, false, paint);
        }
    }

    private void hideArrival(Document document, int b, BeamRun run) {
        hide(el(document, "nbRip" + b + "_0"));
        hide(el(document, "nbRip" + b + "_1"));
        hide(el(document, "nbFlash" + b));
        if (!run.cleanedPop) {
            run.cleanedPop = true;
            Element chip = targetChip(document, run.kind);
            if (chip != null) {
                boolean paint = setProp(chip, "transform", "none");
                paint |= setProp(chip, "box-shadow", "none");
                commitDirty(chip, false, paint);
            }
        }
    }

    private Element targetChip(Document document, HudNoticeDock.Kind kind) {
        if (kind == HudNoticeDock.Kind.QUEST) {
            Element points = el(document, HudNoticeDock.POINTS_ID);
            if (points != null && !"none".equals(points.getInlineStylePropertyValue("display"))) {
                return points;
            }
            return null;
        }
        return el(document, kind.countId());
    }

    private double[] resolveTarget(Document document, HudNoticeDock.Kind kind,
                                   HudNoticeDock.Phone phone, HudNoticeDock.Placement placement,
                                   double vw, double vh) {
        if (phone != null && !phone.shown()) {
            double ex = clamp(phone.left() + phone.width() * 0.5, 14.0, Math.max(14.0, vw - 14.0));
            double ey = clamp(phone.top() - 7.0, 14.0, Math.max(14.0, vh - 14.0));
            return new double[]{ex, ey};
        }
        Element chip = targetChip(document, kind);
        if (chip != null && !"none".equals(chip.getInlineStylePropertyValue("display"))) {
            try {
                Element.DOMRect r = chip.getBoundingClientRect();
                if (r != null && r.width > 0.0 && r.height > 0.0) {
                    return new double[]{r.left + r.width * 0.5, r.top + r.height * 0.5};
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (placement != null) {
            return new double[]{placement.left() + placement.width() * 0.5, placement.top() + placement.height() * 0.5};
        }
        return new double[]{vw - 24.0, vh - 24.0};
    }

    private static double[] viewport(Document document) {
        Size s = document == null ? null : document.getViewportSize();
        if (s != null && s.width() > 16.0 && s.height() > 16.0) {
            return new double[]{s.width(), s.height()};
        }
        return new double[]{1280.0, 720.0};
    }

    private static void hide(Element el) {
        if (el == null) return;
        if (setProp(el, "display", "none")) {
            AuiDom.touch(el);
        }
    }

    private static boolean setProp(Element el, String prop, String val) {
        if (el == null || val == null) return false;
        if (val.equals(el.getInlineStylePropertyValue(prop))) return false;
        el.setInlineStyleProperty(prop, val);
        return true;
    }

    private static void commitDirty(Element el, boolean layoutDirty, boolean paintDirty) {
        if (el == null) return;
        if (layoutDirty) AuiDom.touch(el);
        else if (paintDirty) AuiDom.repaint(el);
    }

    private static void setStyle(Element el, String prop, String val) {
        if (el != null) el.setInlineStyleProperty(prop, val);
    }

    private static double bezier(double p0, double p1, double p2, double t) {
        double u = 1.0 - t;
        return u * u * p0 + 2.0 * u * t * p1 + t * t * p2;
    }

    private static double matScale(double p) {
        if (p < 0.55) return 0.2 + (p / 0.55) * 0.94;
        double u = (p - 0.55) / 0.45;
        return 1.14 - 0.14 * easeOutCubic(u);
    }

    private static double easeOutCubic(double t) {
        double u = 1.0 - t;
        return 1.0 - u * u * u;
    }

    private static double easeInCubic(double t) {
        return t * t * t;
    }

    private static double easeInOutCubic(double t) {
        return t < 0.5 ? 4.0 * t * t * t : 1.0 - Math.pow(-2.0 * t + 2.0, 3.0) / 2.0;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String hex(HudNoticeDock.Kind kind) {
        return switch (kind) {
            case CARD -> "#e8b65a";
            case QUEST -> "#7fd19b";
            case GOAL -> "#f2d16b";
            case WARN -> "#ee8a95";
        };
    }

    private static String rgb(HudNoticeDock.Kind kind) {
        return switch (kind) {
            case CARD -> "232,182,90";
            case QUEST -> "127,209,155";
            case GOAL -> "242,209,107";
            case WARN -> "238,138,149";
        };
    }

    private static String kindLabel(HudNoticeDock.Kind kind) {
        return switch (kind) {
            case CARD -> "知识卡片";
            case QUEST -> "任务完成";
            case GOAL -> "目标完成";
            case WARN -> "奖励提醒";
        };
    }
}
