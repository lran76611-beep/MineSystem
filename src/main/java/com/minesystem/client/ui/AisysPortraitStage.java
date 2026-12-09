package com.minesystem.client.ui;

import com.minesystem.AisysMod;
import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.render.Drawer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Plays the companion's portrait animations: one expression per layer, stacked
 * inside the chat page's portrait frame, played on demand.
 *
 * <p>Each expression is its own layer. Asking for one cross-fades to its layer
 * and starts its clip; the layers are separate elements so switching does not
 * rebuild or restart the animation that is already running — the change is an
 * opacity dissolve between two independently running clips.
 *
 * <p>The clips are one-shots, not idles. A model asked for "a smiling portrait"
 * generally produces a short transition into the expression and then holds it, so
 * cycling that clip would visibly snap back to neutral every time round. A layer
 * therefore plays its clip once and stops on the last frame, which is the
 * expression itself; playing it again replays it. Nothing is shown until
 * something asks for an expression, so no expression is assumed.
 *
 * <p>The art is the <em>persona's</em>, declared by its own {@code persona.json}
 * and found beside it, so a character's expressions and its text live in one
 * folder. Each entry in {@code expressions} names a playable resource inside
 * {@code animationDir}, and {@code loopingExpressions} says which of them cycle:
 *
 * <pre>
 * persona.json
 * animations/            the folder named by animationDir
 *   smile/               a directory of numbered stills
 *     clip.json            steps / duration / width / height
 *     f0000.jpg …
 *   idle/                 same shape; listed in loopingExpressions, so it loops
 *   still.png            or a single image, shown once and held
 * </pre>
 *
 * <p>An entry is a directory (a clip) or a single image (a still). A clip's frame
 * count, length and size come from the {@code clip.json} inside it, written when
 * the frames were exported, so a short directory or a long one cannot silently play
 * at the wrong speed — the two values are read from the same place.
 *
 * <p>Looping is a property of the expression, not a mode on a clip: an idle breath
 * cycles, while a reaction plays once into the expression and holds it, because
 * cycling a transition would visibly snap back to neutral every time round.
 *
 * <p>Nothing here is required for the page to work: with no art present the caller
 * falls back to the persona's still portrait, and then to a placeholder.
 */
@OnlyIn(Dist.CLIENT)
public final class AisysPortraitStage {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Layer element id prefix; the full id is {@code portraitLayer_<expr>}. */
    private static final String LAYER_ID_PREFIX = "portraitLayer_";
    private static final String LAYER_CLASS = "portrait-layer";
    /** Outgoing layer during a cross-fade: held opaque as a backdrop. */
    /** Duration of the smooth Java-driven opacity cross-fade between expressions and idle. */
    static final long FADE_MS = 420;
    private static final double FADE_ALPHA_MIN = 0.004;
    private static final double FADE_ALPHA_MAX = 0.996;
    private static final String LAYERS_ID = "portraitLayers";

    /** Per-clip descriptor written next to the stills by {@code comfyui.py frames}. */
    private static final String CLIP_JSON = "clip.json";

    /** First still, used to tell whether a clip directory actually has frames in it. */
    private static final String FIRST_FRAME = "f0000.jpg";

