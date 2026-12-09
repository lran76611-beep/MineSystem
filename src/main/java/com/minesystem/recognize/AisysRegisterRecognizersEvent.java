package com.minesystem.recognize;

import net.minecraftforge.eventbus.api.Event;

/**
 * Fired so other mods can register their own {@link GameplayRecognizer}s.
 *
 * <p>Posted on the Forge event bus. Registering is the only thing a listener
 * should do — the recognizers themselves are only consulted on the client, where
 * the companion lives.
 *
 * <pre>
 * &#64;SubscribeEvent
 * public static void onRegister(AisysRegisterRecognizersEvent event) {
 *     event.register(new MyRecognizer());
 * }
 * </pre>
 */
public class AisysRegisterRecognizersEvent extends Event {

    private final java.util.List<GameplayRecognizer> pending = new java.util.ArrayList<>();

    /**
     * Queues a recognizer. It is not installed here: this event may be fired before
     * the client-side registry exists, and on a dedicated server it never will be.
     */
    public void register(GameplayRecognizer recognizer) {
        if (recognizer != null && recognizer.id() != null) pending.add(recognizer);
    }

    /** The queued recognizers, in registration order. */
    public java.util.List<GameplayRecognizer> pending() {
        return java.util.List.copyOf(pending);
    }
}
