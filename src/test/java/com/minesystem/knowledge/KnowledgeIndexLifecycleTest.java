package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeIndexLifecycleTest {
    @Test
    void clientResourceReloadInvalidatesLocalizedNameAndMetadataGenerations() {
        long before = KnowledgeSupport.resourceGeneration();
        KnowledgeSupport.invalidateResourceIndexes();
        assertEquals(before + 1, KnowledgeSupport.resourceGeneration());
    }

    @Test
    void tagLifecycleAdvancesTheMetadataRevisionIndependently() {
        long before = KnowledgeSupport.tagRevision();
        KnowledgeSupport.invalidateTagMetadata();
        assertEquals(before + 1, KnowledgeSupport.tagRevision());
    }

    @Test
    void generationChangesForceARebuildAndWorldSwitchDoesNotReuseNameMetadata() {
        KnowledgeQueryCache<Object> cache = new KnowledgeQueryCache<>();
        Object world = new Object();
        AtomicInteger builds = new AtomicInteger();
        var builder = (java.util.function.Supplier<Object>) Object::new;
        var counted = (java.util.function.Supplier<Object>) () -> {
            builds.incrementAndGet();
            return builder.get();
        };
        Object first = cache.get(world, KnowledgeSupport.resourceGeneration(),
                KnowledgeSupport.tagRevision(), counted, ignored -> true);
        assertSame(first, cache.get(world, KnowledgeSupport.resourceGeneration(),
                KnowledgeSupport.tagRevision(), counted, ignored -> true));
        KnowledgeSupport.invalidateResourceIndexes();
        cache.get(world, KnowledgeSupport.resourceGeneration(), KnowledgeSupport.tagRevision(), counted, ignored -> true);
        KnowledgeSupport.invalidateTagMetadata();
        cache.get(world, KnowledgeSupport.resourceGeneration(), KnowledgeSupport.tagRevision(), counted, ignored -> true);
        cache.get(new Object(), KnowledgeSupport.resourceGeneration(), KnowledgeSupport.tagRevision(), counted, ignored -> true);
        assertEquals(4, builds.get());
    }

    @Test
    void languageAndTagInvalidationAreWiredToClientReloadAndTagEvents() throws Exception {
        String reload = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/KnowledgeIndexEvents.java"));
        String tags = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/RecipeIndexEvents.java"));
        assertTrue(reload.contains("RegisterClientReloadListenersEvent"));
        assertTrue(reload.contains("registerReloadListener"));
        assertTrue(reload.contains("KnowledgeSupport.invalidateResourceIndexes()"));
        assertTrue(tags.contains("KnowledgeSupport.invalidateTagMetadata()"));
        assertTrue(reload.contains("Bus.MOD"));
    }
}