    /**
     * Currently shown expression, per document, so a repeat call is a no-op.
     *
     * <p>Keyed weakly: AUI builds a fresh document every time a screen is opened
     * and disposes the old one, so a strong key would pin every document the
     * player has ever opened for the rest of the session.
     */
    private static final Map<Document, String> SHOWING =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The player behind each canvas, so {@link #tick} can advance it. Keyed by the
     * canvas element, which dies with its document.
     */
    private static final Map<Element, PortraitTexture> CLIPS =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * When each still-fading outgoing layer may be hidden. It has to stay opaque
     * until the incoming layer has finished fading in, otherwise the light frame
     * shows through partway. Removing the class is a plain class toggle, so this is
     * the only state needed.
     */
    private static final Map<Element, Long> FADE_DONE =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Layers whose fade-in was suppressed for one frame and whose inline
     * {@code transition: none} must now be cleared.
     *
     * <p>Suppressing the fade cannot be done with a class. AUI picks the transition
     * to run from the target style, but falls back to the start style when the
     * target says {@code none} — so a class that sets {@code transition: none} still
     * animates, because the incoming layer's start style carries the normal
     * transition. An inline style wins that comparison outright, and is removed on
     * the next frame, by which point the layer is already opaque and nothing
     * animates.
     */
    private static final java.util.Set<Element> PENDING_INSTANT =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /**
     * Active Java-driven cross-fade per document.
     *
     * <p>AUI's inline style commits update the inline style map before style invalidation, so CSS
     * {@code transition: opacity} cannot start from inline opacity writes, and a layer initialized
     * at {@code opacity: 1} (such as {@code idle}) has no {@code FilterPushNode} in the paint list
     * until {@link Drawer#REORDER} rebuilds it. Stepping opacity explicitly from the frame clock
     * with {@code REORDER} on fade start/finish guarantees smooth dissolves on both expression
     * switches and return-to-idle while keeping zero offscreen FBO overhead at rest.
     */
    private static final Map<Document, Crossfade> CROSSFADES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class Crossfade {
        final Element incoming;
        final Element outgoing;
        final long startedAt;
        final long durationMs;
        final double startAlpha;

        Crossfade(Element incoming, Element outgoing, long startedAt, long durationMs, double startAlpha) {
            this.incoming = incoming;
            this.outgoing = outgoing;
            this.startedAt = startedAt;
            this.durationMs = Math.max(1L, durationMs);
            this.startAlpha = Math.max(FADE_ALPHA_MIN, Math.min(FADE_ALPHA_MAX, startAlpha));
        }

        double alphaAt(long now) {
            long elapsed = Math.max(0L, now - startedAt);
            if (elapsed >= durationMs) return 1.0;
            double t = elapsed / (double) durationMs;
            double eased = t * t * (3.0 - 2.0 * t);
            return startAlpha + (1.0 - startAlpha) * eased;
        }
    }

    /**
     * The resting expression per document, resolved at install.
     *
     * <p>An expression clip is a one-shot: it plays into the expression and holds its last
     * frame. Holding is right while the pose is being read, but ending there is not — the
     * character would stay frozen in whatever was last felt instead of settling back to
     * neutral. So a one-shot other than the resting pose is returned from as soon as it has
     * finished playing, and this is what it returns to.
     */
    private static final Map<Document, String> RESTING =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The art's width / height per document, from the resting clip's own frame size.
     *
     * <p>The texture is drawn stretched into its box, so the box has to carry the art's aspect. The
     * frame used to be a fixed share of the row (32%) at whatever height the window gave it, and the
     * art was stretched to that - correct only at the one window shape where the two happened to agree.
     */
    private static final Map<Document, Double> ASPECT =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** The frame's width share of the row is kept between these, whatever the art's aspect. */
    static final double FRAME_MIN_SHARE = 0.20;
    static final double FRAME_MAX_SHARE = 0.42;

    /**
     * Auto-play state per document while the demo is enabled; see {@link #tick}.
     */
    private static final Map<Document, Demo> DEMO =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Gap after a clip finishes before the demo moves on. Zero by default: the
     * point of the demo is to watch the clips and the fades run continuously, and
     * a one-shot already ends by holding its expression, so an extra pause just
     * looks like a stall.
     */
    private static final long DEMO_PAUSE_MS = 0;

    /** Mutable per-document cursor for the auto-play demo. */
    private static final class Demo {
        int index;
        long nextAt;
    }

    private AisysPortraitStage() {
    }

    /** True when an animated portrait is configured and its assets are present. */
    public static boolean available() {
        return plan().isEmpty() == false;
    }

    /** True when the active persona has playable animation art for the frame. */
    public static boolean hasArt() {
        return available();
    }

    /** Public designation only: never expose a locked real name in the art footer. */
    public static void updateName(Document document) {
        setName(document, activePersona());
    }

    static void setName(Document document, Persona persona) {
        if (document == null || document.isDisposed()) return;
        Element footer = document.getElementById("portraitName");
        if (footer == null) return;
        String name = persona == null ? "" : persona.codename;
        if (name == null || name.isBlank()) name = persona == null ? "" : persona.name;
        footer.setTextContent(name == null ? "" : name);
        footer.setInlineStyleProperty("display", name == null || name.isBlank() ? "none" : "block");
        AuiDom.touch(footer);
    }

    /**
     * Builds the layers. Safe to call on every screen init; an existing stage is
     * left alone. Nothing is shown: expressions are played on request, so the
     * frame keeps its placeholder until something asks for one.
     */
    public static void install(Document document) {
        if (document == null || document.isDisposed()) return;
        Persona persona = activePersona();
        if (persona == null) return;

        Element portrait = AisysChatUi.byId(document, AisysChatUi.PORTRAIT_ID);
        if (portrait == null) return;

        // Resolve every expression and build its art before touching the frame.
        // Building first keeps the failure case clean: with the assets all missing
        // the frame is left exactly as it was (placeholder silhouette and all),
        // instead of being marked has-art — which hides the placeholder — and then
        // showing nothing.
        List<String> names = new ArrayList<>();
        List<Element> arts = new ArrayList<>();
        for (Map.Entry<String, ArtSpec> entry : plan().entrySet()) {
            String name = entry.getKey();
            if (AisysChatUi.byId(document, LAYER_ID_PREFIX + name) != null) {
                continue;   // already built by an earlier install
            }
            Element art = createArtElement(document, persona, entry.getValue());
            if (art == null) continue;
            names.add(name);
            arts.add(art);
        }
        // Nothing to show yet: the frame is deliberately left in its placeholder
        // state. Marking it has-art now would hide the placeholder with no layer
        // visible to replace it, leaving an empty box until something is played, so
        // that class is added by play() instead.
        if (names.isEmpty()) return;

        Element existingLayers = AisysChatUi.byId(document, LAYERS_ID);
        final Element layers;
        if (existingLayers == null) {
            final Element created = AuiDom.create(document, "div", "portrait-layers");
            created.setAttribute("id", LAYERS_ID);
            Document.runWithContext(document, () -> portrait.appendChild(created));
            AuiDom.inserted(created);
            layers = created;
        } else {
            layers = existingLayers;
        }

        // One layer per expression, all built up front. Creating them lazily would
        // make the first switch stutter, and the layers themselves are cheap; only
        // a GIF-backed layer costs real memory.
        for (int i = 0; i < names.size(); i++) {
            final Element layer = AuiDom.create(document, "div", LAYER_CLASS);
            layer.setAttribute("id", LAYER_ID_PREFIX + names.get(i));
            hideLayer(layer);
            final Element art = arts.get(i);
            Document.runWithContext(document, () -> {
                layer.appendChild(art);
                layers.appendChild(layer);
            });
            AuiDom.inserted(layer);
        }

        // Show the resting state so the portrait is alive rather than blank. This
        // is the pose the character holds by default — a breathing idle that loops —
        // not an emotional reaction; reactions are played on top of it later via
        // play(). The persona names it, falling back to whatever built, so a persona
        // that declares nothing still shows a face.
        String resting = persona.restingExpression();
        if (resting == null || !names.contains(resting)) {
            resting = names.isEmpty() ? null : names.get(0);
        }
        ArtSpec shape = resting == null ? null : plan().get(resting);
        if (shape == null && !names.isEmpty()) shape = plan().get(names.get(0));
        if (shape != null && shape.width() > 0 && shape.height() > 0)
            ASPECT.put(document, shape.width() / (double) shape.height());
        if (resting != null) {
            // Remembered so a one-shot expression can return to it: an expression clip
            // holds its last frame, and ending there would leave the character frozen in
            // whatever was last felt.
            RESTING.put(document, resting);
            play(document, resting);
        }

        // Optional auto-play: cycle every expression so a human can check the clips
        // and the cross-fade. Off unless the persona asks for it, so it is one line
        // to disable without rebuilding, and it never becomes shipped behaviour.
        // Expressions are taken in declared order, but the resting pose is left for
        // last so the loop always settles back on the idle.
        if (persona.demoExpressions) {
            List<String> order = new ArrayList<>(names);
            if (resting != null && order.remove(resting)) order.add(resting);
            Demo demo = new Demo();
            demo.index = 0;
            demo.nextAt = System.currentTimeMillis() + demoHold(order.get(0));
            DEMO.put(document, demo);
            play(document, order.get(0));
        }
    }

    /**
     * Advances every portrait: draws the current frame of each playing clip and
     * keeps its decoder ahead of the playhead. Called once per rendered frame from
     * the screen, so the animation is paced by the render clock rather than the
     * 20 Hz logic tick.
     *
     * <p>It also runs the optional demo. Off unless the manifest asks for it, so the
     * demo is one line to disable and never becomes shipped behaviour.
     */
    public static void tick(Document document) {
        tick(document, System.currentTimeMillis());
    }

    /** Clock-injectable frame tick for deterministic cross-fade and idle-return tests. */
    static void tick(Document document, long now) {
        if (document == null || document.isDisposed()) return;

        Element layers = AisysChatUi.byId(document, LAYERS_ID);
        try (Document.ContextScope ignored = Document.withContext(document)) {
            fitArt(document, layers);
            advanceCrossfade(document, layers, now);
            retireLegacyFades(document, layers, now);
        }
        if (layers != null) {
            for (Element layer : layers.getChildren()) {
                // Pump while visible, so the outgoing layer keeps animating through the
                // fade instead of freezing the moment it stops being the top one.
                if (!isPumped(layer)) continue;
                Element art = layer.getFirstElementChild();
                PortraitTexture clip = art == null ? null : CLIPS.get(art);
                if (clip == null) continue;
                // Uploads the current frame if it has decoded; otherwise the previous
                // one stays up for another frame, which is invisible at these rates.
                clip.pump(now);
            }
        }

        // Return a finished one-shot expression to the resting pose. Without this the clip
        // simply held its last frame, so the character stayed frozen in the last expression
        // instead of settling back to neutral. No pause is added: the clip's own last frame
        // is already a held pose, so waiting after it reads as the animation having stalled.
        String resting = RESTING.get(document);
        if (resting != null) {
            String showing = SHOWING.get(document);
            if (showing != null && !showing.equals(resting)) {
                Element top = AisysChatUi.byId(document, LAYER_ID_PREFIX + showing);
                Element art = top == null ? null : top.getFirstElementChild();
                PortraitTexture clip = art == null ? null : CLIPS.get(art);
                if (clip != null && clip.hasFinished(now)) {
                    play(document, resting, now);
                }
            }
        }

        Demo demo = DEMO.get(document);
        if (demo == null) return;
        List<String> order = demoOrder(document);
        if (order.size() < 2) return;
        if (now < demo.nextAt) return;

        demo.index = (demo.index + 1) % order.size();
        String next = order.get(demo.index);
        play(document, next, now);
        demo.nextAt = now + demoHold(next);
    }

    private static void advanceCrossfade(Document document, Element layers, long now) {
        Crossfade fade = CROSSFADES.get(document);
        if (fade == null) return;
        if (fade.incoming == null || fade.incoming.document != document || document.isDisposed()) {
            CROSSFADES.remove(document);
            return;
        }
        double alpha = AuiMotion.isReduced(document) ? 1.0 : fade.alphaAt(now);
        if (alpha >= 1.0 - 1e-6) {
            CROSSFADES.remove(document);
            showLayerOpaque(fade.incoming);
            if (fade.outgoing != null && fade.outgoing != fade.incoming && fade.outgoing.document == document) {
                hideLayer(fade.outgoing);
                FADE_DONE.remove(fade.outgoing);
            }
            markLayersReordered(document, layers, fade.incoming, fade.outgoing);
            return;
        }
        double clamped = Math.max(FADE_ALPHA_MIN, Math.min(FADE_ALPHA_MAX, alpha));
        String formatted = formatAlpha(clamped);
        if (!formatted.equals(fade.incoming.getInlineStylePropertyValue("opacity"))) {
            fade.incoming.setInlineStyleProperty("opacity", formatted);
            clearFilterCache(fade.incoming);
            document.markDirty(fade.incoming, Drawer.REPAINT);
        }
    }

    private static void retireLegacyFades(Document document, Element layers, long now) {
        if (!PENDING_INSTANT.isEmpty()) {
            List<Element> clear = new ArrayList<>();
            synchronized (PENDING_INSTANT) {
                for (Element layer : PENDING_INSTANT) {
                    if (layer != null && layer.document == document) clear.add(layer);
                }
            }
            for (Element layer : clear) {
                PENDING_INSTANT.remove(layer);
                if (layer.document == null || layer.document.isDisposed()) continue;
                layer.removeInlineStyleProperty("transition");
                AuiDom.touch(layer);
            }
        }
        if (CROSSFADES.containsKey(document) || FADE_DONE.isEmpty()) return;
        List<Element> expired = new ArrayList<>();
        synchronized (FADE_DONE) {
            var it = FADE_DONE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Element, Long> entry = it.next();
                Element layer = entry.getKey();
                if (layer == null || layer.document != document) continue;
                if (now < entry.getValue()) continue;
                it.remove();
                expired.add(layer);
            }
        }
        if (expired.isEmpty()) return;
        String activeId = SHOWING.get(document);
        String activeElementId = activeId == null ? null : LAYER_ID_PREFIX + activeId;
        for (Element layer : expired) {
            if (layer.document == null || layer.document.isDisposed()) continue;
            if (activeElementId != null && activeElementId.equals(layer.id)) continue;
            hideLayer(layer);
            markLayersReordered(document, layers, layer);
        }
    }

