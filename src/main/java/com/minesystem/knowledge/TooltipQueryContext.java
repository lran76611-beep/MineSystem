package com.minesystem.knowledge;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Supplier;

/** Thread-confined, nestable tooltip key overrides; it never changes physical input state. */
public final class TooltipQueryContext {
    private record State(long window, TooltipKeys.Selection keys, State previous) { }

    private static final ThreadLocal<State> ACTIVE = new ThreadLocal<>();

    private TooltipQueryContext() { }

    /** Runs the complete tooltip capture against one immutable key set, restoring nested state afterward. */
    public static <T> T withKeys(long window, TooltipKeys.Selection keys, Supplier<T> action) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(action, "action");
        State previous = ACTIVE.get();
        ACTIVE.set(new State(window, keys, previous));
        try {
            return action.get();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    /** Compatibility helper for callers that only need a simulated Shift state. */
    public static <T> T withShift(long window, boolean shiftDown, Supplier<T> action) {
        TooltipKeys.Selection keys = TooltipKeys.parseNames(shiftDown ? java.util.List.of("shift") : java.util.List.of());
        return withKeys(window, keys, action);
    }

    /** Shift answer for Screen.hasShiftDown(), or empty when no query pass is active. */
    public static Optional<Boolean> screenShiftOverride() {
        State state = ACTIVE.get();
        return state == null ? Optional.empty() : Optional.of(state.keys().shiftDown());
    }

    /** Modifier answer only for the currently captured window and current thread. */
    public static Optional<Boolean> screenModifierOverride(long window, TooltipKeys.Modifier modifier) {
        State state = ACTIVE.get();
        if (state == null || state.window() != window) return Optional.empty();
        return Optional.of(state.keys().modifierDown(Objects.requireNonNull(modifier, "modifier")));
    }

    public static Optional<Boolean> screenShiftOverride(long window) {
        return screenModifierOverride(window, TooltipKeys.Modifier.SHIFT);
    }

    /** Simulated raw key answer for supported keyboard codes, only on the captured window. */
    public static Optional<Boolean> keyDownOverride(long window, int key) {
        State state = ACTIVE.get();
        if (state == null || state.window() != window || !TooltipKeys.isSupportedKeyCode(key)) return Optional.empty();
        return Optional.of(state.keys().contains(key));
    }

    /** The active query's target window, or empty outside a collection pass. */
    public static OptionalLong activeWindow() {
        State state = ACTIVE.get();
        return state == null ? OptionalLong.empty() : OptionalLong.of(state.window());
    }
}
