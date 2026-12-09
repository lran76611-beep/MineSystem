package com.minesystem.world;

import javax.annotation.Nullable;

/**
 * Describes one aspect of the world right now, as a line or two of text.
 *
 * <p>Pull-based, unlike recognizers: recognizers are told about events, providers
 * are asked what is true. That split matters because the two have different shapes
 * — an event happens once at a moment, a fact is true for as long as it is.
 *
 * <p>Guidance for implementers:
 *
 * <ul>
 *   <li>Return null or blank when there is nothing worth saying. The section is
 *       simply omitted, so a provider that only applies sometimes costs nothing;</li>
 *   <li>Write neutral statements, not persona voice — the model turns them into
 *       speech via the persona, and every provider would otherwise have to know the
 *       character;</li>
 *   <li>Be brief. This goes into every system prompt, so a provider that narrates
 *       the whole inventory is paying for it on every single turn;</li>
 *   <li>Do not throw. The registry catches anyway, but a provider that fails
 *       regularly just means its section is permanently missing.</li>
 * </ul>
 */
public interface WorldFactProvider {

    /** Stable id, used in logs and for a {@code priority} ordering tie-break. */
    String id();

    /**
     * Consultation order, ascending. Lower runs first, so fundamentals (time,
     * place) read before derived detail.
     */
    default int priority() {
        return 100;
    }

    /** The current truth as prompt text, or null when there is nothing to add. */
    @Nullable
    String describe(WorldFactContext context);
}