    /**
     * The largest box of {@code aspect} (width / height) that fits a {@code width} x {@code height} slot,
     * centred: {left, top, width, height}.
     */
    static double[] fitBox(double width, double height, double aspect) {
        if (!(width > 0) || !(height > 0) || !(aspect > 0) || !Double.isFinite(aspect))
            return new double[]{0, 0, Math.max(0, width), Math.max(0, height)};
        double w = width, h = width / aspect;
        if (h > height) {
            h = height;
            w = height * aspect;
        }
        return new double[]{(width - w) / 2.0, (height - h) / 2.0, w, h};
    }

    /** The frame width the art wants at this slot height, held to the row share limits. */
    static double frameWidth(double slotHeight, double chrome, double rowWidth, double aspect) {
        double wanted = slotHeight * aspect + chrome;
        return Math.max(rowWidth * FRAME_MIN_SHARE, Math.min(rowWidth * FRAME_MAX_SHARE, wanted));
    }

    /**
     * Keeps the art in its own proportions. The frame is widened or narrowed to suit the art at the
     * height the window gives it (within {@link #FRAME_MIN_SHARE}..{@link #FRAME_MAX_SHARE} of the row),
     * and the layers are then fitted, centred, into whatever slot remains - so at the limits the art is
     * letterboxed on the page rather than stretched. Runs per frame; writes only on a change.
     */
    private static void fitArt(Document document, Element layers) {
        Double aspect = ASPECT.get(document);
        if (aspect == null || layers == null) return;
        Element.DOMRect slot = layers.getBoundingClientRect();
        if (slot == null || !(slot.width > 0) || !(slot.height > 0)) return;

        Element portrait = AisysChatUi.byId(document, AisysChatUi.PORTRAIT_ID);
        Element row = portrait == null ? null : portrait.parentElement;
        if (row != null) {
            Element.DOMRect frame = portrait.getBoundingClientRect(), rowBox = row.getBoundingClientRect();
            if (frame != null && rowBox != null && rowBox.width > 0 && frame.width > 0) {
                double chrome = Math.max(0, frame.width - slot.width);
                double target = Math.round(frameWidth(slot.height, chrome, rowBox.width, aspect));
                if (Math.abs(target - frame.width) > 1.0) {
                    String value = "0 0 " + (long) target + "px";
                    if (!value.equals(portrait.getInlineStylePropertyValue("flex"))) {
                        portrait.setInlineStyleProperty("flex", value);
                        AuiDom.touch(portrait);
                    }
                }
            }
        }

        double[] box = fitBox(slot.width, slot.height, aspect);
        String[] values = {px(box[0]), px(box[1]), px(box[2]), px(box[3])};
        String[] properties = {"left", "top", "width", "height"};
        for (Element layer : layers.getChildren()) {
            boolean changed = false;
            for (int i = 0; i < 4; i++) {
                if (values[i].equals(layer.getInlineStylePropertyValue(properties[i]))) continue;
                layer.setInlineStyleProperty(properties[i], values[i]);
                changed = true;
            }
            if (changed) AuiDom.touch(layer);
        }
    }

