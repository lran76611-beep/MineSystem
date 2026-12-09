package com.minesystem.world;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Collects the world snapshot that goes into the system prompt.
 *
 * <p>Providers are asked in priority order and their answers joined into one block.
 * Every provider is isolated: if one throws, it is logged and skipped, and the rest
 * of the snapshot is unaffected. A missing line about the weather must never be the
 * reason a conversation fails to start.
 *
 * <p>Cached for a short interval. The prompt is rebuilt every tool round, and most
 * facts (dimension, biome, time of day) cannot change meaningfully within a second,
 * so re-reading them per round would be wasted work.
 */
@OnlyIn(Dist.CLIENT)
public final class WorldSnapshot {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** How long a snapshot may be reused, in milliseconds. */
    private static final long CACHE_MILLIS = 1000L;

    private static final List<WorldFactProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static volatile boolean builtinsLoaded;

    private static volatile String cached;
    private static volatile long cachedAt;

    private WorldSnapshot() {
    }

    /** Registers a provider from another mod. Built-ins are always loaded first. */
    public static void register(WorldFactProvider provider) {
        if (provider == null || provider.id() == null) return;
        for (WorldFactProvider existing : PROVIDERS) {
            if (existing.id().equals(provider.id())) {
                LOGGER.warn("[minesystem] world fact provider '{}' already registered; ignoring",
                        provider.id());
                return;
            }
        }
        PROVIDERS.add(provider);
        cachedAt = 0L;   // a new provider must show up on the next read
    }

    private static void ensureBuiltins() {
        if (builtinsLoaded) return;
        synchronized (WorldSnapshot.class) {
            if (builtinsLoaded) return;
            builtinsLoaded = true;
            for (WorldFactProvider provider : BuiltinWorldFacts.all()) register(provider);
        }
    }

    /**
     * The snapshot as prompt text, or an empty string when there is nothing to say
     * (no world, or every provider declined).
     *
     * <p>Reads only the cache. The prompt is assembled on the agent thread, and
     * providers touch {@code Minecraft.player}/{@code level}, which the render
     * thread owns — reading them from another thread is a data race. So the
     * snapshot is built by {@link #refresh()} on the render thread, and this simply
     * returns whatever that last produced.
     */
    public static String describe() {
        String hit = cached;
        return hit == null ? "" : hit;
    }

    /**
     * Rebuilds the snapshot. Must be called on the render thread; the client tick
     * does so, so the value the prompt sees is at most one tick old.
     */
    public static void refresh() {
        ensureBuiltins();

        long now = System.currentTimeMillis();
        if (cached != null && now - cachedAt < CACHE_MILLIS) return;

        cached = build();
        cachedAt = now;
    }

    private static String build() {
        WorldFactContext context;
        try {
            context = new WorldFactContext(Minecraft.getInstance());
        } catch (Throwable t) {
            return "";
        }
        if (!context.ready()) return "";

        List<WorldFactProvider> ordered = new ArrayList<>(PROVIDERS);
        ordered.sort(Comparator.comparingInt(WorldFactProvider::priority)
                .thenComparing(WorldFactProvider::id));

        StringBuilder sb = new StringBuilder();
        for (WorldFactProvider provider : ordered) {
            String line;
            try {
                line = provider.describe(context);
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] world fact provider '{}' failed: {}",
                        provider.id(), t.toString());
                continue;
            }
            if (line == null || line.isBlank()) continue;
            sb.append(line.strip()).append('\n');
        }

        // The relationship standing is in the system prompt and the journal has its own section in
        // the situation, so CompanionFacts is no longer appended here (it would say both twice).

        return sb.toString().strip();
    }

    /** Forgets the cache, so the next read rebuilds. */
    public static void invalidate() {
        cachedAt = 0L;
    }

    /** Drops all registrations; used by tests and a full reload. */
    public static void reset() {
        PROVIDERS.clear();
        builtinsLoaded = false;
        cached = null;
        cachedAt = 0L;
    }
}
