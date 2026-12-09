package com.minesystem.knowledge;

import com.minesystem.client.reference.JeiReferenceSearch.FilterTextAccess;
import static com.minesystem.client.reference.JeiReferenceSearch.withFilterText;
import com.mojang.logging.LogUtils;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Client-thread adapter from JEI focus/layout APIs to the immutable JEI-free recipe model. */
public final class JeiLayoutReader {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_CATALYSTS_CAPTURED = 64;
    private static volatile IJeiRuntime runtime;

    private JeiLayoutReader() { }

    static void attach(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        RecipeTool.invalidate();
        LOGGER.info("[minesystem] JEI attached; query-scoped recipe layouts are available");
    }

    static void detach() {
        runtime = null;
        RecipeTool.invalidate();
    }

    static boolean ready() { return runtime != null; }

    /** Filtered item registry identities; stacks are discarded before returning to the caller. */
    public static List<String> filteredItemIds(String query) {
        IJeiRuntime jei = clientRuntime();
        if (jei == null) return null;
        var filter = jei.getIngredientFilter();
        if (filter == null) return null;
        return withFilterText(access(filter), query,
                () -> filter.getFilteredIngredients(VanillaTypes.ITEM_STACK),
                stacks -> registryIds(stacks, stack -> {
                    if (stack == null || stack.isEmpty()) return null;
                    ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                    return id == null ? null : id.toString();
                }));
    }

