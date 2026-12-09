package com.minesystem.knowledge;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeQueryPerformanceTest {
    @Test
    void reusableSnapshotBuildsOnceUntilWorldResourceOrTagRevisionChanges() {
        KnowledgeQueryCache<Object> cache = new KnowledgeQueryCache<>();
        Object world = new Object();
        AtomicInteger registryVisits = new AtomicInteger();
        AtomicInteger tagVisits = new AtomicInteger();
        var builder = (java.util.function.Supplier<Object>) () -> {
            registryVisits.incrementAndGet();
            tagVisits.incrementAndGet();
            return new Object();
        };

        Object first = cache.get(world, 4, 7, builder, ignored -> true);
        assertSame(first, cache.get(world, 4, 7, builder, ignored -> true));
        assertEquals(1, registryVisits.get());
        assertEquals(1, tagVisits.get());

        cache.get(world, 4, 8, builder, ignored -> true);
        assertEquals(2, registryVisits.get(), "a tag generation change rebuilds the metadata snapshot");
        cache.get(world, 5, 8, builder, ignored -> true);
        assertEquals(3, registryVisits.get(), "a resource/language generation change rebuilds it");
        cache.get(new Object(), 5, 8, builder, ignored -> true);
        assertEquals(4, registryVisits.get(), "world identity changes cannot reuse old metadata");
    }

    @Test
    void incompleteSnapshotsAreReturnedForTheCurrentQueryButNeverCached() {
        KnowledgeQueryCache<String> cache = new KnowledgeQueryCache<>();
        AtomicInteger scans = new AtomicInteger();
        var builder = (java.util.function.Supplier<String>) () -> "partial-" + scans.incrementAndGet();
        assertEquals("partial-1", cache.get(null, 0, 0, builder, value -> false));
        assertEquals("partial-2", cache.get(null, 0, 0, builder, value -> false));
        assertEquals(2, scans.get());
    }

    @Test
    void exactRegistryIdsResolveBeforeTheLazyNameIndexIsConsulted() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/KnowledgeSupport.java"));
        int resolve = source.indexOf("public static Item resolve(String query)");
        int next = source.indexOf("private static NameIndex index()", resolve);
        String method = source.substring(resolve, next);
        assertTrue(method.indexOf("Item direct = byId(trimmed)") < method.indexOf("index().resolve(trimmed)"));
        assertTrue(method.indexOf("byId(\"minecraft:\" + trimmed)") < method.indexOf("index().resolve(trimmed)"));
    }

    @Test
    void repeatedItemMetadataAndTagQueriesUseTheBoundedSnapshotInsteadOfRegistryRescans() throws Exception {
        String support = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/KnowledgeSupport.java"));
        String listing = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/ItemListTool.java"));
        assertTrue(support.contains("METADATA_CACHE.get(level, RESOURCE_GENERATION.get(), TAG_REVISION.get()"));
        assertTrue(support.contains("tagMembership.put(key, built)"));
        assertTrue(support.contains("if (tagMembership.size() > 16)"));
        assertTrue(listing.contains("KnowledgeSupport.metadataSnapshot()"));
        assertTrue(listing.contains("KnowledgeSupport.matchesTag(metadata, entry, tagKey)"));
        assertFalse(listing.contains("for (Item item : BuiltInRegistries.ITEM)"));
        assertTrue(listing.contains("return withMetadataNotice(text, metadata, null)"),
                "unknown namespace hints remain explicit when the bounded scan is incomplete");
    }

    @Test
    void minecraftWorldAndPlayerReadsStayInsideClientThreadSuppliers() throws Exception {
        String item = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/ItemInfoTool.java"));
        String inventory = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/InventoryTool.java"));
        String recipe = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/RecipeTool.java"));
        String itemExecute = between(item, "@Override public String execute(JsonObject args)", "private String executeOnClientThread");
        String inventoryExecute = between(inventory, "@Override public String execute(JsonObject args)", "private String describe(");
        String recipeExecute = between(recipe, "@Override public String execute(JsonObject args)", "private String run(");
        assertFalse(itemExecute.contains("Minecraft.getInstance()"));
        assertTrue(item.contains("KnowledgeSupport.onClientThread(() -> executeOnClientThread"));
        assertTrue(item.contains("Object capturedLevel = minecraft.level"));
        assertTrue(item.contains("LocalPlayer capturedPlayer = minecraft.player"));
        assertFalse(inventoryExecute.contains("KnowledgeSupport.hasWorld()"));
        assertTrue(inventoryExecute.indexOf("KnowledgeSupport.onClientThread(() ->")
                < inventoryExecute.indexOf("Minecraft.getInstance()"));
        assertFalse(recipeExecute.contains("KnowledgeSupport.hasWorld()"));
        assertTrue(recipeExecute.indexOf("KnowledgeSupport.onClientThread(() ->")
                < recipeExecute.indexOf("Minecraft.getInstance()"));
        assertTrue(inventory.contains("minecraft.player != capturedPlayer"), "inventory rechecks the same player");
        assertTrue(recipe.contains("Object capturedPlayer = minecraft.player"));
        assertTrue(recipe.contains("minecraft.player == capturedPlayer"), "recipe rechecks the same player");
    }

    /**
     * find_recipes once ran resolve/filter/format/cards entirely inside the client-thread hop and
     * stalled the render thread (109 ms in a real log). Only client-state reads may stay in a hop.
     */
    @Test
    void recipeQueryWorkRunsOnTheCallingThreadNotInsideTheClientThreadHop() throws Exception {
        String recipe = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/RecipeTool.java"));
        String execute = between(recipe, "@Override public String execute(JsonObject args)", "private String run(");
        String run = between(recipe, "private String run(", "private static final ThreadLocal<InventoryView>");
        String hop = "KnowledgeSupport.onClientThread(() ->";

        java.util.List<String> executeHops = hopBodies(execute, hop);
        assertFalse(executeHops.isEmpty(), "execute still hops to read world/player state");
        String heavy = "(run\\(|resolve\\(|render\\(|select\\(|cardFor\\(|withOtherWays\\(|itemShortfall\\(|scanNative\\()";
        for (String body : executeHops) {
            assertFalse(java.util.regex.Pattern.compile(heavy).matcher(body).find(),
                    "query work must not run inside the client-thread hop: " + body);
        }
        String outside = execute;
        for (String body : executeHops) outside = outside.replace(body, "");
        assertTrue(outside.contains("run(output, ingredient, page, asCard, detail, prepared"),
                "the query runs on the calling thread, outside the hop");

        for (String body : hopBodies(run, hop)) {
            assertTrue(body.contains("JeiRecipes.begin(")
                            || body.contains("JeiRecipes.beginCategories(")
                            || body.contains(".step(JEI_SLICE_BUDGET_NANOS)"),
                    "only the sliced JEI runtime read may hop inside run");
            assertFalse(java.util.regex.Pattern.compile(heavy).matcher(body).find(), body);
        }
    }

    /**
     * The JEI focused read once ran in ONE client-thread hop (56-355 ms stalls in a real log). It must
     * be driven as repeated time-budgeted hops, and the log must name the longest single slice.
     */
    @Test
    void jeiReadIsSlicedIntoBudgetedHopsAndLogsTheLongestSlice() throws Exception {
        String recipe = Files.readString(Path.of("src/main/java/com/minesystem/knowledge/RecipeTool.java"));
        assertFalse(recipe.contains("JeiRecipes.query("), "no single-hop whole JEI query");
        assertTrue(recipe.contains("JEI_SLICE_BUDGET_NANOS = 8_000_000L"), "slice budget constant");
        String sliced = between(recipe, "private static JeiRecipes.QueryResult queryJeiSliced(", "private static final class HeldTime");
        int loop = sliced.indexOf("while (!done)");
        assertTrue(loop > 0, "slices are driven in a loop");
        java.util.List<String> hops = hopBodies(sliced, "KnowledgeSupport.onClientThread(() ->");
        assertEquals(2, hops.size(), "one hop to begin, one hop per slice");
        assertTrue(hops.get(0).contains("JeiRecipes.begin("));
        assertTrue(hops.get(1).contains("query.step(JEI_SLICE_BUDGET_NANOS)"), "each loop hop runs one budgeted step");
        assertTrue(sliced.indexOf("onClientThread", loop) > loop, "the step hop is inside the loop");
        assertTrue(hops.get(1).contains("held.record("), "every slice is accounted");
        String execute = between(recipe, "@Override public String execute(JsonObject args)", "private String run(");
        assertTrue(execute.contains("held the render thread"));
        assertTrue(execute.contains("longest slice {} ms"), "log reports the longest slice");
        assertTrue(execute.contains("longestNanos"), "the longest slice value is logged");
    }

    /** Bodies of every {@code marker ... )} call, found by balancing parentheses from the marker. */
    private static java.util.List<String> hopBodies(String source, String marker) {
        java.util.List<String> bodies = new java.util.ArrayList<>();
        int from = 0;
        while ((from = source.indexOf(marker, from)) >= 0) {
            int depth = 1;
            int i = from + marker.length();
            int start = i;
            for (; i < source.length() && depth > 0; i++) {
                char c = source.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') depth--;
            }
            bodies.add(source.substring(start, i));
            from = i;
        }
        return bodies;
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from);
        assertTrue(from >= 0 && to > from, "missing source boundary: " + start);
        return source.substring(from, to);
    }
}
