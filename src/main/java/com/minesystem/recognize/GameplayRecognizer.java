package com.minesystem.recognize;

import javax.annotation.Nullable;

/**
 * Turns a raw gameplay event into a {@link Recognition}.
 *
 * <p>Implementations are registered in {@link RecognitionRegistry} and tried in
 * order for every event the hook layer receives. A recognizer that does not care
 * about a given event returns null and is skipped; that is the normal case, so it
 * should be cheap — check the event's class first and return null immediately.
 *
 * <p>Two rules the registry enforces on callers' behalf: a recognizer must not
 * throw (one is caught and logged so a bad registration cannot break the game),
 * and it must not mutate state — it only describes what happened. Applying a
 * recognition is the registry's job, which keeps side effects in one place.
 */
public interface GameplayRecognizer {

    /** Stable id, used in logs and for overriding a built-in with a custom one. */
    String id();

    /** What happened, or null when this recognizer has nothing to say about it. */
    @Nullable
    Recognition recognize(Object event);
}
