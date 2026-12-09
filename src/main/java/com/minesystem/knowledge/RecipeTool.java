package com.minesystem.knowledge;

import com.minesystem.agent.Tool;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.function.Supplier;

/** Queries the live recipe manager and supplements only the requested focus from JEI. */
@OnlyIn(Dist.CLIENT)
public final class RecipeTool implements Tool {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicLong REVISION = new AtomicLong();
    private static final RecipeNativeCache<NativeScan> NATIVE_CACHE = new RecipeNativeCache<>();
    private static final int MAX_ALTERNATIVES = 3;

    /** Compatibility helper retained for amount and card-tag tests. */
    record Slot(List<String> items, String tag, int count) {
        Slot(List<String> items, String tag) { this(items, tag, 1); }
        String key() { return tag != null ? tag : String.join(",", items); }
        Slot plusOne() { return new Slot(items, tag, count + 1); }
    }

    private record NativeScan(List<RecipeQuery.Recipe> recipes, Map<String, Integer> unreadable,
                              Map<String, Integer> failures, int tags, int totalRecipes,
                              boolean tagsComplete, boolean readsComplete, boolean reusable) { }
    private record TagIndex(Map<String, String> byMembers, boolean complete) { }
    /** Client-thread snapshot; only stable references and an immutable recipe-list copy are captured. */
    private record Capture(Object level, long revision, RegistryAccess registries, List<Recipe<?>> recipes) { }
    private record WorldRevision(Object level, long revision) { }
    private record PreparedNative(Capture capture, NativeScan scan) { }
    /** A query that holds the render thread longer than this is logged, with how long. */
    private static final long SLOW_RENDER_THREAD_MS = 50;
    /** Time budget of one client-thread JEI slice; the render thread gets frames between slices. */
    private static final long JEI_SLICE_BUDGET_NANOS = 8_000_000L;
    /** Auto-summary kicks in above these thresholds so multi-machine items return a compact category index first. */
    static final int AUTO_SUMMARY_MAX_RECIPES = 8;
    static final int AUTO_SUMMARY_MIN_CATEGORIES = 3;
    /** Maximum catalyst blocks listed inline per category before folding the rest as "and N more". */
    static final int MAX_SHOWN_CATALYSTS = 6;
    private record Resolved(RecipeQuery.Value value, String error) { }
    @Override public String name() { return "find_recipes"; }

    @Override public String description() {
        // Everything a reader needs to interpret a receipt is said here once, not repeated in every
        // receipt (docs/PROPOSAL_TOOL_RECEIPTS.md).
        return "查找当前已加载的配方。output 查产物的做法，ingredient 查材料的用途，两者同时提供时按 AND 同时满足。"
                + "物品接受名称、翻译或注册 ID；物品/流体 ID 冲突时用 item:namespace:path 或 fluid:namespace:path 明确选择。"
                + "流体按注册 ID 查询，不会换成桶，也不会用物品背包判断库存。"
                + "结果按合成方式分组，并在分组头列出该方式全部可用方块/催化物（它们只是工具或机器，不是消耗材料）。"
                + "默认 mode=auto：配方少时直接返回分组配方；配方多且合成方式多时先返回紧凑的「合成方式目录 + 可用方块」，再传 category（方式 ID 或中文名）查看对应方式下的配方，以节省上下文。"
                + "也可传 mode=categories 只看方式目录，或 mode=recipes 直接列配方。"
                + "「背包差 N 个 / 材料齐」只核对了物品数量，没有核对流体、机器和加工条件；同方式内优先排材料齐或差额少的配方。"
                + "行尾 * 表示该配方有槽位读不到，材料或产物可能不全。"
                + "产物后括号里的概率等提示取自 JEI 槽位的 tooltip；JEI 类别热区和自绘内容读不到，没写概率不代表一定产出。"
                + "未找到只说明当前能读取的配方数据里没有，不证明游戏里不存在。"
                + "「也可以」一行是燃料、堆肥、修复、标签等非配方用途，只在首页汇总附上。"
                + "detail=true 时附上配方 ID 和 JEI 槽位原始布局，排查单条配方建议配合 category 与 recipe_index 使用。结果分页，末行给出下一页 offset。";
    }

