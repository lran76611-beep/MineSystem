package com.minesystem.knowledge;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.util.List;
import java.util.Set;

/** Optional bridge to query-scoped JEI recipe-layout evidence. */
public final class JeiRecipes {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final String MOD_ID = "jei";

    public record QueryResult(List<RecipeQuery.Recipe> recipes, List<String> notices) {
        public QueryResult {
            recipes = recipes == null ? List.of() : List.copyOf(recipes);
            notices = notices == null ? List.of() : List.copyOf(notices);
        }
    }

    public record CategoryResult(List<RecipeQuery.CategorySummary> categories, List<String> notices) {
        public CategoryResult {
            categories = categories == null ? List.of() : List.copyOf(categories);
            notices = notices == null ? List.of() : List.copyOf(notices);
        }
    }

    private JeiRecipes() { }

    /** JEI must have published a runtime before focus lookups are possible. */
    public static boolean ready() {
        if (!available()) return false;
        try {
            return JeiRuntimeState.isReady();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The plugin and all named JEI APIs remain behind an optional class boundary. */
    public static boolean available() {
        try {
            return ModList.get() != null && ModList.get().isLoaded(MOD_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Reads only layouts selected by the requested typed output or input focus; client thread only. */
    public static QueryResult query(RecipeQuery.Value focus, boolean outputFocus) {
        if (focus == null || !available() || !ready()) return null;
        try {
            return JeiLayoutReader.readIds(focus, outputFocus);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] focused JEI recipe lookup failed: {}", t.toString());
            return new QueryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.failed")));
        }
    }

    /** A resumable focused read; client thread only. Drive with {@link #step(long)} until it returns true. */
    public interface SlicedQuery {
        /** Processes work for about {@code budgetNanos} (at least one unit); true when finished. */
        boolean step(long budgetNanos);

        /** The final result; valid once {@link #step(long)} has returned true. */
        QueryResult result();

        static SlicedQuery finished(QueryResult result) {
            return new SlicedQuery() {
                @Override public boolean step(long budgetNanos) { return true; }
                @Override public QueryResult result() { return result; }
            };
        }
    }

    /** A resumable lightweight category-index read; client thread only. Drive with {@link #step(long)}. */
    public interface SlicedCategoryQuery {
        boolean step(long budgetNanos);
        CategoryResult result();

        static SlicedCategoryQuery finished(CategoryResult result) {
            return new SlicedCategoryQuery() {
                @Override public boolean step(long budgetNanos) { return true; }
                @Override public CategoryResult result() { return result; }
            };
        }
    }

    /** Starts a sliced focus-scoped category index read; null when JEI is unavailable or not ready. */
    public static SlicedCategoryQuery beginCategories(RecipeQuery.Value focus, boolean outputFocus) {
        if (focus == null || !available() || !ready()) return null;
        try {
            return JeiLayoutReader.beginCategories(focus, outputFocus);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] focused JEI category lookup failed: {}", t.toString());
            return SlicedCategoryQuery.finished(new CategoryResult(List.of(),
                    List.of(ReceiptText.t("minesystem.receipt.jei.failed"))));
        }
    }

    /** Lightweight focus-scoped category index (counts + full catalysts, zero layout creation); client thread only. */
    public static CategoryResult queryCategories(RecipeQuery.Value focus, boolean outputFocus) {
        if (focus == null || !available() || !ready()) return null;
        try {
            return JeiLayoutReader.readCategories(focus, outputFocus);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] focused JEI category lookup failed: {}", t.toString());
            return new CategoryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.failed")));
        }
    }

    /** Starts a sliced focused read; null when JEI is unavailable or not ready. Client thread only. */
    public static SlicedQuery begin(RecipeQuery.Value focus, boolean outputFocus) {
        return begin(focus, outputFocus, null);
    }

    /** Starts a sliced focused read optionally restricted to specific category UIDs; client thread only. */
    public static SlicedQuery begin(RecipeQuery.Value focus, boolean outputFocus, Set<String> allowedCategories) {
        if (focus == null || !available() || !ready()) return null;
        try {
            return JeiLayoutReader.begin(focus, outputFocus, allowedCategories);
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] focused JEI recipe lookup failed: {}", t.toString());
            return SlicedQuery.finished(new QueryResult(List.of(), List.of(ReceiptText.t("minesystem.receipt.jei.failed"))));
        }
    }
}
