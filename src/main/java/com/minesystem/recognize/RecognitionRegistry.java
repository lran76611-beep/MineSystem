package com.minesystem.recognize;

import com.minesystem.AisysMod;
import com.minesystem.affinity.AffinityEvent;
import com.minesystem.affinity.AffinityPolicy;
import com.minesystem.state.CompanionState;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The list of recognizers, and the one place a recognition is applied.
 *
 * <p>Splitting it this way means every gameplay hook — built-in or third-party —
 * goes through identical bookkeeping: recorded once if it is a {@code first_*}
 * kind, affinity moved within the existing rules, and the event offered to the
 * speech queue that later lets the companion bring it up unprompted.
 *
 * <p>Registration is open. Built-ins are added first, then anything registered by
 * other mods, so a custom recognizer can deliberately take precedence for the same
 * event simply by being consulted — recognizers are asked in order and the first
 * non-null wins.
 */
@OnlyIn(Dist.CLIENT)
public final class RecognitionRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final List<GameplayRecognizer> RECOGNIZERS = new CopyOnWriteArrayList<>();
    private static volatile boolean builtinsLoaded;

    private RecognitionRegistry() {
    }

    /** Registers a recognizer. Later registrations are consulted after earlier ones. */
    public static void register(GameplayRecognizer recognizer) {
        if (recognizer == null || recognizer.id() == null) return;
        for (GameplayRecognizer existing : RECOGNIZERS) {
            if (existing.id().equals(recognizer.id())) {
                LOGGER.warn("[minesystem] recognizer '{}' already registered; ignoring",
                        recognizer.id());
                return;
            }
        }
        RECOGNIZERS.add(recognizer);
    }

    /** Registers a lambda under an explicit id, for callers that have no class. */
    public static void register(String id, java.util.function.Function<Object, Recognition> body) {
        if (id == null || body == null) return;
        register(new GameplayRecognizer() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Recognition recognize(Object event) {
                return body.apply(event);
            }
        });
    }

    /** Loads the built-in recognizers once, on first use. */
    private static void ensureBuiltins() {
        if (builtinsLoaded) return;
        synchronized (RecognitionRegistry.class) {
            if (builtinsLoaded) return;
            builtinsLoaded = true;
            for (GameplayRecognizer recognizer : BuiltinRecognizers.all()) register(recognizer);
            LOGGER.info("[minesystem] recognizers loaded: {}", RECOGNIZERS.size());
        }
    }

    /**
     * Offers an event to every recognizer and applies the first recognition.
     *
     * <p>Never throws: gameplay hooks call this from inside event dispatch, where
     * an exception would be far more disruptive than a missed journal line.
     *
     * @return the recognition that was applied, or null if none matched
     */
    public static Recognition handle(Object event) {
        if (event == null) return null;
        ensureBuiltins();

        Recognition found = null;
        String by = null;
        for (GameplayRecognizer recognizer : ordered()) {
            try {
                Recognition recognition = recognizer.recognize(event);
                if (recognition != null) {
                    found = recognition;
                    by = recognizer.id();
                    break;
                }
            } catch (Throwable t) {
                // A broken recognizer must not break the game, and must not stop the
                // other recognizers from seeing this event.
                LOGGER.warn("[minesystem] recognizer '{}' failed on {}: {}",
                        recognizer.id(), event.getClass().getSimpleName(), t.toString());
            }
        }
        if (found == null) return null;

        try {
            apply(found);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] applying recognition from '{}' failed: {}", by, t.toString());
        }
        return found;
    }

    /** A snapshot, so registering during dispatch cannot disturb this pass. */
    private static List<GameplayRecognizer> ordered() {
        return new ArrayList<>(RECOGNIZERS);
    }

    /**
     * Writes a recognition: journal, affinity, and the queue of things the
     * companion may bring up on her own.
     */
    private static void apply(Recognition recognition) {
        CompanionState state = AisysMod.companion() == null ? null : AisysMod.companion().state();
        applyToState(recognition, state);
    }

    /** Applies authenticated server evidence only to the exact client state captured at receipt. */
    public static void applyRemote(Recognition recognition, CompanionState state) {
        if (recognition != null && state != null) applyToState(recognition, state);
    }

    private static void applyToState(Recognition recognition, CompanionState state) {
        if (recognition == null || state == null) return;

        boolean firstFact = isFirstFact(recognition);
        if (state.journal() != null && recognition.type() != null && !recognition.type().isBlank()) {
            if (firstFact) {
                state.journal().recordOnce(recognition.type(), recognition.subject(), recognition.detail());
            } else {
                state.journal().record(recognition.type(), recognition.subject(), recognition.detail());
            }
        }

        if (("first_craft".equals(recognition.type()) || "first_workstation".equals(recognition.type()))
                && recognition.subject() != null && !recognition.subject().isBlank()) {
            String displayName = advisedItemDisplayName(recognition);
            com.minesystem.affinity.PublishedAdviceEvidence.settleItemCraftOrPlace(
                    state, recognition.subject(), displayName, System.currentTimeMillis());
        }

        if (recognition.affinity() == null || recognition.affinity().isEmpty()) return;
        String eventId = eventIdFor(recognition);
        List<AffinityEvent> events = new ArrayList<>();
        for (Map.Entry<String, Integer> move : recognition.affinity().entrySet()) {
            String affinityEventId = recognition.affinityEventIds().getOrDefault(move.getKey(), eventId);
            events.add(new AffinityEvent(affinityEventId, AffinityPolicy.SOURCE_GAMEPLAY,
                    move.getKey(), move.getValue(), recognition.narration()));
        }
        // Validation happens for every dimension before the first one is changed.
        // Stable ids also let a replay finish a batch that was interrupted after
        // only some dimensions were persisted.
        AffinityPolicy.applyAll(state, events);
    }

    private static String advisedItemDisplayName(Recognition recognition) {
        String narration = recognition.narration();
        if (narration != null && narration.startsWith("第一次合成 ")) {
            String name = narration.substring("第一次合成 ".length()).trim();
            if (!name.isEmpty()) return name;
        }
        String detail = recognition.detail();
        if (detail != null && !detail.isBlank() && !detail.startsWith("equipment_tier_") && !detail.contains(":")) {
            return detail.trim();
        }
        return recognition.subject();
    }

    static boolean isFirstFact(Recognition recognition) {
        return recognition != null && (recognition.once()
                || (recognition.type() != null && recognition.type().startsWith("first_")));
    }

    static String eventIdFor(Recognition recognition) {
        String type = recognition == null || recognition.type() == null ? "" : recognition.type();
        String subject = recognition == null || recognition.subject() == null ? "" : recognition.subject();
        String prefix = "recognition:" + type + ":" + subject;
        return isFirstFact(recognition) ? prefix : prefix + ":" + java.util.UUID.randomUUID();
    }

    /** How many recognizers are registered, including built-ins once loaded. */
    public static int size() {
        ensureBuiltins();
        return RECOGNIZERS.size();
    }

    /** Drops third-party registrations; used by tests and by a full reload. */
    public static void reset() {
        RECOGNIZERS.clear();
        builtinsLoaded = false;
    }
}
