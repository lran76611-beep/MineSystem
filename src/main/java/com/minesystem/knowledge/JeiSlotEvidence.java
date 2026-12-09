package com.minesystem.knowledge;

import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.forge.ForgeTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Actual API slots are evidence; classification is a projection, never an acquisition filter. */
final class JeiSlotEvidence {
    record Captured(List<RecipeQuery.RawSlot> slots, List<RecipeQuery.Slot> inputs,
                    List<RecipeQuery.Slot> outputs, boolean inputsComplete, boolean outputsComplete) { }
    record Acquired<T>(T layout, String acquisition) { }
    private JeiSlotEvidence() { }

    static <T> Acquired<T> acquire(Supplier<Optional<T>> neutral, Supplier<Optional<T>> focused,
                                  Predicate<T> hasSlots) {
        String reason = "focused-fallback-neutral-empty";
        try {
            Optional<T> layout = neutral.get();
            if (layout.isPresent() && hasSlots.test(layout.get())) return new Acquired<>(layout.get(), "neutral");
        } catch (Throwable failure) { reason = "focused-fallback-neutral-failed"; }
        Optional<T> fallback = focused.get();
        return new Acquired<>(fallback.orElse(null), reason);
    }

    static Captured capture(List<? extends IRecipeSlotView> views,
                            Function<ITypedIngredient<?>, RecipeQuery.RawIngredient> ingredientReader) {
        List<RecipeQuery.RawSlot> raw = new ArrayList<>();
        List<RecipeQuery.Slot> inputs = new ArrayList<>(), outputs = new ArrayList<>();
        boolean inputsComplete = true, outputsComplete = true;
        if (views == null) return new Captured(List.of(), List.of(), List.of(), false, false);
        for (int index = 0; index < views.size(); index++) {
            IRecipeSlotView view = views.get(index);
            String role = "unknown", name = "";
            List<String> issues = new ArrayList<>();
            mezz.jei.api.recipe.RecipeIngredientRole apiRole = null;
            try { apiRole = view.getRole(); role = apiRole == null ? "unknown" : apiRole.name(); }
            catch (Throwable failure) { issues.add("unreadable-role"); }
            if (apiRole == null) { inputsComplete = false; outputsComplete = false; }
            try { name = view.getSlotName().orElse(""); }
            catch (Throwable failure) { issues.add("unreadable-name"); }
            List<RecipeQuery.RawIngredient> ingredients = new ArrayList<>();
            List<RecipeQuery.Value> values = new ArrayList<>();
            try (var stream = view.getAllIngredients()) {
                // Consume lazily so an iterator failure does not erase already acquired alternatives.
                var iterator = stream.iterator();
                while (iterator.hasNext()) {
                    var typed = iterator.next();
                    try {
                        RecipeQuery.RawIngredient result = ingredientReader.apply(typed);
                        ingredients.add(result == null ? unreadable("unsupported") : result);
                    } catch (Throwable failure) {
                        ingredients.add(unreadable("unreadable"));
                        issues.add("partially-unreadable");
                    }
                }
                if (ingredients.isEmpty() && issues.isEmpty()) issues.add("empty");
            } catch (Throwable failure) { issues.add("unreadable-ingredients"); }
            boolean supported = !ingredients.isEmpty() && issues.isEmpty()
                    && ingredients.stream().allMatch(i -> i.value() != null && i.status().equals("supported"));
            for (RecipeQuery.RawIngredient ingredient : ingredients) {
                RecipeQuery.Value value = ingredient.value();
                if (value != null) RecipeQuery.addAlternative(values, value);
            }
            RecipeQuery.RawIngredient displayed = null;
            try {
                Optional<ITypedIngredient<?>> shown = view.getDisplayedIngredient();
                if (shown.isPresent()) {
                    displayed = ingredientReader.apply(shown.get());
                    if (displayed == null) displayed = unreadable("unreadable-displayed-ingredient");
                }
            } catch (Throwable failure) { displayed = unreadable("unreadable-displayed-ingredient"); }
            // Display metadata failure must not suppress independent callback evidence.
            RecipeQuery.TooltipEvidence tooltip = view instanceof mezz.jei.api.gui.ingredient.IRecipeSlotDrawable drawable
                    ? JeiTooltipEvidence.capture(drawable, displayed, ingredientReader)
                    : JeiTooltipEvidence.failure("unsupported-not-drawable", displayed);
            raw.add(new RecipeQuery.RawSlot(index, role, name,
                    issues.isEmpty() ? "readable" : String.join(",", issues), ingredients, tooltip));
            if (apiRole == mezz.jei.api.recipe.RecipeIngredientRole.INPUT) {
                inputsComplete &= supported;
                inputs.add(new RecipeQuery.Slot(values, null, supported));
            } else if (apiRole == mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT) {
                outputsComplete &= supported;
                outputs.add(new RecipeQuery.Slot(values, null, supported));
            }
        }
        return new Captured(List.copyOf(raw), List.copyOf(inputs), List.copyOf(outputs), inputsComplete, outputsComplete);
    }

    private static RecipeQuery.RawIngredient unreadable(String status) {
        return new RecipeQuery.RawIngredient("unknown", status, "", "", "", null);
    }

    static <T> RecipeQuery.RawIngredient ingredient(IIngredientManager manager, ITypedIngredient<T> typed) {
        String uid = "unknown", display = "", uniqueId = "", location = "";
        Long amount = null;
        RecipeQuery.Value value = null;
        List<String> issues = new ArrayList<>();
        try {
            var type = typed.getType();
            try { uid = type.getUid(); } catch (Throwable failure) { issues.add("type"); }
            T ingredient = typed.getIngredient();
            // Typed semantics come from the actual API types, never guessed UID strings.
            if (VanillaTypes.ITEM_STACK.equals(type) && ingredient instanceof ItemStack stack && !stack.isEmpty()) {
                var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
                if (id != null) { location = id.toString(); amount = (long) stack.getCount();
                    value = new RecipeQuery.Value(RecipeQuery.Kind.ITEM, location, stack.getCount()); }
            } else if (ForgeTypes.FLUID_STACK.equals(type) && ingredient instanceof FluidStack stack && !stack.isEmpty()) {
                var id = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
                if (id != null) { location = id.toString(); amount = (long) stack.getAmount();
                    value = new RecipeQuery.Value(RecipeQuery.Kind.FLUID, location, stack.getAmount()); }
            }
            var helper = manager.getIngredientHelper(type);
            try { display = helper.getDisplayName(ingredient); } catch (Throwable failure) { issues.add("name"); }
            try { uniqueId = helper.getUniqueId(ingredient, UidContext.Ingredient); } catch (Throwable failure) { issues.add("identity"); }
            if (location.isEmpty()) try {
                var id = helper.getResourceLocation(ingredient); location = id == null ? "" : id.toString();
            } catch (Throwable failure) { issues.add("resource"); }
            if (amount == null) try {
                long supplied = helper.getAmount(ingredient);
                if (supplied >= 0) amount = supplied;
            } catch (Throwable failure) { issues.add("amount"); }
        } catch (Throwable failure) { issues.add("helper-or-ingredient"); }
        return new RecipeQuery.RawIngredient(uid, issues.isEmpty() ? "supported" : "unreadable-" + String.join("-", issues),
                display, uniqueId, location, amount, value);
    }
}