    private static String px(double value) {
        return String.format(java.util.Locale.ROOT, "%.1fpx", value);
    }

    /** How long to leave one expression up: its clip plus a readable pause. */
    private static long demoHold(String expression) {
        ArtSpec spec = plan().get(expression);
        return (spec == null ? 2000 : spec.durationMs()) + DEMO_PAUSE_MS;
    }

    /** The demo's expression order for a document, read from the built layers. */
    private static List<String> demoOrder(Document document) {
        Element layers = AisysChatUi.byId(document, LAYERS_ID);
        List<String> order = new ArrayList<>();
        if (layers == null) return order;
        for (Element layer : layers.getChildren()) {
            String id = layer.id;
            if (id != null && id.startsWith(LAYER_ID_PREFIX)) {
                order.add(id.substring(LAYER_ID_PREFIX.length()));
            }
        }
        return order;
    }

    /** Parses a CSS time such as {@code 2000ms} or {@code 2s} into milliseconds. */
    private static long parseMillis(String value, long fallback) {
        if (value == null || value.isBlank()) return fallback;
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        try {
            if (trimmed.endsWith("ms")) return (long) Double.parseDouble(trimmed.substring(0, trimmed.length() - 2));
            if (trimmed.endsWith("s")) return (long) (Double.parseDouble(trimmed.substring(0, trimmed.length() - 1)) * 1000);
            return (long) Double.parseDouble(trimmed);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Plays an expression: cross-fades to its layer and runs its clip from the
     * start.
     *
     * <p>This is an action, not an idempotent setter: calling it again for the
     * expression already showing replays it. Call it when a play is wanted, not
     * every frame.
     *
     * <p>An unknown name is logged and otherwise ignored. The name comes from the model,
     * not the manifest, and it sometimes writes one that is not configured (a habitual
     * {@code neutral}); an unexplained no-op is then hard to tell from a portrait that
     * simply did not change. A log line is enough — substituting another expression would
     * make a mismatched name look like it worked.
     *
     * <p>Restarting needs one framework call. AUI keys an animation's start time by
     * name for as long as the element still declares it, so re-assigning the same
     * animation is a no-op and a finished one-shot would stay spent.
     * {@code Animation.stop} drops that state, and the framework's per-frame
     * animation pass then registers it again with a fresh start time, so the clip
     * runs from its first frame.
     */
    public static void play(Document document, String expression) {
        play(document, expression, System.currentTimeMillis());
    }

    /** Clock-injectable expression switch for deterministic cross-fade tests. */
    static void play(Document document, String expression, long now) {
        if (document == null || document.isDisposed() || expression == null) return;

        Element layer = AisysChatUi.byId(document, LAYER_ID_PREFIX + expression);
        if (layer == null) {
            LOGGER.debug("[minesystem] portrait has no expression '{}'; configured: {}",
                    expression, configuredNames(document));
            return;
        }

        try (Document.ContextScope ignored = Document.withContext(document)) {
            // First play: swap the frame out of its placeholder state. Reusing the
            // static-portrait class gives the frame the plain surround and hides the
            // silhouette, which is only correct now that there is a layer to show.
            Element portrait = AisysChatUi.byId(document, AisysChatUi.PORTRAIT_ID);
            if (portrait != null) portrait.getClassList().add("has-art");

            Element layers = AisysChatUi.byId(document, LAYERS_ID);
            String previous = SHOWING.get(document);
            boolean switched = !expression.equals(previous);
            if (switched) {
                Element outgoing = previous == null ? null
                        : AisysChatUi.byId(document, LAYER_ID_PREFIX + previous);
                Crossfade prior = CROSSFADES.remove(document);
                double startAlpha = FADE_ALPHA_MIN;
                long fadeDuration = FADE_MS;
                if (prior != null) {
                    if (prior.outgoing == layer && prior.incoming == outgoing) {
                        // Mid-fade reversal back to the still-opaque backdrop: continue smoothly
                        // from its visible share (1 - incomingAlpha) with zero pixel jump.
                        double priorAlpha = prior.alphaAt(now);
                        startAlpha = Math.max(FADE_ALPHA_MIN, Math.min(FADE_ALPHA_MAX, 1.0 - priorAlpha));
                        fadeDuration = Math.max(1L, Math.round(FADE_MS * (1.0 - startAlpha)));
                    } else if (prior.outgoing != null && prior.outgoing != layer && prior.outgoing != outgoing) {
                        hideLayer(prior.outgoing);
                        FADE_DONE.remove(prior.outgoing);
                    }
                    if (prior.incoming != null && prior.incoming != layer && prior.incoming != outgoing) {
                        hideLayer(prior.incoming);
                        FADE_DONE.remove(prior.incoming);
                    }
                }
                FADE_DONE.remove(layer);
                if (outgoing != null) FADE_DONE.remove(outgoing);
                if (layers != null) {
                    for (Element sibling : layers.getChildren()) {
                        if (sibling == layer || sibling == outgoing) continue;
                        if (isPumped(sibling) || !"none".equalsIgnoreCase(sibling.getInlineStylePropertyValue("display"))) {
                            hideLayer(sibling);
                            FADE_DONE.remove(sibling);
                        }
                    }
                }

                if (outgoing == null || AuiMotion.isReduced(document)) {
                    if (outgoing != null) hideLayer(outgoing);
                    showLayerOpaque(layer);
                } else {
                    // Hold the outgoing layer opaque underneath so the incoming layer dissolves
                    // over solid art instead of flashing the frame background through at midpoint.
                    holdLayerBackdrop(outgoing);
                    layer.setInlineStyleProperty("transition", "none");
                    layer.setInlineStyleProperty("display", "block");
                    layer.setInlineStyleProperty("z-index", "2");
                    layer.setInlineStyleProperty("opacity", formatAlpha(startAlpha));
                    clearFilterCache(layer);
                    CROSSFADES.put(document, new Crossfade(layer, outgoing, now, fadeDuration, startAlpha));
                    FADE_DONE.put(outgoing, now + fadeDuration);
                }
                SHOWING.put(document, expression);
                fitArt(document, layers);
                markLayersReordered(document, layers, layer, outgoing);
            } else {
                FADE_DONE.remove(layer);
            }
        }

        // play() means "run it from the start", so the clip is always reset,
        // including when this is the expression already showing (a replay).
        Element art = layer.getFirstElementChild();
        PortraitTexture clip = art == null ? null : CLIPS.get(art);
        if (clip != null) clip.restart(now);
    }

    /**
     * Hides the portrait art, so the frame falls back to its placeholder.
     */
    public static void hide(Document document) {
        if (document == null || document.isDisposed()) return;
        CROSSFADES.remove(document);
        synchronized (FADE_DONE) {
            FADE_DONE.keySet().removeIf(layer -> layer != null && layer.document == document);
        }
        try (Document.ContextScope ignored = Document.withContext(document)) {
            Element layers = AisysChatUi.byId(document, LAYERS_ID);
            if (layers == null) return;
            for (Element layer : layers.getChildren()) {
                hideLayer(layer);
            }
            markLayersReordered(document, layers);
            // has-art hides the placeholder and tightens the padding, so it has to come
            // off for the frame to look untouched again.
            Element portrait = AisysChatUi.byId(document, AisysChatUi.PORTRAIT_ID);
            if (portrait != null) portrait.getClassList().remove("has-art");
            SHOWING.remove(document);
        }
    }

    private static void showLayerOpaque(Element layer) {
        if (layer == null) return;
        layer.setInlineStyleProperty("transition", "none");
        layer.setInlineStyleProperty("display", "block");
        layer.setInlineStyleProperty("z-index", "2");
        layer.setInlineStyleProperty("opacity", "1");
        clearFilterCache(layer);
    }

    private static void holdLayerBackdrop(Element layer) {
        if (layer == null) return;
        layer.setInlineStyleProperty("transition", "none");
        layer.setInlineStyleProperty("display", "block");
        layer.setInlineStyleProperty("z-index", "1");
        layer.setInlineStyleProperty("opacity", "1");
        clearFilterCache(layer);
    }

    private static void hideLayer(Element layer) {
        if (layer == null) return;
        layer.setInlineStyleProperty("transition", "none");
        layer.setInlineStyleProperty("display", "none");
        layer.setInlineStyleProperty("z-index", "1");
        layer.setInlineStyleProperty("opacity", "0");
        clearFilterCache(layer);
    }

    private static void clearFilterCache(Element layer) {
        if (layer == null) return;
        try {
            var renderer = layer.getRenderer();
            if (renderer != null && renderer.filter != null) renderer.filter.clear();
        } catch (Throwable ignored) {
        }
    }

    private static void markLayersReordered(Document document, Element layers, Element... touched) {
        if (document == null || document.isDisposed()) return;
        int flags = Drawer.RELAYOUT | Drawer.REORDER | Drawer.REPAINT;
        if (layers != null) document.markDirty(layers, flags);
        if (touched != null) {
            for (Element el : touched) {
                if (el != null && el.document == document) document.markDirty(el, flags);
            }
        }
    }

    private static String formatAlpha(double alpha) {
        return String.format(Locale.ROOT, "%.3f", alpha);
    }

    /**
     * True while a layer is visible and at least partly opaque, which is what the frame loop pumps.
     */
    private static boolean isPumped(Element layer) {
        if (layer == null) return false;
        if ("none".equalsIgnoreCase(layer.getInlineStylePropertyValue("display"))) return false;
        String value = layer.getInlineStylePropertyValue("opacity");
        return value != null && !value.isBlank() && !"0".equals(value.trim());
    }


    /** Stops this document's players and removes art without changing the reserved column. */
    public static void uninstall(Document document) {
        if (document == null) return;
        SHOWING.remove(document);
        CROSSFADES.remove(document);
        DEMO.remove(document);
        RESTING.remove(document);
        ASPECT.remove(document);
        synchronized (CLIPS) {
            var entries = CLIPS.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (entry.getKey().document != document) continue;
                entry.getValue().close();
                entries.remove();
            }
        }
        synchronized (FADE_DONE) {
            FADE_DONE.keySet().removeIf(layer -> layer.document == document);
        }
        synchronized (PENDING_INSTANT) {
            PENDING_INSTANT.removeIf(layer -> layer.document == document);
        }
        if (document.isDisposed()) return;
        Element portrait = AisysChatUi.byId(document, AisysChatUi.PORTRAIT_ID);
        if (portrait == null) return;
        for (Element child : new ArrayList<>(portrait.getChildren())) {
            if (!LAYERS_ID.equals(child.id) && !child.getClassList().contains("portrait-art")) continue;
            Document.runWithContext(document, () -> portrait.removeChild(child));
        }
        portrait.getClassList().remove("has-art");
        // Explicit styles avoid depending on cached class recomputation in AUI.
        for (String id : new String[]{"portraitFigure", "portraitEmpty"}) {
            Element placeholder = AisysChatUi.byId(document, id);
            if (placeholder != null) {
                placeholder.setInlineStyleProperty("display", "none");
                AuiDom.touch(placeholder);
            }
        }
        AuiDom.inserted(portrait);
    }

    /** A resize or screen exit owns the same cleanup as the diagnostic switch. */
    public static void forget(Document document) {
        uninstall(document);
    }

    // ---- asset plumbing ----------------------------------------------------

    /**
     * One expression's resolved clip. Built from the persona's own declaration plus
     * the {@code clip.json} that sits with the frames, written when they were
     * exported — so the frame count, length and size cannot disagree with the
     * stills on disk, which is the failure mode that matters: a wrong frame count
     * plays the wrong pictures.
     */
    private record ArtSpec(String dir, int steps, long durationMs, int width, int height, boolean loop) {
    }

    /**
     * The persona the portrait currently belongs to.
     *
     * <p>Read through the bound state rather than cached, because the player can
     * switch personas mid-session; the stage is rebuilt with each new chat page, so
     * asking again costs one map lookup per screen.
     */
    @Nullable
    private static Persona activePersona() {
        try {
            var context = AisysMod.companion();
            var state = context == null ? null : context.state();
            return PersonaRegistry.get(state == null ? null : state.personaId());
        } catch (Throwable t) {
            return null;   // no world yet: the frame keeps its placeholder
        }
    }

    /**
     * Every expression of the active persona that has playable art, in declared
     * order.
     *
     * <p>Cached because it is read several times per page — on open, and once per
     * demo frame — and each resolution touches the filesystem. Keyed by persona id
     * and folder, so switching personas rebuilds it.
     */
    private static synchronized Map<String, ArtSpec> plan() {
        Persona persona = activePersona();
        if (persona == null) return Collections.emptyMap();
        String key = persona.id + "@" + persona.homeDir;
        if (key.equals(planKey)) return planCache == null ? Collections.emptyMap() : planCache;

        Map<String, ArtSpec> resolved = new LinkedHashMap<>();
        if (persona.expressions != null && persona.home() != null) {
            for (Map.Entry<String, String> entry : persona.expressions.entrySet()) {
                ArtSpec spec = spec(persona, entry.getKey(), entry.getValue());
                if (spec != null) resolved.put(entry.getKey(), spec);
            }
        }
        planKey = key;
        planCache = resolved;
        return resolved;
    }

    /**
     * Resolves one expression to its clip. The persona's entry names a directory
     * inside {@code animationDir}; a directory holding {@code clip.json} and a first
     * frame becomes a clip, and a single image file becomes a one-frame still.
     *
     * <p>Returns null when anything is missing, so one bad expression is skipped
     * rather than taking the portrait down with it.
     */
    @Nullable
    private static ArtSpec spec(Persona persona, String name, String entry) {
        if (entry == null || entry.isBlank()) return null;
        Path home = persona.home();
        if (home == null) return null;

        String animationDir = persona.animationDir == null || persona.animationDir.isBlank()
                ? "animations" : persona.animationDir;
        Path base = home.resolve(animationDir).resolve(entry.replace('\\', '/'));

        if (Files.isRegularFile(base.resolve(CLIP_JSON))) {
            if (!Files.isRegularFile(base.resolve(FIRST_FRAME))) return null;
            JsonObject clip = readJson(base.resolve(CLIP_JSON));
            if (clip == null) return null;
            int steps = intOr(clip, "steps", 0);
            int width = intOr(clip, "width", 0);
            int height = intOr(clip, "height", 0);
            if (steps <= 0 || width <= 0 || height <= 0) return null;
            long duration = parseMillis(str(clip, "duration", ""), 2000);
            return new ArtSpec(entry, steps, duration, width, height, persona.loops(name));
        }

        // A single image is a still: one frame, held for effectively ever, with a
        // duration long enough that it never returns anywhere. Its size is read from
        // the file because the element needs the intrinsic aspect to lay out.
        if (Files.isRegularFile(base)) {
            int[] size = imageSize(base);
            if (size == null) return null;
            return new ArtSpec(entry, 1, 3_600_000L, size[0], size[1], true);
        }
        return null;
    }

    /** Width and height of an image file, or null when it cannot be read. */
    @Nullable
    private static int[] imageSize(Path file) {
        try (InputStream stream = Files.newInputStream(file)) {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(stream);
            if (image == null) return null;
            return new int[]{image.getWidth(), image.getHeight()};
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * One texture per expression, sized to the clip's own frame size.
     *
     * <p>The frame size is a decode-cost decision, not a texture-limit decision, so
     * the art can be authored at a resolution that survives being enlarged; CSS
     * lays the element out into the frame and the GPU does the downscale in one
     * textured draw.
     */
    private static Element createArtElement(Document document, Persona persona, ArtSpec spec) {
        // <texture> draws a texture the framework manages, addressed by resource
        // location and sized by CSS. Unlike a canvas it has no per-frame pixel loop,
        // so the frame size is limited by decode cost rather than CPU copy cost.
        Element element = AuiDom.create(document, "texture", "portrait-art");
        // The key carries the persona too: two characters can both have an "idle", and a
        // bare expression name would make the second registration collide with the first.
        PortraitTexture clip = PortraitTexture.create(persona.id + "/" + spec.dir(),
                index -> frameStream(spec, index), spec.steps(), spec.durationMs(),
                spec.loop(), spec.width(), spec.height());
        if (clip == null) return null;   // unusable clip: skip this expression only
        element.setAttribute("src", clip.src());
        // blur="true" makes the element draw the texture with linear sampling. This
        // is not cosmetic: the draw binds its own sampler state by resource
        // location, so the filter set when uploading is ignored at draw time, and
        // the default here is nearest-neighbour. At anything other than an exact
        // 1:1 scale, nearest sampling makes the line art break up and crawl as the
        // clip plays, which is what the tearing was.
        element.setAttribute("blur", "true");
        CLIPS.put(element, clip);
        return element;
    }

    /**
     * Opens one frame of a resolved clip, or null when it is not there.
     *
     * <p>A multi-frame clip is a directory of numbered stills; a single-frame clip
     * is the image file itself, which is how a persona that ships only a still gets
     * an expression at no extra cost.
     */
    @Nullable
    private static InputStream frameStream(ArtSpec spec, int index) {
        try {
            Path home = personaHome();
            if (home == null) return null;
            Path base = home.resolve(spec.dir());
            if (spec.steps() <= 1 && Files.isRegularFile(base)) return Files.newInputStream(base);
            Path frame = base.resolve(String.format("f%04d.jpg", index));
            return Files.isRegularFile(frame) ? Files.newInputStream(frame) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The active persona's animation folder, or null when there is none. */
    @Nullable
    private static Path personaHome() {
        Persona persona = activePersona();
        Path home = persona == null ? null : persona.home();
        if (home == null) return null;
        String dir = persona.animationDir == null || persona.animationDir.isBlank()
                ? "animations" : persona.animationDir;
        return home.resolve(dir);
    }

    /** Reads a small json object from a file, or null if absent/unreadable. */
    @Nullable
    private static JsonObject readJson(Path file) {
        try (InputStream stream = Files.newInputStream(file)) {
            return JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static String planKey;
    private static Map<String, ArtSpec> planCache;

    /** Drops the resolved plan; for a test, or after the persona folder is rewritten. */
    public static synchronized void invalidatePlan() {
        planKey = null;
        planCache = null;
    }

    private static int intOr(JsonObject object, String key, int fallback) {
        try {
            return object.has(key) ? object.get(key).getAsInt() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String str(JsonObject object, String key, String fallback) {
        try {
            return object.has(key) ? object.get(key).getAsString() : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** The layers this document built, read off the DOM. For the unknown-name log only. */
    private static String configuredNames(Document document) {
        List<String> names = new ArrayList<>();
        Element messages = document == null ? null : document.body;
        if (messages == null) return "(none)";
        collectLayerNames(messages, names);
        return names.isEmpty() ? "(none)" : String.join(", ", names);
    }

    private static void collectLayerNames(Element element, List<String> names) {
        if (element == null) return;
        String id = element.getAttribute("id");
        if (id != null && id.startsWith(LAYER_ID_PREFIX)) {
            names.add(id.substring(LAYER_ID_PREFIX.length()));
        }
        for (Element child : element.getChildren()) collectLayerNames(child, names);
    }
}