    @Override public JsonObject parametersSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject output = new JsonObject();
        output.addProperty("type", "string");
        output.addProperty("description", "要查询的产物：物品名/注册 ID，或 item:namespace:path 与 fluid:namespace:path 显式选择。");
        JsonObject ingredient = new JsonObject();
        ingredient.addProperty("type", "string");
        ingredient.addProperty("description", "要查询用途的材料：物品名/注册 ID，或 item:namespace:path 与 fluid:namespace:path 显式选择。");
        JsonObject category = new JsonObject();
        category.addProperty("type", "string");
        category.addProperty("description", "按合成方式/类别筛选（传类别 ID 如 create:mixing、minecraft:crafting，或中文方式名/机器名如 搅拌、熔炉）。");
        JsonObject mode = new JsonObject();
        mode.addProperty("type", "string");
        com.google.gson.JsonArray modeEnum = new com.google.gson.JsonArray();
        modeEnum.add("auto");
        modeEnum.add("categories");
        modeEnum.add("recipes");
        mode.add("enum", modeEnum);
        mode.addProperty("description", "查询模式：auto（默认，简单物品直出配方，复杂物品先出合成方式目录）、categories（仅列方式目录与可用方块）、recipes（直接列分组配方）。");
        JsonObject recipeIndex = new JsonObject();
        recipeIndex.addProperty("type", "integer");
        recipeIndex.addProperty("description", "仅查看当前结果中第 N 条配方（1-based），配合 detail=true 可精准排查单条配方而不刷屏。");
        JsonObject detail = new JsonObject();
        detail.addProperty("type", "boolean");
        detail.addProperty("description", "附上配方 ID 和 JEI 槽位原始布局（调试用，默认 false；建议配合 category / recipe_index）。");
        props.add("output", output);
        props.add("ingredient", ingredient);
        props.add("category", category);
        props.add("mode", mode);
        props.add("recipe_index", recipeIndex);
        props.add("detail", detail);
        Cards.addAsCardProperty(props);
        Pagination.addProperties(props);
        schema.add("properties", props);
        return schema;
    }

    @Override public String execute(JsonObject args) {
        String output = str(args, "output");
        String ingredient = str(args, "ingredient");
        if (output.isBlank() && ingredient.isBlank()) {
            return ReceiptText.error("minesystem.receipt.recipe.error.noQuery");
        }
        String category = str(args, "category");
        String mode = normalizeMode(str(args, "mode"));
        int recipeIndex = intArg(args, "recipe_index", 0);
        boolean asCard = Cards.wantsCard(args);
        boolean detail = flag(args, "detail");
        Pagination page = Pagination.of(args);
        // Prepare on the agent worker. A render-thread caller intentionally skips preparation and
        // can only read an already-published native snapshot after the client-thread hop.
        PreparedNative prepared = prepareNativeScan();
        // Only client-thread-bound state is read on the render thread: world/player identity, the
        // player's inventory counts and (below) the JEI runtime. Resolving names, filtering,
        // formatting and cards run on the calling thread against the immutable native scan.
        HeldTime heldNanos = new HeldTime();
        ClientView view = KnowledgeSupport.onClientThread(() -> {
            long started = System.nanoTime();
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null || minecraft.level == null) {
                return new ClientView(ReceiptText.error("minesystem.receipt.error.noWorld"), null, null, null, null);
            }
            Object capturedLevel = minecraft.level;
            Object capturedPlayer = minecraft.player;
            ClientView captured = new ClientView(null, capturedLevel, capturedPlayer, currentWorld(), inventoryCounts(minecraft));
            heldNanos.record(System.nanoTime() - started);
            return captured;
        }, null);
        if (view == null) return ReceiptText.error("minesystem.receipt.recipe.error.failed");
        if (view.error() != null) return view.error();
        String result;
        String[] advisedItem = {null};
        int[] advisedBaseline = {0};
        INVENTORY.set(new InventoryView(view.inventory()));
        try {
            result = run(output, ingredient, page, asCard, detail, prepared, view, heldNanos, category, mode, recipeIndex,
                    advisedItem, advisedBaseline);
        } catch (Throwable failure) {
            LOGGER.warn("[minesystem] knowledge read failed: {}", failure.toString());
            return ReceiptText.error("minesystem.receipt.recipe.error.failed");
        } finally {
            INVENTORY.remove();
        }
        boolean unchanged = KnowledgeSupport.onClientThread(() -> {
            long started = System.nanoTime();
            Minecraft minecraft = Minecraft.getInstance();
            Object capturedLevel = view.level();
            Object capturedPlayer = view.player();
            boolean same = minecraft != null && minecraft.level == capturedLevel && minecraft.player == capturedPlayer;
            heldNanos.record(System.nanoTime() - started);
            return same;
        }, Boolean.FALSE);
        long held = heldNanos.totalNanos.get() / 1_000_000L;
        long longest = heldNanos.longestNanos.get() / 1_000_000L;
        if (held > SLOW_RENDER_THREAD_MS || longest > SLOW_RENDER_THREAD_MS) {
            LOGGER.info("[minesystem] find_recipes held the render thread {} ms in total, longest slice {} ms over {} slices",
                    held, longest, heldNanos.slices.get());
        }
        if (unchanged && advisedItem[0] != null) {
            com.minesystem.affinity.AdvicePublication.itemAdvised(advisedItem[0], advisedBaseline[0]);
        }
        return unchanged ? result : ReceiptText.error("minesystem.receipt.error.worldChanged");
    }

    private String run(String outputText, String ingredientText, Pagination page, boolean asCard, boolean detail,
                       PreparedNative prepared, ClientView view, HeldTime heldNanos,
                       String categoryFilter, String mode, int recipeIndex,
                       String[] advisedItem, int[] advisedBaseline) {
        Resolved output = outputText.isBlank() ? new Resolved(null, "") : resolve(outputText);
        if (output.value() == null && !output.error().isBlank()) return output.error();
        Resolved ingredient = ingredientText.isBlank() ? new Resolved(null, "") : resolve(ingredientText);
        if (ingredient.value() == null && !ingredient.error().isBlank()) return ingredient.error();

        NativeScan nativeScan = scanNative(prepared, view.world());
        if (nativeScan == null) return ReceiptText.error("minesystem.receipt.error.worldChanged");
        RecipeQuery.Value focus = output.value() != null ? output.value() : ingredient.value();
        boolean outputFocus = output.value() != null;
        boolean singleFocus = (output.value() == null) != (ingredient.value() == null);
        boolean wantsCategories = "categories".equals(mode);
        boolean autoSummaryEligible = "auto".equals(mode) && categoryFilter.isBlank()
                && !detail && !asCard && recipeIndex <= 0 && page.offset() == 0;
        boolean needsPreScan = wantsCategories || (autoSummaryEligible && singleFocus) || !categoryFilter.isBlank();

        List<RecipeQuery.Recipe> nativeMatches = RecipeQuery.select(nativeScan.recipes(), List.of(),
                output.value(), ingredient.value()).matches();
        Set<String> allowedJeiCategories = null;
        List<RecipeQuery.CategorySummary> preSummaries = null;
        if (needsPreScan) {
            JeiRecipes.CategoryResult jeiCats = JeiRecipes.available()
                    ? queryJeiCategories(focus, outputFocus, view, heldNanos) : null;
            List<RecipeQuery.CategorySummary> jeiCatList = jeiCats == null ? List.of() : jeiCats.categories();
            preSummaries = RecipeQuery.mergeCategories(nativeMatches, jeiCatList);
            List<String> catCoverage = coverage(nativeScan, jeiCats == null ? null : jeiCats.notices(), jeiCats != null);

            if (wantsCategories && singleFocus) {
                List<RecipeQuery.CategorySummary> filtered = filterSummaries(preSummaries, categoryFilter, KnowledgeSupport::displayName);
                if (!categoryFilter.isBlank() && filtered.isEmpty() && !preSummaries.isEmpty()) {
                    return renderCategoryNotFound(categoryFilter, preSummaries, catCoverage, output.value(), ingredient.value(),
                            KnowledgeSupport::displayName);
                }
                if (!filtered.isEmpty()) captureAdvisedOutput(output.value(), view.inventory(), advisedItem, advisedBaseline);
                String catText = renderCategories(filtered, catCoverage, output.value(), ingredient.value(), page,
                        KnowledgeSupport::displayName);
                return categoryFilter.isBlank() && page.offset() == 0
                        ? withOtherWays(catText, output.value(), ingredient.value()) : catText;
            }
            if (autoSummaryEligible && singleFocus && shouldAutoSummarize(preSummaries)) {
                if (!preSummaries.isEmpty()) captureAdvisedOutput(output.value(), view.inventory(), advisedItem, advisedBaseline);
                String catText = renderCategories(preSummaries, catCoverage, output.value(), ingredient.value(), page,
                        KnowledgeSupport::displayName);
                return withOtherWays(catText, output.value(), ingredient.value());
            }
            if (!categoryFilter.isBlank()) {
                LinkedHashSet<String> matchedJei = new LinkedHashSet<>();
                for (RecipeQuery.CategorySummary summary : jeiCatList) {
                    if (matchesCategoryFilter(categoryFilter, summary.id(), summary.label(),
                            effectiveCatalysts(summary.id(), summary.catalysts()), KnowledgeSupport::displayName)) {
                        matchedJei.add(summary.id());
                        matchedJei.add(RecipeQuery.canonicalCategory(summary.id()));
                    }
                }
                boolean anyNative = nativeMatches.stream().anyMatch(r -> matchesCategoryFilter(
                        categoryFilter, r.type(), r.label(), effectiveCatalysts(r), KnowledgeSupport::displayName));
                if (matchedJei.isEmpty() && !anyNative) {
                    if (!preSummaries.isEmpty()) {
                        return renderCategoryNotFound(categoryFilter, preSummaries, catCoverage,
                                output.value(), ingredient.value(), KnowledgeSupport::displayName);
                    }
                    return RecipeQuery.formatNoMatch(output.value(), ingredient.value(), catCoverage, KnowledgeSupport::displayName);
                }
                allowedJeiCategories = matchedJei;
            }
        }

        // JEI reads slot layouts and tooltips through the live client runtime: client thread only.
        boolean queryJei = JeiRecipes.available() && (allowedJeiCategories == null || !allowedJeiCategories.isEmpty());
        JeiRecipes.QueryResult jei = queryJei ? queryJeiSliced(focus, outputFocus, allowedJeiCategories, view, heldNanos) : null;
        List<RecipeQuery.Recipe> jeiRecipes = jei == null ? List.of() : jei.recipes();
        RecipeQuery.Selection selection = RecipeQuery.select(nativeScan.recipes(), jeiRecipes,
                output.value(), ingredient.value());
        List<String> coverage = coverage(nativeScan, jei == null ? null : jei.notices(), !queryJei || jei != null);

        List<RecipeQuery.Recipe> matches = selection.matches();
        if (!categoryFilter.isBlank()) {
            matches = matches.stream().filter(r -> matchesCategoryFilter(categoryFilter, r.type(), r.label(),
                    effectiveCatalysts(r), KnowledgeSupport::displayName)).toList();
            if (matches.isEmpty() && preSummaries != null && !preSummaries.isEmpty()) {
                return renderCategoryNotFound(categoryFilter, preSummaries, coverage,
                        output.value(), ingredient.value(), KnowledgeSupport::displayName);
            }
        }
        if (wantsCategories || (autoSummaryEligible && !matches.isEmpty())) {
            List<RecipeQuery.CategorySummary> postSummaries = RecipeQuery.summarizeRecipes(matches);
            if (wantsCategories || shouldAutoSummarize(postSummaries)) {
                if (!postSummaries.isEmpty()) captureAdvisedOutput(output.value(), view.inventory(), advisedItem, advisedBaseline);
                String catText = renderCategories(postSummaries, coverage, output.value(), ingredient.value(), page,
                        KnowledgeSupport::displayName);
                return categoryFilter.isBlank() && page.offset() == 0
                        ? withOtherWays(catText, output.value(), ingredient.value()) : catText;
            }
        }

        List<RecipeQuery.Recipe> ordered = orderGroupedByStock(matches, view.inventory());
        if (!ordered.isEmpty()) captureAdvisedOutput(output.value(), view.inventory(), advisedItem, advisedBaseline);
        String text;
        if (recipeIndex > 0) {
            if (ordered.isEmpty()) {
                text = RecipeQuery.formatNoMatch(output.value(), ingredient.value(), coverage, KnowledgeSupport::displayName);
            } else if (recipeIndex > ordered.size()) {
                return ReceiptText.error("minesystem.receipt.recipe.error.indexRange", recipeIndex, ordered.size());
            } else {
                text = renderSingle(ordered.get(recipeIndex - 1), recipeIndex, ordered.size(), coverage,
                        output.value(), ingredient.value(), detail, KnowledgeSupport::displayName);
            }
        } else {
            String rendered = render(ordered, coverage, output.value(), ingredient.value(), page, detail,
                    KnowledgeSupport::displayName, categoryFilter);
            text = categoryFilter.isBlank() && page.offset() == 0
                    ? withOtherWays(rendered, output.value(), ingredient.value()) : rendered;
        }
        if (!asCard || ordered.isEmpty()) return text;
        return withOptionalCard(text, () -> cardFor(ordered, output.value(), ingredient.value(), page, detail));
    }

    private static void captureAdvisedOutput(RecipeQuery.Value value, Map<String, Integer> inventory,
                                             String[] advisedItem, int[] advisedBaseline) {
        if (value == null || value.kind() != RecipeQuery.Kind.ITEM || value.id() == null || value.id().isBlank()) return;
        advisedItem[0] = value.id();
        advisedBaseline[0] = inventory == null ? 0 : Math.max(0, inventory.getOrDefault(value.id(), 0));
    }

    private static JeiRecipes.CategoryResult queryJeiCategories(RecipeQuery.Value focus, boolean outputFocus,
                                                                ClientView view, HeldTime held) {
        JeiRecipes.SlicedCategoryQuery query = KnowledgeSupport.onClientThread(() -> {
            long started = System.nanoTime();
            try { return JeiRecipes.beginCategories(focus, outputFocus); }
            finally { held.record(System.nanoTime() - started); }
        }, null);
        if (query == null) return null;
        boolean done = false;
        while (!done) {
            Boolean finished = KnowledgeSupport.onClientThread(() -> {
                long started = System.nanoTime();
                try {
                    Minecraft minecraft = Minecraft.getInstance();
                    if (minecraft == null || minecraft.level != view.level() || minecraft.player != view.player()) return Boolean.TRUE;
                    return query.step(JEI_SLICE_BUDGET_NANOS);
                } finally { held.record(System.nanoTime() - started); }
            }, null);
            if (finished == null) return null;
            done = finished;
        }
        return query.result();
    }

    /**
     * The JEI read is split into ~{@link #JEI_SLICE_BUDGET_NANOS} slices, each in its own client-thread
     * hop, so the render thread draws frames between slices instead of stalling for the whole query.
     */
    private static JeiRecipes.QueryResult queryJeiSliced(RecipeQuery.Value focus, boolean outputFocus,
                                                         Set<String> allowedCategories, ClientView view, HeldTime held) {
        JeiRecipes.SlicedQuery query = KnowledgeSupport.onClientThread(() -> {
            long started = System.nanoTime();
            try { return JeiRecipes.begin(focus, outputFocus, allowedCategories); }
            finally { held.record(System.nanoTime() - started); }
        }, null);
        if (query == null) return null;
        boolean done = false;
        while (!done) {
            Boolean finished = KnowledgeSupport.onClientThread(() -> {
                long started = System.nanoTime();
                try {
                    Minecraft minecraft = Minecraft.getInstance();
                    // The world changed mid-query: stop slicing; the final identity check reports it.
                    if (minecraft == null || minecraft.level != view.level() || minecraft.player != view.player()) return Boolean.TRUE;
                    return query.step(JEI_SLICE_BUDGET_NANOS);
                } finally { held.record(System.nanoTime() - started); }
            }, null);
            if (finished == null) return null;
            done = finished;
        }
        return query.result();
    }

    /** Render-thread time held by this query's hops: total, longest single hop and hop count. */
    private static final class HeldTime {
        private final AtomicLong totalNanos = new AtomicLong();
        private final AtomicLong longestNanos = new AtomicLong();
        private final AtomicLong slices = new AtomicLong();

        void record(long nanos) {
            totalNanos.addAndGet(nanos);
            longestNanos.accumulateAndGet(nanos, Math::max);
            slices.incrementAndGet();
        }
    }

    private static final ThreadLocal<InventoryView> INVENTORY = new ThreadLocal<>();
    /** Player inventory counts captured on the client thread; null counts mean no player. */
    private record InventoryView(Map<String, Integer> counts) { }
    private record ClientView(String error, Object level, Object player, WorldRevision world,
                              Map<String, Integer> inventory) { }



    /** Optional presentation must not discard a successful query when storage or publication fails. */
    static String withOptionalCard(String text, Supplier<String> card) {
        try { return text + card.get(); }
        catch (Throwable failure) {
            LOGGER.debug("[minesystem] recipe card unavailable: {}", failure.getClass().getSimpleName());
            return text;
        }
    }

    /** A broken modded type accessor must not prevent reading this recipe or its neighbors. */
    static String safeType(Supplier<String> lookup) {
        try {
            String type = lookup.get();
            return type == null || type.isBlank() ? "unknown" : type;
        } catch (Throwable failure) {
            LOGGER.debug("[minesystem] recipe type unavailable: {}", failure.getClass().getSimpleName());
            return "unknown";
        }
    }

    private static Resolved resolve(String text) {
        String value = text == null ? "" : text.trim();
        if (value.regionMatches(true, 0, "item:", 0, 5)) {
            String id = value.substring(5).trim();
            Item explicit = KnowledgeSupport.byId(id);
            String explicitId = explicit == null ? "" : KnowledgeSupport.idOf(explicit);
            if (explicitId.isEmpty()) return new Resolved(null, ReceiptText.error("minesystem.receipt.recipe.error.itemId", id));
            return new Resolved(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, explicitId, 1), "");
        }
        if (value.regionMatches(true, 0, "fluid:", 0, 6)) {
            String id = value.substring(6).trim();
            Fluid fluid = fluidById(id);
            if (fluid == null) return new Resolved(null, ReceiptText.error("minesystem.receipt.recipe.error.fluidId", id));
            ResourceLocation canonical = ForgeRegistries.FLUIDS.getKey(fluid);
            if (canonical == null) return new Resolved(null, ReceiptText.error("minesystem.receipt.recipe.error.fluidId", id));
            return new Resolved(new RecipeQuery.Value(RecipeQuery.Kind.FLUID, canonical.toString(), 1_000), "");
        }

        Item item = KnowledgeSupport.resolve(value);
        String itemId = item == null ? "" : KnowledgeSupport.idOf(item);
        String fluidId = fluidIdForUnprefixed(value);
        if (!itemId.isEmpty() && !fluidId.isEmpty()) {
            return new Resolved(null, ReceiptText.error("minesystem.receipt.recipe.error.ambiguous", value, itemId, fluidId));
        }
        if (!fluidId.isEmpty()) return new Resolved(new RecipeQuery.Value(RecipeQuery.Kind.FLUID, fluidId, 1_000), "");
        if (!itemId.isEmpty()) return new Resolved(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, itemId, 1), "");
        return new Resolved(null, ReceiptText.t("minesystem.receipt.recipe.notFound", value));
    }

    private static String fluidIdForUnprefixed(String text) {
        ResourceLocation location = ResourceLocation.tryParse(text);
        if (location == null && !text.contains(":")) location = ResourceLocation.tryParse("minecraft:" + text);
        Fluid fluid = location == null ? null : ForgeRegistries.FLUIDS.getValue(location);
        if (fluid == null || fluid == Fluids.EMPTY) return "";
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(fluid);
        return id == null ? "" : id.toString();
    }

    private static Fluid fluidById(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        Fluid fluid = location == null ? null : ForgeRegistries.FLUIDS.getValue(location);
        return fluid == Fluids.EMPTY ? null : fluid;
    }

    /**
     * Notes about data this query could not read, most consequential first. Nothing is said when
     * the data was read normally: no JEI is a normal pack, not a degraded answer, and that a miss
     * covers only readable data is in the description.
     */
    private static List<String> coverage(NativeScan nativeScan, List<String> jeiNotices, boolean jeiQueriedOk) {
        LinkedHashSet<String> notices = new LinkedHashSet<>();
        if (!jeiQueriedOk && JeiRecipes.available()) notices.add(ReceiptText.t("minesystem.receipt.recipe.cov.jeiNotReady"));
        if (jeiNotices != null) notices.addAll(jeiNotices);
        if (!nativeScan.unreadable().isEmpty()) {
            int count = nativeScan.unreadable().values().stream().mapToInt(Integer::intValue).sum();
            List<String> types = new ArrayList<>(new TreeSet<>(nativeScan.unreadable().keySet()));
            String shown = String.join(", ", types.subList(0, Math.min(3, types.size())))
                    + (types.size() > 3 ? " …" : "");
            notices.add(ReceiptText.t("minesystem.receipt.recipe.cov.unreadable", count, shown));
        } else if (!nativeScan.readsComplete() && nativeScan.failures().isEmpty()) {
            notices.add(ReceiptText.t("minesystem.receipt.recipe.cov.readsIncomplete"));
        }
        if (!nativeScan.failures().isEmpty()) {
            int count = nativeScan.failures().values().stream().mapToInt(Integer::intValue).sum();
            notices.add(ReceiptText.t("minesystem.receipt.recipe.cov.failures", count));
        }
        if (!nativeScan.tagsComplete()) notices.add(ReceiptText.t("minesystem.receipt.recipe.cov.tagsIncomplete"));
        return List.copyOf(notices);
    }

    static boolean shouldAutoSummarize(List<RecipeQuery.CategorySummary> summaries) {
        if (summaries == null || summaries.size() < AUTO_SUMMARY_MIN_CATEGORIES) return false;
        int total = 0;
        for (RecipeQuery.CategorySummary summary : summaries) total += summary.count();
        return total > AUTO_SUMMARY_MAX_RECIPES;
    }

    static List<RecipeQuery.CategorySummary> filterSummaries(List<RecipeQuery.CategorySummary> summaries,
                                                             String categoryFilter,
                                                             java.util.function.Function<String, String> names) {
        if (summaries == null || summaries.isEmpty()) return List.of();
        if (categoryFilter == null || categoryFilter.isBlank()) return summaries;
        return summaries.stream().filter(s -> matchesCategoryFilter(categoryFilter, s.id(), s.label(),
                effectiveCatalysts(s.id(), s.catalysts()), names)).toList();
    }

    static boolean matchesCategoryFilter(String filter, String typeId, String label, List<String> catalysts,
                                         java.util.function.Function<String, String> names) {
        String localized = station(RecipeOutputs.pathOf(RecipeQuery.canonicalCategory(typeId)));
        return RecipeQuery.matchesCategory(filter, typeId, label, localized, catalysts, names);
    }

    /** Groups matches by canonical crafting category and stably sorts each group by item stock shortfall. */
    static List<RecipeQuery.Recipe> orderGroupedByStock(List<RecipeQuery.Recipe> matches, Map<String, Integer> inventory) {
        if (matches == null || matches.size() <= 1) return matches == null ? List.of() : List.copyOf(matches);
        Map<String, List<RecipeQuery.Recipe>> groups = new LinkedHashMap<>();
        for (RecipeQuery.Recipe recipe : matches) {
            groups.computeIfAbsent(RecipeQuery.canonicalCategory(recipe.type()), ignored -> new ArrayList<>()).add(recipe);
        }
        List<RecipeQuery.Recipe> ordered = new ArrayList<>(matches.size());
        for (List<RecipeQuery.Recipe> bucket : groups.values()) {
            if (inventory != null && bucket.size() > 1) {
                bucket.sort(Comparator.comparingInt(r -> r.inputsComplete()
                        ? RecipeQuery.shortfallScore(r.inputs(), inventory) : Integer.MAX_VALUE));
            }
            ordered.addAll(bucket);
        }
        return List.copyOf(ordered);
    }

    static List<String> effectiveCatalysts(RecipeQuery.Recipe recipe) {
        return effectiveCatalysts(recipe.type(), recipe.catalysts());
    }

    static List<String> effectiveCatalysts(String typeId, List<String> catalysts) {
        if (catalysts != null && !catalysts.isEmpty()) return catalysts;
        return RecipeQuery.defaultCatalystsFor(typeId);
    }

    static String formatCatalysts(List<String> catalysts, java.util.function.Function<String, String> names) {
        if (catalysts == null || catalysts.isEmpty()) return "";
        LinkedHashSet<String> displayNames = new LinkedHashSet<>();
        for (String id : catalysts) {
            if (id == null || id.isBlank()) continue;
            String display = names.apply(id);
            if (display != null && !display.isBlank()) displayNames.add(display);
        }
        if (displayNames.isEmpty()) return "";
        List<String> list = List.copyOf(displayNames);
        String sep = ReceiptText.t("minesystem.receipt.recipe.blockSep");
        if (list.size() <= MAX_SHOWN_CATALYSTS) return String.join(sep, list);
        String head = String.join(sep, list.subList(0, MAX_SHOWN_CATALYSTS));
        return ReceiptText.t("minesystem.receipt.recipe.catalystsMore", head, list.size());
    }

    static String categoryTitle(String canonicalId, String label) {
        if (label != null && !label.isBlank()) return label;
        String path = RecipeOutputs.pathOf(canonicalId);
        String localized = station(path);
        return localized != null && !localized.isBlank() ? localized : canonicalId;
    }

    /** Compact category index listing crafting methods, recipe counts, and usable catalyst blocks. */
    static String renderCategories(List<RecipeQuery.CategorySummary> summaries, List<String> coverage,
                                   RecipeQuery.Value output, RecipeQuery.Value ingredient, Pagination page,
                                   java.util.function.Function<String, String> names) {
        if (summaries == null || summaries.isEmpty()) {
            return RecipeQuery.formatNoMatch(output, ingredient, coverage, names);
        }
        int totalRecipes = 0;
        for (RecipeQuery.CategorySummary s : summaries) totalRecipes += s.count();
        Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.recipe.catHead",
                head(totalRecipes, output, ingredient, names), summaries.size()));
        int number = Math.max(0, Math.min(page.offset(), summaries.size()));
        for (RecipeQuery.CategorySummary summary : page.window(summaries)) {
            number++;
            String title = categoryTitle(summary.id(), summary.label());
            String blocks = formatCatalysts(effectiveCatalysts(summary.id(), summary.catalysts()), names);
            String row = blocks.isEmpty()
                    ? ReceiptText.t("minesystem.receipt.recipe.catRow", number, title, summary.id(), summary.count())
                    : ReceiptText.t("minesystem.receipt.recipe.catRowBlocks", number, title, summary.id(), summary.count(), blocks);
            receipt.row(row);
        }
        for (String notice : coverage) receipt.note(RecipeQuery.noteLine(notice));
        receipt.next(page.note(summaries.size()));
        return receipt.build();
    }

    static String renderCategoryNotFound(String categoryFilter, List<RecipeQuery.CategorySummary> available,
                                         List<String> coverage, RecipeQuery.Value output, RecipeQuery.Value ingredient,
                                         java.util.function.Function<String, String> names) {
        Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.recipe.catNotFound",
                categoryFilter, available.size()));
        int shown = Math.min(Pagination.PAGE_SIZE, available.size());
        for (int i = 0; i < shown; i++) {
            RecipeQuery.CategorySummary summary = available.get(i);
            String title = categoryTitle(summary.id(), summary.label());
            String blocks = formatCatalysts(effectiveCatalysts(summary.id(), summary.catalysts()), names);
            String row = blocks.isEmpty()
                    ? ReceiptText.t("minesystem.receipt.recipe.catRow", i + 1, title, summary.id(), summary.count())
                    : ReceiptText.t("minesystem.receipt.recipe.catRowBlocks", i + 1, title, summary.id(), summary.count(), blocks);
            receipt.row(row);
        }
        for (String notice : coverage) receipt.note(RecipeQuery.noteLine(notice));
        return receipt.build();
    }

    /** Renders a single indexed recipe with its category, all usable catalyst blocks, and optional raw JEI layout. */
    static String renderSingle(RecipeQuery.Recipe recipe, int index, int total, List<String> coverage,
                               RecipeQuery.Value output, RecipeQuery.Value ingredient, boolean detail,
                               java.util.function.Function<String, String> names) {
        String canonical = RecipeQuery.canonicalCategory(recipe.type());
        String title = categoryTitle(canonical, recipe.label());
        String blocks = formatCatalysts(effectiveCatalysts(recipe), names);
        Receipt receipt = Receipt.of(ReceiptText.t("minesystem.receipt.recipe.singleHead",
                head(total, output, ingredient, names), index));
        receipt.row(blocks.isEmpty()
                ? ReceiptText.t("minesystem.receipt.recipe.groupHead", title, canonical)
                : ReceiptText.t("minesystem.receipt.recipe.groupHeadBlocks", title, canonical, blocks));
        boolean partial = appendRecipeLine(receipt, recipe, index, detail, names);
        if (partial) receipt.note(ReceiptText.t("minesystem.receipt.recipe.note.partial"));
        for (String notice : coverage) receipt.note(RecipeQuery.noteLine(notice));
        return detail ? capDetail(receipt.build()) : receipt.build();
    }

    static String render(List<RecipeQuery.Recipe> matches, List<String> coverage,
                         RecipeQuery.Value output, RecipeQuery.Value ingredient, Pagination page) {
        return render(matches, coverage, output, ingredient, page, false);
    }

    /**
     * Recipes grouped by crafting category with all usable catalyst blocks listed once per group
     * header, followed by compact rows (inputs, outputs, chance hints, stock), notes and next-page line.
     *
     * <p>Raw JEI layouts and recipe IDs are evidence for debugging the reader, so they come only with
     * {@code detail}, including recipes whose I/O is otherwise unreadable.
     */
    static String render(List<RecipeQuery.Recipe> matches, List<String> coverage,
                         RecipeQuery.Value output, RecipeQuery.Value ingredient, Pagination page, boolean detail) {
        return render(matches, coverage, output, ingredient, page, detail, KnowledgeSupport::displayName);
    }

    /** Names are injectable so receipt regressions do not bootstrap the game registry. */
    static String render(List<RecipeQuery.Recipe> matches, List<String> coverage,
                         RecipeQuery.Value output, RecipeQuery.Value ingredient, Pagination page, boolean detail,
                         java.util.function.Function<String, String> names) {
        return render(matches, coverage, output, ingredient, page, detail, names, "");
    }

    static String render(List<RecipeQuery.Recipe> matches, List<String> coverage,
                         RecipeQuery.Value output, RecipeQuery.Value ingredient, Pagination page, boolean detail,
                         java.util.function.Function<String, String> names, String categoryFilter) {
        if (matches.isEmpty()) {
            return RecipeQuery.formatNoMatch(output, ingredient, coverage, names);
        }
        Map<String, LinkedHashSet<String>> groupCatalysts = new LinkedHashMap<>();
        Map<String, String> groupLabels = new LinkedHashMap<>();
        for (RecipeQuery.Recipe r : matches) {
            String canonical = RecipeQuery.canonicalCategory(r.type());
            groupCatalysts.computeIfAbsent(canonical, ignored -> new LinkedHashSet<>()).addAll(effectiveCatalysts(r));
            if (!r.label().isBlank()) groupLabels.putIfAbsent(canonical, r.label());
        }
        String heading = categoryFilter != null && !categoryFilter.isBlank()
                ? ReceiptText.t("minesystem.receipt.recipe.head.filtered",
                head(matches.size(), output, ingredient, names), categoryFilter)
                : head(matches.size(), output, ingredient, names);
        Receipt receipt = Receipt.of(heading);
        int number = Math.max(0, Math.min(page.offset(), matches.size()));
        boolean partial = false;
        String currentGroup = null;
        for (RecipeQuery.Recipe recipe : page.window(matches)) {
            number++;
            String canonical = RecipeQuery.canonicalCategory(recipe.type());
            if (!canonical.equals(currentGroup)) {
                currentGroup = canonical;
                String title = categoryTitle(canonical, groupLabels.getOrDefault(canonical, recipe.label()));
                String blocks = formatCatalysts(List.copyOf(groupCatalysts.getOrDefault(canonical, new LinkedHashSet<>())), names);
                String groupLine = blocks.isEmpty()
                        ? ReceiptText.t("minesystem.receipt.recipe.groupHead", title, canonical)
                        : ReceiptText.t("minesystem.receipt.recipe.groupHeadBlocks", title, canonical, blocks);
                if (detail) receipt.raw(groupLine);
                else receipt.row(groupLine);
            }
            partial |= appendRecipeLine(receipt, recipe, number, detail, names);
        }
        if (partial) receipt.note(ReceiptText.t("minesystem.receipt.recipe.note.partial"));
        for (String notice : coverage) receipt.note(RecipeQuery.noteLine(notice));
        receipt.next(page.note(matches.size()));
        return detail ? capDetail(receipt.build()) : receipt.build();
    }

    private static boolean appendRecipeLine(Receipt receipt, RecipeQuery.Recipe recipe, int number, boolean detail,
                                            java.util.function.Function<String, String> names) {
        String inputs = recipe.inputs().isEmpty() ? ReceiptText.t("minesystem.receipt.recipe.noInputs") : joinSlots(recipe.inputs(), names);
        String outputs = recipe.outputs().isEmpty() ? "?" : joinSlots(recipe.outputs(), names);
        StringBuilder line = new StringBuilder(ReceiptText.t("minesystem.receipt.recipe.groupRow", number, inputs, outputs));
        List<String> hints = outputHints(recipe);
        if (!hints.isEmpty()) line.append(ReceiptText.t("minesystem.receipt.recipe.hint", String.join(ReceiptText.t("minesystem.receipt.sep"), hints)));
        line.append(itemShortfall(recipe));
        boolean incomplete = !recipe.inputsComplete() || !recipe.outputsComplete();
        if (incomplete) line.append(" *");
        if (detail && recipe.recipeId() != null) line.append(" {id: ").append(recipe.recipeId()).append('}');
        if (detail) receipt.raw(line.toString());
        else receipt.row(line.toString());
        if (detail) {
            for (String raw : RecipeQuery.describeRawLayouts(recipe.rawLayouts())) receipt.raw(raw);
        }
        return incomplete;
    }

    /**
     * Total size bound for a detail=true result. Normal-mode output is at most 40 rows of 240 code
     * points (~9.6k) plus head, notes and the page line, so 12,000 chars keeps detail within roughly
     * the normal worst case instead of the 55k-char result seen in a real log.
     */
    static final int MAX_DETAIL_CHARS = 12_000;

    /** Cuts at a line boundary and says how to get the rest; text within the cap is returned as is. */
    static String capDetail(String text) {
        if (text.length() <= MAX_DETAIL_CHARS) return text;
        int cut = text.lastIndexOf('\n', MAX_DETAIL_CHARS);
        if (cut <= 0) cut = MAX_DETAIL_CHARS;
        return text.substring(0, cut) + "\n" + ReceiptText.t("minesystem.receipt.recipe.detailTruncated", MAX_DETAIL_CHARS);
    }

    private static String head(int count, RecipeQuery.Value output, RecipeQuery.Value ingredient,
                               java.util.function.Function<String, String> names) {
        if (output != null && ingredient != null)
            return ReceiptText.t("minesystem.receipt.recipe.head.both", RecipeQuery.label(output, names), RecipeQuery.label(ingredient, names), count);
        if (output != null) return ReceiptText.t("minesystem.receipt.recipe.head.output", RecipeQuery.label(output, names), count);
        if (ingredient != null) return ReceiptText.t("minesystem.receipt.recipe.head.ingredient", RecipeQuery.label(ingredient, names), count);
        return ReceiptText.t("minesystem.receipt.recipe.head.any", count);
    }

    /** Where the recipe happens: its catalyst block if JEI named one, otherwise its type's station. */
    private static String stationOf(RecipeQuery.Recipe recipe, java.util.function.Function<String, String> names) {
        return recipe.station().isBlank() ? station(RecipeOutputs.pathOf(recipe.type()))
                : names.apply(recipe.station());
    }

    private static final int MAX_HINTS = 2;
    private static final int MAX_HINT_CODE_POINTS = 40;
    private static final java.util.regex.Pattern HINT = java.util.regex.Pattern.compile(
            "(?iu)(\\d\\s*%|\\d+\\s*/\\s*\\d+|chance|probab|概率|几率|機率|幾率)");

    /**
     * What JEI's output slots say beyond the item itself - a chance, an "x1-3" - taken from their
     * tooltip lines. Only lines that look like a chance are kept, at most two, each short.
     */
    static List<String> outputHints(RecipeQuery.Recipe recipe) {
        LinkedHashSet<String> hints = new LinkedHashSet<>();
        for (RecipeQuery.RawLayout layout : recipe.rawLayouts()) for (RecipeQuery.RawSlot slot : layout.slots()) {
            if (!"OUTPUT".equalsIgnoreCase(slot.role()) || slot.tooltip() == null) continue;
            for (RecipeQuery.TooltipEntry entry : slot.tooltip().entries()) {
                if (!"text".equals(entry.kind())) continue;
                String text = entry.text().replaceAll("§.", "").trim();
                if (text.isEmpty() || !HINT.matcher(text).find()) continue;
                if (text.codePointCount(0, text.length()) > MAX_HINT_CODE_POINTS)
                    text = text.substring(0, text.offsetByCodePoints(0, MAX_HINT_CODE_POINTS - 1)) + "…";
                hints.add(text);
                if (hints.size() >= MAX_HINTS) return List.copyOf(hints);
            }
        }
        return List.copyOf(hints);
    }

    private static final int MAX_SLOT_CHOICES = 3;

    /** Slots with long alternative lists are cut to a few names, so one row stays one line. */
    private static String joinSlots(List<RecipeQuery.Slot> slots, java.util.function.Function<String, String> names) {
        List<String> descriptions = new ArrayList<>();
        for (RecipeQuery.Slot slot : slots) {
            if (slot.choices().size() <= MAX_SLOT_CHOICES) {
                descriptions.add(RecipeQuery.describe(slot, names));
                continue;
            }
            RecipeQuery.Slot shown = new RecipeQuery.Slot(slot.choices().subList(0, MAX_SLOT_CHOICES), slot.tag(), slot.complete());
            String text = RecipeQuery.describe(shown, names);
            descriptions.add(slot.tag() != null && !text.contains("(") ? text
                    : text + "…(" + slot.choices().size() + ")");
        }
        return String.join(" + ", descriptions);
    }

    private String cardFor(List<RecipeQuery.Recipe> matches, RecipeQuery.Value output,
                           RecipeQuery.Value ingredient, Pagination page, boolean detail) {
        String title = output != null ? display(output) + " 的做法" : display(ingredient) + " 能做什么";
        String icon = output != null && output.kind() == RecipeQuery.Kind.ITEM ? output.id() : "";
        LinkedHashSet<String> mods = new LinkedHashSet<>();
        if (output != null) mods.add(CardTags.modForItem(output.id()));
        if (ingredient != null) mods.add(CardTags.modForItem(ingredient.id()));
        List<KnowledgeCard.Section> sections = new ArrayList<>();
        for (RecipeQuery.Recipe recipe : page.window(matches)) {
            List<String> lines = new ArrayList<>(cardSlotLines(recipe, detail));
            String shortage = itemShortfall(recipe);
            if (!shortage.isEmpty()) lines.add(shortage);
            String blocks = formatCatalysts(effectiveCatalysts(recipe), KnowledgeSupport::displayName);
            if (!blocks.isEmpty()) lines.add("可用方块/催化物（工具，不是消耗材料）：" + blocks);
            if (!recipe.inputsComplete()) lines.add("输入槽位不完整");
            if (!recipe.outputsComplete()) lines.add("产物槽位不完整");
            mods.addAll(recipeModsForSnapshot(recipe));
            sections.add(KnowledgeCard.Section.of(cardRecipeLabel(recipe, detail), lines));
        }
        List<String> ways = otherWays(output, ingredient);
        if (!ways.isEmpty()) sections.add(KnowledgeCard.Section.of("其他用途／来源（非配方，不表示同时满足筛选）", ways));
        KnowledgeCard card = Cards.make(KnowledgeCard.KIND_RECIPE, title,
                "共 " + matches.size() + " 种做法", icon, "当前世界配方管理器与焦点 JEI 布局", sections,
                CardTags.authorTags(mods, List.of()));
        return Cards.postedNote(card);
    }

    static String cardRecipeLabel(RecipeQuery.Recipe recipe, boolean detail) {
        if (!detail) return recipe.type();
        return recipe.type() + "：" + (recipe.recipeId() == null ? "JEI 展示条目（无原生配方 ID）" : recipe.recipeId());
    }

    /** The actual card body projection is also exercised without publishing a card. */
    static List<String> cardSlotLines(RecipeQuery.Recipe recipe) {
        return cardSlotLines(recipe, false);
    }

    static List<String> cardSlotLines(RecipeQuery.Recipe recipe, boolean detail) {
        List<String> lines = new ArrayList<>();
        if (recipe.inputs().isEmpty()) lines.add("未提供可读取输入槽位");
        else for (RecipeQuery.Slot slot : recipe.inputs()) lines.add(RecipeQuery.describe(slot, KnowledgeSupport::displayName));
        if (detail) lines.addAll(RecipeQuery.describeRawLayouts(recipe.rawLayouts()));
        for (RecipeQuery.Slot slot : recipe.outputs()) lines.add("→ " + RecipeQuery.describe(slot, KnowledgeSupport::displayName));
        return List.copyOf(lines);
    }

    private static String itemShortfall(RecipeQuery.Recipe recipe) {
        if (!recipe.inputsComplete()) return "";
        InventoryView view = INVENTORY.get();
        Map<String, Integer> inventory;
        if (view != null) inventory = view.counts();
        else {
            // No snapshot (direct render callers): read live, which is only valid on the client thread.
            Minecraft minecraft = Minecraft.getInstance();
            inventory = minecraft == null ? null : inventoryCounts(minecraft);
        }
        if (inventory == null) return "";
        return RecipeQuery.itemShortfall(recipe.inputs(), inventory);
    }

    /** Player inventory counts by item id, or null without a player. Client thread only (mutable state). */
    private static Map<String, Integer> inventoryCounts(Minecraft minecraft) {
        if (minecraft == null || minecraft.player == null) return null;
        Map<String, Integer> inventory = new LinkedHashMap<>();
        var items = minecraft.player.getInventory();
        for (int i = 0; i < items.getContainerSize(); i++) {
            ItemStack stack = items.getItem(i);
            if (!stack.isEmpty()) inventory.merge(KnowledgeSupport.idOf(stack), stack.getCount(), Integer::sum);
        }
        return inventory;
    }

    private static List<String> otherWays(RecipeQuery.Value output, RecipeQuery.Value ingredient) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (output != null && output.kind() == RecipeQuery.Kind.ITEM) ids.add(output.id());
        if (ingredient != null && ingredient.kind() == RecipeQuery.Kind.ITEM) ids.add(ingredient.id());
        LinkedHashSet<String> lines = new LinkedHashSet<>();
        for (String id : ids) for (RecipeWays.Way way : RecipeWays.forItem(id)) {
            lines.add(KnowledgeSupport.displayName(id) + "： [" + way.station() + "] " + way.description());
        }
        return List.copyOf(lines);
    }

    /** One "also" line per queried item: fuel, compost, repair and tag uses, outside the recipe filter. */
    private static String withOtherWays(String text, RecipeQuery.Value output, RecipeQuery.Value ingredient) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (output != null && output.kind() == RecipeQuery.Kind.ITEM) ids.add(output.id());
        if (ingredient != null && ingredient.kind() == RecipeQuery.Kind.ITEM) ids.add(ingredient.id());
        StringBuilder result = new StringBuilder(text);
        for (String id : ids) {
            List<String> parts = new ArrayList<>();
            for (RecipeWays.Way way : RecipeWays.forItem(id)) {
                parts.add(ReceiptText.t("minesystem.receipt.recipe.way", way.station(), way.description()));
            }
            if (parts.isEmpty()) continue;
            String line = ReceiptText.t("minesystem.receipt.recipe.ways", KnowledgeSupport.displayName(id),
                    String.join(ReceiptText.t("minesystem.receipt.sep"), parts));
            result.append('\n').append(Receipt.bound(line));
        }
        return result.toString();
    }

    private static String display(RecipeQuery.Value value) {
        return RecipeQuery.label(value, KnowledgeSupport::displayName);
    }

    private static List<String> recipeModsForSnapshot(RecipeQuery.Recipe recipe) {
        LinkedHashSet<String> mods = new LinkedHashSet<>();
        for (RecipeQuery.Slot slot : recipe.inputs()) for (RecipeQuery.Value value : slot.choices()) {
            if (value.kind() != RecipeQuery.Kind.OTHER) mods.add(CardTags.modForItem(value.id()));
        }
        for (RecipeQuery.Slot slot : recipe.outputs()) for (RecipeQuery.Value value : slot.choices()) {
            if (value.kind() != RecipeQuery.Kind.OTHER) mods.add(CardTags.modForItem(value.id()));
        }
        mods.add(CardTags.modForItem(recipe.type()));
        if (mods.size() > 1) mods.remove("unknown");
        return List.copyOf(mods);
    }

    /** Registry identities establish the mods involved; shared tag namespaces do not. */
    static List<String> recipeMods(String outputId, String type, List<Slot> slots) {
        LinkedHashSet<String> mods = new LinkedHashSet<>();
        mods.add(CardTags.modForItem(outputId));
        mods.add(CardTags.modForItem(type));
        for (Slot slot : slots) for (String item : slot.items()) mods.add(CardTags.modForItem(item));
        if (mods.size() > 1) mods.remove("unknown");
        return List.copyOf(mods);
    }

    /** Renders a legacy item slot, preferring its exact tag. */
    static String describe(Slot slot) {
        return withAmount(slot.tag() == null ? describeOptions(slot) : slot.tag(), slot.count());
    }

    private static String describeOptions(Slot slot) {
        List<String> items = slot.items();
        if (items.isEmpty()) return "?";
        StringBuilder result = new StringBuilder(KnowledgeSupport.displayName(items.get(0)));
        int shown = Math.min(items.size(), MAX_ALTERNATIVES);
        for (int i = 1; i < shown; i++) result.append(" / ").append(KnowledgeSupport.displayName(items.get(i)));
        if (items.size() > shown) result.append("…(").append(items.size()).append(")");
        return result.toString();
    }

    static String withAmount(String options, int count) { return count > 1 ? options + " x" + count : options; }

    static boolean usesIngredient(RecipeQuery.Recipe recipe, RecipeQuery.Value ingredient) {
        for (RecipeQuery.Slot slot : recipe.inputs()) if (slot.matches(ingredient)) return true;
        return false;
    }

    /** Reads the current cache on the client thread; never scans or touches recipes here. */
    private NativeScan scanNative(PreparedNative prepared) {
        return scanNative(prepared, currentWorld());
    }

    /**
     * Pure cache read against a world/revision observed earlier on the client thread, so the agent
     * worker can call it without touching {@code Minecraft.level} or the cache lifecycle observer.
     */
    private NativeScan scanNative(PreparedNative prepared, WorldRevision current) {
        if (current == null) return null;
        if (prepared != null && (prepared.capture().level() != current.level()
                || prepared.capture().revision() != current.revision())) return null;
        // Never join a worker's in-flight scan here: this method must stay cheap.
        return NATIVE_CACHE.read(current.level(), current.revision(), prepared == null ? null : prepared.scan());
    }

    /** Builds the native index on the agent worker from references copied on the client thread. */
    private static PreparedNative prepareNativeScan() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.isSameThread()) return null;
        Capture capture = KnowledgeSupport.onClientThread(RecipeTool::capture, null);
        if (capture == null) return null;
        NativeScan scan = NATIVE_CACHE.get(capture.level(), capture.revision(),
                () -> buildNativeScan(capture), NativeScan::reusable);
        return scan == null ? null : new PreparedNative(capture, scan);
    }

    /** Current owner/revision only: a query must not copy the recipe list or read registries. */
    private static WorldRevision currentWorld() {
        Minecraft minecraft = Minecraft.getInstance();
        long revision = REVISION.get();
        Object level = minecraft == null ? null : minecraft.level;
        if (!NATIVE_CACHE.observe(level, revision, () -> {
            Minecraft live = Minecraft.getInstance();
            return live == null ? null : live.level;
        }, REVISION::get)) return null;
        return level == null ? null : new WorldRevision(level, revision);
    }

    /** Client-thread capture is limited to world/revision and references needed by the worker scan. */
    private static Capture capture() {
        Minecraft minecraft = Minecraft.getInstance();
        long revision = REVISION.get();
        if (minecraft == null || minecraft.level == null) {
            NATIVE_CACHE.observe(null, revision, () -> {
                Minecraft live = Minecraft.getInstance();
                return live == null ? null : live.level;
            }, REVISION::get);
            return null;
        }
        Object level = minecraft.level;
        RegistryAccess registries = minecraft.level.registryAccess();
        List<Recipe<?>> recipes = java.util.Collections.unmodifiableList(
                new ArrayList<>(minecraft.level.getRecipeManager().getRecipes()));
        if (!NATIVE_CACHE.observe(level, revision, () -> {
            Minecraft live = Minecraft.getInstance();
            return live == null ? null : live.level;
        }, REVISION::get)) return null;
        return new Capture(level, revision, registries, recipes);
    }

    private static NativeScan buildNativeScan(Capture capture) {
        long started = System.nanoTime();
        RegistryAccess registries = capture.registries();
        TagIndex tagIndex = buildTagIndex(registries);
        Map<String, String> tags = tagIndex.byMembers();
        Map<String, Integer> unreadable = new LinkedHashMap<>();
        Map<String, Integer> failures = new LinkedHashMap<>();
        List<RecipeQuery.Recipe> recipes = new ArrayList<>();
        int total = 0;
        boolean complete = true;
        for (Recipe<?> recipe : capture.recipes()) {
            total++;
            String type = recipe == null ? "unknown" : safeType(() -> RecipeOutputs.typeOf(recipe));
            try {
                RecipeOutputs.Output output = RecipeOutputs.of(recipe, registries);
                if (output.isEmpty()) {
                    unreadable.merge(type, 1, Integer::sum);
                    complete = false;
                    continue;
                }
                List<RecipeQuery.Slot> inputs = new ArrayList<>();
                boolean inputsComplete = true;
                try {
                    List<Ingredient> ingredients = recipe.getIngredients();
                    if (ingredients == null) {
                        inputsComplete = false;
                        complete = false;
                    } else for (Ingredient ingredient : ingredients) {
                        if (ingredient == null) {
                            inputsComplete = false;
                            complete = false;
                            continue;
                        }
                        if (ingredient.isEmpty()) continue;
                        RecipeQuery.Slot slot = nativeSlot(ingredient, tags);
                        if (slot == null) {
                            inputsComplete = false;
                            complete = false;
                        } else inputs.add(slot);
                    }
                } catch (Throwable t) {
                    inputsComplete = false;
                    complete = false;
                    failures.merge(type, 1, Integer::sum);
                }
                List<RecipeQuery.Slot> outputs = new ArrayList<>();
                boolean outputsComplete = output.complete();
                for (ItemStack stack : output.stacks()) {
                    if (stack == null || stack.isEmpty()) {
                        outputsComplete = false;
                        continue;
                    }
                    String id = KnowledgeSupport.idOf(stack);
                    if (!id.isEmpty()) outputs.add(new RecipeQuery.Slot(List.of(
                            new RecipeQuery.Value(RecipeQuery.Kind.ITEM, id, stack.getCount())), null, true));
                    else outputsComplete = false;
                }
                if (outputs.isEmpty()) {
                    unreadable.merge(type, 1, Integer::sum);
                    complete = false;
                    continue;
                }
                if (!outputsComplete) {
                    unreadable.merge(type, 1, Integer::sum);
                    complete = false;
                }
                ResourceLocation id = recipe.getId();
                String recipeId = id == null ? null : id.toString();
                String identity = recipeId == null ? "native-ephemeral:" + type + ":" + total : "recipe:" + recipeId;
                recipes.add(new RecipeQuery.Recipe(identity, recipeId, type, "",
                        RecipeQuery.fold(inputs), outputs, "", inputsComplete, outputsComplete, false, List.of()));
            } catch (Throwable t) {
                complete = false;
                failures.merge(type, 1, Integer::sum);
                LOGGER.debug("[minesystem] native recipe of type {} unreadable: {}",
                        type, t.getClass().getSimpleName());
            }
        }
        boolean readsComplete = complete && failures.isEmpty() && unreadable.isEmpty();
        // Kept even when some recipes could not be read: which ones cannot is a property of the loaded
        // recipes, not of the moment, so reading them again gives the same answer - the notes about them
        // come from this scan either way. Only a tag index read before tags were loaded is not kept.
        boolean reusable = tagIndex.complete();
        LOGGER.info("[minesystem] recipe index built: {} recipes, {} readable, in {} ms on {}", total, recipes.size(),
                (System.nanoTime() - started) / 1_000_000L, Thread.currentThread().getName());
        return new NativeScan(List.copyOf(recipes), Map.copyOf(unreadable), Map.copyOf(failures),
                tags.size(), total, tagIndex.complete(), readsComplete, reusable);
    }

    private static RecipeQuery.Slot nativeSlot(Ingredient ingredient, Map<String, String> tags) {
        List<String> ids = new ArrayList<>();
        for (ItemStack option : ingredient.getItems()) {
            String id = KnowledgeSupport.idOf(option);
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        }
        if (ids.isEmpty()) return null;
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String::compareTo);
        String tag = tags.get(String.join(",", sorted));
        List<RecipeQuery.Value> values = new ArrayList<>();
        for (ItemStack option : ingredient.getItems()) {
            String id = KnowledgeSupport.idOf(option);
            if (id.isEmpty()) continue;
            boolean exists = values.stream().anyMatch(value -> value.id().equals(id));
            if (!exists) values.add(new RecipeQuery.Value(RecipeQuery.Kind.ITEM, id, Math.max(1, option.getCount())));
        }
        return new RecipeQuery.Slot(values, tag, true);
    }

    /** Invalidates the native snapshot after recipe or tag revision changes. */
    public static void invalidate() {
        NATIVE_CACHE.invalidate(() -> REVISION.updateAndGet(RecipeQuery::nextRevision));
    }
    static long revision() { return REVISION.get(); }

    public static String diagnose() {
        return KnowledgeSupport.onClientThread(() -> {
            NativeScan scan = new RecipeTool().scanNative(null);
            return scan == null ? "当前配方索引尚未准备完成；请先执行一次配方查询。" : diagnose(scan);
        }, "配方诊断暂不可用。");
    }

    private static String diagnose(NativeScan scan) {
        StringBuilder result = new StringBuilder();
        result.append("当前世界原版配方管理器：").append(scan.totalRecipes()).append(" 条；可读取主产物的配方 ")
                .append(scan.recipes().size()).append(" 条；物品标签 ").append(scan.tags()).append(" 个。\n");
        result.append("这是当前运行时主产物索引，不是完整配方审计；JEI 只在具体查询焦点下读取，不全局扫描。\n");
        if (scan.unreadable().isEmpty()) result.append("原版读取未发现主产物为空的条目。\n");
        else {
            result.append("原版主产物无法读取（按类型）：\n");
            for (Map.Entry<String, Integer> entry : new TreeMap<>(scan.unreadable()).entrySet()) {
                result.append("- ").append(entry.getKey()).append(" ").append(entry.getValue()).append(" 条\n");
            }
        }
        if (!scan.failures().isEmpty()) {
            result.append("读取异常（按类型）：\n");
            for (Map.Entry<String, Integer> entry : new TreeMap<>(scan.failures()).entrySet()) {
                result.append("- ").append(entry.getKey()).append(" ").append(entry.getValue()).append(" 条\n");
            }
        }
        result.append("JEI 只采集槽位当前展示项的 tooltip；类别热区和自绘内容读不到。");
        return result.toString().trim();
    }

    static String station(String type) {
        if (type == null) return ReceiptText.t("minesystem.receipt.station.unknown");
        return switch (type) {
            case "crafting" -> ReceiptText.t("minesystem.receipt.station.crafting");
            case "smelting" -> ReceiptText.t("minesystem.receipt.station.smelting");
            case "blasting" -> ReceiptText.t("minesystem.receipt.station.blasting");
            case "smoking" -> ReceiptText.t("minesystem.receipt.station.smoking");
            case "campfire_cooking" -> ReceiptText.t("minesystem.receipt.station.campfire");
            case "stonecutting" -> ReceiptText.t("minesystem.receipt.station.stonecutting");
            case "smithing" -> ReceiptText.t("minesystem.receipt.station.smithing");
            default -> type.startsWith("crafting_special_") ? ReceiptText.t("minesystem.receipt.station.craftingSpecial") : type;
        };
    }

    /** The historical item-only fold contract remains available to its existing callers. */
    static List<Slot> foldSlots(List<Slot> perCell) {
        Map<String, Slot> distinct = new LinkedHashMap<>();
        if (perCell == null) return new ArrayList<>();
        for (Slot slot : perCell) {
            if (slot == null) continue;
            distinct.merge(slot.key(), slot, (existing, fresh) -> existing.plusOne());
        }
        return new ArrayList<>(distinct.values());
    }

    private static TagIndex buildTagIndex(RegistryAccess registries) {
        Map<String, String> byMembers = new LinkedHashMap<>();
        boolean[] complete = {true};
        try {
            Registry<Item> items = registries.registryOrThrow(Registries.ITEM);
            try (Stream<TagKey<Item>> names = items.getTagNames()) {
                names.forEach(tag -> {
                    try {
                        var named = items.getTag(tag).orElse(null);
                        if (named == null) {
                            complete[0] = false;
                            return;
                        }
                        if (named.size() < 2) return;
                        List<String> ids = new ArrayList<>();
                        for (Holder<Item> holder : named) {
                            String id = KnowledgeSupport.idOf(holder.value());
                            if (!id.isEmpty()) ids.add(id);
                            else complete[0] = false;
                        }
                        if (ids.size() < 2) return;
                        ids.sort(String::compareTo);
                        byMembers.merge(String.join(",", ids), "#" + tag.location(), RecipeTool::preferTag);
                    } catch (Throwable failure) {
                        complete[0] = false;
                    }
                });
            }
        } catch (Throwable failure) {
            complete[0] = false;
            LOGGER.warn("[minesystem] tag index unavailable: {}", failure.getClass().getSimpleName());
        }
        return new TagIndex(Map.copyOf(byMembers), complete[0]);
    }

    private static String preferTag(String current, String candidate) {
        int currentRank = tagRank(current);
        int candidateRank = tagRank(candidate);
        if (candidateRank != currentRank) return candidateRank < currentRank ? candidate : current;
        if (candidate.length() != current.length()) return candidate.length() < current.length() ? candidate : current;
        return candidate.compareTo(current) < 0 ? candidate : current;
    }

    private static int tagRank(String tag) {
        if (tag.startsWith("#minecraft:")) return 0;
        if (tag.startsWith("#forge:")) return 1;
        if (tag.startsWith("#c:")) return 2;
        return 3;
    }

    private static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) return "auto";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "categories", "category", "summary", "index" -> "categories";
            case "recipes", "list", "all" -> "recipes";
            default -> "auto";
        };
    }

    private static int intArg(JsonObject args, String key, int fallback) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return fallback;
        try { return args.get(key).getAsInt(); }
        catch (Exception ignored) { return fallback; }
    }

    private static boolean flag(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return false;
        try { return args.get(key).getAsBoolean(); }
        catch (Exception ignored) { return false; }
    }

    private static String str(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return "";
        try { return args.get(key).getAsString().trim(); }
        catch (Exception ignored) { return ""; }
    }
}
