package com.minesystem.world;

import net.minecraftforge.eventbus.api.Event;

/**
 * Fired so other mods can contribute to the world snapshot the companion sees.
 *
 * <p>Posted on the Forge event bus. A provider registered here has its
 * {@link WorldFactProvider#describe} called every time a system prompt is built,
 * so keep it cheap and keep the text short.
 *
 * <pre>
 * &#64;SubscribeEvent
 * public static void onRegister(AisysRegisterWorldFactsEvent event) {
 *     event.register(new MyFactProvider());
 * }
 * </pre>
 */
public class AisysRegisterWorldFactsEvent extends Event {

    private final java.util.List<WorldFactProvider> pending = new java.util.ArrayList<>();

    /** Queues a provider; installing happens later, on the client. */
    public void register(WorldFactProvider provider) {
        if (provider != null && provider.id() != null) pending.add(provider);
    }

    /** The queued providers, in registration order. */
    public java.util.List<WorldFactProvider> pending() {
        return java.util.List.copyOf(pending);
    }
}