    /** Filtered block identities derived only from BlockItem stacks and the exact underlying block. */
    public static List<String> filteredBlockIds(String query) {
        IJeiRuntime jei = clientRuntime();
        if (jei == null) return null;
        var filter = jei.getIngredientFilter();
        if (filter == null) return null;
        return withFilterText(access(filter), query,
                () -> filter.getFilteredIngredients(VanillaTypes.ITEM_STACK),
                stacks -> registryIds(stacks, stack -> {
                    if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
                        return null;
                    }
                    ResourceLocation id = ForgeRegistries.BLOCKS.getKey(blockItem.getBlock());
                    return id == null ? null : id.toString();
                }));
    }

    /** Filtered fluid registry identities; no amount or fluid-stack payload escapes this bridge. */
    public static List<String> filteredFluidIds(String query) {
        IJeiRuntime jei = clientRuntime();
        if (jei == null) return null;
        var filter = jei.getIngredientFilter();
        if (filter == null) return null;
        return withFilterText(access(filter), query,
                () -> filter.getFilteredIngredients(ForgeTypes.FLUID_STACK),
                stacks -> registryIds(stacks, stack -> {
                    if (stack == null || stack.isEmpty()) return null;
                    ResourceLocation id = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
                    return id == null ? null : id.toString();
                }));
    }

    private static FilterTextAccess access(mezz.jei.api.runtime.IIngredientFilter filter) {
        return new FilterTextAccess() {
            @Override public String getFilterText() { return filter.getFilterText(); }
            @Override public void setFilterText(String text) { filter.setFilterText(text); }
        };
    }

    private static <T> List<String> registryIds(List<T> ingredients,
                                                 java.util.function.Function<T, String> identity) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (T ingredient : ingredients) {
            String id = identity.apply(ingredient);
            if (id != null && !id.isBlank()) unique.add(id);
        }
        return List.copyOf(unique);
    }

    private static void requireClientThread() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !minecraft.isSameThread()) {
            throw new IllegalStateException("JEI recipe queries must run on the client thread");
        }
    }

    private static IJeiRuntime clientRuntime() {
        requireClientThread();
        return runtime;
    }


    /** Performs the whole focused lookup in one pass (tests/callers that do not slice). */
    static JeiRecipes.QueryResult readIds(RecipeQuery.Value target, boolean outputFocus) {
        JeiRecipes.SlicedQuery session = begin(target, outputFocus, null);
        if (session == null) return null;
        while (!session.step(Long.MAX_VALUE)) { }
        return session.result();
    }

    /** Lightweight focus-scoped category summary (counts + full catalysts, zero layout creation). */
    static JeiRecipes.CategoryResult readCategories(RecipeQuery.Value target, boolean outputFocus) {
        JeiRecipes.SlicedCategoryQuery session = beginCategories(target, outputFocus);
        if (session == null) return null;
        while (!session.step(Long.MAX_VALUE)) { }
        return session.result();
    }

    /** Creates a resumable sliced category-summary read (1 category per unit, zero layout creation). */
    static JeiRecipes.SlicedCategoryQuery beginCategories(RecipeQuery.Value target, boolean outputFocus) {
        requireClientThread();
        IJeiRuntime jei = runtime;
        if (jei == null) return null;
        IRecipeManager manager = jei.getRecipeManager();
        if (manager == null) return JeiRecipes.SlicedCategoryQuery.finished(new JeiRecipes.CategoryResult(List.of(),
                List.of(ReceiptText.t("minesystem.receipt.jei.noManager"))));

        RecipeIngredientRole role = outputFocus ? RecipeIngredientRole.OUTPUT : RecipeIngredientRole.INPUT;
        IFocus<?> focus = makeFocus(jei, target, role);
        if (focus == null) return JeiRecipes.SlicedCategoryQuery.finished(new JeiRecipes.CategoryResult(List.of(),
                List.of(ReceiptText.t("minesystem.receipt.jei.noFocus"))));
        return new CategorySession(manager, focus);
    }

    private static final class CategorySession implements JeiRecipes.SlicedCategoryQuery {
        private final IRecipeManager manager;
        private final IFocus<?> focus;
        private final List<RecipeQuery.CategorySummary> summaries = new ArrayList<>();
        private final Map<String, Integer> failures = new LinkedHashMap<>();
        private final SlicedWork work = new SlicedWork(this::unit);
        private java.util.Iterator<IRecipeCategory<?>> categories;
        private JeiRecipes.CategoryResult result;

        CategorySession(IRecipeManager manager, IFocus<?> focus) {
            this.manager = manager;
            this.focus = focus;
        }

        @Override public boolean step(long budgetNanos) {
            requireClientThread();
            try {
                return work.step(budgetNanos);
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] focused JEI category lookup failed: {}", t.toString());
                result = new JeiRecipes.CategoryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.failed")));
                return true;
            }
        }

        @Override public JeiRecipes.CategoryResult result() {
            return result;
        }

        private boolean unit() {
            if (categories == null) {
                try {
                    categories = manager.createRecipeCategoryLookup().limitFocus(List.of(focus)).get()
                            .<IRecipeCategory<?>>map(c -> c).toList().iterator();
                } catch (Throwable t) {
                    failures.merge("JEI", 1, Integer::sum);
                    LOGGER.warn("[minesystem] JEI focus category lookup failed: {}", t.toString());
                    categories = java.util.Collections.<IRecipeCategory<?>>emptyList().iterator();
                }
            } else if (categories.hasNext()) {
                IRecipeCategory<?> category = categories.next();
                String categoryId = category.getRecipeType().getUid().toString();
                try {
                    RecipeQuery.CategorySummary summary = summarizeCategory(manager, focus, category, categoryId);
                    if (summary != null && summary.count() > 0) summaries.add(summary);
                } catch (Throwable t) {
                    failures.merge(categoryId, 1, Integer::sum);
                    LOGGER.debug("[minesystem] JEI category summary {} unreadable: {}", categoryId, t.toString());
                }
            }
            boolean finished = categories != null && !categories.hasNext();
            if (finished) result = new JeiRecipes.CategoryResult(summaries, failureNotices(failures, 0));
            return finished;
        }
    }

    private static <T> RecipeQuery.CategorySummary summarizeCategory(IRecipeManager manager, IFocus<?> focus,
                                                                     IRecipeCategory<T> category, String categoryId) {
        RecipeType<T> type = category.getRecipeType();
        List<T> focused = manager.createRecipeLookup(type).limitFocus(List.of(focus)).get().toList();
        if (focused.isEmpty()) return null;
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        int ephemeral = 0;
        for (T recipe : focused) {
            String recipeId = extractRecipeId(category, recipe);
            if (recipeId != null) ids.add(recipeId);
            else ephemeral++;
        }
        List<String> catalysts = allCatalysts(manager, type);
        String label = safeCategoryTitle(category);
        return new RecipeQuery.CategorySummary(categoryId, label, ids.size() + ephemeral,
                catalysts, List.copyOf(ids), ephemeral);
    }

    /** Creates a resumable focused read; call on the client thread, then drive with step(budget). */
    static JeiRecipes.SlicedQuery begin(RecipeQuery.Value target, boolean outputFocus) {
        return begin(target, outputFocus, null);
    }

    /** Creates a resumable focused read optionally filtered to a set of category UIDs. */
    static JeiRecipes.SlicedQuery begin(RecipeQuery.Value target, boolean outputFocus, Set<String> allowedCategories) {
        requireClientThread();
        IJeiRuntime jei = runtime;
        if (jei == null) return null;
        IRecipeManager manager = jei.getRecipeManager();
        if (manager == null) return JeiRecipes.SlicedQuery.finished(new JeiRecipes.QueryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.noManager"))));

        RecipeIngredientRole role = outputFocus ? RecipeIngredientRole.OUTPUT : RecipeIngredientRole.INPUT;
        IFocus<?> focus = makeFocus(jei, target, role);
        if (focus == null) return JeiRecipes.SlicedQuery.finished(new JeiRecipes.QueryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.noFocus"))));
        IFocusGroup group = jei.getJeiHelpers().getFocusFactory().createFocusGroup(List.of(focus));
        return new Session(jei, manager, focus, group, target, outputFocus, allowedCategories);
    }

    private static IFocus<?> makeFocus(IJeiRuntime jei, RecipeQuery.Value target, RecipeIngredientRole role) {
        if (target.kind() == RecipeQuery.Kind.ITEM) {
            var item = KnowledgeSupport.byId(target.id());
            return item == null ? null : jei.getJeiHelpers().getFocusFactory()
                    .createFocus(role, VanillaTypes.ITEM_STACK, new ItemStack(item));
        }
        if (target.kind() == RecipeQuery.Kind.FLUID) {
            ResourceLocation id = ResourceLocation.tryParse(target.id());
            var fluid = id == null ? null : ForgeRegistries.FLUIDS.getValue(id);
            if (fluid == null || fluid == net.minecraft.world.level.material.Fluids.EMPTY) return null;
            return jei.getJeiHelpers().getFocusFactory()
                    .createFocus(role, ForgeTypes.FLUID_STACK, new FluidStack(fluid, Math.max(1, target.amount())));
        }
        return null;
    }

    /** Resumable focused read: one unit = the category list, one category's lookup, or one recipe layout. */
    private static final class Session implements JeiRecipes.SlicedQuery {
        private final IJeiRuntime jei;
        private final IRecipeManager manager;
        private final IFocus<?> focus;
        private final IFocusGroup group;
        private final RecipeQuery.Value target;
        private final boolean outputFocus;
        private final Set<String> allowedCategories;
        private final List<RecipeQuery.Recipe> recipes = new ArrayList<>();
        private final Map<String, Integer> failures = new LinkedHashMap<>();
        private final int[] custom = {0};
        private final AtomicLong ephemeral = new AtomicLong();
        private final SlicedWork work = new SlicedWork(this::unit);
        private java.util.Iterator<IRecipeCategory<?>> categories;
        private CategoryWork<?> current;
        private JeiRecipes.QueryResult result;

        Session(IJeiRuntime jei, IRecipeManager manager, IFocus<?> focus, IFocusGroup group,
                RecipeQuery.Value target, boolean outputFocus, Set<String> allowedCategories) {
            this.jei = jei;
            this.manager = manager;
            this.focus = focus;
            this.group = group;
            this.target = target;
            this.outputFocus = outputFocus;
            this.allowedCategories = allowedCategories == null ? null : Set.copyOf(allowedCategories);
        }

        @Override public boolean step(long budgetNanos) {
            requireClientThread();
            try {
                return work.step(budgetNanos);
            } catch (Throwable t) {
                LOGGER.warn("[minesystem] focused JEI recipe lookup failed: {}", t.toString());
                result = new JeiRecipes.QueryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.failed")));
                return true;
            }
        }

        @Override public JeiRecipes.QueryResult result() {
            return result;
        }

        /** Runs one unit; returns true when nothing remains. */
        private boolean unit() {
            if (categories == null) {
                try {
                    categories = manager.createRecipeCategoryLookup().limitFocus(List.of(focus)).get()
                            .<IRecipeCategory<?>>map(c -> c).toList().iterator();
                } catch (Throwable t) {
                    failures.merge("JEI", 1, Integer::sum);
                    LOGGER.warn("[minesystem] JEI focus lookup failed: {}", t.toString());
                    categories = java.util.Collections.<IRecipeCategory<?>>emptyList().iterator();
                }
            } else if (current != null) {
                if (!current.next()) current = null;
            } else if (categories.hasNext()) {
                IRecipeCategory<?> category = categories.next();
                String categoryId = category.getRecipeType().getUid().toString();
                if (allowedCategories != null
                        && !allowedCategories.contains(categoryId)
                        && !allowedCategories.contains(RecipeQuery.canonicalCategory(categoryId))) {
                    boolean finished = categories != null && current == null && !categories.hasNext();
                    if (finished) result = new JeiRecipes.QueryResult(recipes, failureNotices(failures, custom[0]));
                    return finished;
                }
                try {
                    current = prepare(category, categoryId);
                } catch (Throwable t) {
                    failures.merge(categoryId, 1, Integer::sum);
                    LOGGER.debug("[minesystem] JEI category {} unreadable: {}", categoryId, t.toString());
                }
            }
            boolean finished = categories != null && current == null && !categories.hasNext();
            if (finished) result = new JeiRecipes.QueryResult(recipes, failureNotices(failures, custom[0]));
            return finished;
        }

        private <T> CategoryWork<T> prepare(IRecipeCategory<T> category, String categoryId) {
            RecipeType<T> type = category.getRecipeType();
            List<T> focused = manager.createRecipeLookup(type).limitFocus(List.of(focus)).get().toList();
            List<String> catalysts = allCatalysts(manager, type);
            return new CategoryWork<>(category, type, categoryId, focused.iterator(), catalysts);
        }

        private final class CategoryWork<T> {
            private final IRecipeCategory<T> category;
            private final RecipeType<T> type;
            private final String categoryId;
            private final java.util.Iterator<T> focused;
            private final List<String> catalysts;

            CategoryWork(IRecipeCategory<T> category, RecipeType<T> type, String categoryId,
                         java.util.Iterator<T> focused, List<String> catalysts) {
                this.category = category;
                this.type = type;
                this.categoryId = categoryId;
                this.focused = focused;
                this.catalysts = catalysts;
            }

            /** Reads one recipe layout; returns true while more recipes remain in this category. */
            boolean next() {
                if (!focused.hasNext()) return false;
                T recipe = focused.next();
                try {
                    var acquired = JeiSlotEvidence.acquire(
                            () -> manager.createRecipeLayoutDrawable(category, recipe,
                                    jei.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()),
                            () -> manager.createRecipeLayoutDrawable(category, recipe, group),
                            layout -> !layout.getRecipeSlotsView().getSlotViews().isEmpty());
                    if (acquired.layout() == null) { failures.merge(categoryId, 1, Integer::sum); return focused.hasNext(); }
                    RecipeQuery.Recipe described = describe(jei, acquired.layout(), category, recipe, type,
                            catalysts, categoryId, ephemeral, custom, acquired.acquisition(), target, outputFocus);
                    if (!described.rawLayouts().isEmpty()) recipes.add(described);
                    else failures.merge(categoryId, 1, Integer::sum);
                } catch (Throwable t) {
                    failures.merge(categoryId, 1, Integer::sum);
                    LOGGER.debug("[minesystem] JEI layout in {} unreadable: {}", categoryId, t.toString());
                }
                return focused.hasNext();
            }
        }
    }

    private static <T> RecipeQuery.Recipe describe(IJeiRuntime jei, IRecipeLayoutDrawable<?> layout,
                                                    IRecipeCategory<T> category, T recipe,
                                                    RecipeType<T> type, List<String> catalysts,
                                                    String categoryId, AtomicLong ephemeral,
                                                    int[] customCount, String acquisition,
                                                    RecipeQuery.Value target, boolean outputFocus) {
        String recipeId = extractRecipeId(category, recipe);
        String identity = recipeId == null ? "jei-ephemeral:" + categoryId + ":" + ephemeral.incrementAndGet() : "recipe:" + recipeId;
        var slotViews = layout.getRecipeSlotsView().getSlotViews();
        var captured = JeiSlotEvidence.capture(slotViews, typed ->
                JeiSlotEvidence.ingredient(jei.getIngredientManager(), typed));
        customCount[0] += (int) captured.slots().stream().flatMap(slot -> slot.alternatives().stream())
                .filter(evidence -> !evidence.status().equals("supported")).count();
        String label = safeCategoryTitle(category);
        var rawLayout = new RecipeQuery.RawLayout(categoryId, acquisition, captured.slots(), target, outputFocus);
        List<String> notices = new ArrayList<>();
        if (acquisition.startsWith("focused-fallback")) notices.add("中性 JEI 布局不可用或为空；保留焦点布局证据");
        String firstStation = catalysts == null || catalysts.isEmpty() ? "" : catalysts.get(0);
        return new RecipeQuery.Recipe(identity, recipeId, type.getUid().toString(), label,
                RecipeQuery.fold(captured.inputs()), captured.outputs(), firstStation, catalysts,
                captured.inputsComplete(), captured.outputsComplete(), true, notices, List.of(rawLayout));
    }

    private static <T> String extractRecipeId(IRecipeCategory<T> category, T recipe) {
        ResourceLocation registered = null;
        try { registered = category.getRegistryName(recipe); } catch (Throwable ignored) { }
        if (registered == null && recipe instanceof net.minecraft.world.item.crafting.Recipe<?> mcRecipe) registered = mcRecipe.getId();
        return RecipeQuery.registryId(registered == null ? null : registered.toString());
    }

    private static String safeCategoryTitle(IRecipeCategory<?> category) {
        try {
            var title = category.getTitle();
            return title == null ? "" : title.getString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static List<String> failureNotices(Map<String, Integer> failures, int custom) {
        List<String> notices = new ArrayList<>();
        int total = failures.values().stream().mapToInt(Integer::intValue).sum();
        if (total > 0) {
            List<String> categories = new ArrayList<>(failures.keySet());
            int shown = Math.min(4, categories.size());
            notices.add(ReceiptText.t("minesystem.receipt.jei.layoutsFailed", total,
                    String.join(", ", categories.subList(0, shown)) + (categories.size() > shown ? " …" : "")));
        }
        if (custom > 0) notices.add(ReceiptText.t("minesystem.receipt.jei.customPartial", custom));
        return List.copyOf(notices);
    }

    /** All usable blocks/catalysts a recipe type accepts, deduplicated in JEI order. */
    private static List<String> allCatalysts(IRecipeManager manager, RecipeType<?> type) {
        try {
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            manager.createRecipeCatalystLookup(type).getItemStack().forEach(stack -> {
                if (ids.size() >= MAX_CATALYSTS_CAPTURED || stack == null || stack.isEmpty()) return;
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                if (id != null) ids.add(id.toString());
            });
            return List.copyOf(ids);
        } catch (Throwable t) {
            LOGGER.debug("[minesystem] no JEI catalysts for {}: {}", type.getUid(), t.toString());
            return List.of();
        }
    }
}
