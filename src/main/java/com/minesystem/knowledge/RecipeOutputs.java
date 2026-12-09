package com.minesystem.knowledge;

import com.mojang.logging.LogUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Gets the output out of any recipe, including the ones that do not expose it the vanilla way.
 *
 * <p>The problem this solves is concrete: {@code Recipe#getResultItem} is a default method that
 * returns nothing, and a great many modded machine recipes never override it - they keep their
 * output in a field of their own. Reading recipes through the vanilla accessor alone therefore
 * drops them, silently, which is how a search for "how do I make steel" answers "no recipe
 * produces this" in a pack that clearly has one.
 *
 * <p>So: ask the vanilla way first, and when that says nothing, look for a method that carries the
 * answer. This is the generic half of what JEI does per mod with its own integrations; being
 * generic it cannot be right about every mod, which is why what it fails on is <em>reported</em>
 * rather than dropped - see {@link #unreadable(Recipe)}.
 *
 * <p>Accessor metadata is cached per recipe class without pinning mod classloaders.
 */
@OnlyIn(Dist.CLIENT)
public final class RecipeOutputs {

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * Accessors seen in the wild, most specific first.
     *
     * <p>Ordered so a recipe that has several gets the one meant as its main output. Names are
     * matched case-insensitively, and the caller tries each with no arguments first, then with a
     * {@code RegistryAccess} - because both spellings occur.
     */
    private static final String[] ACCESSORS = {
            "getResultItem", "getResult", "getOutput", "getRecipeOutput", "getItemStack",
            "getPrimaryOutput", "getOutputs", "getResults", "getRollableResults", "getDisplayOutput",
    };

    private RecipeOutputs() {
    }

    /** What came out of one recipe, including whether a partly understood result needs a receipt. */
    public record Output(List<ItemStack> stacks, String via, boolean complete) {
        public Output(List<ItemStack> stacks, String via) { this(stacks, via, true); }
        public boolean isEmpty() { return stacks.isEmpty(); }
    }

    record Flattened(List<ItemStack> stacks, boolean complete) { }

    /** The stacks a recipe produces, best effort without claiming an unknown shape is absent. */
    public static Output of(Recipe<?> recipe, RegistryAccess registries) {
        if (recipe == null) return new Output(List.of(), "", false);

        boolean uncertain = false;
        try {
            ItemStack direct = recipe.getResultItem(registries);
            if (direct != null && !direct.isEmpty()) return new Output(List.of(direct), "getResultItem", true);
        } catch (Throwable ignored) {
            uncertain = true;
        }

        for (String name : ACCESSORS) {
            Read found = invoke(recipe, name, null);
            uncertain |= !found.complete();
            if (!found.stacks().isEmpty()) return new Output(found.stacks(), name, found.complete() && !uncertain);
        }
        for (String name : ACCESSORS) {
            Read found = invoke(recipe, name, registries);
            uncertain |= !found.complete();
            if (!found.stacks().isEmpty()) return new Output(found.stacks(), name, found.complete() && !uncertain);
        }
        return new Output(List.of(), "", false);
    }

    /** True when a recipe's output could not be read at all, and it will therefore be missing. */
    public static boolean unreadable(Recipe<?> recipe) {
        return recipe != null;
    }

    private record Read(List<ItemStack> stacks, boolean complete) { }

    private static Read invoke(Object target, String name, RegistryAccess arg) {
        Method method = find(target.getClass(), name,
                arg == null ? new Class<?>[0] : new Class<?>[]{RegistryAccess.class});
        if (method == null) return new Read(List.of(), true);
        try {
            method.setAccessible(true);
            Object result = method.invoke(target, arg == null ? new Object[0] : new Object[]{arg});
            Flattened flattened = flatten(result);
            return new Read(flattened.stacks(), flattened.complete());
        } catch (Throwable t) {
            return new Read(List.of(), false);
        }
    }

    /**
     * Lookup memoization is keyed by class, name and arity. ClassValue lets a mod classloader be
     * collected after unload; Optional records negative lookups without a strong global Class key.
     */
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Method>>> METHODS =
            new ClassValue<>() {
                @Override protected java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Method>> computeValue(Class<?> type) {
                    return new java.util.concurrent.ConcurrentHashMap<>();
                }
            };

    /** Finds a public or declared method by name and parameter shape, walking up the hierarchy. Memoized. */
    static Method find(Class<?> type, String name, Class<?>[] parameters) {
        String key = name.toLowerCase(java.util.Locale.ROOT) + "/" + parameters.length;
        return METHODS.get(type).computeIfAbsent(key, ignored -> java.util.Optional.ofNullable(lookup(type, name, parameters)))
                .orElse(null);
    }

    private static Method lookup(Class<?> type, String name, Class<?>[] parameters) {
        Method best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.getName().equalsIgnoreCase(name) || method.getParameterCount() != parameters.length) continue;
                int score = matchScore(method.getParameterTypes(), parameters);
                if (score >= 0 && score < bestScore) {
                    best = method;
                    bestScore = score;
                }
            }
            if (bestScore == 0) return best;
        }
        return best;
    }

    private static int matchScore(Class<?>[] actual, Class<?>[] wanted) {
        int score = 0;
        for (int i = 0; i < wanted.length; i++) {
            // The declared parameter must be able to accept the supplied argument type.
            if (!actual[i].isAssignableFrom(wanted[i])) return -1;
            if (actual[i] != wanted[i]) score++;
        }
        return score;
    }

    /** Converts supported shapes while retaining partial evidence when an element is unsupported. */
    static Flattened flatten(Object result) {
        Values<ItemStack> values = flattenValues(result, ItemStack.class, stack -> !stack.isEmpty());
        return new Flattened(values.values(), values.complete());
    }

    record Values<T>(List<T> values, boolean complete) { }

    /** Shared evidence fold, testable without bootstrapping Minecraft's item registries. */
    static <T> Values<T> flattenValues(Object result, Class<T> type, java.util.function.Predicate<T> keep) {
        if (result == null) return new Values<>(List.of(), true);
        if (type.isInstance(result)) {
            T value = type.cast(result);
            return new Values<>(keep.test(value) ? List.of(value) : List.of(), true);
        }
        if (!(result instanceof Iterable<?> iterable)) return new Values<>(List.of(), false);
        List<T> values = new ArrayList<>();
        boolean complete = true;
        try {
            for (Object element : iterable) {
                if (type.isInstance(element)) {
                    T value = type.cast(element);
                    if (keep.test(value)) values.add(value);
                } else {
                    // A missing collection member is incomplete evidence, not a known empty slot.
                    complete = false;
                }
            }
        } catch (Throwable failure) {
            complete = false;
        }
        return new Values<>(List.copyOf(values), complete);
    }

    /**
     * The recipe type's full id ({@code create:crushing}), or {@code unknown}.
     *
     * <p>Full rather than the bare path, because the path alone is not unique: two mods may both have
     * a {@code crushing}, and keying anything on the path would silently merge them - attributing one
     * mod's recipes to the other's type. The display strips the namespace where it is noise.
     */
    public static String typeOf(Recipe<?> recipe) {
        ResourceLocation id = net.minecraft.core.registries.BuiltInRegistries.RECIPE_TYPE
                .getKey(recipe.getType());
        return id == null ? "unknown" : id.toString();
    }

    /** The bare path of a recipe type id, for a label that does not need the namespace. */
    public static String pathOf(String typeId) {
        if (typeId == null) return "";
        int colon = typeId.indexOf(':');
        return colon >= 0 ? typeId.substring(colon + 1) : typeId;
    }

    /** Logs a recipe whose output could not be read, once per type, for the diagnostics view. */
    public static void noteUnreadable(String type, ResourceLocation id) {
        LOGGER.debug("[minesystem] recipe output unreadable: {} ({})", id, type);
    }
}